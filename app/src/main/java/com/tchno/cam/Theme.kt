package com.tchno.cam

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Palette {
    val Plate = Color(0xFF0E0E0E)
    val PlateVideo = Color(0xB30E0E0E)
    val Body = Color(0xFF141414)
    val Charcoal = Color(0xFF1F1F1F)
    val Edge = Color(0xFF2C2C2E)
    val Accent = Color(0xFFE84D26)
    val Label = Color(0xFF8E8E93)
}

val LocalIconRotation = compositionLocalOf<State<Float>> { mutableStateOf(0f) }

/** Gira el contenido en su sitio sin recomponer ni reorganizar. */
@Composable
fun Modifier.rotated(): Modifier {
    val rotation = LocalIconRotation.current
    return this.graphicsLayer { rotationZ = rotation.value }
}

@Composable
fun Mono(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    size: TextUnit = 12.sp,
    bold: Boolean = false,
) {
    Text(
        text, modifier = modifier, color = color, fontSize = size, lineHeight = size * 1.2f,
        fontFamily = FontFamily.Monospace, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1, softWrap = false,
    )
}

@Composable
fun RoundButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    border: Color = Palette.Edge,
    fill: Color = Palette.Charcoal,
    content: @Composable () -> Unit,
) {
    Box(
        modifier.size(size).clip(CircleShape).background(fill).border(1.dp, border, CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Envoltorio sin receptor implícito, para usar AnimatedVisibility desde cualquier layout. */
@Composable
fun Reveal(
    visible: Boolean,
    enter: EnterTransition,
    exit: ExitTransition,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(visible = visible, modifier = modifier, enter = enter, exit = exit) { content() }
}
