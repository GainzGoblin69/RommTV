package rommtv.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import rommtv.PadKind

private val PlayerColors = listOf(Color(0xFF4FA3FF), Color(0xFFFF5D5D), Color(0xFF8FDC4E), Color(0xFFFFC542))

fun playerColor(number: Int) = PlayerColors[(number - 1).mod(PlayerColors.size)]

/** A simple drawing of a controller in [color]: the shape and where its sticks and buttons are tell the kinds apart. */
@Composable
fun PadIcon(kind: PadKind, color: Color, width: Dp = 44.dp, pressed: Boolean = false) =
    Canvas(Modifier.size(width, width * 0.7f)) {
        // Drawn on 100 by 70
        scale(size.width / 100f, size.width / 100f, Offset.Zero) { pad(kind, color, if (pressed) 0.75f else 0.22f) }
    }

private fun DrawScope.pad(kind: PadKind, color: Color, fill: Float) {
    val line = Stroke(4.5f)

    fun body(path: Path) {
        drawPath(path, color.copy(alpha = fill))
        drawPath(path, color, style = line)
    }

    fun box(x: Float, y: Float, w: Float, h: Float, round: Float) {
        drawRoundRect(color.copy(alpha = fill), Offset(x, y), Size(w, h), CornerRadius(round))
        drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(round), line)
    }

    // With the body lit up, what's on it is dark
    val ink = if (fill > 0.5f) Look.Ground else color

    fun stick(x: Float, y: Float, r: Float = 6.5f) = drawCircle(ink, r, Offset(x, y), style = Stroke(3.5f))

    fun dot(x: Float, y: Float, r: Float = 2.8f) = drawCircle(ink, r, Offset(x, y))

    fun buttons(x: Float, y: Float, d: Float = 6.5f, r: Float = 2.8f) {
        dot(x - d, y, r)
        dot(x + d, y, r)
        dot(x, y - d, r)
        dot(x, y + d, r)
    }

    fun cross(x: Float, y: Float, d: Float = 6.5f) {
        drawLine(ink, Offset(x - d, y), Offset(x + d, y), 4.5f, StrokeCap.Round)
        drawLine(ink, Offset(x, y - d), Offset(x, y + d), 4.5f, StrokeCap.Round)
    }

    /** Two grips; [deep] is how far down they go. */
    fun grips(top: Float, deep: Float, waist: Float) =
        Path().apply {
            moveTo(24f, top)
            lineTo(76f, top)
            cubicTo(88f, top, 92f, top + 12f, 96f, deep - 12f)
            cubicTo(98f, deep + 2f, 86f, deep + 4f, 78f, deep - 8f)
            cubicTo(74f, waist, 70f, waist, 66f, waist)
            lineTo(34f, waist)
            cubicTo(30f, waist, 26f, waist, 22f, deep - 8f)
            cubicTo(14f, deep + 4f, 2f, deep + 2f, 4f, deep - 12f)
            cubicTo(8f, top + 12f, 12f, top, 24f, top)
            close()
        }
    when (kind) {
        PadKind.XBOX, PadKind.XBOX_360, PadKind.OTHER -> {
            body(grips(10f, 62f, 48f))
            stick(27f, 25f)
            buttons(73f, 25f)
            cross(39f, 38f, 5f)
            stick(61f, 38f, 5.5f)
            if (kind == PadKind.XBOX_360) drawCircle(ink, 5f, Offset(50f, 20f), style = Stroke(3f)) else if (kind == PadKind.XBOX) dot(50f, 18f)
        }
        PadKind.PLAYSTATION -> {
            body(grips(10f, 66f, 46f))
            cross(24f, 25f)
            buttons(76f, 25f)
            stick(38f, 38f)
            stick(62f, 38f)
            drawRoundRect(ink, Offset(38f, 15f), Size(24f, 12f), CornerRadius(3f), Stroke(3f))
        }
        PadKind.STEAM -> {
            body(grips(6f, 64f, 56f))
            cross(20f, 20f, 5f)
            buttons(80f, 20f, 5.5f, 2.5f)
            stick(37f, 23f, 5.5f)
            stick(63f, 23f, 5.5f)
            drawRoundRect(ink, Offset(27f, 35f), Size(18f, 15f), CornerRadius(3f), Stroke(3f))
            drawRoundRect(ink, Offset(55f, 35f), Size(18f, 15f), CornerRadius(3f), Stroke(3f))
        }
        PadKind.JOYCONS -> {
            half(true, 16f, color, fill, line)
            half(false, 56f, color, fill, line)
            stick(30f, 21f, 6f)
            buttons(30f, 42f, 5f, 2.3f)
            buttons(70f, 21f, 5f, 2.3f)
            stick(70f, 42f, 6f)
        }
        // On their own they're held sideways
        PadKind.JOYCON_LEFT, PadKind.JOYCON_RIGHT -> {
            box(10f, 18f, 80f, 32f, 15f)
            val left = kind == PadKind.JOYCON_LEFT
            stick(if (left) 30f else 42f, 35f, 7f)
            buttons(if (left) 58f else 70f, 35f, 7f)
            drawLine(ink, Offset(if (left) 76f else 20f, 27f), Offset(if (left) 82f else 26f, 27f), 3.5f, StrokeCap.Round)
        }
        PadKind.PRO -> {
            body(grips(8f, 60f, 52f))
            stick(25f, 23f)
            buttons(75f, 23f)
            cross(38f, 38f, 5.5f)
            stick(62f, 38f)
            drawLine(ink, Offset(43f, 17f), Offset(46f, 17f), 3.5f, StrokeCap.Round)
            drawLine(ink, Offset(54f, 17f), Offset(57f, 17f), 3.5f, StrokeCap.Round)
        }
        PadKind.GAMECUBE -> {
            body(grips(10f, 64f, 44f))
            stick(24f, 25f, 7.5f)
            dot(76f, 26f, 6f)
            dot(66f, 32f, 2.8f)
            dot(85f, 21f, 2.5f)
            dot(74f, 15f, 2.5f)
            cross(37f, 38f, 4.5f)
            stick(63f, 40f, 4.5f)
            dot(50f, 24f, 2.5f)
        }
        PadKind.SMALL -> {
            box(8f, 14f, 84f, 40f, 19f)
            cross(25f, 29f)
            buttons(75f, 29f)
            stick(40f, 42f, 5f)
            stick(60f, 42f, 5f)
        }
    }
}

/** One half of a pair, round on the outside and straight on the inside. */
private fun DrawScope.half(left: Boolean, x: Float, color: Color, fill: Float, line: Stroke) {
    val outer = CornerRadius(14f)
    val inner = CornerRadius(3f)
    val path =
        Path().apply {
            addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    androidx.compose.ui.geometry.Rect(x, 6f, x + 28f, 58f),
                    if (left) outer else inner, if (left) inner else outer, if (left) inner else outer, if (left) outer else inner,
                ),
            )
        }
    drawPath(path, color.copy(alpha = fill))
    drawPath(path, color, style = line)
}
