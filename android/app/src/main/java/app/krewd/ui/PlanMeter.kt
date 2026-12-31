package app.krewd.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.UiState
import app.krewd.data.PlanLimit
import app.krewd.data.PlanMeter
import app.krewd.data.planMeter
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.Instant
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.util.Optional
import kotlin.coroutines.resume

@Stable
class ChatPlan {
    var meter by mutableStateOf<PlanMeter?>(null)
    var expanded by mutableStateOf(false)
}

/** A reading belongs to one opening of the Agent panel. Discard late replies after closing. */
@Composable
fun rememberChatPlan(state: UiState, vm: KrewdViewModel, tab: PanelTab?): ChatPlan {
    val chat = state.openSession
    val engine = chat?.engine
    val open = tab == PanelTab.Agent
    val plan = remember(chat?.id, engine, open) { ChatPlan() }
    LaunchedEffect(plan) {
        if (!open || engine == null || state.connection !is Connection.Online) return@LaunchedEffect
        plan.meter = suspendCancellableCoroutine<PlanMeter?> { continuation ->
            vm.request({ Optional.ofNullable(it.planMeter(engine)) }) { result, _ ->
                continuation.resume(result?.orElse(null))
            }
        }
    }
    return plan
}

private fun tint(minutes: Int, dark: Boolean): Color = when {
    minutes == 10080 -> if (dark) Color(0xffc0abff) else Color(0xff6745a8)
    else -> if (dark) Color(0xff85d6ff) else Color(0xff00668a)
}

@Composable
private fun leftInk(left: Int?): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        left == 0 -> colors.error
        left != null && left <= 15 -> if (colors.onSurface.red > .6f) Color(0xffffcc73) else Color(0xff865000)
        else -> colors.onSurface
    }
}

@Composable
fun PlanRing(plan: ChatPlan) {
    val windows = plan.meter?.windows ?: return
    val first = windows.firstOrNull()
    val other = windows.getOrNull(1)
    val colors = MaterialTheme.colorScheme
    val otherInk = leftInk(other?.left)
    val description = windows.joinToString(", ") { "${it.name} ${it.left}% left" }.ifEmpty { "Limits unavailable" }
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Toggle plan usage") { plan.expanded = !plan.expanded }
            .semantics {
                contentDescription = "Plan usage. $description"
                stateDescription = if (plan.expanded) "Expanded" else "Collapsed"
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(38.dp)) {
            val stroke = Stroke(width = 3.3.dp.toPx(), cap = StrokeCap.Round)
            val inset = Offset(2.5.dp.toPx(), 2.5.dp.toPx())
            val bounds = Size(size.width - inset.x * 2, size.height - inset.y * 2)
            fun arc(w: PlanLimit?, start: Float, sweep: Float) {
                val ink = w?.let { tint(it.minutes, colors.onSurface.red > .6f) } ?: colors.onSurfaceVariant
                drawArc(ink.copy(alpha = .26f), start, sweep, false, inset, bounds, style = stroke)
                if (w != null && w.left > 0) drawArc(ink, start, sweep * w.left / 100f, false, inset, bounds, style = stroke)
            }
            if (other == null) arc(first, -90f, 360f) else {
                // Two 22-degree gaps. The top 40% and bottom 60% each fill left to right.
                arc(first, 206.8f, 126.4f)
                arc(other, 184.8f, -189.6f)
                if (other.left <= 15) drawCircle(otherInk, 2.5.dp.toPx(), Offset(center.x, size.height - inset.y))
            }
        }
        Text(first?.let { "${it.left}%" } ?: "—", color = leftInk(first?.left), fontSize = 11.sp,
            maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
    }
}

/** Only the reset label ticks. The reading itself stays fixed until the next visit. */
@Composable
internal fun ResetCountdown(window: PlanLimit, modifier: Modifier = Modifier) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reset = window.reset
    val now by produceState(Instant.now(), lifecycle, reset) {
        if (reset == null) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = Instant.now()
                val remaining = reset.toEpochMilli() - value.toEpochMilli()
                if (remaining <= 0) break
                delay((remaining - 1) % 60_000 + 1)
            }
        }
    }
    val left = window.countdown(now) ?: return
    Text(left, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun PlanDetails(plan: ChatPlan) {
    val meter = plan.meter ?: return
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = plan.expanded,
        enter = expandVertically(tween(290), expandFrom = Alignment.Top) + fadeIn(tween(190, 45)),
        exit = shrinkVertically(tween(230), shrinkTowards = Alignment.Top) + fadeOut(tween(130)),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            if (meter.windows.isEmpty()) Text("Limits unavailable", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            for (window in meter.windows) {
                val ink = tint(window.minutes, colors.onSurface.red > .6f)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(ink, CircleShape))
                        Text(window.name, Modifier.weight(1f).padding(start = 5.dp), style = MaterialTheme.typography.labelMedium)
                        Text("${window.left}% left", color = leftInk(window.left), style = MaterialTheme.typography.labelMedium)
                    }
                    Box(Modifier.padding(vertical = 5.dp).fillMaxWidth().height(4.dp).background(ink.copy(alpha = .25f), CircleShape)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(window.left / 100f).background(ink, CircleShape))
                    }
                    ResetCountdown(window)
                    val time = window.resetTime(Instant.now())
                    Text(if (time == null) "Reset unknown" else "Resets $time", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
