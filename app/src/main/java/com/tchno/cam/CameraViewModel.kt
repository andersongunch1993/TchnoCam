package com.tchno.cam

import android.app.Application
import android.graphics.SurfaceTexture
import android.media.MediaActionSound
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

class CameraViewModel(app: Application) : AndroidViewModel(app), CameraEngine.Listener {

    private val _state = MutableStateFlow(CameraUiState())
    val state = _state.asStateFlow()
    private val ui get() = _state.value

    private val engine = CameraEngine(app, this)
    private val saver = MediaSaver(app)
    val presets = PresetsRepository(app)
    private val io = Executors.newSingleThreadExecutor()
    private val sound = MediaActionSound()

    // Estado de alta frecuencia: fuera del StateFlow para no recomponer toda la pantalla
    var previewSize by mutableStateOf(1440 to 1080)
        private set
    var histogram by mutableStateOf(FloatArray(64))
        private set
    var overlay by mutableStateOf<ImageBitmap?>(null)
        private set
    var meterOffset by mutableStateOf(0f)
        private set
    var backdrop by mutableStateOf<ImageBitmap?>(null)
        private set

    private var recordingJob: Job? = null
    private var captureJob: Job? = null
    private var messageJob: Job? = null
    private var videoUri: Uri? = null

    init { refreshCaptures() }

    // ---------------------------------------------------------------- cámara

    fun setTexture(st: SurfaceTexture?) { engine.setTexture(st) }
    fun resume() { engine.update(ui.settings); engine.resume() }
    fun pause() {
        captureJob?.cancel()
        _state.update { it.copy(countdown = 0) }
        engine.setBurst(false)
        engine.pause()
    }

    fun change(transform: (CameraSettings) -> CameraSettings) {
        _state.update { it.copy(settings = transform(it.settings)) }
        engine.update(ui.settings)
    }

    fun edit(transform: (CameraUiState) -> CameraUiState) = _state.update(transform)

    fun setMode(mode: CaptureMode) {
        if (ui.recording || mode == ui.settings.mode) return
        _state.update { it.copy(activeDial = null, zoomDialOpen = false, afLocked = false, focusX = -1f) }
        engine.clearFocus()
        change { it.copy(mode = mode) }
    }

    fun swipeMode(direction: Int) {
        val next = (ui.settings.mode.ordinal + direction).coerceIn(0, CaptureMode.entries.lastIndex)
        setMode(CaptureMode.entries[next])
    }

    fun openDial(dial: Dial) {
        if (dial != Dial.EV) {
            if (!ui.caps.manualSensor) return show("El sensor no expone control manual")
            if (ui.settings.mode == CaptureMode.FOTO) setMode(CaptureMode.PRO)
        }
        // Tocar SS o ISO activa la prioridad correspondiente
        val p = ui.settings.priority
        if (dial == Dial.SS && (p == Priority.A || p == Priority.I)) {
            setPriority(if (p == Priority.I) Priority.M else Priority.S)
        }
        if (dial == Dial.ISO && (p == Priority.A || p == Priority.S)) {
            setPriority(if (p == Priority.S) Priority.M else Priority.I)
        }
        _state.update { it.copy(activeDial = if (it.activeDial == dial) null else dial) }
    }

    fun setPriority(p: Priority) {
        val live = ui.live
        change {
            // Parte de la exposición medida para que no haya un salto brusco
            it.copy(
                priority = p,
                shutterNs = if (it.priority == Priority.A && live.shutterNs > 0) live.shutterNs else it.shutterNs,
                iso = if (it.priority == Priority.A && live.iso > 0) live.iso else it.iso,
            )
        }
    }

    fun cyclePriority() {
        if (!ui.caps.manualSensor) return show("El sensor no expone control manual")
        if (ui.settings.mode == CaptureMode.FOTO) setMode(CaptureMode.PRO)
        val order = listOf(Priority.A, Priority.S, Priority.I, Priority.M)
        setPriority(order[(order.indexOf(ui.settings.priority) + 1) % order.size])
    }

    fun setZoom(zoom: Float) {
        change { it.copy(zoom = zoom.coerceIn(ui.caps.zoomMin, ui.caps.zoomMax), front = false) }
    }

    fun toggleAeLock() {
        change { it.copy(aeLock = !it.aeLock) }
        show(if (ui.settings.aeLock) "AE-L activado" else "AE-L desactivado")
    }

    fun focusTap(x: Float, y: Float, lock: Boolean) {
        _state.update { it.copy(focusX = x, focusY = y, afLocked = lock, focusPulse = it.focusPulse + 1, activeDial = null) }
        engine.focusAt(x, y, lock)
        captureJobForFocus?.cancel()
        if (!lock) captureJobForFocus = viewModelScope.launch {
            delay(4000)
            _state.update { it.copy(focusX = -1f) }
            engine.clearFocus()
        }
    }

    private var captureJobForFocus: Job? = null

    // ---------------------------------------------------------------- disparo

    fun shutter() {
        if (ui.settings.mode == CaptureMode.VIDEO) {
            if (ui.recording) engine.stopRecording() else startVideo()
            return
        }
        if (captureJob?.isActive == true) {
            captureJob?.cancel()
            _state.update { it.copy(countdown = 0) }
            return show("Secuencia cancelada")
        }
        captureJob = viewModelScope.launch {
            for (n in ui.timerSeconds downTo 1) {
                _state.update { it.copy(countdown = n) }
                delay(1000)
            }
            _state.update { it.copy(countdown = 0) }
            val shots = ui.intervalShots.coerceAtLeast(1)
            repeat(shots) { i ->
                snap()
                if (i < shots - 1) delay(ui.intervalSeconds * 1000L)
            }
        }
    }

    /** Foto inmediata; también se usa durante la grabación. */
    fun snap() {
        _state.update { it.copy(curtain = it.curtain + 1) }
        if (!ui.recording) sound.play(MediaActionSound.SHUTTER_CLICK)
        engine.takePhoto()
    }

    fun burst(active: Boolean) {
        if (ui.settings.mode == CaptureMode.VIDEO) return
        if (active && ui.settings.highRes) return show("La ráfaga no está disponible a 50M")
        engine.setBurst(active)
    }

    private var hasAudio = false
    fun setAudioAllowed(allowed: Boolean) { hasAudio = allowed }

    private fun startVideo() {
        val (uri, fd) = saver.newVideo() ?: return show("No se pudo crear el archivo")
        videoUri = uri
        _state.update { it.copy(activeDial = null, drawerOpen = false) }
        sound.play(MediaActionSound.START_VIDEO_RECORDING)
        engine.startRecording(fd, hasAudio)
    }

    fun togglePause() {
        val pause = !ui.paused
        engine.pauseRecording(pause)
        _state.update { it.copy(paused = pause) }
    }

    // ---------------------------------------------------------------- presets

    fun applyPreset(slot: Int) = viewModelScope.launch {
        val p = presets.load(slot)
        val c = ui.caps
        _state.update { it.copy(presetsOpen = false, activeDial = null) }
        change {
            p.settings.copy(
                front = false,
                shutterNs = p.settings.shutterNs.coerceIn(c.shutterMin, c.shutterMax),
                iso = p.settings.iso.coerceIn(c.isoMin, c.isoMax),
                zoom = p.settings.zoom.coerceIn(c.zoomMin, c.zoomMax),
                raw = p.settings.raw && c.raw,
                highRes = p.settings.highRes && c.highRes,
                watermark = it.watermark, aspect = it.aspect, video4k = it.video4k, fps = it.fps,
            )
        }
        show(p.name)
    }

    fun savePreset(slot: Int) = viewModelScope.launch {
        presets.save(slot, ui.settings)
        _state.update { it.copy(presetsOpen = false) }
        show("Guardado en C$slot")
    }

    // ---------------------------------------------------------------- varios

    fun show(message: String) {
        messageJob?.cancel()
        _state.update { it.copy(message = message) }
        messageJob = viewModelScope.launch {
            delay(2200)
            _state.update { it.copy(message = null) }
        }
    }

    fun onDeviceRotation(deg: Int) {
        if (deg != ui.deviceRotation) {
            _state.update { it.copy(deviceRotation = deg) }
            engine.setRotation(deg)
        }
    }

    fun onRoll(roll: Float) {
        if (kotlin.math.abs(roll - ui.roll) > 0.3f) _state.update { it.copy(roll = roll) }
    }

    fun onFrame(result: FrameResult) {
        histogram = result.histogram
        meterOffset = (kotlin.math.ln(result.meanLinear.coerceAtLeast(0.002f) / 0.18f) / kotlin.math.ln(2f)).coerceIn(-3f, 3f)
        overlay = result.overlay?.asImageBitmap()
        backdrop = result.backdrop.asImageBitmap()
        engine.onLuminance(result.meanLinear)
    }

    fun refreshCaptures() = viewModelScope.launch {
        val list = withContext(Dispatchers.IO) { saver.list() }
        _state.update { it.copy(captures = list) }
    }

    private fun background(block: () -> Unit) {
        io.execute {
            try {
                block()
                refreshCaptures()
            } catch (e: Exception) {
                onError("No se pudo guardar: ${e.message}")
            }
        }
    }

    // ---------------------------------------------------------------- CameraEngine.Listener

    override fun onCapabilities(caps: Capabilities) { _state.update { it.copy(caps = caps) } }
    override fun onPreviewSize(width: Int, height: Int) { previewSize = width to height }
    override fun onExposure(live: LiveExposure) { _state.update { it.copy(live = live) } }
    override fun onPhoto(jpeg: ByteArray, settings: CameraSettings) = background { saver.savePhoto(jpeg, settings) }

    // El DNG se escribe en el hilo de cámara: la imagen se cierra al volver
    override fun onRaw(writer: (java.io.OutputStream) -> Unit) {
        saver.saveRaw(writer)
    }

    override fun onRecording(active: Boolean) {
        viewModelScope.launch {
            recordingJob?.cancel()
            _state.update { it.copy(recording = active, paused = false, recordSeconds = 0) }
            if (active) {
                recordingJob = viewModelScope.launch {
                    while (true) {
                        delay(1000)
                        _state.update { if (it.paused) it else it.copy(recordSeconds = it.recordSeconds + 1) }
                    }
                }
            } else {
                // Si la preparación falló, se descarta la entrada vacía
                videoUri?.let { uri -> background { saver.finishVideo(uri) } }
                videoUri = null
            }
        }
    }

    override fun onVideoSaved() {
        sound.play(MediaActionSound.STOP_VIDEO_RECORDING)
    }

    override fun onError(message: String) {
        viewModelScope.launch { show(message) }
    }

    override fun onCleared() {
        engine.release()
        sound.release()
        io.shutdown()
    }
}
