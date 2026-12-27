package app.krewd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.KrewdViewModel
import app.krewd.NEW_DRAFT
import app.krewd.R
import app.krewd.SHARE_DRAFT
import app.krewd.UiState
import app.krewd.data.SessionInfo

/** Above this many chats the Share to sheet has a search field. */
private const val SHARE_SEARCH_FROM = 8

/**
 * Share to: what another app shared into Krewd ([app.krewd.ShareActivity]), and where it goes. New chat opens the
 * Ask Krewd sheet with it attached, after anything already waiting there (shares stack); a chat gets it in its
 * composer. Pinned chats come first, then the others with unread ones on top. Closing the sheet drops the share.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(state: UiState, viewModel: KrewdViewModel) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val files = state.draft(SHARE_DRAFT)
    var query by rememberSaveable { mutableStateOf("") }
    val all = state.sessions.filter { !it.archived && !it.manager }
    val needle = query.trim()
    val matching = if (needle.isEmpty()) all else all.filter { it.title.contains(needle, ignoreCase = true) }
    val order = compareByDescending<SessionInfo> { it.unread }.thenByDescending { it.updatedAt }
    val pinned = matching.filter { it.pinned }.sortedWith(order)
    val others = matching.filter { !it.pinned }.sortedWith(order)
    // What the new-task sheet already holds from earlier shares or typing; New chat adds to it.
    val waiting = state.draft(NEW_DRAFT).size
    val waitingText = state.newTaskText.isNotBlank()

    ModalBottomSheet(
        onDismissRequest = {
            viewModel.discardShare()
            viewModel.toast("Share cancelled")
        },
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            item(key = "head") {
                Column(Modifier.padding(start = 6.dp, bottom = 6.dp)) {
                    Text("Share to Krewd", style = MaterialTheme.typography.titleLarge)
                    Text(
                        sharedSummary(files.size, state.shareText.isNotBlank()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (files.isNotEmpty()) item(key = "files") {
                AttachmentTray(files, onRemove = { viewModel.removeAttachment(SHARE_DRAFT, it) }, modifier = Modifier.padding(vertical = 4.dp))
            }
            if (state.shareText.isNotBlank()) item(key = "text") {
                SharedText(state.shareText, onRemove = viewModel::clearShareText)
            }
            item(key = "new") {
                NewChatTarget(
                    note = when {
                        waiting > 0 -> "Adds to the new chat you started (${if (waiting == 1) "1 file" else "$waiting files"} there)"
                        waitingText -> "Adds to the new chat you started"
                        else -> "Opens Ask Krewd with this attached"
                    },
                    onClick = { viewModel.shareTo(null) },
                )
            }
            if (all.size > SHARE_SEARCH_FROM) item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(100) },
                    placeholder = { Text("Find a chat") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                )
            }
            if (pinned.isNotEmpty()) {
                item(key = "pinned-title") { SectionTitle("Pinned", pinned.size.toString()) }
                items(pinned, key = { "p-" + it.id }) { ShareTarget(it, state, viewModel) }
            }
            if (others.isNotEmpty()) {
                item(key = "chats-title") { SectionTitle("Chats", others.size.toString()) }
                items(others, key = { "c-" + it.id }) { ShareTarget(it, state, viewModel) }
            }
            if (needle.isNotEmpty() && matching.isEmpty()) item(key = "none") {
                Text(
                    "No chat called “$needle”",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, top = 16.dp),
                )
            }
        }
    }
}

private fun sharedSummary(files: Int, text: Boolean): String {
    val what = when (files) {
        0 -> null
        1 -> "1 file"
        else -> "$files files"
    }
    return listOfNotNull(what, "text".takeIf { text }).joinToString(" and ").ifEmpty { "Nothing left to share" } + ". Where should it go?"
}

@Composable
private fun ShareTarget(session: SessionInfo, state: UiState, viewModel: KrewdViewModel) {
    Box(Modifier.padding(vertical = 2.dp)) {
        TaskRow(
            session,
            lookFor(session.engine, state.engines),
            onClick = { viewModel.shareTo(session.id) },
            parentTitle = session.parentId?.let { state.session(it)?.title ?: session.parentTitle },
        )
    }
}

@Composable
private fun NewChatTarget(note: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_ph_plus_24), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text("New chat", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
            }
        }
    }
}

@Composable
private fun SharedText(text: String, onRemove: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 14.dp, top = 12.dp, bottom = 12.dp),
            )
            IconButton(onClick = onRemove) {
                Icon(painterResource(R.drawable.ic_close_24), contentDescription = "Leave out the text", modifier = Modifier.size(18.dp))
            }
        }
    }
}
