package app.krewd.ui

import android.view.WindowInsets as ViewInsets
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.krewd.KrewdViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the bottom panel shows. A new task has only [Agent]. */
enum class PanelTab { Agent, Chat }

/**
 * The room under a message box (a chat's composer, the new task). It holds the keyboard or the bottom panel, one at a
 * time and both the same height, so going from one to the other moves nothing: the panel takes the height the phone's
 * keyboard last had, and keeps the room until the keyboard has arrived in it (or has left it).
 */
@Stable
class BottomSlot internal constructor(private val scope: CoroutineScope, private val hideKeyboard: () -> Unit) {
    /** The open panel's tab; null while the keyboard or nothing is there. */
    var panel by mutableStateOf<PanelTab?>(null)
        private set
    /** The tab to draw, also while the panel slides away. */
    internal var drawn by mutableStateOf(PanelTab.Agent)
        private set
    /** The panel's height (px). */
    internal var height by mutableIntStateOf(0)
    /** The room the panel keeps now (px): [height] while open, on its way to 0 while it closes. */
    internal var held by mutableFloatStateOf(0f)
        private set
    private var ime by mutableIntStateOf(0)
    private var imeGoal by mutableIntStateOf(0)
    /** The panel made way for the keyboard, which is not there yet. */
    private var awaiting by mutableStateOf(false)
    /** The keyboard was told to go for the panel and has not answered yet. */
    private var dismissing = false
    /** The panel replaced the keyboard, so tapping the pill again brings that back. */
    private var overKeyboard = false
    private var moving: Job? = null

    /** A dialog opened from the panel takes the keyboard for itself: the panel stays under it. */
    var dialogOpen = false

    /** Puts the caret back into the message box and opens the keyboard. */
    var openKeyboard: () -> Unit = {}

    /** The keyboard or the panel is open (or opening): the owner writes or changes settings, and does not read. */
    val inUse: Boolean by derivedStateOf { panel != null || awaiting || imeGoal > 0 }

    /** The agent pill (and a chat's title): opens [tab], or closes the open panel, back to the keyboard it replaced. */
    fun toggle(tab: PanelTab) {
        if (panel != null) { if (overKeyboard) openKeyboard() else close() } else open(tab)
    }

    fun open(tab: PanelTab) {
        drawn = tab
        if (panel != null) { panel = tab; return }
        panel = tab
        awaiting = false
        overKeyboard = imeGoal > 0
        if (imeGoal > 0 || ime > 0) {
            // Behind the keyboard at once, at its height: as it leaves, the panel is already there.
            moving?.cancel()
            if (ime == imeGoal) height = ime
            held = height.toFloat()
            dismissing = imeGoal > 0
            hideKeyboard()
        } else slide(height.toFloat())
    }

    /** Down to nothing: Back, a sent message, a chat left. The keyboard, if it is open, stays. */
    fun close() {
        if (panel == null && !awaiting) return
        panel = null
        awaiting = false
        slide(0f)
    }

    /** The box is put away to read: whatever is open goes. */
    fun clear() {
        if (imeGoal > 0) hideKeyboard()
        close()
    }

    /** The keyboard's height now and where it is going, both in px from the window's bottom edge. */
    internal fun onKeyboard(now: Int, goal: Int) {
        ime = now
        imeGoal = goal
        if (goal == 0) dismissing = false
        // Whatever brought the keyboard (a tap on the text above all), the panel makes way for it.
        if (panel != null && goal > 0 && !dismissing && !dialogOpen) {
            panel = null
            awaiting = true
            moving?.cancel()
            held = maxOf(held, now.toFloat())
        }
        if (awaiting && goal > 0 && now >= goal) {
            awaiting = false
            if (held <= now) { moving?.cancel(); held = 0f } else slide(now.toFloat(), then = 0f)
        }
    }

    /** A keyboard that takes no room (floating, or a real one) never arrives: the panel's room goes after a moment. */
    internal suspend fun giveUpWaiting() {
        delay(ARRIVAL_MS)
        if (awaiting && imeGoal == 0) { awaiting = false; slide(0f) }
    }

    internal val waiting: Boolean get() = awaiting

    private fun slide(to: Float, then: Float = to) {
        moving?.cancel()
        moving = scope.launch {
            animate(held, to, animationSpec = tween(SLIDE_MS, easing = SLIDE)) { v, _ -> held = v }
            held = then
        }
    }

    private companion object {
        const val SLIDE_MS = 240
        const val ARRIVAL_MS = 700L
        val SLIDE = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
    }
}

/** A keyboard lower than this is a floating one's bar or a toolbar, not a height to copy. */
private val LEAST_KEYBOARD = 140.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun rememberBottomSlot(viewModel: KrewdViewModel): BottomSlot {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val slot = remember { BottomSlot(scope) { view.windowInsetsController?.hide(ViewInsets.Type.ime()) } }
    val ime = WindowInsets.ime
    val goal = WindowInsets.imeAnimationTarget
    val wide = window.width > window.height
    LaunchedEffect(slot, window, density) {
        if (window.height <= 0) return@LaunchedEffect
        val least = with(density) { LEAST_KEYBOARD.toPx() }
        fun fit(px: Float) = px.coerceIn(minOf(least, window.height * 0.4f), window.height * 0.62f).roundToInt()
        slot.height = fit(
            viewModel.keyboardHeight(wide)?.let { with(density) { it.dp.toPx() } }
                // Never seen one here: about what a phone's keyboard takes.
                ?: if (wide) window.height * 0.5f else (window.height * 0.4f).coerceAtMost(with(density) { 360.dp.toPx() }),
        )
        snapshotFlow { ime.getBottom(density) to goal.getBottom(density) }.collect { (now, to) ->
            slot.onKeyboard(now, to)
            if (now == to && now >= least && slot.panel == null && abs(now - slot.height) > 1) {
                slot.height = now
                viewModel.setKeyboardHeight(wide, with(density) { now.toDp().value })
            }
        }
    }
    if (slot.waiting) LaunchedEffect(slot) { slot.giveUpWaiting() }
    BackHandler(enabled = slot.panel != null) { slot.close() }
    return slot
}

/** Keeps the content above whatever is in the slot, or above the navigation bar while it is empty. */
@Composable
fun Modifier.aboveSlot(slot: BottomSlot): Modifier {
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    // Read while laying out only: the keyboard's every frame moves the box without composing the screen again.
    return layout { measurable, constraints ->
        val room = maxOf(ime.getBottom(this), nav.getBottom(this), slot.held.roundToInt())
        val max = if (constraints.hasBoundedHeight) (constraints.maxHeight - room).coerceAtLeast(0) else Constraints.Infinity
        val placed = measurable.measure(constraints.copy(minHeight = 0, maxHeight = max))
        layout(placed.width, placed.height + room) { placed.place(0, 0) }
    }
}

/** Draws the open panel in the slot. Put it at the bottom of the window, under the message box. */
@Composable
fun BoxScope.SlotPanel(slot: BottomSlot, content: @Composable (PanelTab) -> Unit) {
    val there by remember(slot) { derivedStateOf { slot.panel != null || slot.held > 0f } }
    if (!there) return
    val density: Density = LocalDensity.current
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .offset { IntOffset(0, (slot.height - slot.held).roundToInt().coerceAtLeast(0)) }
            .fillMaxWidth()
            .height(with(density) { slot.height.toDp() })
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .semantics { paneTitle = if (slot.drawn == PanelTab.Agent) "Agent settings" else "This chat" }
            // What it does not use itself must not reach the chat behind it.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        CompositionLocalProvider(LocalOnGlass provides true) { content(slot.drawn) }
    }
}
