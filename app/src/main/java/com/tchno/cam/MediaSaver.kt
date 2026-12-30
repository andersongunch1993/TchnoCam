package com.tchno.cam

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Matriz de color de saturación/contraste, escalada por la intensidad del filtro. */
fun filterMatrix(s: CameraSettings): ColorMatrix? {
    val k = s.filterIntensity / 100f
    if (k == 0f || (s.saturation == 0 && s.contrast == 0)) return null
    val matrix = ColorMatrix()
    matrix.setSaturation(1f + s.saturation / 4f * 0.6f * k)
    val c = 1f + s.contrast / 4f * 0.35f * k
    val t = 128f * (1f - c)
    matrix.postConcat(ColorMatrix(floatArrayOf(
        c, 0f, 0f, 0f, t,
        0f, c, 0f, 0f, t,
        0f, 0f, c, 0f, t,
        0f, 0f, 0f, 1f, 0f,
    )))
    return matrix
}

class MediaSaver(private val context: Context) {
    private val folder = "DCIM/TchnoCam"
    private val resolver = context.contentResolver

    private fun name(prefix: String) = prefix + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    private fun insert(collection: Uri, fileName: String, mime: String): Uri? = resolver.insert(
        collection,
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        },
    )

    private fun publish(uri: Uri) {
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    private fun write(collection: Uri, fileName: String, mime: String, block: (OutputStream) -> Unit): Uri? {
        val uri = insert(collection, fileName, mime) ?: return null
        return try {
            resolver.openOutputStream(uri)!!.use(block)
            publish(uri)
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private val images get() = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val videos get() = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    fun savePhoto(jpeg: ByteArray, s: CameraSettings) {
        val needsEdit = s.aspect != AspectMode.R4_3 || s.watermark || filterMatrix(s) != null
        val source = ExifInterface(ByteArrayInputStream(jpeg))
        var edited: Bitmap? = null
        if (needsEdit) {
            edited = try { edit(jpeg, source, s) } catch (e: OutOfMemoryError) { null }
        }
        val uri = write(images, name("IMG_") + ".jpg", "image/jpeg") { out ->
            val bitmap = edited
            if (bitmap != null) bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out) else out.write(jpeg)
        } ?: return
        // Metadatos: se conservan los de la cámara y se añade la focal equivalente
        resolver.openFileDescriptor(uri, "rw")?.use { fd ->
            val exif = ExifInterface(fd.fileDescriptor)
            if (edited != null) {
                for (tag in copiedTags) source.getAttribute(tag)?.let { exif.setAttribute(tag, it) }
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, "1")
            }
            exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, equivalentMm(s.zoom).toString())
            exif.saveAttributes()
        }
        edited?.recycle()
    }

    private val copiedTags = listOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FLASH, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_WHITE_BALANCE,
    )

    private fun edit(jpeg: ByteArray, exif: ExifInterface, s: CameraSettings): Bitmap {
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val rotation = Matrix().apply { postRotate(exif.rotationDegrees.toFloat()) }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, rotation, true)
        val portrait = upright.height >= upright.width
        var long = maxOf(upright.width, upright.height)
        var short = minOf(upright.width, upright.height)
        when (s.aspect) {
            AspectMode.R16_9 -> short = minOf(short, long * 9 / 16)
            AspectMode.R1_1 -> long = short
            AspectMode.R4_3 -> {}
        }
        val w = if (portrait) short else long
        val h = if (portrait) long else short
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        filterMatrix(s)?.let { paint.colorFilter = ColorMatrixColorFilter(it) }
        canvas.drawBitmap(upright, -(upright.width - w) / 2f, -(upright.height - h) / 2f, paint)
        if (s.watermark) {
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                typeface = Typeface.MONOSPACE
                textSize = w * 0.028f
                setShadowLayer(textSize * 0.2f, 0f, 0f, android.graphics.Color.BLACK)
            }
            canvas.drawText("POCO X7 PRO // TCHNO · ${equivalentMm(s.zoom)}mm", w * 0.035f, h - w * 0.035f, text)
        }
        if (upright !== decoded) upright.recycle()
        decoded.recycle()
        return result
    }

    fun saveRaw(writer: (OutputStream) -> Unit) {
        write(images, name("RAW_") + ".dng", "image/x-adobe-dng", writer)
    }

    fun newVideo(): Pair<Uri, ParcelFileDescriptor>? {
        val uri = insert(videos, name("VID_") + ".mp4", "video/mp4") ?: return null
        val fd = resolver.openFileDescriptor(uri, "rw") ?: return null
        return uri to fd
    }

    fun finishVideo(uri: Uri) {
        val size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
        if (size > 0) publish(uri) else resolver.delete(uri, null, null)
    }

    fun list(): List<CaptureItem> {
        val items = mutableListOf<CaptureItem>()
        for ((collection, isVideo) in listOf(images to false, videos to true)) {
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$folder%"),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val fileName = cursor.getString(2) ?: ""
                    if (fileName.endsWith(".dng")) continue
                    items.add(CaptureItem(ContentUris.withAppendedId(collection, cursor.getLong(0)),
                        isVideo, cursor.getLong(1) * 1000, fileName))
                }
            }
        }
        return items.sortedByDescending { it.dateMillis }
    }
}
