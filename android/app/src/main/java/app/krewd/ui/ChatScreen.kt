package app.krewd.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.activity.compose.BackHandler
import androidx.compose.material3.LocalContentColor
import io.github.zainbits.cohesion.GlassBackdrop
import io.github.zainbits.vitreous.GlassShape
import io.github.zainbits.cohesion.glassSource
import io.github.zainbits.cohesion.rememberGlassBackdrop
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import app.krewd.data.NamedChatsItem
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.krewd.Connection
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.LifecycleStartEffect
import app.krewd.data.Pip
import app.krewd.KrewdViewModel
import app.krewd.LiveInfo
import app.krewd.R
import app.krewd.UiState
import app.krewd.constants.ShellDimensions
import app.krewd.data.AgentCommand
import app.krewd.data.ApprovalItem
import app.krewd.data.ChatItem
import app.krewd.data.ChatRef
import app.krewd.data.CardsItem
import app.krewd.data.FilesItem
import app.krewd.data.LinkItem
import app.krewd.data.Proposal
import app.krewd.data.ProposalItem
import app.krewd.data.AskItem
import app.krewd.voice.Voice
import app.krewd.data.ReplyNote
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import app.krewd.data.NoticeItem
import app.krewd.data.PendingFile
import app.krewd.data.Refs
import app.krewd.data.editKey
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.key
import app.krewd.data.ImageRef
import app.krewd.data.PlanItem
import app.krewd.data.SwitchItem
import app.krewd.data.TextItem
import app.krewd.data.sentText
import app.krewd.data.ToolItem
import app.krewd.data.WorkItem
import app.krewd.data.ChangesItem
import app.krewd.data.SessionInfo
import app.krewd.data.groupWork
import app.krewd.data.linkedChats
import app.krewd.data.linkedSummary
import app.krewd.data.showsDiff
import app.krewd.data.UserItem
import app.krewd.data.Attachment
import androidx.compose.ui.unit.Dp

@Composable
fun ChatScreen(state: UiState, viewModel: KrewdViewModel, boardUi: BoardUi = remember { BoardUi() }) {
    val session = state.openSession
    // On the board: the card this is the chat of, and the heavy card that changes to it would wait for.
    val card = state.cardOfChat(session?.id)
    val heavy = state.heavyBefore(card)
    var deletingCard by remember(state.openSessionId) { mutableStateOf(false) }
    // One scroll state per chat. The list is laid out bottom-up (reverseLayout), newest row first, so a chat
    // opens on its last message with no scrolling, and new output stays in view while you are at the bottom.
    val listState = remember(state.openSessionId) { LazyListState() }
    val all = state.timeline + (session?.let { viewModel.localRows(it.id) } ?: emptyList())
    // The owner's messages queued for the running turn are not in the chat yet: they wait above the composer, from
    // the moment they are sent (a queued message still in the outbox too). Steered ones go straight into the chat.
    val waiting = all.filter {
        it is UserItem && it.purpose == null && (
            if (it.messageId != null) it.waits && it.undelivered
            else it.delivery == "queue" && it.state != "failed"
        )
    }
        .map { it as UserItem }
    val items = if (waiting.isEmpty()) all else all.filter { it !in waiting }
    // What is drawn: each run of tool calls is one row (groupWork). The rest of this screen reads `items`.
    val shown = remember(items) { groupWork(items) }
    // Edits waiting for the owner's OK: the approval card under them shows the change, so the edit's own card folds.
    val awaiting = remember(items) { items.mapNotNullTo(HashSet()) { (it as? ApprovalItem)?.approval?.takeIf { a -> a.pending }?.toolKey } }
    val rows = shown.asReversed()
    val busy = session?.isBusy == true
    // The chat agent's own commands and skills: suggested in the composer, shown as pills in messages.
    val commands = session?.let { s -> s.commands.ifEmpty { state.engine(s.engine)?.commands.orEmpty() } }.orEmpty()
    val rowCount = items.size
    val lastLength = (items.lastOrNull() as? TextItem)?.text?.length ?: 0

    // Opened from a routine's run: scroll to the message that started that run, once it is loaded.
    val focusIndex = state.chatFocus?.let { key -> rows.indexOfFirst { it.key == key }.takeIf { it >= 0 } }
    LaunchedEffect(focusIndex) {
        if (focusIndex != null) {
            // The run's message sits at the top of the screen, its reply below it.
            listState.scrollToItem(focusIndex)
            viewModel.focusDone()
        }
    }

    // Follow the newest output while you are at the bottom; leave the list alone once you scroll up to read.
    // Only your own scrolling (drag, fling, a jump) decides it: rows and text arriving never do, so a reply that
    // streams in below you does not pull you back down. Scroll to the bottom again and it follows again.
    // Back from the browser: the chat opens where the owner left it, once that row is loaded.
    var returning by remember(listState) { mutableStateOf(viewModel.chatPlace(state.openSessionId)) }
    var follow by remember(listState) { mutableStateOf(returning == null) }
    DisposableEffect(listState) {
        val read = {
            if (follow) null
            else listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
                ?.let { KrewdViewModel.ChatPlace(it.key, listState.firstVisibleItemScrollOffset) }
        }
        viewModel.readChatPlace = read
        onDispose { if (viewModel.readChatPlace === read) viewModel.readChatPlace = null }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to !listState.canScrollBackward }
            .collect { (scrolling, atBottom) -> if (scrolling) follow = atBottom }
    }
    // Sending a message takes you down to it.
    val lastKey = items.lastOrNull()?.key
    LaunchedEffect(lastKey) { if (returning == null && items.lastOrNull() is UserItem) follow = true }
    LaunchedEffect(rowCount, lastLength) {
        if (rowCount == 0 || state.chatFocus != null) return@LaunchedEffect
        if (follow) listState.scrollToItem(0)
    }
    LaunchedEffect(returning, rows.size, state.timelineLoading) {
        val place = returning ?: return@LaunchedEffect
        val row = rows.indexOfFirst { it.key == place.row }
        if (row >= 0) listState.requestScrollToItem(state.secrets.count { it.pending && it.sessionId == session?.id } + row, place.offset)
        else if (state.timelineLoading || rows.isEmpty()) return@LaunchedEffect
        else follow = true
        returning = null
    }
    // The reply streaming in now. While you are scrolled up, replies hold back new text (nothing grows, so nothing
    // you read moves) and go on from there once you are back at the bottom.
    val liveKey = (items.lastOrNull() as? TextItem)?.takeIf { busy && !it.isThought }?.key
    val liveReply = remember(listState, liveKey) { LiveReply(liveKey) { !follow } }

    val bars = WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues()
    // How a message sent during a turn goes. Steer where the agent supports it, otherwise queue.
    val steering = session?.let { state.engine(it.engine)?.steering } == true
    var delivery by rememberSaveable(steering) { mutableStateOf(if (steering) Delivery.Steer else Delivery.Queue) }
    var deliveryOpen by remember(state.openSessionId) { mutableStateOf(false) }
    // The composer's + menu (Camera, Attach files).
    var addOpen by remember(state.openSessionId) { mutableStateOf(false) }
    // What the + menu's options open (the file picker, the camera), set by the composer below.
    val addActions = remember { AddActions() }
    // A handed-back file whose full name shows in a card by its chip (long press).
    var peek by remember(state.openSessionId) { mutableStateOf<Pair<Attachment, androidx.compose.ui.geometry.Rect>?>(null) }
    val showPeek = remember { { f: Attachment, r: androidx.compose.ui.geometry.Rect -> peek = f to r } }
    val filePlayer = rememberFilePlayer(state.openSessionId, viewModel::playSource, viewModel::toast)
    // This chat's sign-in requests, at the bottom of the chat (also under Needs you on the Krewd tab).
    val signIns = state.secrets.filter { it.pending && it.sessionId == session?.id }
    var filling by remember(state.openSessionId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var reviewing by remember(state.openSessionId) { mutableStateOf<String?>(null) }
    var sideOpen by rememberSaveable(state.openSessionId) { mutableStateOf(false) }
    var renaming by remember(state.openSessionId) { mutableStateOf(false) }
    // The page with all of this chat's files, over the chat.
    var filesOpen by rememberSaveable(state.openSessionId) { mutableStateOf(false) }
    val known: (String) -> Boolean = { id -> state.session(id) != null || state.archived.orEmpty().any { it.id == id } }
    // Chat ids in replies show as their titles (ChatLinks.kt): the titles the phone knows, then the ones the server
    // sent with the reply (a chat this phone has not listed, such as an archived one).
    val named = remember(state.timeline) {
        state.timeline.filterIsInstance<NamedChatsItem>().flatMap { it.chats }.associate { it.id to it.title }
    }
    val chatTitle: (String) -> String? = { id -> state.session(id)?.title ?: state.archived.orEmpty().firstOrNull { it.id == id }?.title ?: named[id] }
    val chatLook: (String) -> KrewdLook? = { id ->
        (state.session(id) ?: state.archived.orEmpty().firstOrNull { it.id == id })?.let { lookFor(it.engine, state.engines) }
    }
    val systemUris = LocalUriHandler.current
    val imageViewer = LocalImageViewer.current
    val uris = remember(systemUris, viewModel, imageViewer) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val chat = chatLinkId(uri)
                when {
                    chat != null -> viewModel.openChatFrom(chat)
                    viewModel.imagePath(uri) != null -> imageViewer?.open?.invoke(listOf(ImageRef.Handed(viewModel.imagePath(uri)!!)), 0)
                    viewModel.previewPath(uri) != null -> viewModel.openPreview(viewModel.previewPath(uri)!!)
                    else -> systemUris.openUri(uri)
                }
            }
        }
    }
    val handed = remember(viewModel, filePlayer, imageViewer) {
        HandedHost(viewModel, filePlayer, pictures = { imageViewer?.open?.invoke(listOf(ImageRef.Handed(it)), 0) }, showAll = { filesOpen = true })
    }
    // The linked chats: all of them under This chat, those doing something as a pill over the message box.
    val linked = remember(session, state.sessions) { session?.let { linkedChats(it, state.sessions) }.orEmpty() }
    val linkedNow = remember(linked) { linkedSummary(linked) }
    val parentTitle = session?.parentId?.let { state.session(it)?.title ?: session.parentTitle ?: "Parent chat" }

    // Margin notes (MarginNotes.kt): replies to parts of the agent's messages, waiting for the next message.
    // While a waiting message is edited here, the composer and the notes are that edit's own draft; the chat's stay.
    val editing = session?.let { state.edits[it.id] }
    val edited = editing?.let { e -> waiting.firstOrNull { it.messageId == e.messageId } }
    val draftKey = if (session != null && edited != null) editKey(session.id) else session?.id.orEmpty()
    val notes = state.notesOf(draftKey)
    // How much of the screen the message box takes, and what it goes back to when it was minimised.
    var boxSize by rememberSaveable(draftKey) { mutableStateOf(BoxSize.Auto) }
    var boxBefore by rememberSaveable(draftKey) { mutableStateOf(BoxSize.Auto) }
    // Minimised box opened again: the keyboard comes with it.
    var boxReopened by remember(draftKey) { mutableStateOf(false) }
    val full = boxSize == BoxSize.Full
    BackHandler(enabled = full) { boxSize = BoxSize.Auto }
    // The keyboard or the bottom panel, one at a time in the same room under the box (BottomSlot.kt).
    val slot = rememberBottomSlot(viewModel)
    val plan = rememberChatPlan(state, viewModel, slot.panel)
    val message = remember { RefFieldHandle() }
    slot.openKeyboard = message::takeKeyboard
    slot.dialogOpen = renaming
    LaunchedEffect(state.openSessionId) { slot.close() }
    val room = remember(listState) { BoxRoom(listState) { follow } }
    BoxRoomEffects(room, listState, full, onEnd = { follow = true })
    val chatTop = rememberChatTop(state.openSessionId, listState)
    LaunchedEffect(chatTop, slot.inUse, full) { chatTop.write(slot.inUse || full) }
    // Where the box's row of buttons starts: cards open over it while the box is at full height.
    val rowTop = remember { mutableIntStateOf(0) }
    var flashPart by remember(state.openSessionId) { mutableStateOf<String?>(null) }
    var focusNote by remember(draftKey) { mutableStateOf<Int?>(null) }
    // Where the caret is, or last was: a margin note's field ([ReplyNote.key], and its place in that text) or, null,
    // the composer. A picked file goes there; kept over the picker or camera, even when Android closes the app meanwhile.
    var caretNote by rememberSaveable(draftKey) { mutableStateOf<String?>(null) }
    var caretAt by rememberSaveable(draftKey) { mutableStateOf(0) }
    val context = LocalContext.current
    val addNote: (String, String) -> Unit = { ref, quote ->
        session?.let {
            viewModel.addNote(draftKey, quote, ref)?.let {
                focusNote = it - 1
                boxSize = BoxSize.Auto
            }
        }
    }
    val jump: (ReplyNote) -> Unit = jump@{ note ->
        val key = note.itemKey ?: return@jump
        val row = rows.indexOfFirst { it.key == key }
        if (row < 0) {
            Toast.makeText(context, "That part is no longer in this chat", Toast.LENGTH_SHORT).show()
            return@jump
        }
        scope.launch {
            listState.animateScrollToItem(signIns.size + row)
            flashPart = note.ref
            delay(1_600)
            if (flashPart == note.ref) flashPart = null
        }
    }
    val noteHooks = NoteHooks(
        swipe = state.swipeToNote,
        marks = notes.withIndex().filter { it.value.ref != null }.groupBy({ it.value.ref!! }, { it.index + 1 }),
        flash = flashPart,
        onNote = addNote,
        onSelectionNote = { itemKey, text, quote ->
            // The part the words are in, so the note shows there; words across parts note the whole reply.
            val words = quote.replace(Regex("\\s+"), " ").trim()
            // An item's text holds its nested items' too: of the first part that has the words, the deepest inside it.
            val holding = markdownBlocks(text).filter { (_, plain) -> plain.replace(Regex("\\s+"), " ").contains(words) }.map { it.first }
            val first = holding.firstOrNull()
            val block = first?.let { top -> holding.filter { it == top || it.startsWith("$top.") }.maxBy { id -> id.count { it == '.' } } }
            addNote(if (block != null) "$itemKey#$block" else itemKey, quote)
        },
    )
    // Liquid glass (Vitreous), in three layers, so higher glass shows the glass under it: the chat
    // ([backdrop]: what the title and go-to-latest show), the floating layer over it ([floatBackdrop]: the chat plus
    // the title and go-to-latest; what the composer shows), and the
    // composer's layer ([composerBackdrop]: all of that plus the composer; what the cards over it show). While the
    // browser picture-in-picture drops under the glass, it gets a layer of its own between the chat and the floating
    // layer ([pipBackdrop]), so the glass over it shows the page instead of the chat behind it.
    val backdrop = rememberGlassBackdrop()
    val pipBackdrop = rememberGlassBackdrop()
    val floatBackdrop = rememberGlassBackdrop()
    val composerBackdrop = rememberGlassBackdrop()
    val glassOn = LocalKrewdGlass.current.on
    val pip = state.pip(session)
    val pipTab = pip?.tab
    val pipOnTop = !deliveryOpen && !addOpen && peek == null && !sideOpen && reviewing == null
    val pipUnder = glassOn && session != null && pipTab != null && !pipOnTop
    // What the floating layer's glass shows: the chat, plus the picture-in-picture while it is under the glass.
    val chatBackdrop = if (pipUnder) pipBackdrop else backdrop
    val topRoom = bars.calculateTopPadding() + ShellDimensions.TITLE_PILL_TOP_GAP + ShellDimensions.TITLE_PILL_HEIGHT +
        (if (parentTitle != null) PARENT_CHIP_ROOM else 0.dp)
    val topLimit = with(density) { (bars.calculateTopPadding() + ShellDimensions.TITLE_PILL_TOP_GAP).roundToPx() }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        // Rows that open and close keep their top edge in place (KeepInPlace.kt).
        val holdRow = remember(listState) { { key: Any -> listState.holdRow(key) } }
        // Everything the glass shows through: the chat.
        Box(Modifier.fillMaxSize().then(if (glassOn) Modifier.glassSource(backdrop) else Modifier).background(MaterialTheme.colorScheme.surface)) {
        CompositionLocalProvider(
            LocalHoldRow provides holdRow, LocalNoteHooks provides noteHooks, LocalLiveReply provides liveReply, LocalFilePeek provides showPeek, LocalHanded provides handed,
            LocalChatTitles provides chatTitle, LocalChatLook provides chatLook, LocalUriHandler provides uris,
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().nestedScroll(chatTop.scroll),
            contentPadding = remember(room, topRoom, density) { room.padding(topRoom + ShellDimensions.CONTENT_CLEARANCE, density) },
            reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
        ) {
            items(signIns, key = { "secret-" + it.id }) { ask ->
                SecretCard(
                    ask = ask,
                    engineName = session?.let { s -> state.engine(s.engine)?.name ?: s.engine } ?: "Agent",
                    shape = RoundedCornerShape(20.dp),
                    onFill = { filling = ask.id },
                    onOpen = { filling = ask.id },
                )
            }
            items(rows, key = { it.key }) { item ->
                ChatRow(
                    item, state, viewModel, session?.isBusy == true, commands, known, onReview = { reviewing = it }, onJump = jump,
                    last = item.key == rows.firstOrNull()?.key, awaiting = item.key in awaiting,
                )
            }
            if (state.timelineLoading && rows.isEmpty()) {
                item(key = "loading") { CircularProgressIndicator(Modifier.padding(24.dp)) }
            }
        }
        }
        }
        // The picture-in-picture sits above the title and composer, outside what the glass records (its live
        // video would otherwise redraw the glass every frame), so nothing glass sits over it. While the
        // Queue/Steer card, the + card, a file card or a sheet is open it drops back under them, and then
        // it is recorded in its own layer over the chat ([pipBackdrop]), so that glass shows it through.
        if (session != null && pip != null && !full) {
            val view = session.browserView?.takeIf { it.tab == pip.tab }
            val host = view?.host ?: (state.browser?.tabs?.firstOrNull { it.id == pip.tab } ?: session.browserTab?.takeIf { it.id == pip.tab })?.host
            Box(
                Modifier.fillMaxSize().zIndex(if (pipOnTop) 1f else 0f)
                    .then(if (pipUnder) Modifier.glassSource(pipBackdrop, under = backdrop) else Modifier),
            ) {
            PipOverChat(
                room = room,
                pip = pip,
                label = listOfNotNull(state.engine(session.engine)?.name, host?.ifBlank { null }).joinToString(" · "),
                live = state.pipLive(session),
                viewModel = viewModel,
                top = topRoom,
                onFold = { right, y -> viewModel.foldPip(session.id, right, y) },
                // With the keyboard or the panel open and no room for the view, those go.
                onShow = { room -> if (!room) slot.clear(); viewModel.unfoldPip(session.id) },
                onOpen = { viewModel.openBrowserAt(pip.tab) },
            )
            }
            // A picked tab that closes while it is folded: its live view, which would notice, is not there.
            if (pip.folded != null && state.pipTabs[session.id] != null) LifecycleStartEffect(pip.tab) {
                val check = scope.launch { while (true) { viewModel.checkPickedTabs(); delay(PICKED_TAB_CHECK_MS) } }
                onStopOrDispose { check.cancel() }
            }
        }

        signIns.firstOrNull { it.id == filling }?.let { ask -> SecretSheet(ask = ask, viewModel = viewModel, onDismiss = { filling = null }) }
        // The floating layer: recorded over the chat, so the composer's glass shows it. It catches no touches of its own.
        Box(Modifier.fillMaxSize().then(if (glassOn) Modifier.glassSource(floatBackdrop, under = chatBackdrop) else Modifier)) {
            // Scrolled up from the bottom: one tap goes back down and follows the reply again.
            androidx.compose.animation.AnimatedVisibility(
                visible = !follow && rowCount > 0 && !full,
                enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.8f),
                exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.8f),
                modifier = Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, -room.stack - 12.dp.roundToPx()) },
            ) {
                // A round glass button over the chat (plain while the glass is off).
                CompositionLocalProvider(LocalKrewdBackdrop provides if (glassOn) chatBackdrop else null) {
                    KrewdIconPill(
                        onClick = { follow = true; scope.launch { listState.scrollToItem(0) } },
                        icon = R.drawable.ic_arrow_down_24,
                        contentDescription = "Go to latest",
                        size = 44.dp,
                    )
                }
            }

            CompositionLocalProvider(LocalKrewdBackdrop provides if (glassOn) chatBackdrop else null) {
                ChatTopPills(
                    visible = session == null || chatTop.shown,
                    title = session?.title ?: "Task",
                    parent = parentTitle,
                    onBack = viewModel::backFromChat,
                    onTitle = if (session != null) ({ slot.open(PanelTab.Chat) }) else null,
                    onParent = { session?.parentId?.let(viewModel::openChatFrom) },
                    end = card?.let { c -> { StagePill(c, viewModel, boardUi, if (glassOn) chatBackdrop else null, page = true, onDelete = { deletingCard = true }) } },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(horizontal = ShellDimensions.TITLE_PILL_START_MARGIN)
                        .padding(top = ShellDimensions.TITLE_PILL_TOP_GAP),
                )
            }
        }

        // The composer's layer: the floating layer plus the composer, what the cards over it show.
        Box(Modifier.fillMaxSize().then(if (glassOn) Modifier.glassSource(composerBackdrop, under = floatBackdrop) else Modifier)) {
            if (session != null) {
                val files = state.draft(draftKey)
                val tabs = if (edited != null) editing.tabs else state.draftTabs[session.id].orEmpty()
                val chats = state.chatsOf(draftKey)
                val noteTray: @Composable (Boolean) -> Unit = { inside ->
                    NoteTray(
                        notes = notes,
                        files = files,
                        focus = focusNote,
                        onFocused = { focusNote = null },
                        onJump = jump,
                        onText = { i, text -> viewModel.setNoteText(draftKey, i, text) },
                        onRemove = { viewModel.removeNote(draftKey, it) },
                        onClear = { viewModel.clearNotes(draftKey) },
                        onCaret = { note, at, came ->
                            if (came) caretNote = note.key
                            if (caretNote == note.key) caretAt = at
                        },
                        modifier = if (inside) Modifier else Modifier.padding(bottom = 6.dp),
                        inside = inside,
                    )
                }
                val pick = rememberFilePicker { viewModel.attach(draftKey, it, caretNote, caretAt) }
                val camera = rememberCamera { viewModel.attach(draftKey, listOf(it), caretNote, caretAt) }
                addActions.files = pick
                addActions.camera = camera
                val live = state.live[session.id]
                val voice by Voice.state.collectAsStateWithLifecycle()
                val listeningHere = voice.listening && voice.chatId == session.id
                val micAsk = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    if (granted) {
                        Voice.start(context, session.id)
                    } else {
                        Toast.makeText(context, "Voice input needs the microphone", Toast.LENGTH_SHORT).show()
                    }
                }
                // The composer's mic: voice mode on, or (tapped again) off.
                val onMic = {
                    when {
                        listeningHere -> Voice.leave(context)
                        Voice.hasMic(context) -> Voice.start(context, session.id)
                        else -> micAsk.launch(android.Manifest.permission.RECORD_AUDIO)
                    }
                }
                val removed = state.queueUndo?.takeIf { it.sessionId == session.id }
                val edit = edited?.let { m ->
                    val same = files.map { it.uploadId } == m.attachments.map { it.path } && chats.map { it.id } == m.chats.map { it.id } &&
                        tabs.map { it.id } == m.tabs.map { it.id } &&
                        notes.map { it.key to Refs.outgoing(it.note, files, chats) } == m.notes.map { it.key to it.note.trim() }
                    EditMode(
                        // As the untouched edit would go out: what its text does not place sits at its end (Refs.incoming).
                        was = remember(m) { editText(m) },
                        changed = !same,
                        passed = m.passed,
                        head = {
                            EditHead(waiting.indexOf(m) + 1, waiting.size, m.passed, busy, onCancel = { viewModel.cancelEdit(session.id, m.passed) })
                            noteTray(true)
                        },
                    )
                }
                val openLinked: () -> Unit = {
                    val one = linkedNow?.single
                    if (one != null) { slot.close(); viewModel.openChatFrom(one.session.id) } else slot.open(PanelTab.Chat)
                }
                BoxStack(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))
                        // At its tallest the box ends under the status bar.
                        .padding(top = bars.calculateTopPadding())
                        .onSizeChanged { room.measured(it.height) }
                        .aboveSlot(slot)
                        .padding(ShellDimensions.COMPOSER_MARGIN),
                    extras = {
                        if (linkedNow != null && !full) CompositionLocalProvider(LocalKrewdBackdrop provides if (glassOn) floatBackdrop else null) {
                            LinkedPill(linkedNow, state.engines, onClick = openLinked, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                        }
                        // At full height and minimised only the message itself (or the chat) counts; the box says what waits.
                        if (boxSize == BoxSize.Auto) {
                            if (slot.panel == null) PlanWarning(plan) { slot.open(PanelTab.Agent); plan.expanded = true }
                            if (tabs.isNotEmpty()) {
                                Row(Modifier.padding(start = 4.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    tabs.forEach { tab ->
                                        InputChip(
                                            selected = false,
                                            onClick = { if (edited != null) viewModel.removeEditTab(session.id, tab.id) else viewModel.removeDraftTab(session.id, tab.id) },
                                            label = { Text(tab.title.ifBlank { tab.host }, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)) },
                                            leadingIcon = { Icon(painterResource(R.drawable.ic_web_24), contentDescription = null, modifier = Modifier.size(16.dp)) },
                                            trailingIcon = { Icon(painterResource(R.drawable.ic_close_24), contentDescription = "Remove", modifier = Modifier.size(16.dp)) },
                                            colors = androidx.compose.material3.InputChipDefaults.inputChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                                        )
                                    }
                                }
                            }
                            if (card?.needsYou == true && card.blockKind in listOf("question", "review") && card.blockId == null) {
                                Text(card.blockText ?: card.line, style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp))
                                        .heightIn(max = 150.dp).verticalScroll(rememberScrollState()).padding(12.dp))
                            }
                            val chatWaits = state.waits.filter { it.sessionId == session.id }
                            if (edited == null && chatWaits.isNotEmpty()) {
                                WaitStrip(
                                    floatBackdrop, chatWaits, state.connection is app.krewd.Connection.Online,
                                    onCancel = viewModel::cancelWait, onWake = viewModel::wakeWait, onReset = viewModel::resetWait,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                )
                            }
                            if (edited == null) noteTray(false)
                            if (edited == null && (waiting.isNotEmpty() || removed != null)) {
                                QueueStrip(
                                    floatBackdrop, waiting, viewModel.savingEdits(session.id), busy, removed?.at,
                                    onEdit = { viewModel.startEdit(session.id, it) },
                                    onRemove = { m, at -> viewModel.removeQueued(session.id, m, at) },
                                    onUndo = viewModel::undoRemoveQueued,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                )
                            }
                        }
                    },
                    voice = {
                        if (!listeningHere && voice.chatId == session.id && voice.error != null) {
                            Text(
                                "Voice input: ${voice.error}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(start = 12.dp, bottom = 4.dp),
                            )
                        }
                        if (listeningHere) {
                            ComposerShell(floatBackdrop, Modifier.fillMaxWidth().padding(bottom = 6.dp)) { VoiceBar(voice) }
                        }
                    },
                    box = {
                    Composer(
                        backdrop = floatBackdrop,
                        sessionId = draftKey,
                        chatId = session.id,
                        edit = edit,
                        initialText = remember(draftKey) { viewModel.messageDraft(draftKey) },
                        onDraft = { viewModel.setMessageDraft(draftKey, it) },
                        busy = busy,
                        frame = BoxFrame(
                            title = session.title,
                            size = boxSize,
                            pill = chatPill(state, session, live, busy),
                            panelOpen = slot.panel != null,
                            onPill = { slot.toggle(PanelTab.Agent) },
                            onSize = { to ->
                                when (to) {
                                    BoxSize.Mini -> { boxBefore = boxSize; slot.clear() }
                                    BoxSize.Full -> if (!slot.inUse) slot.openKeyboard()
                                    BoxSize.Auto -> {}
                                }
                                boxSize = to
                            },
                            onOpen = { boxSize = boxBefore; boxReopened = true },
                            reopened = boxReopened,
                            onReopened = { boxReopened = false },
                            handle = message,
                            onRowTop = { rowTop.intValue = it },
                            extras = listOfNotNull(
                                counted(notes.size, "note"), counted(files.size, "file"), counted(tabs.size, "tab"),
                                if (edited == null && waiting.isNotEmpty()) "${waiting.size} waiting" else null,
                            ),
                            linked = linkedNow?.let { now -> { LinkedPill(now, state.engines, onClick = openLinked, quiet = true) } },
                        ),
                        steering = steering,
                        delivery = delivery,
                        onDeliveryMenu = { deliveryOpen = !deliveryOpen },
                        commands = commands,
                        files = files,
                        noteFiles = notes.flatMapTo(HashSet()) { Refs.fileIds(it.note) },
                        onFocused = { caretNote = null },
                        chats = chats,
                        onRemoveChat = { viewModel.removeDraftChat(draftKey, it) },
                        hasTabs = tabs.isNotEmpty() || chats.isNotEmpty() || notes.isNotEmpty(),
                        mentions = { typed ->
                            if (typed.isNotEmpty()) viewModel.loadArchived()
                            mentionCandidates(state, session.id, typed, chats.mapTo(HashSet()) { it.id })
                        },
                        engines = state.engines,
                        onMention = { viewModel.addDraftChat(draftKey, it) },
                        park = if (heavy != null && edited == null && !busy) parkWords(state, heavy) else null,
                        onSend = { text, how, voiced, whenSent ->
                            boxSize = BoxSize.Auto
                            slot.close()
                            if (edited != null) viewModel.saveEdit(session.id, text, steer = edited.passed) else viewModel.send(text, how, voiced, session.id, whenSent)
                        },
                        onStop = viewModel::stop,
                        onAdd = { addOpen = !addOpen },
                        addOpen = addOpen,
                        onRemoveFile = { viewModel.removeAttachment(draftKey, it) },
                        onMic = onMic,
                        voiceMode = listeningHere,
                        voiceWaiting = listeningHere && voice.speaking,
                        voiceSettling = listeningHere && voice.settling,
                        // Heard words go to the composer on screen, also while it edits a message.
                        attachHeard = { viewModel.attachComposer(session.id, draftKey, it) },
                        detachHeard = { viewModel.detachComposer(draftKey) },
                    )
                    },
                )
                SlotPanel(slot) { tab ->
                    ChatPanel(
                        tab, onTab = slot::open, state = state, viewModel = viewModel, session = session, linked = linked, plan = plan,
                        onRename = { renaming = true },
                        onSideSession = { slot.close(); sideOpen = true },
                        onFiles = { slot.close(); filesOpen = true },
                        onLeave = slot::close,
                    )
                }
            }
        }
        if (addOpen && session != null) {
            BackHandler { addOpen = false }
            Box(
                Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    addOpen = false
                },
            )
            AddCard(
                backdrop = if (LocalKrewdGlass.current.on) composerBackdrop else null,
                onCamera = { addOpen = false; addActions.camera() },
                onFiles = { addOpen = false; addActions.files() },
                modifier = Modifier.overBox(room, rowTop::intValue, topLimit, atEnd = false),
            )
        }
        if (deliveryOpen && session?.isBusy == true) {
            BackHandler { deliveryOpen = false }
            Box(
                Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    deliveryOpen = false
                },
            )
            DeliveryCard(
                backdrop = composerBackdrop,
                selected = delivery,
                steering = steering,
                onPick = { delivery = it; deliveryOpen = false },
                modifier = Modifier.overBox(room, rowTop::intValue, topLimit, atEnd = true),
            )
        }
        peek?.let { (file, chip) ->
            FilePeekCard(file, chip, backdrop = if (glassOn) composerBackdrop else null, onClose = { peek = null })
        }
        // Sheets come last, over the composer and its cards: drawn before them, the composer covered the sheet's
        // bottom (its Send button) whenever the sheet was tall.
        if (sideOpen && session != null) {
            NewTaskSheet(state, viewModel, session.engine, onDismiss = { sideOpen = false }, onOpenSettings = {},
                backdrop = if (glassOn) chatBackdrop else null, parent = session)
        }
        reviewing?.let { id ->
            val proposal = state.proposals.firstOrNull { it.id == id }
                ?: (state.timeline.firstOrNull { it is ProposalItem && it.proposal.id == id } as? ProposalItem)?.proposal
            if (proposal != null) {
                NewTaskSheet(state, viewModel, proposal.engine ?: session?.engine, onDismiss = { reviewing = null }, onOpenSettings = {},
                    backdrop = if (glassOn) chatBackdrop else null, proposal = proposal)
            }
        }
        BoardSheets(state, viewModel, boardUi, if (glassOn) chatBackdrop else null)
        if (deletingCard && card != null) DeleteCardDialog(card, onDismiss = { deletingCard = false }) { deletingCard = false; viewModel.deleteCard(card.id) }
        if (renaming && session != null) ChatRenameDialog(session.title, onDismiss = { renaming = false }, onSave = { renaming = false; viewModel.rename(session.id, it) })
        if (session != null) androidx.compose.animation.AnimatedVisibility(
            filesOpen,
            enter = androidx.compose.animation.slideInHorizontally { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutHorizontally { it } + androidx.compose.animation.fadeOut(),
        ) { ChatFilesScreen(state, viewModel, session, onBack = { filesOpen = false }) }
    }
}

/** "“Shapeborn render” is running for ~40 min more. This goes first in line after it." */
private fun parkWords(state: UiState, heavy: app.krewd.data.CardRef): String {
    val left = state.card(heavy.id)?.let { app.krewd.data.cardTime(it, state.board?.times.orEmpty()) }
    return "“${heavy.title}” is running" + (left?.let { " for $it more" } ?: "") + ". This goes first in line after it, or start it now beside it."
}

private fun counted(n: Int, one: String): String? = if (n == 0) null else if (n == 1) "1 $one" else "$n ${one}s"

/** The agent pill of a chat: its settings, or what the agent does now. */
private fun chatPill(state: UiState, session: SessionInfo, live: LiveInfo?, busy: Boolean): PillLook {
    val face = faceOf(session, live)
    val used = session.contextUsed
    val size = session.contextSize
    val context = if (used != null && size != null && size > 0) (used.toFloat() / size).coerceIn(0f, 1f) else null
    val steps = live?.steps ?: 0
    val (main, rest) = when {
        busy && face == FaceState.NeedsYou -> "Needs you" to ""
        busy -> "Working" to if (steps > 0) (if (steps == 1) "1 step" else "$steps steps") else ""
        else -> pillWords(state.engine(session.engine)?.name ?: session.engine, settingsSummary(session.config, { it.current }, session.autoApprove, session.modes.firstOrNull { it.id == session.mode }?.name))
    }
    return PillLook(
        lookFor(session.engine, state.engines), face, main, rest, context,
        description = listOfNotNull(chatSubtitle(state, session), if (busy) "$main $rest" else null, context?.let { "context ${(it * 100).toInt()}% used" }).joinToString(", "),
        busy = busy && face != FaceState.NeedsYou,
    )
}

/** The picture-in-picture between the title and the message box; while they leave it no room, only its edge tab shows. */
@Composable
private fun PipOverChat(
    room: BoxRoom, pip: Pip, label: String, live: Boolean, viewModel: KrewdViewModel, top: Dp,
    onFold: (right: Boolean, y: Float) -> Unit, onShow: (room: Boolean) -> Unit, onOpen: () -> Unit,
) {
    val density = LocalDensity.current
    val bottom = with(density) { room.given.toDp() }
    val screen = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val fits = screen - top - bottom >= PIP_LEAST_ROOM
    BrowserPip(pip = pip, label = label, live = live, viewModel = viewModel, top = top, bottom = bottom, fits = fits, onFold = onFold, onShow = { onShow(fits) }, onOpen = onOpen)
}

/** How often a folded view of a tab picked by hand looks whether that tab is still open. */
private const val PICKED_TAB_CHECK_MS = 10_000L
private val PIP_LEAST_ROOM = 140.dp

/** How a message goes while a turn runs: steer into it, queue after it, or stop it and send. */
private enum class Delivery(val id: String, val label: String, val hint: String) {
    Steer("steer", "Steer", "Add it to the running turn now"),
    Queue("queue", "Queue", "Run it after this turn ends"),
    Interrupt("interrupt", "Interrupt", "Stop this turn, then send"),
}

/** The message box as a piece of the chat's screen: its size, header, agent pill and the panel under it. */
private class BoxFrame(
    val title: String,
    val size: BoxSize,
    val pill: PillLook,
    val panelOpen: Boolean,
    val onPill: () -> Unit,
    val onSize: (BoxSize) -> Unit,
    /** Out of the minimised bar, back to the size and the caret it had. */
    val onOpen: () -> Unit,
    /** Just opened again: the field takes the keyboard, then [onReopened]. */
    val reopened: Boolean,
    val onReopened: () -> Unit,
    val handle: RefFieldHandle,
    val onRowTop: (Int) -> Unit,
    /** What waits besides the text, for the minimised bar: "2 notes". */
    val extras: List<String>,
    /** The linked chats' state, in the header at full height. */
    val linked: (@Composable () -> Unit)?,
)

/**
 * The message box: the text on top, which grows to [BOX_LINES] lines and then scrolls (or takes the whole screen, or
 * folds into one bar, [BoxSize]), and one row under it: +, the agent pill, how a message goes while a turn runs, the
 * mic, and send (or stop). From [HEADER_LINES] lines on it has a header to change its size with.
 */
@Composable
private fun Composer(
    backdrop: GlassBackdrop,
    /** The draft shown: the chat's own (its id), or a waiting message being edited ([edit]). */
    sessionId: String,
    chatId: String,
    edit: EditMode?,
    initialText: String,
    onDraft: (String) -> Unit,
    busy: Boolean,
    frame: BoxFrame,
    steering: Boolean,
    delivery: Delivery,
    onDeliveryMenu: () -> Unit,
    commands: List<AgentCommand>,
    /** All of the message's files; those in [noteFiles] sit in a margin note's text, the others in this one. */
    files: List<PendingFile>,
    noteFiles: Set<Long>,
    onFocused: () -> Unit,
    /** Chats attached with @: like [files], each sits in the text where it was added (RefField). */
    chats: List<ChatRef>,
    onRemoveChat: (String) -> Unit,
    hasTabs: Boolean,
    mentions: (String) -> List<MentionCandidate>,
    engines: List<app.krewd.data.EngineInfo>,
    onMention: (ChatRef) -> Unit,
    /** In the chat of a card while a heavy card runs: what is said over the two ways to send ([onSend]'s last value). */
    park: String?,
    /** The text, the delivery while a turn runs (else null), whether it is sent from voice mode, and "free" or "now" ([park]). */
    onSend: (String, String?, Boolean, String?) -> Unit,
    onStop: () -> Unit,
    /** Opens (or closes) the + menu: Camera and Attach files. */
    onAdd: () -> Unit,
    addOpen: Boolean,
    onRemoveFile: (Long) -> Unit,
    onMic: () -> Unit,
    /** Voice mode: what is heard is added to the text; Send waits for the last words first. */
    voiceMode: Boolean,
    /** Words are being said or transcribed: Send stays possible while the text is still empty. */
    voiceWaiting: Boolean,
    voiceSettling: Boolean,
    attachHeard: ((change: (String) -> String) -> Unit) -> Unit,
    detachHeard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Unsent text is kept per chat on the phone, so leaving the chat or restarting the app loses nothing.
    var value by rememberSaveable(sessionId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialText, TextRange(initialText.length)))
    }
    fun edit(next: TextFieldValue) {
        if (next.text != value.text) {
            onDraft(next.text)
            // A file or chat taken out of the text (Backspace over its chip) leaves the message too.
            val kept = Refs.draftRefs(next.text).mapTo(HashSet()) { "${it.kind}:${it.key}" }
            for (ref in Refs.draftRefs(value.text)) {
                if ("${ref.kind}:${ref.key}" in kept) continue
                if (ref.kind == "file") ref.key.removePrefix("L").toLongOrNull()?.let(onRemoveFile) else onRemoveChat(ref.key)
            }
        }
        value = next
    }
    // Each file or chat added (picked, taken with the camera, @) goes into the text at the caret, as a chip.
    LaunchedEffect(sessionId, files.map { it.localId }, chats.map { it.id }) {
        val placed = Refs.draftRefs(value.text).mapTo(HashSet()) { "${it.kind}:${it.key}" }
        val missing = files.filter { "file:L${it.localId}" !in placed && it.localId !in noteFiles }.map { Refs.fileToken(it.localId) } +
            chats.filter { "chat:${it.id}" !in placed }.map { Refs.chatToken(it.id) }
        if (missing.isEmpty()) return@LaunchedEffect
        val (text, caret) = Refs.insert(value.text, value.selection.end, missing)
        edit(TextFieldValue(text, TextRange(caret)))
    }
    // Words voice input hears go in at the end (the cursor follows when it was at the end), and are saved with the
    // draft like typed text.
    DisposableEffect(sessionId) {
        // The saved draft is the newest text: words heard while this composer was gone (or its state was being
        // restored after the activity was recreated) are only there.
        if (initialText != value.text) value = TextFieldValue(initialText, TextRange(initialText.length))
        attachHeard { change ->
            val joined = change(value.text)
            if (joined == value.text) return@attachHeard
            val sel = value.selection
            val atEnd = sel.collapsed && sel.start >= value.text.length
            edit(if (atEnd) TextFieldValue(joined, TextRange(joined.length))
                 else value.copy(text = joined, selection = TextRange(minOf(sel.start, joined.length), minOf(sel.end, joined.length))))
        }
        onDispose { detachHeard() }
    }
    val sendScope = rememberCoroutineScope()
    var voiceSending by remember(sessionId) { mutableStateOf(false) }
    val text = value.text
    val mention = if (value.selection.collapsed) mentionQuery(text, value.selection.start) else null
    val query = if (value.selection.collapsed && mention == null) commandQuery(text, value.selection.start) else null
    val matches = remember(commands, query) { matchCommands(commands, query) }
    // The agent's own commands and skills show in colour, so they read apart from plain text.
    val ranges = remember(text, commands) { commandRanges(text, commands) }
    val ink = MaterialTheme.colorScheme.primary
    val uploading = files.any { it.uploading }
    // A file the server refused must be removed first; files still uploading go with the message when done.
    val refused = files.any { it.error != null }
    val hasDraft = text.isNotBlank() || files.isNotEmpty() || hasTabs || voiceWaiting
    val colors = MaterialTheme.colorScheme
    val full = frame.size == BoxSize.Full
    var lines by remember(sessionId) { mutableIntStateOf(1) }
    // Nothing written any more: an ordinary box again.
    LaunchedEffect(text.isBlank()) { if (text.isBlank() && frame.size != BoxSize.Auto) frame.onSize(BoxSize.Auto) }
    ComposerShell(backdrop, modifier.fillMaxWidth().then(if (edit != null) Modifier.border(1.5.dp, colors.primary, RoundedCornerShape(30.dp)) else Modifier)) {
        val textColor = colors.onSurface
        val hintColor = colors.onSurfaceVariant
        CompositionLocalProvider(LocalContentColor provides textColor) {
        // It grows upwards: the row of buttons stays where it is.
        Box(Modifier.animateContentSize(alignment = Alignment.BottomStart)) {
        if (frame.size == BoxSize.Mini) MiniBar(text, frame.extras, frame.onOpen) else
        Column(Modifier.then(if (full) Modifier.fillMaxHeight() else Modifier).padding(start = 6.dp, end = 6.dp, top = if (edit != null) 6.dp else 4.dp, bottom = 6.dp)) {
            if (full || lines >= HEADER_LINES) {
                BoxHeader(frame.title, onUp = if (full) null else ({ frame.onSize(BoxSize.Full) }), onDown = { frame.onSize(if (full) BoxSize.Auto else BoxSize.Mini) }) {
                    if (full) frame.linked?.invoke()
                    HeaderButton(
                        if (full) R.drawable.ic_ph_arrows_in_24 else R.drawable.ic_ph_arrows_out_24, if (full) "Smaller" else "Full height",
                        onClick = { frame.onSize(if (full) BoxSize.Auto else BoxSize.Full) },
                    )
                    HeaderButton(R.drawable.ic_ph_caret_down_24, "Minimise your message", onClick = { frame.onSize(BoxSize.Mini) })
                }
            }
            edit?.head?.invoke()
            if (mention != null) {
                ChatSuggestions(mentions(mention.typed), engines, onPick = {
                    edit(removeMention(value, mention))
                    onMention(it.ref())
                }, Modifier.padding(top = 2.dp))
            } else if (query != null) {
                CommandSuggestions(matches, onPick = { edit(applyCommand(value, query, it)) }, Modifier.padding(top = 2.dp))
            }
            val fileLooks = rememberFileLooks(files)
            val chatLook = LocalChatLook.current
            val chatTitle = LocalChatTitles.current
            val faces = chats.associate { it.id to chatLook(it.id) }
            RefField(
                value = value,
                onValueChange = ::edit,
                looks = { kind, key ->
                    if (kind == "chat") {
                        val chat = chats.firstOrNull { it.id == key }
                        RefLook.Chat(chatTitle(key) ?: chat?.title ?: "Chat", faces[key] ?: chatLook(key))
                    } else fileLooks.of(key)
                },
                looksKey = listOf(fileLooks.key, chats, faces),
                hint = when {
                    edit != null -> "The message"
                    voiceMode -> "What is heard comes here · edit, then Send"
                    busy -> "Steer the agent…"
                    else -> "Reply to Krewd · @ adds a chat"
                },
                textColor = textColor,
                hintColor = hintColor,
                ink = ink,
                colors = RefColors(
                    chip = colors.surfaceContainerHighest.toArgb(), text = colors.onSurface.toArgb(), muted = colors.onSurfaceVariant.toArgb(),
                    failed = colors.errorContainer.toArgb(), onFailed = colors.onErrorContainer.toArgb(),
                ),
                commandRanges = ranges,
                maxLines = if (full) null else BOX_LINES,
                files = files,
                onFocused = onFocused,
                onLines = { lines = it },
                takeKeyboard = frame.reopened,
                onKeyboardTaken = frame.onReopened,
                handle = frame.handle,
                modifier = Modifier.weight(1f, fill = full).fillMaxWidth()
                    .padding(start = 12.dp, end = 3.dp, top = if (full || lines >= HEADER_LINES) 4.dp else 12.dp, bottom = 8.dp),
            )
            val parking = park != null && hasDraft
            if (parking) Text(
                park, style = MaterialTheme.typography.bodySmall, color = hintColor,
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            )
            val hasMic = voiceMode || edit != null || !busy || !hasDraft
            Row(
                Modifier.onGloballyPositioned { frame.onRowTop(it.positionInRoot().y.toInt()) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StretchIconButton(onClick = onAdd, icon = R.drawable.ic_ph_plus_24, active = addOpen,
                    contentDescription = if (addOpen) "Close the add menu" else "Add a photo or files")
                if (edit == null) {
                    // Two send buttons leave no room for its words.
                    if (parking) Box(Modifier.weight(1f).padding(horizontal = 4.dp)) { AgentPill(frame.pill, open = frame.panelOpen, onClick = frame.onPill, faceOnly = true) }
                    else AgentPill(frame.pill, open = frame.panelOpen, onClick = frame.onPill, modifier = Modifier.weight(1f).padding(horizontal = 4.dp))
                } else Spacer(Modifier.weight(1f))
                // Voice mode: on here, or (tapped again) off. A draft sent into a running turn needs its room for how it goes.
                if (hasMic) StretchIconButton(onClick = onMic, icon = R.drawable.ic_mic_24, active = voiceMode,
                    contentDescription = if (voiceMode) "Leave voice mode" else "Voice mode")
                if (busy && hasDraft && edit == null) {
                    // A glass capsule over the chat (inside the composer); its menu opens as a glass card.
                    CompositionLocalProvider(LocalKrewdBackdrop provides if (LocalKrewdGlass.current.on) backdrop else null) {
                        KrewdPill(onClick = onDeliveryMenu, height = 32.dp, contentAlignment = Alignment.Center) {
                            Text(
                                delivery.label + " ▾",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                val stop = busy && !hasDraft && edit == null
                val unchanged = edit != null && !edit.passed && !edit.changed && !voiceWaiting && Refs.outgoing(text, files, chats) == edit.was
                val enabled = stop || ((text.isNotBlank() || files.isNotEmpty() || hasTabs || voiceWaiting) && !refused &&
                    !voiceSettling && !voiceSending && !unchanged)
                val go: (String?) -> Unit = { whenSent ->
                    if (stop) {
                        onStop()
                    } else if (voiceMode) {
                        // The last words first (at most ~10 s), so what was just said goes in too.
                        val how = if (busy) delivery.id else null
                        voiceSending = true
                        sendScope.launch {
                            try {
                                Voice.settle(chatId)
                                val whole = value.text.trim()
                                if (whole.isNotEmpty() || files.isNotEmpty() || hasTabs) {
                                    onSend(whole, how, true, whenSent)
                                    value = TextFieldValue("") // send() also forgets the saved draft
                                }
                            } finally {
                                voiceSending = false
                            }
                        }
                    } else {
                        onSend(text.trim(), if (busy) delivery.id else null, false, whenSent)
                        value = TextFieldValue("") // send() also forgets the saved draft
                    }
                }
                if (edit != null) {
                    Surface(
                        onClick = { go(null) }, enabled = enabled, shape = CircleShape, modifier = Modifier.padding(end = 4.dp),
                        color = if (enabled) colors.primary else colors.surfaceContainerHighest,
                        contentColor = if (enabled) colors.onPrimary else colors.onSurfaceVariant.copy(alpha = 0.6f),
                    ) {
                        Row(Modifier.height(40.dp).padding(start = 14.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Icon(painterResource(if (edit.passed) R.drawable.ic_send_24 else R.drawable.ic_check_24), contentDescription = null, modifier = Modifier.size(19.dp))
                            Text(if (edit.passed) "Send" else "Save", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                } else if (parking) {
                    SheetButton("Now", main = false, enabled = enabled) { go("now") }
                    Spacer(Modifier.width(6.dp))
                    SheetButton("When free", main = true, enabled = enabled) { go("free") }
                } else KrewdIconPill(
                    // A solid round button that stretches like the glass pieces (no glass of its own).
                    onClick = { go(null) },
                    icon = if (stop) R.drawable.ic_stop_24 else R.drawable.ic_send_24,
                    contentDescription = when {
                        stop -> "Stop"
                        refused -> "Remove the file that could not be uploaded"
                        uploading -> "Send when the files are uploaded"
                        else -> "Send"
                    },
                    enabled = enabled,
                    glass = false,
                    size = 40.dp,
                    iconSize = 20.dp,
                    color = if (enabled) colors.primary else colors.surfaceContainerHighest,
                    contentColor = if (enabled) colors.onPrimary else colors.onSurfaceVariant,
                    // 10 dp from the right edge, like the bottom (6 dp padding + the row's 4 dp).
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
        }
        }
        }
    }
}

/**
 * The composer's panel: liquid glass (Vitreous; the chat shows through, blurred and bent at the edge), or
 * the plain panel while glass is off. 30 dp corners, so the 40 dp send button 10 dp in from the corner
 * sits on a concentric curve.
 */
/** The composer while it edits a waiting message ([head] over the text). [was]: its text as it goes out unchanged;
 *  [changed]: its files, chats, notes or tabs differ. [passed]: its turn has gone, so Send instead of Save. */
class EditMode(val was: String, val changed: Boolean, val passed: Boolean, val head: @Composable () -> Unit)

@Composable
private fun ComposerShell(backdrop: GlassBackdrop, modifier: Modifier, content: @Composable () -> Unit) {
    // The composer keeps its own colours (no light/dark switching while you type).
    KrewdPanel(backdrop = backdrop, shape = GlassShape.rounded(30.dp), modifier = modifier, clipContent = false) { content() }
}

/** Picks how a message sent during a turn goes: a glass card over the chat (flat while the glass is off). */
@Composable
private fun DeliveryCard(
    backdrop: GlassBackdrop,
    selected: Delivery,
    steering: Boolean,
    onPick: (Delivery) -> Unit,
    modifier: Modifier = Modifier,
) {
    val body: @Composable () -> Unit = {
        val ink = LocalContentColor.current
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(
                "While the task is running",
                style = MaterialTheme.typography.labelMedium,
                color = ink.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            Delivery.entries.filter { it != Delivery.Steer || steering }.forEach { option ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(option) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (option == selected) "✓" else "", color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(22.dp))
                    Column {
                        Text(option.label, fontWeight = if (option == selected) FontWeight.SemiBold else FontWeight.Normal)
                        Text(option.hint, style = MaterialTheme.typography.bodySmall, color = ink.copy(alpha = 0.7f))
                    }
                }
            }
        }
    }
    KrewdPanel(backdrop = backdrop, shape = GlassShape.rounded(22.dp), modifier = modifier.width(248.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) { body() }
}

@Composable
private fun ChatRow(
    item: ChatItem,
    state: UiState,
    viewModel: KrewdViewModel,
    busy: Boolean,
    commands: List<AgentCommand>,
    known: (String) -> Boolean,
    onReview: (String) -> Unit,
    onJump: (ReplyNote) -> Unit,
    last: Boolean,
    awaiting: Boolean,
) {
    when (item) {
        is UserItem -> when (item.purpose) {
            "routine" -> RoutineRunRow(item)
            "reminder" -> ReminderRunRow(item)
            "board", "manager" -> BoardPromptRow(item)
            "wait" -> WaitOverRow(item)
            "compact" -> CompactRow(item)
            "switch" -> SwitchPendingRow(item, state.engine(item.switchTo)?.name ?: item.switchTo ?: "another agent")
            "result", "prompt" -> FromChatRow(item, exists = item.fromId?.let(known) == true, onOpen = { item.fromId?.let(viewModel::openChatFrom) })
            else -> UserRow(item, busy, commands, known, onOpenChat = viewModel::openChatFrom, onResend = { item.clientId?.let(viewModel::resend) }, onJump = onJump)
        }
        is LinkItem -> LinkRow(item, exists = known(item.chatId), onOpen = { viewModel.openChatFrom(item.chatId) })
        is ProposalItem -> {
            // The live list knows the newest state; the timeline row keeps the one it was given.
            val proposal: Proposal = state.proposals.firstOrNull { it.id == item.proposal.id } ?: item.proposal
            ProposalCard(
                proposal = proposal,
                chatTitle = null,
                look = null,
                onReview = { onReview(proposal.id) },
                onDismiss = { viewModel.dismissProposal(proposal) },
                onOpenResult = { id -> if (known(id)) viewModel.openChatFrom(id) },
            )
        }
        is AskItem -> {
            // Pending: answered right here. Done: the question and the answer stay in the chat.
            val pending = state.asks.firstOrNull { it.id == item.ask.id }
            if (pending != null) AskCard(pending, viewModel, RoundedCornerShape(20.dp)) else AskDoneRow(item.ask)
        }
        is TextItem -> if (item.isThought) ThoughtRow(item.key, item.text) else ReplyText(item, known, viewModel::openChatFrom, onJump)
        is app.krewd.data.StorageItem -> StorageRow(item)
        is WorkItem -> WorkRow(item, busy, live = busy && last, viewModel::toolImage)
        // Outside a run only as an edit that shows its changes.
        is ToolItem -> if (item.showsDiff()) EditCard(item, busy, awaiting) else WorkRow(WorkItem("work-" + item.key, listOf(item)), busy, live = false, viewModel::toolImage)
        is ChangesItem -> ChangesCard(item)
        is PlanItem -> SectionCard {
            Text("Plan", style = MaterialTheme.typography.labelLarge)
            item.entries.forEach { entry ->
                val mark = when (entry.status) {
                    "completed" -> "✓"
                    "in_progress" -> "→"
                    else -> "○"
                }
                Text("$mark  ${entry.content}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        is ApprovalItem -> ApprovalCard(item.approval, taskTitle = null, onDecide = { viewModel.decide(item.approval, it) })
        is NamedChatsItem -> NamedChatChips(item.chats, LocalChatTitles.current, known, viewModel::openChatFrom)
        is FilesItem -> CompositionLocalProvider(LocalNoteItem provides item.key) { HandedRest(item.files) }
        is CardsItem -> MadeCards(item.cards, state, viewModel, known)
        is SwitchItem -> SwitchRow(item)
        is NoticeItem -> Text(
            item.text,
            style = MaterialTheme.typography.bodySmall,
            color = if (item.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun UserRow(
    item: UserItem,
    busy: Boolean,
    commands: List<AgentCommand>,
    known: (String) -> Boolean,
    onOpenChat: (String) -> Unit,
    onResend: () -> Unit,
    onJump: (ReplyNote) -> Unit,
) {
    val failed = item.state == "failed"
    val onBubble = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
    val bubble = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
            color = bubble,
            modifier = Modifier.widthIn(max = 320.dp).then(if (failed) Modifier.clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).clickable(onClick = onResend) else Modifier),
        ) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item.tabs.forEach { tab ->
                    Row(
                        Modifier.background(Color(0x22000000), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(R.drawable.ic_web_24), contentDescription = null, tint = onBubble, modifier = Modifier.size(14.dp))
                        Text(tab.title.ifBlank { tab.host }, style = MaterialTheme.typography.labelMedium, color = onBubble, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (item.notes.isNotEmpty()) SentNotes(item, onBubble, bubble, known, onOpenChat, onJump)
                if (item.voice) VoiceMark(onBubble)
                if (item.text.isNotBlank()) TypedMarkdown(item.text, item.attachments, item.chats, known, onBubble, bubble, onOpenChat, commands)
                // What the text and the notes do not place shows under it, as before.
                val refs = (Refs.segments(item.text) + item.notes.flatMap { Refs.segments(it.note) }).filterIsInstance<Refs.Seg.Ref>()
                val restChats = item.chats.filterIndexed { n, _ -> refs.none { it.kind == "chat" && it.n == n } }
                val restFiles = item.attachments.filterIndexed { n, _ -> refs.none { it.kind == "file" && it.n == n } }
                if (restChats.isNotEmpty()) SentChatChips(restChats, known, onBubble, onOpenChat)
                if (restFiles.isNotEmpty()) SentFiles(restFiles, onBubble)
                DeliveryLine(item, busy, onBubble)
            }
        }
    }
}

/** An agent's reply: its parts take margin notes (tap, swipe, or Note in the selection menu). */
@Composable
private fun ReplyText(item: TextItem, known: (String) -> Boolean, onOpenChat: (String) -> Unit, onJump: (ReplyNote) -> Unit) {
    val answers = remember(item.noted) {
        item.noted?.let { noted -> Answers(noted.notes.size) { n, close -> NotedCard(noted, n, known, onOpenChat = { close(); onOpenChat(it) }, onJump = { close(); onJump(it) }) } }
    }
    val hooks = LocalNoteHooks.current
    val live = LocalLiveReply.current
    val streaming = live.key == item.key
    val smooth = rememberSmoothText(item.key, item.text, live = streaming, paused = live.paused)
    val titles = LocalChatTitles.current
    val body: @Composable () -> Unit = {
        // Chat ids the agent named read as their titles, linked to the chat (ChatLinks.kt).
        val shown = if (item.role == "assistant") linkChats(smooth.text, titles) else smooth.text
        if (streaming || smooth.text.length < item.text.length) LiveMarkdown(shown, smooth.fade) else Markdown(shown, shows = item.shows, names = item.names)
    }
    CompositionLocalProvider(LocalAnswers provides answers) { Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (hooks == null || item.role != "assistant") {
            SelectionContainer { body() }
        } else {
            CompositionLocalProvider(LocalNoteItem provides item.key) {
                Box(Modifier.noteSelectionMenu { quote -> hooks.onSelectionNote(item.key, item.text, quote) }) {
                    SelectionContainer { body() }
                }
            }
        }
        // Its icon lines up with the text's edge.
        MessageFoot(item.text, item.at, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.offset(x = (-4).dp), quiet = streaming || smooth.text.length < item.text.length)
    } }
}

/** A routine's run, as Krewd sent it: a header with the full prompt behind a tap. */
@Composable
private fun RoutineRunRow(item: UserItem) {
    var open by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        onClick = { open = !open },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_schedule_24), contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
                Text(
                    listOfNotNull(
                        if (item.trigger == "manual") "Run now" else if (item.attempt > 1) "Retry" else "Scheduled run",
                        item.triggers.filter { it != "main" }.takeIf { it.isNotEmpty() }?.joinToString(", "),
                        if (item.maxAttempts > 1) "attempt ${item.attempt} of ${item.maxAttempts}" else null,
                        item.version?.let { "v$it" },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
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
            if (item.state != "cancelled" && item.continued) {
                // A follow-up attempt goes on in the same chat and agent session; a first attempt has its own chat.
                Text(
                    "Same agent session as the attempt above",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                )
            }
            if (open) SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer) }
        }
    }
}

/** The chat is moving to another agent (after the current turn). */
@Composable
private fun SwitchPendingRow(item: UserItem, toName: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_swap_24), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            when (item.state) {
                "queued", "steering" -> "Moving to $toName after this turn"
                "cancelled" -> "Move to $toName cancelled (stopped)"
                else -> "Moving to $toName"
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The chat moved to another agent: a divider (before 0.66 the previous agent wrote a handover: behind a tap). */
@Composable
private fun SwitchRow(item: SwitchItem) {
    var open by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        onClick = { open = !open },
        enabled = item.summary != null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_swap_24), contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Now on ${item.toName}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                Text(
                    if (item.summary == null) "from ${item.fromName}" else if (open) "Hide handover" else "Handover",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (open && item.summary != null) SelectionContainer { Markdown(item.summary) }
        }
    }
}

/** "Compacting the context", sent from the chat menu. */
@Composable
private fun CompactRow(item: UserItem) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_compress_24), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            when (item.state) {
                "queued", "steering" -> "Compact queued: after this turn"
                "cancelled" -> "Compact not run (stopped)"
                else -> "Compacting the context"
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The end of the owner's bubble: copy, when it was sent, and its delivery. One tick: stored on the server. Two ticks: the agent has it (steered in, or its turn started). */
@Composable
private fun ColumnScope.DeliveryLine(item: UserItem, busy: Boolean, color: Color) {
    val (ticks, label) = when (item.state) {
        "sending" -> "" to "Sending…"
        "uploading" -> "" to "Uploading files…"
        "waiting" -> "" to "Waiting for connection…"
        "failed" -> "" to "Not sent · tap to resend"
        "cancelled" -> "" to "Not run (stopped)"
        "delivered" -> "✓✓" to if (item.how == "steered") "Steered" else ""
        "queued", "steering" -> "✓" to if (item.delivery == "queue" || busy) "Queued" else ""
        else -> "" to ""
    }
    val text = remember(item) { sentText(item) }
    MessageFoot(text, item.at, color.copy(alpha = 0.75f), Modifier.align(Alignment.End)) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelSmall, color = color.copy(alpha = 0.75f))
        if (ticks.isNotEmpty()) {
            Text(
                ticks,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (ticks == "✓✓") MaterialTheme.colorScheme.primary else color.copy(alpha = 0.7f),
                letterSpacing = (-2).sp,
            )
        }
    }
}

@Composable
private fun ThoughtRow(key: String, text: String) {
    var open by remember { mutableStateOf(false) }
    val hold = LocalHoldRow.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { hold(key); open = !open }.animateContentSize().padding(horizontal = 4.dp),
    ) {
        Text(
            if (open) text else "Thinking: " + text.lineSequence().firstOrNull().orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (open) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WorkRow(item: WorkItem, busy: Boolean, live: Boolean, loadImage: suspend (String) -> ImageBitmap?) {
    val viewer = LocalImageViewer.current
    WorkCard(item, busy, live) { tool ->
        val refs = tool.images.map { ImageRef.Tool(it) }
        tool.images.forEachIndexed { i, name -> ToolImage(name, loadImage, onOpen = { viewer?.open?.invoke(refs, i) }) }
    }
}

/** A picture from a tool result, full card width; tap it to see it full screen. */
@Composable
private fun ToolImage(name: String, load: suspend (String) -> ImageBitmap?, onOpen: () -> Unit) {
    var failed by remember(name) { mutableStateOf<String?>(null) }
    val bitmap by produceState<ImageBitmap?>(null, name) {
        value = try {
            load(name) ?: run { failed = "Not connected to Krewd"; null }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = e.message ?: "Could not load the image"
            null
        }
    }
    val shape = RoundedCornerShape(10.dp)
    val image = bitmap
    if (image != null) {
        Image(
            image,
            contentDescription = "Image from the tool result",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().aspectRatio(image.width.toFloat() / image.height.coerceAtLeast(1)).clip(shape).clickable(onClick = onOpen),
        )
    } else {
        Box(
            Modifier.fillMaxWidth().height(96.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            val error = failed
            if (error != null) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
    }
}




/** The + menu's two actions, set by the composer each time it is drawn (plain fields: read only on a tap). */
private class AddActions {
    var files: () -> Unit = {}
    var camera: () -> Unit = {}
}
