package app.krewd.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.krewd.Connection
import app.krewd.KrewdViewModel
import app.krewd.LocalKrewdColors
import app.krewd.R
import app.krewd.UiState
import app.krewd.constants.ShellDimensions
import app.krewd.data.Board
import app.krewd.data.BoardCard
import app.krewd.data.BoardResources
import app.krewd.data.CardRef
import app.krewd.data.Stage
import app.krewd.data.cardLine
import app.krewd.data.cardTime
import app.krewd.data.cardsByStage
import app.krewd.data.madeIn
import app.krewd.data.movedTo
import app.krewd.data.sizeWords
import app.krewd.data.stagesFor
import app.krewd.data.usedWords
import io.github.zainbits.cohesion.GlassBackdrop
import io.github.zainbits.meniscus.MeniscusNavBarDefaults
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToInt

/*
 * The task board: ideas and tasks as cards in six stages, kept in order by a manager agent (server board.py). On the
 * phone it is one list by stage, what waits for the owner first; the web shows six columns. Its sheets are in
 * BoardSheets.kt, a card's page in CardScreen.kt.
 */

/** The manager is not one of the crew: its own body and colour, whichever agent it runs on. */
val ManagerLook = KrewdLook(FaceBody.Egg, Color(0xFFA8C8FF))

/** How long a Backlog and a Done section are until Show all. */
private const val BACKLOG_SHOWN = 5
private const val RESOURCES_EVERY_MS = 15_000L

/** The one sheet open over the board, a card's page or a card's chat. */
sealed interface BoardSheet {
    data object NewCard : BoardSheet
    data class EditIdea(val cardId: String) : BoardSheet
    data object Manager : BoardSheet
    data object Agent : BoardSheet
    data class Switch(val engine: String) : BoardSheet
    data class Check(val answer: app.krewd.data.StartAnswer) : BoardSheet
    data class Stops(val cardId: String) : BoardSheet
}

@Stable
class BoardUi {
    var sheet by mutableStateOf<BoardSheet?>(null)
    /** Cards being started now, so a second tap does nothing. */
    var starting by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Starts a card; when it does not fit, the sheet says why and what can be done. */
    fun start(viewModel: KrewdViewModel, id: String, how: String? = null, done: (Boolean) -> Unit = {}) {
        if (id in starting) return
        starting = starting + id
        viewModel.startCard(id, how) { answer ->
            starting = starting - id
            // An urgent card asks too, but goes straight to what could stop for it.
            if (answer != null && !answer.started && how == null) {
                sheet = if (answer.card.urgent && answer.check?.canWait != false) BoardSheet.Stops(id) else BoardSheet.Check(answer)
            }
            done(answer != null)
        }
    }

    fun move(viewModel: KrewdViewModel, card: BoardCard, stage: Stage) =
        if (stage == Stage.Progress) start(viewModel, card.id) else viewModel.moveCard(card.id, stage)
}

/** Dragging an Assigned card to another place, and the card whose menu is open. */
@Stable
private class CardHold {
    var held by mutableStateOf<String?>(null)
    var menu by mutableStateOf<String?>(null)
    /** Where the finger took the card, and how far it went, in the list's pixels. */
    var from by mutableFloatStateOf(0f)
    var moved by mutableFloatStateOf(0f)
    /** The order while dragging, and until the server has it. */
    var order by mutableStateOf<List<String>?>(null)
}

@Composable
fun BoardScreen(state: UiState, viewModel: KrewdViewModel, padding: PaddingValues, listState: LazyListState, ui: BoardUi, backdrop: GlassBackdrop?) {
    val board = state.board
    val colors = MaterialTheme.colorScheme
    val online = state.connection is Connection.Online
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(online, board != null) {
        if (online && board != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.loadBoardResources()
                delay(RESOURCES_EVERY_MS)
            }
        }
    }
    // The times count down while nothing else changes.
    val now by produceState(java.time.Instant.now()) { while (true) { delay(30_000); value = java.time.Instant.now() } }
    val stages = remember(state.cards) { cardsByStage(state.cards) }
    var allBacklog by rememberSaveable { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val hold = remember { CardHold() }
    val haptics = LocalHapticFeedback.current
    var deleting by remember { mutableStateOf<BoardCard?>(null) }

    if (board == null) {
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            Text(
                if (online) "This Krewd server has no board yet. Update and restart it, then the board shows here." else "The board shows once Krewd is connected.",
                style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp),
            )
        }
        return
    }

    // The order on screen: the dragged one until the server's order is the same.
    val assigned = stages.getValue(Stage.Assigned)
    LaunchedEffect(assigned.map { it.id }, hold.held) {
        if (hold.held == null && hold.order != null) { delay(1_500); hold.order = null }
    }
    val shownAssigned = hold.order?.let { order -> assigned.sortedBy { c -> order.indexOf(c.id).let { if (it < 0) Int.MAX_VALUE else it } } } ?: assigned

    // What the list holds, in order: used to draw it and to scroll to a stage.
    val sections = Stage.LIST.mapNotNull { stage ->
        val cards = if (stage == Stage.Assigned) shownAssigned else stages.getValue(stage)
        if (cards.isEmpty()) null else stage to when {
            stage == Stage.Backlog && !allBacklog -> cards.take(BACKLOG_SHOWN)
            stage == Stage.Done && !showDone -> emptyList()
            else -> cards
        }
    }
    val jump: (Stage) -> Unit = { stage ->
        if (stage == Stage.Done) showDone = true
        var at = 2 // the memory card and the chips
        for ((s, cards) in sections) { if (s == stage) break; at += 1 + cards.size }
        scope.launch { listState.animateScrollToItem(at) }
    }

    val cardsNow by rememberUpdatedState(state.cards)
    val orderNow by rememberUpdatedState(shownAssigned.map { it.id })
    val edge = with(LocalDensity.current) { 96.dp.toPx() }

    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                contentPadding = padding,
                verticalArrangement = Arrangement.spacedBy(3.dp),
                // Hold a card for its menu, or hold and move an Assigned one to another place. In the first pass, so
                // the list does not scroll and the card is not clicked under a held finger.
                modifier = Modifier.fillMaxSize().pointerInput(listState) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val early = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                                if (c == null || !c.pressed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull true
                            }
                            @Suppress("UNREACHABLE_CODE") true
                        }
                        if (early != null || listState.isScrollInProgress) return@awaitEachGesture
                        val start = listState.layoutInfo.viewportStartOffset
                        val y = down.position.y + start
                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }
                        val id = (item?.key as? String)?.takeIf { it.startsWith("card-") }?.removePrefix("card-") ?: return@awaitEachGesture
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val draggable = cardsNow.firstOrNull { it.id == id }?.stage == Stage.Assigned
                        hold.held = id
                        hold.from = item.offset.toFloat()
                        hold.moved = 0f
                        var dragged = false
                        var last = down.position.y
                        while (true) {
                            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            if (c == null) { dragged = false; hold.order = null; break }
                            c.consume()
                            if (!c.pressed) {
                                if (dragged) {
                                    val order = orderNow
                                    val next = order.getOrNull(order.indexOf(id) + 1)
                                    viewModel.moveCard(id, Stage.Assigned, placed = true, before = next)
                                } else hold.menu = id
                                break
                            }
                            hold.moved += c.position.y - last
                            last = c.position.y
                            if (!draggable || (!dragged && kotlin.math.abs(hold.moved) < viewConfiguration.touchSlop)) continue
                            dragged = true
                            val info = listState.layoutInfo
                            val mine = info.visibleItemsInfo.firstOrNull { it.key == "card-$id" } ?: continue
                            val middle = hold.from + hold.moved + mine.size / 2f
                            val order = orderNow
                            val over = info.visibleItemsInfo.firstOrNull { o ->
                                val other = (o.key as? String)?.removePrefix("card-")
                                other != id && other in order && middle >= o.offset && middle < o.offset + o.size
                            }
                            if (over != null) {
                                hold.order = movedTo(order, id, order.indexOf((over.key as String).removePrefix("card-")))
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                            }
                            // Near an end of the screen the list moves on under the finger.
                            val push = when {
                                c.position.y < edge * 1.6f -> -edge / 8
                                c.position.y > size.height - edge * 2 -> edge / 8
                                else -> 0f
                            }
                            if (push != 0f) scope.launch { listState.scrollBy(push) }
                        }
                        hold.held = null
                    }
                },
            ) {
                item(key = "memory") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MemoryCard(state.boardResources, board, onManager = { ui.sheet = BoardSheet.Manager })
                        state.waits.firstOrNull { it.manager && it.sessionId == board.sessionId }?.let { w ->
                            WaitCard(w, "Board manager", groupShape(0, 1), now, online,
                                onOpen = { viewModel.openSession(w.sessionId) }, onCancel = { viewModel.cancelWait(w) },
                                onWake = { viewModel.wakeWait(w) }, onReset = { viewModel.resetWait(w) })
                        }
                    }
                }
                item(key = "chips") { StageChips(stages, onPick = jump) }
                if (state.cards.isEmpty()) item(key = "empty") {
                    Text(
                        "Nothing on the board yet. Drop an idea below: a few words are enough. When you assign it, the manager writes the prompt, plans what it needs and starts it when the computer has room.",
                        style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp, vertical = 24.dp),
                    )
                }
                sections.forEach { (stage, cards) ->
                    val all = stages.getValue(stage)
                    item(key = "stage-${stage.id}") {
                        StageTitle(
                            stage.title, all.size,
                            link = when {
                                stage == Stage.Assigned -> if (all.any { it.byOwner }) "Your order" else if (all.any { it.planned }) "Manager's order" else null
                                stage == Stage.Backlog && all.size > BACKLOG_SHOWN -> if (allBacklog) "Show less" else "Show all"
                                stage == Stage.Done -> if (showDone) "Hide" else "Show"
                                else -> null
                            },
                            onLink = {
                                when (stage) {
                                    Stage.Assigned -> board.sessionId?.let(viewModel::openSession)
                                    Stage.Backlog -> allBacklog = !allBacklog
                                    Stage.Done -> showDone = !showDone
                                    else -> {}
                                }
                            },
                        )
                    }
                    items(cards, key = { "card-" + it.id }) { card ->
                        val i = cards.indexOf(card)
                        val held = hold.held == card.id
                        Box(
                            if (held) Modifier.zIndex(1f).graphicsLayer {
                                val at = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "card-${card.id}" }?.offset
                                if (at != null && card.stage == Stage.Assigned) translationY = hold.from + hold.moved - at
                                scaleX = 1.02f
                                scaleY = 1.02f
                            } else Modifier.animateItem(),
                        ) {
                            SwipeCard(card, state, viewModel, ui, corner = if (held) 28.dp else groupEndCorner(i, cards.size), onDelete = { deleting = card }) {
                                CardRow(
                                    card = card, board = board, state = state, now = now,
                                    place = if (stage == Stage.Assigned) placeOf(card, cards) else null,
                                    shape = if (held) RoundedCornerShape(28.dp) else groupShape(i, cards.size),
                                    starting = card.id in ui.starting,
                                    onClick = { viewModel.openCardOrChat(card) },
                                    onMenu = { hold.menu = card.id },
                                    onAnswer = { viewModel.openBlocker(card) },
                                    onPause = { viewModel.pauseCard(card.id) },
                                )
                            }
                            KrewdMenu(hold.menu == card.id, onDismiss = { hold.menu = null }, backdrop = backdrop) {
                                CardMenu(card, viewModel, ui, onDone = { hold.menu = null }, onDelete = { hold.menu = null; deleting = card })
                            }
                        }
                    }
                }
            }
            // Taps on the gaps around the bar and the nav bar do not reach the cards behind them.
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)
                    .height(MeniscusNavBarDefaults.BottomGap + MeniscusNavBarDefaults.Height + ASK_BAR_GAP + ASK_BAR_HEIGHT)
                    .pointerInput(Unit) { detectTapGestures { } },
            )
        }
    }
    deleting?.let { card -> DeleteCardDialog(card, onDismiss = { deleting = null }) { deleting = null; viewModel.deleteCard(card.id) } }
}

/** "1", "2" for the cards that will start by themselves in this order, "?" for one the manager has not planned. */
private fun placeOf(card: BoardCard, assigned: List<BoardCard>): String =
    if (!card.planned) "?" else (assigned.filter { it.planned }.indexOf(card) + 1).toString()

@Composable
internal fun DeleteCardDialog(card: BoardCard, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete this card?") },
        text = { Text(if (card.sessionId == null) "“${card.title}” leaves the board." else "“${card.title}” leaves the board. Its chat stays under Tasks.") },
        confirmButton = { TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A card's menu: every stage it can go to, urgent, its page and delete. The same on the board, its page and its chat. */
@Composable
internal fun CardMenu(card: BoardCard, viewModel: KrewdViewModel, ui: BoardUi, onDone: () -> Unit, onDelete: () -> Unit, page: Boolean = true) {
    KrewdMenuHeader("Move to")
    stagesFor(card).forEach { stage ->
        KrewdMenuItem(
            stage.title,
            hint = when (stage) {
                Stage.Progress -> if (card.sessionId == null) "Starts its agent" else "Goes on where it stopped"
                Stage.Paused -> if (card.stage == Stage.Progress) "Stops it and frees its memory" else null
                else -> null
            },
        ) { onDone(); ui.move(viewModel, card, stage) }
    }
    KrewdMenuDivider()
    KrewdMenuItem("Urgent", checked = card.urgent) { onDone(); viewModel.editCard(card.id, JSONObject().put("urgent", !card.urgent)) }
    if (page) KrewdMenuItem("Card details", hint = if (card.sessionId != null) "The idea, the prompt and the plan" else null) { onDone(); viewModel.openCardPage(card.id) }
    KrewdMenuItem("Delete", color = MaterialTheme.colorScheme.error, onClick = onDelete)
}

/** Swipe right for the usual next step, left for the step back or out. */
@Composable
private fun SwipeCard(card: BoardCard, state: UiState, viewModel: KrewdViewModel, ui: BoardUi, corner: Dp, onDelete: () -> Unit, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ok = LocalKrewdColors.current.ok
    fun to(stage: Stage, label: String, icon: Int, tint: Color) = SwipeAction(label, icon, tint) { close -> close(); ui.move(viewModel, card, stage) }
    val delete = SwipeAction("Delete", R.drawable.ic_delete_24, colors.error) { close -> close(); onDelete() }
    val next = when (card.stage) {
        Stage.Backlog -> to(Stage.Assigned, "Assign", R.drawable.ic_check_24, colors.primary)
        Stage.Assigned -> to(Stage.Progress, "Start", R.drawable.ic_play_24, colors.primary)
        Stage.Paused -> to(Stage.Progress, "Go on", R.drawable.ic_play_24, colors.primary)
        Stage.Review -> to(Stage.Done, "Done", R.drawable.ic_check_24, ok)
        Stage.Progress -> if (card.state == "running" || card.state == "background") to(Stage.Review, "To review", R.drawable.ic_check_24, colors.primary) else null
        Stage.Done -> to(Stage.Review, "Back to review", R.drawable.ic_reply_24, colors.primary)
    }
    val back = when (card.stage) {
        Stage.Assigned -> listOf(to(Stage.Backlog, "Backlog", R.drawable.ic_reply_24, colors.secondary), delete)
        Stage.Progress -> listOf(to(Stage.Paused, "Pause", R.drawable.ic_pause_24, colors.secondary))
        Stage.Backlog -> listOf(delete, SwipeAction(if (card.urgent) "Not urgent" else "Urgent", R.drawable.ic_bolt_24, LocalKrewdColors.current.needs) { close ->
            close(); viewModel.editCard(card.id, JSONObject().put("urgent", !card.urgent))
        })
        else -> listOf(delete)
    }
    LiquidSwipeActions(actions = back, startActions = listOfNotNull(next), cardCorner = corner) { _, _ -> content() }
}

/** The computer's memory, what chats outside the board take of it, and the manager's one line. */
@Composable
private fun MemoryCard(use: BoardResources?, board: Board, onManager: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (use != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    MemoryBar("RAM", use.ramUsed, use.outRam, use.ramTotal, Modifier.weight(1f))
                    if (use.gpuTotal > 0) MemoryBar("GPU", use.gpuUsed, use.outVram, use.gpuTotal, Modifier.weight(1f))
                }
                if (use.outChats > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(9.dp).clip(RoundedCornerShape(2.5.dp)).background(colors.primary.copy(alpha = 0.5f)))
                    Text(outsideWords(use), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Open the manager", onClick = onManager),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CrewFace(ManagerLook, managerFace(board), 26.dp, description = "The manager")
                Text(managerLine(board), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        }
    }
}

internal fun managerFace(board: Board) = if (board.failed) FaceState.Error else if (board.sweeping || board.working) FaceState.Thinking else FaceState.Idle

private fun managerLine(board: Board) = if (board.sweeping) "Sweeping the board: planning the new cards and their order." else if (board.working) "Thinking about the board…" else board.note

internal fun outsideWords(use: BoardResources): String {
    val who = if (use.outChats == 1) "1 chat outside the board uses" else "${use.outChats} chats outside the board use"
    val gpu = if (use.outVram >= 100L shl 20) " and ${sizeWords(use.outVram)} on the GPU" else ""
    return "$who ${sizeWords(use.outRam)}$gpu"
}

@Composable
private fun MemoryBar(label: String, used: Long, outside: Long, total: Long, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val all = if (total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else 0f
    val out = if (total > 0) (outside.toFloat() / total).coerceIn(0f, all) else 0f
    Column(modifier.semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(usedWords(used, total), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        val track = colors.surfaceContainerHighest
        val ink = if (all > 0.92f) LocalKrewdColors.current.needs else colors.primary
        Box(Modifier.fillMaxWidth().height(6.dp).drawBehind {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = r)
            // What the board and the machine use, then the part of the chats outside the board.
            drawRoundRect(ink.copy(alpha = 0.5f), size = Size(size.width * all, size.height), cornerRadius = r)
            drawRoundRect(ink, size = Size(size.width * (all - out), size.height), cornerRadius = r)
        })
    }
}

@Composable
private fun StageChips(stages: Map<Stage, List<BoardCard>>, onPick: (Stage) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val side = ShellDimensions.CONTENT_HORIZONTAL_PADDING
    // As wide as the screen, so the chips go under its edge instead of stopping short of it.
    LazyRow(
        Modifier.padding(top = 9.dp).layout { measurable, limits ->
            val out = side.roundToPx()
            val wide = limits.maxWidth + 2 * out
            val row = measurable.measure(limits.copy(minWidth = wide, maxWidth = wide))
            layout(limits.maxWidth, row.height) { row.place(-out, 0) }
        },
        contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(Stage.entries, key = { it.id }) { stage ->
            val n = stages.getValue(stage).size
            KrewdPill(onClick = { onPick(stage) }, enabled = n > 0, glass = false, height = 34.dp, color = colors.surfaceContainer, scrollAxis = androidx.compose.foundation.gestures.Orientation.Horizontal) {
                Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val ink = LocalContentColor.current.copy(alpha = if (n > 0) 1f else 0.5f)
                    Text(stage.title, style = MaterialTheme.typography.labelLarge, color = ink)
                    Text("$n", style = MaterialTheme.typography.labelLarge, color = ink.copy(alpha = 0.55f))
                }
            }
        }
    }
}

@Composable
private fun StageTitle(title: String, count: Int, link: String?, onLink: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Text("$count", style = MaterialTheme.typography.titleSmall, color = colors.outline, modifier = Modifier.padding(start = 8.dp).weight(1f))
        if (link != null) TextButton(onClick = onLink, modifier = Modifier.height(36.dp), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(link) }
        else Box(Modifier.height(36.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardRow(
    card: BoardCard, board: Board, state: UiState, now: java.time.Instant, place: String?, shape: RoundedCornerShape, starting: Boolean,
    onClick: () -> Unit, onMenu: () -> Unit, onAnswer: () -> Unit, onPause: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    Surface(
        onClick = onClick, shape = shape, color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().semantics { onLongClick("Move or change this card") { onMenu(); true } },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 13.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (place != null) Box(Modifier.size(26.dp).background(colors.surfaceContainerHighest, CircleShape), contentAlignment = Alignment.Center) {
                Text(place, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            } else if (card.stage != Stage.Backlog) CrewFace(lookFor(card.engine ?: board.engine, state.engines), cardFace(card, state), 26.dp, animate = card.stage == Stage.Progress)
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(card.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    val time = if (starting) "starting" else cardTime(card, board.times, now) ?: shortAge(card.stageAt)
                    if (time.isNotEmpty()) Text(time, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                val line = cardLine(card, board.blocked)
                if (line.isNotBlank()) Text(
                    line, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (card.needsYou || card.asks) needsInk() else colors.onSurfaceVariant, modifier = Modifier.padding(top = 1.dp),
                )
                CardChips(card, Modifier.padding(top = 7.dp), links = boardLinks(card, state))
                if (card.stage == Stage.Progress && card.progress != null) ProgressLine(card.progress / 100f, Modifier.padding(top = 9.dp, end = 40.dp))
                if (card.needsYou) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onAnswer, colors = ButtonDefaults.buttonColors(containerColor = krewd.needs, contentColor = krewd.onNeeds)) { Text(card.action) }
                    FilledTonalButton(onClick = onPause) { Text("Pause it") }
                }
            }
        }
    }
}

internal fun cardFace(card: BoardCard, state: UiState): FaceState = when {
    card.stage == Stage.Paused -> FaceState.Asleep
    card.needsYou -> FaceState.NeedsYou
    card.stage == Stage.Progress -> state.session(card.sessionId)?.takeIf { it.isBusy }?.let { faceOf(it, state.live[it.id]) } ?: FaceState.Thinking
    else -> FaceState.Done
}

@Composable
internal fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(modifier.fillMaxWidth().height(4.dp).semantics { contentDescription = "${(fraction * 100).roundToInt()}% done" }.drawBehind {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        drawRoundRect(color, size = Size(size.width * fraction.coerceIn(0f, 1f), size.height), cornerRadius = r)
    })
}

/** What a card is, in chips: its project, what it needs, and what it waits for. Its [page] has controls for the first ones. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CardChips(card: BoardCard, modifier: Modifier = Modifier, page: Boolean = false, links: List<CardLink> = emptyList()) {
    val colors = MaterialTheme.colorScheme
    val krewd = LocalKrewdColors.current
    val open = card.stage == Stage.Assigned || card.stage == Stage.Backlog
    val chips = buildList {
        if (!page && card.urgent && card.stage != Stage.Done && card.stage != Stage.Review) add(Triple("Urgent", colors.errorContainer, colors.onErrorContainer))
        if (card.needsYou) add(Triple(if (card.blockKind in listOf("failure", "interrupted")) "Stopped" else if (card.blockKind == "review") "Check progress" else "Needs you", krewd.needsContainer, krewd.needs))
        if (!page) card.project?.let { add(Triple(it, colors.surfaceContainerHighest, colors.onSurfaceVariant)) }
        if (card.stage != Stage.Done && card.stage != Stage.Review) card.weight?.let {
            add(if (card.heavy == true) Triple(it, krewd.needsContainer, krewd.needs) else Triple(it, krewd.ok.copy(alpha = 0.16f), krewd.ok))
        }
        if (open && card.asks) add(Triple("Question for you", krewd.needsContainer, krewd.needs))
        else if (open && card.toCheck) add(Triple("Prompt to check", krewd.needsContainer, krewd.needs))
        if (card.stage == Stage.Assigned && !card.planned) add(Triple("Not planned yet", colors.surfaceContainerHighest, colors.onSurfaceVariant))
        if (card.parked) add(Triple("Your changes wait", colors.surfaceContainerHighest, colors.onSurfaceVariant))
        if (card.stage == Stage.Backlog && card.files.isNotEmpty()) add(Triple(if (card.files.size == 1) "1 file" else "${card.files.size} files", colors.surfaceContainerHighest, colors.onSurfaceVariant))
    }
    if (chips.isEmpty() && links.isEmpty()) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { (text, back, ink) -> BoardChip(text, back, ink) }
        links.forEach { link ->
            val ink = if (link.onOpen != null) colors.onSecondaryContainer else colors.onSurfaceVariant
            Row(
                if (link.onOpen != null) Modifier.clip(RoundedCornerShape(8.dp)).background(colors.secondaryContainer).clickable(onClick = link.onOpen).padding(horizontal = 8.dp, vertical = 4.dp)
                else Modifier.padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(link.icon), contentDescription = null, tint = ink, modifier = Modifier.size(13.dp))
                Text(link.text, style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The way between a card and the chat that made it: a chip that opens it, or only words without [onOpen]. */
internal class CardLink(val icon: Int, val text: String, val onOpen: (() -> Unit)? = null)

/** On the board only words: a tap anywhere on a card opens that card, and the links are inside. */
internal fun boardLinks(card: BoardCard, state: UiState): List<CardLink> = buildList {
    val made = madeIn(state.cards, card.sessionId)
    if (made.isNotEmpty()) add(CardLink(R.drawable.ic_ph_arrow_bend_down_right_24, madeWords(made)))
    val from = card.fromChat
    if (from != null && (card.stage == Stage.Backlog || card.stage == Stage.Assigned)) {
        add(CardLink(R.drawable.ic_ph_arrow_bend_left_up_24, "From: ${state.session(from.id)?.title ?: from.title}"))
    }
}

/** On a card's page, which has its own row for the chat it came from. */
internal fun pageLinks(card: BoardCard, state: UiState, onOpenCard: (BoardCard) -> Unit, onOpenChat: (String) -> Unit): List<CardLink> {
    val made = madeIn(state.cards, card.sessionId)
    if (made.isEmpty()) return emptyList()
    return listOf(
        CardLink(R.drawable.ic_ph_arrow_bend_down_right_24, madeWords(made)) {
            // Several: its chat has them all.
            if (made.size == 1) onOpenCard(made[0]) else card.sessionId?.let(onOpenChat)
        },
    )
}

private fun madeWords(made: List<BoardCard>) = if (made.size == 1) "Made 1 card" else "Made ${made.size} cards"

@Composable
internal fun BoardChip(text: String, back: Color, ink: Color) {
    val readable = if (ink == LocalKrewdColors.current.needs) needsInk() else ink
    Text(
        text, style = MaterialTheme.typography.labelMedium, color = readable, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.background(back, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** Amber words. On the light theme amber does not read, so words take the normal colour there. */
@Composable
internal fun needsInk(): Color = if (MaterialTheme.colorScheme.surface.luminanceOver(0.5f)) MaterialTheme.colorScheme.onSurface else LocalKrewdColors.current.needs

private fun Color.luminanceOver(level: Float) = (0.2126f * red + 0.7152f * green + 0.0722f * blue) > level

/** The manager's face in a ring that shows how full its context is. */
@Composable
internal fun ManagerFace(board: Board, size: Dp) {
    val colors = MaterialTheme.colorScheme
    val used = board.context ?: 0f
    val ring = if (used >= 0.7f) contextTone(used) else colors.primary
    Box(
        Modifier.size(size).drawBehind {
            val w = this.size.minDimension * 0.085f
            val box = Size(this.size.width - w, this.size.height - w)
            drawArc(colors.onSurface.copy(alpha = 0.16f), -90f, 360f, false, Offset(w / 2, w / 2), box, style = Stroke(w))
            if (used > 0f) drawArc(ring, -90f, 360f * used, false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
        },
        contentAlignment = Alignment.Center,
    ) { CrewFace(ManagerLook, managerFace(board), size * 0.72f, description = "Its context is ${(used * 100).roundToInt()}% full") }
}

/** At the top right of the board, level with its title: the manager, and Sweep. */
@Composable
fun BoardActions(state: UiState, viewModel: KrewdViewModel, ui: BoardUi, modifier: Modifier = Modifier) {
    val board = state.board ?: return
    val colors = MaterialTheme.colorScheme
    val tight = LocalConfiguration.current.screenWidthDp < 390 || LocalDensity.current.fontScale > 1.15f
    // Not a LiquidRow: that draws all its pills in one colour, and Sweep has its own.
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KrewdPill(onClick = { ui.sheet = BoardSheet.Manager }, modifier = Modifier.semantics { contentDescription = "Manager" }) {
            Row(Modifier.padding(start = 7.dp, end = if (tight) 7.dp else 15.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ManagerFace(board, 34.dp)
                if (!tight) Text("Manager", style = MaterialTheme.typography.labelLarge)
            }
        }
        val busy = board.sweeping
        val can = state.connection is Connection.Online && !busy
        KrewdPill(onClick = viewModel::sweepBoard, enabled = can, glassTint = colors.primary, color = colors.primary, contentColor = if (LocalKrewdGlass.current.on) Color.Unspecified else colors.onPrimary) {
            Row(Modifier.padding(horizontal = 15.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(painterResource(R.drawable.ic_refresh_24), contentDescription = if (tight) "Sweep the board" else null, modifier = Modifier.size(19.dp))
                if (!tight) Text(if (busy) "Sweeping" else "Sweep", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** The board's floating bar above the nav bar: one tap to drop an idea. */
@Composable
fun BoxScope.BoardIdeaBar(state: UiState, viewModel: KrewdViewModel, ui: BoardUi) {
    if (state.board == null) return
    val draft = remember(ui.sheet) { app.krewd.data.Refs.words(viewModel.messageDraft(app.krewd.CARD_DRAFT)).replace('\n', ' ') }
    val files = state.draft(app.krewd.CARD_DRAFT).size
    KrewdPill(
        onClick = { ui.sheet = BoardSheet.NewCard },
        height = ASK_BAR_HEIGHT,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(
                start = MeniscusNavBarDefaults.SideMargin, end = MeniscusNavBarDefaults.SideMargin,
                bottom = MeniscusNavBarDefaults.BottomGap + MeniscusNavBarDefaults.Height + ASK_BAR_GAP,
            )
            .fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(painterResource(R.drawable.ic_ph_plus_24), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Text(
                draft.ifBlank { if (files > 0) (if (files == 1) "1 file waits in your new card" else "$files files wait in your new card") else "Drop an idea in Backlog…" },
                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = LocalContentColor.current.copy(alpha = if (draft.isBlank()) 0.7f else 1f), modifier = Modifier.weight(1f),
            )
        }
    }
}
