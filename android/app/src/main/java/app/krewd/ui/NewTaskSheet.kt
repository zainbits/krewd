package app.krewd.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.NEW_DRAFT
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.ConfigOption
import app.krewd.data.Proposal
import app.krewd.data.Refs
import app.krewd.data.SessionInfo
import app.krewd.proposalDraft
import app.krewd.sideDraft
import io.github.zainbits.cohesion.GlassBackdrop
import kotlinx.coroutines.delay

/**
 * The new task, as a sheet over the Krewd tab: a message box that starts small and grows with the text up to the top
 * of the screen (then only the text scrolls), and one row under it: +, the agent with its settings, Send. The agent
 * pill opens those settings in the keyboard's place ([BottomSlot]), so nothing moves. Saved prompts show while the
 * message is empty. [initialEngine] is the agent whose face was tapped, else the last one used.
 *
 * The same sheet starts a side session of [parent] (from a chat's panel), and sends an agent's [proposal] as the owner
 * edits it: a new side session or sub-agent (with its agent and settings), or a message to another chat.
 *
 * It is drawn in the app's own window: put it outside the glass source of the screen behind, as its last child, with
 * that screen as [backdrop].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NewTaskSheet(
    state: UiState,
    viewModel: KrewdViewModel,
    initialEngine: String?,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    backdrop: GlassBackdrop?,
    parent: SessionInfo? = null,
    proposal: Proposal? = null,
) {
    val sheet = rememberGlassSheetState()
    val slot = rememberBottomSlot(viewModel)
    val message = remember { RefFieldHandle() }
    slot.openKeyboard = message::takeKeyboard
    val close: () -> Unit = sheet::close
    // Which draft the text, files and @ chats belong to: the new task's, a side session's, or a proposal's.
    val draftKey = proposal?.let { proposalDraft(it.id) } ?: parent?.let { sideDraft(it.id) } ?: NEW_DRAFT
    val plainTask = proposal == null && parent == null
    val promptOnly = proposal?.isPrompt == true
    // The chat this is about: the side session's parent, or the chat whose agent proposed it. It goes along by itself.
    val aboutId = parent?.id ?: proposal?.sessionId
    val aboutTitle = parent?.title ?: proposal?.let { p -> state.session(p.sessionId)?.title ?: p.sessionTitle } ?: "this chat"
    var returns by remember(draftKey) { mutableStateOf(proposal?.returns ?: false) }
    var title by remember(draftKey) { mutableStateOf(proposal?.title.orEmpty()) }
    var sending by remember { mutableStateOf(false) }
    var engineId by remember { mutableStateOf(proposal?.engine ?: initialEngine ?: viewModel.lastEngine()) }
    val engine = state.engines.firstOrNull { it.id == engineId } ?: state.engines.firstOrNull { it.isDefault } ?: state.engines.firstOrNull()
    val options = ConfigOption.ordered(viewModel.engineConfig(engine?.id))
    // Each agent starts with the owner's last picks for it (model, effort, permission mode, auto-approve).
    val saved = remember(engine?.id) { viewModel.engineDefaults(engine?.id) }
    var autoApprove by remember(engine?.id) { mutableStateOf(saved.autoApprove) }
    // Picks that differ from the engine's defaults; only these are sent.
    var picks by remember(engine?.id, options) {
        mutableStateOf(
            saved.config.filter { (id, value) ->
                val option = options.firstOrNull { it.id == id }
                option != null && value != option.current && option.choices.any { it.value == value }
            },
        )
    }
    val online = state.connection is Connection.Online
    // The new task's text lives in the view model (saved prompts set it too); a side session's or proposal's here,
    // kept on the phone under its own draft key.
    var ownText by remember(draftKey) {
        mutableStateOf(viewModel.messageDraft(draftKey).ifBlank { proposal?.text.orEmpty() })
    }
    val text = if (plainTask) state.newTaskText else ownText
    val setText: (String) -> Unit = {
        if (plainTask) viewModel.setNewTaskText(it) else {
            ownText = it
            viewModel.setMessageDraft(draftKey, it)
        }
    }
    // The field keeps its own cursor.
    var field by remember(draftKey) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    /** The field's text changes; a file or chat taken out of it (Backspace over its chip) leaves the draft too. */
    fun editField(next: TextFieldValue) {
        if (next.text != field.text) {
            val kept = Refs.draftRefs(next.text).mapTo(HashSet()) { "${it.kind}:${it.key}" }
            for (ref in Refs.draftRefs(field.text)) {
                if ("${ref.kind}:${ref.key}" in kept) continue
                if (ref.kind == "file") ref.key.removePrefix("L").toLongOrNull()?.let { viewModel.removeAttachment(draftKey, it) }
                else viewModel.removeDraftChat(draftKey, ref.key)
            }
        }
        field = next
        setText(next.text)
    }
    val mention = if (field.selection.collapsed) mentionQuery(field.text, field.selection.start) else null
    val query = if (field.selection.collapsed && mention == null) commandQuery(field.text, field.selection.start) else null
    val matches = remember(engine?.commands, query) { matchCommands(engine?.commands.orEmpty(), query) }
    val chats = state.chatsOf(draftKey)
    if (mention != null && mention.typed.isNotEmpty()) LaunchedEffect(Unit) { viewModel.loadArchived() }
    val candidates = mention?.let { m ->
        mentionCandidates(state, aboutId, m.typed, chats.mapTo(HashSet()) { it.id } + listOfNotNull(aboutId, proposal?.targetId))
    }
    val files = state.draft(draftKey)
    // Each file or chat added (picked, taken with the camera, @) goes into the text at the caret, as a chip.
    LaunchedEffect(draftKey, files.map { it.localId }, chats.map { it.id }) {
        val placed = Refs.draftRefs(field.text).mapTo(HashSet()) { "${it.kind}:${it.key}" }
        val missing = files.filter { "file:L${it.localId}" !in placed }.map { Refs.fileToken(it.localId) } +
            chats.filter { "chat:${it.id}" !in placed }.map { Refs.chatToken(it.id) }
        if (missing.isEmpty()) return@LaunchedEffect
        val t = field.text
        val at = field.selection.end.coerceIn(0, t.length)
        val insert = (if (at > 0 && !t[at - 1].isWhitespace()) " " else "") + missing.joinToString(" ") + " "
        editField(TextFieldValue(t.substring(0, at) + insert + t.substring(at), TextRange(at + insert.length)))
    }
    val pickFiles = rememberFilePicker { viewModel.attach(draftKey, it) }
    val camera = rememberCamera { viewModel.attach(draftKey, listOf(it)) }
    var addOpen by remember { mutableStateOf(false) }
    val canSend = online && !sending && (Refs.words(text).isNotBlank() || files.any { it.uploadId != null } || chats.isNotEmpty()) && files.none { it.uploading } &&
        (proposal == null || proposal.pending)
    val selected: (ConfigOption) -> String? = { picks[it.id] ?: it.current }

    LaunchedEffect(online, engine?.id, options.isEmpty()) {
        // A new engine is probed in the background; ask again shortly so its choices appear.
        if (online && engine != null && options.isEmpty()) repeat(5) {
            delay(4_000)
            viewModel.refreshEngines()
        }
    }

    val colors = MaterialTheme.colorScheme
    val quiet = colors.onSurfaceVariant
    val send: () -> Unit = {
        when {
            proposal != null -> {
                sending = true
                viewModel.sendProposal(proposal, text.trim(), title.trim(), engine?.id, picks, returns, draftKey) { _, error ->
                    sending = false
                    if (error == null) {
                        viewModel.setMessageDraft(draftKey, "")
                        close()
                    } else {
                        viewModel.toast(error)
                    }
                }
            }
            parent != null -> {
                viewModel.newTask(text.trim(), autoApprove, engine?.id, picks, draft = draftKey, parentId = parent.id, returns = returns)
                viewModel.setMessageDraft(draftKey, "")
                close()
            }
            else -> {
                viewModel.newTask(text.trim(), autoApprove, engine?.id, picks)
                viewModel.setNewTaskText("")
                close()
            }
        }
    }

    GlassSheet(
        backdrop = backdrop, onDismiss = onDismiss, state = sheet, slot = slot,
        panel = {
            Column(Modifier.fillMaxSize()) {
                PanelHead {
                    Text(engine?.name ?: "Agent", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (state.engines.size > 1) CrewFaces(crewMembers(state), engine?.id, onPick = {
                        engineId = it
                        viewModel.setNewTaskEngine(it)
                    })
                }
                PanelScroll(engine?.id) {
                    if (engine != null) {
                        if (options.isEmpty()) {
                            Text(
                                "${engine.name} has not listed its settings yet. They appear here once it has started.",
                                style = MaterialTheme.typography.bodySmall, color = quiet, modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                        // Krewd remembers the picks per agent.
                        AgentOptions(
                            options = options,
                            selected = selected,
                            enabled = online,
                            onPick = { option, value ->
                                picks = if (value == option.current) picks - option.id else picks + (option.id to value)
                                viewModel.rememberPick(engine.id, option.id, value)
                                null
                            },
                            autoApprove = autoApprove,
                            onAutoApprove = {
                                autoApprove = it
                                viewModel.rememberAutoApprove(engine.id, it)
                                null
                            },
                        )
                    }
                }
            }
        },
    ) {
        // Grows upwards, the row of buttons staying where it is.
        Column(Modifier.fillMaxWidth().animateContentSize(alignment = Alignment.BottomStart).padding(horizontal = 14.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        proposal != null -> "${proposal.sessionTitle ?: aboutTitle} proposes ${proposal.what}"
                        parent != null -> "Side session of $aboutTitle"
                        else -> "New task"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = if (plainTask) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (plainTask) {
                    val kept = text.isNotBlank() && text.trim() in state.savedPrompts
                    HeaderButton(R.drawable.ic_ph_bookmark_24, if (kept) "Saved as a prompt" else "Save as a prompt", onClick = {
                        viewModel.savePrompt(text)
                        viewModel.toast("Saved as a prompt")
                    }, enabled = text.isNotBlank() && !kept)
                }
                HeaderButton(R.drawable.ic_close_24, "Close", onClick = close)
            }
            when (val c = state.connection) {
                is Connection.Offline -> Text("Can't reach Krewd: ${c.reason}", color = colors.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 6.dp))
                Connection.NotSetUp -> TextButton(onClick = { close(); onOpenSettings() }) { Text("Set up the connection first") }
                else -> {}
            }
            // What a side session or a proposal has more than a new task. A phone on its side has no room for it all: it scrolls there.
            if (!plainTask) Column(if (shortWindow()) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier) {
                Text(
                    when {
                        promptOnly -> "It goes to that chat as a message from $aboutTitle, after its current turn."
                        else -> "A fresh chat. “$aboutTitle” is attached to its first message, so it can look things up there."
                    },
                    style = MaterialTheme.typography.bodySmall, color = quiet, modifier = Modifier.padding(horizontal = 6.dp),
                )
                if (proposal != null && !proposal.pending) {
                    Text(
                        "This proposal was ${if (proposal.status == "void") "for a chat that is gone" else proposal.status}.",
                        style = MaterialTheme.typography.bodySmall, color = colors.error, modifier = Modifier.padding(start = 6.dp, top = 4.dp),
                    )
                }
                if (proposal != null && !promptOnly) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(200) },
                        label = { Text("Title") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }
                Row(
                    Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.surfaceContainerHighest)
                        .toggleable(returns, role = Role.Switch) { returns = it }
                        .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            when {
                                promptOnly -> "Send its reply back to $aboutTitle"
                                proposal != null -> "Send the reply back to $aboutTitle"
                                else -> "Send replies back to $aboutTitle"
                            },
                            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (returns) (if (promptOnly) "Its reply comes back there by itself" else "A sub-agent: each reply it finishes comes back")
                            else (if (promptOnly) "Nothing comes back" else "A side session: nothing comes back"),
                            style = MaterialTheme.typography.bodySmall, color = quiet,
                        )
                    }
                    Switch(checked = returns, onCheckedChange = null)
                }
            }
            if (candidates != null) {
                ChatSuggestions(candidates, state.engines, onPick = {
                    editField(removeMention(field, mention!!))
                    viewModel.addDraftChat(draftKey, it.ref())
                }, Modifier.padding(top = 6.dp))
            } else if (query != null) {
                CommandSuggestions(matches, onPick = { editField(applyCommand(field, query, it)) }, Modifier.padding(top = 6.dp))
            }
            val commands = engine?.commands.orEmpty()
            val ranges = remember(field.text, commands) { commandRanges(field.text, commands) }
            val fileLooks = rememberFileLooks(files)
            val chatLook = LocalChatLook.current
            val chatTitle = LocalChatTitles.current
            val faces = chats.associate { it.id to chatLook(it.id) }
            // A solid card, so the text never sits on the glass itself. It takes what room is left, and no more than its text needs.
            Box(
                Modifier.weight(1f, fill = false).padding(top = 6.dp).fillMaxWidth().background(colors.surfaceContainerHighest, RoundedCornerShape(22.dp))
                    .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            ) {
                RefField(
                    value = field,
                    onValueChange = ::editField,
                    looks = { kind, key ->
                        if (kind == "chat") {
                            val chat = chats.firstOrNull { it.id == key }
                            RefLook.Chat(chatTitle(key) ?: chat?.title ?: "Chat", faces[key] ?: chatLook(key))
                        } else fileLooks.of(key)
                    },
                    looksKey = listOf(fileLooks.key, chats, faces),
                    hint = if (promptOnly) "The message" else if (plainTask) "What should Krewd do? @ adds a chat" else "What should it do?",
                    textColor = colors.onSurface,
                    hintColor = quiet,
                    ink = colors.primary,
                    colors = RefColors(
                        chip = colors.surfaceContainer.toArgb(), text = colors.onSurface.toArgb(),
                        muted = quiet.toArgb(), failed = colors.errorContainer.toArgb(), onFailed = colors.onErrorContainer.toArgb(),
                    ),
                    commandRanges = ranges,
                    maxLines = null,
                    files = files,
                    textSizeSp = 17f,
                    lineHeightSp = 25f,
                    minLines = 2,
                    autoFocus = true,
                    handle = message,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (plainTask && text.isEmpty() && state.savedPrompts.isNotEmpty()) {
                // One row, only while there is nothing written yet.
                LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.savedPrompts, key = { it }) { prompt ->
                        Text(
                            prompt.replace('\n', ' '),
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.surfaceContainerHighest)
                                .combinedClickable(
                                    onLongClickLabel = "Remove this saved prompt",
                                    onLongClick = { viewModel.forgetPrompt(prompt); viewModel.toast("Saved prompt removed") },
                                    onClick = { viewModel.setNewTaskText(prompt) },
                                )
                                .widthIn(max = 240.dp)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
            // Set up in Settings > Agents (its sign-in, or the profile it runs on); shown here only when it stops a task.
            if (!promptOnly) engine?.problem?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error, modifier = Modifier.padding(start = 6.dp, top = 6.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // A proposal is sent as text; files go with an ordinary message instead.
                if (proposal == null) {
                    // The + menu, as in a chat's composer: Camera or Attach files.
                    Box {
                        FilledTonalIconButton(
                            onClick = { addOpen = true }, enabled = online, modifier = Modifier.size(44.dp),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = colors.surfaceContainerHighest, contentColor = colors.onSurface),
                        ) {
                            Icon(painterResource(R.drawable.ic_ph_plus_24), contentDescription = "Add a photo or files")
                        }
                        KrewdMenu(addOpen, onDismiss = { addOpen = false }, backdrop = backdrop, width = 208.dp) {
                            AddOptions(onCamera = { addOpen = false; camera() }, onFiles = { addOpen = false; pickFiles() })
                        }
                    }
                } else if (proposal.pending) {
                    TextButton(onClick = { viewModel.dismissProposal(proposal); close() }) { Text("Dismiss") }
                }
                if (promptOnly || engine == null) Spacer(Modifier.weight(1f)) else {
                    val values = settingsSummary(options, selected, autoApprove)
                    val (main, rest) = pillWords(engine.name, values)
                    AgentPill(
                        PillLook(
                            lookFor(engine.id, state.engines), FaceState.Idle, main, rest, context = null,
                            description = (listOf(engine.name) + values.map { it.second }).joinToString(", "),
                        ),
                        open = slot.panel != null, onClick = { slot.toggle(PanelTab.Agent) }, modifier = Modifier.weight(1f),
                    )
                }
                FilledIconButton(onClick = send, enabled = canSend, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_send_24),
                        contentDescription = when {
                            promptOnly -> "Send the message"
                            !plainTask -> if (returns) "Start the sub-agent" else "Start the side session"
                            else -> "Start task"
                        },
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

/** A phone on its side, or a small split window: too low for everything a sheet would like to show. */
@Composable
internal fun shortWindow(): Boolean = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 560.dp
