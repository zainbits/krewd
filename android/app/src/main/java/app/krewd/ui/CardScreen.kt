package app.krewd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdType
import app.krewd.KrewdViewModel
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.UiState
import app.krewd.constants.ShellDimensions
import app.krewd.data.BoardCard
import app.krewd.data.Refs
import app.krewd.data.Stage
import app.krewd.data.cardTime
import app.krewd.data.minutesWords
import app.krewd.data.sizeWords
import io.github.zainbits.cohesion.GlassBackdrop
import io.github.zainbits.cohesion.glassSource
import io.github.zainbits.cohesion.rememberGlassBackdrop
import io.github.zainbits.vitreous.GlassShape
import org.json.JSONObject

private enum class CardEdit { Title, Project, Prompt }

/**
 * A card's page: the owner's idea, the prompt its agent gets with what the manager guessed, the plan, and the talk
 * with the manager. A card with a chat has its page too (from the chat's or the card's menu); there the words are fixed.
 */
@Composable
fun CardScreen(state: UiState, viewModel: KrewdViewModel, card: BoardCard, ui: BoardUi) {
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    val online = state.connection is Connection.Online
    val board = state.board
    val glassOn = LocalKrewdGlass.current.on
    val backdrop = rememberGlassBackdrop()
    var editing by remember { mutableStateOf<CardEdit?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var projects by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var replying by rememberSaveable(card.id) { mutableStateOf(card.asks) }
    var foot by remember { mutableIntStateOf(0) }
    val open = card.sessionId == null
    val top = WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()
    Box(Modifier.fillMaxSize().background(colors.surface)) {
        Column(
            Modifier.fillMaxSize().then(if (glassOn) Modifier.glassSource(backdrop).background(colors.surface) else Modifier)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ShellDimensions.CONTENT_HORIZONTAL_PADDING)
                .padding(
                    top = top + ShellDimensions.TITLE_PILL_TOP_GAP + ShellDimensions.TITLE_PILL_HEIGHT + ShellDimensions.CONTENT_CLEARANCE,
                    bottom = with(LocalDensity.current) { foot.toDp() } + ShellDimensions.CONTENT_CLEARANCE,
                ),
        ) {
            Surface(onClick = { editing = CardEdit.Title }, enabled = online, color = colors.surface, shape = RoundedCornerShape(12.dp)) {
                Text(
                    card.title, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = KrewdType.wordmark),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp).semantics { heading(); contentDescription = card.title },
                )
            }
            CardChips(card, Modifier.padding(start = 6.dp, top = 6.dp), page = true, links = cardLinks(card, state, viewModel::openCardOrChat, viewModel::openSession, page = true))
            Row(Modifier.padding(start = 6.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    KrewdPill(onClick = { projects = true }, enabled = online, glass = false, height = 34.dp, color = colors.surfaceContainer) {
                        Text((card.project ?: "No project") + " ▾", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp))
                    }
                    KrewdMenu(projects, onDismiss = { projects = false }, backdrop = if (glassOn) backdrop else null, width = 232.dp) {
                        ProjectChoices(
                            state.projectNames, card.project, none = "No project",
                            onPick = { projects = false; viewModel.editCard(card.id, JSONObject().put("project", it ?: JSONObject.NULL)) },
                            onNew = { projects = false; naming = true },
                        )
                    }
                }
                KrewdPill(
                    onClick = { viewModel.editCard(card.id, JSONObject().put("urgent", !card.urgent)) }, enabled = online, glass = false, height = 34.dp,
                    color = if (card.urgent) colors.errorContainer else colors.surfaceContainer,
                    contentColor = if (card.urgent) colors.onErrorContainer else colors.onSurface,
                ) { Text(if (card.urgent) "Urgent" else "Mark urgent", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp)) }
            }

            card.fromChat?.let { from ->
                Surface(onClick = { viewModel.openChatOfCard(from.id) }, shape = RoundedCornerShape(16.dp), color = colors.surfaceContainer, modifier = Modifier.padding(top = 14.dp)) {
                    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_ph_arrow_bend_left_up_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(18.dp))
                        Text("Added in", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        Text(state.session(from.id)?.title ?: from.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Part(if (card.fromChat != null) "The idea" else "Your idea", if (open) "Edit" else null, online) { viewModel.startCardEdit(card); ui.sheet = BoardSheet.EditIdea(card.id) }
            Block {
                SelectionContainer { TypedMarkdown(card.idea, card.files, emptyList(), { false }, colors.onSurface, colors.surfaceContainer, onOpenChat = {}, selectable = false) }
                val placed = remember(card.idea) { Refs.segments(card.idea).filterIsInstance<Refs.Seg.Ref>().mapTo(HashSet()) { it.n } }
                val rest = card.files.filterIndexed { n, _ -> n !in placed }
                if (rest.isNotEmpty()) SentFiles(rest, colors.onSurface)
            }

            Part("Prompt for the agent", if (open && card.prompt != null) "Edit" else null, online) { editing = CardEdit.Prompt }
            Block {
                when {
                    card.prompt != null -> SelectionContainer { Markdown(card.prompt, notes = false) }
                    card.promptState == "own" -> Text("Your idea, exactly as you wrote it.", style = MaterialTheme.typography.bodyLarge)
                    else -> Text(
                        if (card.stage == Stage.Backlog) "Written when you assign it and sweep the board. A full prompt starts exactly as you wrote it." else "Tap Sweep on the board: the manager reads your idea and writes the prompt.",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    )
                }
                if (card.guessed.isNotBlank()) {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CrewFace(ManagerLook, FaceState.Idle, 24.dp, description = "The manager")
                        Text("I guessed: ${card.guessed}", style = MaterialTheme.typography.bodyMedium, color = if (card.toCheck) needsInk() else colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                    }
                }
            }

            if (card.planned) {
                Part("Plan", null, online) {}
                Block {
                    Text(planWords(card), style = MaterialTheme.typography.titleSmall)
                    val time = cardTime(card, board?.times.orEmpty())
                    val line = listOfNotNull(card.line.takeIf { it.isNotBlank() }, time?.takeIf { it.isNotBlank() && card.stage == Stage.Assigned }?.let { if (it == "next") "Next in line" else "Starts $it" }).joinToString(" · ")
                    if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }

            if (card.thread.isNotEmpty()) {
                Part("You and the manager", null, online) {}
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    card.thread.forEach { note ->
                        val mine = note.by == "owner"
                        Surface(
                            shape = RoundedCornerShape(20.dp), color = if (mine) colors.primaryContainer else colors.surfaceContainer,
                            contentColor = if (mine) colors.onPrimaryContainer else colors.onSurface,
                            modifier = Modifier.align(if (mine) Alignment.End else Alignment.Start).padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp),
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                SelectionContainer { Text(note.text, style = MaterialTheme.typography.bodyMedium) }
                                Text(shortAge(note.at), style = MaterialTheme.typography.labelSmall, color = LocalContentColor.current.copy(alpha = 0.6f))
                            }
                        }
                    }
                }
            }
        }

        CompositionLocalProvider(LocalKrewdBackdrop provides if (glassOn) backdrop else null) {
            LiquidRow(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = ShellDimensions.TITLE_PILL_START_MARGIN).padding(top = ShellDimensions.TITLE_PILL_TOP_GAP),
            ) {
                KrewdIconPill(onClick = viewModel::closeCard, icon = R.drawable.ic_chevron_left_24, contentDescription = "Back")
                Spacer(Modifier.weight(1f))
                StagePill(card, viewModel, ui, if (glassOn) backdrop else null, page = false, onDelete = { deleting = true })
            }
            CardFoot(
                card, viewModel, ui, backdrop, online, replying, onReplying = { replying = it },
                modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { foot = it.height },
            )
        }
        BoardSheets(state, viewModel, ui, if (glassOn) backdrop else null)
    }
    when (editing) {
        CardEdit.Title -> TextDialog("Rename the card", "Title", card.title, onDismiss = { editing = null }) { editing = null; viewModel.editCard(card.id, JSONObject().put("title", it)) }
        CardEdit.Prompt -> PromptEditor(card.prompt.orEmpty(), onDismiss = { editing = null }) { editing = null; viewModel.editCard(card.id, JSONObject().put("prompt", it)) }
        else -> {}
    }
    if (naming) TextDialog("New project", "Its name", "", onDismiss = { naming = false }) { naming = false; viewModel.editCard(card.id, JSONObject().put("project", it)) }
    if (deleting) DeleteCardDialog(card, onDismiss = { deleting = false }) { deleting = false; viewModel.deleteCard(card.id) }
}

/** "About 25 min, 3 GB of RAM and 2 GB on the GPU". */
private fun planWords(card: BoardCard): String {
    val memory = listOfNotNull(
        card.needRam?.takeIf { it > 0 }?.let { "${sizeWords(it)} of RAM" }, card.needVram?.takeIf { it > 0 }?.let { "${sizeWords(it)} on the GPU" },
    ).joinToString(" and ")
    return listOfNotNull(card.minutes?.let { "about ${minutesWords(it)}" }, memory.ifEmpty { "almost no memory" }).joinToString(", ").replaceFirstChar { it.uppercase() }
}

/** The stage at the top right of a card's page and of its chat: a tap opens the card's menu. */
@Composable
fun StagePill(card: BoardCard, viewModel: KrewdViewModel, ui: BoardUi, backdrop: GlassBackdrop?, page: Boolean, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        KrewdPill(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = "${card.stage.title}. Move this card" }) {
            Text(
                (if (card.needsYou) "Needs you" else card.stage.title) + " ▾", style = MaterialTheme.typography.labelLarge, maxLines = 1,
                color = if (card.needsYou) needsInk() else LocalContentColor.current, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        KrewdMenu(menu, onDismiss = { menu = false }, backdrop = backdrop) { CardMenu(card, viewModel, ui, onDone = { menu = false }, onDelete = { menu = false; onDelete() }, page = page) }
    }
}

/** A heading over a part of the page, with its Edit. */
@Composable
private fun Part(title: String, action: String?, enabled: Boolean, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 14.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null) TextButton(onClick = onAction, enabled = enabled) { Text(action) }
    }
}

@Composable
private fun Block(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/** Under a card's page: write to the manager, and the one next step. */
@Composable
private fun CardFoot(
    card: BoardCard, viewModel: KrewdViewModel, ui: BoardUi, backdrop: GlassBackdrop, online: Boolean, replying: Boolean, onReplying: (Boolean) -> Unit, modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val key = "card-reply-${card.id}"
    var text by remember(card.id) { mutableStateOf(viewModel.messageDraft(key)) }
    var sending by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val pane = Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(12.dp)
    Box(modifier.fillMaxWidth()) {
        if (replying) {
            LaunchedEffect(Unit) { if (!card.asks) runCatching { focus.requestFocus() } }
            KrewdPanel(backdrop = backdrop, shape = GlassShape.rounded(28.dp), modifier = pane.fillMaxWidth()) {
                Column(Modifier.padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 8.dp)) {
                    BasicTextField(
                        text, onValueChange = { text = it; viewModel.setMessageDraft(key, it) }, maxLines = 6,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().padding(end = 10.dp).focusRequester(focus),
                        decorationBox = { field ->
                            if (text.isEmpty()) Text(if (card.asks) "Answer the manager…" else "Tell the manager what to change…", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                            field()
                        },
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onReplying(false) }) { Text("Close") }
                        SheetButton("Send", main = true, enabled = online && text.isNotBlank(), busy = sending) {
                            sending = true
                            viewModel.replyCard(card.id, text) { ok ->
                                sending = false
                                if (ok) { text = ""; viewModel.setMessageDraft(key, ""); onReplying(false) }
                            }
                        }
                    }
                }
            }
            return@Box
        }
        Row(pane.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FootPill("Reply", main = false, enabled = online, Modifier.weight(1f)) { onReplying(true) }
            val starting = card.id in ui.starting
            val chat = card.sessionId
            when {
                chat != null -> FootPill("Open its chat", main = true, enabled = true, Modifier.weight(1.8f)) { viewModel.openSession(chat) }
                card.stage == Stage.Backlog -> FootPill("Assign", main = true, enabled = online, Modifier.weight(1.8f)) { viewModel.moveCard(card.id, Stage.Assigned) }
                card.toCheck -> FootPill("OK, it can start", main = true, enabled = online, Modifier.weight(1.8f)) { viewModel.approveCard(card.id) { ok -> if (ok) viewModel.closeCard() } }
                card.stage == Stage.Assigned -> FootPill(if (starting) "Starting…" else "Start now", main = true, enabled = online && !starting, Modifier.weight(1.8f)) { ui.start(viewModel, card.id) }
            }
        }
    }
}

@Composable
private fun FootPill(text: String, main: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    // The main step is a solid pill, like Send in a chat; the other is glass over the page.
    KrewdPill(
        modifier, onClick = onClick, enabled = enabled, glass = !main, height = 54.dp, contentAlignment = Alignment.Center,
        color = if (!main) androidx.compose.ui.graphics.Color.Unspecified else if (enabled) colors.primary else colors.surfaceContainerHighest,
        contentColor = if (main && enabled) colors.onPrimary else colors.onSurface,
    ) { Text(text, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp)) }
}

/** The prompt the agent gets, whole, to change it. */
@Composable
private fun PromptEditor(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val colors = MaterialTheme.colorScheme
    FullScreenPage(
        onDismiss = onDismiss,
        bar = {
            PageTopBar(
                icon = R.drawable.ic_close_24, iconLabel = "Close without saving", onIcon = onDismiss, title = "Prompt",
                action = "Save", actionEnabled = text.isNotBlank() && text != initial, onAction = { onSave(text) },
            )
        },
    ) { padding ->
        BasicTextField(
            text, onValueChange = { text = it }, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = 20.dp),
        )
    }
}
