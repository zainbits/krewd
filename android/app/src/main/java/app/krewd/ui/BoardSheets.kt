package app.krewd.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.CARD_DRAFT
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.UiState
import app.krewd.cardEditDraft
import app.krewd.data.Board
import app.krewd.data.BoardCard
import app.krewd.data.ConfigOption
import app.krewd.data.Refs
import app.krewd.data.Stage
import app.krewd.data.StartAnswer
import app.krewd.data.StopItem
import app.krewd.data.StopList
import app.krewd.data.minutesWords
import app.krewd.data.sizeWords
import io.github.zainbits.cohesion.GlassBackdrop
import kotlinx.coroutines.delay
import org.json.JSONObject

/** The board's open sheet. Drawn by whichever screen is in front (the board, a card's page, a card's chat), over it. */
@Composable
fun BoardSheets(state: UiState, viewModel: KrewdViewModel, ui: BoardUi, backdrop: GlassBackdrop?) {
    val board = state.board
    val sheet = ui.sheet ?: return
    if (board == null) { ui.sheet = null; return }
    // A sheet closed by its own button may have opened the next one: only its own closing clears it.
    val close: () -> Unit = { if (ui.sheet == sheet) ui.sheet = null }
    androidx.compose.runtime.key(sheet) {
        when (sheet) {
            BoardSheet.NewCard -> IdeaSheet(state, viewModel, null, backdrop, close)
            is BoardSheet.EditIdea -> state.card(sheet.cardId)?.let { IdeaSheet(state, viewModel, it, backdrop, close) } ?: close()
            BoardSheet.Manager -> ManagerSheet(state, board, viewModel, ui, backdrop, close)
            BoardSheet.Agent -> BoardAgentSheet(state, board, viewModel, backdrop, close)
            is BoardSheet.Switch -> SwitchSheet(state, board, sheet.engine, viewModel, backdrop, close)
            is BoardSheet.Check -> StartCheckSheet(sheet.answer, viewModel, ui, backdrop, close)
            is BoardSheet.Stops -> state.card(sheet.cardId)?.let { StopsSheet(state, it, viewModel, ui, backdrop, close) } ?: close()
        }
    }
}

/** The body of a board sheet: scrolls when the screen is too low for it. */
@Composable
private fun SheetBody(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().animateContentSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}

/** A solid tile on a sheet: words, and a value or control at its end. */
@Composable
private fun Tile(
    title: String, sub: String? = null, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, enabled: Boolean = true,
    end: @Composable (() -> Unit)? = null, below: @Composable (ColumnScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val body: @Composable () -> Unit = {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
                end?.invoke()
            }
            below?.invoke(this)
        }
    }
    val shape = RoundedCornerShape(18.dp)
    if (onClick == null) Surface(shape = shape, color = colors.surfaceContainerHighest, modifier = modifier.fillMaxWidth()) { body() }
    else Surface(onClick = onClick, enabled = enabled, shape = shape, color = colors.surfaceContainerHighest, modifier = modifier.fillMaxWidth()) { body() }
}

/** A big choice: what it does in a word, and what follows from it under it. */
@Composable
private fun Choice(title: String, sub: String?, main: Boolean, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, enabled = enabled && !busy, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth(),
        color = if (main) colors.primary else colors.surfaceContainerHighest, contentColor = if (main) colors.onPrimary else colors.onSurface,
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.75f))
            }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
        }
    }
}

@Composable
private fun SheetTitle(title: String, sub: String? = null) {
    Column(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(alpha = 0.75f), modifier = Modifier.padding(top = 2.dp))
    }
}

/** The manager says something: its face, and the words. */
@Composable
private fun ManagerSays(text: String, strong: String? = null, thinking: Boolean = false) {
    Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CrewFace(ManagerLook, if (thinking) FaceState.Thinking else FaceState.Idle, 28.dp, description = "The manager")
        Column(Modifier.weight(1f)) {
            if (strong != null) Text(strong, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = if (strong != null) LocalContentColor.current.copy(alpha = 0.8f) else Color.Unspecified)
        }
    }
}

/**
 * Dropping an idea: a few words, a photo or a whole prompt, into Backlog or straight to Assigned. With [card] it
 * changes that card's idea instead. The text and files stay in the draft until the server has them.
 */
@Composable
private fun IdeaSheet(state: UiState, viewModel: KrewdViewModel, card: BoardCard?, backdrop: GlassBackdrop?, onDismiss: () -> Unit) {
    val sheet = rememberGlassSheetState()
    val colors = MaterialTheme.colorScheme
    val quiet = colors.onSurfaceVariant
    val draftKey = card?.let { cardEditDraft(it.id) } ?: CARD_DRAFT
    val online = state.connection is Connection.Online
    var field by remember { mutableStateOf(viewModel.messageDraft(draftKey).let { TextFieldValue(it, TextRange(it.length)) }) }
    var project by rememberSaveable { mutableStateOf<String?>(null) }
    var urgent by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf<String?>(null) }
    var projects by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var addOpen by remember { mutableStateOf(false) }
    fun edit(next: TextFieldValue) {
        if (next.text != field.text) {
            // A file taken out of the text (Backspace over its chip) leaves the card too.
            val kept = Refs.draftRefs(next.text).mapTo(HashSet()) { it.key }
            Refs.draftRefs(field.text).filter { it.key !in kept }.forEach { ref -> ref.key.removePrefix("L").toLongOrNull()?.let { viewModel.removeAttachment(draftKey, it) } }
            viewModel.setMessageDraft(draftKey, next.text)
        }
        field = next
    }
    val files = state.draft(draftKey)
    LaunchedEffect(files.map { it.localId }) {
        val placed = Refs.draftRefs(field.text).mapTo(HashSet()) { it.key }
        val missing = files.filter { "L${it.localId}" !in placed }.map { Refs.fileToken(it.localId) }
        if (missing.isEmpty()) return@LaunchedEffect
        val (text, caret) = Refs.insert(field.text, field.selection.end, missing)
        edit(TextFieldValue(text, TextRange(caret)))
    }
    val pickFiles = rememberFilePicker { viewModel.attach(draftKey, it) }
    val camera = rememberCamera { viewModel.attach(draftKey, listOf(it)) }
    val uploading = files.any { it.uploading }
    val canSave = online && saving == null && !uploading && files.none { it.error != null } && (Refs.words(field.text).isNotBlank() || files.isNotEmpty())
    val add: (Boolean) -> Unit = { assign ->
        saving = if (assign) "assign" else "backlog"
        viewModel.addCard(field.text.trim(), project, urgent, assign) { saved ->
            saving = null
            if (saved != null) sheet.close()
        }
    }
    GlassSheet(backdrop = backdrop, onDismiss = onDismiss, state = sheet) {
        Column(Modifier.fillMaxWidth().animateContentSize(alignment = Alignment.BottomStart).padding(horizontal = 14.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (card == null) "New card" else "Your idea", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                HeaderButton(R.drawable.ic_close_24, "Close", onClick = sheet::close)
            }
            if (!online) Text("Not connected. What you write stays here until Krewd is back.", style = MaterialTheme.typography.bodySmall, color = colors.error, modifier = Modifier.padding(horizontal = 6.dp))
            val looks = rememberFileLooks(files)
            Box(
                Modifier.weight(1f, fill = false).padding(top = 6.dp).fillMaxWidth().background(colors.surfaceContainerHighest, RoundedCornerShape(22.dp))
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            ) {
                RefField(
                    value = field, onValueChange = ::edit,
                    looks = { _, key -> looks.of(key) }, looksKey = looks.key,
                    hint = "A few words, or the whole prompt",
                    textColor = colors.onSurface, hintColor = quiet, ink = colors.primary,
                    colors = RefColors(
                        chip = colors.surfaceContainer.toArgb(), text = colors.onSurface.toArgb(),
                        muted = quiet.toArgb(), failed = colors.errorContainer.toArgb(), onFailed = colors.onErrorContainer.toArgb(),
                    ),
                    commandRanges = emptyList(), maxLines = null, files = files, textSizeSp = 17f, lineHeightSp = 25f, minLines = 3,
                    autoFocus = true, modifier = Modifier.fillMaxWidth(),
                )
            }
            if (card == null) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    Toggle((project ?: "Project") + " ▾", project != null) { projects = true }
                    KrewdMenu(projects, onDismiss = { projects = false }, backdrop = backdrop, width = 232.dp) {
                        ProjectChoices(state.projectNames, project, none = "From its words", onPick = { projects = false; project = it }, onNew = { projects = false; naming = true })
                    }
                }
                Toggle("Urgent", urgent) { urgent = !urgent }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    FilledTonalIconButton(
                        onClick = { addOpen = true }, enabled = online, modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = colors.surfaceContainerHighest, contentColor = colors.onSurface),
                    ) { Icon(painterResource(R.drawable.ic_ph_plus_24), contentDescription = "Add a photo or files") }
                    KrewdMenu(addOpen, onDismiss = { addOpen = false }, backdrop = backdrop, width = 208.dp) {
                        AddOptions(onCamera = { addOpen = false; camera() }, onFiles = { addOpen = false; pickFiles() })
                    }
                }
                Box(Modifier.weight(1f)) { if (uploading) Text("Uploading…", style = MaterialTheme.typography.labelMedium, color = quiet, modifier = Modifier.align(Alignment.CenterEnd)) }
                if (card != null) SheetButton("Save", main = true, enabled = canSave, busy = saving != null) {
                    saving = "save"
                    viewModel.saveCardEdit(card.id, field.text.trim()) { ok -> saving = null; if (ok) sheet.close() }
                } else {
                    SheetButton("Assign", main = false, enabled = canSave, busy = saving == "assign") { add(true) }
                    SheetButton("Backlog", main = true, enabled = canSave, busy = saving == "backlog") { add(false) }
                }
            }
        }
    }
    if (naming) TextDialog("New project", "Its name", "", onDismiss = { naming = false }) { naming = false; project = it }
}

/** The projects used so far, none, and a new one. */
@Composable
internal fun ProjectChoices(known: List<String>, picked: String?, none: String, onPick: (String?) -> Unit, onNew: () -> Unit) {
    KrewdMenuItem(none, checked = picked == null) { onPick(null) }
    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
        (listOfNotNull(picked?.takeIf { it !in known }) + known).forEach { p -> KrewdMenuItem(p, checked = p == picked) { onPick(p) } }
    }
    KrewdMenuDivider()
    KrewdMenuItem("New project…", checked = false, onClick = onNew)
}

@Composable
internal fun TextDialog(title: String, label: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(text, onValueChange = { text = it }, label = { Text(label) }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Toggle(text: String, on: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = RoundedCornerShape(14.dp), color = if (on) colors.secondaryContainer else colors.surfaceContainerHighest,
        contentColor = if (on) colors.onSecondaryContainer else colors.onSurface, border = if (on) BorderStroke(1.5.dp, colors.primary) else null,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) }
}

@Composable
internal fun SheetButton(text: String, main: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        colors = if (main) ButtonDefaults.buttonColors(disabledContainerColor = colors.surfaceContainerHighest)
        else ButtonDefaults.buttonColors(containerColor = colors.surfaceContainerHighest, contentColor = colors.onSurface, disabledContainerColor = colors.surfaceContainerHighest),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
        else Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The manager: how full its context is, its agent, when it wakes, its chat, and a sweep. */
@Composable
private fun ManagerSheet(state: UiState, board: Board, viewModel: KrewdViewModel, ui: BoardUi, backdrop: GlassBackdrop?, onDismiss: () -> Unit) {
    val sheet = rememberGlassSheetState()
    val colors = MaterialTheme.colorScheme
    val online = state.connection is Connection.Online
    var limit by remember { mutableStateOf(false) }
    var fresh by remember { mutableStateOf(false) }
    GlassSheet(backdrop = backdrop, onDismiss = onDismiss, state = sheet) {
        SheetBody {
            Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ManagerFace(board, 48.dp)
                Column(Modifier.weight(1f)) {
                    Text("Manager", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                    Text(managerStatus(board), style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(alpha = 0.75f))
                }
            }
            val used = board.used ?: 0
            Tile("Context", if (board.sessionId == null || board.used == null) "Empty: it has not worked yet" else "${kilo(used)} of ${kilo(board.size ?: board.limit)} · compacts by itself near the limit") {
                ProgressLine(board.context ?: 0f, Modifier.padding(top = 10.dp), color = contextTone(board.context ?: 0f).takeIf { (board.context ?: 0f) >= 0.7f } ?: colors.primary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val can = online && board.sessionId != null
                Tile("Compact now", "Keeps a summary", Modifier.weight(1f), enabled = can && board.used != null, onClick = viewModel::compactManager)
                Tile("Start fresh", "Keeps only the board", Modifier.weight(1f), enabled = can, onClick = { fresh = true })
            }
            Tile(
                "Context limit", if (board.limitSupported) "Only for the manager" else "${board.engineName} sets its own", enabled = online && board.limitSupported,
                onClick = { limit = true }, end = { if (board.limitSupported) Text(kilo(board.limit), style = MaterialTheme.typography.titleSmall, color = colors.primary) },
            )
            Tile("Agent for the whole board", "The manager and every card") {
                val engines = state.engines
                Column(Modifier.padding(top = 10.dp)) {
                    if (engines.size > 1) CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                        PanelSegments(engines.map { it.name }, engines.indexOfFirst { it.id == board.engine }, onPick = { ui.sheet = BoardSheet.Switch(engines[it].id) }, enabled = online, quiet = true)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(boardAgentWords(state, board, board.engine), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { ui.sheet = BoardSheet.Agent }, enabled = online) { Text("Change") }
                    }
                }
            }
            Tile(
                "Wakes by itself", (if (board.wakes) "When a card finishes or fails" else "Off: the order of the last sweep is followed") + " · ${board.wakesToday} today",
                enabled = online, onClick = { viewModel.boardSettings(JSONObject().put("wakes", !board.wakes)) },
                end = { Switch(checked = board.wakes, onCheckedChange = null, enabled = online) },
            )
            Tile(
                "Its chat", "Why it chose this order, or tell it yours", enabled = board.sessionId != null,
                onClick = { sheet.close(); board.sessionId?.let(viewModel::openSession) },
                end = { Text("Open", style = MaterialTheme.typography.titleSmall, color = if (board.sessionId != null) colors.primary else colors.outline) },
            )
            SheetButton(if (board.sweeping) "Sweeping…" else "Sweep the board", main = true, Modifier.fillMaxWidth(), enabled = online && !board.sweeping) { viewModel.sweepBoard(); sheet.close() }
        }
    }
    if (limit) LimitDialog(board, onDismiss = { limit = false }) { limit = false; viewModel.boardSettings(JSONObject().put("context_limit", it ?: JSONObject.NULL)) }
    if (fresh) AlertDialog(
        onDismissRequest = { fresh = false },
        title = { Text("Start the manager fresh?") },
        text = { Text("It forgets its own chat and knows only the board: the cards, their plans, your order and what was finished.") },
        confirmButton = { TextButton(onClick = { fresh = false; viewModel.freshManager() }) { Text("Start fresh") } },
        dismissButton = { TextButton(onClick = { fresh = false }) { Text("Cancel") } },
    )
}

/** "Asleep · swept at 14:10". */
private fun managerStatus(board: Board): String {
    val now = if (board.failed) "Stopped" else if (board.sweeping) "Sweeping the board" else if (board.working) "Working" else "Asleep"
    val at = board.sweptAt?.let { runCatching { java.time.OffsetDateTime.parse(it).atZoneSameInstant(java.time.ZoneId.systemDefault()) }.getOrNull() } ?: return "$now · not swept yet"
    val day = if (at.toLocalDate() == java.time.LocalDate.now()) "" else " on " + at.format(java.time.format.DateTimeFormatter.ofPattern("d MMM"))
    return "$now · swept at ${at.format(java.time.format.DateTimeFormatter.ofPattern("H:mm"))}$day"
}

private fun kilo(tokens: Long): String = if (tokens >= 1_000_000 && tokens % 100_000 == 0L) "${(tokens / 100_000) / 10.0}M".replace(".0M", "M") else "${(tokens + 500) / 1000}k"

/** "Opus 5.6 · High", the board's settings on an agent. */
private fun boardAgentWords(state: UiState, board: Board, engineId: String): String {
    val engine = state.engine(engineId) ?: return engineId
    val picks = board.picks[engineId]
    val options = ConfigOption.ordered(engine.config)
    if (options.isEmpty()) return engine.name
    return settingsSummary(options, { boardPick(it, picks?.config) }, picks?.autoApprove == true)
        .joinToString(" · ") { (label, value) -> if (label == "Approvals" && value == "Auto") "Auto-approve" else value }
}

private fun boardPick(option: ConfigOption, picks: Map<String, String>?): String? =
    picks?.get(option.id)?.takeIf { v -> option.choices.any { it.value == v } } ?: option.current

@Composable
private fun LimitDialog(board: Board, onDismiss: () -> Unit, onSave: (Long?) -> Unit) {
    var text by rememberSaveable { mutableStateOf((board.limit / 1000).toString()) }
    val value = text.toLongOrNull()?.times(1000)
    val ok = value != null && value in board.limitMin..board.limitMax
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("The manager's context limit") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Near this it compacts by itself. Your other chats keep their own limit.")
                OutlinedTextField(
                    text, onValueChange = { text = it.filter(Char::isDigit).take(5) }, singleLine = true, isError = !ok, suffix = { Text("k") },
                    supportingText = { Text("${kilo(board.limitMin)} to ${kilo(board.limitMax)}") },
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(value) }, enabled = ok) { Text("Save") } },
        dismissButton = {
            Row {
                if (board.limit != board.limitDefault) TextButton(onClick = { onSave(null) }) { Text("Default (${kilo(board.limitDefault)})") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

/** The one model and effort of the board on its agent; each agent keeps its own. */
@Composable
private fun BoardAgentSheet(state: UiState, board: Board, viewModel: KrewdViewModel, backdrop: GlassBackdrop?, onDismiss: () -> Unit) {
    val sheet = rememberGlassSheetState()
    val engine = state.engine(board.engine)
    val picks = board.picks[board.engine]
    val online = state.connection is Connection.Online
    GlassSheet(backdrop = backdrop, onDismiss = onDismiss, state = sheet) {
        SheetBody {
            SheetTitle("${board.engineName} on the board", "For the manager and every card. A card that already has its chat keeps what you picked there.")
            Column {
                if (engine?.config.isNullOrEmpty()) Text("${board.engineName} has not listed its settings yet.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(6.dp))
                AgentOptions(
                    options = engine?.config.orEmpty(), selected = { boardPick(it, picks?.config) }, enabled = online,
                    onPick = { option, value -> viewModel.boardSettings(JSONObject().put("config", JSONObject().put(option.id, value))) },
                    autoApprove = picks?.autoApprove == true, onAutoApprove = { viewModel.boardSettings(JSONObject().put("auto_approve", it)) },
                )
            }
        }
    }
}

/** Moving the whole board to another agent, by hand only. */
@Composable
private fun SwitchSheet(state: UiState, board: Board, target: String, viewModel: KrewdViewModel, backdrop: GlassBackdrop?, onDismiss: () -> Unit) {
    val sheet = rememberGlassSheetState()
    val to = state.engine(target)?.name ?: target
    var busy by remember { mutableStateOf<String?>(null) }
    fun count(stage: Stage) = state.cards.count { it.stage == stage }
    val running = count(Stage.Progress)
    val go: (String) -> Unit = { how ->
        busy = how
        viewModel.switchBoard(target, how) { busy = null; sheet.close() }
    }
    GlassSheet(backdrop = backdrop, onDismiss = onDismiss, state = sheet) {
        SheetBody {
            SheetTitle("Switch the board to $to?", boardAgentWords(state, board, target))
            state.engine(target)?.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 6.dp)) }
            Tile("In progress", if (running == 0) "Nothing runs now" else "Each goes on in its own chat", end = { Text("$running", style = MaterialTheme.typography.titleSmall) })
            Tile("Paused and Review", "Go on with $to when you continue them", end = { Text("${count(Stage.Paused) + count(Stage.Review)}", style = MaterialTheme.typography.titleSmall) })
            Tile("Assigned", "Start with $to", end = { Text("${count(Stage.Assigned)}", style = MaterialTheme.typography.titleSmall) })
            Tile("Manager", "Starts fresh and reads the board")
            Text(
                "Same cards, same chats. $to reads each chat's history from Bottle, so ${board.engineName} does not have to be working.",
                style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(alpha = 0.8f), modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            )
            Choice("Switch everything", null, main = true, enabled = busy == null, busy = busy == "switch") { go("switch") }
            if (running > 0) Choice(if (running == 1) "Let the running card finish first" else "Let the $running running cards finish first", "The rest switches now", main = false, enabled = busy == null, busy = busy == "finish") { go("finish") }
            TextButton(onClick = sheet::close, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
        }
    }
}

/** A card that does not fit now: wait in line, pick what stops, or leave it. */
@Composable
private fun StartCheckSheet(answer: StartAnswer, viewModel: KrewdViewModel, ui: BoardUi, backdrop: GlassBackdrop?, onDismiss: () -> Unit) {
    val sheet = rememberGlassSheetState()
    val card = answer.card
    val check = answer.check ?: return onDismiss()
    var busy by remember { mutableStateOf<String?>(null) }
    val go: (String) -> Unit = { how -> busy = how; ui.start(viewModel, card.id, how) { ok -> busy = null; if (ok) sheet.close() } }
    GlassSheet(backdrop = backdrop, onDismiss = onDismiss, state = sheet) {
        SheetBody {
            SheetTitle(card.title, "You moved this to In progress")
            val time = check.minutes?.let { minutesWords(it) }
            ManagerSays(check.text, strong = if (time != null) "Better to wait about $time." else if (check.canWait) "Better to wait." else "It does not fit now.")
            if (check.canWait) Choice(
                "Wait, start it for me",
                listOfNotNull("Goes first in line" + (check.aheadOf?.let { ", ahead of “$it”" } ?: ""), time?.let { "in ~$it" }).joinToString(", "),
                main = true, enabled = busy == null, busy = busy == "wait",
            ) { go("wait") }
            Choice("Start now…", "You pick what stops first", main = !check.canWait, enabled = busy == null) { ui.sheet = BoardSheet.Stops(card.id) }
            Choice("Leave it in Assigned", null, main = false, enabled = busy == null) { sheet.close() }
        }
    }
}

/**
 * What stops so that a card can start: the manager's pick on top once it has thought (the owner always decides), every
 * other task that takes memory, then what Krewd cannot trace and so never stops.
 */
@Composable
private fun StopsSheet(state: UiState, card: BoardCard, viewModel: KrewdViewModel, ui: BoardUi, backdrop: GlassBackdrop?, onDismiss: () -> Unit) {
    val sheet = rememberGlassSheetState()
    val colors = MaterialTheme.colorScheme
    var list by remember { mutableStateOf<StopList?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var stopping by remember { mutableStateOf<String?>(null) }
    var rounds by remember { mutableStateOf(0) }
    LaunchedEffect(rounds) {
        // The manager is asked once; then only its answer, and memory that got free, are waited for.
        var ask = rounds == 0
        while (true) {
            viewModel.cardStops(card.id, ask) { result, error -> if (result != null) { list = result; problem = null } else problem = error }
            ask = false
            delay(if (list?.thinking != false) 2_500 else 10_000)
        }
    }
    val stop: (StopItem) -> Unit = { item ->
        stopping = item.sessionId
        viewModel.stopFor(card.id, item.sessionId) { answer ->
            stopping = null
            if (answer?.started == true) sheet.close() else rounds++
        }
    }
    val advice = list?.advice
    val best = list?.items?.firstOrNull { it.sessionId == advice?.sessionId }
    GlassSheet(backdrop = backdrop, onDismiss = onDismiss, state = sheet) {
        SheetBody {
            SheetTitle("What should stop?", (if (card.urgent) "Urgent · " else "") + "“${card.title}”" + (list?.text?.let { " waits. $it" } ?: ""))
            val now = list
            if (now == null) Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(problem ?: "Measuring what runs…", style = MaterialTheme.typography.bodyMedium)
            } else {
                if (now.fits) Choice("It fits now: start it", null, main = true, enabled = stopping == null, busy = card.id in ui.starting) { ui.start(viewModel, card.id, "now") { if (it) sheet.close() } }
                if (best != null) Surface(shape = RoundedCornerShape(22.dp), color = colors.surfaceContainerHighest, border = BorderStroke(2.dp, colors.primary), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StopWords(best, state, "Frees ${freed(best)}")
                        ManagerSays(advice!!.why.ifBlank { "This one costs you the least." })
                        SheetButton("Stop and start my card", main = true, Modifier.fillMaxWidth(), enabled = stopping == null, busy = stopping == best.sessionId) { stop(best) }
                    }
                } else if (now.thinking) ManagerSays("Looking for what costs you the least…", thinking = true)
                val rest = now.items.filter { it != best }
                if (rest.isNotEmpty()) SheetLabel(if (best != null) "Or stop another" else "You can stop", compact = true)
                rest.forEach { item ->
                    Surface(shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            StopWords(item, state, "Frees ${freed(item)}", Modifier.weight(1f))
                            TextButton(onClick = { stop(item) }, enabled = stopping == null) {
                                if (stopping == item.sessionId) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Stop")
                            }
                        }
                    }
                }
                if (now.items.isEmpty() && !now.fits) Text("Nothing Krewd started takes that memory.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(6.dp))
                if (now.others.isNotEmpty()) Text(
                    "Not from a chat, so Krewd leaves it alone: " + now.others.take(6).joinToString(", ") { o -> o.name + " " + listOfNotNull(sizeWords(o.ram).takeIf { o.ram >= 50L shl 20 }, "${sizeWords(o.vram)} GPU".takeIf { o.vram >= 50L shl 20 }).joinToString(", ") } + ".",
                    style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.75f), modifier = Modifier.padding(horizontal = 6.dp),
                )
                Text(
                    "A stopped card goes to Paused and goes on later in the same chat. Krewd closes what it left running, then starts yours.",
                    style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.75f), modifier = Modifier.padding(horizontal = 6.dp),
                )
                if (!now.fits) Choice("Start it anyway", "Nothing stops; the computer may get slow", main = false, enabled = stopping == null, busy = card.id in ui.starting) { ui.start(viewModel, card.id, "now") { if (it) sheet.close() } }
            }
            Choice("Don't stop anything, wait in line", null, main = false, enabled = stopping == null) { ui.start(viewModel, card.id, "wait") { if (it) sheet.close() } }
        }
    }
}

private fun freed(item: StopItem) = listOfNotNull(sizeWords(item.ram), "${sizeWords(item.vram)} GPU".takeIf { item.vram >= 100L shl 20 }).joinToString(" + ")

@Composable
private fun StopWords(item: StopItem, state: UiState, size: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CrewFace(lookFor(item.engine, state.engines), if (item.status == "needs") FaceState.NeedsYou else if (item.status == "running") FaceState.Thinking else FaceState.Done, 28.dp)
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val about = listOfNotNull(
                "Not on the board".takeIf { item.cardId == null },
                when (item.status) { "needs" -> "waiting for you"; "idle" -> "idle, its programs still run"; else -> item.line.ifBlank { "working" } },
                "not enough by itself".takeIf { !item.enough },
            ).joinToString(" · ").replaceFirstChar { it.uppercase() }
            Text(about, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text(size, style = MaterialTheme.typography.labelMedium, color = LocalKrewdColors.current.ok, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
