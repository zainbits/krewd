package app.krewd.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.LiveInfo
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.UiState
import app.krewd.data.LEGACY_MODE
import app.krewd.data.LinkState
import app.krewd.data.LinkedChat
import app.krewd.data.SessionInfo
import app.krewd.data.canHaveProject
import app.krewd.data.contextLine
import app.krewd.data.countWords
import app.krewd.data.madeIn
import app.krewd.data.madeLine
import app.krewd.data.projectOf
import app.krewd.data.tokensShort
import app.krewd.data.withModes
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** "Claude · Sonnet 5.5 · High · Ask first": the agent pill as a screen reader says it. */
fun chatSubtitle(state: UiState, session: SessionInfo): String {
    val engine = state.engine(session.engine)?.name ?: session.engine
    val values = settingsSummary(session.config, { it.current }, session.autoApprove, session.modes.firstOrNull { it.id == session.mode }?.name)
    return (listOf(engine) + values.map { (label, value) -> if (label == "Approvals" && value == "Auto") "Auto-approve" else value }).joinToString(" · ")
}

/**
 * The bottom panel of a chat, in the keyboard's place under the message box ([BottomSlot]): everything the chat's
 * title used to open into, in two tabs. The agent pill opens Agent, the title This chat. It closes with the pill, or
 * by writing again; nothing in it closes it but what leaves the chat.
 */
@Composable
fun ChatPanel(
    tab: PanelTab, onTab: (PanelTab) -> Unit, state: UiState, viewModel: KrewdViewModel, session: SessionInfo, linked: List<LinkedChat>, plan: ChatPlan,
    onRename: () -> Unit, onSideSession: () -> Unit, onFiles: () -> Unit, onLeave: () -> Unit,
) {
    var switchTo by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        PanelHead {
            Row(Modifier.weight(1f).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                PanelHeading("Agent", tab == PanelTab.Agent) { onTab(PanelTab.Agent) }
                PanelHeading("This chat", tab == PanelTab.Chat) { onTab(PanelTab.Chat) }
            }
            if (tab == PanelTab.Agent) PlanRing(plan)
            if (tab == PanelTab.Agent && state.engines.size > 1) CrewFaces(crewMembers(state), session.engine, onPick = { if (it != session.engine) switchTo = it })
        }
        if (tab == PanelTab.Agent) PlanDetails(plan)
        PanelScroll(tab) {
            if (tab == PanelTab.Agent) AgentTab(state, viewModel, session) else ChatTab(state, viewModel, session, linked, onRename, onSideSession, onFiles, onLeave)
        }
    }
    switchTo?.let { target ->
        val current = state.engine(session.engine)?.name ?: session.engine
        val next = state.engine(target)?.name ?: target
        AlertDialog(
            onDismissRequest = { switchTo = null },
            title = { Text("Switch to $next?") },
            text = {
                Text("$next continues in this chat. It reads what was said and done here from Krewd, so $current does not have to be working. Switching back later resumes its own session.")
            },
            confirmButton = { TextButton(onClick = { switchTo = null; viewModel.switchEngine(session.id, target) }) { Text("Switch") } },
            dismissButton = { TextButton(onClick = { switchTo = null }) { Text("Cancel") } },
        )
    }
}

/** The bottom panel's first line: what it is about, and the agents' faces at its end. */
@Composable
fun PanelHead(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 8.dp).heightIn(min = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

/** The rest of the bottom panel, which scrolls; it starts at its top again for another [about]. */
@Composable
fun PanelScroll(about: Any?, content: @Composable ColumnScope.() -> Unit) = key(about) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}

/** One of the panel's tabs, in words with a line under the open one. */
@Composable
private fun PanelHeading(words: String, on: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.offset(x = (-8).dp).clip(RoundedCornerShape(10.dp)).selectable(on, role = Role.Tab, onClick = onClick).height(40.dp).padding(horizontal = 8.dp).width(IntrinsicSize.Max),
        contentAlignment = Alignment.Center,
    ) {
        Text(words, style = MaterialTheme.typography.titleSmall, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) colors.onSurface else colors.onSurfaceVariant, maxLines = 1)
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).fillMaxWidth().height(3.dp).background(colors.primary, CircleShape))
    }
}

/** How the agent of this chat works. Changes apply from its next step. */
@Composable
private fun AgentTab(state: UiState, viewModel: KrewdViewModel, session: SessionInfo) {
    val online = state.connection is Connection.Online
    val colors = MaterialTheme.colorScheme
    val listing = remember { mutableStateOf(false) }
    val options = withModes(session.config, session.modes, session.mode)
    if (options.isEmpty()) Text("The agent has not listed its settings for this chat yet.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
    AgentOptions(
        options = options,
        selected = { it.current },
        enabled = online,
        onPick = { option, value -> if (option.id == LEGACY_MODE) viewModel.setMode(session.id, value) else viewModel.setConfig(session.id, option.id, value) },
        autoApprove = session.autoApprove,
        onAutoApprove = { viewModel.setAutoApprove(session.id, it) },
        listing = listing,
    )
    val used = session.contextUsed
    val size = session.contextSize
    if (listing.value || used == null || size == null || size <= 0) return
    val fraction = (used.toFloat() / size).coerceIn(0f, 1f)
    Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        CircularProgressIndicator(
            progress = { fraction }, modifier = Modifier.size(20.dp).clearAndSetSemantics { }, color = contextTone(fraction),
            trackColor = colors.onSurface.copy(alpha = 0.14f), strokeWidth = 3.dp, gapSize = 0.dp, strokeCap = StrokeCap.Butt,
        )
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = if (fraction >= 0.7f) contextTone(fraction) else colors.onSurface, fontWeight = FontWeight.Bold)) { append("${(fraction * 100).toInt()}%") }
                append(" context used · ${tokensShort((size - used).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())} left")
            },
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { contentDescription = "Context: ${contextLine(used, size)}" },
        )
        TextButton(
            onClick = { viewModel.compact(session.id) }, enabled = online, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(36.dp).semantics {
                onClick(if (session.compact == "native") "run the agent's /compact after this turn" else "start a fresh session after this turn", null)
            },
        ) { Text("Compact") }
    }
}

/** The chat itself: its name, the chats linked to it, and what can be done with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatTab(
    state: UiState, viewModel: KrewdViewModel, session: SessionInfo, linked: List<LinkedChat>,
    onRename: () -> Unit, onSideSession: () -> Unit, onFiles: () -> Unit, onLeave: () -> Unit,
) {
    val online = state.connection is Connection.Online
    val colors = MaterialTheme.colorScheme
    PanelRow {
        Column(Modifier.weight(1f)) {
            Text(session.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            chatStarted(session.createdAt)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
        TextButton(onClick = onRename) { Text("Rename") }
    }
    if (canHaveProject(session, state.projects)) {
        val project = projectOf(session, state.projects)
        val ui = LocalProjectUi.current
        PanelRow(onClick = { ui.sheet = ProjectSheet.Pick(session.id) }.takeIf { online }) {
            Icon(painterResource(R.drawable.ic_ph_folder_24), contentDescription = null, tint = if (project != null) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(project?.name ?: "No project", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Project", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
    val files = rememberChatFiles(state, viewModel, session).list
    PanelRow(onClick = onFiles) {
        Icon(painterResource(R.drawable.ic_ph_files_24), contentDescription = null, tint = if (files != null && files.total > 0) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text("Files", style = MaterialTheme.typography.titleSmall)
            Text(
                if (files == null) "Everything this chat made" else if (files.total == 0) "None yet" else countWords(files.total, files.total),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        }
        Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }

    // This chat is a card's, and another chat made that card.
    state.cards.firstOrNull { it.sessionId == session.id }?.fromChat?.let { from ->
        PanelRow(onClick = { onLeave(); viewModel.openChatFrom(from.id) }) {
            Icon(painterResource(R.drawable.ic_ph_arrow_bend_left_up_24), contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text("Added in ${state.session(from.id)?.title ?: from.title}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("The chat that made this card", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }

    val made = remember(state.cards, session.id) { madeIn(state.cards, session.id) }
    if (made.isNotEmpty()) {
        SheetLabel("Cards made here", compact = true)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            made.forEach { card ->
                val (line, tone) = madeLine(card, state.board?.times.orEmpty())
                PanelRow(onClick = { onLeave(); viewModel.openMadeCard(card) }) {
                    MadeMark(card, state, 26.dp)
                    Column(Modifier.weight(1f)) {
                        Text(card.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        MadeWords(line, tone)
                    }
                    Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
    }

    SheetLabel("Linked chats", compact = true, trailing = if (session.waitingOn.isNotEmpty()) "Waiting on ${session.waitingOn.size}" else null)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        session.parentId?.let { id ->
            val parent = state.session(id)
            LinkedRow(
                state, parent, "↑ " + (parent?.title ?: session.parentTitle ?: "Parent chat"),
                if (parent == null) "Parent · not in the list any more" else if (session.returns) "Parent · this chat’s replies go back there" else "Parent",
                null, onOpen = { onLeave(); viewModel.openChatFrom(id) },
            )
            PanelRow(onClick = { viewModel.setReturns(session.id, !session.returns) }.takeIf { online }) {
                Column(Modifier.weight(1f)) {
                    Text("Send replies back", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (session.returns) "Each reply this chat finishes goes to its parent (a sub-agent)" else "Nothing goes back (a side session)",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    )
                }
                Switch(checked = session.returns, onCheckedChange = { viewModel.setReturns(session.id, it) }, enabled = online)
            }
        }
        linked.forEach { l ->
            val (word, ink) = linkWords(l, state.live[l.session.id])
            LinkedRow(state, l.session, l.session.title, if (l.child) l.session.sideLabel ?: "Side" else "Asked by this chat", word to ink, onOpen = { onLeave(); viewModel.openChatFrom(l.session.id) })
        }
        Surface(
            onClick = onSideSession, shape = CARD_SHAPE, color = Color.Transparent, border = BorderStroke(1.dp, colors.outlineVariant), modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.heightIn(min = 46.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text("+ New side session", style = MaterialTheme.typography.labelLarge)
            }
        }
    }

    SheetLabel("Actions", compact = true)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
        val tile: @Composable (Int, String, () -> Unit) -> Unit = { icon, label, onClick -> ActionTile(icon, label, Modifier.weight(1f), onClick) }
        tile(if (session.pinned) R.drawable.ic_unpin_24 else R.drawable.ic_pin_24, if (session.pinned) "Unpin" else "Pin") { viewModel.setPinned(session.id, !session.pinned) }
        tile(R.drawable.ic_web_24, "Watch the browser") { onLeave(); viewModel.openBrowserAt(session.browserTab?.id) }
        // Back to Home with the dot on: leaving the chat first, or the open chat would count as seen again.
        tile(R.drawable.ic_mark_unread_24, "Mark unread") { onLeave(); viewModel.closeSession(); viewModel.markUnread(session.id) }
        tile(R.drawable.ic_close_24, "Archive") { onLeave(); viewModel.archive(session.id) }
        session.routineId?.let { routineId ->
            tile(R.drawable.ic_schedule_24, "Routine") {
                onLeave()
                viewModel.closeSession()
                viewModel.openRoutine(routineId)
            }
        }
    }
    val facts = listOfNotNull(session.agent?.let { "Harness: ${it.label}" }, session.modelUsed?.let { "Last step ran on $it" })
    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
}

/** A solid line of the panel: words on the left, a control or nothing on the right. */
@Composable
private fun PanelRow(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val body: @Composable () -> Unit = {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
    if (onClick == null) Surface(shape = CARD_SHAPE, color = colors.surfaceContainerHighest, modifier = modifier.fillMaxWidth()) { body() }
    else Surface(onClick = onClick, shape = CARD_SHAPE, color = colors.surfaceContainerHighest, modifier = modifier.fillMaxWidth()) { body() }
}

@Composable
private fun LinkedRow(state: UiState, chat: SessionInfo?, title: String, about: String, status: Pair<String, Color>?, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    PanelRow(onClick = onOpen.takeIf { chat != null }) {
        if (chat != null) CrewFace(lookFor(chat.engine, state.engines), faceOf(chat, state.live[chat.id]), 26.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row {
                Text(about + if (status != null) " · " else "", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                status?.let { (word, ink) -> Text(word, style = MaterialTheme.typography.bodySmall, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        if (chat != null) Icon(painterResource(R.drawable.ic_chevron_right_24), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ActionTile(icon: Int, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = modifier) {
        Row(Modifier.heightIn(min = 46.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun linkWords(l: LinkedChat, live: LiveInfo?): Pair<String, Color> = when (l.state) {
    LinkState.NeedsYou -> "needs you" to LocalKrewdColors.current.needs
    LinkState.Working -> ("working" + (live?.steps?.takeIf { it > 0 }?.let { if (it == 1) ", 1 step" else ", $it steps" } ?: "")) to MaterialTheme.colorScheme.primary
    LinkState.Waiting -> "owes this chat a reply" to MaterialTheme.colorScheme.primary
    LinkState.Replied -> "new reply" to MaterialTheme.colorScheme.primary
    LinkState.Quiet -> (if (l.session.status == "error") "stopped with an error" else "active ${ago(l.session.updatedAt)}") to MaterialTheme.colorScheme.onSurfaceVariant
}

private fun parse(iso: String?): Instant? = iso?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

/** "just now", "4 min ago", "3 h ago", "2 days ago". */
internal fun ago(iso: String?, now: Instant = Instant.now()): String {
    val minutes = parse(iso)?.let { Duration.between(it, now).toMinutes() } ?: return "earlier"
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 60 * 24 -> "${minutes / 60} h ago"
        minutes < 60 * 48 -> "1 day ago"
        else -> "${minutes / (60 * 24)} days ago"
    }
}

/** "Started today at 10:42", null when the server does not say. */
internal fun chatStarted(iso: String?, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): String? {
    val at = parse(iso)?.atZone(zone) ?: return null
    val day = when (at.toLocalDate()) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> at.format(DateTimeFormatter.ofPattern(if (at.year == today.year) "d MMM" else "d MMM yyyy"))
    }
    return "Started $day at ${at.format(DateTimeFormatter.ofPattern("H:mm"))}"
}

/** The chat's title, typed by the owner. Once renamed, the agent no longer retitles the chat. */
@Composable
fun ChatRenameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(current, TextRange(0, current.length))) }
    val focus = remember { FocusRequester() }
    val title = value.text.trim()
    val ok = title.isNotEmpty() && title.length <= 200
    val save = { if (ok) onSave(title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename chat") },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.copy(text = it.text.replace('\n', ' ')) },
                singleLine = true,
                label = { Text("Title") },
                isError = title.length > 200,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = save, enabled = ok && title != current) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}
