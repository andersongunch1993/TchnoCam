package com.tchno.cam

import android.graphics.Bitmap
import android.util.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val PlateHeight = 212.dp

@Composable
fun ActionPlate(state: CameraUiState, vm: CameraViewModel, modifier: Modifier = Modifier) {
    val video = state.settings.mode == CaptureMode.VIDEO
    val tint by animateColorAsState(if (video) Palette.PlateVideo else Palette.Plate, tween(250), label = "plate")

    FrostedTile(
        modifier.fillMaxWidth().pointerInput(Unit) {
            var total = 0f
            detectHorizontalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = { if (kotlin.math.abs(total) > 60.dp.toPx()) vm.swipeMode(if (total < 0) 1 else -1) },
            ) { change, amount -> change.consume(); total += amount }
        },
        shape = RectangleShape,
        tint = tint,
    ) {
        Column(
            Modifier.navigationBarsPadding().height(PlateHeight).fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Columna izquierda
                Column(Modifier.width(48.dp).fillMaxHeight(), Arrangement.SpaceEvenly, Alignment.CenterHorizontally) {
                    if (state.recording) {
                        RoundButton({ vm.togglePause() }) {
                            Icon(if (state.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, "Pausa", Modifier.rotated(), Color.White)
                        }
                    } else {
                        Thumbnail(state.captures.firstOrNull()) { vm.edit { it.copy(galleryOpen = true) } }
                    }
                    RoundButton({ if (!state.recording) vm.change { it.copy(front = !it.front, zoom = 1f) } }, size = 36.dp) {
                        Icon(Icons.Filled.Cameraswitch, "Cambiar cámara", Modifier.size(18.dp).rotated(), Color.White)
                    }
                }
                // Bandeja central
                Row(
                    Modifier.weight(1f).fillMaxHeight().padding(horizontal = 6.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(if (video) Color.Transparent else Palette.Body)
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.fillMaxHeight(), Arrangement.SpaceBetween) {
                        RoundButton({ vm.edit { it.copy(filtersOpen = !it.filtersOpen, presetsOpen = false, drawerOpen = false) } }) {
                            val active = state.settings.saturation != 0 || state.settings.contrast != 0 || state.settings.sharpness != 0
                            Icon(Icons.Filled.Cloud, "Filtros", Modifier.rotated(), if (active) Palette.Accent else Color.White)
                        }
                        RoundButton({ vm.toggleAeLock() }, border = if (state.settings.aeLock) Palette.Accent else Palette.Edge) {
                            Mono("FVL", Modifier.rotated(), color = if (state.settings.aeLock) Palette.Accent else Color.White, size = 11.sp, bold = true)
                        }
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Shutter(state, vm)
                        ExposureScale(state, vm, Modifier.padding(top = 10.dp).width(110.dp).height(16.dp))
                    }
                    Column(Modifier.fillMaxHeight(), Arrangement.SpaceBetween) {
                        RoundButton({ vm.cyclePriority() }, border = if (state.settings.priority != Priority.A) Palette.Accent else Palette.Edge) {
                            Mono(state.settings.priority.name, Modifier.rotated(),
                                color = if (state.settings.priority != Priority.A) Palette.Accent else Color.White, size = 16.sp, bold = true)
                        }
                        if (state.recording) {
                            RoundButton({ vm.snap() }, fill = Color.White, border = Palette.Label) {}
                        } else {
                            RoundButton({ vm.setMode(if (video) CaptureMode.FOTO else CaptureMode.VIDEO) }) {
                                Icon(if (video) Icons.Filled.PhotoCamera else Icons.Filled.Videocam, "Foto o video", Modifier.rotated(), Color.White)
                            }
                        }
                    }
                }
                Telemetry(state, vm)
            }
            Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(22.dp)) {
                CaptureMode.entries.forEach { m ->
                    Mono(m.label, Modifier.clickable { vm.setMode(m) },
                        color = if (m == state.settings.mode) Color.White else Palette.Label, size = 11.sp,
                        bold = m == state.settings.mode)
                }
            }
        }
    }
}

@Composable
private fun Shutter(state: CameraUiState, vm: CameraViewModel) {
    var pressed by remember { mutableStateOf(false) }
    val video = state.settings.mode == CaptureMode.VIDEO
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, spring(dampingRatio = 0.8f, stiffness = 900f), label = "press")
    val color by animateColorAsState(if (video) Palette.Accent else Color.White, tween(220), label = "color")
    val inner by animateDpAsState(if (state.recording) 30.dp else 70.dp, spring(dampingRatio = 0.85f), label = "inner")
    val corner by animateDpAsState(if (state.recording) 7.dp else 35.dp, spring(dampingRatio = 0.85f), label = "corner")

    Box(
        Modifier.size(84.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(8.dp, CircleShape)
            .background(Palette.Body, CircleShape)
            .border(3.dp, if (video) Color.White else Color(0xFFBDBDC2), CircleShape)
            .pointerInput(Unit) {
                var bursting = false
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                        if (bursting) { bursting = false; vm.burst(false) }
                    },
                    onLongPress = {
                        if (vm.state.value.settings.mode != CaptureMode.VIDEO) { bursting = true; vm.burst(true) }
                    },
                    onTap = { vm.shutter() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(inner).clip(RoundedCornerShape(corner.coerceAtLeast(0.dp))).background(color))
    }
}

/** Exposímetro: compensación elegida, o desviación medida en modo M. */
@Composable
private fun ExposureScale(state: CameraUiState, vm: CameraViewModel, modifier: Modifier) {
    val manual = state.settings.priority == Priority.M && state.settings.manualAllowed
    Canvas(modifier) {
        val value = if (manual) vm.meterOffset else state.settings.ev
        for (i in -9..9) {
            val x = size.width / 2 + i * size.width / 20
            val h = if (i % 3 == 0) size.height * 0.6f else size.height * 0.35f
            drawLine(Palette.Label, Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2), 1.dp.toPx())
        }
        drawLine(Palette.Accent, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 2.dp.toPx())
        val x = size.width / 2 + value.coerceIn(-3f, 3f) * 3 * size.width / 20
        drawCircle(Color.White, 3.dp.toPx(), Offset(x, size.height / 2))
    }
}

@Composable
private fun Telemetry(state: CameraUiState, vm: CameraViewModel) {
    val s = state.settings
    val manual = s.manualAllowed
    val ss = if (manual && (s.priority == Priority.S || s.priority == Priority.M)) s.shutterNs else state.live.shutterNs
    val iso = if (manual && (s.priority == Priority.I || s.priority == Priority.M)) s.iso else state.live.iso
    Column(Modifier.width(44.dp).fillMaxHeight(), Arrangement.SpaceEvenly, Alignment.CenterHorizontally) {
        Item("EV", formatEv(s.ev), state.activeDial == Dial.EV) { vm.openDial(Dial.EV) }
        Item("SS", formatShutter(ss), state.activeDial == Dial.SS) { vm.openDial(Dial.SS) }
        Item("ISO", if (iso > 0) "$iso" else "--", state.activeDial == Dial.ISO) { vm.openDial(Dial.ISO) }
        Item("WB", s.kelvin?.takeIf { manual }?.let { "${it / 100}H" } ?: "A", state.activeDial == Dial.WB) { vm.openDial(Dial.WB) }
        Item("AF", if (manual && s.focusDiopters != null) "MF" else if (state.afLocked) "L" else "C",
            state.activeDial == Dial.AF || state.afLocked) { vm.openDial(Dial.AF) }
        Item("AE-L", if (s.aeLock) "ON" else "–", s.aeLock) { vm.toggleAeLock() }
        Item("PRE", "C▸", state.presetsOpen) {
            vm.edit { it.copy(presetsOpen = !it.presetsOpen, filtersOpen = false, drawerOpen = false) }
        }
    }
}

@Composable
private fun Item(label: String, value: String, active: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).rotated(), horizontalAlignment = Alignment.CenterHorizontally) {
        Mono(label, color = if (active) Palette.Accent else Palette.Label, size = 8.sp)
        Mono(value, size = 10.sp)
    }
}

@Composable
private fun Thumbnail(item: CaptureItem?, onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, item?.uri) {
        value = item?.let {
            withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.loadThumbnail(it.uri, Size(200, 280), null) }.getOrNull()
            }
        }
    }
    Box(
        Modifier.size(42.dp, 64.dp).clip(RoundedCornerShape(21.dp)).background(Palette.Charcoal)
            .border(1.dp, Palette.Edge, RoundedCornerShape(21.dp)).clickable(onClick = onClick),
    ) {
        bitmap?.let { Image(it.asImageBitmap(), "Última captura", Modifier.fillMaxSize().rotated(), contentScale = ContentScale.Crop) }
    }
}
