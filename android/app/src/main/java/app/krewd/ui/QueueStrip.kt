/**
 * The owner's messages waiting for the running turn, above the composer (not in the chat yet). They go to the agent
 * together when the turn ends. A tap opens one in the composer, in its place: Krewd keeps it from the agent meanwhile
 * ([EditHead] over the composer; KrewdViewModel.startEdit). The x takes one back, with Undo for a few seconds.
 */
package app.krewd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.R
import app.krewd.data.ImageRef
import app.krewd.data.PendingFile
import app.krewd.data.Refs
import app.krewd.data.UserItem
import io.github.zainbits.cohesion.GlassBackdrop
import io.github.zainbits.vitreous.GlassShape

/** A waiting message in one line: its text, or its first margin note when it has none. Pictures show beside it. */
internal fun queuedText(m: UserItem): String {
    val names = m.attachments.map { if (it.isImage) "" else it.name }
    fun plain(text: String) = Refs.plain(text, names, m.chats).replace(Regex("\\s+"), " ").replace(Regex(" ([,.!?;:])"), "$1").trim()
    val note = m.notes.firstOrNull()
    return plain(m.text).ifBlank { note?.let { plain(it.note).ifBlank { shownQuote(it.quote) } }.orEmpty() }
        .ifBlank { m.attachments.joinToString(", ") { it.name } }.ifBlank { m.tabs.joinToString(", ") { it.title.ifBlank { it.host } } }
}

/** A waiting message's text as an edit that changes nothing would send it. */
internal fun editText(m: UserItem): String {
    val files = m.attachments.mapIndexed { i, a -> PendingFile(i + 1L, a.name, a.size, uploadId = a.path) }
    return Refs.outgoing(Refs.incoming(m.text, files.map { it.localId }, m.chats, m.notes.map { it.note }).first, files, m.chats)
}

private fun count(n: Int, one: String) = "$n $one" + if (n == 1) "" else "s"

@Composable
internal fun QueueStrip(
    backdrop: GlassBackdrop,
    waiting: List<UserItem>,
    /** Edits on their way to the server, by message id: the row reads as edited already. */
    saving: Map<String, UserItem>,
    busy: Boolean,
    /** Where a message was just removed (its Undo shows there), or null. */
    removedAt: Int?,
    onEdit: (UserItem) -> Unit,
    onRemove: (UserItem, Int) -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    KrewdPanel(backdrop = backdrop, shape = GlassShape.rounded(30.dp), modifier = modifier, clipContent = false) {
        Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 10.dp)) {
            Row(Modifier.padding(start = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_schedule_24), contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                Text(
                    if (waiting.isEmpty()) "Nothing waits"
                    else (if (waiting.size == 1) "1 message waits" else "${waiting.size} messages wait") + if (waiting.any { it.parked }) " · sent when its card goes on" else if (busy) " · sent when this turn ends" else " · sending",
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp),
                )
            }
            Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                waiting.forEachIndexed { i, m ->
                    if (removedAt == i) RemovedRow(onUndo)
                    QueueRow(i + 1, m, saving[m.messageId]?.takeIf { m.state == "editing" }, onEdit = { onEdit(m) }, onRemove = { onRemove(m, i) })
                }
                if (removedAt != null && removedAt >= waiting.size) RemovedRow(onUndo)
            }
        }
    }
}

@Composable
private fun RemovedRow(onUndo: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().border(1.dp, colors.outlineVariant, RoundedCornerShape(16.dp)).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Message removed", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = onUndo) { Text("Undo") }
    }
}

@Composable
private fun QueueRow(number: Int, m: UserItem, saving: UserItem?, onEdit: () -> Unit, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shown = saving ?: m
    val open = saving == null && m.messageId != null && (m.state == "queued" || m.state == "editing")
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerHighest), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(shape).clickable(enabled = open, onClickLabel = "Edit", onClick = onEdit).heightIn(min = 48.dp)
                .padding(start = 11.dp, top = 8.dp, bottom = 8.dp, end = if (open) 0.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(21.dp).border(1.5.dp, colors.onSurfaceVariant, CircleShape), contentAlignment = Alignment.Center) {
                Text("$number", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = colors.onSurfaceVariant)
            }
            Column(Modifier.weight(1f)) {
                Text(queuedText(shown), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val photos = shown.attachments.count { it.isImage }
                val about = listOfNotNull(
                    count(shown.notes.size, "note").takeIf { shown.notes.isNotEmpty() },
                    count(photos, "photo").takeIf { photos > 0 },
                    count(shown.attachments.size - photos, "file").takeIf { shown.attachments.size > photos },
                    count(shown.chats.size, "chat").takeIf { shown.chats.isNotEmpty() },
                    count(shown.tabs.size, "tab").takeIf { shown.tabs.isNotEmpty() },
                ).joinToString(" · ")
                val now = when {
                    saving != null -> "Saving…"
                    m.state == "editing" -> "Held for you: tap to go on"
                    m.edited -> "Edited"
                    else -> null
                }
                if (now != null || about.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    now?.let { Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = colors.primary) }
                    if (about.isNotEmpty()) Text(about, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
            shown.attachments.firstOrNull { it.isImage && it.path.startsWith("/") }?.let {
                Thumbnail(ImageRef.Sent(it), Modifier.size(46.dp, 40.dp).clip(RoundedCornerShape(9.dp)).background(Color(0x22000000)))
            }
        }
        if (open) IconButton(onClick = onRemove) {
            Icon(painterResource(R.drawable.ic_close_24), contentDescription = "Remove", modifier = Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
    }
}

/** Over the composer's text while it edits a waiting message: which one, and Cancel. The turn may end meanwhile ([passed]). */
@Composable
internal fun EditHead(place: Int, of: Int, passed: Boolean, busy: Boolean, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.primary.copy(alpha = 0.14f)).padding(start = 14.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(painterResource(R.drawable.ic_edit_24), contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.primary)
        Column(Modifier.weight(1f)) {
            Text(
                if (passed) "Held for you" else if (of > 1) "Editing message $place of $of" else "Editing the waiting message",
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (!passed) "Your unsent text is kept" else if (busy) "The others went ahead" else "The agent finished its turn",
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onCancel) { Text(if (passed) "Send as it was" else "Cancel") }
    }
}
