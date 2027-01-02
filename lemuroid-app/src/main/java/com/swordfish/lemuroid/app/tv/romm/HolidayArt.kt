package com.swordfish.lemuroid.app.tv.romm

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.GregorianCalendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

// The Windows app uses this same file, so it only has what both have: no Android classes.

enum class Holiday(val label: String) {
    NEW_YEAR("New Year"),
    VALENTINE("Valentine's Day"),
    ST_PATRICK("St. Patrick's Day"),
    EASTER("Easter"),
    INDEPENDENCE("Fourth of July"),
    HALLOWEEN("Halloween"),
    THANKSGIVING("Thanksgiving"),
    CHRISTMAS("Christmas"),
}

object Holidays {
    /** Whether the menus show them. */
    var on by mutableStateOf(true)

    /** One to look at now, whatever the date. Until the app closes. */
    var preview by mutableStateOf<Holiday?>(null)

    fun nextPreview() {
        preview = if (preview == null) Holiday.entries.first() else Holiday.entries.getOrNull(preview!!.ordinal + 1)
    }

    fun today(now: Calendar = Calendar.getInstance()): Holiday? = on(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH))

    /** The holiday on a date, if any. Halloween and Christmas have a few days around them too. */
    fun on(
        year: Int,
        month: Int,
        day: Int,
    ): Holiday? {
        val (easterMonth, easterDay) = easter(year)
        return when {
            month == 12 && day == 31 || month == 1 && day == 1 -> Holiday.NEW_YEAR
            month == 2 && day == 14 -> Holiday.VALENTINE
            month == easterMonth && day == easterDay -> Holiday.EASTER
            month == 3 && day == 17 -> Holiday.ST_PATRICK
            month == 7 && day == 4 -> Holiday.INDEPENDENCE
            month == 10 && day >= 25 -> Holiday.HALLOWEEN
            month == 11 && day == thanksgiving(year) -> Holiday.THANKSGIVING
            month == 12 && day in 20..26 -> Holiday.CHRISTMAS
            else -> null
        }
    }

    /** The fourth Thursday of November. */
    private fun thanksgiving(year: Int): Int {
        val first = GregorianCalendar(year, Calendar.NOVEMBER, 1).get(Calendar.DAY_OF_WEEK)
        return 1 + (Calendar.THURSDAY - first + 7) % 7 + 21
    }

    /** Month and day of Easter Sunday (the usual Gregorian calculation). */
    private fun easter(year: Int): Pair<Int, Int> {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
        val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val n = h + l - 7 * m + 114
        return n / 31 to n % 31 + 1
    }
}

/** Something small for the holiday, behind everything you can select. Stands still while [moving] is false. */
@Composable
fun HolidayBackground(
    moving: Boolean,
    modifier: Modifier = Modifier,
) {
    var today by remember { mutableStateOf(Holidays.today()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            today = Holidays.today()
        }
    }
    val holiday = Holidays.preview ?: today.takeIf { Holidays.on } ?: return
    // Starts in the middle of things
    var seconds by remember { mutableStateOf(20f) }
    LaunchedEffect(moving) {
        // Thirty pictures a second is plenty for this, and easy on slow TVs
        while (moving) {
            delay(33)
            seconds += 0.033f
        }
    }
    Canvas(modifier.fillMaxSize()) { holiday(holiday, seconds) }
}

// Where everything is follows from the time alone: thing number i always has the same random numbers.

private fun random(
    i: Int,
    salt: Int,
): Float {
    val x = sin(i * 127.1 + salt * 311.7) * 43758.5453
    return (x - floor(x)).toFloat()
}

private fun turn(t: Float) = t - floor(t)

private const val TAU = (2 * PI).toFloat()

private fun DrawScope.holiday(
    holiday: Holiday,
    t: Float,
) {
    when (holiday) {
        Holiday.CHRISTMAS -> snow(t)
        Holiday.NEW_YEAR -> fireworks(t, listOf(Color(0xFFFFD166), Color(0xFF7BDFF2), Color(0xFFFF7EB6), Color(0xFFB8F26B), Color(0xFFC79BFF)))
        Holiday.INDEPENDENCE -> fireworks(t, listOf(Color(0xFFFF5D5D), Color(0xFFF4F7FF), Color(0xFF5B9DFF)))
        Holiday.HALLOWEEN -> ghosts(t)
        Holiday.VALENTINE -> drifting(t, 20, up = true, listOf(Color(0xFFFF6B8B), Color(0xFFFF9EB5), Color(0xFFE8476A))) { drawPath(HEART, it) }
        Holiday.ST_PATRICK -> drifting(t, 20, up = false, listOf(Color(0xFF4CC26B), Color(0xFF7BDB7F), Color(0xFF2FA35A)), tumble = true) { clover(it) }
        Holiday.THANKSGIVING -> drifting(t, 22, up = false, listOf(Color(0xFFE58A3A), Color(0xFFC9543A), Color(0xFFE8B84A), Color(0xFF9E5B33)), tumble = true) { leaf(it) }
        Holiday.EASTER -> drifting(t, 16, up = true, listOf(Color(0xFFF7A8C4), Color(0xFF9AD8F5), Color(0xFFF9E08B), Color(0xFFB5E6A3), Color(0xFFCDB4F6))) { egg(it) }
    }
}

private fun DrawScope.snow(t: Float) {
    val u = min(size.width, size.height) / 100f
    for (i in 0 until 70) {
        // Near ones are bigger, faster and clearer
        val near = 0.25f + 0.75f * random(i, 1)
        val y = turn(random(i, 2) + t * (0.018f + 0.035f * near)) * 1.1f - 0.05f
        val x = turn(random(i, 3) + 0.012f * sin(t * (0.3f + 0.5f * random(i, 4)) + i) + t * 0.004f)
        val at = Offset(x * size.width, y * size.height)
        val color = Color.White.copy(alpha = 0.16f + 0.38f * near)
        if (i % 7 != 0) {
            drawCircle(color, u * (0.18f + 0.36f * near), at)
            continue
        }
        // Every seventh is a real snowflake
        withTransform({
            translate(at.x, at.y)
            rotate(t * (8f + 14f * random(i, 5)) * (if (i % 2 == 0) 1 else -1), Offset.Zero)
            scale(u * (0.9f + 0.9f * near), u * (0.9f + 0.9f * near), Offset.Zero)
        }) {
            for (arm in 0 until 6) {
                rotate6(arm) {
                    drawLine(color, Offset.Zero, Offset(0f, -1f), 0.13f, StrokeCap.Round)
                    drawLine(color, Offset(0f, -0.6f), Offset(0.26f, -0.86f), 0.11f, StrokeCap.Round)
                    drawLine(color, Offset(0f, -0.6f), Offset(-0.26f, -0.86f), 0.11f, StrokeCap.Round)
                }
            }
        }
    }
}

private fun DrawScope.rotate6(
    arm: Int,
    draw: DrawScope.() -> Unit,
) = withTransform({ rotate(arm * 60f, Offset.Zero) }, draw)

/** Rockets one after another. They only ever glow in their own place: the screen itself never flashes. */
private fun DrawScope.fireworks(
    t: Float,
    colors: List<Color>,
) {
    val u = min(size.width, size.height) / 100f
    for (slot in 0 until 5) {
        val lasts = 5f + slot * 0.7f
        val n = floor(t / lasts + slot * 0.37f).toInt()
        val at = turn(t / lasts + slot * 0.37f) * lasts
        val id = n * 11 + slot
        val color = colors[(random(id, 1) * colors.size).toInt().coerceAtMost(colors.lastIndex)]
        val x = (0.08f + 0.84f * random(id, 2)) * size.width
        val top = (0.14f + 0.42f * random(id, 3)) * size.height
        val rise = 1.1f
        if (at < rise) {
            val done = 1f - (1f - at / rise) * (1f - at / rise)
            val y = size.height + (top - size.height) * done
            drawLine(color.copy(alpha = 0.35f * (1f - done * 0.6f)), Offset(x, y), Offset(x, y + u * 5f * (1f - done) + u), u * 0.3f, StrokeCap.Round)
            continue
        }
        val age = (at - rise) / 2.6f
        if (age >= 1f) continue
        val open = 1f - (1f - age) * (1f - age) * (1f - age)
        val reach = u * (13f + 11f * random(id, 4)) * open
        val fall = u * 9f * age * age
        val alpha = 0.62f * (1f - age) * min(1f, age * 12f)
        for (ring in 0..1) {
            val rays = if (ring == 0) 26 else 13
            val far = reach * (if (ring == 0) 1f else 0.55f)
            for (i in 0 until rays) {
                val angle = TAU * i / rays + random(id, 5) + (random(id + i, 6) - 0.5f) * 0.12f
                val length = far * (0.88f + 0.12f * random(id + i, 7))
                val tip = Offset(x + cos(angle) * length, top + sin(angle) * length + fall)
                val tail = 0.84f - 0.1f * (1f - age)
                drawLine(color.copy(alpha = alpha * 0.55f), Offset(x + cos(angle) * length * tail, top + sin(angle) * length * tail + fall * 0.85f), tip, u * 0.22f, StrokeCap.Round)
                drawCircle(color.copy(alpha = alpha), u * 0.34f, tip)
            }
        }
    }
}

private fun DrawScope.ghosts(t: Float) {
    val u = min(size.width, size.height) / 100f
    for (i in 0 until 9) {
        val near = 0.45f + 0.55f * random(i, 1)
        val right = i % 2 == 0
        val along = turn(random(i, 2) + i * 0.13f + t * (0.006f + 0.008f * near)) * 1.3f - 0.15f
        val x = (if (right) along else 1f - along) * size.width
        val y = (0.1f + 0.1f * i + 0.025f * sin(t * (0.5f + 0.3f * random(i, 3)) + i * 2f)) * size.height
        // They come and go
        val alpha = (0.1f + 0.24f * (0.5f + 0.5f * sin(t * 0.45f + i * 1.7f))) * (0.6f + 0.4f * near)
        val big = u * 7.5f * near
        withTransform({
            translate(x, y)
            rotate(5f * sin(t * 0.8f + i), Offset.Zero)
            scale(big, big, Offset.Zero)
        }) { ghost(Color(0xFFEFF3FF).copy(alpha = alpha), t * 2f + i, if (right) 0.1f else -0.1f) }
    }
    for (i in 0 until 6) {
        val along = turn(random(i, 11) + t * (0.02f + 0.015f * random(i, 12))) * 1.2f - 0.1f
        val x = (if (i % 2 == 0) along else 1f - along) * size.width
        val y = (0.08f + 0.6f * random(i, 13) + 0.04f * sin(t * 1.3f + i * 3f)) * size.height
        val flap = sin(t * 9f + i * 2f)
        withTransform({
            translate(x, y)
            scale(u * 2.2f, u * 2.2f, Offset.Zero)
        }) { bat(Color(0xFF9A7BD6).copy(alpha = 0.38f), flap) }
    }
}

/** A sheet with a wavy hem, about 2 high. [look] is where it's looking. */
private fun DrawScope.ghost(
    color: Color,
    wave: Float,
    look: Float,
) {
    val sheet = Path()
    sheet.moveTo(-0.75f, 0.85f)
    sheet.lineTo(-0.75f, -0.25f)
    sheet.cubicTo(-0.75f, -1.25f, 0.75f, -1.25f, 0.75f, -0.25f)
    sheet.lineTo(0.75f, 0.85f)
    for (i in 0 until 4) {
        val from = 0.75f - i * 0.375f
        val deep = 0.85f + (if (i % 2 == 0) 0.26f else -0.2f) * (0.75f + 0.25f * sin(wave + i))
        sheet.quadraticBezierTo(from - 0.19f, deep, from - 0.375f, 0.85f)
    }
    sheet.close()
    drawPath(sheet, color)
    val dark = Color(0xFF0B0F17).copy(alpha = min(1f, color.alpha * 2.2f))
    drawOval(dark, Offset(-0.36f + look, -0.5f), Size(0.2f, 0.32f))
    drawOval(dark, Offset(0.16f + look, -0.5f), Size(0.2f, 0.32f))
    drawOval(dark, Offset(-0.12f + look, -0.06f), Size(0.24f, 0.28f))
}

private fun DrawScope.bat(
    color: Color,
    flap: Float,
) {
    val up = -0.35f * flap
    val wings = Path()
    wings.moveTo(0f, 0.3f)
    for (side in listOf(1f, -1f)) {
        wings.moveTo(0f, 0.3f)
        wings.quadraticBezierTo(0.3f * side, 0.05f + up * 0.3f, 0.5f * side, 0.28f + up * 0.5f)
        wings.quadraticBezierTo(0.75f * side, 0f + up * 0.8f, 1.1f * side, 0.12f + up)
        wings.quadraticBezierTo(0.85f * side, -0.35f + up, 0.45f * side, -0.25f + up * 0.5f)
        wings.quadraticBezierTo(0.2f * side, -0.1f, 0f, -0.1f)
        wings.close()
    }
    drawPath(wings, color)
    drawOval(color, Offset(-0.14f, -0.25f), Size(0.28f, 0.6f))
    for (side in listOf(1f, -1f)) drawLine(color, Offset(0.07f * side, -0.18f), Offset(0.11f * side, -0.38f), 0.09f, StrokeCap.Round)
}

/** Things that float up or come down slowly, each about 2 by 2 as [thing] draws it. */
private fun DrawScope.drifting(
    t: Float,
    many: Int,
    up: Boolean,
    colors: List<Color>,
    tumble: Boolean = false,
    thing: DrawScope.(Color) -> Unit,
) {
    val u = min(size.width, size.height) / 100f
    for (i in 0 until many) {
        val near = 0.35f + 0.65f * random(i, 1)
        val along = turn(random(i, 2) + t * (0.012f + 0.022f * near)) * 1.2f - 0.1f
        val sway = sin(t * (0.4f + 0.5f * random(i, 4)) + i * 1.9f)
        // Spread over the width, a little off each one's own column
        val x = (i + 0.2f + 0.6f * random(i, 3)) / many * size.width + sway * u * 3f
        val y = (if (up) 1f - along else along) * size.height
        val big = u * (0.9f + 1.7f * near)
        withTransform({
            translate(x, y)
            rotate(if (tumble) t * (12f + 24f * random(i, 5)) * (if (i % 2 == 0) 1 else -1) + 40f * sway else 14f * sway, Offset.Zero)
            scale(big, big, Offset.Zero)
        }) { thing(colors[i % colors.size].copy(alpha = 0.18f + 0.32f * near)) }
    }
}

private val HEART =
    Path().apply {
        moveTo(0f, 0.95f)
        cubicTo(-1.5f, -0.1f, -0.85f, -1.15f, 0f, -0.4f)
        cubicTo(0.85f, -1.15f, 1.5f, -0.1f, 0f, 0.95f)
        close()
    }

private fun DrawScope.clover(color: Color) {
    val all = Path()
    for (i in 0 until 3) {
        // A small heart with its point in the middle, turned a third each time
        val a = TAU * i / 3
        val c = cos(a)
        val s = sin(a)

        fun x(px: Float, py: Float) = px * c - py * s

        fun y(px: Float, py: Float) = px * s + py * c
        all.moveTo(0f, 0f)
        all.cubicTo(x(-0.95f, -0.45f), y(-0.95f, -0.45f), x(-0.55f, -1.25f), y(-0.55f, -1.25f), x(0f, -0.85f), y(0f, -0.85f))
        all.cubicTo(x(0.55f, -1.25f), y(0.55f, -1.25f), x(0.95f, -0.45f), y(0.95f, -0.45f), 0f, 0f)
        all.close()
    }
    drawPath(all, color)
    drawLine(color, Offset(0f, 0.1f), Offset(0.18f, 1.15f), 0.14f, StrokeCap.Round)
}

private val LEAF =
    Path().apply {
        moveTo(0f, -1.1f)
        cubicTo(0.75f, -0.6f, 0.75f, 0.35f, 0f, 0.8f)
        cubicTo(-0.75f, 0.35f, -0.75f, -0.6f, 0f, -1.1f)
        close()
    }

private fun DrawScope.leaf(color: Color) {
    drawPath(LEAF, color)
    drawLine(color, Offset(0f, 0.75f), Offset(0.06f, 1.25f), 0.1f, StrokeCap.Round)
    val vein = Color(0xFF0B0F17).copy(alpha = color.alpha * 0.7f)
    drawLine(vein, Offset(0f, -0.8f), Offset(0f, 0.75f), 0.06f, StrokeCap.Round)
    for (y in listOf(-0.3f, 0.1f, 0.45f)) for (side in listOf(1f, -1f)) drawLine(vein, Offset(0f, y), Offset(0.33f * side, y - 0.25f), 0.05f, StrokeCap.Round)
}

private val EGG =
    Path().apply {
        moveTo(0f, -1.15f)
        cubicTo(0.6f, -1.15f, 0.85f, -0.1f, 0.85f, 0.25f)
        cubicTo(0.85f, 1.25f, -0.85f, 1.25f, -0.85f, 0.25f)
        cubicTo(-0.85f, -0.1f, -0.6f, -1.15f, 0f, -1.15f)
        close()
    }

private fun DrawScope.egg(color: Color) {
    drawPath(EGG, color)
    val paint = Color.White.copy(alpha = color.alpha)
    for (i in 0 until 6) {
        val x = -0.72f + i * 0.24f
        drawLine(paint, Offset(x, if (i % 2 == 0) 0.3f else 0.1f), Offset(x + 0.24f, if (i % 2 == 0) 0.1f else 0.3f), 0.09f, StrokeCap.Round)
    }
    for (x in listOf(-0.3f, 0f, 0.3f)) drawCircle(paint, 0.08f, Offset(x, -0.35f))
    for (x in listOf(-0.4f, 0f, 0.4f)) drawCircle(paint, 0.08f, Offset(x, 0.62f))
}
