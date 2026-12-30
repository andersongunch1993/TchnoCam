package com.tchno.cam

import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun CameraScreen(vm: CameraViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var previewBounds by remember { mutableStateOf(Rect.Zero) }
    val backdrop = remember { BackdropSource({ vm.backdrop }, { previewBounds }) }

    // Rotación de iconos por el camino más corto
    var target by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.deviceRotation) {
        val delta = ((-state.deviceRotation - target) % 360f + 540f) % 360f - 180f
        target += delta
    }
    val rotation = animateFloatAsState(target, spring(dampingRatio = 0.85f, stiffness = 300f), label = "rot")

    val context = LocalContext.current
    val textureView = remember {
        TextureView(context).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = vm.setTexture(st)
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    vm.setTexture(null)
                    return true
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
    }

    // Filtro de color sobre el visor (solo foto)
    LaunchedEffect(state.settings.saturation, state.settings.contrast, state.settings.filterIntensity, state.settings.mode) {
        val matrix = if (state.settings.mode == CaptureMode.VIDEO) null else filterMatrix(state.settings)
        textureView.setLayerType(View.LAYER_TYPE_HARDWARE,
            matrix?.let { m -> Paint().apply { colorFilter = ColorMatrixColorFilter(m) } })
    }

    // Bucle de análisis: ~12 fps, ~10 fps grabando 4K60 para contener la temperatura
    LaunchedEffect(Unit) {
        var frame: Bitmap? = null
        while (true) {
            val now = vm.state.value
            val heavy = now.recording && now.settings.video4k && now.settings.fps == 60
            delay(if (heavy) 90L else 70L)
            if (now.galleryOpen || !textureView.isAvailable || textureView.width == 0) continue
            val width = 270
            val height = width * textureView.height / textureView.width
            val bitmap = frame?.takeIf { it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { frame = it }
            textureView.getBitmap(bitmap)
            val result = withContext(Dispatchers.Default) { FrameAnalyzer.analyze(bitmap, now.zebra, now.peaking) }
            vm.onFrame(result)
        }
    }

    CompositionLocalProvider(LocalBackdrop provides backdrop, LocalIconRotation provides rotation) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding().coerceAtLeast(28.dp)
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val top = statusTop + 52.dp
            val plateTop = maxHeight - PlateHeight - navBottom
            val video = state.settings.mode == CaptureMode.VIDEO
            val ratio = if (video || state.settings.aspect == AspectMode.R16_9) 16f / 9f else 4f / 3f
            // En video el visor pasa por debajo de la placa; en foto cabe entero por encima
            val limit: Dp = if (video) maxHeight - top else plateTop - top
            var w = maxWidth
            var h = w * ratio
            if (h > limit) { h = limit; w = h / ratio }
            val left = (maxWidth - w) / 2
            val visibleBottom = minOf(top + h, plateTop)

            Box(
                Modifier.offset(left, top).size(w, h)
                    .onGloballyPositioned { previewBounds = it.boundsInRoot() },
            ) {
                AndroidView({ textureView }, Modifier.fillMaxSize())
                Viewfinder(state, vm)
                if (!video) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(16.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Palette.Plate))))
                }
                // Cortinilla del obturador
                val curtain = remember { Animatable(0f) }
                LaunchedEffect(state.curtain) {
                    if (state.curtain > 0 && !state.recording) {
                        curtain.snapTo(0.85f)
                        curtain.animateTo(0f, tween(180))
                    }
                }
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = curtain.value }.background(Color.Black))
            }

            val alpha by animateFloatAsState(if (state.controlsHidden) 0f else 1f, tween(180), label = "clean")
            // Con alpha 0 los controles se retiran del árbol para que no reciban toques
            if (alpha > 0.01f) {
                Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) {
                    TopBar(state, vm, Modifier.padding(top = statusTop).height(52.dp))

                    Box(Modifier.offset(y = top).fillMaxWidth().height(visibleBottom - top)) {
                        if (state.histogramOn && state.settings.mode != CaptureMode.FOTO) {
                            Histogram(vm, Modifier.align(Alignment.TopStart).padding(12.dp))
                        }
                        Reveal(
                            state.zoomDialOpen,
                            enter = fadeIn(tween(160)) + slideInVertically { it / 2 },
                            exit = fadeOut(tween(200)) + slideOutVertically { it / 2 },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) { ZoomDial(state) }
                        if (!state.settings.front) {
                            LensSelector(state, vm, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp))
                        }
                        var lastDial by remember { mutableStateOf(Dial.EV) }
                        state.activeDial?.let { lastDial = it }
                        Reveal(
                            state.activeDial != null,
                            enter = slideInHorizontally(spring(dampingRatio = 0.9f)) { it } + fadeIn(),
                            exit = slideOutHorizontally { it } + fadeOut(),
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
                        ) { ProDial(lastDial, state, vm) }
                    }

                    ActionPlate(state, vm, Modifier.align(Alignment.BottomCenter))

                    Reveal(
                        state.drawerOpen,
                        enter = slideInVertically(tween(220)) { -it / 2 } + fadeIn(tween(220)),
                        exit = slideOutVertically(tween(220)) { -it / 2 } + fadeOut(tween(220)),
                        modifier = Modifier.padding(top = top, start = 8.dp, end = 8.dp),
                    ) { Drawer(state, vm) }

                    Reveal(
                        state.presetsOpen,
                        enter = slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220)),
                        exit = fadeOut(tween(160)),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = PlateHeight + navBottom + 8.dp, end = 8.dp),
                    ) { Presets(vm) }

                    Reveal(
                        state.filtersOpen,
                        enter = slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(220)),
                        exit = fadeOut(tween(160)),
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = PlateHeight + navBottom + 8.dp),
                    ) { Filters(state, vm) }
                }
            }

            if (state.countdown > 0) {
                Mono("${state.countdown}", Modifier.align(Alignment.Center).rotated(), size = 96.sp, bold = true)
            }
            state.message?.let {
                FrostedTile(Modifier.align(Alignment.TopCenter).padding(top = top + 12.dp), RoundedCornerShape(12.dp)) {
                    Mono(it, Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            }
        }
    }

    if (state.settingsOpen) SettingsDialog(state, vm)
}

@Composable
private fun Viewfinder(state: CameraUiState, vm: CameraViewModel) {
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(state.focusPulse) {
        if (state.focusPulse > 0) {
            pulse.snapTo(1.35f)
            pulse.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 500f))
        }
    }
    vm.overlay?.let {
        Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.Low)
    }
    Canvas(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures(
                onDoubleTap = {
                    vm.edit { it.copy(controlsHidden = !it.controlsHidden, drawerOpen = false, presetsOpen = false, filtersOpen = false) }
                },
                onLongPress = { vm.focusTap(it.x / size.width, it.y / size.height, lock = true) },
                onTap = {
                    val s = vm.state.value
                    if (s.drawerOpen || s.presetsOpen || s.filtersOpen || s.activeDial != null) {
                        vm.edit { u -> u.copy(drawerOpen = false, presetsOpen = false, filtersOpen = false, activeDial = null) }
                    } else {
                        vm.focusTap(it.x / size.width, it.y / size.height, lock = false)
                    }
                },
            )
        },
    ) {
        if (state.settings.aspect == AspectMode.R1_1 && state.settings.mode != CaptureMode.VIDEO) {
            val bar = (size.height - size.width) / 2
            drawRect(Color.Black.copy(alpha = 0.75f), size = Size(size.width, bar))
            drawRect(Color.Black.copy(alpha = 0.75f), Offset(0f, size.height - bar), Size(size.width, bar))
        }
        if (state.controlsHidden) return@Canvas
        val line = Color.White.copy(alpha = 0.3f)
        val c = Offset(size.width / 2, size.height / 2)
        if (state.gridOn) {
            for (i in 1..2) {
                drawLine(line, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 1f)
                drawLine(line, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 1f)
            }
            val arm = 14.dp.toPx()
            drawLine(Color.White, c - Offset(arm, 0f), c + Offset(arm, 0f), 1.dp.toPx())
            drawLine(Color.White, c - Offset(0f, arm), c + Offset(0f, arm), 1.dp.toPx())
        }
        if (state.levelOn) {
            // Desviación respecto al múltiplo de 90° más cercano
            val tilt = state.roll - (state.roll / 90f).roundToInt() * 90f
            val level = abs(tilt) < 0.8f
            val color = if (level) Palette.Accent else Color.White.copy(alpha = 0.6f)
            val base = (state.roll / 90f).roundToInt() * 90f
            rotate(degrees = if (level) base else state.roll, pivot = c) {
                drawLine(color, c - Offset(110.dp.toPx(), 0f), c - Offset(44.dp.toPx(), 0f), 1.5.dp.toPx())
                drawLine(color, c + Offset(44.dp.toPx(), 0f), c + Offset(110.dp.toPx(), 0f), 1.5.dp.toPx())
            }
        }
        if (state.focusX >= 0f) {
            val p = Offset(state.focusX * size.width, state.focusY * size.height)
            val half = 36.dp.toPx() * pulse.value
            val corner = 16.dp.toPx()
            val color = if (state.afLocked) Palette.Accent else Color.White
            for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                val path = Path().apply {
                    moveTo(p.x + sx * half, p.y + sy * (half - corner))
                    lineTo(p.x + sx * half, p.y + sy * half)
                    lineTo(p.x + sx * (half - corner), p.y + sy * half)
                }
                drawPath(path, color, style = Stroke(2.dp.toPx()))
            }
        }
    }
    if (state.afLocked && state.focusX >= 0f && !state.controlsHidden) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Icon(
                Icons.Filled.Lock, "AF-L",
                Modifier.offset(maxWidth * state.focusX + 30.dp, maxHeight * state.focusY + 30.dp).size(18.dp).rotated(),
                Palette.Accent,
            )
        }
    }
}

@Composable
private fun TopBar(state: CameraUiState, vm: CameraViewModel, modifier: Modifier) {
    val s = state.settings
    Box(modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        Row(Modifier.align(Alignment.CenterStart), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            RoundButton(
                {
                    val next = FlashMode.entries[(s.flash.ordinal + 1) % FlashMode.entries.size]
                    vm.change { it.copy(flash = next) }
                    vm.show("Flash: ${next.name}")
                },
                size = 38.dp, fill = Color.Transparent, border = Color.Transparent,
            ) {
                val icon = when (s.flash) {
                    FlashMode.OFF -> Icons.Filled.FlashOff
                    FlashMode.AUTO -> Icons.Filled.FlashAuto
                    FlashMode.ON -> Icons.Filled.FlashOn
                    FlashMode.TORCH -> Icons.Filled.Highlight
                }
                Icon(icon, "Flash", Modifier.size(20.dp).rotated(), if (s.flash == FlashMode.OFF) Color.White else Palette.Accent)
            }
            Mono(
                "HDR",
                Modifier.clickable {
                    if (state.caps.hdr) vm.change { it.copy(hdr = !it.hdr) } else vm.show("El sensor no expone modo HDR")
                }.padding(8.dp).rotated(),
                color = if (s.hdr) Palette.Accent else if (state.caps.hdr) Color.White else Palette.Label, bold = true,
            )
        }

        Reveal(
            state.recording,
            enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val t = state.recordSeconds
            Box(Modifier.clip(CircleShape).background(Palette.Accent).padding(horizontal = 16.dp, vertical = 5.dp)) {
                Mono("%02d:%02d".format(t / 60, t % 60), Modifier.rotated(), size = 15.sp, bold = true)
            }
        }
        if (!state.recording) {
            RoundButton(
                { vm.edit { it.copy(drawerOpen = !it.drawerOpen, presetsOpen = false, filtersOpen = false) } },
                Modifier.align(Alignment.Center), size = 32.dp,
            ) { Icon(Icons.Filled.ExpandMore, "Ajustes rápidos", Modifier.rotate(if (state.drawerOpen) 180f else 0f), Color.White) }
        }

        Row(
            Modifier.align(Alignment.CenterEnd).clip(CircleShape).background(Palette.Charcoal).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (s.mode == CaptureMode.VIDEO) {
                Mono(
                    if (s.video4k) "4K" else "1080",
                    Modifier.clickable(enabled = !state.recording) {
                        if (state.caps.video4k30) vm.change { it.copy(video4k = !it.video4k) } else vm.show("4K no expuesto")
                    }.padding(8.dp).rotated(),
                )
                val ok60 = if (s.video4k) state.caps.video4k60 else state.caps.video1080p60
                Mono(
                    if (s.fps == 60 && ok60) "60" else "30",
                    Modifier.clickable(enabled = !state.recording) {
                        if (ok60) vm.change { it.copy(fps = if (it.fps == 60) 30 else 60) }
                        else vm.show("60 fps no expuesto a apps de terceros")
                    }.padding(8.dp).rotated(),
                )
            } else {
                val allowed = !s.front && (abs(s.zoom - 1f) < 0.05f || abs(s.zoom - 2f) < 0.05f)
                val high = s.highRes && state.caps.highRes
                Mono("12.5M", Modifier.clickable { vm.change { it.copy(highRes = false) } }.padding(8.dp).rotated(),
                    color = if (!high) Color.White else Palette.Label)
                Mono("/", color = Palette.Label)
                Mono(
                    "50M",
                    Modifier.clickable {
                        when {
                            !state.caps.highRes -> vm.show("HyperOS no expone 50 MP a esta app")
                            !allowed -> vm.show("50M solo en 1x y 2x")
                            else -> vm.change { it.copy(highRes = true) }
                        }
                    }.padding(8.dp).rotated(),
                    color = if (high) Color.White else Palette.Label,
                )
            }
        }
    }
}

@Composable
private fun Chip(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape).background(if (active) Palette.Accent else Palette.Charcoal)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
    ) { Mono(text, size = 11.sp) }
}

@Composable
private fun Section(label: String, content: @Composable () -> Unit) {
    Column {
        Mono(label, color = Palette.Label, size = 10.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) { content() }
    }
}

@Composable
private fun Drawer(state: CameraUiState, vm: CameraViewModel) {
    val s = state.settings
    FrostedTile(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { } }) {
        Column(Modifier.padding(14.dp), Arrangement.spacedBy(10.dp)) {
            Section("AUTOEXPOSICIÓN · MEDICIÓN") {
                Metering.entries.forEach { m -> Chip(m.label, s.metering == m) { vm.change { it.copy(metering = m) } } }
            }
            Section("ANTIPARPADEO") {
                listOf(50, 60).forEach { hz -> Chip("$hz Hz", s.antiBandingHz == hz) { vm.change { it.copy(antiBandingHz = hz) } } }
            }
            Section("ZEBRAS") {
                Zebra.entries.forEach { z -> Chip(z.label, state.zebra == z) { vm.edit { it.copy(zebra = z) } } }
            }
            Section("ASISTENTES") {
                Chip("Histograma", state.histogramOn) { vm.edit { it.copy(histogramOn = !it.histogramOn) } }
                Chip("Focus Peaking", state.peaking) { vm.edit { it.copy(peaking = !it.peaking) } }
                Chip("Marca de agua", s.watermark) { vm.change { it.copy(watermark = !it.watermark) } }
            }
            Section("RELACIÓN DE ASPECTO") {
                AspectMode.entries.forEach { a -> Chip(a.label, s.aspect == a) { vm.change { it.copy(aspect = a) } } }
            }
            Section("TEMPORIZADOR") {
                listOf(0, 3, 10).forEach { t -> Chip(if (t == 0) "No" else "${t}s", state.timerSeconds == t) { vm.edit { it.copy(timerSeconds = t) } } }
            }
            Section("RÁFAGA TEMPORIZADA · FOTOS") {
                listOf(0, 3, 5, 10, 30, 100).forEach { n -> Chip(if (n == 0) "No" else "$n", state.intervalShots == n) { vm.edit { it.copy(intervalShots = n) } } }
            }
            if (state.intervalShots > 0) Section("INTERVALO") {
                listOf(1, 3, 5, 10, 30).forEach { t -> Chip("${t}s", state.intervalSeconds == t) { vm.edit { it.copy(intervalSeconds = t) } } }
            }
            Chip("Configuración", false) { vm.edit { it.copy(settingsOpen = true, drawerOpen = false) } }
        }
    }
}

@Composable
private fun Presets(vm: CameraViewModel) {
    FrostedTile(Modifier.width(240.dp)) {
        Column(Modifier.padding(8.dp)) {
            vm.presets.names.forEachIndexed { i, name ->
                Box(
                    Modifier.fillMaxWidth().pointerInput(i) {
                        detectTapGestures(onTap = { vm.applyPreset(i) }, onLongPress = { vm.savePreset(i) })
                    }.padding(10.dp),
                ) { Mono(name) }
            }
            Mono("Mantener: guardar ajustes", Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Palette.Label, size = 9.sp)
        }
    }
}

@Composable
private fun Filters(state: CameraUiState, vm: CameraViewModel) {
    val s = state.settings
    FrostedTile(Modifier.width(290.dp)) {
        Column(Modifier.padding(14.dp)) {
            Mono("INTENSIDAD ${s.filterIntensity}", color = Palette.Label, size = 10.sp)
            Slider(
                s.filterIntensity.toFloat(), { v -> vm.change { it.copy(filterIntensity = v.roundToInt()) } },
                valueRange = 0f..100f,
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Palette.Accent),
            )
            Stepper("Saturación", s.saturation) { v -> vm.change { it.copy(saturation = v) } }
            Stepper("Contraste", s.contrast) { v -> vm.change { it.copy(contrast = v) } }
            Stepper("Nitidez", s.sharpness) { v -> vm.change { it.copy(sharpness = v) } }
            Box(Modifier.padding(top = 8.dp)) {
                Chip("Restablecer", false) {
                    vm.change { it.copy(filterIntensity = 100, saturation = 0, contrast = 0, sharpness = 0) }
                }
            }
        }
    }
}

@Composable
private fun Stepper(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Mono(label)
        Row(Modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            RoundButton({ onChange((value - 1).coerceAtLeast(-4)) }, size = 30.dp) { Mono("−") }
            Mono(if (value > 0) "+$value" else "$value", Modifier.width(22.dp))
            RoundButton({ onChange((value + 1).coerceAtMost(4)) }, size = 30.dp) { Mono("+") }
        }
    }
}

@Composable
private fun Histogram(vm: CameraViewModel, modifier: Modifier) {
    FrostedTile(modifier.size(110.dp, 56.dp), RoundedCornerShape(8.dp)) {
        Canvas(Modifier.fillMaxSize().padding(4.dp)) {
            val bins = vm.histogram
            val step = size.width / bins.size
            bins.forEachIndexed { i, v ->
                drawRect(Color.White.copy(alpha = 0.8f), Offset(i * step, size.height * (1 - v)), Size(step, size.height * v))
            }
        }
    }
}

@Composable
private fun SettingsDialog(state: CameraUiState, vm: CameraViewModel) {
    val density = LocalDensity.current
    AlertDialog(
        onDismissRequest = { vm.edit { it.copy(settingsOpen = false) } },
        confirmButton = { TextButton({ vm.edit { it.copy(settingsOpen = false) } }) { Mono("Cerrar", color = Palette.Accent) } },
        containerColor = Palette.Body,
        title = { Mono("CONFIGURACIÓN", bold = true) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Toggle("RAW / DNG (a 12.5M)", state.settings.raw, state.caps.raw) { v -> vm.change { it.copy(raw = v) } }
                Toggle("Grilla y mira", state.gridOn, true) { v -> vm.edit { it.copy(gridOn = v) } }
                Toggle("Nivel de horizonte", state.levelOn, true) { v -> vm.edit { it.copy(levelOn = v) } }
                Toggle("Obturador con volumen", state.volumeShutter, true) { v -> vm.edit { it.copy(volumeShutter = v) } }
                Mono("DIAGNÓSTICO DEL SENSOR", Modifier.padding(top = 12.dp), color = Palette.Label, size = 10.sp)
                SelectionContainer {
                    androidx.compose.material3.Text(
                        state.caps.report, color = Color.White,
                        fontSize = with(density) { 10.dp.toSp() },
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            }
        },
    )
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Mono(label, color = if (enabled) Color.White else Palette.Label)
        Switch(checked && enabled, onChange, enabled = enabled)
    }
}
