package app.krewd.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import kotlin.math.roundToInt

// The controls the agent's settings are made of (AgentSettings.kt); the web app's kit has the same three.

internal val CARD_SHAPE = RoundedCornerShape(16.dp)

/**
 * An ordered scale (effort) as one thick track: tap or drag to a step, which is picked when the finger lets go.
 * [at] is the picked step or -1. [head] stands over the track with the step shown now, also while dragging.
 */
@Composable
fun StepTrack(label: String, names: List<String>, at: Int, enabled: Boolean, onPick: (Int) -> Unit, head: @Composable (shown: Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val view = LocalView.current
    val last = names.lastIndex
    var drag by remember { mutableStateOf<Int?>(null) }
    val shown = drag ?: at
    val pick by rememberUpdatedState { i: Int -> if (i != at && i in 0..last) onPick(i) }
    val full by animateFloatAsState((shown + 1f) / names.size, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 900f), label = "step")
    head(shown)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .semantics {
                contentDescription = label
                stateDescription = names.getOrNull(shown) ?: "Not set"
                progressBarRangeInfo = ProgressBarRangeInfo(shown.coerceAtLeast(0).toFloat(), 0f..last.toFloat(), (last - 1).coerceAtLeast(0))
                if (enabled) setProgress { to -> pick(to.roundToInt().coerceIn(0, last)); true } else disabled()
            }
            .onKeyEvent { e ->
                val to = when (e.key) {
                    Key.DirectionRight -> at + 1
                    Key.DirectionLeft -> at - 1
                    else -> return@onKeyEvent false
                }
                if (enabled && e.type == KeyEventType.KeyDown) pick(to)
                enabled
            }
            .focusable(enabled)
            .pointerInput(enabled, names.size) {
                if (!enabled) return@pointerInput
                fun follow(x: Float) {
                    val i = (x / size.width * names.size).toInt().coerceIn(0, last)
                    if (drag != null && drag != i) view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
                    drag = i
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    try {
                        follow(down.position.x)
                        val moved = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume(); follow(change.position.x) }
                        // Not sideways: a tap when the finger went up here, else the page scrolls and nothing is picked.
                        val done = if (moved != null) horizontalDrag(moved.id) { it.consume(); follow(it.position.x) }
                        else currentEvent.changes.any { it.id == down.id && it.changedToUp() }
                        if (done) drag?.let(pick)
                    } finally {
                        drag = null
                    }
                }
            },
    ) {
        val corner = CornerRadius(11.dp.toPx())
        val step = size.width / names.size
        val end = size.width * full
        drawRoundRect(colors.onSurface.copy(alpha = 0.11f), cornerRadius = corner)
        if (end > 0f) drawRoundRect(colors.primary, size = Size(end, size.height), cornerRadius = corner)
        for (i in 0..last) {
            if (i == shown) continue
            val x = step * (i + 0.5f)
            drawCircle((if (x < end) colors.onPrimary else colors.onSurfaceVariant).copy(alpha = 0.6f), 2.5.dp.toPx(), Offset(x, size.height / 2))
        }
        if (shown >= 0) {
            val bar = Size(4.dp.toPx(), 18.dp.toPx())
            drawRoundRect(colors.onPrimary, Offset(end - 9.dp.toPx() - bar.width, (size.height - bar.height) / 2), bar, CornerRadius(bar.width / 2))
        }
    }
}

/** One choice of [IconSegments]; without an [icon] it shows its first letter. */
data class IconSegment(val id: String, val name: String, val hint: String?, val icon: Int?)

/**
 * Exclusive choices with long names in one line: an icon each, and only the picked one says its name. What another one is
 * shows over the line while a finger holds it (letting go picks nothing).
 */
@Composable
fun IconSegments(choices: List<IconSegment>, picked: String?, enabled: Boolean, onPick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var tip by remember { mutableStateOf<IconSegment?>(null) }
    BoxWithConstraints(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f)) {
        // The picked one takes what its name needs, as long as every other one keeps its icon.
        val room = (maxWidth - 8.dp - 36.dp * (choices.size - 1)).coerceAtLeast(36.dp)
        Row(Modifier.fillMaxWidth().background(colors.surfaceContainerHighest, CARD_SHAPE).padding(4.dp)) {
            choices.forEach { c ->
                val on = c.id == picked
                val ink = if (on) colors.onPrimary else colors.onSurfaceVariant
                Row(
                    Modifier
                        .then(if (on) Modifier.widthIn(max = room) else Modifier.weight(1f))
                        .height(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (on) colors.primary else Color.Transparent)
                        .semantics { contentDescription = c.name; selected = on }
                        .holdable(enabled, Role.RadioButton, onHold = { tip = c.takeIf { _ -> it } }, onClick = { if (!on) onPick(c.id) })
                        .padding(horizontal = if (on) 12.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                ) {
                    if (c.icon != null) Icon(painterResource(c.icon), contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
                    else Text(c.name.take(1).uppercase(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = ink, modifier = Modifier.clearAndSetSemantics { })
                    if (on) {
                        Text(
                            c.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics { },
                        )
                    }
                }
            }
        }
        tip?.let { HoldTip(it.name, it.hint, maxWidth) }
    }
}

/** One switch of [ToggleTiles]: its name, what it is set to, and in [hint] what it does. */
data class ToggleItem(val icon: Int, val title: String, val state: String, val hint: String?, val on: Boolean, val onChange: (Boolean) -> Unit)

/** Small switches as tiles, two in a row, filled when on. Holding one says what it does. */
@Composable
fun ToggleTiles(items: List<ToggleItem>, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    items.chunked(2).forEach { row ->
        var tip by remember { mutableStateOf<ToggleItem?>(null) }
        BoxWithConstraints(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f)) {
            // Both as tall as the taller one, which large text can make.
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { t ->
                    val fill by animateColorAsState(if (t.on) colors.secondaryContainer else colors.surfaceContainerHighest, label = "tile")
                    Row(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 50.dp)
                            .clip(CARD_SHAPE)
                            .background(fill)
                            .semantics { contentDescription = t.title; stateDescription = t.state; toggleableState = ToggleableState(t.on) }
                            .holdable(enabled, Role.Switch, onHold = { tip = t.takeIf { _ -> it } }, onClick = { t.onChange(!t.on) })
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(painterResource(t.icon), contentDescription = null, tint = if (t.on) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f).clearAndSetSemantics { }) {
                            Text(t.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = if (t.on) colors.onSecondaryContainer else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.state, style = MaterialTheme.typography.bodySmall, color = if (t.on) colors.onSecondaryContainer else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            tip?.let { HoldTip(it.title, it.hint, maxWidth) }
        }
    }
}

/** A tap is a click; [onHold] is true from a long press until the finger leaves, and then there is no click. */
@Composable
private fun Modifier.holdable(enabled: Boolean, role: Role, onHold: (Boolean) -> Unit, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val hold by rememberUpdatedState(onHold)
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) { if (!pressed && held) { held = false; hold(false) } }
    // A screen reader's long press has no finger that could leave again.
    return combinedClickable(source, ripple(), enabled, role = role, onLongClick = { if (pressed) { held = true; hold(true) } }, onClick = onClick)
}

/** What a held control is, over the line it stands in and as wide. */
@Composable
private fun HoldTip(title: String, hint: String?, width: Dp) {
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    val above = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
                IntOffset(anchorBounds.left, (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(0))
        }
    }
    Popup(above) {
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.width(width)) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 9.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                if (!hint.isNullOrBlank() && hint != title) Text(hint, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
