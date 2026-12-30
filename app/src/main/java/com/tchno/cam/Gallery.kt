package com.tchno.cam

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private fun recipe(context: Context, item: CaptureItem): String = runCatching {
    context.contentResolver.openInputStream(item.uri)!!.use { stream ->
        val e = ExifInterface(stream)
        val mm = e.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        val time = e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
        val iso = e.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
        val f = e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
        val w = e.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
        val h = e.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
        listOfNotNull(
            if (mm > 0) "${mm}mm" else null,
            if (time > 0) formatShutter((time * 1e9).toLong()) + "s" else null,
            if (iso > 0) "ISO $iso" else null,
            if (f > 0) "ƒ/%.1f".format(f) else null,
            if (w > 0 && h > 0) "${(w.toLong() * h / 1_000_000.0).roundToInt()}MP" else null,
        ).joinToString(" • ")
    }
}.getOrDefault("Sin metadatos")

private fun load(context: Context, item: CaptureItem): Bitmap? = runCatching {
    if (item.isVideo) {
        context.contentResolver.loadThumbnail(item.uri, Size(1080, 1920), null)
    } else {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, item.uri)) { decoder, info, _ ->
            var sample = 1
            while (maxOf(info.size.width, info.size.height) / sample > 2400) sample *= 2
            decoder.setTargetSampleSize(sample)
        }
    }
}.getOrNull()

private fun open(context: Context, item: CaptureItem, share: Boolean) {
    val mime = if (item.isVideo) "video/mp4" else "image/jpeg"
    val intent = if (share) {
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, item.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartir")
    } else {
        Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}

@Composable
fun Gallery(captures: List<CaptureItem>, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val pager = rememberPagerState { captures.size }
    Box(Modifier.fillMaxSize().background(Palette.Plate)) {
        if (captures.isEmpty()) {
            Mono("Todavía no hay capturas", Modifier.align(Alignment.Center), color = Palette.Label)
        } else {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                val item = captures[page]
                val bitmap by produceState<Bitmap?>(null, item.uri) {
                    value = withContext(Dispatchers.IO) { load(context, item) }
                }
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    bitmap?.let { Image(it.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    if (item.isVideo) {
                        RoundButton({ open(context, item, false) }, size = 72.dp) {
                            Icon(Icons.Filled.PlayArrow, "Reproducir", Modifier.size(40.dp), Color.White)
                        }
                    }
                }
            }
        }
        val current = captures.getOrNull(pager.currentPage)
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver", Modifier.clickable(onClick = onClose).padding(6.dp), Color.White)
            if (current != null) {
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    val date = Date(current.dateMillis)
                    Mono(SimpleDateFormat("d 'de' MMMM 'de' yyyy", Locale("es", "AR")).format(date), size = 14.sp, bold = true)
                    Mono(SimpleDateFormat("HH:mm", Locale.US).format(date), color = Palette.Label, size = 11.sp)
                }
                Icon(Icons.Filled.Share, "Compartir", Modifier.clickable { open(context, current, true) }.padding(6.dp), Color.White)
            }
        }
        if (current != null) {
            val info by produceState("", current.uri) {
                value = if (current.isVideo) "VIDEO • ${current.name}" else withContext(Dispatchers.IO) { recipe(context, current) }
            }
            FrostedTile(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(18.dp)) {
                Mono(info, Modifier.padding(horizontal = 14.dp, vertical = 12.dp), size = 12.sp)
            }
        }
    }
}
