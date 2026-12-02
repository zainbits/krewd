package app.krewd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.SessionInfo
import app.krewd.data.formatBytes

/**
 * Settings > Chats & storage: one page for keeping chats tidy. Storage (what each chat takes, free what no chat needs,
 * trim or delete big chats), Archived (chats out of the lists but kept whole: Unarchive or Delete, or all of them at
 * once) and Delete old chats (by how long they were not used). The Krewd tab's "Archived" link opens it too.
 */
@Composable
fun ChatsStorageScreen(state: UiState, viewModel: KrewdViewModel, padding: PaddingValues) {
    BackHandler { viewModel.closeSettingsPage() }
    LaunchedEffect(Unit) { viewModel.refreshArchived() }
    val storage = rememberStorageState(viewModel)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { viewModel.closeSettingsPage() }) {
                Icon(painterResource(R.drawable.ic_chevron_left_24), contentDescription = "Back to Settings")
            }
            Text("Chats & storage", style = MaterialTheme.typography.headlineSmall)
        }
        StorageSection(viewModel, storage)
        HorizontalDivider()
        ArchivedSection(state, viewModel, storage)
        HorizontalDivider()
        DeleteOldChatsSection(viewModel, onDeleted = { storage.load() })
    }
}

private fun chatCount(n: Int) = if (n == 1) "1 chat" else "$n chats"

/** Archived chats: out of the lists, everything kept. Unarchive brings one back; Delete removes it for good. */
@Composable
private fun ArchivedSection(state: UiState, viewModel: KrewdViewModel, storage: StorageState) {
    val list = state.archived
    // What each archived chat takes (from the page's storage report; null until it is measured).
    val sizes = storage.bytesById.takeIf { storage.report != null }
    fun bytesOf(chats: List<SessionInfo>): Long? = sizes?.let { m -> chats.sumOf { m[it.id] ?: 0L } }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<List<SessionInfo>?>(null) }

    confirm?.let { chats ->
        val one = chats.singleOrNull()
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (one != null) "Delete “${one.title}”?" else "Delete all ${chatCount(chats.size)} archived?") },
            text = {
                val frees = bytesOf(chats)?.let { "Frees ${formatBytes(it)}. " }.orEmpty()
                Text(
                    frees + if (one != null) "Its history, attachments, images and the agent's record of it go for good. This cannot be undone."
                    else "Their history, attachments, images and the agent's record of them go for good. Working chats stay. This cannot be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    busy = one?.id ?: "all"
                    note = null
                    viewModel.deleteArchived(chats.map { it.id }) { deleted, problem ->
                        busy = null
                        if (deleted != null) {
                            val left = chats.size - deleted.size
                            val freed = sizes?.let { m -> deleted.sumOf { m[it] ?: 0L } }?.let { ", ${formatBytes(it)} freed" }.orEmpty()
                            note = "Deleted ${chatCount(deleted.size)}$freed" + if (left > 0) ". ${chatCount(left)} working or unarchived meanwhile stayed." else "."
                            error = null
                        } else error = problem
                        viewModel.refreshArchived()
                        storage.load()
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (list.isNullOrEmpty()) "Archived" else "Archived (${list.size})", style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f))
            if (!list.isNullOrEmpty()) bytesOf(list)?.let { Text(formatBytes(it), style = MaterialTheme.typography.titleMedium) }
            if (busy != null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        Text(
            "Archived chats are out of your lists but keep everything: history, files and the agent's session. Unarchive brings one back; Delete removes it for good.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        note?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
        when {
            list == null -> Text("Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            list.isEmpty() -> Text("No archived chats", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                list.forEach { chat ->
                    SectionCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(chat.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f))
                            Text(
                                listOfNotNull(state.engine(chat.engine)?.name, shortAge(chat.updatedAt), sizes?.get(chat.id)?.let(::formatBytes)).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    busy = chat.id
                                    note = null
                                    viewModel.unarchive(chat.id) { problem ->
                                        busy = null
                                        if (problem == null) note = "“${chat.title}” is back in your chats" else error = problem
                                        storage.load()
                                    }
                                },
                                enabled = busy == null,
                                modifier = Modifier.weight(1f),
                            ) { Text("Unarchive") }
                            OutlinedButton(
                                onClick = { note = null; confirm = listOf(chat) },
                                enabled = busy == null,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) { Text("Delete") }
                        }
                    }
                }
                if (list.size > 1) {
                    Button(
                        onClick = { note = null; confirm = list },
                        enabled = busy == null,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Text(
                            if (busy == "all") "Deleting…"
                            else "Delete all ${list.size} archived" + (bytesOf(list)?.let { " · frees ${formatBytes(it)}" } ?: if (storage.measuring) " · measuring…" else ""),
                        )
                    }
                }
            }
        }
    }
}
