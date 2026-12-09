package app.krewd.ui

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.krewd.constants.ShellDimensions
import io.github.zainbits.cohesion.GlassMode
import io.github.zainbits.cohesion.GlassPullSpec
import io.github.zainbits.cohesion.GlassStyle
import io.github.zainbits.cohesion.glassPullContent
import io.github.zainbits.cohesion.glassPullGesture
import io.github.zainbits.cohesion.rememberGlassPullState
import io.github.zainbits.vitreous.GlassGroupState
import io.github.zainbits.vitreous.GlassShape
import io.github.zainbits.vitreous.glassGroup
import io.github.zainbits.vitreous.glassPart
import io.github.zainbits.vitreous.rememberGlassGroup
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.ceil
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import androidx.compose.ui.MotionDurationScale
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.MutableLongState
import kotlin.math.roundToInt

private val TILE_MAX_WIDTH = 64.dp
private val TILE_GAP = 12.dp
private val TILE_ICON = 22.dp

/**
 * How close a drop and the card (or two drops) melt together: a neck joins them until they are half of this
 * apart, so the neck snaps at the moment the drop pops ([BREAK_GAP]). The resting gap is wider, so open
 * tiles stand apart.
 */
private val TILE_MERGE = 12.dp
private val BREAK_GAP = 6.dp
private val JOIN_GAP = 2.dp
private val TILE_PULL = GlassPullSpec(maxPull = 12.dp)

/** A drop's width while the card's end holds it (it grows to a full tile once it pops). */
private val HELD_WIDTH = 40.dp
private const val OVERDRAG_RESISTANCE = 0.5f
private const val OVERDRAG_LIMIT = 1.6f
private const val FLING_VELOCITY = 1500f

/** One button behind a swipe row: tapping it calls [onClick] with a function that slides the row back. */
internal class SwipeAction(
    val label: String,
    @DrawableRes val icon: Int,
    val tint: Color,
    val onClick: (close: () -> Unit) -> Unit,
)

/** Task rows: Delete (or Stop) at the right edge, then Pin; [startActions] come out of the left end on a swipe right. See [LiquidSwipeActions]. */
@Composable
internal fun LiquidSwipeReveal(
    pinned: Boolean,
    onPin: (close: () -> Unit) -> Unit,
    onDelete: (close: () -> Unit) -> Unit,
    @DrawableRes pinIcon: Int,
    @DrawableRes deleteIcon: Int,
    deleteLabel: String = "Delete",
    cardColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    cardCorner: Dp = ShellDimensions.CARD_CORNER,
    startActions: List<SwipeAction> = emptyList(),
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    LiquidSwipeActions(
        actions = listOf(
            SwipeAction(deleteLabel, deleteIcon, colors.error, onDelete),
            SwipeAction(if (pinned) "Unpin" else "Pin", pinIcon, colors.primary, onPin),
        ),
        startActions = startActions,
        cardColor = cardColor,
        cardCorner = cardCorner,
    ) { _, _ -> content() }
}

/**
 * Slide a row left and the drops come out of the card's moving end: each drop starts hidden in the card's end
 * and lags a little as the card slides, so the end only stretches slightly and stays smooth (Cohesion's merge
 * leaves shapes lying over each other alone); then a dip forms as it pulls away, the neck snaps and the drop
 * pops off, growing into its tile as it springs to its spot (the first action at the right edge, the next ones
 * to its left, a haptic tick each). Sliding back, the card's end swallows them again. Tiles are the card's
 * height, on the same level. It is one Cohesion group drawn flat (no glass, no offscreen pass), so the necks are
 * the same smooth merge as the glass top bar's; with the glass switch on the tiles also stretch under the finger.
 * Releasing past half the reveal keeps them out; a long fling never runs an action. TalkBack gets every action as
 * a custom action on the row.
 *
 * The same drops come out of the card's left end on a swipe right when there are [startActions] (mirrored).
 *
 * @param actions right to left.
 * @param startActions left to right, shown by sliding the row right; none: the row only slides left.
 * @param cardCorner the card's largest right-hand corner, so the shape behind it never shows past its edge.
 * @param showLabels each tile's label under its icon (rows tall enough for it).
 * @param shut slides the row back when it turns true (another row opened).
 * @param peek once true, the row slides open a little and springs back, to show the swipe; then [onPeeked].
 * @param onOpenChange the row was slid open, or back shut.
 * @param content the card, told whether the row is open and given a function that closes it.
 */
@Composable
internal fun LiquidSwipeActions(
    actions: List<SwipeAction>,
    startActions: List<SwipeAction> = emptyList(),
    cardColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    cardCorner: Dp = ShellDimensions.CARD_CORNER,
    showLabels: Boolean = false,
    shut: Boolean = false,
    peek: Boolean = false,
    onPeeked: () -> Unit = {},
    onOpenChange: (Boolean) -> Unit = {},
    content: @Composable (open: Boolean, close: () -> Unit) -> Unit,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val stretchy = LocalKrewdGlass.current.on
    // The card's offset. Drags write it straight away; only the settle after a release animates it, and a new
    // drag cancels that settle, so a late drag step can never cancel the spring back (which left the card stuck).
    var offset by remember { mutableFloatStateOf(0f) }
    val settling = remember { arrayOfNulls<Job>(1) }
    val drops = remember(actions.size) { SwipeDrops(actions.size) }
    // The left end's drops, mirrored: their slide is the card's offset to the right.
    val startDrops = remember(startActions.size) { SwipeDrops(startActions.size) }
    val frame = remember { mutableLongStateOf(0L) }
    var revealPx by remember { mutableFloatStateOf(0f) }
    var startRevealPx by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val settle = spring<Float>(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
    val shutSpring = spring<Float>(dampingRatio = 0.85f, stiffness = 700f)
    fun settleTo(target: Float, spec: AnimationSpec<Float>, velocity: Float = 0f) {
        settling[0]?.cancel()
        settling[0] = scope.launch { animate(offset, target, velocity, spec) { value, _ -> offset = value } }
    }
    val close: () -> Unit = { settleTo(0f, shutSpring) }
    val endOpen by remember(revealPx) { derivedStateOf { revealPx > 0f && offset < -revealPx / 2f } }
    val startOpen by remember(startRevealPx) { derivedStateOf { startRevealPx > 0f && offset > startRevealPx / 2f } }
    val isOpen = endOpen || startOpen
    // At rest the row is only its card: no tiles and no shape behind it, so a still list draws nothing extra.
    val active by remember { derivedStateOf { offset != 0f } }
    val endActive by remember { derivedStateOf { offset < 0f } }
    val startActive by remember { derivedStateOf { offset > 0f } }
    val group = rememberGlassGroup()
    val style = remember(cardColor) { GlassStyle(solidColor = cardColor) }

    var reported by remember { mutableStateOf(false) }
    LaunchedEffect(isOpen) {
        if (isOpen != reported) { reported = isOpen; onOpenChange(isOpen) }
    }
    LaunchedEffect(shut) { if (shut && offset != 0f) close() }
    LaunchedEffect(peek, revealPx) {
        if (!peek || revealPx <= 0f) return@LaunchedEffect
        delay(700)
        settling[0]?.cancel()
        val job = scope.launch {
            animate(offset, -drops.firstPop * 1.2f, 0f, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessLow)) { value, _ -> offset = value }
            delay(250)
            animate(offset, 0f, 0f, shutSpring) { value, _ -> offset = value }
        }
        settling[0] = job
        job.join()
        onPeeked()
    }

    // The drops' springs run while the card is out (or they are still settling), one step per frame.
    LaunchedEffect(drops) {
        var last = -1L
        while (true) {
            if (offset == 0f && drops.isAtRest && startDrops.isAtRest) {
                snapshotFlow { offset }.first { it != 0f }
                last = -1L
            }
            val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            withFrameNanos { now ->
                val dt = if (last < 0L || scale == 0f) 0f else ((now - last) / 1e9f / scale).coerceAtMost(0.05f)
                last = now
                val left = (-offset).coerceAtLeast(0f)
                val right = offset.coerceAtLeast(0f)
                val pops = if (scale == 0f) drops.snap(left) + startDrops.snap(right)
                else drops.step(dt, left) + startDrops.step(dt, right)
                if (pops > 0) view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                frame.longValue = now
            }
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .onSizeChanged { size ->
                with(density) {
                    for (d in listOf(drops, startDrops)) d.configure(
                        width = size.width.toFloat(),
                        tile = min(TILE_MAX_WIDTH.toPx(), size.height.toFloat()),
                        gap = TILE_GAP.toPx(),
                        breakGap = BREAK_GAP.toPx(),
                        joinGap = JOIN_GAP.toPx(),
                        squashLimit = 12.dp.toPx(),
                        heldWidth = maxOf(HELD_WIDTH.toPx(), 2f * cardCorner.toPx()),
                    )
                }
                revealPx = drops.reveal
                startRevealPx = startDrops.reveal
            }
            .glassGroup(backdrop = null, group = group, style = style, mode = GlassMode.Solid, merge = TILE_MERGE),
    ) {
        if (endActive) {
            actions.forEachIndexed { i, action ->
                SwipeTile(
                    index = i, drops = drops, frame = frame, group = group, stretchy = stretchy, corner = cardCorner,
                    icon = action.icon, label = action.label, showLabel = showLabels, tint = action.tint, enabled = endOpen,
                    onClick = { action.onClick(close) },
                )
            }
        }
        if (startActive) {
            startActions.forEachIndexed { i, action ->
                SwipeTile(
                    index = i, drops = startDrops, frame = frame, group = group, stretchy = stretchy, corner = cardCorner,
                    icon = action.icon, label = action.label, showLabel = showLabels, tint = action.tint, enabled = startOpen,
                    onClick = { action.onClick(close) }, mirrored = true,
                )
            }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.roundToInt(), 0) }
                .semantics {
                    customActions = (startActions + actions.reversed()).map { action ->
                        CustomAccessibilityAction(action.label) { action.onClick(close); true }
                    }
                }
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        // Past the full reveal the card pulls like a rubber band: heavier the further it goes.
                        val limit = if (actions.isEmpty()) 0f else drops.maxSlide
                        val startLimit = if (startActions.isEmpty()) 0f else startDrops.maxSlide
                        val give = if (offset > 0f || (offset == 0f && delta > 0f)) {
                            val over = (offset - startRevealPx).coerceAtLeast(0f)
                            val room = (startLimit - startRevealPx).coerceAtLeast(1f)
                            if (delta > 0f && over > 0f) OVERDRAG_RESISTANCE * (1f - over / room).coerceIn(0f, 1f) else 1f
                        } else {
                            val over = (-offset - revealPx).coerceAtLeast(0f)
                            val room = (limit - revealPx).coerceAtLeast(1f)
                            if (delta < 0f && over > 0f) OVERDRAG_RESISTANCE * (1f - over / room).coerceIn(0f, 1f) else 1f
                        }
                        offset = (offset + delta * give).coerceIn(-limit, startLimit)
                    },
                    onDragStarted = { settling[0]?.cancel() },
                    onDragStopped = { velocity ->
                        if (offset > 0f) {
                            // Slid right: the left end's drops, mirrored.
                            val open = velocity > FLING_VELOCITY || (offset > startRevealPx / 2f && velocity > -FLING_VELOCITY)
                            if (open && startDrops.popAll() > 0) view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                            settleTo(if (open) startRevealPx else 0f, if (open) settle else shutSpring, velocity)
                        } else {
                            val open = actions.isNotEmpty() &&
                                (velocity < -FLING_VELOCITY || (offset < -revealPx / 2f && velocity < FLING_VELOCITY))
                            // Kept open: any drop still held by the card pops now and springs to its spot.
                            if (open && drops.popAll() > 0) view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                            settleTo(if (open) -revealPx else 0f, if (open) settle else shutSpring, velocity)
                        }
                    },
                )
                // Last in the chain, so switching it on and off never disturbs the drag above.
                .then(if (active) Modifier.glassPart(group, GlassShape.rounded(cardCorner)) else Modifier),
        ) { content(isOpen, close) }
    }
}

/** One drop: a piece of the group, sized and placed from [SwipeDrops] in the layout pass (no recomposition). */
@Composable
private fun BoxScope.SwipeTile(
    index: Int,
    drops: SwipeDrops,
    frame: MutableLongState,
    group: GlassGroupState,
    stretchy: Boolean,
    corner: Dp,
    @DrawableRes icon: Int,
    label: String,
    showLabel: Boolean,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    mirrored: Boolean = false,
) {
    val pull = rememberGlassPullState(TILE_PULL)
    // The card's own corner, so a drop hidden in its end never pokes out at a corner.
    val shape = RoundedCornerShape(corner)
    Box(
        Modifier
            .matchParentSize()
            .layout { measurable, constraints ->
                frame.longValue
                // The row's height comes from the card alone: when the row measures intrinsics the tile is 0 x 0.
                val rowW = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
                val rowH = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
                val squash = drops.squash(index)
                val w = (drops.width(index) + squash).roundToInt().coerceIn(0, rowW)
                val h = (rowH - squash * 0.6f).roundToInt().coerceIn(0, rowH)
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(rowW, rowH) {
                    // Mirrored drops come out of the card's left end: the same springs, measured from the left edge.
                    val center = if (mirrored) rowW - drops.center(index) else drops.center(index)
                    placeable.place((center - w / 2f).roundToInt(), (rowH - h) / 2)
                }
            }
            .glassPart(group, GlassShape.rounded(corner), if (stretchy) pull else null)
            .then(
                if (stretchy) {
                    Modifier.glassPullGesture(pull, enabled, onTap = onClick)
                } else {
                    Modifier.clip(shape).clickable(enabled = enabled, onClick = onClick)
                },
            )
            .semantics {
                role = Role.Button
                contentDescription = label
                if (enabled) onClick(label = label) { onClick(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .then(if (stretchy) Modifier.glassPullContent(pull) else Modifier)
                .graphicsLayer {
                    frame.longValue
                    val e = drops.exposure(index)
                    alpha = e * e
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(TILE_ICON))
            if (showLabel) Text(label, style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * The drops of a swipe row (two on task rows, three on Needs you cards), as springs (plain numbers, tested on the
 * JVM). Positions are drop centres in pixels from the row's left edge; the card's right edge is `width - slide`.
 * Drop 0 sits at the right edge, the next ones to its left.
 *
 * While the card holds a drop it sits hidden in the card's end and lags behind as the card slides ([HOLD_LAG]),
 * so it slides out past the end; once it is [breakGap] clear of the card the neck snaps: it pops (a stiff hold
 * becomes a bouncy spring) and springs to its spot. Drop 0 pops first, each next one starts bulging from the
 * card's end after the one before. Sliding back, the card touching a drop ([joinGap]) takes it again (the last
 * one first) and swallows it as the card closes.
 */
internal class SwipeDrops(val count: Int = 2) {
    var width = 0f
        private set
    var tile = 0f
        private set
    private var gap = 0f
    private var breakGap = 0f
    private var joinGap = 0f
    private var squashLimit = 0f
    private var held = 0f
    private val x = FloatArray(count)
    private val v = FloatArray(count)
    private val w = FloatArray(count)
    private val wv = FloatArray(count)
    private val popped = BooleanArray(count)

    /** A popped drop has left the card since it popped; only then can the card take it back. */
    private val clear = BooleanArray(count)

    /** The slide when each drop popped: only a card sliding back from there takes it again. */
    private val poppedAt = FloatArray(count)
    private var slide = 0f

    /** Slide that shows every drop at its spot, with the resting gap before the card. */
    val reveal: Float get() = count * (tile + gap)

    /** Slide at which drop 0 pops (drop i pops at i + 1 times this). */
    val firstPop: Float get() = (held + breakGap) / HOLD_LAG

    /** How far a finger can drag the card: a little past the last pop. */
    val maxSlide: Float get() = maxOf(reveal * 1.6f, count * firstPop + gap)

    val isAtRest: Boolean get() = popped.none { it } && v.all { abs(it) < REST_SPEED }

    fun configure(width: Float, tile: Float, gap: Float, breakGap: Float, joinGap: Float, squashLimit: Float, heldWidth: Float = tile / 2f) {
        val fresh = this.width == 0f
        this.width = width
        this.tile = tile
        this.gap = gap
        this.breakGap = breakGap
        this.joinGap = joinGap
        this.squashLimit = squashLimit
        // At most three quarters of a tile: the icon fades in as a popped drop grows from this to the full tile,
        // so a held drop as wide as the tile (a short row with round corners) would never show its icon.
        this.held = heldWidth.coerceIn(1f, tile * HELD_MAX_SHARE)
        if (fresh || slide == 0f) snap(0f)
    }

    fun spot(i: Int): Float = width - tile / 2f - i * (tile + gap)

    private fun edge(): Float = width - slide

    /** How far drop [i] has slid out past the card's end (it starts hidden in the end). */
    private fun out(i: Int): Float =
        minOf(HOLD_LAG * (slide - i * firstPop).coerceAtLeast(0f), held + breakGap + joinGap)

    /** Where the card holds drop [i]: its right edge [out] past the card's end, the rest still inside it. */
    private fun held(i: Int): Float = edge() + out(i) - held / 2f

    fun width(i: Int): Float = w[i].coerceAtLeast(0f)

    fun center(i: Int): Float = x[i]

    fun isPopped(i: Int): Boolean = popped[i]

    /** Squash and stretch along the motion as it pops and bounces (pixels added to its width). */
    fun squash(i: Int): Float = if (!popped[i]) 0f else abs((v[i] * SQUASH_PER_SPEED).coerceIn(-squashLimit, squashLimit))

    /** The icon shows once the drop has popped, as it grows into its tile: 0 inside the card, 1 at full size. */
    fun exposure(i: Int): Float = if (!popped[i]) 0f else ((width(i) - held) / (tile - held).coerceAtLeast(1f)).coerceIn(0f, 1f)

    /** Pops every drop the card still holds; returns how many popped. */
    fun popAll(): Int {
        var n = 0
        for (i in 0 until count) if (!popped[i]) { popped[i] = true; clear[i] = false; poppedAt[i] = slide; n++ }
        return n
    }

    /** Jumps straight to where the springs would settle (animations off). */
    fun snap(slide: Float): Int {
        this.slide = slide
        var n = 0
        if (slide <= 0f) popped.fill(false)
        for (i in 0 until count) {
            if (!popped[i] && slide >= (i + 1) * firstPop) { popped[i] = true; clear[i] = true; poppedAt[i] = slide; n++ }
            x[i] = if (popped[i]) spot(i) else held(i)
            v[i] = 0f
            w[i] = if (popped[i]) tile else held
            wv[i] = 0f
        }
        return n
    }

    /** Advances the springs by [dt] seconds with the card slid [slide] pixels; returns how many drops popped. */
    fun step(dt: Float, slide: Float): Int {
        this.slide = slide.coerceAtLeast(0f)
        if (width <= 0f || tile <= 0f) return 0
        var pops = 0
        val steps = ceil(dt / STEP).toInt().coerceAtLeast(1)
        val h = dt / steps
        repeat(steps) {
            val e = edge()
            // Pops in order: a drop only after the one before it. The neck snaps once it is breakGap clear.
            for (i in 0 until count) {
                if (popped[i] || (i > 0 && !popped[i - 1])) continue
                if ((x[i] - width(i) / 2f) - e > breakGap) { popped[i] = true; clear[i] = true; poppedAt[i] = this.slide; pops++ }
            }
            for (i in 0 until count) if (popped[i] && (x[i] - width(i) / 2f) - e > joinGap) clear[i] = true
            // Re-joins: the card has to reach the drop, the last one first.
            for (i in count - 1 downTo 0) {
                if (popped[i] && clear[i] && (i == count - 1 || !popped[i + 1]) && this.slide < poppedAt[i] &&
                    e + joinGap >= x[i] - width(i) / 2f
                ) popped[i] = false
            }
            for (i in 0 until count) {
                val goal = if (popped[i]) spot(i) else held(i)
                val k = if (popped[i]) FREE_STIFFNESS else HELD_STIFFNESS
                val c = 2f * sqrt(k) * if (popped[i]) FREE_DAMPING else HELD_DAMPING
                v[i] += (k * (goal - x[i]) - c * v[i]) * h
                x[i] += v[i] * h
                // Popped, it grows to a full tile with the same bounce; taken back, it shrinks to the held size.
                val goalW = if (popped[i]) tile else held
                wv[i] += (k * (goalW - w[i]) - c * wv[i]) * h
                w[i] += wv[i] * h
            }
        }
        return pops
    }

    companion object {
        const val DELETE = 0
        const val PIN = 1
        /** The drop moves this much of the card's slide out of the card's end while held. */
        const val HOLD_LAG = 0.6f
        private const val HELD_MAX_SHARE = 0.75f
        private const val STEP = 1f / 240f
        private const val HELD_STIFFNESS = 1800f
        private const val HELD_DAMPING = 0.95f
        private const val FREE_STIFFNESS = 420f
        private const val FREE_DAMPING = 0.38f
        private const val SQUASH_PER_SPEED = 0.018f
        private const val REST_SPEED = 1f
    }
}
