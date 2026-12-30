package com.tchno.cam

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

private class DialModel(
    val label: String,
    val values: List<Float>,
    val index: Int,
    val text: String,
    val auto: Boolean,
    val select: (Int) -> Unit,
    val reset: () -> Unit,
)

private val shutterSteps = listOf(
    8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160,
    125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
).map { 1_000_000_000L / it } +
    listOf(0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0, 10.0, 13.0, 15.0, 20.0, 25.0, 30.0)
        .map { (it * 1_000_000_000L).toLong() }

private val isoSteps = listOf(50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600,
    2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800)

private fun <T> nearest(list: List<T>, distance: (T) -> Double): Int =
    list.indices.minByOrNull { distance(list[it]) } ?: 0

private fun model(dial: Dial, state: CameraUiState, vm: CameraViewModel): DialModel {
    val s = state.settings
    val c = state.caps
    return when (dial) {
        Dial.EV -> {
            val count = ((c.evMax - c.evMin) * 3).roundToInt()
            val values = (0..count).map { c.evMin + it / 3f }
            DialModel("EV", values, nearest(values) { abs(it - s.ev).toDouble() }, formatEv(s.ev), abs(s.ev) < 0.05f,
                { i -> vm.change { it.copy(ev = values[i]) } }, { vm.change { it.copy(ev = 0f) } })
        }
        Dial.SS -> {
            val values = shutterSteps.filter { it in c.shutterMin..c.shutterMax }.ifEmpty { listOf(c.shutterMin) }
            val auto = s.priority == Priority.A || s.priority == Priority.I
            val current = if (auto) state.live.shutterNs else s.shutterNs
            DialModel("SS", values.map { it.toFloat() },
                nearest(values) { abs(ln(it.toDouble() / current.coerceAtLeast(1L))) }, formatShutter(current), auto,
                { i ->
                    vm.change {
                        val p = when (it.priority) { Priority.A -> Priority.S; Priority.I -> Priority.M; else -> it.priority }
                        it.copy(shutterNs = values[i], priority = p)
                    }
                },
                { vm.setPriority(if (s.priority == Priority.M) Priority.I else Priority.A) })
        }
        Dial.ISO -> {
            val values = isoSteps.filter { it in c.isoMin..c.isoMax }.ifEmpty { listOf(c.isoMin) }
            val auto = s.priority == Priority.A || s.priority == Priority.S
            val current = if (auto) state.live.iso else s.iso
            DialModel("ISO", values.map { it.toFloat() }, nearest(values) { abs(it - current).toDouble() }, "$current", auto,
                { i ->
                    vm.change {
                        val p = when (it.priority) { Priority.A -> Priority.I; Priority.S -> Priority.M; else -> it.priority }
                        it.copy(iso = values[i], priority = p)
                    }
                },
                { vm.setPriority(if (s.priority == Priority.M) Priority.S else Priority.A) })
        }
        Dial.WB -> {
            val values = (2500..10000 step 250).toList()
            DialModel("WB", values.map { it.toFloat() }, nearest(values) { abs(it - (s.kelvin ?: 5500)).toDouble() },
                s.kelvin?.let { "${it}K" } ?: "AUTO", s.kelvin == null,
                { i -> vm.change { it.copy(kelvin = values[i]) } }, { vm.change { it.copy(kelvin = null) } })
        }
        Dial.AF -> {
            val values = (0..40).map { c.minFocus * it / 40f }
            val d = s.focusDiopters
            DialModel("MF", values, nearest(values) { abs(it - (d ?: 0f)).toDouble() },
                when {
                    d == null -> "AF"
                    d <= 0.01f -> "∞"
                    else -> "%.2fm".format(1f / d)
                },
                d == null,
                { i -> vm.change { it.copy(focusDiopters = values[i]) } }, { vm.change { it.copy(focusDiopters = null) } })
        }
    }
}

@Composable
fun ProDial(dial: Dial, state: CameraUiState, vm: CameraViewModel, modifier: Modifier = Modifier) {
    val model = model(dial, state, vm)
    val latest by rememberUpdatedState(model)
    val haptic = LocalHapticFeedback.current
    val position by animateFloatAsState(model.index.toFloat(), spring(dampingRatio = 0.9f, stiffness = 600f), label = "dial")

    FrostedTile(modifier.width(64.dp).height(300.dp)) {
        Column(
            Modifier.fillMaxSize().padding(vertical = 8.dp).pointerInput(dial) {
                var accumulated = 0f
                var index = 0
                detectVerticalDragGestures(
                    onDragStart = { accumulated = 0f; index = latest.index },
                ) { change, amount ->
                    change.consume()
                    accumulated += amount
                    val step = 14.dp.toPx()
                    val moved = (accumulated / step).toInt()
                    if (moved != 0) {
                        accumulated -= moved * step
                        val next = (index - moved).coerceIn(0, latest.values.lastIndex)
                        if (next != index) {
                            index = next
                            latest.select(next)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            RoundButton({ vm.edit { it.copy(activeDial = null) } }, size = 28.dp) { Mono("×", Modifier.rotated()) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Canvas(Modifier.fillMaxSize()) {
                    val gap = 9.dp.toPx()
                    val mid = size.height / 2
                    for (i in model.values.indices) {
                        val y = mid - (i - position) * gap
                        if (y < 0f || y > size.height) continue
                        val long = if (i % 3 == 0) 16.dp.toPx() else 10.dp.toPx()
                        drawLine(Color.White.copy(alpha = 0.6f), Offset(6.dp.toPx(), y), Offset(6.dp.toPx() + long, y), 1.dp.toPx())
                    }
                    drawLine(Palette.Accent, Offset(0f, mid), Offset(24.dp.toPx(), mid), 2.dp.toPx())
                }
                Column(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp).rotated(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Mono(model.label, color = Palette.Label, size = 9.sp)
                    Mono(model.text, size = 11.sp, bold = true)
                }
            }
            RoundButton(
                model.reset, size = 34.dp,
                fill = if (model.auto) Color.White else Palette.Charcoal,
            ) { Mono("A", Modifier.rotated(), color = if (model.auto) Color.Black else Color.White, bold = true) }
        }
    }
}

private val ArcShape = GenericShape { size, _ ->
    moveTo(0f, size.height)
    lineTo(0f, size.height * 0.55f)
    quadraticTo(size.width / 2f, -size.height * 0.55f, size.width, size.height * 0.55f)
    lineTo(size.width, size.height)
    close()
}

/** Degrados de giro por cada unidad de ln(zoom). */
private const val DEG_PER_LN = 22f

@Composable
fun ZoomDial(state: CameraUiState, modifier: Modifier = Modifier) {
    val zoom by animateFloatAsState(state.settings.zoom, spring(dampingRatio = 1f, stiffness = 900f), label = "zoom")
    val measurer = rememberTextMeasurer()
    val style = TextStyle(Color.White, 11.sp, fontFamily = FontFamily.Monospace)
    val min = state.caps.zoomMin
    val max = state.caps.zoomMax

    FrostedTile(modifier.fillMaxWidth().height(170.dp), shape = ArcShape) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.width * 0.82f
            val top = 14.dp.toPx()
            val center = Offset(size.width / 2, top + radius)
            fun angle(z: Float) = (ln(z) - ln(zoom)) * DEG_PER_LN
            var tick = min
            while (tick <= max + 0.001f) {
                val a = angle(tick)
                if (abs(a) < 40f) rotate(a, center) {
                    drawLine(Color.White.copy(alpha = 0.55f), Offset(center.x, top), Offset(center.x, top + 9.dp.toPx()), 1.dp.toPx())
                }
                tick += if (tick < 2f) 0.1f else 0.5f
            }
            listOf(0.6f, 1f, 2f, 5f, 10f).filter { it >= min - 0.01f && it <= max + 0.01f }.forEach { z ->
                val a = angle(z)
                if (abs(a) < 40f) rotate(a, center) {
                    drawLine(Color.White, Offset(center.x, top), Offset(center.x, top + 16.dp.toPx()), 2.dp.toPx())
                    val name = if (z == 0.6f) "0.6x" else "${z.toInt()}x"
                    val label = measurer.measure("$name\n${equivalentMm(z)}mm", style)
                    drawText(label, topLeft = Offset(center.x - label.size.width / 2f, top + 20.dp.toPx()))
                }
            }
            drawLine(Palette.Accent, Offset(center.x, 0f), Offset(center.x, top + 18.dp.toPx()), 3.dp.toPx())
        }
        Mono(
            "%.1fx · %dmm".format(state.settings.zoom, equivalentMm(state.settings.zoom)),
            Modifier.align(Alignment.Center).padding(top = 20.dp).rotated(),
            color = Palette.Accent, size = 15.sp, bold = true,
        )
    }
}

/** Selector 0.6x / 1x / 2x. Tocar cambia de lente; arrastrar o mantener abre el arco. */
@Composable
fun LensSelector(state: CameraUiState, vm: CameraViewModel, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    val lenses = listOf(0.6f, 1f, 2f)
    FrostedTile(modifier.width(156.dp).height(40.dp), shape = CircleShape) {
        Row(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val start = down.position.x
                    val lens = lenses[(start / size.width * 3).toInt().coerceIn(0, 2)]
                    val dragged = withTimeoutOrNull<Boolean>(viewConfiguration.longPressTimeoutMillis) {
                        var result: Boolean? = null
                        while (result == null) {
                            val change = awaitPointerEvent().changes.first()
                            if (!change.pressed) result = false
                            else if (abs(change.position.x - start) > viewConfiguration.touchSlop) result = true
                        }
                        result
                    }
                    val caps = vm.state.value.caps
                    if (dragged == false) {
                        if (lens < caps.zoomMin) vm.show("HyperOS no expone el gran angular")
                        else vm.setZoom(lens)
                        return@awaitEachGesture
                    }
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    var zoom = if (dragged == null) lens.coerceAtLeast(caps.zoomMin) else vm.state.value.settings.zoom
                    vm.setZoom(zoom)
                    vm.edit { it.copy(zoomDialOpen = true) }
                    var lastX = down.position.x
                    var notch = (zoom * 10).toInt()
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.first()
                            if (!change.pressed) break
                            val dx = change.position.x - lastX
                            lastX = change.position.x
                            change.consume()
                            zoom = (zoom * kotlin.math.exp(-dx / 180.dp.toPx())).coerceIn(caps.zoomMin, caps.zoomMax)
                            vm.setZoom(zoom)
                            if ((zoom * 10).toInt() != notch) {
                                notch = (zoom * 10).toInt()
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    } finally {
                        vm.edit { it.copy(zoomDialOpen = false) }
                    }
                }
            },
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val z = state.settings.zoom
            val selected = when { z < 0.95f -> 0; z < 1.95f -> 1; else -> 2 }
            lenses.forEachIndexed { i, lens ->
                Box(
                    Modifier.size(44.dp, 32.dp).clip(CircleShape).background(if (i == selected) Color(0x66000000) else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    val name = if (i == 0) "0.6x" else "${lens.toInt()}x"
                    Mono(name, Modifier.rotated(), color = if (lens < state.caps.zoomMin) Palette.Label else Color.White)
                }
            }
        }
    }
}
