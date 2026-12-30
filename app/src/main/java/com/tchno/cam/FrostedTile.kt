package com.tchno.cam

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/** Fotograma desenfocado del visor y su posición en pantalla. */
class BackdropSource(val image: () -> ImageBitmap?, val bounds: () -> Rect)

val LocalBackdrop = compositionLocalOf<BackdropSource?> { null }

/**
 * Vidrio esmerilado tipo baldosa: desenfoque real del visor, velo oscuro y borde fino.
 * El desenfoque se calcula una sola vez por fotograma en [FrameAnalyzer].
 */
@Composable
fun FrostedTile(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    tint: Color = Color(0x99161616),
    content: @Composable BoxScope.() -> Unit,
) {
    val source = LocalBackdrop.current
    var position by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier = modifier
            .onGloballyPositioned { position = it.positionInRoot() }
            .clip(shape)
            .drawBehind {
                val image = source?.image?.invoke()
                if (source != null && image != null) {
                    val b = source.bounds()
                    drawImage(
                        image,
                        dstOffset = IntOffset((b.left - position.x).toInt(), (b.top - position.y).toInt()),
                        dstSize = IntSize(b.width.toInt(), b.height.toInt()),
                    )
                }
                drawRect(tint)
            }
            .border(1.dp, Color(0x26FFFFFF), shape),
        content = content,
    )
}
