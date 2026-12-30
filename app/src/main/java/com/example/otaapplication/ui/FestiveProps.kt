package com.example.otaapplication.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import com.example.otaapplication.ui.FestiveMotif.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/*
 * The cat's festive props, one per festival, drawn in the cat's own 64 x 44 units (nose towards +x,
 * ground at y = 44). Everything stays between y ≈ -3 and the ground so it never covers the Home cards.
 */

/** Where the cat is in its own drawing units, for the pose being drawn. */
internal class CatAnchors(
    val head: Offset,
    val body: Offset,
    /** Arc round the neck, in degrees (0 = towards the nose, 90 = down). */
    val neckFrom: Float,
    val neckTo: Float,
    /** Ground spot in front of the paws. */
    val front: Offset,
    /** Spot on the back where a kite string or a flag stick is held. */
    val back: Offset
)

/** Things drawn behind the cat: the sky, and tall things standing behind it. */
internal fun DrawScope.festiveBehind(motif: FestiveMotif, a: CatAnchors, clock: Float) = inked { behind(motif, a, clock) }

private fun DrawScope.behind(motif: FestiveMotif, a: CatAnchors, clock: Float) {
    when (motif) {
        KITE -> kite(a, clock)
        FLAG -> flag(a, clock)
        CRESCENT -> crescent(a, clock)
        COW -> cow(a)
        VEL -> vel(a)
        TRISHUL -> trishul(a)
        GUDI -> gudi(a, clock)
        AHIMSA -> ahimsaHand(a, clock)
        TAZIA -> tazia(a)
        CHARIOT_WHEEL -> chariotWheel(a)
        SWING -> swing(a, clock)
        GEAR -> gear(a, clock)
        DURGA_EYE -> durgaEye(a, clock)
        KASH -> kash(a, clock)
        FIRE_ARROW -> fireArrow(a, clock)
        SIEVE_MOON -> sieveMoon(a)
        KHANDA -> khanda(a, clock)
        SOOP_SUN -> risingSun(a, clock)
        else -> Unit
    }
}

/** Things the cat wears, or sets down in front of it. */
internal fun DrawScope.festiveFront(motif: FestiveMotif, a: CatAnchors, clock: Float) = inked { front(motif, a, clock) }

private fun DrawScope.front(motif: FestiveMotif, a: CatAnchors, clock: Float) {
    val p = a.front
    when (motif) {
        GARLAND -> garland(a)
        RAKHI -> rakhi(a)
        LILY -> earFlower(a.head, Color.White, Color(0xFFFFC94A))
        SANTA_HAT -> santaHat(a.head)
        PARTY_POPPER -> partyPopper(p)
        REWRI -> rewri(p)
        CHAKRA_BADGE -> chakraBadge(a)
        EASTER_EGG -> easterEgg(p)
        PHETA -> pheta(a.head)
        SLATE -> slate(p)
        FEATHER -> feather(a.head, clock)
        COLOURS -> gulal(a)
        DIYA -> diya(p, clock)
        MODAK -> modak(p)
        GITA -> gita(p)
        VEENA -> veena(p)
        BONFIRE -> bonfire(p, clock)
        WHEAT -> wheat(p, clock)
        BOW -> bowAndArrow(p)
        GADA -> scale(1.3f, pivot = p) { gada(p) }
        GOLD_COIN -> goldCoin(p, clock)
        LANTERN -> lantern(p, clock)
        LOTUS -> scale(1.3f, pivot = p) { lotus(p) }
        PADUKA -> scale(1.3f, pivot = p) { paduka(p) }
        SNAKE -> snake(p, clock)
        KALASH -> scale(1.3f, pivot = p) { kalash(p) }
        BANGLES -> bangles(p)
        POOKALAM -> scale(1.3f, pivot = p) { pookalam(p) }
        DHOL -> dhol(p)
        DANDIYA -> dandiya(p, clock)
        GLASSES -> gandhi(a)
        CONCH -> scale(1.3f, pivot = p) { conch(p) }
        DHUNUCHI -> dhunuchi(p, clock)
        COIN_POT -> scale(1.3f, pivot = p) { coinPot(p, clock) }
        SPARKLER -> sparkler(p, clock)
        HILL -> govardhan(p)
        TILAK -> tilakThali(a)
        SOOP_SUN -> soop(p)
        else -> Unit
    }
}

// ---- Helpers ----

private val PI_F = PI.toFloat()
private val ROSE = Color(0xFFE53935)
private val OUTLINE = Color(0x33000000)
private val GOLD = Color(0xFFFFC107)
private val BRASS = Color(0xFFD4A537)
private val WOOD = Color(0xFF8D5524)
private val LEAF = Color(0xFF388E3C)

private fun Offset.at(r: Float, deg: Float): Offset {
    val t = deg * PI_F / 180f
    return Offset(x + cos(t) * r, y + sin(t) * r)
}

private inline fun shape(block: Path.() -> Unit) = Path().apply(block)

// Every prop is drawn twice: first slightly larger in dark ink, then in colour, so it has a thin dark
// rim that stands out against the ginger fur at 58dp. Faint glows and shadows get no rim.
private val INK = Color(0xFF26160F)
private const val INK_EDGE = 0.55f
private var inking = false

private inline fun inked(block: () -> Unit) {
    inking = true
    try { block() } finally { inking = false }
    block()
}

private fun inks(color: Color) = color.alpha >= 0.5f

// Hairline strokes get a proportionally thinner rim so they don't turn into black lines.
private fun inkEdge(width: Float) = minOf(INK_EDGE, width * 0.45f)

private fun widened(style: DrawStyle) =
    if (style is Stroke) Stroke(style.width + 2 * inkEdge(style.width), cap = style.cap, join = StrokeJoin.Round)
    else Stroke(2 * INK_EDGE, join = StrokeJoin.Round)

private fun DrawScope.pPath(path: Path, color: Color, style: DrawStyle = Fill) {
    if (!inking) drawPath(path, color, style = style) else if (inks(color)) drawPath(path, INK, style = widened(style))
}

private fun DrawScope.pCircle(color: Color, radius: Float, center: Offset, style: DrawStyle = Fill) {
    if (!inking) drawCircle(color, radius, center, style = style)
    else if (inks(color)) {
        if (style is Stroke) drawCircle(INK, radius, center, style = widened(style))
        else drawCircle(INK, radius + INK_EDGE, center)
    }
}

private fun DrawScope.pOval(color: Color, topLeft: Offset, size: Size, style: DrawStyle = Fill) {
    if (!inking) drawOval(color, topLeft, size, style = style)
    else if (inks(color)) {
        if (style is Stroke) drawOval(INK, topLeft, size, style = widened(style))
        else drawOval(INK, topLeft - Offset(INK_EDGE, INK_EDGE), Size(size.width + 2 * INK_EDGE, size.height + 2 * INK_EDGE))
    }
}

private fun DrawScope.pRoundRect(color: Color, topLeft: Offset, size: Size, cornerRadius: CornerRadius, style: DrawStyle = Fill) {
    if (!inking) drawRoundRect(color, topLeft, size, cornerRadius, style = style)
    else if (inks(color)) {
        if (style is Stroke) drawRoundRect(INK, topLeft, size, cornerRadius, style = widened(style))
        else drawRoundRect(INK, topLeft - Offset(INK_EDGE, INK_EDGE), Size(size.width + 2 * INK_EDGE, size.height + 2 * INK_EDGE),
            CornerRadius(cornerRadius.x + INK_EDGE, cornerRadius.y + INK_EDGE))
    }
}

private fun DrawScope.pLine(color: Color, start: Offset, end: Offset, strokeWidth: Float, cap: StrokeCap = StrokeCap.Butt) {
    if (!inking) drawLine(color, start, end, strokeWidth, cap)
    else if (inks(color)) drawLine(INK, start, end, strokeWidth + 2 * inkEdge(strokeWidth), StrokeCap.Round)
}

/** Detail clipped inside a shape: the shape's own rim already outlines it. */
private inline fun DrawScope.pClip(path: Path, block: DrawScope.() -> Unit) {
    if (!inking) clipPath(path, block = block)
}

private fun DrawScope.fill(p: Path, color: Color, edge: Color? = OUTLINE, w: Float = 0.35f) {
    pPath(p, color)
    if (edge != null) pPath(p, edge, style = Stroke(w))
}

private fun DrawScope.stick(color: Color, from: Offset, to: Offset, w: Float) =
    pLine(color, from, to, strokeWidth = w, cap = StrokeCap.Round)

private fun DrawScope.dot(color: Color, c: Offset, r: Float) = pCircle(color, radius = r, center = c)

private fun DrawScope.ring(color: Color, c: Offset, r: Float, w: Float) = pCircle(color, radius = r, center = c, style = Stroke(w))

private fun DrawScope.oval(color: Color, c: Offset, w: Float, h: Float, stroke: Float = 0f) {
    val tl = Offset(c.x - w / 2, c.y - h / 2)
    if (stroke > 0f) pOval(color, tl, Size(w, h), style = Stroke(stroke)) else pOval(color, tl, Size(w, h))
}

private fun DrawScope.box(color: Color, x: Float, y: Float, w: Float, h: Float, r: Float = 0f) =
    pRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(r))

/** An almond (leaf, petal, blade) from [base] towards [deg], [width] across at the middle. */
private fun leafPath(base: Offset, deg: Float, len: Float, width: Float): Path {
    val tip = base.at(len, deg)
    val mid = base.at(len / 2, deg)
    val l = mid.at(width, deg + 90f)
    val r = mid.at(width, deg - 90f)
    return shape { moveTo(base.x, base.y); quadraticTo(l.x, l.y, tip.x, tip.y); quadraticTo(r.x, r.y, base.x, base.y); close() }
}

private fun DrawScope.leaf(base: Offset, deg: Float, len: Float, width: Float, color: Color) =
    fill(leafPath(base, deg, len, width), color, Color(0x22000000), 0.25f)

private fun starPath(c: Offset, outer: Float, inner: Float, points: Int, startDeg: Float = -90f) = shape {
    for (k in 0 until points * 2) {
        val p = c.at(if (k % 2 == 0) outer else inner, startDeg + k * 180f / points)
        if (k == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
    }
    close()
}

/** A flame (or a drop) standing on [base], [h] tall. */
private fun flamePath(base: Offset, w: Float, h: Float) = shape {
    moveTo(base.x, base.y - h)
    cubicTo(base.x + w, base.y - h * 0.45f, base.x + w, base.y, base.x, base.y)
    cubicTo(base.x - w, base.y, base.x - w, base.y - h * 0.45f, base.x, base.y - h)
    close()
}

private fun DrawScope.sparkle(c: Offset, r: Float, color: Color) = pPath(starPath(c, r, r * 0.28f, 4), color)

/** A spot in the sky above the cat's back. */
private fun sky(a: CatAnchors) = Offset(a.head.x - 22f, 6f)

/** Ground x just behind the cat, for things that stand there. */
private fun rearX(a: CatAnchors) = a.back.x - 15f

private fun neckPoint(a: CatAnchors, t: Float, sag: Float): Offset {
    val deg = a.neckFrom + (a.neckTo - a.neckFrom) * t
    return a.head.at(10.6f + sag * sin(PI_F * t), deg)
}

// ---- Worn ----

private fun DrawScope.garland(a: CatAnchors) {
    val n = 11
    for (i in 0 until n) {
        val p = neckPoint(a, i / (n - 1f), sag = 2.2f)
        if (i % 2 == 0) {
            dot(ROSE, p, 1.9f)
            dot(Color(0xFFB71C1C), p, 0.7f)
        } else {
            dot(Color.White, p, 1.6f)
            ring(OUTLINE, p, 1.6f, 0.3f)
        }
    }
}

private fun DrawScope.rakhi(a: CatAnchors) {
    val thread = Path()
    for (i in 0..16) {
        val p = neckPoint(a, i / 16f, sag = 1.2f)
        if (i == 0) thread.moveTo(p.x, p.y) else thread.lineTo(p.x, p.y)
    }
    pPath(thread, Color(0xFFC62828), style = Stroke(width = 1.5f, cap = StrokeCap.Round))
    pPath(thread, GOLD, style = Stroke(width = 0.5f, cap = StrokeCap.Round))
    val c = neckPoint(a, 0.45f, sag = 1.8f)
    for (k in 0 until 8) dot(GOLD, c.at(2.6f, k * 45f), 1.7f)
    dot(Color(0xFFD81B60), c, 2.2f)
    dot(Color.White, c, 0.8f)
}

private fun DrawScope.earFlower(head: Offset, petal: Color, middle: Color) {
    val c = Offset(head.x - 6.5f, head.y - 9f)
    for (k in 0 until 5) {
        val p = c.at(2.7f, k * 72f - 90f)
        dot(petal, p, 2.3f)
        ring(OUTLINE, p, 2.3f, 0.3f)
    }
    dot(middle, c, 1.6f)
}

private fun DrawScope.santaHat(c: Offset) {
    val cone = shape {
        moveTo(c.x - 7.5f, c.y - 9.5f)
        cubicTo(c.x - 6f, c.y - 18f, c.x - 10f, c.y - 22f, c.x - 13f, c.y - 19.5f)
        cubicTo(c.x - 4f, c.y - 24f, c.x + 4f, c.y - 18f, c.x + 8.5f, c.y - 9.5f)
        close()
    }
    fill(cone, Color(0xFFD32F2F), Color(0x22000000), 0.4f)
    box(Color.White, c.x - 10.4f, c.y - 12f, 21f, 4.4f, 2.2f)
    pRoundRect(OUTLINE, Offset(c.x - 10.4f, c.y - 12f), Size(21f, 4.4f), CornerRadius(2.2f), style = Stroke(0.35f))
    dot(Color.White, Offset(c.x - 13f, c.y - 19.5f), 2.4f)
    ring(OUTLINE, Offset(c.x - 13f, c.y - 19.5f), 2.4f, 0.35f)
}

private fun DrawScope.feather(head: Offset, clock: Float) {
    val base = Offset(head.x - 3f, head.y - 7f)
    rotate(sin(clock * 1.4f) * 4f - 18f, pivot = base) {
        val eye = Offset(base.x, base.y - 15f)
        stick(Color(0xFF6D8B3A), base, Offset(eye.x, eye.y + 3f), 0.9f)
        oval(Color(0xFF43A047), eye, 8f, 10.5f)
        oval(Color(0xFFC9A227), Offset(eye.x, eye.y - 0.3f), 5.8f, 7.4f)
        oval(Color(0xFF00897B), Offset(eye.x, eye.y - 0.2f), 4.4f, 5.6f)
        oval(Color(0xFF1A237E), eye, 2.6f, 3.2f)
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
        dot(color.copy(alpha = 0.88f), a.body + d, r)
        dot(color.copy(alpha = 0.35f), a.body + d + Offset(r * 0.9f, r * 0.5f), r * 0.55f)
    }
    dot(Color(0xFFEC407A).copy(alpha = 0.85f), Offset(a.head.x - 4f, a.head.y + 3.5f), 1.9f)
    dot(Color(0xFF26C6DA).copy(alpha = 0.85f), Offset(a.head.x - 1f, a.head.y - 7f), 1.3f)
}

/** Gandhi Jayanti: round wire glasses, and his walking stick. */
private fun DrawScope.gandhi(a: CatAnchors) {
    val c = a.head
    val frame = Color(0xFF3E2723)
    stick(Color(0xFFA1887F), Offset(a.front.x + 3f, 44f), Offset(a.front.x + 1f, 21f), 1.2f)
    dot(Color(0xFF8D6E63), Offset(a.front.x + 1f, 21f), 0.8f)
    val near = c + CAT_EYE_NEAR
    val far = c + CAT_EYE_FAR
    for (eye in listOf(near, far)) {
        dot(Color(0x35FFFFFF), eye, 3.9f)
        ring(frame, eye, 3.9f, 0.65f)
    }
    pPath(shape { moveTo(near.x + 3.9f, near.y); quadraticTo(c.x, c.y - 1.4f, far.x - 3.9f, far.y) }, frame, style = Stroke(0.6f))
    stick(frame, near - Offset(3.9f, 0.3f), c - Offset(12.6f, 2.6f), 0.6f)
}

/** Bhai Dooj: a tilak on the forehead and the aarti thali in front. */
private fun DrawScope.tilakThali(a: CatAnchors) {
    val h = a.head
    fill(leafPath(Offset(h.x, h.y - 3.6f), -90f, 3.4f, 1.5f), Color(0xFFD32F2F), null)
    oval(Color.White, Offset(h.x, h.y - 7.6f), 0.9f, 0.6f)
    scale(1.35f, pivot = a.front) { thali(Offset(a.front.x + 4f, 42.4f)) }
}

private fun DrawScope.thali(c: Offset) {
    oval(Color(0xFFB8860B), Offset(c.x, c.y + 0.6f), 13f, 3.8f)
    oval(Color(0xFFFFCA28), c, 12f, 3.2f)
    oval(Color(0xFFB71C1C), Offset(c.x - 2.8f, c.y - 0.7f), 2.8f, 1.8f)
    oval(Color(0xFFE53935), Offset(c.x - 2.8f, c.y - 1.2f), 2.2f, 0.8f)
    oval(Color.White, Offset(c.x + 0.4f, c.y - 0.5f), 2.4f, 1.3f)
    dot(Color(0xFFFF9800), Offset(c.x + 3.2f, c.y - 1.1f), 1.1f)
    dot(Color(0xFFFFA726), Offset(c.x + 4.6f, c.y - 0.6f), 1f)
}

// ---- In front of the paws (p = the ground spot) ----

private fun DrawScope.diya(p: Offset, clock: Float) {
    val flicker = 1f + sin(clock * 9f) * 0.08f + sin(clock * 13.7f) * 0.05f
    val flame = Offset(p.x + 1.2f, p.y - 4.2f)
    dot(Color(0xFFFFD54F).copy(alpha = 0.28f), Offset(flame.x, flame.y - 2f), 5.5f * flicker)
    val bowl = shape {
        moveTo(p.x - 5f, p.y - 3.6f)
        lineTo(p.x + 4f, p.y - 3.6f)
        lineTo(p.x + 6.2f, p.y - 4.6f)
        cubicTo(p.x + 5f, p.y - 0.4f, p.x + 2f, p.y, p.x, p.y)
        cubicTo(p.x - 3f, p.y, p.x - 5f, p.y - 1.4f, p.x - 5f, p.y - 3.6f)
        close()
    }
    pPath(bowl, Color(0xFFC62828))
    stick(Color(0xFF7F0000), Offset(p.x - 5f, p.y - 3.6f), Offset(p.x + 4f, p.y - 3.6f), 0.7f)
    dot(GOLD, Offset(p.x - 1.5f, p.y - 1.8f), 0.7f)
    dot(GOLD, Offset(p.x + 1.5f, p.y - 1.8f), 0.7f)
    pPath(flamePath(flame, 1.9f, 5.2f * flicker), Color(0xFFFF8F00))
    pPath(flamePath(flame, 1f, 3.2f * flicker), Color(0xFFFFEB3B))
}

private fun DrawScope.modak(p: Offset) = scale(1.3f, pivot = p) {
    oval(Color(0xFF2E7D32), Offset(p.x, p.y - 0.3f), 13f, 2.6f)
    oval(OUTLINE, Offset(p.x, p.y - 0.3f), 13f, 2.6f, stroke = 0.3f)
    val top = Offset(p.x, p.y - 10f)
    val body = shape {
        moveTo(top.x, top.y)
        cubicTo(p.x + 1.5f, p.y - 7f, p.x + 5f, p.y - 4.5f, p.x + 4.5f, p.y - 1.2f)
        lineTo(p.x - 4.5f, p.y - 1.2f)
        cubicTo(p.x - 5f, p.y - 4.5f, p.x - 1.5f, p.y - 7f, top.x, top.y)
        close()
    }
    fill(body, Color(0xFFF48FB1), Color(0xFFAD1457), 0.45f)
    for (dx in floatArrayOf(-2.6f, 0f, 2.6f)) {
        val pleat = shape { moveTo(top.x, top.y + 0.6f); quadraticTo(p.x + dx * 0.7f, p.y - 5f, p.x + dx, p.y - 1.4f) }
        pPath(pleat, Color(0xFFC2185B), style = Stroke(0.45f, cap = StrokeCap.Round))
    }
}

/** Gita Jayanti: the Gita open on a wooden rehal stand. */
private fun DrawScope.gita(p: Offset) {
    val x = p.x + 3f
    stick(WOOD, Offset(x - 5f, p.y), Offset(x + 4f, p.y - 8f), 1.4f)
    stick(Color(0xFF6D3B16), Offset(x + 5f, p.y), Offset(x - 4f, p.y - 8f), 1.4f)
    val sp = Offset(x, p.y - 7f)
    for (side in floatArrayOf(-1f, 1f)) {
        fill(shape {
            moveTo(sp.x, sp.y + 0.7f); lineTo(sp.x + side * 7.8f, sp.y - 2.6f)
            lineTo(sp.x + side * 7.8f, sp.y - 7.6f); lineTo(sp.x, sp.y - 4.4f); close()
        }, Color(0xFFC62828))
        fill(shape {
            moveTo(sp.x, sp.y); lineTo(sp.x + side * 7.1f, sp.y - 3f)
            lineTo(sp.x + side * 7.1f, sp.y - 7.8f); lineTo(sp.x, sp.y - 4.8f); close()
        }, Color(0xFFFFF3D6))
        for (k in 1..3) {
            val f = k * 1.1f
            stick(Color(0x88A0522D), Offset(sp.x + side * 1.3f, sp.y - 0.6f - f), Offset(sp.x + side * 6.2f, sp.y - 2.7f - f), 0.3f)
        }
    }
    stick(Color(0xFFFF9800), Offset(sp.x, sp.y - 0.5f), Offset(sp.x + 1.2f, sp.y + 3.5f), 0.5f)
}

/** Vasant Panchami: Saraswati's veena, leaning against the air. */
private fun DrawScope.veena(p: Offset) {
    val base = Offset(p.x + 1.5f, p.y - 4.2f)
    rotate(-58f, pivot = base) {
        val wood = Color(0xFFB71C1C)
        val dark = Color(0xFF212121)
        box(dark, base.x, base.y - 1.3f, 18f, 2.6f, 1.2f)
        for (k in 0..6) stick(GOLD, Offset(base.x + 5f + k * 1.8f, base.y - 1.3f), Offset(base.x + 5f + k * 1.8f, base.y + 1.3f), 0.35f)
        stick(dark, Offset(base.x + 13.5f, base.y + 1f), Offset(base.x + 13.5f, base.y + 2f), 0.8f)
        dot(wood, Offset(base.x + 13.5f, base.y + 3.6f), 2.4f)
        ring(GOLD, Offset(base.x + 13.5f, base.y + 3.6f), 1.4f, 0.35f)
        dot(wood, base, 4.4f)
        ring(GOLD, base, 3.2f, 0.45f)
        ring(Color(0x55000000), base, 4.4f, 0.35f)
        val scroll = Offset(base.x + 19f, base.y - 0.2f)
        dot(dark, scroll, 1.5f)
        dot(GOLD, scroll, 0.6f)
        for (dy in floatArrayOf(-0.5f, 0.5f)) stick(Color(0xCCF5E6C8), Offset(base.x - 2.5f, base.y + dy), Offset(base.x + 18f, base.y + dy * 0.6f), 0.22f)
    }
}

/** Holika Dahan: a small bonfire. */
private fun DrawScope.bonfire(p: Offset, clock: Float) {
    val c = Offset(p.x + 4f, p.y)
    val f = 1f + sin(clock * 8f) * 0.07f + sin(clock * 12.3f) * 0.05f
    dot(Color(0xFFFF9800).copy(alpha = 0.18f), Offset(c.x, c.y - 6f), 8f * f)
    stick(Color(0xFF6D4C41), Offset(c.x - 6f, c.y - 0.8f), Offset(c.x + 5f, c.y - 4.6f), 1.8f)
    stick(Color(0xFF8D6E63), Offset(c.x + 6f, c.y - 0.8f), Offset(c.x - 5f, c.y - 4.6f), 1.8f)
    stick(Color(0xFF5D4037), Offset(c.x - 5f, c.y - 1f), Offset(c.x + 5f, c.y - 1f), 1.6f)
    pPath(flamePath(Offset(c.x - 2.6f, c.y - 2.6f), 2.1f, 7.5f * f), Color(0xFFFF9800))
    pPath(flamePath(Offset(c.x + 2.7f, c.y - 2.6f), 2.1f, 8f / f), Color(0xFFFF9800))
    pPath(flamePath(Offset(c.x, c.y - 2.4f), 3.3f, 11.5f * f), Color(0xFFFF5722))
    pPath(flamePath(Offset(c.x, c.y - 2.6f), 1.7f, 6.5f * f), Color(0xFFFFEB3B))
}

/** Baisakhi: a sheaf of ripe wheat tied with a red band. */
private fun DrawScope.wheat(p: Offset, clock: Float) {
    val tie = Offset(p.x + 4f, p.y - 5f)
    val angles = floatArrayOf(-116f, -106f, -97f, -90f, -83f, -74f, -64f)
    for ((i, deg0) in angles.withIndex()) {
        val deg = deg0 + sin(clock * 1.3f + i) * 2f
        stick(Color(0xFFC9A23A), Offset(tie.x + (i - 3) * 0.55f, p.y), tie.at(10f, deg), 0.55f)
        for (k in 0 until 4) {
            val c = tie.at(10.4f + k * 1.4f, deg)
            leaf(c, deg - 32f, 1.9f, 1f, Color(0xFFE0A82E))
            leaf(c, deg + 32f, 1.9f, 1f, Color(0xFFD4991F))
        }
        stick(Color(0xAAA67C1A), tie.at(16f, deg), tie.at(18.5f, deg), 0.25f)
    }
    stick(Color(0xFFC62828), Offset(tie.x - 2f, tie.y), Offset(tie.x + 2f, tie.y), 1.2f)
}

/** Ram Navami: Ram's bow with an arrow, and a saffron tassel. */
private fun DrawScope.bowAndArrow(p: Offset) {
    val x = p.x + 3f
    val bottom = Offset(x, p.y - 0.5f)
    val top = Offset(x, p.y - 20f)
    stick(Color(0xAA5D4037), bottom, top, 0.3f)
    pPath(shape { moveTo(bottom.x, bottom.y); cubicTo(x + 7.5f, p.y - 6f, x + 7.5f, p.y - 14.5f, top.x, top.y) },
        Color(0xFF6D3B16), style = Stroke(1.5f, cap = StrokeCap.Round))
    stick(GOLD, Offset(x + 5.6f, p.y - 11.6f), Offset(x + 5.6f, p.y - 8.6f), 1.9f)
    val y = p.y - 10.2f
    stick(Color(0xFF8D6E63), Offset(x - 1.5f, y), Offset(x + 10f, y), 0.55f)
    fill(shape { moveTo(x + 12f, y); lineTo(x + 9.6f, y - 1.3f); lineTo(x + 9.6f, y + 1.3f); close() }, Color(0xFF78909C), null)
    leaf(Offset(x - 1.5f, y), -150f, 2.8f, 1.4f, Color(0xFFE53935))
    leaf(Offset(x - 1.5f, y), 150f, 2.8f, 1.4f, Color(0xFFE53935))
    fill(flamePath(Offset(x + 5.6f, p.y - 4.2f), 1.1f, -4.4f), Color(0xFFFF9800), null)
}

/** Hanuman Jayanti: Hanuman's gada resting on its head. */
private fun DrawScope.gada(p: Offset) {
    val ball = Offset(p.x + 3.5f, p.y - 4.6f)
    val end = Offset(ball.x + 7.5f, ball.y - 14f)
    stick(Color(0xFF8D5524), ball, end, 1.5f)
    for (t in floatArrayOf(0.55f, 0.75f)) {
        val c = Offset(ball.x + (end.x - ball.x) * t, ball.y + (end.y - ball.y) * t)
        dot(Color(0xFFC62828), c, 1f)
    }
    dot(GOLD, end, 1.2f)
    dot(Color(0xFFE6A100), ball.at(4.4f, -62f), 1.5f)
    dot(Color(0xFFF5B400), ball, 4.7f)
    for (dx in floatArrayOf(-2.6f, 0f, 2.6f)) {
        pPath(shape { moveTo(ball.x + dx * 0.55f, ball.y - 4.5f); quadraticTo(ball.x + dx * 1.4f, ball.y, ball.x + dx * 0.55f, ball.y + 4.5f) },
            Color(0x99A86A00), style = Stroke(0.4f))
    }
    ring(Color(0x66A86A00), ball, 4.7f, 0.35f)
    dot(Color(0x77FFFFFF), Offset(ball.x - 1.6f, ball.y - 1.8f), 1.2f)
    dot(Color(0xFFC62828), Offset(ball.x, ball.y + 0.3f), 0.8f)
}

/** Akshaya Tritiya: a shining gold coin and two more lying by it. */
private fun DrawScope.goldCoin(p: Offset, clock: Float) {
    val c = Offset(p.x + 4f, p.y - 5.2f)
    oval(Color(0xFFE0A000), Offset(p.x - 0.5f, p.y - 0.8f), 5f, 1.8f)
    oval(Color(0xFFFFC928), Offset(p.x - 0.5f, p.y - 1.1f), 5f, 1.6f)
    oval(Color(0xFFE0A000), Offset(p.x + 9.5f, p.y - 0.7f), 4.4f, 1.6f)
    dot(Color(0xFFFFC107), c, 5.2f)
    ring(Color(0xFFE0A000), c, 3.9f, 0.6f)
    ring(Color(0x88A06A00), c, 5.2f, 0.4f)
    pPath(starPath(c, 2.4f, 1.1f, 8), Color(0xFFE08E00))
    dot(Color(0x88FFFFFF), Offset(c.x - 2f, c.y - 2.2f), 1f)
    sparkle(Offset(c.x + 4.6f, c.y - 4.6f), 1.8f + sin(clock * 3f) * 0.7f, Color(0xFFFFB300))
    sparkle(Offset(c.x - 5.2f, c.y - 2.4f), 1.1f + cos(clock * 2.6f) * 0.5f, Color(0xFFFFB300))
}

/** Bakrid: a brass Eid lantern with a teal glow and a crescent on top. */
private fun DrawScope.lantern(p: Offset, clock: Float) {
    val x = p.x + 4f
    val b = p.y
    dot(Color(0xFFFFE082).copy(alpha = 0.3f + sin(clock * 2f) * 0.06f), Offset(x, b - 6.5f), 6.8f)
    box(BRASS, x - 4f, b - 1.6f, 8f, 1.6f, 0.6f)
    val body = shape {
        moveTo(x - 3.2f, b - 1.6f); lineTo(x - 4.3f, b - 7f); lineTo(x - 2.7f, b - 10.2f)
        lineTo(x + 2.7f, b - 10.2f); lineTo(x + 4.3f, b - 7f); lineTo(x + 3.2f, b - 1.6f); close()
    }
    fill(body, Color(0xFF26A69A), Color(0xFF8D6E1A), 0.5f)
    fill(shape { moveTo(x - 1.6f, b - 2.6f); lineTo(x - 2.3f, b - 7f); lineTo(x - 1.4f, b - 9.2f); lineTo(x + 1.4f, b - 9.2f); lineTo(x + 2.3f, b - 7f); lineTo(x + 1.6f, b - 2.6f); close() },
        Color(0xFFFFF59D), null)
    stick(BRASS, Offset(x - 4.3f, b - 7f), Offset(x + 4.3f, b - 7f), 0.5f)
    stick(BRASS, Offset(x, b - 2f), Offset(x, b - 9.8f), 0.4f)
    fill(shape { moveTo(x - 2.9f, b - 10.2f); quadraticTo(x - 2.7f, b - 14f, x, b - 15.4f); quadraticTo(x + 2.7f, b - 14f, x + 2.9f, b - 10.2f); close() }, BRASS)
    stick(BRASS, Offset(x, b - 15.4f), Offset(x, b - 16.6f), 0.5f)
    val moon = shape { addOval(Rect(Offset(x, b - 17.8f), 1.3f)) }
    val bite = shape { addOval(Rect(Offset(x + 0.7f, b - 18.2f), 1.1f)) }
    pPath(Path.combine(PathOperation.Difference, moon, bite), BRASS)
}

/** Buddha Purnima: a pink lotus on its pad. */
private fun DrawScope.lotus(p: Offset) {
    val c = Offset(p.x + 4f, p.y - 2.4f)
    oval(Color(0xFF66BB6A), Offset(c.x, p.y - 1f), 15f, 3.4f)
    oval(Color(0xFF43A047), Offset(c.x, p.y - 1f), 15f, 3.4f, stroke = 0.35f)
    for (deg in floatArrayOf(-160f, -128f, -52f, -20f)) leaf(c, deg, 6.6f, 3.4f, Color(0xFFF8BBD0))
    for (deg in floatArrayOf(-112f, -90f, -68f)) leaf(c, deg, 8f, 3.8f, Color(0xFFF48FB1))
    dot(Color(0xFFFFD54F), Offset(c.x, c.y - 1.6f), 1.2f)
}

/** Guru Purnima: the guru's wooden padukas with a marigold. */
private fun DrawScope.paduka(p: Offset) {
    for ((i, dx) in floatArrayOf(0f, 7.5f).withIndex()) {
        val c = Offset(p.x + dx, p.y - 1.8f - i * 0.5f)
        oval(Color(0xFF5D1029), Offset(c.x, c.y + 0.8f), 9f, 3.4f)
        oval(Color(0xFFAD1457), c, 9f, 3.4f)
        stick(GOLD, Offset(c.x + 2.2f, c.y), Offset(c.x + 2.2f, c.y - 3f), 0.8f)
        dot(GOLD, Offset(c.x + 2.2f, c.y - 3.4f), 1f)
    }
    for (k in 0 until 6) dot(Color(0xFFFFD600), Offset(p.x + 3.6f, p.y - 4.6f).at(0.9f, k * 60f), 0.8f)
    dot(Color(0xFFD32F2F), Offset(p.x + 3.6f, p.y - 4.6f), 0.6f)
}

/** Nag Panchami: a friendly little cobra, coiled. */
private fun DrawScope.snake(p: Offset, clock: Float) {
    val green = Color(0xFF43A047)
    val c = Offset(p.x + 4f, p.y - 1.7f)
    val sway = sin(clock * 1.6f) * 0.8f
    oval(Color(0xFF2E7D32), Offset(c.x, c.y + 0.2f), 11f, 3.4f)
    oval(green, Offset(c.x, c.y - 1.4f), 9f, 3f)
    for (dx in floatArrayOf(-3f, 0f, 3f)) dot(Color(0xFFFFEE58), Offset(c.x + dx, c.y - 1.4f), 0.5f)
    val head = Offset(c.x + 1.2f + sway, c.y - 13.5f)
    pPath(shape { moveTo(c.x - 1f, c.y - 2.4f); cubicTo(c.x - 3.5f, c.y - 7f, c.x + 3f, c.y - 8.5f, head.x, head.y + 2f) },
        green, style = Stroke(2.4f, cap = StrokeCap.Round))
    oval(green, head, 5.4f, 4.6f)
    oval(Color(0xFFC5E1A5), Offset(head.x, head.y + 0.8f), 2.2f, 2.4f)
    dot(Color(0xFF1B1B1B), Offset(head.x - 1f, head.y - 0.7f), 0.45f)
    dot(Color(0xFF1B1B1B), Offset(head.x + 1f, head.y - 0.7f), 0.45f)
    if (sin(clock * 5f) > 0.3f) {
        stick(Color(0xFFE53935), Offset(head.x, head.y + 2.2f), Offset(head.x, head.y + 3.4f), 0.3f)
        stick(Color(0xFFE53935), Offset(head.x, head.y + 3.4f), Offset(head.x - 0.5f, head.y + 4f), 0.25f)
        stick(Color(0xFFE53935), Offset(head.x, head.y + 3.4f), Offset(head.x + 0.5f, head.y + 4f), 0.25f)
    }
}

/** Varalakshmi Vrat: a brass kalash with mango leaves and a coconut. */
private fun DrawScope.kalash(p: Offset) {
    val c = Offset(p.x + 4f, p.y - 4.6f)
    val mouth = Offset(c.x, c.y - 6.6f)
    for (deg in floatArrayOf(-165f, -135f, -45f, -15f)) leaf(mouth, deg, 5.8f, 2.2f, LEAF)
    oval(Color(0xFF8D6E63), Offset(c.x, c.y - 9.4f), 4.4f, 5f)
    stick(Color(0xFFD32F2F), Offset(c.x - 2.1f, c.y - 8.6f), Offset(c.x + 2.1f, c.y - 8.6f), 0.7f)
    box(Color(0xFFB8860B), c.x - 2.2f, c.y - 6f, 4.4f, 2.2f)
    box(BRASS, c.x - 3.1f, c.y - 6.8f, 6.2f, 1.2f, 0.5f)
    dot(BRASS, c, 4.6f)
    ring(Color(0x66A86A00), c, 4.6f, 0.35f)
    stick(Color(0xFFD32F2F), Offset(c.x - 4.3f, c.y - 1.2f), Offset(c.x + 4.3f, c.y - 1.2f), 0.5f)
    for (dx in floatArrayOf(-2f, 0f, 2f)) dot(Color(0xFFD32F2F), Offset(c.x + dx, c.y + 1.4f), 0.6f)
}

/** Hartalika Teej: a stand of green bangles. */
private fun DrawScope.bangles(p: Offset) {
    val x = p.x + 4f
    oval(Color(0xFF8D6E63), Offset(x, p.y - 0.8f), 7f, 1.8f)
    stick(Color(0xFF6D4C41), Offset(x, p.y - 1f), Offset(x, p.y - 15f), 0.9f)
    dot(Color(0xFF6D4C41), Offset(x, p.y - 15.4f), 0.8f)
    for (k in 0 until 6) {
        val color = if (k % 3 == 2) GOLD else if (k % 2 == 0) Color(0xFF2E7D32) else Color(0xFF66BB6A)
        oval(color, Offset(x, p.y - 3.4f - k * 1.8f), 7.4f, 2.3f, stroke = 0.95f)
    }
}

/** Onam: a pookalam flower carpet. */
private fun DrawScope.pookalam(p: Offset) {
    val c = Offset(p.x + 5f, p.y - 2.2f)
    val rings = listOf(
        16f to Color(0xFF43A047), 13f to Color(0xFFFF9800), 10f to Color(0xFFFFD600),
        7f to Color(0xFFE53935), 4.2f to Color.White, 1.8f to Color(0xFF8E24AA)
    )
    for ((w, color) in rings) oval(color, c, w, w * 0.34f)
    for (k in 0 until 12) {
        val t = k * 30f * PI_F / 180f
        dot(Color(0xFFFFF8E1), Offset(c.x + cos(t) * 5.8f, c.y + sin(t) * 1.97f), 0.45f)
    }
    oval(Color(0x33000000), c, 16f, 5.44f, stroke = 0.3f)
}

/** Anant Chaturdashi: the visarjan dhol. */
private fun DrawScope.dhol(p: Offset) {
    val c = Offset(p.x + 5f, p.y - 4f)
    pPath(shape { moveTo(c.x - 4.5f, c.y - 3.2f); quadraticTo(c.x, c.y - 11f, c.x + 4.5f, c.y - 3.2f) }, Color(0xFF6A1B9A), style = Stroke(0.7f))
    val body = shape {
        moveTo(c.x - 6f, c.y - 2.8f); quadraticTo(c.x, c.y - 4.6f, c.x + 6f, c.y - 2.8f)
        lineTo(c.x + 6f, c.y + 2.8f); quadraticTo(c.x, c.y + 4.6f, c.x - 6f, c.y + 2.8f); close()
    }
    fill(body, Color(0xFFC62828))
    val zig = Path()
    for (k in 0..8) {
        val px = c.x - 5f + k * 1.25f
        val py = if (k % 2 == 0) c.y - 3.1f else c.y + 3.1f
        if (k == 0) zig.moveTo(px, py) else zig.lineTo(px, py)
    }
    pPath(zig, GOLD, style = Stroke(0.4f))
    for (sx in floatArrayOf(-6f, 6f)) {
        oval(Color(0xFFFFF3E0), Offset(c.x + sx, c.y), 2.2f, 6f)
        oval(Color(0x66795548), Offset(c.x + sx, c.y), 2.2f, 6f, stroke = 0.35f)
    }
    stick(WOOD, Offset(c.x + 6.6f, c.y - 1f), Offset(c.x + 10f, c.y - 8f), 0.6f)
}

/** Navratri: a pair of dandiya sticks, tapping. */
private fun DrawScope.dandiya(p: Offset, clock: Float) {
    val c = Offset(p.x + 5f, p.y - 8.5f)
    val tap = abs(sin(clock * 3f)) * 7f
    val colors = listOf(Color(0xFFE91E63), Color(0xFFFFC107), Color(0xFF43A047), Color(0xFF1E88E5))
    for ((i, deg) in floatArrayOf(-62f - tap, -118f + tap).withIndex()) {
        val from = c.at(8f, deg + 180f)
        for (k in 0 until 8) {
            val a0 = from.at(k * 2f, deg)
            stick(colors[(k + i) % colors.size], a0, from.at(k * 2f + 2f, deg), 1.3f)
        }
        dot(GOLD, from.at(16.4f, deg), 0.9f)
        dot(colors[i], from.at(-0.6f, deg), 0.9f)
    }
}

/** Durga Ashtami: a shankh. */
private fun DrawScope.conch(p: Offset) {
    val c = Offset(p.x + 4.5f, p.y - 3.6f)
    val body = shape {
        moveTo(c.x - 7f, c.y - 0.4f)
        cubicTo(c.x - 4f, c.y - 3.8f, c.x + 1f, c.y - 4.6f, c.x + 4f, c.y - 3.4f)
        quadraticTo(c.x + 7.4f, c.y - 2.4f, c.x + 6.6f, c.y + 0.4f)
        quadraticTo(c.x + 6f, c.y + 3.4f, c.x + 2f, c.y + 3.4f)
        cubicTo(c.x - 1.5f, c.y + 3.4f, c.x - 4.5f, c.y + 1.8f, c.x - 7f, c.y - 0.4f)
        close()
    }
    fill(body, Color(0xFFFFF8EE), Color(0x88A1887F), 0.45f)
    oval(Color(0xFFF8BBD0), Offset(c.x + 4.3f, c.y + 0.6f), 3.2f, 4f)
    for (k in 0 until 3) {
        val x0 = c.x - 6f + k * 2.2f
        pPath(shape { moveTo(x0, c.y - 1.2f - k * 0.6f); quadraticTo(x0 + 1.2f, c.y + 1.6f, x0 + 1.8f, c.y + 1.2f + k * 0.4f) },
            Color(0x88A1887F), style = Stroke(0.4f))
    }
    stick(GOLD, Offset(c.x - 0.4f, c.y - 3.9f), Offset(c.x + 0.3f, c.y + 3.3f), 0.9f)
    for (k in 0 until 3) dot(Color(0xFFEFE6DA), Offset(c.x - 3f + k * 2.4f, c.y - 3.8f + abs(k - 1) * 0.3f), 0.7f)
}

/** Maha Navami: a clay dhunuchi with smoke. */
private fun DrawScope.dhunuchi(p: Offset, clock: Float) {
    val x = p.x + 4.5f
    val b = p.y
    val clay = Color(0xFFC62828)
    for (i in 0 until 3) {
        val t = (clock * 0.35f + i / 3f) % 1f
        dot(Color(0xFF9E9E9E).copy(alpha = (1f - t) * 0.4f), Offset(x + sin(t * 6f + i) * 2.2f, b - 11f - t * 15f), 1.6f + t * 2.6f)
    }
    stick(clay, Offset(x - 1f, b - 3f), Offset(x - 6.5f, b - 5.5f), 1.1f)
    oval(clay, Offset(x, b - 0.8f), 5.6f, 1.8f)
    fill(shape { moveTo(x - 1f, b - 1f); lineTo(x - 0.7f, b - 4.6f); lineTo(x + 0.7f, b - 4.6f); lineTo(x + 1f, b - 1f); close() }, clay, null)
    fill(shape { moveTo(x - 5f, b - 9f); quadraticTo(x - 4.6f, b - 4.2f, x, b - 4.2f); quadraticTo(x + 4.6f, b - 4.2f, x + 5f, b - 9f); close() }, clay)
    oval(Color(0xFF424242), Offset(x, b - 9f), 9.6f, 1.8f)
    for (dx in floatArrayOf(-2.4f, 0f, 2.4f)) dot(Color(0xFFFFCA28), Offset(x + dx, b - 9.2f), 0.5f)
    stick(Color(0xFF7F0000), Offset(x - 5f, b - 9f), Offset(x + 5f, b - 9f), 0.4f)
}

/** Dhanteras: a brass pot heaped with coins. */
private fun DrawScope.coinPot(p: Offset, clock: Float) {
    val c = Offset(p.x + 4f, p.y - 4.3f)
    for ((d, r) in listOf(Offset(-2f, -5.8f) to 1.6f, Offset(2.2f, -5.6f) to 1.5f, Offset(0.2f, -6.6f) to 1.7f, Offset(-0.8f, -8f) to 1.5f, Offset(1.4f, -8.4f) to 1.3f)) {
        dot(Color(0xFFFFC107), c + d, r)
        ring(Color(0xFFC79100), c + d, r, 0.3f)
    }
    box(Color(0xFF8E0000), c.x - 2.2f, c.y - 5.4f, 4.4f, 1.6f)
    box(GOLD, c.x - 3.4f, c.y - 6f, 6.8f, 1f, 0.5f)
    dot(Color(0xFFC62828), c, 4.3f)
    ring(Color(0x668E0000), c, 4.3f, 0.35f)
    stick(GOLD, Offset(c.x - 4f, c.y - 1f), Offset(c.x + 4f, c.y - 1f), 0.6f)
    oval(Color(0xFFFFC107), Offset(c.x + 6.4f, p.y - 0.7f), 3.4f, 1.2f)
    oval(Color(0xFFFFB300), Offset(c.x - 6f, p.y - 0.6f), 3f, 1.1f)
    sparkle(Offset(c.x + 3.4f, c.y - 9f), 1.4f + sin(clock * 3.2f) * 0.6f, Color(0xFFFFB300))
}

private fun DrawScope.partyPopper(p: Offset) {
    val c = Offset(p.x + 5f, p.y - 7f)
    val purple = Color(0xFF8650C4)
    rotate(24f, pivot = c) {
        fill(shape {
            moveTo(c.x, c.y + 6f)
            lineTo(c.x - 4.5f, c.y - 5f)
            lineTo(c.x + 4.5f, c.y - 5f)
            close()
        }, purple)
        stick(GOLD, c + Offset(-2.8f, -1f), c + Offset(2.5f, 0f), 1.2f)
        oval(Color(0xFF603292), c + Offset(0f, -5f), 9f, 2.5f)
    }
    stick(Color(0xFFF16689), c + Offset(-3.5f, -9f), c + Offset(-5.5f, -11.5f), 1.3f)
    stick(Color(0xFF2C9B89), c + Offset(4.5f, -9f), c + Offset(7f, -10.5f), 1.4f)
    stick(purple, c + Offset(0f, -14f), c + Offset(-0.5f, -16f), 1.2f)
    dot(GOLD, c + Offset(2.5f, -11.5f), 1.15f)
    dot(Color(0xFFF16689), c + Offset(6f, -15f), 0.9f)
}

private fun DrawScope.rewri(p: Offset) {
    val c = p + Offset(5f, -1.5f)
    oval(Color(0xFF546E7A), c, 15f, 4f)
    oval(Color(0xFFCFD8DC), c + Offset(0f, -1f), 13f, 2.8f)
    for (i in 0..2) {
        val sweet = c + Offset((i - 1) * 4f, if (i == 1) -4f else -2.5f)
        oval(Color(0xFFCD873F), sweet, 4.5f, 3.8f)
        dot(Color(0xFFFFE6B7), sweet + Offset(-0.9f, -0.5f), 0.45f)
        dot(Color(0xFFFFE6B7), sweet + Offset(0.7f, 0.4f), 0.45f)
    }
}

private fun DrawScope.chakraBadge(a: CatAnchors) {
    val c = neckPoint(a, 0.5f, 1f)
    val blue = Color(0xFF17438C)
    dot(Color.White, c, 4.7f)
    ring(blue, c, 4.1f, 0.6f)
    for (i in 0 until 24) {
        stick(blue, c.at(0.8f, i * 15f), c.at(3.8f, i * 15f), 0.22f)
    }
    dot(blue, c, 0.9f)
}

private fun DrawScope.easterEgg(p: Offset) {
    val c = p + Offset(6f, -7f)
    val egg = shape {
        moveTo(c.x, c.y - 7f)
        cubicTo(c.x + 3.4f, c.y - 7f, c.x + 5.3f, c.y - 1f, c.x + 5.3f, c.y + 1f)
        cubicTo(c.x + 5.3f, c.y + 8.5f, c.x - 5.3f, c.y + 8.5f, c.x - 5.3f, c.y + 1f)
        cubicTo(c.x - 5.3f, c.y - 1f, c.x - 3.4f, c.y - 7f, c.x, c.y - 7f)
        close()
    }
    fill(egg, Color(0xFFBA89D6))
    pClip(egg) {
        for (i in -2..2) {
            dot(Color(0xFFFFE48D), c + Offset(i * 2.2f, if (i % 2 == 0) 0.6f else -0.9f), 0.8f)
        }
        stick(Color(0xFFFBDAF2), c + Offset(-6f, 3.5f), c + Offset(6f, 3.5f), 1.1f)
    }
}

private fun DrawScope.pheta(head: Offset) {
    val c = head + Offset(-1f, -8f)
    fill(shape {
        moveTo(c.x - 6f, c.y + 2f)
        lineTo(c.x - 7f, c.y - 4f)
        lineTo(c.x - 4f, c.y - 10f)
        lineTo(c.x + 2f, c.y - 6f)
        lineTo(c.x + 5f, c.y + 1f)
        close()
    }, Color(0xFFC2185B))
    stick(GOLD, c + Offset(-6f, -1f), c + Offset(3.5f, -2f), 1.4f)
    stick(Color(0xFFFFE082), c + Offset(-5f, -4.5f), c + Offset(0.5f, -5.7f), 1.1f)
}

private fun DrawScope.slate(p: Offset) {
    val c = p + Offset(6f, -6.5f)
    rotate(-12f, pivot = c) {
        box(WOOD, c.x - 6.5f, c.y - 5f, 13f, 10f, 1f)
        box(Color(0xFF315D56), c.x - 5.3f, c.y - 3.8f, 10.6f, 7.6f, 0.5f)
        stick(Color.White, c + Offset(-3.3f, 1.5f), c + Offset(-1.7f, -2f), 0.55f)
        stick(Color.White, c + Offset(-1.7f, -2f), c + Offset(0f, 1.5f), 0.55f)
        stick(Color.White, c + Offset(-2.6f, 0.2f), c + Offset(-0.8f, 0.2f), 0.55f)
        stick(Color(0xFFFFE9A3), c + Offset(2.5f, 2.3f), c + Offset(5.5f, 3.7f), 1.25f)
    }
}

/** Choti Diwali: a phuljhadi, sparking. */
private fun DrawScope.sparkler(p: Offset, clock: Float) {
    val base = Offset(p.x + 1.5f, p.y - 1f)
    val tip = Offset(p.x + 7.5f, p.y - 17f)
    stick(Color(0xFF616161), base, tip, 0.6f)
    stick(Color(0xFF9E9E9E), Offset(base.x + (tip.x - base.x) * 0.55f, base.y + (tip.y - base.y) * 0.55f), tip, 1f)
    dot(Color(0xFFFFF59D).copy(alpha = 0.45f), tip, 4.8f)
    for (k in 0 until 14) {
        val deg = k * 360f / 14f + k * 7f
        val len = 2.6f + 2.6f * abs(sin(clock * 7f + k * 1.7f))
        val color = if (k % 2 == 0) Color(0xFFFFB300) else Color(0xFFFF7043)
        stick(color, tip.at(1.2f, deg), tip.at(len, deg), 0.35f)
        if (k % 3 == 0) dot(Color(0xFFFFD54F), tip.at(len + 0.9f, deg), 0.35f)
    }
    dot(Color.White, tip, 1f)
}

/** Govardhan Puja: Govardhan hill, lifted on a little stick. */
private fun DrawScope.govardhan(p: Offset) {
    val x = p.x + 5f
    val b = p.y - 5f
    stick(Color(0xFF8D6E63), Offset(x, p.y), Offset(x, b), 0.7f)
    oval(Color(0xFF795548), Offset(x, b), 16f, 2.4f)
    fill(shape { moveTo(x - 8f, b); cubicTo(x - 6f, b - 7f, x - 2f, b - 10f, x + 0.5f, b - 10f); cubicTo(x + 4f, b - 10f, x + 6.5f, b - 6f, x + 8f, b); close() },
        Color(0xFF7CB342), Color(0x55335E1A), 0.4f)
    fill(shape { moveTo(x - 4f, b); quadraticTo(x + 1f, b - 6f, x + 6f, b); close() }, Color(0xFF9CCC65), null)
    for ((tx, ty, r) in listOf(Triple(x - 3.6f, b - 8.6f, 1.9f), Triple(x + 3.4f, b - 8.2f, 1.6f))) {
        stick(Color(0xFF6D4C41), Offset(tx, ty + 2.6f), Offset(tx, ty), 0.5f)
        dot(Color(0xFF2E7D32), Offset(tx, ty - 0.6f), r)
    }
    oval(Color(0xFFBDBDBD), Offset(x + 1.5f, b - 2f), 1.6f, 0.9f)
}

/** Chhath Puja: a bamboo soop with fruit (the rising sun is drawn behind). */
private fun DrawScope.soop(p: Offset) {
    val c = Offset(p.x + 5f, p.y)
    val tray = shape {
        moveTo(c.x - 7.5f, c.y - 0.5f); lineTo(c.x + 7.5f, c.y - 0.5f)
        cubicTo(c.x + 7f, c.y - 6f, c.x + 4f, c.y - 9.5f, c.x, c.y - 9.5f)
        cubicTo(c.x - 4f, c.y - 9.5f, c.x - 7f, c.y - 6f, c.x - 7.5f, c.y - 0.5f); close()
    }
    fill(tray, Color(0xFFFDD835), Color(0xFFF57F17), 0.6f)
    pClip(tray) {
        for (k in -3..3) stick(Color(0x669C7A3C), Offset(c.x + k * 2f, c.y), Offset(c.x + k * 1.2f, c.y - 10f), 0.3f)
        for (k in 1..4) stick(Color(0x669C7A3C), Offset(c.x - 8f, c.y - k * 2f), Offset(c.x + 8f, c.y - k * 2f), 0.3f)
    }
    pPath(shape { moveTo(c.x - 4.6f, c.y - 2.4f); quadraticTo(c.x - 3f, c.y - 5.2f, c.x - 0.6f, c.y - 4.6f) }, Color(0xFF7CB342), style = Stroke(1.3f, cap = StrokeCap.Round))
    dot(Color(0xFFE53935), Offset(c.x + 1.2f, c.y - 2.4f), 1.8f)
    dot(Color(0xFF43A047), Offset(c.x + 4.2f, c.y - 2.2f), 1.6f)
    oval(Color(0xFF8D5524), Offset(c.x - 2f, c.y - 1.3f), 2.4f, 1.3f)
    for (dx in floatArrayOf(-5f, 0f, 5f)) dot(Color(0xFFD32F2F), Offset(c.x + dx, c.y - 8.2f + abs(dx) * 0.25f), 0.5f)
}

// ---- Behind the cat ----

private fun DrawScope.kite(a: CatAnchors, clock: Float) {
    val c = Offset(-3f + sin(clock * 0.9f) * 1.5f, 6f + sin(clock * 1.7f) * 1.2f)
    pPath(shape { moveTo(c.x, c.y + 7f); quadraticTo(c.x + 4f, a.back.y - 4f, a.back.x, a.back.y) }, Color(0x88545454), style = Stroke(0.45f))
    rotate(sin(clock * 1.3f) * 7f, pivot = c) {
        val diamond = shape { moveTo(c.x, c.y - 7.5f); lineTo(c.x + 6f, c.y); lineTo(c.x, c.y + 7f); lineTo(c.x - 6f, c.y); close() }
        pPath(diamond, Color(0xFFE91E63))
        pPath(shape { moveTo(c.x, c.y - 7.5f); lineTo(c.x + 6f, c.y); lineTo(c.x - 6f, c.y); close() }, GOLD)
        dot(Color(0xFF3949AB), Offset(c.x, c.y + 1.8f), 1.5f)
        stick(Color(0x66000000), Offset(c.x, c.y - 7.5f), Offset(c.x, c.y + 7f), 0.35f)
        pPath(diamond, OUTLINE, style = Stroke(0.35f))
        pPath(shape { moveTo(c.x, c.y + 7f); lineTo(c.x - 1.8f, c.y + 9.6f); lineTo(c.x + 1.8f, c.y + 9.6f); close() }, Color(0xFFE91E63))
    }
}

private fun DrawScope.crescent(a: CatAnchors, clock: Float) {
    val c = Offset(a.head.x - 22f, 5f + sin(clock * 1.2f))
    val moon = shape { addOval(Rect(c, 5.2f)) }
    val bite = shape { addOval(Rect(Offset(c.x + 2.6f, c.y - 1.4f), 4.4f)) }
    pPath(Path.combine(PathOperation.Difference, moon, bite), Color(0xFFF2B705))
    pPath(starPath(Offset(c.x + 7.5f, c.y - 2.8f), 2.4f, 1f, 5), Color(0xFFF2B705))
}

private fun DrawScope.flag(a: CatAnchors, clock: Float) {
    val top = Offset(a.back.x - 5f, (a.back.y - 24f).coerceAtLeast(1f))
    stick(Color(0xFF8D6E63), a.back, top, 0.9f)
    val w = 13f
    val stripe = 3f
    fun wave(x: Float) = sin(clock * 3f + x * 0.45f) * 0.8f * (x / w)
    for ((i, color) in listOf(Color(0xFFFF9933), Color.White, Color(0xFF138808)).withIndex()) {
        val band = Path()
        val y0 = top.y + i * stripe
        for (k in 0..6) { val x = k * w / 6f; if (k == 0) band.moveTo(top.x - x, y0 + wave(x)) else band.lineTo(top.x - x, y0 + wave(x)) }
        for (k in 6 downTo 0) { val x = k * w / 6f; band.lineTo(top.x - x, y0 + stripe + wave(x)) }
        band.close()
        pPath(band, color)
    }
    val outline = shape {
        moveTo(top.x, top.y)
        for (k in 1..6) { val x = k * w / 6f; lineTo(top.x - x, top.y + wave(x)) }
        for (k in 6 downTo 0) { val x = k * w / 6f; lineTo(top.x - x, top.y + 3 * stripe + wave(x)) }
        close()
    }
    pPath(outline, OUTLINE, style = Stroke(0.35f))
    ring(Color(0xFF0D3B8E), Offset(top.x - w / 2, top.y + 1.5f * stripe + wave(w / 2)), 1.2f, 0.35f)
}

/** Datta Jayanti: Dattatreya's cow, standing behind the cat. */
private fun DrawScope.cow(a: CatAnchors) {
    val g = Offset(a.back.x - 27f, 44f)
    scale(1.4f, pivot = g) { cowAt(g) }
}

private fun DrawScope.cowAt(g: Offset) {
    val white = Color(0xFFFAF7F0)
    val patch = Color(0xFF8D6E63)
    for (dx in floatArrayOf(-4.5f, -2.5f, 3f, 5f)) stick(Color(0xFFD7CCBF), Offset(g.x + dx, g.y - 8f), Offset(g.x + dx, g.y - 0.8f), 1.5f)
    stick(white, Offset(g.x + 6.5f, g.y - 11f), Offset(g.x + 8.2f, g.y - 5f), 0.7f)
    dot(patch, Offset(g.x + 8.3f, g.y - 4.6f), 0.8f)
    oval(white, Offset(g.x + 0.5f, g.y - 10.5f), 14f, 7f)
    oval(Color(0x33000000), Offset(g.x + 0.5f, g.y - 10.5f), 14f, 7f, stroke = 0.35f)
    oval(patch, Offset(g.x + 2.6f, g.y - 11.6f), 4.2f, 3f)
    oval(patch, Offset(g.x - 2.6f, g.y - 9.4f), 3f, 2.4f)
    val h = Offset(g.x - 8f, g.y - 12.4f)
    stick(Color(0xFFBCAAA4), Offset(h.x - 1.2f, h.y - 2f), Offset(h.x - 2.4f, h.y - 4.4f), 0.7f)
    stick(Color(0xFFBCAAA4), Offset(h.x + 1.2f, h.y - 2f), Offset(h.x + 2.4f, h.y - 4.4f), 0.7f)
    oval(white, Offset(h.x - 2.6f, h.y - 1.2f), 2.4f, 1.2f)
    oval(white, Offset(h.x + 2.6f, h.y - 1.2f), 2.4f, 1.2f)
    oval(white, h, 4.4f, 5.2f)
    oval(Color(0x33000000), h, 4.4f, 5.2f, stroke = 0.35f)
    oval(Color(0xFFF8BBD0), Offset(h.x, h.y + 2.2f), 3.6f, 2.2f)
    dot(Color(0xFF3E2723), Offset(h.x - 1f, h.y - 0.6f), 0.4f)
    dot(Color(0xFF3E2723), Offset(h.x + 1f, h.y - 0.6f), 0.4f)
    stick(Color(0xFFC62828), Offset(g.x - 6.6f, g.y - 9.4f), Offset(g.x - 5f, g.y - 7.6f), 0.6f)
    dot(GOLD, Offset(g.x - 5.4f, g.y - 7f), 0.9f)
}

/** Thai Poosam: Murugan's vel, standing behind the cat. */
private fun DrawScope.vel(a: CatAnchors) {
    val base = Offset(a.back.x - 7f, 44f)
    val top = Offset(base.x + 2f, 7f)
    stick(Color(0xFFB8860B), base, top, 1f)
    for (t in floatArrayOf(0.25f, 0.5f, 0.75f)) {
        val c = Offset(base.x + (top.x - base.x) * t, base.y + (top.y - base.y) * t)
        stick(GOLD, Offset(c.x - 0.8f, c.y), Offset(c.x + 0.8f, c.y), 0.6f)
    }
    for (k in 0 until 7) dot(if (k % 2 == 0) Color(0xFFFF9800) else Color(0xFFFFC107), top.at(1.5f, k * 51f), 0.9f)
    val deg = -90f + 7f
    fill(leafPath(Offset(top.x, top.y - 0.6f), deg, 11f, 6.4f), Color(0xFFFFC107), Color(0xFFB8860B), 0.45f)
    val mid = Offset(top.x, top.y - 0.6f).at(5.2f, deg)
    for (k in -1..1) stick(Color.White, mid.at(k * 0.9f, deg).at(1.6f, deg + 90f), mid.at(k * 0.9f, deg).at(1.6f, deg - 90f), 0.35f)
    dot(Color(0xFFD32F2F), mid.at(2.2f, deg), 0.6f)
}

/** Maha Shivaratri: Shiva's trishul with a damru tied on. */
private fun DrawScope.trishul(a: CatAnchors) {
    val x = a.back.x - 9f
    val silver = Color(0xFF8E99A6)
    val tipY = -2f
    val uBottom = 6f
    stick(Color(0xFF6D4C41), Offset(x + 2.5f, 44f), Offset(x, uBottom), 1f)
    pPath(shape { moveTo(x - 4.6f, tipY + 1.6f); cubicTo(x - 4.6f, uBottom, x + 4.6f, uBottom, x + 4.6f, tipY + 1.6f) }, silver, style = Stroke(1.2f, cap = StrokeCap.Round))
    stick(silver, Offset(x, uBottom), Offset(x, tipY + 1f), 1.2f)
    for (tx in floatArrayOf(x - 4.6f, x, x + 4.6f)) {
        val ty = if (tx == x) tipY - 0.4f else tipY + 1.6f
        fill(shape { moveTo(tx, ty - 2.6f); lineTo(tx + 1.2f, ty + 0.2f); lineTo(tx - 1.2f, ty + 0.2f); close() }, silver, null)
    }
    val d = Offset(x + 0.4f, uBottom + 4f)
    fill(shape { moveTo(d.x - 2f, d.y - 2.2f); lineTo(d.x + 2f, d.y - 2.2f); lineTo(d.x, d.y); close() }, Color(0xFF8D5524), null)
    fill(shape { moveTo(d.x - 2f, d.y + 2.2f); lineTo(d.x + 2f, d.y + 2.2f); lineTo(d.x, d.y); close() }, Color(0xFF8D5524), null)
    stick(Color(0xFFD32F2F), Offset(d.x - 2f, d.y - 2.2f), Offset(d.x + 2f, d.y - 2.2f), 0.6f)
    stick(Color(0xFFD32F2F), Offset(d.x - 2f, d.y + 2.2f), Offset(d.x + 2f, d.y + 2.2f), 0.6f)
    stick(Color(0xFFD32F2F), Offset(d.x, d.y), Offset(d.x + 2.6f, d.y + 1.2f), 0.3f)
    dot(Color(0xFF5D4037), Offset(d.x + 2.8f, d.y + 1.4f), 0.45f)
}

/** Ugadi / Gudi Padwa: the gudi, with silk, neem and an upturned copper pot. */
private fun DrawScope.gudi(a: CatAnchors, clock: Float) {
    val x = rearX(a) + 1f
    val topY = 1.5f
    val sway = sin(clock * 1.5f) * 0.7f
    stick(Color(0xFF8D6E63), Offset(x, 44f), Offset(x, topY + 3f), 1.1f)
    for (deg in floatArrayOf(-160f, -135f, -45f, -20f)) leaf(Offset(x, topY + 3.6f), deg, 4f, 1.4f, Color(0xFF558B2F))
    val cloth = shape {
        moveTo(x - 3.4f, topY + 3.6f); lineTo(x + 3.4f, topY + 3.6f)
        quadraticTo(x + 5.6f + sway, topY + 11f, x + 2.2f + sway, topY + 15f)
        lineTo(x - 2.2f + sway, topY + 15f)
        quadraticTo(x - 5.2f + sway, topY + 11f, x - 3.4f, topY + 3.6f); close()
    }
    fill(cloth, Color(0xFF2E7D32))
    stick(GOLD, Offset(x - 2.2f + sway, topY + 14.6f), Offset(x + 2.2f + sway, topY + 14.6f), 0.9f)
    for (k in 0 until 5) dot(if (k % 2 == 0) Color.White else Color(0xFFF48FB1), Offset(x - 3f + k * 1.5f, topY + 6.4f + abs(k - 2) * -0.4f), 0.6f)
    dot(Color(0xFFB0BEC5), Offset(x, topY), 3f)
    ring(Color(0x66455A64), Offset(x, topY), 3f, 0.35f)
    box(Color(0xFF78909C), x - 2f, topY + 2.4f, 4f, 1.4f, 0.4f)
}

/** Mahavir Jayanti: the Jain ahimsa hand with its wheel. */
private fun DrawScope.ahimsaHand(a: CatAnchors, clock: Float) {
    val c = sky(a) + Offset(0f, sin(clock * 1.2f) * 0.8f)
    val skin = Color(0xFFD32F2F)
    val edge = Color(0xFF7F0000)
    val lens = floatArrayOf(4.2f, 5f, 5.2f, 4.6f)
    for ((i, dx) in floatArrayOf(-2.4f, -0.8f, 0.8f, 2.4f).withIndex()) {
        box(skin, c.x + dx - 0.75f, c.y - 3f - lens[i], 1.5f, lens[i] + 1.5f, 0.75f)
        pRoundRect(edge, Offset(c.x + dx - 0.75f, c.y - 3f - lens[i]), Size(1.5f, lens[i] + 1.5f), CornerRadius(0.75f), style = Stroke(0.25f))
    }
    rotate(-38f, pivot = Offset(c.x - 3f, c.y + 1f)) { box(skin, c.x - 3.75f, c.y - 3.4f, 1.6f, 4.6f, 0.8f) }
    box(skin, c.x - 3.3f, c.y - 3.2f, 6.6f, 7.2f, 2.4f)
    pRoundRect(edge, Offset(c.x - 3.3f, c.y - 3.2f), Size(6.6f, 7.2f), CornerRadius(2.4f), style = Stroke(0.3f))
    val w = Offset(c.x, c.y + 0.6f)
    ring(GOLD, w, 1.8f, 0.4f)
    for (k in 0 until 8) stick(GOLD, w, w.at(1.8f, k * 45f), 0.22f)
}

/** Muharram: a small tazia. */
private fun DrawScope.tazia(a: CatAnchors) {
    val x = a.back.x - 22f
    val b = 44f
    box(Color(0xFF6D4C41), x - 6f, b - 2f, 12f, 2f)
    box(Color(0xFF2E7D32), x - 5f, b - 9f, 10f, 7f)
    box(Color(0xFFC62828), x - 3.6f, b - 15f, 7.2f, 6f)
    stick(GOLD, Offset(x - 5.2f, b - 9f), Offset(x + 5.2f, b - 9f), 0.6f)
    stick(GOLD, Offset(x - 3.8f, b - 15f), Offset(x + 3.8f, b - 15f), 0.6f)
    for (dx in floatArrayOf(-2.6f, 0f, 2.6f)) {
        fill(shape { moveTo(dx + x - 0.9f, b - 2.6f); lineTo(dx + x - 0.9f, b - 6f); quadraticTo(dx + x, b - 7.4f, dx + x + 0.9f, b - 6f); lineTo(dx + x + 0.9f, b - 2.6f); close() },
            Color(0xFFFFF3E0), null)
    }
    fill(shape { moveTo(x - 1f, b - 9.6f); lineTo(x - 1f, b - 12.6f); quadraticTo(x, b - 14f, x + 1f, b - 12.6f); lineTo(x + 1f, b - 9.6f); close() }, Color(0xFFFFF3E0), null)
    fill(shape { moveTo(x - 3.2f, b - 15f); cubicTo(x - 4.6f, b - 18f, x - 1.2f, b - 20f, x, b - 22.4f); cubicTo(x + 1.2f, b - 20f, x + 4.6f, b - 18f, x + 3.2f, b - 15f); close() }, GOLD)
    stick(GOLD, Offset(x, b - 22.4f), Offset(x, b - 24f), 0.5f)
    for (sx in floatArrayOf(-5.6f, 5.6f)) {
        box(Color(0xFFFFF3E0), x + sx - 0.6f, b - 13f, 1.2f, 11f)
        dot(GOLD, Offset(x + sx, b - 13.4f), 0.9f)
    }
}

/** Rath Yatra: one of the chariot's wheels. */
private fun DrawScope.chariotWheel(a: CatAnchors) {
    val c = Offset(rearX(a), 44f - 7.6f)
    for (k in 0 until 12) stick(Color(0xFF8D5524), c.at(1.6f, k * 30f), c.at(5.8f, k * 30f), 0.6f)
    ring(Color(0xFFC62828), c, 6.6f, 1.8f)
    ring(GOLD, c, 5.6f, 0.6f)
    for (k in 0 until 8) dot(GOLD, c.at(6.6f, k * 45f + 22.5f), 0.45f)
    dot(Color(0xFF6D3B16), c, 1.7f)
    dot(GOLD, c, 0.7f)
}

/** Hariyali Teej: a flower-roped swing under a leafy branch. */
private fun DrawScope.swing(a: CatAnchors, clock: Float) {
    val x = rearX(a)
    val hook = Offset(x, 0.5f)
    stick(Color(0xFF6D4C41), Offset(x - 9f, 1.4f), Offset(x + 9f, -0.4f), 1.4f)
    for (k in 0 until 7) {
        val bx = x - 8f + k * 2.6f
        leaf(Offset(bx, 1.2f - k * 0.25f), if (k % 2 == 0) 60f else 120f, 3.4f, 1.6f, if (k % 2 == 0) Color(0xFF43A047) else Color(0xFF66BB6A))
    }
    rotate(sin(clock * 1.2f) * 6f, pivot = hook) {
        val seatY = 26f
        for (sx in floatArrayOf(-4f, 4f)) {
            stick(Color(0xFF7CB342), Offset(x + sx, hook.y), Offset(x + sx, seatY), 0.55f)
            for (k in 1..4) dot(if (k % 2 == 0) Color(0xFFF06292) else Color(0xFFFFCA28), Offset(x + sx, hook.y + k * 5f), 0.7f)
        }
        box(Color(0xFFA1887F), x - 5.5f, seatY - 0.6f, 11f, 1.8f, 0.6f)
    }
}

/** Vishwakarma Puja: a turning gear and a hammer. */
private fun DrawScope.gear(a: CatAnchors, clock: Float) {
    val c = sky(a) + Offset(0f, 0.5f)
    val steel = Color(0xFF78909C)
    rotate(clock * 25f, pivot = c) {
        for (k in 0 until 10) rotate(k * 36f, pivot = c) { box(steel, c.x - 1.1f, c.y - 6.8f, 2.2f, 2.6f, 0.3f) }
        dot(steel, c, 5f)
        for (k in 0 until 4) dot(Color(0xFF546E7A), c.at(3f, k * 90f + 45f), 0.9f)
        dot(Color(0xFF455A64), c, 1.8f)
        dot(Color(0xFFCFD8DC), c, 0.8f)
    }
    val h0 = Offset(c.x + 4.5f, c.y + 9f)
    val h1 = Offset(c.x + 10f, c.y + 2.5f)
    stick(Color(0xFF8D5524), h0, h1, 1f)
    rotate(-50f, pivot = h1) { box(Color(0xFF546E7A), h1.x - 3f, h1.y - 1.1f, 6f, 2.2f, 0.4f) }
}

/** Mahalaya: Durga's eye. */
private fun DrawScope.durgaEye(a: CatAnchors, clock: Float) {
    val c = sky(a) + Offset(0f, 1.5f + sin(clock) * 0.6f)
    val w = 7.5f
    val eye = shape {
        moveTo(c.x - w, c.y + 0.6f)
        cubicTo(c.x - 3f, c.y - 4.2f, c.x + 3.5f, c.y - 4.2f, c.x + w, c.y - 1.6f)
        cubicTo(c.x + 3.5f, c.y + 3f, c.x - 3f, c.y + 3.4f, c.x - w, c.y + 0.6f)
        close()
    }
    pPath(eye, Color(0xFFFFF8E1))
    pClip(eye) {
        dot(Color(0xFF3E2723), Offset(c.x + 0.6f, c.y - 0.4f), 2.7f)
        dot(Color.Black, Offset(c.x + 0.6f, c.y - 0.4f), 1.3f)
        dot(Color.White, Offset(c.x + 1.3f, c.y - 1.2f), 0.5f)
    }
    pPath(shape { moveTo(c.x - w - 0.6f, c.y + 0.6f); cubicTo(c.x - 3f, c.y - 4.4f, c.x + 3.5f, c.y - 4.4f, c.x + w, c.y - 1.6f); lineTo(c.x + w + 2.8f, c.y - 3.8f) },
        Color(0xFF1B1B1B), style = Stroke(1.1f, cap = StrokeCap.Round))
    pPath(shape { moveTo(c.x - w, c.y + 0.6f); cubicTo(c.x - 3f, c.y + 3.4f, c.x + 3.5f, c.y + 3f, c.x + w, c.y - 1.6f) }, Color(0xFF3E2723), style = Stroke(0.5f))
    pPath(shape { moveTo(c.x - w + 0.5f, c.y - 4f); quadraticTo(c.x, c.y - 8f, c.x + w + 1f, c.y - 4.8f) }, Color(0xFF1B1B1B), style = Stroke(0.9f, cap = StrokeCap.Round))
    dot(Color(0xFFD32F2F), Offset(c.x - w - 1.8f, c.y - 3.6f), 0.9f)
}

/** Durga Puja: kash flowers swaying behind the cat. */
private fun DrawScope.kash(a: CatAnchors, clock: Float) {
    val x0 = rearX(a)
    for (i in 0 until 5) {
        val bx = x0 - 4f + i * 2.2f
        val sway = sin(clock * 1.1f + i * 0.8f) * 1.6f
        val top = Offset(bx + (i - 2) * 1.8f + sway, 12f + (i % 2) * 3f)
        pPath(shape { moveTo(bx, 44f); quadraticTo(bx, 26f, top.x, top.y) }, Color(0xFF9CCC65), style = Stroke(0.55f))
        val deg = -90f + (i - 2) * 9f + sway * 2f
        fill(leafPath(top, deg, 11f, 4.2f), Color(0xFFFBFBF6), Color(0x55607D8B), 0.35f)
        for (k in 1..3) stick(Color(0x33607D8B), top.at(k * 2.6f, deg), top.at(k * 2.6f + 1.6f, deg + 18f), 0.25f)
    }
}

/** Dussehra: a flaming arrow, flying. */
private fun DrawScope.fireArrow(a: CatAnchors, clock: Float) {
    val c = sky(a) + Offset(2f, 2.5f)
    val f = 1f + sin(clock * 9f) * 0.12f
    rotate(-18f, pivot = c) {
        val tail = Offset(c.x - 9f, c.y)
        val head = Offset(c.x + 8f, c.y)
        fill(leafPath(Offset(head.x - 0.5f, head.y), 180f, 7.5f * f, 3.6f), Color(0xFFFF7043), null)
        fill(leafPath(Offset(head.x - 0.5f, head.y), 180f, 4.8f * f, 2f), Color(0xFFFFEB3B), null)
        stick(Color(0xFF8D6E63), tail, head, 0.7f)
        fill(shape { moveTo(head.x + 2.4f, head.y); lineTo(head.x, head.y - 1.3f); lineTo(head.x, head.y + 1.3f); close() }, Color(0xFF78909C), null)
        leaf(tail, -150f, 3f, 1.5f, Color(0xFFE53935))
        leaf(tail, 150f, 3f, 1.5f, Color(0xFFE53935))
        leaf(Offset(tail.x + 1.4f, tail.y), -150f, 3f, 1.5f, Color.White)
        leaf(Offset(tail.x + 1.4f, tail.y), 150f, 3f, 1.5f, Color.White)
    }
}

/** Karwa Chauth: the moon seen through the sieve. */
private fun DrawScope.sieveMoon(a: CatAnchors) {
    val c = sky(a) + Offset(0f, 1f)
    val moon = Offset(c.x + 2.4f, c.y - 1.2f)
    dot(Color(0xFFFFF59D).copy(alpha = 0.35f), moon, 6f)
    dot(Color(0xFFFFF176), moon, 4.4f)
    pClip(shape { addOval(Rect(c, 5.2f)) }) {
        for (k in -5..5) {
            stick(Color(0x99795548), Offset(c.x + k, c.y - 5.6f), Offset(c.x + k, c.y + 5.6f), 0.2f)
            stick(Color(0x99795548), Offset(c.x - 5.6f, c.y + k), Offset(c.x + 5.6f, c.y + k), 0.2f)
        }
    }
    ring(Color(0xFFB0874F), c, 5.6f, 1.3f)
    for (k in 0 until 6) dot(if (k % 2 == 0) Color(0xFFD32F2F) else GOLD, c.at(5.6f, k * 60f + 15f), 0.55f)
}

/** Guru Nanak Jayanti: the khanda. */
private fun DrawScope.khanda(a: CatAnchors, clock: Float) {
    val c = sky(a) + Offset(0f, 2.2f + sin(clock * 1.1f) * 0.6f)
    val navy = Color(0xFF1E3F8A)
    for (side in floatArrayOf(-1f, 1f)) {
        pPath(shape { moveTo(c.x - side * 1.4f, c.y + 6.4f); cubicTo(c.x + side * 6.4f, c.y + 4.6f, c.x + side * 7.6f, c.y - 2.4f, c.x + side * 4.6f, c.y - 6.8f) },
            navy, style = Stroke(1f, cap = StrokeCap.Round))
        stick(navy, Offset(c.x - side * 1.4f, c.y + 6.4f), Offset(c.x - side * 2.8f, c.y + 7.4f), 0.9f)
    }
    ring(navy, c, 3.6f, 1.1f)
    fill(shape { moveTo(c.x, c.y - 8.6f); lineTo(c.x + 1.15f, c.y - 6.4f); lineTo(c.x + 0.9f, c.y + 3.4f); lineTo(c.x - 0.9f, c.y + 3.4f); lineTo(c.x - 1.15f, c.y - 6.4f); close() }, navy, null)
    stick(navy, Offset(c.x - 2f, c.y + 3.7f), Offset(c.x + 2f, c.y + 3.7f), 0.9f)
    stick(navy, Offset(c.x, c.y + 3.7f), Offset(c.x, c.y + 6f), 0.9f)
    dot(navy, Offset(c.x, c.y + 6.5f), 0.7f)
}

/** Chhath Puja: the sun rising behind the cat (the soop is drawn in front). */
private fun DrawScope.risingSun(a: CatAnchors, clock: Float) {
    val c = Offset(rearX(a), 44f)
    val pulse = sin(clock * 1.5f) * 0.6f
    for (k in 0 until 9) {
        val deg = 180f + k * 22.5f
        stick(GOLD, c.at(8f, deg), c.at(10f + pulse, deg), 0.8f)
    }
    for ((r, color) in listOf(7f to Color(0xFFE53935), 5f to Color(0xFFFFD600))) {
        pPath(shape { moveTo(c.x - r, c.y); arcTo(Rect(c, r), 180f, 180f, false); close() }, color)
    }
}
