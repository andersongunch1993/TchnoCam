package com.tchno.cam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/**
 * Motor Camera2. Todo el acceso al hardware ocurre en un único hilo ("camera").
 * El TextureView nunca se recrea: al reconfigurar conserva el último fotograma.
 */
class CameraEngine(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onCapabilities(caps: Capabilities)
        fun onPreviewSize(width: Int, height: Int)
        fun onExposure(live: LiveExposure)
        fun onPhoto(jpeg: ByteArray, settings: CameraSettings)
        fun onRaw(writer: (java.io.OutputStream) -> Unit)
        fun onRecording(active: Boolean)
        fun onVideoSaved()
        fun onError(message: String)
    }

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private var texture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var chars: CameraCharacteristics? = null
    private var openId: String? = null
    private var opening = false
    private var resumed = false
    private var generation = 0

    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var recorder: MediaRecorder? = null
    private var recorderSurface: Surface? = null
    private var videoFd: ParcelFileDescriptor? = null
    private var recording = false
    private var pendingPhotos = 0
    private var burstActive = false
    private var rawResult: TotalCaptureResult? = null
    private var rawImage: android.media.Image? = null

    private var settings = CameraSettings()
    private var rotation = 0
    private var caps = Capabilities()

    // Estado de la auto exposición propia para las prioridades S e I
    private var meteredProduct = 8_000_000.0 * 200 // ns x ISO
    private var softShutter = 8_000_000L
    private var softIso = 200
    private var lastTransform: ColorSpaceTransform? = null
    private var lastReport = 0L

    private var focusRegion: Pair<Float, Float>? = null
    private var focusLocked = false

    private var lensReport = ""
    private var backMainId: String? = null
    private var backWideId: String? = null
    private var frontId: String? = null

    // ---------------------------------------------------------------- ciclo de vida

    fun setTexture(st: SurfaceTexture?) = handler.post {
        texture = st
        previewSurface?.release()
        previewSurface = st?.let { Surface(it) }
        if (st == null) closeInternal() else openIfReady()
    }

    fun resume() = handler.post { resumed = true; openIfReady() }

    fun pause() = handler.post { resumed = false; closeInternal() }

    fun release() = handler.post { closeInternal(); thread.quitSafely() }

    fun setRotation(deg: Int) = handler.post { rotation = deg }

    fun update(new: CameraSettings) = handler.post {
        val old = settings
        settings = new
        if (old.shutterNs != new.shutterNs || old.priority != new.priority) softShutter = new.shutterNs
        if (old.iso != new.iso || old.priority != new.priority) softIso = new.iso
        if (old.front != new.front) { focusRegion = null; focusLocked = false }
        val wantedId = cameraIdFor(new)
        if (device != null && wantedId != openId) {
            closeInternal()
            openIfReady()
        } else if (device != null && old.sessionKey() != new.sessionKey() && !recording) {
            createSession()
        } else {
            applyRepeating()
        }
    }

    // ---------------------------------------------------------------- descubrimiento

    private fun discover() {
        if (backMainId != null) return
        data class Lens(val id: String, val facing: Int, val fov: Double, val pixels: Long)
        val listed = manager.cameraIdList.toList()
        // HyperOS a veces oculta el gran angular: también se sondean IDs no listados.
        val ids = (listed + (0..8).map { it.toString() }).distinct()
        val lenses = ids.mapNotNull { id ->
            try {
                val c = manager.getCameraCharacteristics(id)
                val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return@mapNotNull null
                val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@mapNotNull null
                val array = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) ?: return@mapNotNull null
                Lens(id, c.get(CameraCharacteristics.LENS_FACING) ?: -1,
                    (sensor.width / focal).toDouble(), array.width.toLong() * array.height)
            } catch (e: Exception) {
                null
            }
        }
        val back = lenses.filter { it.facing == CameraMetadata.LENS_FACING_BACK }
        val main = back.firstOrNull { it.id in listed } ?: back.firstOrNull()
        lensReport = lenses.joinToString("\n") {
            "  ID ${it.id} · cara ${it.facing} · campo %.2f · %.1f MP".format(it.fov, it.pixels / 1_000_000.0)
        }
        backMainId = main?.id
        backWideId = back.filter { main != null && it.id != main.id && it.fov > main.fov * 1.3 }
            .maxByOrNull { it.fov }?.id
        frontId = lenses.firstOrNull { it.facing == CameraMetadata.LENS_FACING_FRONT }?.id
    }

    private fun mainHasZoomOut(): Boolean {
        val id = backMainId ?: return false
        val range = manager.getCameraCharacteristics(id).get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        return range != null && range.lower < 0.95f
    }

    private fun cameraIdFor(s: CameraSettings): String? {
        if (s.front) return frontId ?: backMainId
        if (s.zoom < 0.95f && !mainHasZoomOut() && backWideId != null) return backWideId
        return backMainId
    }

    // ---------------------------------------------------------------- apertura

    @SuppressLint("MissingPermission")
    private fun openIfReady() {
        if (!resumed || texture == null || device != null || opening) return
        try {
            discover()
            val id = cameraIdFor(settings) ?: return listener.onError("No se encontró ninguna cámara")
            opening = true
            manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opening = false
                    if (!resumed) { camera.close(); return }
                    // Si el usuario cambió de lente mientras se abría, se reintenta con la correcta
                    if (camera.id != cameraIdFor(settings)) { camera.close(); openIfReady(); return }
                    device = camera
                    openId = camera.id
                    chars = manager.getCameraCharacteristics(camera.id)
                    publishCapabilities()
                    createSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    opening = false
                    closeInternal()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    opening = false
                    camera.close()
                    closeInternal()
                    listener.onError("Error de cámara $error")
                }
            })
        } catch (e: Exception) {
            opening = false
            listener.onError("No se pudo abrir la cámara: ${e.message}")
        }
    }

    private fun closeInternal() {
        if (recording) stopRecordingInternal(restart = false)
        generation++
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { device?.close() } catch (_: Exception) {}
        device = null
        openId = null
        jpegReader?.close(); jpegReader = null
        rawImage?.close(); rawImage = null
        rawReader?.close(); rawReader = null
        rawResult = null
        pendingPhotos = 0
        burstActive = false
    }

    // ---------------------------------------------------------------- capacidades

    private fun map(c: CameraCharacteristics): StreamConfigurationMap =
        c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!

    private fun capabilities(c: CameraCharacteristics): IntArray =
        c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)

    /** Tamaño de ~50 MP si el sistema lo expone. El Boolean indica modo de resolución máxima. */
    private fun highResSize(c: CameraCharacteristics): Pair<Size, Boolean>? {
        val sizes = mutableListOf<Size>()
        map(c).getOutputSizes(ImageFormat.JPEG)?.let { sizes.addAll(it) }
        map(c).getHighResolutionOutputSizes(ImageFormat.JPEG)?.let { sizes.addAll(it) }
        val standard = sizes.maxByOrNull { it.width.toLong() * it.height }
        if (standard != null && standard.width.toLong() * standard.height >= 40_000_000L) return standard to false
        val max = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
        val big = max?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
        if (big != null && big.width.toLong() * big.height >= 40_000_000L) return big to true
        return null
    }

    private fun supportsVideo(c: CameraCharacteristics, size: Size, fps: Int): Boolean {
        val m = map(c)
        val sizes = m.getOutputSizes(MediaRecorder::class.java) ?: return false
        if (size !in sizes) return false
        val minDuration = m.getOutputMinFrameDuration(MediaRecorder::class.java, size)
        if (minDuration > 0 && minDuration > 1_000_000_000L / fps + 100_000) return false
        val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return false
        return ranges.any { it.upper >= fps }
    }

    private fun publishCapabilities() {
        val c = chars ?: return
        val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exp = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val evRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
        val zoom = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val array = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val scenes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES) ?: IntArray(0)
        val uhd = Size(3840, 2160)
        val fhd = Size(1920, 1080)
        val wide = !settings.front && (mainHasZoomOut() || backWideId != null)
        val report = buildString {
            appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
            manager.cameraIdList.forEach { appendLine("ID listado: $it") }
            appendLine("Principal=$backMainId · Gran angular=$backWideId · Frontal=$frontId")
            appendLine("Lentes encontradas (incluye IDs ocultos):")
            appendLine(lensReport)
            appendLine("Alta velocidad: " + map(c).highSpeedVideoSizes.joinToString { size ->
                "$size " + map(c).getHighSpeedVideoFpsRangesFor(size).joinToString("")
            })
            appendLine("Nivel HW: ${c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
            appendLine("ISO: $iso")
            appendLine("Exposición (ns): $exp")
            appendLine("Zoom: $zoom")
            appendLine("JPEG máx: ${map(c).getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width * it.height }}")
            appendLine("50 MP: ${highResSize(c)?.first ?: "no expuesto"}")
            appendLine("4K30: ${supportsVideo(c, uhd, 30)} · 4K60: ${supportsVideo(c, uhd, 60)}")
        }
        val maxZoom = zoom?.upper ?: c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        caps = Capabilities(
            isoMin = iso?.lower ?: 100,
            isoMax = iso?.upper ?: 6400,
            shutterMin = exp?.lower ?: 125_000L,
            shutterMax = exp?.upper ?: 1_000_000_000L,
            evMin = (evRange?.lower ?: -6) * step,
            evMax = (evRange?.upper ?: 6) * step,
            zoomMin = if (wide) 0.6f else 1f,
            zoomMax = minOf(10f, maxZoom),
            minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities(c) && iso != null && exp != null,
            raw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities(c),
            highRes = highResSize(c) != null,
            hdr = CameraMetadata.CONTROL_SCENE_MODE_HDR in scenes,
            video4k30 = supportsVideo(c, uhd, 30),
            video4k60 = supportsVideo(c, uhd, 60),
            video1080p60 = supportsVideo(c, fhd, 60),
            ultraWide = wide,
            mainMegapixels = array?.let { it.width * it.height / 1_000_000f } ?: 12.5f,
            report = report,
        )
        listener.onCapabilities(caps)
    }

    // ---------------------------------------------------------------- sesión

    private fun videoSize(): Size =
        if (settings.video4k && caps.video4k30) Size(3840, 2160) else Size(1920, 1080)

    private fun videoFps(): Int {
        if (settings.fps < 60) return 30
        val ok = if (videoSize().width == 3840) caps.video4k60 else caps.video1080p60
        return if (ok) 60 else 30
    }

    private fun previewSize(c: CameraCharacteristics): Size {
        val sizes = map(c).getOutputSizes(SurfaceTexture::class.java).orEmpty()
        val wide = settings.mode == CaptureMode.VIDEO || settings.aspect == AspectMode.R16_9
        val ratio = if (wide) 16f / 9f else 4f / 3f
        return sizes.filter { abs(it.width.toFloat() / it.height - ratio) < 0.02f && it.width <= 1920 }
            .maxByOrNull { it.width * it.height } ?: Size(1280, 720)
    }

    private fun photoSize(c: CameraCharacteristics): Size {
        if (settings.highRes) highResSize(c)?.let { if (!it.second) return it.first }
        val sizes = map(c).getOutputSizes(ImageFormat.JPEG).orEmpty()
        // 12.5 MP (binning): el mayor 4:3 que no supere 17 MP
        return sizes.filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.02f && it.width.toLong() * it.height < 17_000_000L }
            .maxByOrNull { it.width * it.height }
            ?: sizes.maxByOrNull { it.width * it.height } ?: Size(4000, 3000)
    }

    private fun maxResolutionPhoto(): Boolean {
        val c = chars ?: return false
        return settings.mode != CaptureMode.VIDEO && settings.highRes && highResSize(c)?.second == true
    }

    private fun newJpegReader(size: Size): ImageReader =
        ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 4).apply {
            setOnImageAvailableListener({ reader ->
                val image = try { reader.acquireNextImage() } catch (e: Exception) { null }
                if (image != null) {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    image.close()
                    listener.onPhoto(bytes, settings)
                }
            }, handler)
        }

    private fun createSession(forRecording: Boolean = false, onReady: (() -> Unit)? = null) {
        val camera = device ?: return
        val c = chars ?: return
        val st = texture ?: return
        val preview = previewSurface ?: return
        val gen = ++generation
        val isVideo = settings.mode == CaptureMode.VIDEO

        try { session?.stopRepeating() } catch (_: Exception) {}

        val size = if (isVideo) videoSize().let { if (it.width > 1920) Size(1920, 1080) else it } else previewSize(c)
        st.setDefaultBufferSize(size.width, size.height)
        listener.onPreviewSize(size.width, size.height)

        val oldJpeg = jpegReader
        val oldRaw = rawReader
        rawImage?.close(); rawImage = null
        rawResult = null
        rawReader = null
        pendingPhotos = 0

        jpegReader = newJpegReader(if (isVideo) Size(1920, 1080) else photoSize(c))
        if (!isVideo && settings.raw && caps.raw && !settings.highRes) {
            val rawSize = map(c).getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width * it.height }
            if (rawSize != null) {
                rawReader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2).apply {
                    setOnImageAvailableListener({ reader ->
                        val image = try { reader.acquireNextImage() } catch (e: Exception) { null }
                        if (image != null) { rawImage?.close(); rawImage = image; writeRawIfReady() }
                    }, handler)
                }
            }
        }

        val surfaces = mutableListOf(preview, jpegReader!!.surface)
        rawReader?.let { surfaces.add(it.surface) }
        if (forRecording) recorderSurface?.let { surfaces.add(it) }

        val config = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            surfaces.map { OutputConfiguration(it) },
            executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    oldJpeg?.close()
                    oldRaw?.close()
                    if (gen != generation) return
                    session = s
                    applyRepeating()
                    onReady?.invoke()
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    oldJpeg?.close()
                    oldRaw?.close()
                    if (forRecording) abortRecording()
                    listener.onError("El sensor no admite esta combinación")
                }
            },
        )
        try {
            camera.createCaptureSession(config)
        } catch (e: Exception) {
            if (forRecording) abortRecording()
            listener.onError("No se pudo configurar: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- peticiones

    private fun usesManualExposure(): Boolean =
        caps.manualSensor && settings.manualAllowed && settings.priority != Priority.A

    private fun sensorRect(nx: Float, ny: Float, fraction: Float): MeteringRectangle? {
        val c = chars ?: return null
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        // De coordenadas de pantalla (vertical) a coordenadas del sensor (apaisado)
        var sx = if (orientation == 270) 1f - ny else ny
        var sy = 1f - nx
        sx = sx.coerceIn(0f, 1f)
        sy = sy.coerceIn(0f, 1f)
        val half = (active.width() * fraction / 2).toInt()
        val cx = (sx * active.width()).toInt()
        val cy = (sy * active.height()).toInt()
        val r = Rect(
            (cx - half).coerceIn(0, active.width() - 2),
            (cy - half).coerceIn(0, active.height() - 2),
            (cx + half).coerceIn(1, active.width() - 1),
            (cy + half).coerceIn(1, active.height() - 1),
        )
        return MeteringRectangle(r, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    /** Ganancias aproximadas para una temperatura de color en Kelvin. */
    private fun gainsFor(kelvin: Int): RggbChannelVector {
        fun rgb(k: Int): Triple<Double, Double, Double> {
            val t = k / 100.0
            val r = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
            val g = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
            val b = if (t >= 66) 255.0 else if (t <= 19) 1.0 else 138.5177312231 * ln(t - 10) - 305.0447927307
            return Triple(r.coerceIn(1.0, 255.0), g.coerceIn(1.0, 255.0), b.coerceIn(1.0, 255.0))
        }
        val ref = rgb(5500)
        val cur = rgb(kelvin)
        val green = ref.second / cur.second
        val red = (2.0 * (ref.first / cur.first) / green).coerceIn(1.0, 4.0).toFloat()
        val blue = (1.7 * (ref.third / cur.third) / green).coerceIn(1.0, 4.0).toFloat()
        return RggbChannelVector(red, 1f, 1f, blue)
    }

    private fun fpsRange(target: Int): Range<Int>? {
        val ranges = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        return ranges.filter { it.upper == target }.maxByOrNull { it.lower }
    }

    private fun configure(b: CaptureRequest.Builder, still: Boolean) {
        val c = chars ?: return
        val s = settings
        val video = s.mode == CaptureMode.VIDEO

        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        val zoomRange = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        if (zoomRange != null) {
            // Si se abrió el gran angular por separado, su 1x equivale a 0.6x
            val ratio = if (openId == backWideId) s.zoom / 0.6f else s.zoom
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio.coerceIn(zoomRange.lower, zoomRange.upper))
        }

        // Exposición
        if (usesManualExposure()) {
            var shutter = if (s.priority == Priority.I) softShutter else s.shutterNs
            var iso = if (s.priority == Priority.S) softIso else s.iso
            shutter = shutter.coerceIn(caps.shutterMin, caps.shutterMax)
            if (video) shutter = minOf(shutter, 1_000_000_000L / videoFps())
            if (!still && !video && shutter > 125_000_000L) {
                // La vista previa no baja de 8 fps; se compensa con ISO
                iso = (iso * (shutter / 125_000_000.0)).toInt()
                shutter = 125_000_000L
            }
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutter)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso.coerceIn(caps.isoMin, caps.isoMax))
            val frame = if (video) 1_000_000_000L / videoFps() else maxOf(33_333_333L, shutter)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frame)
            val flash = if (s.flash == FlashMode.TORCH || (still && s.flash == FlashMode.ON))
                CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
            b.set(CaptureRequest.FLASH_MODE, flash)
        } else {
            val wanted = when (s.flash) {
                FlashMode.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                FlashMode.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                else -> CameraMetadata.CONTROL_AE_MODE_ON
            }
            val aeModes = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: IntArray(0)
            val aeMode = if (wanted in aeModes) wanted else CameraMetadata.CONTROL_AE_MODE_ON
            b.set(CaptureRequest.CONTROL_AE_MODE, if (video) CameraMetadata.CONTROL_AE_MODE_ON else aeMode)
            b.set(CaptureRequest.FLASH_MODE,
                if (s.flash == FlashMode.TORCH) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
            val step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
            val range = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            if (range != null && step > 0f) {
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    Math.round(s.ev / step).coerceIn(range.lower, range.upper))
            }
            b.set(CaptureRequest.CONTROL_AE_LOCK, s.aeLock || focusLocked)
            if (video) fpsRange(videoFps())?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }
        b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
            if (s.antiBandingHz == 60) CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_60HZ
            else CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_50HZ)

        if (video) {
            val modes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
            if (CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in modes) {
                b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
            }
        }

        // Balance de blancos
        val kelvin = s.kelvin
        if (kelvin != null && s.manualAllowed && caps.manualSensor) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, gainsFor(kelvin))
            lastTransform?.let { b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, it) }
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }

        // Enfoque
        val manualFocus = s.focusDiopters
        val afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        if (manualFocus != null && s.manualAllowed && caps.minFocus > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, manualFocus.coerceIn(0f, caps.minFocus))
        } else if (afModes.size > 1) {
            val mode = when {
                focusRegion != null || focusLocked -> CameraMetadata.CONTROL_AF_MODE_AUTO
                video -> CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else -> CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            b.set(CaptureRequest.CONTROL_AF_MODE, mode)
        }

        // Regiones de enfoque y medición
        val tap = focusRegion
        val region = if (tap != null) sensorRect(tap.first, tap.second, 0.12f) else when (s.metering) {
            Metering.MATRIX -> null
            Metering.CENTER -> sensorRect(0.5f, 0.5f, 0.4f)
            Metering.SPOT -> sensorRect(0.5f, 0.5f, 0.08f)
        }
        if (region != null) {
            if ((c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0)
                b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
            if (tap != null && (c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0)
                b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
        }

        if (s.hdr && caps.hdr && !usesManualExposure()) {
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
            b.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_HDR)
        }

        if (still) {
            val edges = c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
            val edge = when {
                s.sharpness < -1 -> CameraMetadata.EDGE_MODE_OFF
                s.sharpness > 1 -> CameraMetadata.EDGE_MODE_HIGH_QUALITY
                else -> CameraMetadata.EDGE_MODE_FAST
            }
            if (edge in edges) b.set(CaptureRequest.EDGE_MODE, edge)
        }
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
            if (!usesManualExposure()) {
                meteredProduct = exposure.toDouble() * iso
                softShutter = exposure
                softIso = iso
            }
            if (settings.kelvin == null) result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { lastTransform = it }
            val now = System.currentTimeMillis()
            if (now - lastReport > 200) {
                lastReport = now
                val aperture = result.get(CaptureResult.LENS_APERTURE) ?: 0f
                val live = if (usesManualExposure()) LiveExposure(
                    if (settings.priority == Priority.I) softShutter else settings.shutterNs,
                    if (settings.priority == Priority.S) softIso else settings.iso,
                    aperture,
                ) else LiveExposure(exposure, iso, aperture)
                listener.onExposure(live)
            }
        }
    }

    private fun applyRepeating() {
        val camera = device ?: return
        val s = session ?: return
        val preview = previewSurface ?: return
        try {
            val template = if (recording) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            val b = camera.createCaptureRequest(template)
            b.addTarget(preview)
            if (recording) recorderSurface?.let { b.addTarget(it) }
            configure(b, still = false)
            s.setRepeatingRequest(b.build(), previewCallback, handler)
        } catch (e: Exception) {
            Log.w("CameraEngine", "repeating", e)
        }
    }

    /** Lazo de auto exposición para S e I, alimentado por el brillo medio del visor (0..1, lineal). */
    fun onLuminance(mean: Float) = handler.post {
        if (!usesManualExposure() || settings.priority == Priority.M || settings.aeLock || focusLocked) return@post
        val target = 0.18f * 2f.pow(settings.ev)
        val error = (ln(target / mean.coerceAtLeast(0.002f)) / ln(2f)).coerceIn(-3f, 3f)
        if (abs(error) < 0.15f) return@post
        val factor = 2.0.pow(error * 0.35)
        if (settings.priority == Priority.S) {
            softIso = (softIso * factor).toInt().coerceIn(caps.isoMin, caps.isoMax)
        } else {
            softShutter = (softShutter * factor).toLong().coerceIn(caps.shutterMin, minOf(caps.shutterMax, 500_000_000L))
        }
        applyRepeating()
    }

    // ---------------------------------------------------------------- enfoque

    fun focusAt(nx: Float, ny: Float, lock: Boolean) = handler.post {
        focusRegion = nx to ny
        focusLocked = lock
        applyRepeating()
        trigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        trigger(CameraMetadata.CONTROL_AF_TRIGGER_START)
    }

    fun clearFocus() = handler.post {
        trigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        focusRegion = null
        focusLocked = false
        applyRepeating()
    }

    private fun trigger(value: Int) {
        val camera = device ?: return
        val s = session ?: return
        val preview = previewSurface ?: return
        try {
            val b = camera.createCaptureRequest(if (recording) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(preview)
            if (recording) recorderSurface?.let { b.addTarget(it) }
            configure(b, still = false)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, value)
            s.capture(b.build(), previewCallback, handler)
        } catch (e: Exception) {
            Log.w("CameraEngine", "trigger", e)
        }
    }

    // ---------------------------------------------------------------- foto

    private fun jpegOrientation(): Int {
        val c = chars ?: return 90
        val sensor = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val front = c.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT
        return if (front) (sensor - rotation + 360) % 360 else (sensor + rotation) % 360
    }

    fun takePhoto() = handler.post {
        if (maxResolutionPhoto()) takeMaxResolution() else captureStill()
    }

    fun setBurst(active: Boolean) = handler.post {
        val start = active && !burstActive
        burstActive = active
        if (start && !maxResolutionPhoto()) captureStill()
    }

    private fun captureStill() {
        val camera = device ?: return
        val s = session ?: return
        val reader = jpegReader ?: return
        if (pendingPhotos >= 2) return
        try {
            val template = if (recording) CameraDevice.TEMPLATE_VIDEO_SNAPSHOT else CameraDevice.TEMPLATE_STILL_CAPTURE
            val b = camera.createCaptureRequest(template)
            b.addTarget(reader.surface)
            rawReader?.let { b.addTarget(it.surface) }
            if (recording) {
                previewSurface?.let { b.addTarget(it) }
                recorderSurface?.let { b.addTarget(it) }
            }
            configure(b, still = true)
            b.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
            b.set(CaptureRequest.JPEG_QUALITY, 97.toByte())
            pendingPhotos++
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    pendingPhotos--
                    if (rawReader != null) { rawResult = result; writeRawIfReady() }
                    if (burstActive) captureStill()
                }

                override fun onCaptureFailed(cs: CameraCaptureSession, request: CaptureRequest, failure: android.hardware.camera2.CaptureFailure) {
                    pendingPhotos--
                    listener.onError("La captura falló")
                }
            }, handler)
        } catch (e: Exception) {
            listener.onError("No se pudo capturar: ${e.message}")
        }
    }

    private fun writeRawIfReady() {
        val c = chars ?: return
        val result = rawResult ?: return
        val image = rawImage ?: return
        rawResult = null
        rawImage = null
        try {
            DngCreator(c, result).use { creator ->
                creator.setOrientation(when (jpegOrientation()) {
                    90 -> 6
                    180 -> 3
                    270 -> 8
                    else -> 1
                })
                listener.onRaw { out -> creator.writeImage(out, image) }
            }
        } catch (e: Exception) {
            listener.onError("No se pudo guardar el DNG: ${e.message}")
        } finally {
            image.close()
        }
    }

    /** 50 MP en modo de resolución máxima: sesión propia sin vista previa y vuelta a la normal. */
    private fun takeMaxResolution() {
        val camera = device ?: return
        val c = chars ?: return
        val size = highResSize(c)?.first ?: return
        if (pendingPhotos > 0) return
        pendingPhotos++
        generation++
        try { session?.stopRepeating() } catch (_: Exception) {}
        val reader = newJpegReader(size)
        fun restore() {
            pendingPhotos = 0
            handler.postDelayed({ reader.close() }, 1500)
            createSession()
        }
        try {
            val output = OutputConfiguration(reader.surface)
            output.addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            camera.createCaptureSession(SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, listOf(output), executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        try {
                            val b = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                            b.addTarget(reader.surface)
                            configure(b, still = true)
                            b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                            b.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
                            b.set(CaptureRequest.JPEG_QUALITY, 97.toByte())
                            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureSequenceCompleted(cs: CameraCaptureSession, sequenceId: Int, frameNumber: Long) {
                                    handler.postDelayed({ restore() }, 300)
                                }
                            }, handler)
                        } catch (e: Exception) {
                            listener.onError("50 MP falló: ${e.message}")
                            restore()
                        }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        listener.onError("HyperOS rechazó la sesión de 50 MP")
                        restore()
                    }
                },
            ))
        } catch (e: Exception) {
            listener.onError("50 MP no disponible: ${e.message}")
            restore()
        }
    }

    // ---------------------------------------------------------------- video

    /** El motor queda dueño de [fd] y lo cierra al terminar. */
    fun startRecording(fd: ParcelFileDescriptor, withAudio: Boolean) = handler.post {
        if (recording || device == null) { fd.close(); listener.onRecording(false); return@post }
        try {
            val size = videoSize()
            val fps = videoFps()
            val r = MediaRecorder(context)
            recorder = r
            videoFd = fd
            if (withAudio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setOutputFile(fd.fileDescriptor)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.HEVC)
            r.setVideoSize(size.width, size.height)
            r.setVideoFrameRate(fps)
            val base = if (size.width == 3840) 48_000_000 else 16_000_000
            r.setVideoEncodingBitRate(if (fps == 60) base * 3 / 2 else base)
            if (withAudio) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(192_000)
                r.setAudioSamplingRate(48_000)
                r.setAudioChannels(2)
            }
            r.setOrientationHint(jpegOrientation())
            r.prepare()
            recorderSurface = r.surface
            createSession(forRecording = true) {
                try {
                    recording = true
                    applyRepeating()
                    r.start()
                    listener.onRecording(true)
                } catch (e: Exception) {
                    recording = false
                    abortRecording()
                    listener.onError("No se pudo grabar: ${e.message}")
                    createSession()
                }
            }
        } catch (e: Exception) {
            if (videoFd == null) fd.close()
            abortRecording()
            listener.onError("No se pudo preparar el video: ${e.message}")
        }
    }

    private fun abortRecording() {
        recorder?.release(); recorder = null
        recorderSurface = null
        videoFd?.close(); videoFd = null
        recording = false
        listener.onRecording(false)
    }

    fun pauseRecording(pause: Boolean) = handler.post {
        if (recording) try {
            if (pause) recorder?.pause() else recorder?.resume()
        } catch (e: Exception) {
            listener.onError("No se pudo pausar")
        }
    }

    fun stopRecording() = handler.post { if (recording) stopRecordingInternal(restart = true) }

    private fun stopRecordingInternal(restart: Boolean) {
        recording = false
        try { session?.stopRepeating() } catch (_: Exception) {}
        try {
            recorder?.stop()
        } catch (e: Exception) {
            listener.onError("Grabación demasiado corta")
        }
        recorder?.release(); recorder = null
        recorderSurface = null
        videoFd?.close(); videoFd = null
        listener.onRecording(false)
        listener.onVideoSaved()
        if (restart) createSession()
    }
}
