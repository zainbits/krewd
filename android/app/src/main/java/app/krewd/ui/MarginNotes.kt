/**
 * Margin notes: the owner's replies to single parts of an agent's message, like comments on a document.
 *
 * Every top-level part of a reply (a paragraph, a heading, one item of a list, a code block, a table, a quote) is a
 * [NoteTarget], and so is each item of a list nested in an item, inside its item: the item's own lines (its head) note
 * all of it, a nested item just itself (see [markdownBlocks] for the ids). Swipe it right to note it (Settings > Chat
 * can turn the swipe off), or select words and pick Note in the selection menu, next to its own Copy, to quote just
 * those. A tap does nothing, so reading and selecting stay as they were. Each note gets a number and a color, shows on its part, and waits in the [NoteTray] above the composer with a field for what to
 * say about it, which holds files at its caret like the composer's text (RefField). They go together with the next message, where [SentNotes] shows them as quote cards: tap one to jump
 * back to its part.
 *
 * The pictures and files a reply handed back are parts too, `f<i>` of the row they are in: noted, they get a ring and
 * their number on the corner ([NoteLook.Ring]), and the note quotes their name and path.
 *
 * A part that scrolls sideways (a code block, a table) registers its scroll state in [LocalNoteScrolls]: a swipe
 * right only notes it when it is already at its start, decided when the finger goes down. Otherwise the swipe
 * scrolls it, as before.
 */
package app.krewd.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.krewd.R
import app.krewd.data.PendingFile
import app.krewd.data.Noted
import app.krewd.data.ReplyNote
import app.krewd.data.UserItem
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Note colors by number (1 is the first), dark ink on each. */
private val NOTE_COLORS = listOf(
    Color(0xFFFF8A3D), Color(0xFF5AC8FA), Color(0xFFB48CFF), Color(0xFF4CD98A), Color(0xFFFF6B8B), Color(0xFFF2C744),
)
internal val NOTE_INK = Color(0xFF16120E)

fun noteColor(number: Int): Color = NOTE_COLORS[(number - 1).mod(NOTE_COLORS.size)]

/** How far a part slides before letting go notes it, and how far it can go. */
private val SWIPE_NOTE = 64.dp
private val SWIPE_MAX = 96.dp
private const val FLASH_MS = 1_400

/** What the chat gives its replies' parts: notes on them, the tapped one, and what tapping and swiping do. */
@Stable
class NoteHooks(
    val swipe: Boolean,
    /** Note numbers (from 1) by the ref of the part they quote. */
    val marks: Map<String, List<Int>>,
    /** The part a tapped quote card jumped to, lit for a moment. */
    val flash: String?,
    /** A note on a whole part: its ref and its text. */
    val onNote: (ref: String, quote: String) -> Unit,
    /** A note on words selected in the reply with [itemKey] (its Markdown is [text]). */
    val onSelectionNote: (itemKey: String, text: String, quote: String) -> Unit,
)

val LocalNoteHooks = compositionLocalOf<NoteHooks?> { null }

/** The timeline key of the reply being drawn; parts outside a reply (handovers, previews) take no notes. */
val LocalNoteItem = staticCompositionLocalOf<String?> { null }

/** Sideways scrolls inside the part being drawn (code, tables): a swipe notes the part only when they are at their start. */
val LocalNoteScrolls = staticCompositionLocalOf<SnapshotStateList<ScrollState>?> { null }

/** Code blocks open wrapped or not: the last pick of any block's Wrap button, kept with the app's settings. */
class CodeWrap(val default: Boolean, val set: (Boolean) -> Unit)

val LocalCodeWrap = staticCompositionLocalOf { CodeWrap(false) {} }

/**
 * A part inside another part (an item of a nested list inside its item): the inner one marks the finger it got, so
 * the outer one, which sees each touch first, leaves that swipe to it. The item's own lines still swipe the outer one.
 */
private class InnerTouch { var pointer: PointerId? = null }

private val LocalInnerTouch = staticCompositionLocalOf<InnerTouch?> { null }

/** Registers a part's sideways [scroll] with the part around it, for the swipe (see [LocalNoteScrolls]). */
@Composable
fun RegisterNoteScroll(scroll: ScrollState) {
    val scrolls = LocalNoteScrolls.current ?: return
    DisposableEffect(scroll, scrolls) {
        scrolls.add(scroll)
        onDispose { scrolls.remove(scroll) }
    }
}

/** How a noted part is lit. */
sealed interface NoteLook {
    /** Behind the text, out into the chat's side margin, with the numbers there. */
    data object Text : NoteLook
    /** Within its own bounds: a part drawn inside a clipped box (a table's row), which shows its numbers itself. */
    data object Inset : NoteLook
    /** A ring over something that fills its own shape (a picture, a file), as wide as it is, with the numbers on its corner. */
    data class Ring(val corner: Dp) : NoteLook
}

/** One part of a reply that takes margin notes (see the file comment). Outside a reply it is just [content]. */
@Composable
fun NoteTarget(blockId: String, plain: () -> String, look: NoteLook = NoteLook.Text, content: @Composable () -> Unit) {
    val inset = look == NoteLook.Inset
    val ring = look as? NoteLook.Ring
    val width = if (ring == null) Modifier.fillMaxWidth() else Modifier
    val hooks = LocalNoteHooks.current
    val item = LocalNoteItem.current
    if (hooks == null || item == null) {
        content()
        return
    }
    val ref = "$item#$blockId"
    val marks = hooks.marks[ref].orEmpty()
    val scrolls = remember { mutableStateListOf<ScrollState>() }
    // The part around this one scrolls sideways (a table, for its rows): this one waits for it to be back at its start too.
    val outerScrolls = LocalNoteScrolls.current
    val outerTouch = LocalInnerTouch.current
    val innerTouch = remember { InnerTouch() }
    val slide = remember { Animatable(0f) }
    val flash = remember { Animatable(0f) }
    val pop = remember { Animatable(1f) }
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val notePx = with(density) { SWIPE_NOTE.toPx() }
    val maxPx = with(density) { SWIPE_MAX.toPx() }
    val accent = MaterialTheme.colorScheme.primary
    val mark = marks.firstOrNull()?.let(::noteColor)
    val currentHooks by androidx.compose.runtime.rememberUpdatedState(hooks)
    val currentPlain by androidx.compose.runtime.rememberUpdatedState(plain)

    LaunchedEffect(hooks.flash == ref) {
        if (hooks.flash == ref) {
            bring.bringIntoView()
            flash.snapTo(1f)
            flash.animateTo(0f, tween(FLASH_MS))
        }
    }

    Box(width) {
        if (slide.value > 1f) {
            val reached = (slide.value / notePx).coerceIn(0f, 1f)
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    // Rides just left of the sliding text: it comes in from off the screen's edge, never over the words.
                    .offset { IntOffset((slide.value - 44.dp.toPx()).roundToInt(), 0) }
                    .graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                    .size(28.dp)
                    .background(accent.copy(alpha = 0.15f + 0.85f * (if (reached >= 1f) 1f else reached * 0.5f)), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_reply_24),
                    contentDescription = null,
                    tint = if (reached >= 1f) MaterialTheme.colorScheme.onPrimary else accent,
                    // Stands upright, turns as the swipe goes on, and lands level at the note point.
                    modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = 90f * (1f - reached) },
                )
            }
        }
        Box(
            width
                .bringIntoViewRequester(bring)
                .offset { IntOffset(slide.value.roundToInt(), 0) }
                .then(
                    if (!hooks.swipe) Modifier
                    else Modifier.pointerInput(ref, outerTouch) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            outerTouch?.pointer = down.id
                            // Code or a table scrolled sideways: this swipe scrolls it back first.
                            if (scrolls.any { it.value > 0 } || outerScrolls?.any { it.value > 0 } == true) return@awaitEachGesture
                            val slop = viewConfiguration.touchSlop
                            val longPress = viewConfiguration.longPressTimeoutMillis
                            var total = Offset.Zero
                            var claimed = false
                            var armed = false
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (claimed) change.consume()
                                    break
                                }
                                if (!claimed) {
                                    // A part inside this one took the finger (it went down there after this one saw it).
                                    if (innerTouch.pointer == down.id) break
                                    // Someone else's gesture, a second finger, or a long press (selecting words).
                                    if (change.isConsumed || event.changes.size > 1) break
                                    if (change.uptimeMillis - down.uptimeMillis > longPress) break
                                    total += change.positionChange()
                                    if (total.getDistance() <= slop) continue
                                    if (total.x > 0 && abs(total.x) > abs(total.y) * 1.5f) claimed = true else break
                                } else {
                                    total += change.positionChange()
                                }
                                change.consume()
                                val x = ((total.x - slop) * 0.8f).coerceIn(0f, maxPx)
                                scope.launch { slide.snapTo(x) }
                                val nowArmed = x >= notePx
                                if (nowArmed != armed) {
                                    armed = nowArmed
                                    if (armed) {
                                        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                        scope.launch {
                                            pop.animateTo(1.35f, tween(70))
                                            pop.animateTo(1f, spring(dampingRatio = 0.3f, stiffness = Spring.StiffnessMediumLow))
                                        }
                                    }
                                }
                            }
                            if (claimed) {
                                if (armed) currentHooks.onNote(ref, currentPlain())
                                scope.launch { slide.animateTo(0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy)) }
                            }
                        }
                    },
                )
                .then(if (ring == null) Modifier else Modifier.drawWithContent {
                    drawContent()
                    val lit = if (flash.value > 0f) accent.copy(alpha = flash.value) else mark ?: return@drawWithContent
                    val line = 3.dp.toPx()
                    drawRoundRect(
                        lit, Offset(line / 2, line / 2), Size(size.width - line, size.height - line),
                        CornerRadius(ring.corner.toPx() - line / 2), Stroke(line),
                    )
                })
                .then(if (ring != null) Modifier else Modifier.drawBehind {
                    // Drawn into the chat's side margin, so the text does not move (inset: within the part itself).
                    val out = if (inset) 0f else 8.dp.toPx()
                    val lit = when {
                        flash.value > 0f -> accent.copy(alpha = 0.28f * flash.value)
                        mark != null -> mark.copy(alpha = if (inset) 0.14f else 0.08f)
                        else -> Color.Transparent
                    }
                    val topLeft = if (inset) Offset.Zero else Offset(-out, -3.dp.toPx())
                    val card = if (inset) size else Size(size.width + out + 4.dp.toPx(), size.height + 6.dp.toPx())
                    val radius = CornerRadius(if (inset) 0f else 10.dp.toPx())
                    if (lit != Color.Transparent) drawRoundRect(lit, topLeft, card, radius)
                    val bar = mark
                    if (bar != null) {
                        // The bar is the card's left edge, clipped to its rounded shape, so the corners cut it.
                        val edge = Path().apply { addRoundRect(RoundRect(Rect(topLeft, card), radius)) }
                        clipPath(edge) { drawRect(bar, topLeft, Size(3.dp.toPx(), card.height)) }
                    }
                }),
        ) {
            CompositionLocalProvider(LocalNoteScrolls provides scrolls, LocalInnerTouch provides innerTouch) { content() }
            if (marks.isNotEmpty() && !inset) {
                Column(Modifier.align(Alignment.TopStart).offset(x = if (ring != null) (-5).dp else (-16).dp, y = (-4).dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    marks.forEach { NoteBadge(it, small = true) }
                }
            }
        }
    }
}

/**
 * A quote as the tray and sent notes show it: a quoted table row (Markdown with the table's head line) as
 * `cell · cell`, the head on the first line and the row on the next; a picture or file (`noteQuote`) by its name;
 * anything else on one line.
 */
fun shownQuote(quote: String): String {
    FILE_QUOTE.matchEntire(quote)?.let { return "${it.groupValues[1]} · ${it.groupValues[2]}" }
    val lines = quote.trim().lines()
    if (lines.size < 2 || !lines.all { Regex("^\\|.*\\|$").matches(it.trim()) }) return quote.replace(Regex("\\s+"), " ").trim()
    return lines
        .filterNot { Regex("^\\|[\\s|:-]*\\|$").matches(it.trim()) }
        .joinToString("\n") { line -> line.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|")).joinToString(" · ") { it.trim().replace("\\|", "|") } }
}

/** A note's number in its color. */
@Composable
fun NoteBadge(number: Int, small: Boolean = false) {
    val size = if (small) 15.dp else 20.dp
    Box(Modifier.size(size).background(noteColor(number), CircleShape), contentAlignment = Alignment.Center) {
        Text(
            number.toString(),
            color = NOTE_INK,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = if (small) 9.sp else 11.sp, lineHeight = if (small) 9.sp else 11.sp),
        )
    }
}

private val FILE_QUOTE = Regex("(Picture|File) (.+?): /.+")

private object NoteMenuKey

/**
 * Adds Note to the selection menu of a reply: it quotes the selected words. Compose does not hand out the selected
 * text, so Note runs the menu's own Copy and reads the clipboard back (the words are on the clipboard too).
 */
@Composable
fun Modifier.noteSelectionMenu(onQuote: (String) -> Unit): Modifier {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val copy = remember { arrayOfNulls<TextContextMenuItem>(1) }
    val current by androidx.compose.runtime.rememberUpdatedState(onQuote)
    return this
        .filterTextContextMenuComponents { c ->
            if (c is TextContextMenuItem && c.key == TextContextMenuKeys.CopyKey) copy[0] = c
            true
        }
        .appendTextContextMenuComponents {
            item(NoteMenuKey, "Note") {
                val copyItem = copy[0]
                if (copyItem == null) {
                    close()
                    return@item
                }
                val clips = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                fun clip(): String? = runCatching { clips.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull()
                val before = clip()
                copyItem.onClick(this)
                scope.launch {
                    // Copy writes the clipboard a moment later; the same words as before arrive unchanged.
                    repeat(16) { tries ->
                        val now = clip()
                        if (!now.isNullOrBlank() && (now != before || tries >= 4)) {
                            current(now)
                            return@launch
                        }
                        delay(25)
                    }
                }
            }
        }
}

/** The notes waiting for the next message, above the composer: each with its quote (tap: show it) and a field. */
@Composable
fun NoteTray(
    notes: List<ReplyNote>,
    /** The message's files; a note's text places its own. */
    files: List<PendingFile>,
    focus: Int?,
    onFocused: () -> Unit,
    onJump: (ReplyNote) -> Unit,
    onText: (Int, String) -> Unit,
    onRemove: (Int) -> Unit,
    onClear: () -> Unit,
    /** Where the caret is in a note's text; the last argument: it just came into that note's field. */
    onCaret: (ReplyNote, Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /** Inside the composer, with the message being edited: no panel and no title of its own. */
    inside: Boolean = false,
) {
    if (notes.isEmpty()) return
    val looks = rememberFileLooks(files)
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = if (inside) Color.Transparent else colors.surfaceContainerHigh,
        border = if (inside) null else androidx.compose.foundation.BorderStroke(app.krewd.constants.ShellDimensions.PILL_BORDER_WIDTH, colors.outlineVariant),
        shadowElevation = if (inside) 0.dp else 2.dp,
    ) {
        Column(if (inside) Modifier.padding(horizontal = 4.dp, vertical = 6.dp) else Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 8.dp)) {
            if (!inside) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (notes.size == 1) "1 note · goes with your message" else "${notes.size} notes · go with your message",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                Text(
                    "Clear",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClear).padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            Column(
                Modifier.heightIn(max = if (inside) 180.dp else 230.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                notes.forEachIndexed { i, note ->
                    androidx.compose.runtime.key(note.key) {
                        NoteCard(
                            number = i + 1,
                            note = note,
                            files = files,
                            looks = looks,
                            focus = focus == i,
                            onFocused = onFocused,
                            onJump = { onJump(note) },
                            onText = { onText(i, it) },
                            onRemove = { onRemove(i) },
                            onCaret = { at, came -> onCaret(note, at, came) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteCard(
    number: Int,
    note: ReplyNote,
    files: List<PendingFile>,
    looks: FileLooks,
    focus: Boolean,
    onFocused: () -> Unit,
    onJump: () -> Unit,
    onText: (String) -> Unit,
    onRemove: () -> Unit,
    onCaret: (Int, Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tone = noteColor(number)
    // The field's own text while it is typed in; a new [ReplyNote.rev] (a file put in) brings the note's text back in.
    var value by remember(note.rev) {
        mutableStateOf(TextFieldValue(note.note, TextRange(if (note.rev == 0) note.note.length else note.caret.coerceIn(0, note.note.length))))
    }
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    // The accent bar is part of the card: clipped to its rounded shape, so the corners cut it.
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bring)
            .clip(shape)
            .background(colors.surfaceContainerHighest)
            .drawBehind { drawRect(tone, Offset.Zero, Size(3.dp.toPx(), size.height)) }
            .padding(start = 10.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.padding(top = 1.dp)) { NoteBadge(number) }
        Column(Modifier.weight(1f)) {
            Text(
                shownQuote(note.quote),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onJump),
            )
            RefField(
                value = value,
                onValueChange = {
                    if (it.text != value.text) onText(it.text)
                    value = it
                    onCaret(it.selection.end, false)
                },
                looks = { _, key -> looks.of(key) },
                looksKey = looks.key,
                hint = "Your note on this…",
                textColor = colors.onSurface,
                hintColor = colors.onSurfaceVariant.copy(alpha = 0.7f),
                ink = colors.primary,
                colors = RefColors(
                    chip = colors.surfaceContainerHigh.toArgb(), text = colors.onSurface.toArgb(), muted = colors.onSurfaceVariant.toArgb(),
                    failed = colors.errorContainer.toArgb(), onFailed = colors.onErrorContainer.toArgb(),
                ),
                commandRanges = emptyList(),
                maxLines = 7,
                textSizeSp = 14f,
                lineHeightSp = 20f,
                files = files,
                takeKeyboard = focus,
                onKeyboardTaken = onFocused,
                onFocused = {
                    onCaret(value.selection.end, true)
                    scope.launch { bring.bringIntoView() }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
        Box(
            Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_close_24), contentDescription = "Remove note", tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
    }
}

/** Note [n] of the message a reply answers, behind its number there: what it was on (a tap shows it), what it said. */
@Composable
fun NotedCard(noted: Noted, n: Int, known: (String) -> Boolean, onOpenChat: (String) -> Unit, onJump: (ReplyNote) -> Unit) {
    val note = noted.notes.getOrNull(n - 1) ?: return
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.clickable(enabled = note.ref != null, onClickLabel = "Show where it is") { onJump(note) }.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoteBadge(n)
            Text(shownQuote(note.quote), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis)
        }
        if (note.note.isNotBlank()) TypedMarkdown(note.note, noted.files, noted.chats, known, colors.onSurface, colors.surfaceContainerHighest, onOpenChat, small = true, selectable = false)
    }
}

/** A sent message's notes, as quote cards in its bubble, with the files placed in them; tap one to jump to the part it quotes. */
@Composable
fun SentNotes(item: UserItem, ink: Color, paper: Color, known: (String) -> Boolean, onOpenChat: (String) -> Unit, onJump: (ReplyNote) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item.notes.forEachIndexed { i, note ->
            val tone = noteColor(i + 1)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x22000000))
                    .drawBehind { drawRect(tone, Offset.Zero, Size(3.dp.toPx(), size.height)) }
                    .clickable(enabled = note.ref != null) { onJump(note) }
                    .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NoteBadge(i + 1, small = true)
                    Text(
                        shownQuote(note.quote),
                        style = MaterialTheme.typography.labelMedium,
                        color = ink.copy(alpha = 0.72f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (note.note.isNotBlank()) {
                    // A tap anywhere on a note jumps, so its text cannot be selected.
                    TypedMarkdown(note.note, item.attachments, item.chats, known, ink, Color(0x22000000).compositeOver(paper), onOpenChat, small = true, selectable = false)
                }
            }
        }
    }
}
