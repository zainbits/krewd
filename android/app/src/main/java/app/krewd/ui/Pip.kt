package app.krewd.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.data.Pip
import app.krewd.data.pipFolds
import app.krewd.data.pipOnRight
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val PIP_MARGIN = 12.dp
private val MIN_WIDE = 110.dp
private val MIN_TALL = 150.dp

/** Room around the PiP that also takes touches, so the second finger of a pinch can land just outside it. */
private val REACH = 16.dp

/** The view as last laid out (px). The gesture reads it fresh, because it must not restart while the view grows under the fingers. */
private class PipFit(val wide: Boolean, val side: Dp, val maxSide: Dp, val maxX: Float, val maxY: Float, val width: Float, val height: Float, val room: Float)

/** The edge tab as a drag shows it before letting go: its side, and how high (px from the top of the PiP's room). */
private data class FoldHint(val right: Boolean, val y: Float)

/**
 * A live view of a browser tab floating over a chat (watch-only), or, [pip] folded, a small tab at the chat's edge that
 * brings it back. Drag the view anywhere: it snaps to the nearest corner. Its arrow, or a drag against the left or right
 * edge (data/Pip.kt), folds it there, which ends its stream. Pinch it to resize: a horizontal tab by width, up to the
 * screen's width; a vertical tab by height, up to the room between the title and the composer. The tab sets the shape,
 * and the size is remembered. Tap it to open the tab full screen. [live]: the agent is using the tab now (red dot);
 * otherwise it is paused (no dot). [fits]: there is room for the view; the edge tab needs less. A stream in trouble says
 * so and dims its last picture.
 */
@Composable
fun BrowserPip(
    pip: Pip,
    label: String,
    live: Boolean,
    viewModel: KrewdViewModel,
    top: Dp,
    bottom: Dp,
    fits: Boolean,
    onFold: (right: Boolean, y: Float) -> Unit,
    onShow: () -> Unit,
    onOpen: () -> Unit,
) {
    val folded = pip.folded
    // Kept while folded, so the view comes back in the tab's shape, not the usual one until its first picture.
    var shape by remember(pip.tab) { mutableFloatStateOf(16f / 9f) }
    var hint by remember { mutableStateOf<FoldHint?>(null) }
    val topPx = with(LocalDensity.current) { top.toPx() }
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = top, bottom = bottom)) {
        val room = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        // The lit tab stays until the fold has reached this screen, so it does not blink in between.
        LaunchedEffect(folded) { if (folded != null) hint = null }
        val tabAt = hint ?: folded?.let { FoldHint(it.right, it.y - topPx) }
        // Folding, the view shrinks into its tab, and it grows out of it again.
        val origin = remember { mutableStateOf(TransformOrigin(1f, 0.2f)) }
        folded?.let { origin.value = TransformOrigin(if (it.right) 1f else 0f, ((it.y - topPx) / room).coerceIn(0f, 1f)) }
        AnimatedVisibility(
            visible = folded == null && fits,
            enter = fadeIn(tween(FOLD_MS)) + scaleIn(tween(FOLD_MS), initialScale = 0.15f, transformOrigin = origin.value),
            exit = fadeOut(tween(FOLD_MS)) + scaleOut(tween(FOLD_MS), targetScale = 0.12f, transformOrigin = origin.value),
        ) {
            key(pip.tab) {
                LiveView(pip.tab, label, live, viewModel, open = folded == null, shape, onShape = { shape = it }, onHint = { hint = it }, onFold = { right, y -> onFold(right, y + topPx) }, onOpen = onOpen)
            }
        }
        // Drawn on its way out too, where it last was.
        val last = remember { mutableStateOf(FoldHint(true, 0f)) }
        if (tabAt != null) last.value = tabAt
        val at = last.value
        AnimatedVisibility(
            visible = tabAt != null,
            enter = fadeIn(tween(TAB_MS)) + slideInHorizontally(tween(TAB_MS)) { if (at.right) it / 2 else -it / 2 },
            exit = fadeOut(tween(TAB_MS)) + slideOutHorizontally(tween(TAB_MS)) { if (at.right) it / 2 else -it / 2 },
            modifier = Modifier
                .align(if (at.right) Alignment.TopEnd else Alignment.TopStart)
                // On its side, the phone's navigation bar or camera may take the edge.
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))
                .offset {
                    val high = EDGE_TAB_TOUCH.height.toPx()
                    IntOffset(0, (at.y - high / 2).coerceIn(0f, (room - high).coerceAtLeast(0f)).roundToInt())
                },
        ) { EdgeTab(right = at.right, live = live, ready = hint != null, onClick = onShow) }
    }
}

private const val FOLD_MS = 240
private const val TAB_MS = 180
private val EDGE_TAB_TOUCH = DpSize(44.dp, 60.dp)
private val EDGE_TAB = DpSize(20.dp, 52.dp)

/** The folded live view: a small tab at the chat's edge, in a larger touch area. [ready]: letting go of the drag folds the view into it. */
@Composable
private fun EdgeTab(right: Boolean, live: Boolean, ready: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = if (right) RoundedCornerShape(topStart = 13.dp, bottomStart = 13.dp) else RoundedCornerShape(topEnd = 13.dp, bottomEnd = 13.dp)
    Box(
        Modifier
            .size(EDGE_TAB_TOUCH)
            // The edge is where the phone's Back swipe starts: a finger that slips on the tab must not leave the chat.
            .systemGestureExclusion()
            .clickable(interactionSource = null, indication = null, enabled = !ready, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Show the live view" },
        contentAlignment = if (right) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            modifier = Modifier.size(EDGE_TAB),
            shape = shape,
            color = if (ready) colors.primary else colors.surfaceContainerHighest,
            contentColor = if (ready) colors.onPrimary else colors.onSurface,
            border = if (ready) null else BorderStroke(1.dp, colors.outlineVariant),
            shadowElevation = 3.dp,
        ) {
            Box {
                Icon(painterResource(R.drawable.ic_web_24), contentDescription = null, modifier = Modifier.align(Alignment.Center).size(16.dp))
                if (live) Box(Modifier.align(Alignment.TopCenter).padding(top = 7.dp).size(7.dp).background(LIVE_RED, CircleShape))
            }
        }
    }
}

private val LIVE_RED = Color(0xFFFF5A5A)

/** The open view in the whole room of the PiP. [open]: false while it leaves into its tab. [shape]: the tab's width over its height until its picture says so. */
@Composable
private fun LiveView(
    tabId: String,
    label: String,
    live: Boolean,
    viewModel: KrewdViewModel,
    open: Boolean,
    shape: Float,
    onShape: (Float) -> Unit,
    onHint: (FoldHint?) -> Unit,
    onFold: (right: Boolean, y: Float) -> Unit,
    onOpen: () -> Unit,
) {
    val frame by viewModel.frame.collectAsStateWithLifecycle()
    val streamError by remember { viewModel.state.map { it.streamError }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val failures by remember { viewModel.state.map { it.streamFailures }.distinctUntilChanged() }.collectAsStateWithLifecycle(0)
    val hint by rememberUpdatedState(onHint)
    val foldNow by rememberUpdatedState(onFold)
    val openNow by rememberUpdatedState(onOpen)
    DisposableEffect(tabId) {
        viewModel.watchTab(tabId, sharp = false)
        onDispose {
            viewModel.unwatch(tabId, sharp = false)
            hint(null)
        }
    }
    val current = frame?.takeIf { it.tabId == tabId }
    val ratio = current?.ratio ?: shape
    LaunchedEffect(ratio) { onShape(ratio) }
    val wide = ratio >= 1f
    var wideWidth by remember { mutableStateOf(viewModel.pipSize(wide = true).dp) }
    var tallHeight by remember { mutableStateOf(viewModel.pipSize(wide = false).dp) }
    var gesturing by remember { mutableStateOf(false) }
    // It has been folded: it leaves from where it is.
    var leaving by remember { mutableStateOf(false) }
    // Letting go now folds it: it is dimmed, and the tab at the edge lights up.
    var ready by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val roomW = maxWidth - PIP_MARGIN * 2
        val roomH = maxHeight - PIP_MARGIN * 2
        // The tab keeps its shape, so the side the pinch follows stops where the other side would overflow.
        val minSide = if (wide) MIN_WIDE else MIN_TALL
        val maxSide = (if (wide) minOf(roomW, roomH * ratio) else minOf(roomH, roomW / ratio)).coerceAtLeast(minSide)
        val side = (if (wide) wideWidth else tallHeight).coerceIn(minSide, maxSide)
        val width = if (wide) side else side * ratio
        val height = if (wide) side / ratio else side
        val maxX = with(density) { (roomW - width).toPx() }.coerceAtLeast(0f)
        val maxY = with(density) { (roomH - height).toPx() }.coerceAtLeast(0f)
        // The server sends frames no larger than this small picture (once a pinch that resizes it has settled).
        val widthPx = with(density) { width.toPx() }.roundToInt()
        val heightPx = with(density) { height.toPx() }.roundToInt()
        LaunchedEffect(tabId, widthPx, heightPx) {
            delay(300)
            viewModel.streamSize(tabId, widthPx, heightPx)
        }
        val margin = with(density) { PIP_MARGIN.toPx() }
        val fit by rememberUpdatedState(PipFit(wide, side, maxSide, maxX, maxY, widthPx.toFloat(), heightPx.toFloat(), constraints.maxWidth.toFloat()))
        var corner by remember { mutableStateOf(viewModel.pipCorner.let { (right, low) -> Offset(if (right) 1f else 0f, if (low) 1f else 0f) }) }
        val position = remember { Animatable(Offset(corner.x * maxX, corner.y * maxY), Offset.VectorConverter) }
        LaunchedEffect(maxX, maxY, corner) {
            // Under the fingers the PiP goes where they take it; otherwise it rests in its corner.
            if (!gesturing && !leaving) position.animateTo(Offset(corner.x * maxX, corner.y * maxY), spring())
        }
        // Brought back before it had left: to its corner again.
        LaunchedEffect(open) {
            if (!open || !leaving) return@LaunchedEffect
            leaving = false
            gesturing = false
            ready = false
            corner = viewModel.pipCorner.let { (right, low) -> Offset(if (right) 1f else 0f, if (low) 1f else 0f) }
            position.animateTo(Offset(corner.x * maxX, corner.y * maxY), spring())
        }
        // The side it folds to, where its arrow stands: under a finger the half its middle is in, else its corner's.
        val right by remember { derivedStateOf { if (gesturing) pipOnRight(margin + position.value.x, fit.width, fit.room) else corner.x > 0.5f } }
        val fold: (Boolean, Boolean) -> Unit = { toRight, low ->
            leaving = true
            viewModel.pipCorner = toRight to low
            foldNow(toRight, margin + position.value.y + fit.height / 2)
        }
        val dim by animateFloatAsState(if (ready) 0.55f else 1f, tween(120), label = "fold")
        val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
        Box(
            Modifier
                .offset {
                    val edge = (PIP_MARGIN - REACH).toPx()
                    IntOffset((position.value.x + edge).roundToInt(), (position.value.y + edge).roundToInt())
                }
                .size(width + REACH * 2, height + REACH * 2)
                // A drag that starts on the view near the edge moves it; it is not the phone's Back swipe.
                .systemGestureExclusion()
                .graphicsLayer { alpha = dim }
                .onPlaced { place[0] = it }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val reach = REACH.toPx()
                        val onPip = down.position.x in reach..(size.width - reach) && down.position.y in reach..(size.height - reach)
                        val slop = viewConfiguration.touchSlop
                        // The finger in the chat: where it went down, and how far it has gone since.
                        val from = position.value.x + margin - reach + down.position.x
                        var gone = 0f
                        var pinched = false
                        var fingers = listOf(down.id)
                        var last = place[0]?.takeIf { it.isAttached }?.localToRoot(down.position)
                        var moving = false
                        var pan = Offset.Zero
                        var zoom = 1f
                        var length = fit.side
                        var at = position.value
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.none { it.pressed }) {
                                // Consumed: the arrow took the tap, or the phone took the gesture over.
                                val taken = event.changes.any { it.isConsumed }
                                if (taken) ready = false
                                // A tap opens the tab.
                                if (!moving && onPip && !taken) openNow()
                                break
                            }
                            val zoomChange = event.calculateZoom()
                            // Where the fingers are on the screen, not how far they went over the view: it moves under
                            // them, and Compose leaves out a move that ends on the same spot of it.
                            val held = event.changes.filter { it.pressed }
                            val spot = place[0]?.takeIf { it.isAttached }?.localToRoot(held.fold(Offset.Zero) { sum, c -> sum + c.position } / held.size.toFloat())
                            val same = held.map { it.id } == fingers
                            val panChange = if (spot != null && same) spot - (last ?: spot) else Offset.Zero
                            last = spot
                            fingers = held.map { it.id }
                            gone += panChange.x
                            if (event.changes.count { it.pressed } > 1) pinched = true
                            if (!moving) {
                                pan += panChange
                                zoom *= zoomChange
                                if (pan.getDistance() > slop || abs(1f - zoom) * event.calculateCentroidSize(useCurrent = false) > slop) {
                                    moving = true
                                    gesturing = true
                                    length = fit.side
                                    at = position.value
                                }
                            }
                            if (!moving) continue
                            var shift = panChange
                            if (zoomChange != 1f) {
                                val now = fit
                                val next = (length * zoomChange).coerceIn(if (now.wide) MIN_WIDE else MIN_TALL, now.maxSide)
                                // Grow around the fingers: the point between them stays under them.
                                val between = event.calculateCentroid(useCurrent = true) - Offset(reach, reach)
                                shift += between * (1f - next / length)
                                length = next
                                if (now.wide) wideWidth = next else tallHeight = next
                            }
                            at += shift
                            val target = at
                            scope.launch { position.snapTo(target) }
                            // Against an edge it folds, with one finger only: a pinch may well take it past one.
                            val now = fit
                            val against = !pinched &&
                                pipFolds((margin + at.x).toDp().value, now.width.toDp().value, now.room.toDp().value, (from + gone).toDp().value, gone.toDp().value)
                            if (against && !ready) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            ready = against
                            hint(if (against) FoldHint(pipOnRight(margin + at.x, now.width, now.room), margin + at.y + now.height / 2) else null)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                        if (moving) {
                            val now = fit
                            viewModel.setPipSize(now.wide, length.value)
                            val toRight = pipOnRight(margin + at.x, now.width, now.room)
                            val low = at.y > now.maxY / 2
                            if (ready) {
                                fold(toRight, low)
                            } else {
                                hint(null)
                                gesturing = false
                                corner = Offset(if (toRight) 1f else 0f, if (low) 1f else 0f)
                                viewModel.pipCorner = toRight to low
                                scope.launch { position.animateTo(Offset(corner.x * now.maxX, corner.y * now.maxY), spring()) }
                            }
                        }
                    }
                },
        ) {
            Surface(
                modifier = Modifier
                    .padding(REACH)
                    .fillMaxSize()
                    .semantics { onClick(label = "Open the tab") { openNow(); true } },
                shape = RoundedCornerShape(16.dp),
                color = Color.Black,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 8.dp,
            ) {
                // Connecting (no picture yet), Reconnecting (a few failed tries), then why it stays down.
                val trouble = when {
                    streamError != null && failures > 3 -> streamError
                    streamError != null -> "Reconnecting…"
                    current == null -> "Connecting…"
                    else -> null
                }
                Box {
                    if (current == null) {
                        CircularProgressIndicator(Modifier.align(Alignment.Center).size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Image(
                            bitmap = current.bitmap.asImageBitmap(),
                            contentDescription = "Live view of the agent's tab",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().alpha(if (streamError != null) 0.45f else 1f),
                        )
                    }
                    Row(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                            .padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Red only while the agent uses the tab; a broken stream says so instead of looking live.
                        if (trouble != null) {
                            Box(Modifier.size(6.dp).background(Color(0xFF9E9E9E), CircleShape))
                        } else if (live) {
                            Box(Modifier.size(6.dp).background(LIVE_RED, CircleShape))
                        }
                        Text(trouble ?: label, color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // The arrow stands on the side it folds to, and points there; its touch area is larger than its circle.
                    Box(
                        Modifier
                            .align(if (right) Alignment.TopEnd else Alignment.TopStart)
                            .size(44.dp)
                            .clickable(interactionSource = null, indication = null, role = Role.Button) { if (open) fold(right, corner.y > 0.5f) }
                            .semantics { contentDescription = "Fold the live view to the ${if (right) "right" else "left"} edge" },
                        contentAlignment = if (right) Alignment.TopEnd else Alignment.TopStart,
                    ) {
                        Box(Modifier.padding(5.dp).size(26.dp).background(Color(0xAA000000), CircleShape), contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(if (right) R.drawable.ic_ph_arrow_line_right_24 else R.drawable.ic_ph_arrow_line_left_24),
                                contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
