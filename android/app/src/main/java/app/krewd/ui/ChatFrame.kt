package app.krewd.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.krewd.R
import app.krewd.constants.ShellDimensions
import kotlinx.coroutines.delay
import kotlin.math.abs

/*
 * What floats over a chat and how the chat makes room for it. A chat has no top bar: its Back and title come in while
 * the owner scrolls up, and stay away while they read on or write.
 */

/** Height of the chip that leads to a chat's parent, under its title, and the gap over it. */
val PARENT_CHIP_ROOM = 34.dp + 6.dp

/**
 * How much of the chat's list the message box (with the keyboard or panel under it) covers. At its end the chat moves
 * up with the box, so its last lines stay in sight; scrolled up to read, it stays where it is and the box goes over it.
 */
@Stable
class BoxRoom(private val list: LazyListState, private val follows: () -> Boolean) {
    /** The box and what is under it, from the window's bottom edge (px). */
    var stack by mutableIntStateOf(0)
        private set
    /** What the list leaves free at its end (px): [stack], except while the box is at full height over the chat. */
    var given by mutableIntStateOf(0)
        private set
    /** At full height (or on the way from it): the chat under it does not move up for that. */
    internal var over = false

    fun measured(height: Int) {
        stack = height
        fit()
    }

    fun fit() {
        val more = stack - given
        if (more == 0 || (over && more > 0 && given > 0)) return
        if (given > 0 && !follows()) {
            // Moving the list ends a scroll that is going on: that waits until it is done ([BoxRoomEffects]).
            if (list.isScrollInProgress) return
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + more)
        }
        given = stack
    }

    /** The list's padding, its end read while it is measured: the keyboard's every frame composes nothing. */
    fun padding(top: Dp, density: Density): PaddingValues = object : PaddingValues {
        override fun calculateLeftPadding(layoutDirection: LayoutDirection) = ShellDimensions.CONTENT_HORIZONTAL_PADDING
        override fun calculateRightPadding(layoutDirection: LayoutDirection) = ShellDimensions.CONTENT_HORIZONTAL_PADDING
        override fun calculateTopPadding() = top
        override fun calculateBottomPadding() = with(density) { given.toDp() } + ShellDimensions.CONTENT_CLEARANCE
    }
}

/** [full]: the box is at full height. [onEnd]: the box went down and the chat's end is in sight again. */
@Composable
fun BoxRoomEffects(room: BoxRoom, list: LazyListState, full: Boolean, onEnd: () -> Unit) {
    LaunchedEffect(room, full) {
        if (full) { room.over = true; return@LaunchedEffect }
        // The box still shrinks from full height: the chat follows it down only past where it was.
        delay(BOX_SETTLE_MS)
        room.over = false
        room.fit()
    }
    LaunchedEffect(room) {
        snapshotFlow { list.isScrollInProgress }.collect { if (!it) room.fit() }
    }
    LaunchedEffect(room) {
        var before = 0
        snapshotFlow { room.given }.collect { now ->
            if (now < before) {
                withFrameNanos { }
                if (!list.canScrollBackward && !list.isScrollInProgress) onEnd()
            }
            before = now
        }
    }
}

private const val BOX_SETTLE_MS = 420L

/** Whether a chat's Back and title show. */
@Stable
class ChatTop(private val list: LazyListState, private val slop: Float, private val always: Boolean) {
    private var wanted by mutableStateOf(true)
    /** The owner writes, or changes settings. */
    var writing by mutableStateOf(false)
        private set
    private var moved = 0f

    val shown by derivedStateOf {
        // At the chat's beginning too, which is also a chat too short to scroll. The list runs from its end up.
        always || (!writing && (wanted || !list.canScrollForward))
    }

    fun write(now: Boolean) {
        writing = now
        if (now) wanted = false
    }

    /** The chat's own scrolling: towards older messages brings the title in, reading on sends it away. */
    val scroll = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (writing || consumed.y == 0f) return Offset.Zero
            if (moved * consumed.y < 0) moved = 0f
            moved += consumed.y
            if (abs(moved) > slop) wanted = moved > 0
            return Offset.Zero
        }
    }
}

@Composable
fun rememberChatTop(chatId: String?, list: LazyListState): ChatTop {
    val density = LocalDensity.current
    val context = LocalContext.current
    return remember(chatId, list) {
        // With TalkBack nothing hides: it finds things by where they are.
        val spoken = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
        ChatTop(list, with(density) { 10.dp.toPx() }, spoken)
    }
}

/** Back, the chat's title (opens This chat) and, for a chat started from another one, the way to that. */
@Composable
fun ChatTopPills(visible: Boolean, title: String, parent: String?, onBack: () -> Unit, onTitle: (() -> Unit)?, onParent: () -> Unit, modifier: Modifier = Modifier, end: (@Composable () -> Unit)? = null) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
        modifier = modifier,
    ) {
        Column {
            LiquidRow(Modifier.fillMaxWidth()) {
                KrewdIconPill(onClick = onBack, icon = R.drawable.ic_chevron_left_24, contentDescription = "Back")
                val name: @Composable (Modifier) -> Unit = { room ->
                    KrewdPill(onClick = onTitle, enabled = onTitle != null, modifier = room.semantics { contentDescription = "$title. Chat options" }) {
                        Text(
                            title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                    }
                }
                // [end] (a card's stage) stands at the far end; the title takes what is left.
                if (end == null) name(Modifier.weight(1f, fill = false)) else {
                    Box(Modifier.weight(1f)) { name(Modifier) }
                    end()
                }
            }
            if (parent != null) KrewdPill(
                onClick = onParent, height = 34.dp,
                modifier = Modifier.padding(top = 6.dp).semantics { contentDescription = "Parent chat: $parent" },
            ) {
                Text(
                    "↑ $parent", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
            }
        }
    }
}

/**
 * What stands at the bottom of a chat, top to bottom: [extras] (notes, waiting messages), the [voice] bar and the
 * message [box]. When there is little room the box takes what it needs first, and the extras (which scroll) the rest.
 */
@Composable
fun BoxStack(modifier: Modifier, extras: @Composable () -> Unit, voice: @Composable () -> Unit, box: @Composable () -> Unit) {
    Layout(
        contents = listOf({ Column { extras() } }, { Column { voice() } }, { Column(verticalArrangement = Arrangement.Bottom) { box() } }),
        modifier = modifier,
    ) { (extra, spoken, message), constraints ->
        val loose = constraints.copy(minHeight = 0)
        val bar = spoken.first().measure(loose)
        val main = message.first().measure(loose.copy(maxHeight = (constraints.maxHeight - bar.height).coerceAtLeast(0)))
        val rest = extra.first().measure(loose.copy(maxHeight = (constraints.maxHeight - bar.height - main.height).coerceAtLeast(0)))
        layout(constraints.maxWidth, rest.height + bar.height + main.height) {
            rest.place(0, 0)
            bar.place(0, rest.height)
            main.place(0, rest.height + bar.height)
        }
    }
}

/**
 * Puts a small card over the message box: above everything at the bottom ([room]), or, when that leaves it no place (the
 * box is at full height), over the box's own row of buttons, whose top is at [rowTop] in the window.
 */
fun Modifier.overBox(room: BoxRoom, rowTop: () -> Int, topLimit: Int, atEnd: Boolean): Modifier = layout { measurable, constraints ->
    val card = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val gap = 8.dp.roundToPx()
    val side = ShellDimensions.COMPOSER_MARGIN.roundToPx() + gap
    layout(constraints.maxWidth, constraints.maxHeight) {
        val above = constraints.maxHeight - room.stack - gap
        val bottom = if (above - card.height >= topLimit) above else rowTop() - gap
        card.place(if (atEnd) constraints.maxWidth - side - card.width else side, (bottom - card.height).coerceAtLeast(topLimit))
    }
}
