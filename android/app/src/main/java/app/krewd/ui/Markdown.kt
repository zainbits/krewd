/**
 * Markdown rendering for agent replies and the owner's messages (TypedText.kt), built on commonmark-java (with GFM tables, strikethrough
 * and autolinks) and drawn with Compose Material 3.
 *
 * Renders headings, paragraphs, bullet and ordered lists (nested, tight or loose), block quotes,
 * thematic breaks, fenced and indented code blocks (language label, Wrap toggle, Copy button), Mermaid diagrams
 * (```mermaid blocks drawn as pictures, Mermaid.kt),
 * GFM tables (aligned, horizontally scrollable columns), HTML as plain text, and inline emphasis,
 * strong, strikethrough, code spans, links, image alt text and line breaks. Partial (streaming)
 * Markdown is fine: commonmark always yields a valid tree for any prefix of a document.
 */
package app.krewd.ui

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.withAnnotation
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.krewd.data.noteTags
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.ListBlock
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser
import org.commonmark.node.ListItem
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import app.krewd.data.Attachment
import androidx.compose.runtime.CompositionLocalProvider
import org.commonmark.node.Image as MdImage
import org.commonmark.node.Text as MdText

private val parser: Parser = Parser.builder()
    .extensions(listOf(TablesExtension.create(), StrikethroughExtension.create(), AutolinkExtension.create()))
    .build()

/** Parses agent Markdown, after [listBreaks] so numbered lists under a label line stay lists. */
private fun parse(text: String): Node = parser.parse(listBreaks(text))

/** Parses the owner's own text, to be finished by [finishTyped]. */
internal fun parseTyped(text: String): Node = parser.parse(typedMarkdown(text))

private val ORDERED_START = Regex("^\\d{1,9}[.)] ")
private val LIST_MARKER = Regex("^\\s*([-*+]|\\d{1,9}[.)])( |$)")

/**
 * CommonMark lets an ordered list break into a paragraph only when it starts at 1, so a label line followed by
 * `5. ...` (a list continued from an earlier group) becomes one run-on paragraph. Agents write that all the time;
 * put a blank line before such a list start so it renders as a list. Code fences and lines inside lists are left alone.
 */
internal fun listBreaks(text: String): String {
    if (!text.contains('\n')) return text
    val lines = text.split('\n')
    val out = StringBuilder(text.length + 16)
    var fence = false
    var previous = ""
    var inList = false // a list item seen with no blank line since: its lazy lines are not labels
    for ((i, line) in lines.withIndex()) {
        if (i > 0) out.append('\n')
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) fence = !fence
        else if (!fence && ORDERED_START.containsMatchIn(line) && previous.isNotBlank() &&
            !inList && !previous[0].isWhitespace() &&
            !previous.startsWith("|") && !previous.startsWith(">")
        ) out.append('\n')
        out.append(line)
        previous = if (fence) "" else line
        if (line.isBlank()) inList = false else if (!fence && LIST_MARKER.containsMatchIn(line)) inList = true
    }
    return out.toString()
}

private val TABLE_MAX_COLUMN = 280.dp
private const val COPIED_MS = 1_500L

/** Theme-derived values the (non-composable) inline builder needs. */
private data class MdStyle(val codeBackground: Color, val links: TextLinkStyles, val uriHandler: UriHandler, val noted: Int = 0)

/** The margin notes the reply being drawn answers: how many, and each one's card, shown at its number there. */
class Answers(val count: Int, val card: @Composable (n: Int, close: () -> Unit) -> Unit)
val LocalAnswers = staticCompositionLocalOf<Answers?> { null }

/** The handed-back files the reply being drawn shows; its [FileBlock]s name them by index. */
private val LocalReplyFiles = staticCompositionLocalOf<List<Attachment>> { emptyList() }

/**
 * Renders [text] as Markdown. Wrap in a SelectionContainer to make it selectable. [shows]: files the reply handed
 * back, shown where it names them (PlacedFiles.kt), and [names]: all it names, which are links elsewhere.
 */
@Composable
fun Markdown(
    text: String,
    modifier: Modifier = Modifier,
    notes: Boolean = true,
    fade: ((Int) -> Float)? = null,
    shows: List<Attachment> = emptyList(),
    names: List<Attachment> = emptyList(),
) {
    if (names.isNotEmpty()) {
        val document = remember(text, shows, names) {
            parse(text).also {
                placeFiles(it, shows.map(Attachment::path), ::blockPlain)
                linkFiles(it, names.map(Attachment::path))
            }
        }
        val host = LocalHanded.current
        val uris = LocalUriHandler.current
        val links = remember(names, host, uris) {
            object : UriHandler {
                override fun openUri(uri: String) { names.firstOrNull { it.path == uri && host != null }?.let { host!!.open(it) } ?: uris.openUri(uri) }
            }
        }
        CompositionLocalProvider(LocalReplyFiles provides shows, LocalUriHandler provides links) { Markdown(document, modifier, notes) }
        return
    }
    val document = remember(text) { parse(text) }
    if (fade != null) {
        // The paragraph or heading being written fades its newest characters in (StreamText.kt).
        val last = remember(document) {
            var n: Node? = document.lastChild
            while (n is ListBlock || n is ListItem || n is BlockQuote) n = n.lastChild
            n?.takeIf { it is Paragraph || it is Heading }
        }
        if (last != null) {
            CompositionLocalProvider(LocalFade provides (last to fade)) { Markdown(document, modifier, notes) }
            return
        }
    }
    Markdown(document, modifier, notes)
}

/** The block being written and how faded its last characters are, while a reply streams in. */
private val LocalFade = compositionLocalOf<Pair<Node, (Int) -> Float>?> { null }

/** [base] with its newest characters see-through, as [fade] says (by distance from the end). */
private fun faded(base: AnnotatedString, fade: (Int) -> Float, color: Color): AnnotatedString {
    var i = base.length - 1
    var runEnd = -1
    var runAlpha = 1f
    val spans = ArrayList<Triple<Int, Int, Float>>()
    while (i >= 0) {
        // Ten steps of opacity are smooth to the eye and keep the spans few.
        val a = (fade(base.length - 1 - i) * 10).toInt() / 10f
        if (a >= 1f) break
        if (runEnd < 0 || a != runAlpha) {
            if (runEnd >= 0) spans += Triple(i + 1, runEnd, runAlpha)
            runEnd = i + 1
            runAlpha = a
        }
        i--
    }
    if (runEnd >= 0) spans += Triple(i + 1, runEnd, runAlpha)
    if (spans.isEmpty()) return base
    return AnnotatedString.Builder(base).apply {
        spans.forEach { (from, to, a) -> addStyle(SpanStyle(color = color.copy(alpha = color.alpha * a)), from, to) }
    }.toAnnotatedString()
}

/** An already parsed text, which takes no margin notes. */
@Composable
internal fun MarkdownTree(document: Node) = Markdown(document, Modifier, notes = false)

@Composable
private fun Markdown(document: Node, modifier: Modifier, notes: Boolean) {
    val colors = MaterialTheme.colorScheme
    val uriHandler = LocalUriHandler.current
    val noted = LocalAnswers.current?.count ?: 0
    val style = remember(colors, uriHandler, noted) {
        MdStyle(
            codeBackground = colors.surfaceContainerHighest,
            links = TextLinkStyles(style = SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)),
            uriHandler = uriHandler,
            noted = noted,
        )
    }
    Box(modifier) { Blocks(document, style, depth = 0, targets = notes) }
}

/**
 * A reply that is still streaming in: everything up to its last finished paragraph is drawn once and left alone,
 * and only the paragraph being written is parsed and laid out again as it grows. Drawing the whole reply again for
 * every few words made long replies stutter. The part being written takes no margin notes until it is done.
 */
@Composable
fun LiveMarkdown(text: String, fade: ((Int) -> Float)?, modifier: Modifier = Modifier) {
    val cut = stableEnd(text)
    if (cut <= 0) {
        Markdown(text, modifier, notes = false, fade = fade)
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Markdown(remember(text.substring(0, cut)) { text.substring(0, cut) })
        Markdown(text.substring(cut), notes = false, fade = fade)
    }
}

/** Where the last blank line outside a code fence ends: text before it is finished blocks. */
private fun stableEnd(text: String): Int {
    var fence = false
    var lineStart = 0
    var cut = 0
    var blankAfter = false
    while (lineStart < text.length) {
        val nl = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val line = text.substring(lineStart, nl)
        if (line.trimStart().startsWith("```")) fence = !fence
        if (!fence && line.isBlank() && nl < text.length && blankAfter) cut = nl + 1
        blankAfter = !line.isBlank()
        lineStart = nl + 1
    }
    // Only a cut with real text after it; otherwise the whole reply is the part being written.
    return if (cut in 1 until text.length && text.substring(cut).isNotBlank()) cut else 0
}

/**
 * The parts of a reply that take margin notes, as (block id, plain text), in the ids [NoteTarget] uses: `b<i>` for
 * the i-th top-level block, `b<i>.<j>` for the j-th item of a top-level list, and `b<i>.<j>.<k>` (and deeper) for the
 * items of lists nested in an item, counted on across all of that item's nested lists, and `b<i>.<j>` for the j-th
 * body row of a top-level table. An item or a table comes before its nested items or rows, and its own lines (an
 * item's head, a table's head row) note all of it.
 */
fun markdownBlocks(text: String): List<Pair<String, String>> = buildList {
    fun items(list: ListBlock, id: String, from: Int): Int {
        var j = from
        for (item in list.children()) {
            val own = "$id.${j++}"
            add(own to blockPlain(item))
            var k = 0
            for (child in item.children()) if (child is ListBlock) k = items(child, own, k)
        }
        return j
    }
    parse(text).children().forEachIndexed { i, node ->
        when (node) {
            is LinkReferenceDefinition -> Unit
            is ListBlock -> items(node, "b$i", 0)
            is TableBlock -> {
                add("b$i" to blockPlain(node))
                tableBodyRows(node).forEachIndexed { j, row -> add("b$i.$j" to blockPlain(row)) }
            }
            else -> add("b$i" to blockPlain(node))
        }
    }
}

/** A table's rows under its head, in order. */
private fun tableBodyRows(table: TableBlock): List<TableRow> =
    table.children().filter { it !is TableHead }.flatMap { it.children() }.filterIsInstance<TableRow>()

/** A row's cells as plain text, a `|` inside one escaped. */
private fun rowCells(row: TableRow): List<String> =
    row.children().filterIsInstance<TableCell>().map { cell -> cell.children().joinToString("") { plainText(it) }.trim().replace("|", "\\|") }

/** One body row of [table] quoted as Markdown with the table's head line, so the quote says which column is which. */
internal fun tableRowQuote(table: TableBlock, row: TableRow): String {
    val head = table.children().filterIsInstance<TableHead>().flatMap { it.children() }.filterIsInstance<TableRow>().firstOrNull()?.let(::rowCells).orEmpty()
    val lines = if (head.isEmpty()) listOf(rowCells(row)) else listOf(head, head.map { "---" }, rowCells(row))
    return lines.joinToString("\n") { "| ${it.joinToString(" | ")} |" }
}

/** A block's text as the owner sees it: marks stripped, lines and list items kept apart, code as it is. */
private fun blockPlain(node: Node): String = plainText(node).trim()

private fun plainText(node: Node): String = buildString {
    fun walk(n: Node) {
        when (n) {
            is MdText -> append(n.literal)
            is Code -> append(n.literal)
            is FencedCodeBlock -> append(n.literal.orEmpty().removeSuffix("\n"))
            is IndentedCodeBlock -> append(n.literal.orEmpty().removeSuffix("\n"))
            is HtmlBlock -> append(n.literal.orEmpty().trimEnd())
            is HtmlInline -> append(n.literal.orEmpty())
            is SoftLineBreak -> append(' ')
            is HardLineBreak -> append('\n')
            is FileBlock -> append(n.plain.orEmpty())
            is FiledParagraph -> append(n.plain)
            is TableCell -> { n.children().forEach { walk(it) }; if (n.next != null) append(" | ") }
            is TableRow -> { n.children().forEach { walk(it) }; append('\n') }
            else -> {
                n.children().forEach { walk(it) }
                if (n is org.commonmark.node.Block && n.next != null && n !is ListBlock) append('\n')
            }
        }
    }
    walk(node)
}

/** Markdown reduced to one plain line (marks stripped, whitespace collapsed), for notifications. */
fun markdownPreview(text: String): String {
    val out = StringBuilder()
    fun walk(node: Node) {
        when (node) {
            is MdText -> out.append(node.literal)
            is Code -> out.append(node.literal)
            is FencedCodeBlock -> out.append(' ').append(node.literal.orEmpty())
            is IndentedCodeBlock -> out.append(' ').append(node.literal.orEmpty())
            is SoftLineBreak, is HardLineBreak -> out.append(' ')
            else -> {
                node.children().forEach { walk(it) }
                // Separate blocks (paragraphs, list items, cells) so their words do not run together.
                if (node is org.commonmark.node.Block) out.append(' ')
            }
        }
    }
    walk(parse(text))
    return out.toString().replace(Regex("\\s+"), " ").trim()
}

private fun Node.children(): List<Node> = buildList {
    var child = firstChild
    while (child != null) { add(child); child = child.next }
}

// ---- Blocks ----

/**
 * [targets]: these are a reply's top-level parts, which take margin notes (a list, item by item). [itemNoteId]: these
 * are the blocks of a noted list item with that id, whose nested lists take notes item by item too (see
 * [markdownBlocks]).
 */
@Composable
private fun Blocks(parent: Node, style: MdStyle, depth: Int, gap: Dp = 8.dp, targets: Boolean = false, itemNoteId: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        var nested = 0
        var i = -1
        parent.children().forEach { node ->
            // Previews put in beside the blocks do not count: a part's id is the same with and without them.
            i += (node as? FileBlock)?.parts ?: 1
            when {
                node is FileBlock -> Block(node, style, depth) // each preview is a part of its own
                itemNoteId != null && node is ListBlock -> {
                    ListView(node, style, depth, noteId = itemNoteId, noteFrom = nested)
                    nested += node.children().size
                }
                !targets || node is LinkReferenceDefinition -> Block(node, style, depth)
                node is ListBlock -> ListView(node, style, depth, noteId = "b$i")
                // The whole table, and inside it each body row on its own.
                node is TableBlock -> NoteTarget("b$i", plain = { blockPlain(node) }) { Table(node, style, noteId = "b$i") }
                else -> NoteTarget("b$i", plain = { blockPlain(node) }) { Block(node, style, depth) }
            }
        }
    }
}

@Composable
private fun fadedText(node: Node, style: MdStyle, color: Color): AnnotatedString {
    val base = remember(node, style) { inlineText(node, style) }
    val fade = LocalFade.current
    return if (fade != null && fade.first === node) faded(base, fade.second, color) else base
}

@Composable
private fun Block(node: Node, style: MdStyle, depth: Int) {
    val body = MaterialTheme.typography.bodyLarge
    val onSurface = MaterialTheme.colorScheme.onSurface
    when (node) {
        is Heading -> MdText(fadedText(node, style, onSurface), headingStyle(node.level), onSurface, style.codeBackground)
        is Paragraph -> MdText(fadedText(node, style, onSurface), body, onSurface, style.codeBackground)
        is ListBlock -> ListView(node, style, depth)
        is BlockQuote -> Quote(node, style, depth)
        is ThematicBreak -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        is FencedCodeBlock -> {
            val code = node.literal.orEmpty().removeSuffix("\n")
            val language = node.info?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
            // A diagram is drawn once its fence is closed; while it streams in it shows as code.
            if (language.equals("mermaid", ignoreCase = true) && node.closingFenceLength != null && code.isNotBlank()) {
                MermaidBlock(code)
            } else {
                CodeBlock(code = code, language = language, closed = node.closingFenceLength != null)
            }
        }
        is IndentedCodeBlock -> CodeBlock(code = node.literal.orEmpty().removeSuffix("\n"), language = null)
        is TableBlock -> Table(node, style)
        is HtmlBlock -> Text(node.literal.orEmpty().trimEnd(), style = body, color = onSurface)
        is FileBlock -> {
            val files = LocalReplyFiles.current
            val ids = node.shows.filter { it in files.indices }
            DisableSelection { HandedGroup(ids.map { files[it] }, ids, Modifier.padding(vertical = 2.dp)) }
        }
        is LinkReferenceDefinition -> Unit
        else -> if (node.firstChild != null) Blocks(node, style, depth)
    }
}

@Composable
private fun headingStyle(level: Int): TextStyle {
    val t = MaterialTheme.typography
    val base = when (level) {
        1 -> t.titleLarge
        2 -> t.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp)
        3 -> t.titleMedium
        else -> t.titleSmall
    }
    return base.copy(fontWeight = FontWeight.SemiBold)
}

/** [noteId]: each item takes margin notes as `<noteId>.<noteFrom + index>`, and so do the items of its nested lists. */
@Composable
private fun ListView(list: ListBlock, style: MdStyle, depth: Int, noteId: String? = null, noteFrom: Int = 0) {
    val start = (list as? OrderedList)?.markerStartNumber ?: 1
    val bullet = when (depth % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
    val itemGap = if (list.isTight) 2.dp else 8.dp
    val typed = LocalTyped.current != null
    Column(verticalArrangement = Arrangement.spacedBy(itemGap)) {
        list.children().forEachIndexed { index, item ->
            val itemId = noteId?.let { "$it.${noteFrom + index}" }
            val row = @Composable {
                Row {
                    Text(
                        text = if (list is OrderedList) "${start + index}." else bullet,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier.widthIn(min = 18.dp).padding(end = 8.dp),
                    )
                    Box(Modifier.weight(1f, fill = !typed)) {
                        Blocks(item, style, depth + 1, gap = if (list.isTight) 4.dp else 8.dp, itemNoteId = itemId)
                    }
                }
            }
            if (itemId != null) NoteTarget(itemId, plain = { blockPlain(item) }) { row() } else row()
        }
    }
}

@Composable
private fun Quote(quote: BlockQuote, style: MdStyle, depth: Int) {
    val bar = MaterialTheme.colorScheme.primary
    Box(
        (if (LocalTyped.current == null) Modifier.fillMaxWidth() else Modifier)
            .clip(RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .drawBehind { drawRect(bar, size = Size(3.dp.toPx(), size.height)) }
            .padding(start = 15.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
    ) { Blocks(quote, style, depth) }
}

@Composable
private fun CodeBlock(code: String, language: String?, closed: Boolean = true) {
    val wrapPick = LocalCodeWrap.current
    var wrap by remember { mutableStateOf(wrapPick.default) }
    var copies by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    RegisterNoteScroll(scroll)
    LaunchedEffect(copies) {
        if (copies > 0) { copied = true; delay(COPIED_MS); copied = false }
    }
    val colors = MaterialTheme.colorScheme
    // Colours come once the block is complete (a fence still streaming in stays plain), worked out off the main thread.
    val context = LocalContext.current
    val dark = colors.surface.luminance() < 0.5f
    val grammar = remember(language) { CodeLanguages.scopeFor(language) }
    val highlighted by produceState(CodeHighlight.cached(code, grammar, dark), code, grammar, dark, closed) {
        value = CodeHighlight.cached(code, grammar, dark)
        if (value == null && grammar != null && closed) value = CodeHighlight.highlight(context, code, grammar, dark)
    }
    val shown = remember(code, highlighted) { highlightedText(code, highlighted) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            DisableSelection {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = language.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    BarButton("Wrap", active = wrap) {
                        wrap = !wrap
                        wrapPick.set(wrap) // the next code block opens the same way
                    }
                    BarButton(if (copied) "Copied" else "Copy", active = copied) {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("code", code)))
                            copies++
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Box(Modifier.fillMaxWidth().then(if (wrap) Modifier else Modifier.horizontalScroll(scroll))) {
                SelectionContainer {
                    Text(
                        text = shown,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
                        fontFamily = FontFamily.Monospace,
                        color = colors.onSurface,
                        softWrap = wrap,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun BarButton(label: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

/** A table's row: in the head or not, the row, and each cell paired with its rendered text. */
private class TableLine(val header: Boolean, val row: TableRow, val cells: List<Pair<TableCell, AnnotatedString>>)

/** The width of the column of note numbers a table gets while one of its rows has a note. */
private val TABLE_NOTE_GUTTER = 22.dp

/**
 * [noteId]: a reply's top-level table; each body row takes margin notes as `<noteId>.<j>` (the head row is the
 * table's, whose note covers it all). A noted row's numbers stand in a column before its cells.
 */
@Composable
private fun Table(table: TableBlock, style: MdStyle, noteId: String? = null) {
    val rows = remember(table, style) {
        table.children().flatMap { section ->
            section.children().filterIsInstance<TableRow>().map { row ->
                TableLine(section is TableHead, row, row.children().filterIsInstance<TableCell>().map { it to inlineText(it, style) })
            }
        }
    }
    if (rows.isEmpty()) return
    val columns = rows.maxOf { it.cells.size }
    if (columns == 0) return
    val colors = MaterialTheme.colorScheme
    val text = MaterialTheme.typography.bodyMedium
    val headerText = text.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val typed = LocalTyped.current
    val widths = remember(rows, text, density) {
        val capPx = with(density) { TABLE_MAX_COLUMN.roundToPx() }
        val px = IntArray(columns)
        for (line in rows) line.cells.forEachIndexed { i, (cell, content) ->
            val measured = measurer.measure(content, style = if (line.header || cell.isHeader) headerText else text, softWrap = false, maxLines = 1)
            // A picture or chip in the owner's text is wider than the character that stands for it.
            val refs = typed?.let { look -> content.refIds().sumOf { id -> look.refs.inline[id]?.let { with(density) { it.placeholder.width.roundToPx() } } ?: 0 } } ?: 0
            px[i] = maxOf(px[i], minOf(measured.size.width + refs + 1, capPx))
        }
        px.map { with(density) { it.toDp() } + 16.dp }
    }
    val shape = RoundedCornerShape(8.dp)
    val scroll = rememberScrollState()
    RegisterNoteScroll(scroll)
    val hooks = LocalNoteHooks.current
    val item = LocalNoteItem.current
    val rowIds = remember(rows, noteId) {
        var j = 0
        rows.map { if (it.header || noteId == null) null else "$noteId.${j++}" }
    }
    val rowMarks = rowIds.map { id -> if (id == null || hooks == null || item == null) emptyList() else hooks.marks["$item#$id"].orEmpty() }
    val gutter = rowMarks.any { it.isNotEmpty() }
    Box((if (typed == null) Modifier.fillMaxWidth() else Modifier).horizontalScroll(scroll)) {
        Column(Modifier.clip(shape).border(1.dp, colors.outlineVariant, shape)) {
            rows.forEachIndexed { r, line ->
                val header = line.header
                val cells = line.cells
                val tableRow = @Composable {
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        if (gutter) {
                            Column(
                                Modifier
                                    .width(TABLE_NOTE_GUTTER)
                                    .fillMaxHeight()
                                    .background(if (header) colors.surfaceContainerHigh else Color.Transparent)
                                    .border(0.5.dp, colors.outlineVariant)
                                    .padding(top = 7.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) { rowMarks[r].forEach { NoteBadge(it, small = true) } }
                        }
                        for (i in 0 until columns) {
                            val pair = cells.getOrNull(i)
                            val isHeader = header || pair?.first?.isHeader == true
                            Box(
                                Modifier
                                    .width(widths[i])
                                    .fillMaxHeight()
                                    .background(if (isHeader) colors.surfaceContainerHigh else Color.Transparent)
                                    .border(0.5.dp, colors.outlineVariant)
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                MdText(
                                    text = pair?.second ?: AnnotatedString(""),
                                    style = if (isHeader) headerText else text,
                                    color = colors.onSurface,
                                    codeBackground = style.codeBackground,
                                    textAlign = when (pair?.first?.alignment) {
                                        TableCell.Alignment.CENTER -> TextAlign.Center
                                        TableCell.Alignment.RIGHT -> TextAlign.End
                                        else -> TextAlign.Start
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
                val id = rowIds[r]
                if (id != null) NoteTarget(id, plain = { tableRowQuote(table, line.row) }, look = NoteLook.Inset) { tableRow() } else tableRow()
            }
        }
    }
}

// ---- Inlines ----

private const val CODE_TAG = "code-span"
private const val CODE_PAD = "\u2009"
private val CODE_RADIUS = 4.dp
private const val COMMAND_TAG = "command"
private const val NOTE_TAG = "note"
/** A badge's number, not a link's color and line. */
private val NUMBER = TextLinkStyles(SpanStyle(color = NOTE_INK, textDecoration = TextDecoration.None))

/**
 * [Text] that draws a rounded background behind inline code spans (a span background is a sharp rectangle).
 * Each wrapped line of a span gets its own rounded piece. In the owner's text, commands get their pill, and the files
 * and chats placed in it stand in the line (PlacedText.kt).
 */
@Composable
private fun MdText(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    codeBackground: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val typed = LocalTyped.current
    val refs = remember(text, typed != null) { if (typed != null) text.refIds() else emptyList() }
    if (typed != null && refs.isNotEmpty()) {
        val roomy = remember(text, style.lineHeight) { text.withRoomForRefs(style.lineHeight) }
        MarkedText(roomy, style.copy(lineHeight = TextUnit.Unspecified), color, codeBackground, modifier, textAlign, typed, refs)
    } else {
        MarkedText(text, style, color, codeBackground, modifier, textAlign, typed, refs)
    }
}

@Composable
private fun MarkedText(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    codeBackground: Color,
    modifier: Modifier,
    textAlign: TextAlign,
    typed: TypedLook?,
    refs: List<String>,
) {
    val answers = LocalAnswers.current
    if (answers != null && text.hasStringAnnotations(NOTE_TAG, 0, text.length)) {
        NumberedText(text, style, color, codeBackground, modifier, textAlign, answers)
        return
    }
    val spans = remember(text) { text.getStringAnnotations(CODE_TAG, 0, text.length) }
    val commands = remember(text) { text.getStringAnnotations(COMMAND_TAG, 0, text.length).map { it.start until it.end } }
    if (spans.isEmpty() && commands.isEmpty() && refs.isEmpty()) {
        Text(text, modifier = modifier, style = style, color = color, textAlign = textAlign)
        return
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text,
        modifier = modifier.then(if (typed != null && refs.isNotEmpty()) Modifier.refTaps({ layout }, refs, typed.refs.taps) else Modifier).commandPills(layout, commands, typed?.pill ?: Color.Transparent).drawBehind {
            val l = layout ?: return@drawBehind
            val radius = CornerRadius(CODE_RADIUS.toPx())
            val em = (style.fontSize.takeIf { it.isSpecified }?.toPx() ?: 16.sp.toPx()) * 0.9f
            for (span in spans) for (box in l.boxes(span.start, span.end, em * 1.0f, em * 1.3f)) {
                drawRoundRect(codeBackground, box.topLeft, box.size, radius)
            }
        },
        style = style,
        color = color,
        textAlign = textAlign,
        inlineContent = typed?.refs?.inline.orEmpty(),
        onTextLayout = { layout = it },
    )
}

/** Where [start] until [end] stands, line by line, from [above] the baseline and [tall] high. */
private fun TextLayoutResult.boxes(start: Int, end: Int, above: Float, tall: Float): List<Rect> {
    val last = minOf(end, layoutInput.text.length)
    if (start >= last) return emptyList()
    return (getLineForOffset(start)..getLineForOffset(last - 1)).mapNotNull { line ->
        val from = maxOf(start, getLineStart(line))
        val to = minOf(last, getLineEnd(line))
        if (from >= to) return@mapNotNull null
        val a = getBoundingBox(from)
        val b = getBoundingBox(to - 1)
        val top = getLineBaseline(line) - above
        Rect(minOf(a.left, b.left), top, maxOf(a.right, b.right), top + tall)
    }
}

/** A reply's text with margin notes' numbers in it: each a badge in its note's color, a tap shows the note above it. */
@Composable
private fun NumberedText(text: AnnotatedString, style: TextStyle, color: Color, codeBackground: Color, modifier: Modifier, textAlign: TextAlign, answers: Answers) {
    val numbers = remember(text) { text.getStringAnnotations(NOTE_TAG, 0, text.length) }
    val codes = remember(text) { text.getStringAnnotations(CODE_TAG, 0, text.length) }
    var open by remember(text) { mutableStateOf<Int?>(null) }
    val linked = remember(text) {
        AnnotatedString.Builder(text).apply {
            numbers.forEachIndexed { i, at -> addLink(LinkAnnotation.Clickable("note-${at.item}", NUMBER) { open = i }, at.start, at.end) }
        }.toAnnotatedString()
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val em = with(LocalDensity.current) { (style.fontSize.takeIf { it.isSpecified } ?: 16.sp).toPx() }
    Box(modifier) {
        Text(
            linked,
            modifier = Modifier.drawBehind {
                val l = layout ?: return@drawBehind
                val radius = CornerRadius(CODE_RADIUS.toPx())
                for (at in codes) for (box in l.boxes(at.start, at.end, em * 0.9f, em * 1.17f)) drawRoundRect(codeBackground, box.topLeft, box.size, radius)
                for (at in numbers) for (box in l.boxes(at.start, at.end, em * 0.88f, em * 1.14f)) {
                    drawRoundRect(noteColor(at.item.toInt()), box.topLeft, box.size, CornerRadius(box.height / 2))
                }
            },
            style = style, color = color, textAlign = textAlign, onTextLayout = { layout = it },
        )
        val at = open?.let(numbers::getOrNull)
        val box = at?.let { a -> layout?.boxes(a.start, a.end, em * 0.88f, em * 1.14f)?.firstOrNull() }
        if (at != null && box != null) Popup(remember(box) { AboveBox(box) }, onDismissRequest = { open = null }, properties = PopupProperties(focusable = true)) {
            DisableSelection {
                Surface(
                    shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp,
                    modifier = Modifier.padding(6.dp).widthIn(max = 320.dp),
                ) { answers.card(at.item.toInt()) { open = null } }
            }
        }
    }
}

/** Above [box] of the anchor, or under it when there is no room; always on the screen. */
private class AboveBox(private val box: Rect) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val above = anchorBounds.top + box.top.toInt() - popupContentSize.height
        val x = (anchorBounds.left + box.left.toInt()).coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width))
        return IntOffset(x, if (above >= 0) above else anchorBounds.top + box.bottom.toInt())
    }
}

private fun inlineText(parent: Node, style: MdStyle): AnnotatedString = buildAnnotatedString { appendInlines(parent, style) }

private fun AnnotatedString.Builder.appendInlines(parent: Node, style: MdStyle) {
    var node = parent.firstChild
    while (node != null) { appendInline(node, style); node = node.next }
}

private fun AnnotatedString.Builder.appendInline(node: Node, style: MdStyle) {
    when (node) {
        is MdText -> appendWords(node.literal.orEmpty(), style.noted)
        is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { appendInlines(node, style) }
        is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { appendInlines(node, style) }
        is Strikethrough -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { appendInlines(node, style) }
        is Code -> withAnnotation(CODE_TAG, "") {
            // The thin spaces are the padding; MdText draws the rounded background behind the whole span.
            withStyle(SpanStyle(fontSize = 0.9.em)) {
                append(CODE_PAD)
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(node.literal.orEmpty()) }
                append(CODE_PAD)
            }
        }
        is Link -> appendLink(node.destination, style) { appendInlines(node, if (style.noted > 0) style.copy(noted = 0) else style) }
        is MdImage -> appendLink(node.destination, style) {
            val alt = markdownPlain(node)
            append(alt.ifBlank { node.destination.orEmpty() })
        }
        is SoftLineBreak -> append(' ')
        is HardLineBreak -> append('\n')
        is HtmlInline -> append(node.literal.orEmpty())
        is RefNode -> appendRef(node.id)
        is CommandNode -> withAnnotation(COMMAND_TAG, "") { withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(node.literal) } }
        else -> appendInlines(node, style)
    }
}

/** The words of a reply; a margin note's number in them ([noteTags]) stands as its badge, drawn by [MarkedText]. */
private fun AnnotatedString.Builder.appendWords(text: String, noted: Int) {
    var from = 0
    for (tag in noteTags(text, noted)) {
        append(text, from, tag.start)
        for (n in tag.notes) {
            withAnnotation(NOTE_TAG, n.toString()) {
                withStyle(SpanStyle(fontSize = 0.72.em, fontWeight = FontWeight.Bold, color = NOTE_INK, textDecoration = TextDecoration.None)) { append("\u00a0\u00a0$n\u00a0\u00a0") }
            }
            append("\u200a") // two badges stand apart
        }
        from = tag.end
    }
    append(text, from, text.length)
}

private fun AnnotatedString.Builder.appendLink(url: String?, style: MdStyle, content: AnnotatedString.Builder.() -> Unit) {
    val destination = url.orEmpty()
    if (destination.isBlank()) { content(); return }
    // Explicit listener so a link no app can open (relative path, odd scheme) never crashes.
    val listener = LinkInteractionListener { runCatching { style.uriHandler.openUri(destination) } }
    withLink(LinkAnnotation.Url(destination, style.links, listener)) { content() }
}

/** Plain text of an inline subtree (used for image alt text). */
private fun markdownPlain(node: Node): String = buildString {
    fun walk(n: Node) {
        when (n) {
            is MdText -> append(n.literal)
            is Code -> append(n.literal)
            is SoftLineBreak, is HardLineBreak -> append(' ')
            else -> n.children().forEach { walk(it) }
        }
    }
    walk(node)
}
