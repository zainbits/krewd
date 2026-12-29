package app.krewd.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.krewd.Connection
import app.krewd.KrewdType
import app.krewd.KrewdViewModel
import app.krewd.LiveInfo
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.UiState
import app.krewd.constants.ShellDimensions
import app.krewd.data.Approval
import app.krewd.data.NeedItem
import app.krewd.NavTab
import app.krewd.data.HomeProject
import app.krewd.data.PINNED_ROW
import app.krewd.data.PROJECT_SHOWN
import app.krewd.data.Project
import app.krewd.data.Routine
import app.krewd.data.SessionInfo
import app.krewd.data.canHaveProject
import app.krewd.data.homeGroups
import app.krewd.data.projectOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import io.github.zainbits.meniscus.MeniscusNavBarDefaults

/** Height of the floating "Ask Krewd" bar and its gap above the nav bar. */
val ASK_BAR_HEIGHT = 58.dp
val ASK_BAR_GAP = 10.dp

/** Every agent with its face and a short note, for the roster and the pickers. */
fun crewMembers(state: UiState): List<CrewMember> = state.engines.map { engine ->
    val face = faceOfEngine(engine.id, state.sessions, state.live)
    val running = state.sessions.count { it.engine == engine.id && it.status == "running" }
    val note = when {
        face == FaceState.NeedsYou -> "Needs you"
        running == 1 -> "1 running"
        running > 1 -> "$running running"
        else -> "Idle"
    }
    CrewMember(engine, lookFor(engine.id, state.engines), face, note)
}

/**
 * The Krewd tab: who needs you first, then what is running (with what each agent is doing), what runs next,
 * and the rest of the tasks. New tasks start from the "Ask Krewd" bar or by tapping an agent's face.
 */
@Composable
fun TasksScreen(
    state: UiState,
    viewModel: KrewdViewModel,
    padding: PaddingValues,
    listState: androidx.compose.foundation.lazy.LazyListState,
    home: HomeAsk,
    search: HomeSearch,
    onOpenSettings: () -> Unit,
) {
    val ask: (String?) -> Unit = home::open
    var showEarlier by rememberSaveable { mutableStateOf(false) }

    val sessions = state.sessions.filter { !it.archived && !it.manager }
    val online = state.connection is app.krewd.Connection.Online
    LaunchedEffect(online) { if (online) viewModel.loadArchived() }
    val pending = state.approvals.filter { it.pending }
    val signIns = state.secrets.filter { it.pending }
    val questions = state.asks.filter { it.pending }
    val proposals = state.proposals.filter { it.pending }
    var filling by remember { mutableStateOf<String?>(null) }
    val today = LocalDate.now()
    val asking = pending.mapTo(HashSet()) { it.sessionId }
    // Which chat goes where, one place for each (data/Projects.kt).
    val groups = remember(state.sessions, asking, state.projects, today) {
        homeGroups(state.sessions, asking, state.projects) { localDate(it) == today }
    }
    val running = groups.working
    val unread = groups.unread
    val earlier = groups.earlier
    val projectUi = LocalProjectUi.current
    val upcoming = state.routines.filter { it.enabled && it.nextLiveAt != null }.sortedBy { it.nextLiveAt }.take(4)
    val members = crewMembers(state)
    // Needs you cards with a live countdown (a tick every 30 s); what is due soon comes first.
    val now by produceState(java.time.Instant.now()) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            value = java.time.Instant.now()
        }
    }
    val sortedNeeds = NeedItem.sorted(state.needs, now)
    // Snoozed cards fold away under "Snoozed" and do not count as needing you.
    val cards = sortedNeeds.filterNot { it.snoozed(now) }
    val snoozedCards = sortedNeeds.filter { it.snoozed(now) }
    var showSnoozed by rememberSaveable { mutableStateOf(false) }
    val needSwipe = rememberNeedSwipe()
    LaunchedEffect(cards.firstOrNull()?.id) { needSwipe.offerHint(cards.firstOrNull()?.id) }
    val needCalendar = rememberNeedCalendar(state.needs) { item, at -> viewModel.needAction(item, "calendar", at) }
    val needHandlers = remember(viewModel, needCalendar) {
        NeedHandlers(
            open = viewModel::openNeed,
            done = { viewModel.needAction(it, "done") },
            dismiss = { viewModel.needAction(it, "dismissed") },
            snooze = { item, until -> viewModel.needAction(item, "snooze", until) },
            wake = { viewModel.needAction(it, "open") },
            calendar = needCalendar,
        )
    }
    state.needUndo?.let { undo ->
        LaunchedEffect(undo.seq) {
            kotlinx.coroutines.delay(6_000)
            viewModel.needUndoExpired(undo.seq)
        }
    }
    val permissions = rememberAlertPermissions()
    val context = androidx.compose.ui.platform.LocalContext.current
    val ringing by app.krewd.push.AlertCenter.alarm.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.krewd.push.AlertCenter.restore(context) }
    // An alarm or a card to show is on the page itself, not among search results.
    LaunchedEffect(state.focusAlarm, state.focusNeed) { if (state.focusAlarm || state.focusNeed != null) search.close() }
    // Opened from the alarm (its notification or full-screen screen): the card is at the top; scroll there.
    LaunchedEffect(state.focusAlarm) {
        if (!state.focusAlarm) return@LaunchedEffect
        viewModel.focusAlarmDone()
        listState.animateScrollToItem(0)
    }
    var flashNeed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.focusNeed, cards.size, snoozedCards.size) {
        val id = state.focusNeed ?: return@LaunchedEffect
        val active = cards.indexOfFirst { it.id == id }
        val asleep = snoozedCards.indexOfFirst { it.id == id }
        if (active < 0 && asleep < 0) return@LaunchedEffect
        viewModel.focusNeedDone()
        // header, [ringing alarm], hero, [setup banner], [roster], needs title, the cards, the other needs, then
        // the Snoozed fold and its cards
        val before = 2 + (if (ringing != null) 1 else 0) + (if (!permissions.complete) 1 else 0) + (if (members.isNotEmpty()) 1 else 0) + 1
        val at = if (active >= 0) active else {
            showSnoozed = true
            cards.size + proposals.size + signIns.size + questions.size + pending.size + 1 + asleep
        }
        listState.animateScrollToItem(before + at)
        flashNeed = id
        kotlinx.coroutines.delay(1_800)
        if (flashNeed == id) flashNeed = null
    }

    // An open project's line for its chats further up: scrolls to the first of them and points it out.
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    fun jumpTo(chat: String) {
        val needing = pending.indexOfFirst { it.sessionId == chat }
        val busy = running.indexOfFirst { it.id == chat }
        val new = unread.indexOfFirst { it.id == chat }
        // header, [ringing alarm], hero, [setup banner], [roster], needs title and cards, Snoozed, then Working, Waiting, Coming up and Unread
        var at = 2 + (if (ringing != null) 1 else 0) + (if (!permissions.complete) 1 else 0) + (if (members.isNotEmpty()) 1 else 0)
        val others = cards.size + proposals.size + signIns.size + questions.size
        if (others + pending.size > 0 || snoozedCards.isNotEmpty()) at += 1
        at += others
        if (needing >= 0) at += needing else {
            at += pending.size + (if (snoozedCards.isEmpty()) 0 else if (showSnoozed) 1 + snoozedCards.size else 1)
            if (busy >= 0) at += 1 + busy else {
                if (new < 0) return
                at += (if (running.isEmpty()) 0 else 1 + running.size) + (if (state.waits.isEmpty()) 0 else 1 + state.waits.size) + (if (upcoming.isEmpty()) 0 else 2) + 1 + new
            }
        }
        scope.launch {
            listState.animateScrollToItem(at, with(density) { -200.dp.roundToPx() })
            viewModel.flashRow(chat)
        }
    }

    signIns.firstOrNull { it.id == filling }?.let { ask ->
        SecretSheet(ask = ask, viewModel = viewModel, onDismiss = { filling = null })
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Box(Modifier.fillMaxSize()) {
        if (search.query.isNotBlank()) HomeSearchResults(search, state, viewModel, padding) else LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            // The name floats at the top left (the title pill); the connection is part of the page, at its top right.
            item(key = "header") { HomeHeader(state.connection, search, onOpenSettings) }
            ringing?.let { active ->
                val alarm = active.alert
                item(key = "ringing") {
                    RingingAlarmCard(
                        alarm,
                        quiet = active.quiet,
                        onGotIt = {
                            app.krewd.push.AlertCenter.gotIt(context, alarm.id)
                            alarm.needsId?.let(viewModel::focusNeed)
                        },
                        onOpenChat = alarm.sessionId?.let { id -> { viewModel.openSession(id) } },
                    )
                }
            }
            item(key = "hero") {
                Hero(
                    needs = pending.size + signIns.size + questions.size + proposals.size + cards.size,
                    snoozed = snoozedCards.size,
                    working = running.size,
                    waiting = state.waits.size,
                    next = upcoming.firstOrNull(),
                )
            }
            if (!permissions.complete) item(key = "alert-setup") { AlertSetupBanner(onOpen = { viewModel.navigate(NavTab.SETTINGS) }) }
            if (members.isNotEmpty()) item(key = "roster") {
                // How many of each agent's chats are working (or waiting on you): one agent can work in several at once.
                Roster(members, workingOf = { id ->
                    sessions.count { s ->
                        s.engine == id && (s.status == "running" || s.status == "waiting" || pending.any { it.sessionId == s.id })
                    }
                }, onTap = ask)
            }
            val needs = proposals.size + signIns.size + questions.size + pending.size + cards.size
            if (needs > 0 || snoozedCards.isNotEmpty()) item(key = "needs-title") { SectionTitle("Needs you", needs.toString()) }
            if (cards.isNotEmpty()) {
                items(cards.size, key = { "need-" + cards[it].id }) { i ->
                    val card = cards[i]
                    NeedItemCard(
                        item = card,
                        now = now,
                        shape = groupShape(i, cards.size),
                        corner = groupEndCorner(i, cards.size),
                        flash = flashNeed == card.id,
                        handlers = needHandlers,
                        swipe = needSwipe,
                    )
                }
            }
            if (proposals.isNotEmpty()) {
                items(proposals.size, key = { "proposal-" + proposals[it].id }) { i ->
                    val proposal = proposals[i]
                    val from = state.session(proposal.sessionId)
                    ProposalCard(
                        proposal = proposal,
                        chatTitle = from?.title ?: proposal.sessionTitle,
                        look = lookFor(from?.engine, state.engines),
                        onReview = { home.reviewing = proposal.id },
                        onDismiss = { viewModel.dismissProposal(proposal) },
                        onOpenResult = null,
                        shape = groupShape(i, proposals.size),
                    )
                }
            }
            if (signIns.isNotEmpty()) {
                items(signIns.size, key = { "secret-" + signIns[it].id }) { i ->
                    val ask = signIns[i]
                    SecretCard(
                        ask = ask,
                        engineName = sessions.firstOrNull { it.id == ask.sessionId }?.let { s -> state.engine(s.engine)?.name ?: s.engine } ?: "Agent",
                        shape = groupShape(i, signIns.size + pending.size),
                        onFill = { filling = ask.id },
                        onOpen = { viewModel.openSession(ask.sessionId) },
                    )
                }
            }
            if (questions.isNotEmpty()) {
                items(questions.size, key = { "ask-" + questions[it].id }) { i ->
                    val q = questions[i]
                    AskCard(
                        ask = q,
                        viewModel = viewModel,
                        shape = groupShape(i, questions.size),
                        who = sessions.firstOrNull { it.id == q.sessionId }?.let { s -> state.engine(s.engine)?.name ?: s.engine } ?: "Agent",
                        onOpen = { viewModel.openSession(q.sessionId) },
                    )
                }
            }
            if (pending.isNotEmpty()) {
                items(pending.size, key = { "needs-" + pending[it].id }) { i ->
                    val approval = pending[i]
                    val session = sessions.firstOrNull { it.id == approval.sessionId }
                    NeedsCard(
                        approval = approval,
                        session = session,
                        look = lookFor(session?.engine, state.engines),
                        engineName = state.engine(session?.engine)?.name ?: session?.engine ?: "Agent",
                        shape = groupShape(i, pending.size),
                        flash = session != null && state.flashRow == session.id,
                        onDecide = { viewModel.decide(approval, it) },
                        onOpen = { viewModel.openSession(approval.sessionId) },
                    )
                }
            }
            if (snoozedCards.isNotEmpty()) {
                item(key = "snoozed-fold") { SnoozedFold(snoozedCards.size, showSnoozed) { showSnoozed = !showSnoozed } }
                if (showSnoozed) {
                    items(snoozedCards.size, key = { "snoozed-" + snoozedCards[it].id }) { i ->
                        val card = snoozedCards[i]
                        SnoozedNeedRow(card, now, groupShape(i, snoozedCards.size), groupEndCorner(i, snoozedCards.size), needHandlers, needSwipe)
                    }
                }
            }
            if (running.isNotEmpty()) {
                item(key = "working-title") { SectionTitle("Working", running.size.toString()) }
                items(running.size, key = { "run-" + running[it].id }) { i ->
                    val session = running[i]
                    WorkingCard(
                        session = session,
                        live = state.live[session.id],
                        look = lookFor(session.engine, state.engines),
                        engineName = state.engine(session.engine)?.name ?: session.engine,
                        shape = groupShape(i, running.size),
                        corner = groupEndCorner(i, running.size),
                        project = projectOf(session, state.projects),
                        flash = state.flashRow == session.id,
                        viewModel = viewModel,
                    )
                }
            }
            if (state.waits.isNotEmpty()) {
                item(key = "waiting-title") { SectionTitle("Waiting", state.waits.size.toString()) }
                items(state.waits.size, key = { "wait-" + state.waits[it].id }) { i ->
                    val wait = state.waits[i]
                    WaitCard(
                        wait, state.session(wait.sessionId)?.title ?: wait.chat ?: "Untitled", groupShape(i, state.waits.size), now, online,
                        onOpen = { viewModel.openSession(wait.sessionId) }, onCancel = { viewModel.cancelWait(wait) }, onWake = { viewModel.wakeWait(wait) }, onReset = { viewModel.resetWait(wait) },
                    )
                }
            }
            if (upcoming.isNotEmpty()) {
                item(key = "soon-title") { SectionTitle("Coming up", null) }
                item(key = "soon") { ComingUp(upcoming, state, onOpen = viewModel::openRoutine) }
            }
            if (sessions.isEmpty() && state.connection is Connection.Online) {
                item(key = "empty") {
                    Text(
                        "No tasks yet. Tap Ask Krewd below: the task runs on your server with its terminal and browser.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
                    )
                }
            }
            if (unread.isNotEmpty()) {
                item(key = "title-Unread") { SectionTitle("Unread", null) }
                items(unread, key = { "row-" + it.id }) { TaskRowItem(it, state, viewModel, project = projectOf(it, state.projects)) }
            }
            // Pinned and the projects: rows of one group that open to their chats; an opened one stands apart as its own.
            val folds = buildList {
                if (groups.pinned.isNotEmpty()) add(HomeProject(Project(PINNED_ROW, "Pinned"), groups.pinned, emptyList(), 0, 0))
                addAll(groups.projects)
            }
            folds.forEachIndexed { i, fold ->
                val id = fold.project.id
                val open = id in state.folds
                val first = i == 0
                val afterOpen = !first && folds[i - 1].project.id in state.folds
                val lastClosed = !open && (i == folds.lastIndex || folds[i + 1].project.id in state.folds)
                val top = if (first || open || afterOpen) 28.dp else 8.dp
                val bottom = if (lastClosed) 28.dp else 8.dp
                item(key = "fold-$id") {
                    FoldRow(
                        icon = if (id == PINNED_ROW) R.drawable.ic_pin_24 else R.drawable.ic_ph_folder_24, name = fold.project.name,
                        count = fold.count, working = fold.working, unread = fold.unread, open = open, flash = state.flashRow == id,
                        shape = RoundedCornerShape(top, top, bottom, bottom),
                        onToggle = { viewModel.setFold(id, if (open) null else false) },
                        onHold = if (id == PINNED_ROW) null else ({ projectUi.sheet = ProjectSheet.Menu(id) }),
                        modifier = Modifier.animateItem().padding(top = if (first) 22.dp else if (open || afterOpen) 9.dp else 0.dp),
                    )
                }
                if (!open) return@forEachIndexed
                val shown = if (state.folds[id] == true) fold.chats else fold.chats.take(PROJECT_SHOWN)
                val hidden = fold.chats.size - shown.size
                val lines = shown.size + (if (hidden > 0) 1 else 0) + (if (fold.above.isNotEmpty()) 1 else 0)
                items(shown.size, key = { "row-" + shown[it].id }) { n ->
                    TaskRowItem(shown[n], state, viewModel, shape = groupShape(n + 1, lines + 1), corner = groupEndCorner(n + 1, lines + 1), modifier = Modifier.animateItem())
                }
                if (hidden > 0) item(key = "more-$id") {
                    FoldMore("Show $hidden more", groupShape(shown.size + 1, lines + 1), Modifier.animateItem()) { viewModel.setFold(id, true) }
                }
                if (fold.above.isNotEmpty()) item(key = "above-$id") {
                    FoldMore("${fold.aboveWords}, shown above", groupShape(lines, lines + 1), Modifier.animateItem(), up = true) { jumpTo(fold.above.first().id) }
                }
            }
            if (groups.today.isNotEmpty()) {
                item(key = "title-Today") { SectionTitle("Today", null, Modifier.animateItem()) }
                items(groups.today, key = { "row-" + it.id }) { TaskRowItem(it, state, viewModel, modifier = Modifier.animateItem()) }
            }
            if (earlier.isNotEmpty()) {
                if (showEarlier) {
                    item(key = "title-Earlier") { SectionTitle("Earlier", earlier.size.toString()) }
                    items(earlier, key = { "row-" + it.id }) { TaskRowItem(it, state, viewModel, modifier = Modifier.animateItem()) }
                } else {
                    item(key = "more") {
                        Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                            TextButton(onClick = { showEarlier = true }) {
                                Text(if (earlier.size == 1) "1 earlier task" else "${earlier.size} earlier tasks")
                            }
                        }
                    }
                }
            }
            // Archived chats live on Settings > Chats & storage; a quiet link to them ends the list.
            val archivedCount = state.archived?.size ?: 0
            if (archivedCount > 0) {
                item(key = "archived-link") {
                    Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = { viewModel.openChatsStorage() }) { Text("Archived ($archivedCount)") }
                    }
                }
            }
        }

        // The Ask Krewd bar ([HomeAskBar], drawn by the shell outside the glass source so it can be glass) floats
        // above the nav bar; rows scroll full bleed behind both.
        val navRoom = MeniscusNavBarDefaults.BottomGap + MeniscusNavBarDefaults.Height
        // Undo for a card just marked Done or dismissed, above the Ask Krewd bar.
        androidx.compose.animation.AnimatedVisibility(
            visible = state.needUndo != null,
            enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically { it / 2 },
            exit = androidx.compose.animation.fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = 16.dp, end = 16.dp, bottom = navRoom + ASK_BAR_GAP + ASK_BAR_HEIGHT + 10.dp),
        ) {
            var shown by remember { mutableStateOf(state.needUndo) }
            state.needUndo?.let { shown = it }
            shown?.let { undo -> NeedUndoBar(undo.item.title, undo.action, onUndo = viewModel::undoNeed) }
        }
        // Transparent shield over the dock: taps on the gaps around the bar and nav bar must not reach rows behind;
        // drags still pass through, so the list scrolls from there.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .height(navRoom + ASK_BAR_GAP + ASK_BAR_HEIGHT)
                .pointerInput(Unit) { detectTapGestures { } },
        )
    }
    }
}

private fun localDate(iso: String): LocalDate? =
    runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate() }.getOrNull()

/** Rounded at the ends of a group, tight in the middle (Material 3 Expressive lists). */
/** The larger right-hand corner of [groupShape], for the swipe's shape behind the card. */
internal fun groupEndCorner(i: Int, n: Int): Dp = if (i == 0 || i == n - 1) 28.dp else 8.dp

internal fun groupShape(i: Int, n: Int): RoundedCornerShape {
    val top = if (i == 0) 28.dp else 8.dp
    val bottom = if (i == n - 1) 28.dp else 8.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

/** The top of the page, level with the floating title: the connection (tap for Settings) and the search icon at the right. */
@Composable
private fun HomeHeader(connection: Connection, search: HomeSearch, onOpenSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(ShellDimensions.TITLE_PILL_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f))
        // The open search ([HomeSearchBar]) covers this row.
        if (search.open) return@Row
        // A flat pill that stretches like the rest (it is part of the page, so not glass).
        KrewdPill(onClick = onOpenSettings, glass = false, height = 36.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
            Box(Modifier.padding(horizontal = 12.dp)) { ConnectionDot(connection) }
        }
        Spacer(Modifier.width(8.dp))
        KrewdIconPill(
            onClick = search::start, icon = R.drawable.ic_ph_magnifying_glass_24, contentDescription = "Search chats",
            glass = false, size = SEARCH_ICON_SIZE, iconSize = 18.dp, color = MaterialTheme.colorScheme.surfaceContainer,
        )
    }
    if (connection is Connection.Offline || connection is Connection.NoNetwork) {
        Text(
            if (connection is Connection.Offline) "Can't reach Krewd: ${connection.reason}" else "This phone has no network",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = 6.dp, top = 6.dp),
        )
    }
}

/** The headline: how many need you, or how many are working, or all clear. */
@Composable
private fun Hero(needs: Int, snoozed: Int, working: Int, waiting: Int, next: Routine?) {
    val krewd = LocalKrewdColors.current
    val headline = buildAnnotatedString {
        when {
            needs > 0 -> { withStyle(SpanStyle(color = krewd.needs)) { append("$needs") }; append(" need you") }
            working > 0 -> { withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary)) { append("$working") }; append(" working") }
            else -> append("All clear")
        }
    }
    val sub = listOfNotNull(
        if (needs > 0 && working > 0) "$working working" else null,
        if (needs == 0 && working > 0) "Nothing needs you" else null,
        if (needs == 0 && working == 0 && waiting == 0) "Nothing running" else null,
        if (waiting > 0) "$waiting waiting" else null,
        if (snoozed > 0) "$snoozed snoozed" else null,
        next?.let { "${it.title.lowercase().replaceFirstChar { c -> c.uppercase() }} at ${shortTime(it.nextLiveAt)}" },
    ).joinToString(" · ")
    Column(Modifier.padding(start = 6.dp, end = 6.dp, top = 22.dp, bottom = 4.dp)) {
        Text(
            headline,
            fontFamily = KrewdType.hero,
            lineHeight = 54.sp,
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 32.sp, maxFontSize = 56.sp),
            modifier = Modifier.semantics { heading() },
        )
        if (sub.isNotBlank()) {
            Text(sub, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** The krewd: each agent's face acts out what it is doing. Tap a face to give that agent a task. */
@Composable
private fun Roster(members: List<CrewMember>, workingOf: (String) -> Int, onTap: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 18.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        members.forEach { m ->
            val working = workingOf(m.engine.id)
            // The count is in the needs colour while one of them waits on you, else in the primary colour.
            val needsYou = m.state == FaceState.NeedsYou
            Column(
                Modifier.width(98.dp).clip(RoundedCornerShape(20.dp)).clickable { onTap(m.engine.id) }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box {
                    CrewFace(m.look, m.state, 62.dp, description = "${m.engine.name}, ${m.state.label}. Tap to give it a task.")
                    if (working > 0) {
                        Box(
                            Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-2).dp).size(22.dp)
                                .background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp)
                                .background(if (needsYou) LocalKrewdColors.current.needs else MaterialTheme.colorScheme.primary, CircleShape)
                                .semantics { contentDescription = if (working == 1) "1 chat working" else "$working chats working" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("$working", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                                color = if (needsYou) LocalKrewdColors.current.onNeeds else MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }
                Text(m.engine.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                Text(
                    if (m.state == FaceState.NeedsYou) "Needs you" else m.state.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (m.state == FaceState.NeedsYou) LocalKrewdColors.current.needs else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun SectionTitle(text: String, count: String?, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 22.dp, bottom = 7.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).semantics { heading() })
        if (count != null) Text(count, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.outline)
    }
}

/** A permission prompt from an agent, answered right here with the agent's own choices. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NeedsCard(
    approval: Approval,
    session: SessionInfo?,
    look: KrewdLook,
    engineName: String,
    shape: RoundedCornerShape,
    flash: Boolean,
    onDecide: (String) -> Unit,
    onOpen: () -> Unit,
) {
    val krewd = LocalKrewdColors.current
    Surface(onClick = onOpen, shape = shape, color = rowColor(flash), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 18.dp, end = 16.dp, top = 15.dp, bottom = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrewFace(look, FaceState.NeedsYou, 22.dp)
                Text(
                    listOfNotNull(engineName, session?.title).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                session?.let { Text(shortAge(it.updatedAt), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline) }
            }
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Column(Modifier.padding(horizontal = 13.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(approval.title, style = MaterialTheme.typography.bodyLarge)
                    approval.input?.takeIf { it.isNotBlank() && it != approval.title }?.let {
                        Text(it, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = krewd.needs, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Deny-type choices first and quiet, the allow choices last and bright.
                approval.options.sortedBy { it.allows }.forEach { option ->
                    if (option.allows) {
                        Button(
                            onClick = { onDecide(option.id) },
                            colors = ButtonDefaults.buttonColors(containerColor = krewd.needs, contentColor = krewd.onNeeds),
                        ) { Text(option.name, fontWeight = FontWeight.SemiBold) }
                    } else {
                        FilledTonalButton(onClick = { onDecide(option.id) }) { Text(option.name) }
                    }
                }
            }
        }
    }
}

/** A running task: the agent's face and what it is doing now, the time and steps so far, and its browser tab. */
@Composable
private fun WorkingCard(
    session: SessionInfo, live: LiveInfo?, look: KrewdLook, engineName: String, shape: RoundedCornerShape, corner: Dp,
    project: Project?, flash: Boolean, viewModel: KrewdViewModel,
) {
    val face = faceOf(session, live)
    val ui = LocalProjectUi.current
    SwipeToPinOrDelete(session, viewModel, corner) {
        HoldSurface(shape, rowColor(flash), null, onClick = { viewModel.openSession(session.id) }, onLongClick = { ui.sheet = ProjectSheet.Chat(session.id) }) {
            Row(Modifier.padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CrewFace(look, face, 22.dp)
                        Text(
                            live?.activity ?: "Working",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (session.pinned) {
                            Icon(painterResource(R.drawable.ic_pin_24), contentDescription = "Pinned", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                        }
                        Text(session.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        session.sideLabel?.let { SideTag(it) }
                        if (session.waitingOn.isNotEmpty()) SideTag("waiting on ${session.waitingOn.size}")
                    }
                    session.parentId?.let { pid ->
                        ParentLine(viewModel.state.value.session(pid)?.title ?: session.parentTitle ?: "Parent chat")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(engineName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                        if (live != null) {
                            Text("·", color = MaterialTheme.colorScheme.outline)
                            Elapsed(live.since)
                            if (live.steps > 0) {
                                Text("·", color = MaterialTheme.colorScheme.outline)
                                Text(if (live.steps == 1) "1 step" else "${live.steps} steps", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                        if (project != null) {
                            Text("·", color = MaterialTheme.colorScheme.outline)
                            ProjectTag(project, Modifier.weight(1f, fill = false))
                        }
                    }
                }
                session.browserTab?.id?.takeIf { it.isNotEmpty() }?.let { tabId ->
                    Spacer(Modifier.width(14.dp))
                    TabStill(tabId, session.browserTab?.host ?: "", viewModel, Modifier.size(width = 96.dp, height = 120.dp))
                }
            }
        }
    }
}

/** Minutes and seconds since [since], ticking. */
@Composable
fun Elapsed(since: Long, color: Color = MaterialTheme.colorScheme.outline) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val s = ((now - since) / 1000).coerceAtLeast(0)
    Text(
        if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60),
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
        color = color,
    )
}

/** A still of the agent's browser tab, refreshed every few seconds while the card is on screen. */
@Composable
private fun TabStill(tabId: String, host: String, viewModel: KrewdViewModel, modifier: Modifier = Modifier) {
    var still by remember(tabId) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(tabId) {
        while (true) {
            viewModel.tabSnapshot(tabId)?.let { still = it }
            delay(4_000)
        }
    }
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        val image = still
        if (image != null) {
            Image(image, contentDescription = "The agent's tab: $host", contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                host.ifBlank { "Browser" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                modifier = Modifier.align(Alignment.Center).padding(8.dp),
            )
        }
        Row(
            Modifier.align(Alignment.TopStart).padding(6.dp).background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.size(6.dp).background(Color(0xFFFF5A5A), CircleShape))
            Text("LIVE", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ComingUp(routines: List<Routine>, state: UiState, onOpen: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        routines.forEach { r ->
            Surface(onClick = { onOpen(r.id) }, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.widthIn(min = 160.dp, max = 220.dp).padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(shortTime(r.nextLiveAt), fontFamily = KrewdType.number, fontSize = 26.sp)
                    Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    Text(
                        listOfNotNull(state.engine(r.engine)?.name, dayOf(r.nextLiveAt)).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    // Firings skipped before the next real run: "Skipping 16:00, 19:00".
                    val skipped = r.upcoming.filter { it.skipped && (r.nextLiveAt == null || it.at < r.nextLiveAt) }
                    if (skipped.isNotEmpty()) {
                        Text(
                            "Skipping " + skipped.take(3).joinToString(", ") { shortTime(it.at) } + if (skipped.size > 3) " +${skipped.size - 3}" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun zoned(iso: String?) = iso?.let { runCatching { OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()) }.getOrNull() }

/** "8:30" for a time. */
private fun shortTime(iso: String?): String = zoned(iso)?.format(DateTimeFormatter.ofPattern("H:mm")) ?: ""

/** "today", "tomorrow" or "Mon 17 Nov". */
private fun dayOf(iso: String?): String? {
    val t = zoned(iso) ?: return null
    val today = LocalDate.now()
    return when (t.toLocalDate()) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> t.format(DateTimeFormatter.ofPattern("EEE d MMM"))
    }
}

/**
 * Whether the new-task sheet is open on the Krewd tab, and for which agent or proposal; shared with its [HomeAskBar].
 * [KrewdApp] draws the sheet, outside the tab's glass source.
 */
@Stable
class HomeAsk(asking: Boolean = false, engine: String? = null, reviewing: String? = null) {
    var asking by mutableStateOf(asking)
    var engine by mutableStateOf(engine)
    /** The proposal being reviewed, by its id. */
    var reviewing by mutableStateOf(reviewing)

    fun open(engine: String?) {
        this.engine = engine
        asking = true
    }
}

@Composable
fun rememberHomeAsk(): HomeAsk = rememberSaveable(
    saver = listSaver(
        save = { listOf(it.asking, it.engine.orEmpty(), it.reviewing.orEmpty()) },
        restore = { HomeAsk(it[0] as Boolean, (it[1] as String).ifEmpty { null }, (it[2] as String).ifEmpty { null }) },
    ),
) { HomeAsk() }

/** The Krewd tab's floating "Ask Krewd" bar, above the nav bar: glass over the tasks scrolling behind it. */
@Composable
fun BoxScope.HomeAskBar(state: UiState, viewModel: KrewdViewModel, home: HomeAsk) {
    val navRoom = MeniscusNavBarDefaults.BottomGap + MeniscusNavBarDefaults.Height
    val look = lookFor(viewModel.lastEngine() ?: state.engines.firstOrNull { it.isDefault }?.id, state.engines)
    val text = state.newTaskText
    KrewdPill(
        onClick = { home.open(null) },
        height = ASK_BAR_HEIGHT,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = MeniscusNavBarDefaults.SideMargin, end = MeniscusNavBarDefaults.SideMargin, bottom = navRoom + ASK_BAR_GAP)
            .fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CrewFace(look, FaceState.Idle, 38.dp, description = null)
            Text(
                text.ifBlank { "Ask Krewd…" },
                style = MaterialTheme.typography.bodyLarge,
                // The content colour follows the glass (light or dark over what scrolls behind it).
                color = if (text.isBlank()) LocalContentColor.current.copy(alpha = 0.7f) else LocalContentColor.current,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // Files waiting in the new task (shared from other apps, or picked and not sent yet).
            val files = state.draft(app.krewd.NEW_DRAFT).size
            if (files > 0) {
                Row(
                    Modifier.padding(end = 8.dp).semantics(mergeDescendants = true) { contentDescription = if (files == 1) "1 file attached" else "$files files attached" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_attach_24), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(files.toString(), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * A finished or idle task, with swipe left for Project, Pin and Delete, swipe right for Mark read (or unread), and all
 * of them on a hold. [project]: named on a row that shows outside it. [shape] and [corner]: as part of a group.
 */
@Composable
internal fun TaskRowItem(
    session: SessionInfo, state: UiState, viewModel: KrewdViewModel, modifier: Modifier = Modifier, project: Project? = null,
    shape: RoundedCornerShape? = null, corner: Dp = ShellDimensions.CARD_CORNER, onOpen: (String) -> Unit = viewModel::openSession,
) {
    val ui = LocalProjectUi.current
    Box(if (shape != null) modifier else modifier.padding(vertical = 2.dp)) {
        SwipeToPinOrDelete(session, viewModel, corner) {
            TaskRow(
                session, lookFor(session.engine, state.engines), onClick = { onOpen(session.id) },
                parentTitle = session.parentId?.let { state.session(it)?.title ?: session.parentTitle },
                project = project, shape = shape ?: RoundedCornerShape(ShellDimensions.CARD_CORNER), flash = state.flashRow == session.id,
                onHold = { ui.sheet = ProjectSheet.Chat(session.id) },
            )
        }
    }
}

/**
 * Swipe left for Project, Pin and Delete on idle rows; on working cards the last drop is Stop instead (no confirm, the
 * chat stays). A working task pinned now stays in Working while it runs and shows under Pinned once it stops.
 * Idle rows also swipe right for one drop: Mark read on an unread chat (it moves out of Unread), else Mark unread.
 */
@Composable
private fun SwipeToPinOrDelete(session: SessionInfo, viewModel: KrewdViewModel, corner: Dp = ShellDimensions.CARD_CORNER, content: @Composable () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var close by remember { mutableStateOf<() -> Unit>({}) }
    val ui = LocalProjectUi.current
    val projects by remember(viewModel) { viewModel.state.map { it.projects }.distinctUntilChanged() }.collectAsStateWithLifecycle(viewModel.state.value.projects)
    val working = session.status == "running" || session.status == "waiting"
    LiquidSwipeReveal(
        pinned = session.pinned,
        onPin = { closeReveal -> closeReveal(); viewModel.setPinned(session.id, !session.pinned) },
        onDelete = { closeReveal ->
            if (working) { closeReveal(); viewModel.stopSession(session.id) } else { close = closeReveal; confirm = true }
        },
        onProject = if (canHaveProject(session, projects)) ({ closeReveal -> closeReveal(); ui.sheet = ProjectSheet.Pick(session.id) }) else null,
        pinIcon = if (session.pinned) R.drawable.ic_unpin_24 else R.drawable.ic_pin_24,
        deleteIcon = if (working) R.drawable.ic_stop_24 else R.drawable.ic_delete_24,
        deleteLabel = if (working) "Stop" else "Delete",
        cardCorner = corner,
        startActions = if (working) emptyList() else listOf(
            SwipeAction(
                if (session.unread) "Mark read" else "Mark unread",
                if (session.unread) R.drawable.ic_mark_read_24 else R.drawable.ic_mark_unread_24,
                MaterialTheme.colorScheme.primary,
            ) { closeReveal ->
                closeReveal()
                if (session.unread) viewModel.markRead(session.id) else viewModel.markUnread(session.id)
            },
        ),
        content = content,
    )
    if (confirm) DeleteChatDialog(session, onDismiss = { confirm = false; close() }) { confirm = false; viewModel.deleteSession(session.id) }
}

@Composable
internal fun TaskRow(
    session: SessionInfo, look: KrewdLook, onClick: () -> Unit, parentTitle: String? = null, project: Project? = null,
    shape: RoundedCornerShape = RoundedCornerShape(ShellDimensions.CARD_CORNER), flash: Boolean = false, onHold: (() -> Unit)? = null,
) {
    HoldSurface(shape, rowColor(flash), null, onClick = onClick, onLongClick = onHold) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CrewFace(look, faceOf(session, null), 30.dp, animate = false)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (session.routineId != null) {
                        Icon(painterResource(R.drawable.ic_schedule_24), contentDescription = "Routine chat", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                    }
                    if (session.pinned) {
                        Icon(painterResource(R.drawable.ic_pin_24), contentDescription = "Pinned", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                    }
                    Text(
                        session.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (session.unread) FontWeight.Bold else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    session.sideLabel?.let { SideTag(it) }
                    if (session.waitingOn.isNotEmpty()) SideTag("waiting on ${session.waitingOn.size}")
                }
                if (parentTitle != null) ParentLine(parentTitle)
                if (session.lastText.isNotBlank() || project != null) {
                    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (project != null) ProjectTag(project)
                        if (project != null && session.lastText.isNotBlank()) Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        Text(
                            plainPreview(session.lastText),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (session.unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    shortAge(session.updatedAt),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (session.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                )
                if (session.unread) UnreadDot()
            }
        }
    }
}

/** A new reply not seen yet. */
@Composable
private fun UnreadDot() {
    Box(
        Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .semantics { contentDescription = "Unread reply" },
    )
}

/** "↳ parent title" under a side session's title. Only says whose it is: a tap is the row's (the parent opens from inside the chat). */
@Composable
private fun ParentLine(title: String) {
    Text(
        "↳ $title",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.outline,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 2.dp),
    )
}

/** A one-line preview of an agent's Markdown reply: link text without its address, no emphasis or code marks. */
internal fun plainPreview(text: String): String = text
    .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
    .replace(Regex("""(\*\*|__|`)"""), "")
    .replace(Regex("""(?m)^\s*(#+|[-*]|\d+\.)\s+"""), "")
    .replace(Regex("""\s+"""), " ")
    .trim()
