package app.krewd.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.Project
import app.krewd.data.SessionInfo
import app.krewd.data.canHaveProject
import app.krewd.data.namedProject
import app.krewd.data.projectChoices
import app.krewd.data.projectOf
import io.github.zainbits.cohesion.GlassBackdrop

/**
 * Projects on Home (the web's `ui/Projects.tsx`): the rows of Pinned and the projects, which open to their chats, and
 * the sheets for holding a chat, its project, and renaming or deleting one. What goes where is in `data/Projects.kt`.
 */
sealed interface ProjectSheet {
    /** What holding a chat's row offers. */
    data class Chat(val id: String) : ProjectSheet
    data class DeleteChat(val id: String) : ProjectSheet
    data class Pick(val chat: String) : ProjectSheet
    data class New(val chat: String) : ProjectSheet
    data class Menu(val project: String) : ProjectSheet
    data class Rename(val project: String) : ProjectSheet
}

/** The one sheet open; drawn by [ProjectSheets] at the app's root, over whatever screen opened it. */
@Stable
class ProjectUi { var sheet by mutableStateOf<ProjectSheet?>(null) }

val LocalProjectUi = staticCompositionLocalOf { ProjectUi() }

private const val NAME_MAX = 60

/** The colour of a row or card on Home: it lights up for a moment when it is pointed out ([UiState.flashRow]). */
@Composable
internal fun rowColor(flash: Boolean, rest: Color = MaterialTheme.colorScheme.surfaceContainer): Color =
    animateColorAsState(if (flash) MaterialTheme.colorScheme.primaryContainer else rest, label = "flash").value

/** The row of Pinned or of a project: its name, what its chats do further up, how many it has, and an arrow. */
@Composable
internal fun FoldRow(
    @DrawableRes icon: Int, name: String, count: Int, working: Int, unread: Int, open: Boolean, flash: Boolean,
    shape: RoundedCornerShape, onToggle: () -> Unit, onHold: (() -> Unit)?, modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "arrow")
    HoldSurface(
        shape, rowColor(flash, if (open) colors.surfaceContainerHigh else colors.surfaceContainer), null, onClick = onToggle, onLongClick = onHold,
        holdLabel = "Rename or delete", modifier = modifier,
    ) {
        Row(
            Modifier.fillMaxWidth().semantics { stateDescription = if (open) "Open" else "Closed" }.heightIn(min = 54.dp).padding(start = 17.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = if (open) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (working > 0) Status("$working working")
            if (unread > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(8.dp).background(colors.primary, CircleShape))
                Status("$unread unread")
            }
            Text("$count", style = MaterialTheme.typography.labelLarge, color = colors.outline)
            Icon(painterResource(R.drawable.ic_ph_caret_down_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp).rotate(turn))
        }
    }
}

@Composable
private fun Status(text: String) = Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)

/** A line at the end of an open row: "Show 3 more", or where its other chats are. */
@Composable
internal fun FoldMore(text: String, shape: RoundedCornerShape, modifier: Modifier = Modifier, up: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = shape, color = colors.surfaceContainer, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (up) Icon(painterResource(R.drawable.ic_ph_caret_up_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(17.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, color = colors.primary)
        }
    }
}

/** The project of a chat that shows outside it (Working, Unread). */
@Composable
internal fun ProjectTag(project: Project, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.widthIn(max = 170.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(painterResource(R.drawable.ic_ph_folder_24), contentDescription = "Project", tint = colors.primary, modifier = Modifier.size(14.dp))
        Text(project.name, style = MaterialTheme.typography.labelMedium, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The open sheet or dialog of [ui], over the whole app. */
@Composable
internal fun ProjectSheets(state: UiState, viewModel: KrewdViewModel, ui: ProjectUi, backdrop: GlassBackdrop?) {
    val sheet = ui.sheet ?: return
    // A sheet closed by its own button may have opened the next one: only its own closing clears it.
    val close: () -> Unit = { if (ui.sheet == sheet) ui.sheet = null }
    fun chat(id: String): SessionInfo? = state.session(id) ?: state.archived?.firstOrNull { it.id == id }
    fun project(id: String): Project? = state.projects?.firstOrNull { it.id == id }
    val gone = when (sheet) {
        is ProjectSheet.Chat -> chat(sheet.id) == null
        is ProjectSheet.DeleteChat -> chat(sheet.id) == null
        is ProjectSheet.Pick -> chat(sheet.chat) == null
        is ProjectSheet.New -> chat(sheet.chat) == null
        is ProjectSheet.Menu -> project(sheet.project) == null
        is ProjectSheet.Rename -> project(sheet.project) == null
    }
    if (gone) { LaunchedEffect(sheet) { close() }; return }
    key(sheet) {
        when (sheet) {
            is ProjectSheet.Chat -> ChatSheet(state, viewModel, ui, chat(sheet.id)!!, backdrop, close)
            is ProjectSheet.DeleteChat -> DeleteChatDialog(chat(sheet.id)!!, onDismiss = close) { close(); viewModel.deleteSession(sheet.id) }
            is ProjectSheet.Pick -> PickSheet(state, viewModel, ui, chat(sheet.chat)!!, backdrop, close)
            is ProjectSheet.New -> {
                val chat = chat(sheet.chat)!!
                NameDialog("New project", "For “${chat.title}”", null, state.projects, "Create", close) { close(); viewModel.moveToNewProject(chat.id, it) }
            }
            is ProjectSheet.Menu -> {
                val project = project(sheet.project)!!
                RowsSheet(project.name, null, backdrop, close) { go ->
                    SheetRow(R.drawable.ic_edit_24, "Rename") { go { ui.sheet = ProjectSheet.Rename(project.id) } }
                    SheetRow(R.drawable.ic_delete_24, "Delete project", MaterialTheme.colorScheme.error, end = "its chats stay") { go { viewModel.deleteProject(project) } }
                }
            }
            is ProjectSheet.Rename -> {
                val project = project(sheet.project)!!
                NameDialog("Rename project", "Its name", project, state.projects, "Save", close) { close(); viewModel.renameProject(project, it) }
            }
        }
    }
}

/** A glass sheet of [SheetRow]s under a title. Its content gets `go`: closes the sheet, then does what was picked. */
@Composable
private fun RowsSheet(title: String, about: String?, backdrop: GlassBackdrop?, onClose: () -> Unit, rows: @Composable ((then: () -> Unit) -> Unit) -> Unit) {
    val sheet = rememberGlassSheetState()
    var then by remember { mutableStateOf<(() -> Unit)?>(null) }
    GlassSheet(backdrop, onDismiss = { onClose(); then?.invoke() }, state = sheet) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp).verticalScroll(rememberScrollState())) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp))
            about?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp)) }
            Box(Modifier.padding(top = 6.dp))
            rows { next -> if (then == null) { then = next; sheet.close() } }
        }
    }
}

/** Holding a chat on Home: everything its swipes do, and Archive. */
@Composable
private fun ChatSheet(state: UiState, viewModel: KrewdViewModel, ui: ProjectUi, chat: SessionInfo, backdrop: GlassBackdrop?, onClose: () -> Unit) {
    val project = projectOf(chat, state.projects)
    RowsSheet(chat.title, null, backdrop, onClose) { go ->
        if (canHaveProject(chat, state.projects)) {
            SheetRow(R.drawable.ic_ph_folder_24, if (project != null) "Move to another project" else "Add to a project", end = project?.name) { go { ui.sheet = ProjectSheet.Pick(chat.id) } }
        }
        SheetRow(if (chat.pinned) R.drawable.ic_unpin_24 else R.drawable.ic_pin_24, if (chat.pinned) "Unpin" else "Pin") { go { viewModel.setPinned(chat.id, !chat.pinned) } }
        if (chat.isBusy) {
            SheetRow(R.drawable.ic_stop_24, "Stop") { go { viewModel.stopSession(chat.id) } }
        } else {
            if (chat.unread) SheetRow(R.drawable.ic_mark_read_24, "Mark read") { go { viewModel.markRead(chat.id) } }
            else SheetRow(R.drawable.ic_mark_unread_24, "Mark unread") { go { viewModel.markUnread(chat.id) } }
            SheetRow(R.drawable.ic_close_24, "Archive") { go { viewModel.archive(chat.id) } }
            SheetRow(R.drawable.ic_delete_24, "Delete", MaterialTheme.colorScheme.error) { go { ui.sheet = ProjectSheet.DeleteChat(chat.id) } }
        }
    }
}

/** The projects to put a chat in, a new one, or none. */
@Composable
private fun PickSheet(state: UiState, viewModel: KrewdViewModel, ui: ProjectUi, chat: SessionInfo, backdrop: GlassBackdrop?, onClose: () -> Unit) {
    val now = projectOf(chat, state.projects)
    val choices = remember(state.sessions, state.projects) { projectChoices(state.sessions, state.projects) }
    RowsSheet(if (now != null) "Move to project" else "Add to project", chat.title, backdrop, onClose) { go ->
        choices.forEach { (project, count) ->
            val here = project.id == now?.id
            SheetRow(
                R.drawable.ic_ph_folder_24, project.name, if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                end = count.takeIf { it > 0 && !here }?.toString(), checked = here,
            ) { go { if (!here) viewModel.moveToProject(chat.id, project) } }
        }
        if (choices.isNotEmpty()) KrewdMenuDivider()
        SheetRow(R.drawable.ic_ph_plus_24, "New project") { go { ui.sheet = ProjectSheet.New(chat.id) } }
        if (now != null) SheetRow(R.drawable.ic_ph_folder_minus_24, "Take out of ${now.name}") { go { viewModel.moveToProject(chat.id, null) } }
    }
}

/** A project's name: a new one, or another one for [project]. */
@Composable
private fun NameDialog(title: String, label: String, project: Project?, projects: List<Project>?, save: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val was = project?.name.orEmpty()
    var value by remember { mutableStateOf(TextFieldValue(was, TextRange(0, was.length))) }
    val focus = remember { FocusRequester() }
    val name = value.text.trim()
    val known = if (name.isEmpty()) null else namedProject(name, projects?.filter { it.id != project?.id })
    // A new name that is already there moves the chat there; renaming cannot make two into one.
    val ok = name.isNotEmpty() && (project == null || (name != was && known == null))
    val done = { if (ok) onSave(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { v -> value = if (v.text.length <= NAME_MAX) v.copy(text = v.text.replace('\n', ' ')) else value },
                singleLine = true,
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingText = { Text(known?.let { "${it.name} is already a project." }.orEmpty()) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { done() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = done, enabled = ok) { Text(if (known != null && project == null) "Move there" else save) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Deleting a chat from Home, asked once; the delete itself can be undone for a moment. */
@Composable
internal fun DeleteChatDialog(chat: SessionInfo, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete this task?") },
        text = { Text("“${chat.title}” and its chat are deleted from the server. You can undo for 3 seconds.") },
        confirmButton = { TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
