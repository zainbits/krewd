package app.krewd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.Reminder
import app.krewd.data.UserItem
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * Reminders (the web app's Reminders.tsx), at the top of the Routines tab: a text and a time, fired once. Krewd
 * notifies at once with the text (a Needs you card); with Agent on, an agent in its own chat follows up, made useful
 * with the memory, the attached chats and the instructions (Krewd's default prefilled, editable). A pending reminder
 * opens its editor; a fired one opens its result (the agent's answer, its chat, Run agent).
 */

/** "Mon 7 Dec, 10:00 · no agent", or "Reminded Mon 7 Dec, 10:00 · late · agent answered". */
fun reminderState(r: Reminder): String {
    if (r.pending) return whenText(r.dueAt) + if (r.agent) "" else " · no agent"
    val agent = when (r.agentStatus) {
        "queued" -> "agent starting"
        "running" -> "agent working"
        "done" -> "agent answered"
        "error", "cancelled" -> "agent stopped"
        "expired" -> "agent not run (over 6 h late)"
        else -> null
    }
    return listOfNotNull("Reminded ${whenText(r.firedAt)}", "late".takeIf { r.late }, agent).joinToString(" · ")
}

/** The Reminders card of the Routines tab: New reminder and every reminder, pending ones first. */
@Composable
fun RemindersCard(state: UiState, viewModel: KrewdViewModel) {
    val online = state.connection is Connection.Online
    var editing by remember { mutableStateOf<String?>(null) }  // a reminder's id, or "" for a new one
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Reminders", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Once, at a time. Krewd reminds you, then an agent follows up with what you need.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val done = state.reminders.count { !it.pending && !it.agentBusy }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = { editing = "" }, enabled = online) {
                Icon(painterResource(R.drawable.ic_add_24), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("New reminder")
            }
            Spacer(Modifier.weight(1f))
            // Fired reminders are only history (their chats stay), so one tap forgets them all.
            if (done > 0) TextButton(onClick = { viewModel.clearDoneReminders() }, enabled = online) { Text("Clear $done done") }
        }
        state.reminders.forEach { r ->
            Surface(
                onClick = { editing = r.id },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_bell_24), contentDescription = null, modifier = Modifier.size(20.dp),
                        tint = if (r.pending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(r.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(reminderState(r), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (r.pending) Text(untilText(r.dueAt), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    val open = editing?.let { id -> if (id.isEmpty()) null else state.reminders.firstOrNull { it.id == id } }
    when {
        editing == "" -> ReminderEditor(state, viewModel, existing = null, onDismiss = { editing = null })
        open != null && open.pending -> ReminderEditor(state, viewModel, existing = open, onDismiss = { editing = null })
        open != null -> ReminderResult(open, viewModel, online, onDismiss = { editing = null })
        editing != null -> LaunchedEffect(editing) { editing = null }  // deleted meanwhile
    }
}

private val DATE = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
private val TIME = DateTimeFormatter.ofPattern("HH:mm")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ReminderEditor(state: UiState, viewModel: KrewdViewModel, existing: Reminder?, onDismiss: () -> Unit) {
    val zone = ZoneId.systemDefault()
    val start = remember {
        existing?.let { runCatching { OffsetDateTime.parse(it.dueAt).atZoneSameInstant(zone).toLocalDateTime() }.getOrNull() }
            ?: LocalDate.now(zone).plusDays(1).atTime(9, 0)
    }
    var text by remember { mutableStateOf(existing?.text ?: "") }
    var date by remember { mutableStateOf(start.toLocalDate()) }
    var time by remember { mutableStateOf(start.toLocalTime()) }
    var agent by remember { mutableStateOf(existing?.agent ?: true) }
    var instructions by remember { mutableStateOf(existing?.instructions ?: "") }
    var template by remember { mutableStateOf<String?>(null) }
    val chats = remember { mutableStateListOf<Reminder.ChatChip>().apply { addAll(existing?.chats.orEmpty()) } }
    var engineId by remember { mutableStateOf(existing?.engine ?: state.engines.firstOrNull()?.id) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    var pickChat by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val t = withContext(Dispatchers.IO) { viewModel.reminderTemplate() }
        template = t
        if (existing == null && instructions.isEmpty() && t != null) instructions = t
    }
    val due = LocalDateTime.of(date, time).atZone(zone)
    val future = due.toInstant().isAfter(Instant.now().minusSeconds(60))
    val valid = text.isNotBlank() && future && !saving

    val save = {
        if (valid) {
            saving = true
            val fields = JSONObject()
                .put("text", text.trim())
                .put("due_at", due.toOffsetDateTime().toString())
                .put("agent", agent)
                .put("instructions", instructions.trim())
                .put("chats", JSONArray(chats.map { it.id }))
            engineId?.let { fields.put("engine", it) }
            viewModel.saveReminder(existing?.id, fields, failed = { saving = false }, done = onDismiss)
        }
    }

    FullScreenPage(
        onDismiss = onDismiss,
        bar = {
            PageTopBar(
                icon = R.drawable.ic_close_24, iconLabel = "Cancel", onIcon = onDismiss,
                title = if (existing == null) "New reminder" else "Reminder",
                action = if (existing == null) "Set" else "Save", actionEnabled = valid, onAction = save,
            )
        },
    ) { contentPadding ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(contentPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = text, onValueChange = { text = it.take(2000) }, label = { Text("Remind me to") },
                placeholder = { Text("Call the landlord about the deposit") },
                minLines = 2, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate = true }, modifier = Modifier.weight(1f)) { Text(date.format(DATE)) }
                OutlinedButton(onClick = { pickTime = true }) { Text(time.format(TIME)) }
            }
            Text(
                if (future) untilText(due.toOffsetDateTime().toString()).replaceFirstChar { it.uppercase() } else "Pick a time in the future",
                style = MaterialTheme.typography.labelMedium,
                color = if (future) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Agent", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (agent) "When it fires, an agent follows up in its own chat and makes the reminder useful."
                        else "A plain reminder: only the notification.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = agent, onCheckedChange = { agent = it })
            }
            if (agent) {
                OutlinedTextField(
                    value = instructions, onValueChange = { instructions = it.take(8000) }, label = { Text("Instructions for the agent") },
                    minLines = 3, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                    supportingText = { Text("Krewd tells the agent it is a reminder, when and where you set it. Replace this with what it should do.") },
                )
                val t = template
                if (t != null && instructions != t) TextButton(onClick = { instructions = t }) { Text("Use the default instructions") }
                Text("Chats it can read", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    chats.forEach { c ->
                        InputChip(
                            selected = false, onClick = { chats.remove(c) }, label = { Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { Icon(painterResource(R.drawable.ic_close_24), contentDescription = "Remove", modifier = Modifier.size(16.dp)) },
                        )
                    }
                    if (chats.size < 10) {
                        androidx.compose.foundation.layout.Box {
                            TextButton(onClick = { pickChat = true }) {
                                Icon(painterResource(R.drawable.ic_add_24), contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Attach chat")
                            }
                            DropdownMenu(expanded = pickChat, onDismissRequest = { pickChat = false }) {
                                state.sessions.filter { s -> !s.manager && chats.none { it.id == s.id } }.take(30).forEach { s ->
                                    DropdownMenuItem(
                                        text = { Text(s.title.ifBlank { "Untitled" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        onClick = { pickChat = false; chats.add(Reminder.ChatChip(s.id, s.title.ifBlank { "Untitled" })) },
                                    )
                                }
                            }
                        }
                    }
                }
                Text("Who", style = MaterialTheme.typography.labelLarge)
                CrewPicker(crewMembers(state), engineId, onPick = { engineId = it })
            }
            if (existing != null) {
                TextButton(onClick = { viewModel.deleteReminder(existing.id); onDismiss() }) {
                    Icon(painterResource(R.drawable.ic_delete_24), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Delete reminder")
                }
            }
        }
    }

    if (pickDate) {
        val today = LocalDate.now(zone).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(picker) }
    }
    if (pickTime) {
        val picker = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = { TextButton(onClick = { time = LocalTime.of(picker.hour, picker.minute); pickTime = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Cancel") } },
            text = { TimePicker(picker) },
        )
    }
}

@Composable
private fun ReminderResult(r: Reminder, viewModel: KrewdViewModel, online: Boolean, onDismiss: () -> Unit) {
    FullScreenPage(
        onDismiss = onDismiss,
        bar = { PageTopBar(icon = R.drawable.ic_close_24, iconLabel = "Close", onIcon = onDismiss, title = "Reminder") },
    ) { contentPadding ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(contentPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard { SelectionContainer { Text(r.text, style = MaterialTheme.typography.bodyLarge) } }
            Text(reminderState(r), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (r.agentStatus == "expired") {
                Text(
                    "Krewd was not running at its time, so the agent did not start by itself. Run it now if you still want it.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary,
                )
            }
            r.summary?.let { SectionCard { Markdown(it) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                r.sessionId?.let { sid ->
                    FilledTonalButton(onClick = { onDismiss(); viewModel.openSession(sid) }) { Text("Open chat") }
                }
                FilledTonalButton(onClick = { viewModel.runReminderAgent(r.id) }, enabled = online && !r.agentBusy) {
                    Text(if (r.agentStatus == null) "Run agent" else "Run agent again")
                }
            }
            TextButton(onClick = { viewModel.deleteReminder(r.id); onDismiss() }) {
                Icon(painterResource(R.drawable.ic_delete_24), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Delete reminder")
            }
        }
    }
}

/** The message Krewd starts a reminder's agent with, in its chat: "Reminder: <text>", the whole prompt on a tap. */
@Composable
fun ReminderRunRow(item: UserItem) {
    val lines = item.text.lines()
    val start = lines.indexOfFirst { it.trim() == "Reminder:" }
    val what = if (start >= 0) lines.drop(start + 1).takeWhile { it.isNotBlank() }.joinToString(" ") else ""
    FoldedPrompt(item, R.drawable.ic_bell_24, "Reminder" + if (what.isNotEmpty()) ": $what" else "")
}

/** What Krewd itself says to a card's agent or the board's manager, in their chats: one line, the whole prompt on a tap. */
@Composable
fun BoardPromptRow(item: UserItem) = FoldedPrompt(item, R.drawable.ic_nav_board_24, item.routineTitle ?: "From the board")

/** What Krewd says to a chat whose wait is over: "Done waiting: the full render", the whole prompt on a tap. */
@Composable
fun WaitOverRow(item: UserItem) = FoldedPrompt(item, R.drawable.ic_ph_hourglass_24, item.routineTitle ?: "Done waiting")

@Composable
private fun FoldedPrompt(item: UserItem, icon: Int, title: String) {
    var open by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        onClick = { open = !open },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = if (open) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    when (item.state) {
                        "queued", "steering" -> "Queued"
                        "cancelled" -> "Not run"
                        else -> if (open) "Hide" else "Details"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                )
            }
            if (open) SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer) }
        }
    }
}
