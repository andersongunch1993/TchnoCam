package com.tchno.cam

import android.net.Uri
import kotlin.math.roundToInt

enum class CaptureMode(val label: String) { FOTO("FOTO"), PRO("PRO"), VIDEO("VIDEO") }
enum class Priority { A, S, I, M }
enum class FlashMode { OFF, AUTO, ON, TORCH }
enum class Zebra(val label: String, val threshold: Int) { OFF("Apagado", 256), P95("95%", 242), P100("100%", 253) }
enum class AspectMode(val label: String) { R4_3("4:3"), R16_9("16:9"), R1_1("1:1") }
enum class Metering(val label: String) { MATRIX("Matricial"), CENTER("Central"), SPOT("Puntual") }
enum class Dial { EV, SS, ISO, WB, AF }

/** Todo lo que el motor necesita para configurar la cámara. Es inmutable. */
data class CameraSettings(
    val mode: CaptureMode = CaptureMode.FOTO,
    val front: Boolean = false,
    val zoom: Float = 1f,
    val priority: Priority = Priority.A,
    val ev: Float = 0f,
    val shutterNs: Long = 8_000_000L,
    val iso: Int = 400,
    /** null = balance de blancos automático */
    val kelvin: Int? = null,
    /** null = autofoco */
    val focusDiopters: Float? = null,
    val flash: FlashMode = FlashMode.OFF,
    val hdr: Boolean = false,
    val highRes: Boolean = false,
    val raw: Boolean = false,
    val aspect: AspectMode = AspectMode.R4_3,
    val video4k: Boolean = false,
    val fps: Int = 30,
    val metering: Metering = Metering.MATRIX,
    val antiBandingHz: Int = 50,
    val aeLock: Boolean = false,
    val filterIntensity: Int = 100,
    val saturation: Int = 0,
    val contrast: Int = 0,
    val sharpness: Int = 0,
    val watermark: Boolean = false,
) {
    /** Cambios en esta clave obligan a recrear la sesión; el resto solo actualiza la petición. */
    fun sessionKey(): String {
        val video = mode == CaptureMode.VIDEO
        return if (video) "V|$front|$video4k|$fps" else "P|$front|$highRes|$raw|${aspect == AspectMode.R16_9}"
    }

    val manualAllowed: Boolean get() = mode != CaptureMode.FOTO
}

/** Capacidades reales que HyperOS expone a apps de terceros, leídas en el arranque. */
data class Capabilities(
    val isoMin: Int = 100,
    val isoMax: Int = 6400,
    val shutterMin: Long = 125_000L,
    val shutterMax: Long = 1_000_000_000L,
    val evMin: Float = -2f,
    val evMax: Float = 2f,
    val zoomMin: Float = 1f,
    val zoomMax: Float = 10f,
    val minFocus: Float = 0f,
    val manualSensor: Boolean = false,
    val raw: Boolean = false,
    val highRes: Boolean = false,
    val hdr: Boolean = false,
    val video4k30: Boolean = false,
    val video4k60: Boolean = false,
    val video1080p60: Boolean = false,
    val ultraWide: Boolean = false,
    val mainMegapixels: Float = 12.5f,
    val report: String = "",
)

data class LiveExposure(val shutterNs: Long = 0L, val iso: Int = 0, val aperture: Float = 0f)

data class CaptureItem(
    val uri: Uri,
    val isVideo: Boolean,
    val dateMillis: Long,
    val name: String,
)

data class CameraUiState(
    val settings: CameraSettings = CameraSettings(),
    val caps: Capabilities = Capabilities(),
    val live: LiveExposure = LiveExposure(),
    val zebra: Zebra = Zebra.OFF,
    val histogramOn: Boolean = true,
    val peaking: Boolean = false,
    val gridOn: Boolean = true,
    val levelOn: Boolean = true,
    val volumeShutter: Boolean = true,
    val timerSeconds: Int = 0,
    val intervalShots: Int = 0,
    val intervalSeconds: Int = 3,
    val activeDial: Dial? = null,
    val drawerOpen: Boolean = false,
    val presetsOpen: Boolean = false,
    val filtersOpen: Boolean = false,
    val settingsOpen: Boolean = false,
    val zoomDialOpen: Boolean = false,
    val controlsHidden: Boolean = false,
    val countdown: Int = 0,
    val recording: Boolean = false,
    val paused: Boolean = false,
    val recordSeconds: Int = 0,
    val curtain: Int = 0,
    val afLocked: Boolean = false,
    val focusX: Float = -1f,
    val focusY: Float = -1f,
    val focusPulse: Int = 0,
    val roll: Float = 0f,
    val deviceRotation: Int = 0,
    val captures: List<CaptureItem> = emptyList(),
    val galleryOpen: Boolean = false,
    val message: String? = null,
)

fun formatShutter(ns: Long): String {
    if (ns <= 0L) return "--"
    val s = ns / 1_000_000_000.0
    if (s >= 0.4) return if (s >= 10) "${s.roundToInt()}s" else "%.1fs".format(s)
    val d = (1.0 / s).roundToInt()
    return if (d >= 1000) "1/${"%.1f".format(d / 1000.0).removeSuffix(".0").removeSuffix(",0")}k" else "1/$d"
}

fun formatEv(ev: Float): String = if (ev > 0.05f) "+%.1f".format(ev) else "%.1f".format(ev)

/** Equivalente en 35 mm usado en toda la interfaz (1x = 23 mm). */
fun equivalentMm(zoom: Float): Int = (23f * zoom).roundToInt()
