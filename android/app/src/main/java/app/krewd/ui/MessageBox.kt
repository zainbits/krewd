package app.krewd.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.data.EngineInfo
import app.krewd.data.LinkState
import app.krewd.data.LinkedSummary
import app.krewd.data.Refs

/*
 * The pieces a message box is made of, in a chat (ChatScreen's Composer) and for a new task (NewTaskSheet): its
 * header, the agent pill, and the bar it folds into. The web app has the same in web/src/ui/MessageBox.tsx.
 */

/** How much of the screen a chat's message box takes: as its text needs (up to 7 lines), all of it, or one bar. */
enum class BoxSize { Auto, Full, Mini }

/** Lines the box grows to by itself; after them its text scrolls. */
const val BOX_LINES = 7

/** From this many lines on the box has its header (the chat's title, full height, minimise). */
const val HEADER_LINES = 4

/** What the agent pill shows. [context]: how full the agent's context is (the ring), null when not known. */
data class PillLook(
    val look: KrewdLook,
    val face: FaceState,
    val main: String,
    val rest: String,
    val context: Float?,
    val description: String,
    val busy: Boolean = false,
)

/** The first of a [settingsSummary] and the rest of it, for the pill: "Opus 5.6" and "High · Auto". */
fun pillWords(engine: String, values: List<Pair<String, String>>): Pair<String, String> {
    val model = values.firstOrNull { it.first == "Model" }?.second
    val rest = values.filter { it.first == "Effort" || (it.first == "Approvals" && it.second == "Auto") }.map { it.second }
    return (model ?: engine) to rest.joinToString(" · ")
}

/** The agent with its settings (or what it does now), in the box's row: opens and closes the bottom panel. */
@Composable
fun AgentPill(pill: PillLook, open: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, faceOnly: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = colors.surfaceContainerHighest,
        contentColor = colors.onSurface,
        border = if (open) BorderStroke(2.dp, colors.primary) else null,
        modifier = modifier.height(44.dp).semantics {
            contentDescription = pill.description
            stateDescription = if (open) "Settings open" else "Settings closed"
        },
    ) {
        Row(
            Modifier.padding(start = 5.dp, end = if (faceOnly) 5.dp else 12.dp).clearAndSetSemantics { },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                pill.context?.let { f ->
                    CircularProgressIndicator(
                        progress = { f }, modifier = Modifier.size(34.dp), color = contextTone(f),
                        trackColor = colors.onSurface.copy(alpha = 0.14f), strokeWidth = 2.5.dp, gapSize = 0.dp, strokeCap = StrokeCap.Round,
                    )
                }
                CrewFace(pill.look, pill.face, 24.dp)
            }
            if (!faceOnly) Text(
                buildAnnotatedString {
                    append(pill.main)
                    if (pill.rest.isNotEmpty()) withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(" · " + pill.rest) }
                },
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).then(if (pill.busy) Modifier.shimmer(true) else Modifier),
            )
        }
    }
}

@Composable
fun contextTone(fraction: Float) = when {
    fraction >= 0.9f -> MaterialTheme.colorScheme.error
    fraction >= 0.7f -> LocalKrewdColors.current.needs
    else -> MaterialTheme.colorScheme.primary
}

/**
 * The top of a grown box: a handle, [title] and its buttons ([actions]). Dragging it up or down calls [onUp] and
 * [onDown], once the finger is let go far or fast enough.
 */
@Composable
fun BoxHeader(title: String, onUp: (() -> Unit)?, onDown: () -> Unit, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var moved by remember { mutableFloatStateOf(0f) }
    Row(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { moved += it },
                onDragStarted = { moved = 0f },
                onDragStopped = { velocity ->
                    val far = with(density) { DRAG_DISTANCE.toPx() }
                    val fast = with(density) { DRAG_SPEED.toPx() }
                    when {
                        moved < -far || (moved < 0 && velocity < -fast) -> onUp?.invoke()
                        moved > far || (moved > 0 && velocity > fast) -> onDown()
                    }
                },
            )
            .drawBehind {
                val w = 36.dp.toPx()
                val h = 4.dp.toPx()
                drawRoundRect(
                    colors.onSurface.copy(alpha = 0.35f), topLeft = androidx.compose.ui.geometry.Offset((size.width - w) / 2, 5.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(w, h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2),
                )
            }
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        actions()
    }
}

private val DRAG_DISTANCE = 24.dp
private val DRAG_SPEED = 600.dp

@Composable
fun HeaderButton(icon: Int, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(44.dp)) {
        Icon(
            painterResource(icon), contentDescription = description, modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f),
        )
    }
}

/** The message box folded away to read the chat: what waits in it, and a tap to go back to where the caret was. */
@Composable
fun MiniBar(text: String, extras: List<String>, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (about, last) = remember(text, extras) { miniWords(text, extras) }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clip(RoundedCornerShape(30.dp))
            .clickable(onClickLabel = "Go on writing", onClick = onOpen)
            .padding(start = 18.dp, end = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(painterResource(R.drawable.ic_edit_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(about, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (last.isNotEmpty()) Text(last, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(painterResource(R.drawable.ic_ph_caret_up_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

/** "Your message · 126 words · 2 files", and how the text ends. */
internal fun miniWords(text: String, extras: List<String>): Pair<String, String> {
    val words = Refs.words(text).split(Regex("\\s+")).filter { it.isNotEmpty() }
    val count = when (words.size) { 0 -> null; 1 -> "1 word"; else -> "${words.size} words" }
    val end = words.takeLast(MINI_WORDS).joinToString(" ")
    return (listOfNotNull("Your message", count) + extras).joinToString(" · ") to (if (words.size > MINI_WORDS) "… $end" else end)
}

private const val MINI_WORDS = 9

/** The linked chats that do something now, over the message box (or, [quiet], as words in its header). */
@Composable
fun LinkedPill(linked: LinkedSummary, engines: List<EngineInfo>, onClick: () -> Unit, modifier: Modifier = Modifier, quiet: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val ink = if (linked.state == LinkState.NeedsYou) LocalKrewdColors.current.needs else colors.primary
    val say = Modifier.semantics(mergeDescendants = true) { contentDescription = "${linked.title}, ${linked.status}" }
    val faces: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy((-7).dp)) {
            linked.chats.take(if (quiet) 1 else 3).forEach { CrewFace(lookFor(it.session.engine, engines), faceOf(it.session, null), 22.dp, animate = false) }
        }
    }
    if (quiet) {
        Row(
            modifier.then(say).clip(CircleShape).clickable(onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            faces()
            Text(linked.status, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1)
        }
        return
    }
    KrewdPill(onClick = onClick, height = 36.dp, modifier = modifier.then(say)) {
        Row(
            Modifier.padding(start = 7.dp, end = 13.dp).clearAndSetSemantics { },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            faces()
            Text(linked.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).widthIn(max = 220.dp))
            Text("· ${linked.status}", style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
        }
    }
}
