package com.example.otaapplication.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random

/** What the Home cat is doing. */
enum class CatPose { WALK, STAND, SIT, GROOM, SLEEP }

/** How the cat answers a touch. */
internal enum class CatReaction { PERK, WAKE, PLAY, PURR }

/** A finished touch on the cat. */
internal enum class CatTouch { TAP, PET }

/** A tap meows (a nap is woken), a third quick tap is play, and a pet or hold purrs. */
internal fun reactionFor(touch: CatTouch, pose: CatPose, quickTaps: Int): CatReaction = when {
    touch == CatTouch.PET -> CatReaction.PURR
    pose == CatPose.SLEEP -> CatReaction.WAKE
    quickTaps >= 3 -> CatReaction.PLAY
    else -> CatReaction.PERK
}

/**
 * Reads one finger on the cat. A short touch is a tap; holding still or stroking sideways is a pet;
 * a mostly vertical drag is let go, so it is never mistaken for a pet.
 */
internal class CatStroke(private val slop: Float, private val strokeDistance: Float) {
    enum class Step { NONE, PET, LET_GO }

    private var start = Offset.Zero
    private var last = Offset.Zero
    private var sideways = 0f
    private var moved = false
    var petting = false
        private set
    var letGo = false
        private set

    fun down(at: Offset) {
        start = at; last = at; sideways = 0f; moved = false; petting = false; letGo = false
    }

    /** The finger stayed down long enough: a pet, unless it is already dragging. */
    fun held(): Boolean {
        if (moved || letGo || petting) return false
        petting = true
        return true
    }

    fun move(to: Offset): Step {
        if (letGo) return Step.NONE
        sideways += abs(to.x - last.x)
        last = to
        if (petting) return Step.NONE
        val d = to - start
        if (!moved && d.getDistance() > slop) {
            moved = true
            if (abs(d.y) > abs(d.x)) {
                letGo = true
                return Step.LET_GO
            }
        }
        if (moved && sideways >= strokeDistance) {
            petting = true
            return Step.PET
        }
        return Step.NONE
    }

    /** A tap, or null when the touch already became a pet, was let go or wandered off. */
    fun up(): CatTouch? = if (!moved && !petting && !letGo) CatTouch.TAP else null
}

/** Everything the cat's drawing reads; only [pose], [facingRight], [bubble] and [purring] cause recomposition. */
@Stable
class CatState {
    internal val random = Random(System.nanoTime())
    var x by mutableFloatStateOf(Float.NaN)
    var facingRight by mutableStateOf(true)
    var pose by mutableStateOf(CatPose.SIT)
    /** Walk cycle, in radians. */
    var stride by mutableFloatStateOf(0f)
    /** Seconds of "life", drives the tail, breathing and the sleep Zs. */
    var clock by mutableFloatStateOf(0f)
    /** 0 = eyes open, 1 = shut. */
    var blink by mutableFloatStateOf(0f)
    /** Height of the current jump, in px. */
    var hop by mutableFloatStateOf(0f)
    var bubble by mutableStateOf<String?>(null)
    /** Ears up and eyes wide, 0..1. */
    internal var perk by mutableFloatStateOf(0f)
    /** Mouth open, 0..1. */
    internal var mouth by mutableFloatStateOf(0f)
    /** Purring, 0..1: happy eyes, soft ears, hearts. */
    internal var purr by mutableFloatStateOf(0f)
    internal var purring by mutableStateOf(false)
    /** A short ear flick, 0..1. */
    internal var twitch by mutableFloatStateOf(0f)
    /** A soft settle after changing pose, 1 fading to 0. */
    internal var settle by mutableFloatStateOf(0f)
    /** True while a finger is on the cat or it is reacting: it stays put. */
    internal var busy by mutableStateOf(false)
    internal var calm = false
    internal var quickTaps = ArrayDeque<Long>()
    internal var petLeft = 0f
    internal var hinted = false

    internal fun setPose(p: CatPose) {
        if (pose == p) return
        pose = p
        if (!calm) settle = 1f
    }
}

// Drawing units: the cat lives in a 64 x 44 box standing on y = 44; above it is room to jump.
private const val UNITS_W = 64f
private const val UNITS_CAT_H = 44f
private const val UNITS_JUMP = 24f
private val BODY = Color(0xFFF2A65A)
private val BODY_FAR = Color(0xFFE39550)
private val STRIPE = Color(0xFFD27B32)
private val CREAM = Color(0xFFFFEBD3)
private val OUTLINE = Color(0xFFA35A27)
private val EYE = Color(0xFF33241A)
private val PINK = Color(0xFFF08A8A)
private val MOUTH = Color(0xFF7A3328)
private val HEART = Color(0xFFE8617D)
private val WHISKER = Color(0x993A2A1E)
/** Outline width beyond each shape, in units. */
private const val EDGE = 0.75f
private val PERK_LINES = listOf("Meow!", "Mew!", "Mrrp!", "Meow!")

/**
 * A small ginger cat that wanders along the bottom of its area: it walks, stands, sits, grooms and
 * now and then naps. Tap it to say hello (a nap is woken, quick taps make it pounce); hold or stroke
 * it to make it purr. It stops walking while touched, and only the cat itself takes touches, so the
 * screen around it keeps working.
 *
 * [active] should be false while the screen is in the background; the cat then stops animating
 * entirely. With [reduceMotion] it sits still and answers touches without moving.
 */
@Composable
fun RoamingCat(
    active: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    floor: Dp = 0.dp,
    catWidth: Dp = 60.dp,
    /** A festival's small touch: a hat, a garland, a kite… Null for the everyday cat. */
    motif: FestiveMotif? = null,
    state: CatState = remember { CatState() }
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val catHeight = catWidth * (UNITS_CAT_H / UNITS_W)
    val boxHeight = catWidth * ((UNITS_CAT_H + UNITS_JUMP) / UNITS_W)
    val touchPad = 5.dp
    state.calm = reduceMotion
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val maxX = with(density) { (maxWidth - catWidth).toPx() }.coerceAtLeast(0f)
        val speed = with(density) { 44.dp.toPx() }
        val jumpPx = with(density) { (catWidth * (UNITS_JUMP / UNITS_W)).toPx() * 0.9f }
        val lungePx = with(density) { 16.dp.toPx() }
        val padPx = with(density) { touchPad.toPx() }
        if (state.x.isNaN() || state.x > maxX) state.x = maxX * 0.72f

        LaunchedEffect(active, reduceMotion, maxX) {
            if (!active || reduceMotion) {
                if (state.pose == CatPose.WALK || state.pose == CatPose.GROOM) state.pose = CatPose.SIT
                return@LaunchedEffect
            }
            while (isActive) {
                if (state.busy) {
                    snapshotFlow { state.busy }.first { !it }
                    continue
                }
                val r = state.random
                when (r.nextInt(100)) {
                    in 0..49 -> {
                        // Pick a spot at least a quarter of the way across, so walks look purposeful.
                        var target = r.nextFloat() * maxX
                        if (abs(target - state.x) < maxX / 4) target = if (state.x > maxX / 2) state.x - maxX / 3 else state.x + maxX / 3
                        walkTo(state, target.coerceIn(0f, maxX), speed)
                    }
                    in 50..65 -> rest(state, CatPose.STAND, 1.5f + r.nextFloat() * 2.5f)
                    in 66..80 -> rest(state, CatPose.SIT, 4f + r.nextFloat() * 5f)
                    in 81..89 -> rest(state, CatPose.GROOM, 2.5f + r.nextFloat() * 2f)
                    else -> rest(state, CatPose.SLEEP, 9f + r.nextFloat() * 8f)
                }
            }
        }

        var reaction by remember { mutableStateOf<Job?>(null) }
        LaunchedEffect(active) { if (!active) reaction?.cancel() }
        fun react(touch: CatTouch) {
            val now = System.nanoTime() / 1_000_000
            if (touch == CatTouch.TAP) {
                state.quickTaps.addLast(now)
                while (state.quickTaps.isNotEmpty() && now - state.quickTaps.first() > 2500) state.quickTaps.removeFirst()
            }
            val kind = reactionFor(touch, state.pose, state.quickTaps.size)
            if (kind == CatReaction.PLAY) state.quickTaps.clear()
            // A purr already going just keeps going.
            if (kind == CatReaction.PURR && state.purring && reaction?.isActive == true) {
                state.petLeft = 2f
                return
            }
            haptics.performHapticFeedback(if (kind == CatReaction.PURR) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
            val previous = reaction
            state.busy = true
            reaction = scope.launch {
                previous?.cancelAndJoin()
                state.busy = true
                try {
                    when (kind) {
                        CatReaction.PERK -> perk(state, jumpPx)
                        CatReaction.WAKE -> wake(state)
                        CatReaction.PLAY -> pounce(state, jumpPx, lungePx, maxX)
                        CatReaction.PURR -> purr(state)
                    }
                } finally {
                    state.hop = 0f; state.perk = 0f; state.mouth = 0f; state.purr = 0f
                    state.purring = false; state.bubble = null; state.busy = false
                }
            }
        }
        val reactNow by rememberUpdatedState(::react)
        val status = when {
            state.purring -> "Purring"
            state.pose == CatPose.SLEEP -> "Napping"
            state.pose == CatPose.WALK -> "Walking"
            state.pose == CatPose.GROOM -> "Grooming"
            else -> "Sitting"
        }
        val catWidthPx = with(density) { catWidth.toPx() }
        val areaWidthPx = with(density) { maxWidth.toPx() }

        Box(
            Modifier
                .align(Alignment.BottomStart)
                .padding(bottom = floor)
                .offset { IntOffset(state.x.roundToInt(), 0) }
                .size(catWidth, boxHeight + 30.dp)
        ) {
            Canvas(Modifier.align(Alignment.BottomCenter).size(catWidth, boxHeight)) { drawCat(state, motif) }
            AnimatedVisibility(
                visible = state.bubble != null,
                enter = if (reduceMotion) fadeIn(tween(120)) else fadeIn(tween(120)) + scaleIn(tween(180), initialScale = 0.6f),
                exit = if (reduceMotion) fadeOut(tween(160)) else fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.8f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .layout { measurable, constraints ->
                        // Centred over the cat, but kept on screen near the edges.
                        val bubble = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
                        layout(catWidthPx.roundToInt(), bubble.height) {
                            val left = (state.x + (catWidthPx - bubble.width) / 2)
                                .coerceIn(0f, max(0f, areaWidthPx - bubble.width))
                            bubble.place((left - state.x).roundToInt(), -state.hop.roundToInt() / 2)
                        }
                    }
            ) {
                Surface(shape = RoundedCornerShape(12.dp), color = Color.White, shadowElevation = 3.dp, tonalElevation = 0.dp) {
                    Text(
                        state.bubble.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF8A4B12),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
            }
        }

        // The touch area follows the cat (and its jump) but stays inside the cat's own floor strip,
        // so it never sits over a card or the list.
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .offset { IntOffset((state.x - padPx).roundToInt(), -state.hop.roundToInt()) }
                .size(catWidth + touchPad * 2, catHeight + floor + 2.dp)
                .semantics {
                    contentDescription = "Cat"
                    stateDescription = status
                    onClick(label = "Say hello") { reactNow(CatTouch.TAP); true }
                    onLongClick(label = "Pet") { reactNow(CatTouch.PET); true }
                }
                .pointerInput(Unit) {
                    val holdMs = min(viewConfiguration.longPressTimeoutMillis, 420L)
                    val stroke = CatStroke(viewConfiguration.touchSlop, size.width * 0.55f)
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        stroke.down(down.position)
                        val pressedAt = System.nanoTime()
                        var holdChecked = false
                        // Freeze in place so the finger is still on the cat when it lifts.
                        state.busy = true
                        var touch: CatTouch? = null
                        try {
                            while (true) {
                                val event = if (holdChecked || stroke.petting || stroke.letGo) {
                                    awaitPointerEvent()
                                } else {
                                    val left = holdMs - (System.nanoTime() - pressedAt) / 1_000_000
                                    withTimeoutOrNull(left.coerceAtLeast(1L)) { awaitPointerEvent() }
                                }
                                if (event == null) {
                                    holdChecked = true
                                    if (stroke.held()) reactNow(CatTouch.PET)
                                    continue
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (!stroke.letGo) change.consume()
                                    touch = stroke.up()
                                    break
                                }
                                when (stroke.move(change.position)) {
                                    CatStroke.Step.PET -> reactNow(CatTouch.PET)
                                    CatStroke.Step.LET_GO -> Unit
                                    CatStroke.Step.NONE -> Unit
                                }
                                if (!stroke.letGo) change.consume()
                                if (stroke.petting) state.petLeft = 2f
                            }
                        } finally {
                            if (reaction?.isActive != true) state.busy = false
                        }
                        touch?.let(reactNow)
                    }
                }
        )
    }
}

/** Runs [step] each frame for [seconds] (t goes 0..1); with reduced motion, waits and jumps to the end. */
private suspend fun CatState.play(seconds: Float, step: (t: Float) -> Unit) {
    if (calm) {
        delay((seconds * 1000).toLong())
        step(1f)
        return
    }
    var last = withFrameNanos { it }
    var elapsed = 0f
    while (elapsed < seconds) {
        val now = withFrameNanos { it }
        val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
        last = now
        elapsed += dt
        clock += dt
        settle = max(0f, settle - dt * 4f)
        step(min(elapsed / seconds, 1f))
    }
}

private fun arc(t: Float) = 4 * t * (1 - t)

private suspend fun perk(s: CatState, jump: Float) {
    if (s.pose == CatPose.WALK || s.pose == CatPose.GROOM) s.setPose(CatPose.STAND)
    s.bubble = PERK_LINES.random(s.random)
    s.perk = 1f
    s.mouth = 1f
    s.play(0.42f) { t ->
        s.hop = arc(t) * jump * 0.5f
        s.mouth = if (t < 0.6f) 1f else (1f - t) / 0.4f
    }
    s.hop = 0f
    s.mouth = 0f
    s.play(0.75f) { t -> s.perk = 1f - t * 0.5f }
    if (!s.hinted) {
        // Once per launch, tell people there is more to find.
        s.hinted = true
        s.bubble = "Hold to pet"
        s.play(1.6f) { t -> s.perk = 0.5f * (1f - t) }
    }
}

private suspend fun wake(s: CatState) {
    s.setPose(CatPose.SIT)
    s.bubble = "Mrrp?"
    s.blink = 1f
    // A yawn, then eyes open and ears up.
    s.play(0.7f) { t -> s.mouth = arc(t) }
    s.blink = 0f
    s.mouth = 0f
    s.play(0.9f) { t -> s.perk = 0.8f * (1f - t * 0.6f) }
}

private suspend fun pounce(s: CatState, jump: Float, lunge: Float, maxX: Float) {
    s.setPose(CatPose.STAND)
    s.bubble = "Mrrow!"
    s.perk = 1f
    val from = s.x
    if (s.calm) {
        s.play(1.2f) { t -> s.perk = 1f - t * 0.5f }
        return
    }
    var dir = if (s.facingRight) 1f else -1f
    if ((dir > 0 && from + lunge > maxX) || (dir < 0 && from - lunge < 0f)) {
        dir = -dir
        s.facingRight = !s.facingRight
    }
    s.play(0.55f) { t ->
        s.hop = arc(t) * jump
        s.x = (from + dir * lunge * t).coerceIn(0f, maxX)
        s.mouth = if (t < 0.5f) 1f else 0f
    }
    s.hop = 0f
    s.mouth = 0f
    s.play(0.25f) { }
    s.facingRight = !s.facingRight
    s.play(0.7f) { t -> s.perk = 1f - t * 0.5f }
}

private suspend fun purr(s: CatState) {
    if (s.pose != CatPose.SIT) s.setPose(CatPose.SIT)
    s.bubble = "Prrr…"
    s.purring = true
    s.petLeft = 2f
    var fadeIn = 0f
    if (s.calm) {
        s.purr = 1f
        while (s.petLeft > 0f) {
            delay(100)
            s.petLeft -= 0.1f
        }
        return
    }
    var last = withFrameNanos { it }
    while (s.petLeft > 0f) {
        val now = withFrameNanos { it }
        val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
        last = now
        s.clock += dt
        s.settle = max(0f, s.settle - dt * 4f)
        fadeIn = min(1f, fadeIn + dt * 5f)
        s.petLeft -= dt
        s.purr = fadeIn * min(1f, s.petLeft / 0.35f).coerceAtLeast(0f)
        if (s.petLeft < 0.6f) s.bubble = null
    }
}

private suspend fun walkTo(state: CatState, target: Float, speed: Float) {
    state.setPose(CatPose.WALK)
    state.facingRight = target >= state.x
    val from = state.x
    val ramp = speed * 0.3f
    var last = withFrameNanos { it }
    while (abs(target - state.x) > 0.5f && !state.busy) {
        val now = withFrameNanos { it }
        val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
        last = now
        val left = target - state.x
        // Ease into and out of each walk.
        val ease = min(1f, min(abs(state.x - from), abs(left)) / ramp).coerceAtLeast(0.3f)
        state.x += sign(left) * min(abs(left), speed * ease * dt)
        state.stride += dt * 8.5f * ease
        state.clock += dt
        state.settle = max(0f, state.settle - dt * 4f)
    }
    state.stride = 0f
    if (!state.busy) state.setPose(CatPose.STAND)
}

/** Holds [pose] for about [seconds], ticking gently (25 fps is plenty for a tail and a blink). */
private suspend fun rest(state: CatState, pose: CatPose, seconds: Float) {
    // Lie down by way of sitting, rather than dropping flat from a walk.
    if (pose == CatPose.SLEEP && state.pose != CatPose.SIT) {
        state.setPose(CatPose.SIT)
        tick(state, 0.6f)
        if (state.busy) return
    }
    state.setPose(pose)
    var left = seconds
    var nextBlink = 1.5f + state.random.nextFloat() * 2.5f
    while (left > 0 && !state.busy) {
        delay(40)
        left -= 0.04f
        state.clock += 0.04f
        state.settle = max(0f, state.settle - 0.16f)
        nextBlink -= 0.04f
        state.blink = when {
            nextBlink > 0.16f -> 0f
            nextBlink > 0f -> 1f
            else -> { nextBlink = 2f + state.random.nextFloat() * 3f; 0f }
        }
        state.twitch = if (state.twitch > 0f) max(0f, state.twitch - 0.2f) else if (pose != CatPose.SLEEP && state.random.nextInt(140) == 0) 1f else 0f
    }
    state.blink = 0f
    state.twitch = 0f
}

private suspend fun tick(state: CatState, seconds: Float) {
    var left = seconds
    while (left > 0 && !state.busy) {
        delay(40)
        left -= 0.04f
        state.clock += 0.04f
        state.settle = max(0f, state.settle - 0.16f)
    }
}

private fun DrawScope.drawCat(s: CatState, motif: FestiveMotif?) {
    val u = size.width / UNITS_W
    val ground = UNITS_CAT_H + UNITS_JUMP
    val hopUnits = s.hop / u
    // Shadow stays on the ground and shrinks as the cat jumps.
    val shadowW = 40f * (1f - min(hopUnits / UNITS_JUMP, 1f) * 0.45f)
    drawOval(
        Color.Black.copy(alpha = 0.10f),
        topLeft = Offset((32f - shadowW / 2) * u, (ground - 3f) * u),
        size = Size(shadowW * u, 5f * u)
    )
    val purrShake = if (s.calm) 0f else sin(s.clock * 70f) * 0.18f * s.purr
    translate(left = purrShake * u, top = (UNITS_JUMP - hopUnits) * u) {
        scale(if (s.facingRight) 1f else -1f, 1f, pivot = Offset(size.width / 2, 0f)) {
            scale(u, u, pivot = Offset.Zero) {
                // A soft squash when settling into a new pose.
                scale(1f + 0.03f * s.settle, 1f - 0.05f * s.settle, pivot = Offset(32f, 44f)) {
                    val anchors = motif?.let { anchors(s) }
                    if (anchors != null) festiveBehind(motif, anchors, s.clock)
                    // Outlines first, then fills: one clean silhouette with no lines inside it.
                    for (outline in booleanArrayOf(true, false)) {
                        when (s.pose) {
                            CatPose.WALK, CatPose.STAND -> standing(outline, s, walking = s.pose == CatPose.WALK)
                            CatPose.SIT -> sitting(outline, s, groom = false)
                            CatPose.GROOM -> sitting(outline, s, groom = true)
                            CatPose.SLEEP -> sleeping(outline, s)
                        }
                    }
                    if (anchors != null) festiveFront(motif, anchors, s.clock)
                    if (s.purr > 0f) hearts(s, anchors?.head ?: headOf(s))
                }
            }
        }
    }
}

private fun headOf(s: CatState): Offset = anchors(s).head

/** Matches the head and body positions used by [standing], [sitting] and [sleeping]. */
private fun anchors(s: CatState): CatAnchors = when (s.pose) {
    CatPose.WALK, CatPose.STAND -> {
        val bob = if (s.pose == CatPose.WALK) sin(s.stride * 2) * 0.7f else 0f
        CatAnchors(Offset(50f, 16.5f + bob), Offset(29.5f, 27f + bob), 55f, 170f, Offset(60f, 44f), Offset(20f, 22f + bob))
    }
    CatPose.SIT -> CatAnchors(Offset(40f, 12.5f), Offset(27f, 34f), 30f, 150f, Offset(51.5f, 44f), Offset(22f, 28f))
    CatPose.GROOM -> CatAnchors(groomHead(s), Offset(27f, 34f), 30f, 150f, Offset(51.5f, 44f), Offset(22f, 28f))
    CatPose.SLEEP -> CatAnchors(Offset(48f, 34.5f), Offset(30f, 36f), 105f, 215f, Offset(66f, 44f), Offset(18f, 30f))
}

private fun groomHead(s: CatState) = Offset(41f, 13.5f + sin(s.clock * 7f) * 0.6f)

// Shapes that draw either their outline (a little larger, in the outline colour) or their fill.
private fun DrawScope.blob(o: Boolean, c: Color, topLeft: Offset, size: Size) {
    if (o) drawOval(OUTLINE, Offset(topLeft.x - EDGE, topLeft.y - EDGE), Size(size.width + 2 * EDGE, size.height + 2 * EDGE))
    else drawOval(c, topLeft, size)
}

private fun DrawScope.limb(o: Boolean, c: Color, a: Offset, b: Offset, w: Float = 4.4f) {
    drawLine(if (o) OUTLINE else c, a, b, strokeWidth = if (o) w + 2 * EDGE else w, cap = StrokeCap.Round)
}

private fun DrawScope.rope(o: Boolean, c: Color, p: Path, w: Float) {
    drawPath(p, if (o) OUTLINE else c, style = Stroke(if (o) w + 2 * EDGE else w, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.patch(o: Boolean, c: Color, p: Path) {
    if (o) drawPath(p, OUTLINE, style = Stroke(2 * EDGE, join = StrokeJoin.Round)) else drawPath(p, c)
}

private fun DrawScope.paw(o: Boolean, c: Color, at: Offset) = blob(o, c, Offset(at.x - 2.5f, at.y - 1.3f), Size(5f, 2.7f))

private fun DrawScope.standing(o: Boolean, s: CatState, walking: Boolean) {
    val bob = if (walking) sin(s.stride * 2) * 0.7f else 0f
    val breath = if (walking) 0f else sin(s.clock * 2.2f) * 0.3f
    val legTop = 31f + bob
    fun foot(x: Float, phase: Float): Offset {
        if (!walking) return Offset(x, 42.5f)
        val a = s.stride + phase
        return Offset(x + sin(a) * 3.4f, 42.5f - max(0f, -cos(a)) * 2.6f)
    }
    val pi = PI.toFloat()
    // Far legs first, a shade darker, then the body, then the near legs.
    for ((x, phase) in listOf(21f to pi, 41f to 0f)) {
        val f = foot(x, phase)
        limb(o, BODY_FAR, Offset(x, legTop), f)
        paw(o, BODY_FAR, f)
    }
    tail(o, Offset(13f, 25f + bob), s.clock * if (walking) 3.2f else 1.8f, puff = 1f + s.perk * 0.25f)
    blob(o, BODY, Offset(11f, 18.5f + bob - breath), Size(37f, 17.5f + breath))
    if (!o) {
        drawOval(CREAM, Offset(22f, 28.5f + bob), Size(20f, 6.5f))
        for (x in floatArrayOf(21f, 27f, 33f)) {
            drawLine(STRIPE, Offset(x, 19.6f + bob - breath), Offset(x - 1.6f, 24.3f + bob), strokeWidth = 2.1f, cap = StrokeCap.Round)
        }
    }
    for ((x, phase) in listOf(25f to 0f, 45f to pi)) {
        val f = foot(x, phase)
        limb(o, BODY, Offset(x, legTop), f)
        paw(o, BODY, f)
    }
    head(o, s, Offset(50f, 16.5f + bob))
}

private fun DrawScope.sitting(o: Boolean, s: CatState, groom: Boolean) {
    val breath = sin(s.clock * 2f) * 0.3f
    tailCurl(o, s.clock * if (s.purr > 0f) 2.4f else 1f)
    blob(o, BODY, Offset(13f, 25f), Size(27f, 19f))
    blob(o, BODY, Offset(29f, 17f - breath), Size(17f, 25f + breath))
    if (!o) {
        drawLine(STRIPE, Offset(19f, 28f), Offset(17.5f, 33f), strokeWidth = 2.1f, cap = StrokeCap.Round)
        drawLine(STRIPE, Offset(24f, 26.5f), Offset(23f, 31.5f), strokeWidth = 2.1f, cap = StrokeCap.Round)
        drawOval(CREAM, Offset(34f, 21f - breath), Size(9f, 14f))
    }
    limb(o, BODY_FAR, Offset(36.5f, 33f), Offset(36.5f, 42.5f))
    paw(o, BODY_FAR, Offset(36.8f, 42.5f))
    if (!groom) {
        limb(o, BODY, Offset(41.5f, 33f), Offset(41.5f, 42.5f))
        paw(o, BODY, Offset(41.8f, 42.5f))
        head(o, s, Offset(40f, 12.5f))
    } else {
        // One paw up to the mouth, head bobbing as it licks.
        val h = groomHead(s)
        head(o, s, h)
        // The raised paw is in front of the face, so it gets its own outline over the head.
        if (!o) {
            val pawAt = Offset(h.x + 6.5f, h.y + 7.5f)
            for (edge in booleanArrayOf(true, false)) {
                limb(edge, BODY, Offset(41.5f, 32f), pawAt)
                blob(edge, BODY, Offset(pawAt.x - 2.4f, pawAt.y - 2f), Size(4.8f, 4f))
            }
        }
    }
}

private fun DrawScope.sleeping(o: Boolean, s: CatState) {
    val breathe = 1f + sin(s.clock * 1.7f) * 0.035f
    scale(1f, breathe, pivot = Offset(32f, 44f)) {
        blob(o, BODY, Offset(9f, 28f), Size(42f, 16f))
        if (!o) for (x in floatArrayOf(18f, 24f, 30f)) {
            drawLine(STRIPE, Offset(x, 29.5f), Offset(x - 1.2f, 33.5f), strokeWidth = 2.1f, cap = StrokeCap.Round)
        }
    }
    // Tail wrapped round the front paws.
    val tail = Path().apply { moveTo(12f, 40f); cubicTo(18f, 46.5f, 42f, 46.5f, 50f, 41.5f) }
    rope(o, BODY_FAR, tail, 4.6f)
    head(o, s, Offset(48f, 34.5f))
    if (o) return
    // Three Zs drifting up and fading.
    for (i in 0 until 3) {
        val t = ((s.clock * 0.45f) + i / 3f) % 1f
        val zx = 53f + t * 7f
        val zy = 26f - t * 20f
        val zs = 2.2f + t * 2.6f
        val z = Path().apply {
            moveTo(zx, zy); lineTo(zx + zs, zy); lineTo(zx, zy + zs); lineTo(zx + zs, zy + zs)
        }
        drawPath(z, Color(0xFF8A6A50).copy(alpha = (1f - t) * 0.85f), style = Stroke(width = 1.3f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.tail(o: Boolean, base: Offset, t: Float, puff: Float) {
    val sway = sin(t)
    val tip = Offset(base.x - 7f + sway * 4f, base.y - 17f + cos(t) * 1.5f)
    val path = Path().apply {
        moveTo(base.x, base.y)
        cubicTo(base.x - 7f, base.y - 1f, base.x - 9f + sway * 2f, base.y - 9f, tip.x, tip.y)
    }
    rope(o, BODY, path, 4.4f * puff)
    if (!o) drawCircle(STRIPE, radius = 2.2f * puff, center = tip)
}

private fun DrawScope.tailCurl(o: Boolean, t: Float) {
    val flick = sin(t * 1.6f) * 2.2f
    val path = Path().apply {
        moveTo(20f, 42f)
        cubicTo(10f, 44.5f, 3f, 41f, 4f + flick * 0.4f, 34f)
        cubicTo(4.5f, 31f, 6.5f + flick, 29.5f, 8.5f + flick, 30.5f)
    }
    rope(o, BODY, path, 4.4f)
    if (!o) drawCircle(STRIPE, radius = 2.2f, center = Offset(8.5f + flick, 30.5f))
}

private fun DrawScope.head(o: Boolean, s: CatState, c: Offset) {
    val asleep = s.pose == CatPose.SLEEP
    // Ears: up when perked, soft and spread when purring or asleep.
    val ears = when {
        asleep -> -0.6f
        s.purr > 0f -> -s.purr
        else -> s.perk
    }
    val lift = 1.6f * ears
    val spread = max(0f, -ears) * 2.4f
    val flick = s.twitch * 1.4f
    val backEar = Path().apply {
        moveTo(c.x - 8.6f, c.y - 3.2f); lineTo(c.x - 6.3f - spread, c.y - 14.2f - lift); lineTo(c.x - 0.6f, c.y - 8.2f); close()
    }
    val frontEar = Path().apply {
        moveTo(c.x + 0.6f, c.y - 8.6f); lineTo(c.x + 6.7f + spread - flick, c.y - 14.7f - lift + flick * 0.5f); lineTo(c.x + 9.2f, c.y - 4.3f); close()
    }
    patch(o, BODY_FAR, backEar)
    patch(o, BODY, frontEar)
    // Head with a little snout towards the nose.
    blob(o, BODY, Offset(c.x - 10.2f, c.y - 9.3f), Size(20.4f, 18.6f))
    blob(o, BODY, Offset(c.x + 2.6f, c.y - 1.2f), Size(9.2f, 8.4f))
    if (o) return

    drawPath(Path().apply {
        moveTo(c.x + 2.4f, c.y - 8.4f); lineTo(c.x + 6.5f + spread - flick, c.y - 12.6f - lift + flick * 0.5f); lineTo(c.x + 7.8f, c.y - 6.2f); close()
    }, PINK)
    drawPath(Path().apply {
        moveTo(c.x - 6.8f, c.y - 5.6f); lineTo(c.x - 5.9f - spread, c.y - 12f - lift); lineTo(c.x - 2.6f, c.y - 8.4f); close()
    }, PINK.copy(alpha = 0.7f))
    for ((x0, x1) in listOf(-3.2f to -2.7f, 0f to 0.1f, 3.2f to 2.8f)) {
        drawLine(STRIPE, Offset(c.x + x0, c.y - 9f), Offset(c.x + x1, c.y - 6.2f), strokeWidth = 1.4f, cap = StrokeCap.Round)
    }
    drawOval(CREAM, Offset(c.x + 2.8f, c.y + 0.4f), Size(8.6f, 6.6f))
    if (s.purr > 0f) {
        drawOval(PINK.copy(alpha = 0.45f * s.purr), Offset(c.x + 1.6f, c.y + 1.4f), Size(3.4f, 2f))
    }

    // Eyes: the far one a touch smaller, for the three-quarter view.
    val wide = s.perk > 0.35f
    val happy = s.purr > 0.3f
    val shut = asleep || s.pose == CatPose.GROOM || s.blink > 0.5f
    for ((ex, k) in listOf(c.x - 0.6f to 0.86f, c.x + 5.4f to 1f)) {
        val ey = c.y - 2.2f
        when {
            happy -> drawPath(Path().apply {
                moveTo(ex - 1.6f * k, ey + 0.7f * k); quadraticTo(ex, ey - 1.5f * k, ex + 1.6f * k, ey + 0.7f * k)
            }, EYE, style = Stroke(width = 1.05f, cap = StrokeCap.Round))
            shut -> drawPath(Path().apply {
                moveTo(ex - 1.6f * k, ey + (if (asleep) 0.6f else 0f)); quadraticTo(ex, ey + 1.4f * k, ex + 1.6f * k, ey + (if (asleep) 0.6f else 0f))
            }, EYE, style = Stroke(width = 1.0f, cap = StrokeCap.Round))
            else -> {
                val w = (if (wide) 3.1f else 2.6f) * k
                val h = (if (wide) 4.3f else 3.7f) * k
                drawOval(EYE, Offset(ex - w / 2, ey - h / 2), Size(w, h))
                drawCircle(Color.White, radius = (if (wide) 0.95f else 0.75f) * k, center = Offset(ex + 0.45f * k, ey - 0.85f * k))
                if (wide) drawCircle(Color.White.copy(alpha = 0.8f), radius = 0.4f * k, center = Offset(ex - 0.6f * k, ey + 0.9f * k))
            }
        }
    }

    drawPath(Path().apply { moveTo(c.x + 8.5f, c.y + 0.9f); lineTo(c.x + 10.9f, c.y + 0.9f); lineTo(c.x + 9.7f, c.y + 2.3f); close() }, PINK)
    if (s.mouth > 0.05f) {
        val h = 1.1f + 2.4f * s.mouth
        drawOval(MOUTH, Offset(c.x + 8.3f, c.y + 2.8f), Size(2.8f, h))
        drawOval(PINK, Offset(c.x + 8.8f, c.y + 2.8f + h * 0.5f), Size(1.8f, h * 0.45f))
    } else {
        drawPath(Path().apply {
            moveTo(c.x + 8.0f, c.y + 3.2f); quadraticTo(c.x + 8.9f, c.y + 4.1f, c.x + 9.7f, c.y + 2.5f)
            quadraticTo(c.x + 10.3f, c.y + 3.9f, c.x + 11.0f, c.y + 3.2f)
        }, EYE.copy(alpha = 0.75f), style = Stroke(width = 0.55f, cap = StrokeCap.Round))
    }
    drawLine(WHISKER, Offset(c.x + 9f, c.y + 3.4f), Offset(c.x + 15.5f, c.y + 2f), strokeWidth = 0.5f)
    drawLine(WHISKER, Offset(c.x + 9f, c.y + 4.4f), Offset(c.x + 15.5f, c.y + 5.2f), strokeWidth = 0.5f)
}

/** Small hearts rising from a purring cat; one still heart with reduced motion. */
private fun DrawScope.hearts(s: CatState, head: Offset) {
    fun heart(x: Float, y: Float, h: Float, alpha: Float) {
        val p = Path().apply {
            moveTo(x, y + h * 0.35f)
            cubicTo(x - h * 0.9f, y - h * 0.25f, x - h * 0.35f, y - h * 0.85f, x, y - h * 0.35f)
            cubicTo(x + h * 0.35f, y - h * 0.85f, x + h * 0.9f, y - h * 0.25f, x, y + h * 0.35f)
            close()
        }
        drawPath(p, HEART.copy(alpha = alpha))
    }
    if (s.calm) {
        heart(head.x + 13f, head.y - 12f, 4f, s.purr)
        return
    }
    for (i in 0 until 2) {
        val t = ((s.clock * 0.6f) + i * 0.5f) % 1f
        heart(head.x + 5f + i * 5f + sin(t * 6f + i) * 1.2f, head.y - 11f - t * 13f, 3f + t * 1.4f, s.purr * (1f - t))
    }
}
