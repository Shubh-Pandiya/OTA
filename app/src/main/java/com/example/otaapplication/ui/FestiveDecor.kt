package com.example.otaapplication.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Background tint (only ever a whisper over the light background) and a dark ink for the greeting. */
class FestiveColors(val tint: Color, val ink: Color, val tintTop: Color = tint)

val FestiveMotif.colors: FestiveColors
    get() = when (this) {
        FestiveMotif.GARLAND -> FestiveColors(Color(0xFFFFEEE6), Color(0xFFAD3A22))
        FestiveMotif.FLOWER -> FestiveColors(Color(0xFFFFF6D6), Color(0xFF805A00))
        FestiveMotif.LILY -> FestiveColors(Color(0xFFF1F5F8), Color(0xFF4A5864))
        FestiveMotif.KITE -> FestiveColors(Color(0xFFE8F3FD), Color(0xFF1C5A94))
        FestiveMotif.SANTA_HAT -> FestiveColors(Color(0xFFFDEBEA), Color(0xFFB3261E))
        FestiveMotif.DIYA -> FestiveColors(Color(0xFFFFF0D9), Color(0xFF964800))
        FestiveMotif.COLOURS -> FestiveColors(Color(0xFFFCEDF6), Color(0xFFA8125A), tintTop = Color(0xFFFFF7DC))
        FestiveMotif.CRESCENT -> FestiveColors(Color(0xFFE9F6EE), Color(0xFF1B6B3A))
        FestiveMotif.FLAG -> FestiveColors(Color(0xFFE9F6E9), Color(0xFF0D3B8E), tintTop = Color(0xFFFFF0E1))
        FestiveMotif.RAKHI -> FestiveColors(Color(0xFFFDEEF3), Color(0xFFAD1457))
        FestiveMotif.FEATHER -> FestiveColors(Color(0xFFE8F5F3), Color(0xFF00695C))
        FestiveMotif.MODAK -> FestiveColors(Color(0xFFFFF2DE), Color(0xFF964800))
    }

/**
 * Home's background: plain under the top bar, warming to the festival's tint towards the cat's floor.
 * [top] and [bottom] come from animated colours so a theme fades in and out.
 */
fun festiveBrush(plain: Color, top: Color, bottom: Color) = Brush.verticalGradient(0f to plain, 0.45f to top, 1f to bottom)

/** Today's date, which turns over at midnight while the screen stays open (checked each minute, cheap and sleep-proof). */
@Composable
fun rememberToday(): LocalDate {
    val today by produceState(LocalDate.now()) {
        while (true) {
            val now = LocalDateTime.now()
            val untilMidnight = Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay()).toMillis()
            delay(min(untilMidnight + 200, 60_000L))
            value = LocalDate.now()
        }
    }
    return Festivals.debugToday ?: today
}

/** One quiet line above the Home cards: "✦ Merry Christmas ✦". */
@Composable
fun FestiveGreeting(festival: Festival, today: LocalDate, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.Center) {
        Text(
            "✦  ${festival.line(today)}  ✦",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.4.sp,
            color = festival.motif.colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Where the cat is in its own 64 x 44 drawing units, for the pose being drawn. */
internal class CatAnchors(
    val head: Offset,
    val body: Offset,
    /** Arc round the neck, in degrees (0 = towards the nose, 90 = down). */
    val neckFrom: Float,
    val neckTo: Float,
    /** Ground spot in front of the paws, for a diya or a modak. */
    val front: Offset,
    /** Spot on the back where a kite string or a flag stick is held. */
    val back: Offset
)

private val ROSE = Color(0xFFE53935)
private val JASMINE = Color(0xFFFFFFFF)
private val OUTLINE = Color(0x33000000)
private val GOLD = Color(0xFFFFC107)

/** Things drawn behind the cat (sky and sticks). */
internal fun DrawScope.festiveBehind(motif: FestiveMotif, a: CatAnchors, clock: Float) {
    when (motif) {
        FestiveMotif.KITE -> kite(a, clock)
        FestiveMotif.FLAG -> flag(a, clock)
        FestiveMotif.CRESCENT -> crescent(a, clock)
        else -> Unit
    }
}

/** Things the cat wears, or sets down in front of it. */
internal fun DrawScope.festiveFront(motif: FestiveMotif, a: CatAnchors, clock: Float) {
    when (motif) {
        FestiveMotif.GARLAND -> garland(a)
        FestiveMotif.RAKHI -> rakhi(a)
        FestiveMotif.FLOWER -> earFlower(a.head, Color(0xFFFFE03A), Color(0xFFE65100))
        FestiveMotif.LILY -> earFlower(a.head, JASMINE, Color(0xFFFFC94A))
        FestiveMotif.SANTA_HAT -> santaHat(a.head)
        FestiveMotif.FEATHER -> feather(a.head, clock)
        FestiveMotif.COLOURS -> gulal(a)
        FestiveMotif.DIYA -> diya(a.front, clock)
        FestiveMotif.MODAK -> modak(a.front)
        else -> Unit
    }
}

private fun neckPoint(a: CatAnchors, t: Float, sag: Float): Offset {
    val deg = a.neckFrom + (a.neckTo - a.neckFrom) * t
    val r = 9.4f + sag * sin(PI.toFloat() * t)
    val rad = deg * PI.toFloat() / 180f
    return Offset(a.head.x + cos(rad) * r, a.head.y + sin(rad) * r)
}

private fun DrawScope.garland(a: CatAnchors) {
    val n = 11
    for (i in 0 until n) {
        val p = neckPoint(a, i / (n - 1f), sag = 2.2f)
        if (i % 2 == 0) {
            drawCircle(ROSE, radius = 1.9f, center = p)
            drawCircle(Color(0xFFB71C1C), radius = 0.7f, center = p)
        } else {
            drawCircle(JASMINE, radius = 1.6f, center = p)
            drawCircle(OUTLINE, radius = 1.6f, center = p, style = Stroke(0.3f))
        }
    }
}

private fun DrawScope.rakhi(a: CatAnchors) {
    val thread = Path()
    for (i in 0..16) {
        val p = neckPoint(a, i / 16f, sag = 1.2f)
        if (i == 0) thread.moveTo(p.x, p.y) else thread.lineTo(p.x, p.y)
    }
    drawPath(thread, Color(0xFFC62828), style = Stroke(width = 1.5f, cap = StrokeCap.Round))
    drawPath(thread, GOLD, style = Stroke(width = 0.5f, cap = StrokeCap.Round))
    val c = neckPoint(a, 0.45f, sag = 1.8f)
    for (k in 0 until 8) {
        val ang = k * PI.toFloat() / 4f
        drawCircle(GOLD, radius = 1.7f, center = Offset(c.x + cos(ang) * 2.6f, c.y + sin(ang) * 2.6f))
    }
    drawCircle(Color(0xFFD81B60), radius = 2.2f, center = c)
    drawCircle(Color.White, radius = 0.8f, center = c)
}

private fun DrawScope.earFlower(head: Offset, petal: Color, middle: Color) {
    val c = Offset(head.x - 6.5f, head.y - 9f)
    for (k in 0 until 5) {
        val ang = k * 2f * PI.toFloat() / 5f - PI.toFloat() / 2f
        val p = Offset(c.x + cos(ang) * 2.7f, c.y + sin(ang) * 2.7f)
        drawCircle(petal, radius = 2.3f, center = p)
        drawCircle(OUTLINE, radius = 2.3f, center = p, style = Stroke(0.3f))
    }
    drawCircle(middle, radius = 1.6f, center = c)
}

private fun DrawScope.santaHat(c: Offset) {
    val cone = Path().apply {
        moveTo(c.x - 7.5f, c.y - 9.5f)
        cubicTo(c.x - 6f, c.y - 18f, c.x - 10f, c.y - 22f, c.x - 13f, c.y - 19.5f)
        cubicTo(c.x - 4f, c.y - 24f, c.x + 4f, c.y - 18f, c.x + 8.5f, c.y - 9.5f)
        close()
    }
    drawPath(cone, Color(0xFFD32F2F))
    drawPath(cone, Color(0x22000000), style = Stroke(0.4f))
    drawRoundRect(JASMINE, topLeft = Offset(c.x - 9f, c.y - 12f), size = Size(18.5f, 4.4f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.2f))
    drawRoundRect(OUTLINE, topLeft = Offset(c.x - 9f, c.y - 12f), size = Size(18.5f, 4.4f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.2f), style = Stroke(0.35f))
    drawCircle(JASMINE, radius = 2.4f, center = Offset(c.x - 13f, c.y - 19.5f))
    drawCircle(OUTLINE, radius = 2.4f, center = Offset(c.x - 13f, c.y - 19.5f), style = Stroke(0.35f))
}

private fun DrawScope.feather(head: Offset, clock: Float) {
    val sway = sin(clock * 1.4f) * 4f
    rotate(sway - 18f, pivot = Offset(head.x - 3f, head.y - 7f)) {
        val base = Offset(head.x - 3f, head.y - 7f)
        val eye = Offset(base.x, base.y - 15f)
        drawLine(Color(0xFF6D8B3A), base, Offset(eye.x, eye.y + 3f), strokeWidth = 0.9f, cap = StrokeCap.Round)
        drawOval(Color(0xFF43A047), Offset(eye.x - 4f, eye.y - 5.5f), Size(8f, 10.5f))
        drawOval(Color(0xFFC9A227), Offset(eye.x - 2.9f, eye.y - 4f), Size(5.8f, 7.4f))
        drawOval(Color(0xFF00897B), Offset(eye.x - 2.2f, eye.y - 3f), Size(4.4f, 5.6f))
        drawOval(Color(0xFF1A237E), Offset(eye.x - 1.3f, eye.y - 1.6f), Size(2.6f, 3.2f))
    }
}

private fun DrawScope.gulal(a: CatAnchors) {
    val spots = listOf(
        Triple(Offset(-9f, -3f), 2.6f, Color(0xFFEC407A)),
        Triple(Offset(-2f, 2f), 2.1f, Color(0xFF43A047)),
        Triple(Offset(5f, -4f), 2.4f, Color(0xFFFDD835)),
        Triple(Offset(10f, 2.5f), 1.8f, Color(0xFF1E88E5)),
        Triple(Offset(-13f, 3f), 1.5f, Color(0xFF8E24AA))
    )
    for ((d, r, color) in spots) {
        drawCircle(color.copy(alpha = 0.88f), radius = r, center = a.body + d)
        drawCircle(color.copy(alpha = 0.35f), radius = r * 0.55f, center = a.body + d + Offset(r * 0.9f, r * 0.5f))
    }
    drawCircle(Color(0xFFEC407A).copy(alpha = 0.85f), radius = 1.9f, center = Offset(a.head.x - 4f, a.head.y + 3.5f))
    drawCircle(Color(0xFF26C6DA).copy(alpha = 0.85f), radius = 1.3f, center = Offset(a.head.x - 1f, a.head.y - 7f))
}

private fun DrawScope.diya(p: Offset, clock: Float) {
    val flicker = 1f + sin(clock * 9f) * 0.08f + sin(clock * 13.7f) * 0.05f
    val flame = Offset(p.x + 1.2f, p.y - 4.2f)
    drawCircle(Color(0xFFFFD54F).copy(alpha = 0.28f), radius = 5.5f * flicker, center = Offset(flame.x, flame.y - 2f))
    val bowl = Path().apply {
        moveTo(p.x - 5f, p.y - 3.6f)
        lineTo(p.x + 4f, p.y - 3.6f)
        lineTo(p.x + 6.2f, p.y - 4.6f)
        cubicTo(p.x + 5f, p.y - 0.4f, p.x + 2f, p.y, p.x, p.y)
        cubicTo(p.x - 3f, p.y, p.x - 5f, p.y - 1.4f, p.x - 5f, p.y - 3.6f)
        close()
    }
    drawPath(bowl, Color(0xFFB5541C))
    drawLine(Color(0xFF7A3510), Offset(p.x - 5f, p.y - 3.6f), Offset(p.x + 4f, p.y - 3.6f), strokeWidth = 0.7f, cap = StrokeCap.Round)
    drawCircle(Color(0xFFFFC107), radius = 0.7f, center = Offset(p.x - 1.5f, p.y - 1.8f))
    drawCircle(Color(0xFFFFC107), radius = 0.7f, center = Offset(p.x + 1.5f, p.y - 1.8f))
    val h = 5.2f * flicker
    fun drop(w: Float, hh: Float, color: Color) = drawPath(Path().apply {
        moveTo(flame.x, flame.y - hh)
        cubicTo(flame.x + w, flame.y - hh * 0.45f, flame.x + w, flame.y, flame.x, flame.y)
        cubicTo(flame.x - w, flame.y, flame.x - w, flame.y - hh * 0.45f, flame.x, flame.y - hh)
        close()
    }, color)
    drop(1.9f, h, Color(0xFFFF8F00))
    drop(1.0f, h * 0.62f, Color(0xFFFFEB3B))
}

private fun DrawScope.modak(p: Offset) = scale(1.3f, pivot = p) {
    drawOval(GOLD, Offset(p.x - 6.5f, p.y - 1.6f), Size(13f, 2.6f))
    drawOval(Color(0x33000000), Offset(p.x - 6.5f, p.y - 1.6f), Size(13f, 2.6f), style = Stroke(0.3f))
    val top = Offset(p.x, p.y - 10f)
    val body = Path().apply {
        moveTo(top.x, top.y)
        cubicTo(p.x + 1.5f, p.y - 7f, p.x + 5f, p.y - 4.5f, p.x + 4.5f, p.y - 1.2f)
        lineTo(p.x - 4.5f, p.y - 1.2f)
        cubicTo(p.x - 5f, p.y - 4.5f, p.x - 1.5f, p.y - 7f, top.x, top.y)
        close()
    }
    drawPath(body, Color(0xFFFFE7C2))
    drawPath(body, Color(0xCCA0522D), style = Stroke(0.45f))
    for (dx in floatArrayOf(-2.6f, 0f, 2.6f)) {
        val pleat = Path().apply { moveTo(top.x, top.y + 0.6f); quadraticTo(p.x + dx * 0.7f, p.y - 5f, p.x + dx, p.y - 1.4f) }
        drawPath(pleat, Color(0xCCB07A3C), style = Stroke(0.45f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.kite(a: CatAnchors, clock: Float) {
    val c = Offset(-3f + sin(clock * 0.9f) * 1.5f, 6f + sin(clock * 1.7f) * 1.2f)
    val string = Path().apply { moveTo(c.x, c.y + 7f); quadraticTo(c.x + 4f, a.back.y - 4f, a.back.x, a.back.y) }
    drawPath(string, Color(0x88545454), style = Stroke(0.45f))
    rotate(sin(clock * 1.3f) * 7f, pivot = c) {
        val diamond = Path().apply { moveTo(c.x, c.y - 7.5f); lineTo(c.x + 6f, c.y); lineTo(c.x, c.y + 7f); lineTo(c.x - 6f, c.y); close() }
        drawPath(diamond, Color(0xFFE91E63))
        drawPath(Path().apply { moveTo(c.x, c.y - 7.5f); lineTo(c.x + 6f, c.y); lineTo(c.x - 6f, c.y); close() }, Color(0xFFFFC107))
        drawCircle(Color(0xFF3949AB), radius = 1.5f, center = Offset(c.x, c.y + 1.8f))
        drawLine(Color(0x66000000), Offset(c.x, c.y - 7.5f), Offset(c.x, c.y + 7f), strokeWidth = 0.35f)
        drawPath(diamond, Color(0x33000000), style = Stroke(0.35f))
        drawPath(Path().apply { moveTo(c.x, c.y + 7f); lineTo(c.x - 1.8f, c.y + 9.6f); lineTo(c.x + 1.8f, c.y + 9.6f); close() }, Color(0xFFE91E63))
    }
}

private fun DrawScope.crescent(a: CatAnchors, clock: Float) {
    val bob = sin(clock * 1.2f) * 1f
    val c = Offset(a.head.x - 22f, 5f + bob)
    val moon = Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, 5.2f)) }
    val bite = Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset(c.x + 2.6f, c.y - 1.4f), 4.4f)) }
    drawPath(Path.combine(PathOperation.Difference, moon, bite), Color(0xFFF2B705))
    val s = Offset(c.x + 7.5f, c.y - 2.8f)
    val star = Path()
    for (k in 0 until 10) {
        val r = if (k % 2 == 0) 2.4f else 1f
        val ang = -PI.toFloat() / 2f + k * PI.toFloat() / 5f
        val p = Offset(s.x + cos(ang) * r, s.y + sin(ang) * r)
        if (k == 0) star.moveTo(p.x, p.y) else star.lineTo(p.x, p.y)
    }
    star.close()
    drawPath(star, Color(0xFFF2B705))
}

private fun DrawScope.flag(a: CatAnchors, clock: Float) {
    val top = Offset(a.back.x - 5f, (a.back.y - 24f).coerceAtLeast(1f))
    drawLine(Color(0xFF8D6E63), a.back, top, strokeWidth = 0.9f, cap = StrokeCap.Round)
    // Three stripes flying back from the stick, with a soft wave.
    val w = 13f
    val stripe = 3f
    val colors = listOf(Color(0xFFFF9933), Color.White, Color(0xFF138808))
    fun wave(x: Float) = sin(clock * 3f + x * 0.45f) * 0.8f * (x / w)
    for ((i, color) in colors.withIndex()) {
        val band = Path()
        val y0 = top.y + i * stripe
        for (k in 0..6) { val x = k * w / 6f; band.apply { if (k == 0) moveTo(top.x - x, y0 + wave(x)) else lineTo(top.x - x, y0 + wave(x)) } }
        for (k in 6 downTo 0) { val x = k * w / 6f; band.lineTo(top.x - x, y0 + stripe + wave(x)) }
        band.close()
        drawPath(band, color)
    }
    val outline = Path().apply {
        moveTo(top.x, top.y)
        for (k in 1..6) { val x = k * w / 6f; lineTo(top.x - x, top.y + wave(x)) }
        for (k in 6 downTo 0) { val x = k * w / 6f; lineTo(top.x - x, top.y + 3 * stripe + wave(x)) }
        close()
    }
    drawPath(outline, Color(0x33000000), style = Stroke(0.35f))
    drawCircle(Color(0xFF0D3B8E), radius = 1.2f, center = Offset(top.x - w / 2, top.y + 1.5f * stripe + wave(w / 2)), style = Stroke(0.35f))
}
