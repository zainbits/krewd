/**
 * The owner's own messages as Markdown. People type into a box, not a document, so what they typed stays as they see
 * it there: every line break is one, a line's indent is kept, and a line under a list or a quote is not pulled into
 * it. [typedMarkdown] prepares the text, [finishTyped] finishes the parsed tree. The web's lib/typed.ts has the same
 * rules and test cases: change both.
 */
package app.krewd.ui

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import app.krewd.data.AgentCommand
import app.krewd.data.Attachment
import app.krewd.data.ChatRef
import app.krewd.data.Refs
import org.commonmark.node.Code
import org.commonmark.node.CustomNode
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text

private const val NBSP = '\u00a0'
private val FENCE = Regex("^(?:(`{3,})[^`]*|(~{3,}).*)$")
private val MARKER = Regex("^(?:[-*+]|\\d{1,9}[.)])(?:\\s|$)")
private val DEFINITION = Regex("^((?:\\s|>|[-*+]\\s|\\d{1,9}[.)]\\s)*)(\\[[^\\]]+]:)")
private val RULE = Regex("^(?:=+|-+)\\s*$")
private val EMPTY_HEADING = Regex("^#+\\s*$")
private val OWN_BLOCK = Regex("^(?:\\||#{1,6}\\s)")

internal fun typedMarkdown(text: String): String {
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val out = ArrayList<String>(lines.size + 8)
    var fence: String? = null
    var list = false // inside a list, blank lines included
    var shift = 0 // how far the list was indented as a whole
    var before = Above.None // the line above, when nothing blank is between
    lines.forEachIndexed { i, line ->
        var rest = line.trimStart()
        fence?.let { open ->
            out += line
            if (rest.startsWith(open) && rest.trim().all { it == open[0] }) { fence = null; before = Above.None }
            return@forEachIndexed
        }
        if (rest.isEmpty()) { out += ""; before = Above.None; return@forEachIndexed }
        var indent = line.substring(0, line.length - rest.length).replace("\t", "    ")
        if (list) indent = indent.drop(shift)
        FENCE.find(rest)?.let { m ->
            fence = m.groupValues[1].ifEmpty { m.groupValues[2] }
            if (indent.isEmpty()) list = false
            out += (if (list) indent else "") + rest
            return@forEachIndexed
        }
        // A link's definition would vanish, and a backslash at a line's end would be eaten.
        rest = DEFINITION.replace(rest) { it.groupValues[1] + "\\" + it.groupValues[2] }
        if (i < lines.lastIndex && rest.takeLastWhile { it == '\\' }.length % 2 == 1) rest += "\\"
        if (EMPTY_HEADING.matches(rest)) rest = "\\" + rest
        fun gap() { if (before != Above.None) out += "" }
        when {
            RULE.matches(rest) && before != Above.None -> {
                gap() // a rule under a line, not a heading made of that line
                out += if (rest.trim() == "-") "\\-" else rest
                if (indent.isEmpty()) list = false
                before = Above.Text
            }
            MARKER.containsMatchIn(rest) -> {
                if (!list) { shift = indent.length; indent = "" }
                if (before == Above.Text && indent.isEmpty()) gap()
                out += indent + rest
                list = true
                before = Above.List
            }
            rest.startsWith(">") -> {
                if (indent.isEmpty()) list = false
                out += (if (list) indent else "") + rest
                before = Above.Quote
            }
            else -> {
                if (before == Above.Quote || (before == Above.List && indent.isEmpty())) gap()
                if (indent.isEmpty()) list = false
                out += when {
                    list -> indent
                    OWN_BLOCK.containsMatchIn(rest) -> ""
                    else -> NBSP.toString().repeat(indent.length)
                } + rest
                before = Above.Text
            }
        }
    }
    return out.joinToString("\n")
}

private enum class Above { None, Text, List, Quote }

/** A file or chat placed in the text ([Refs]). */
internal class RefNode(val kind: String, val n: Int) : CustomNode() {
    val id get() = "$kind:$n"
}

/** One of the agent's own commands or skills in the text ([commandRanges]). */
internal class CommandNode(val literal: String) : CustomNode()

/**
 * Line breaks, indents, commands, and the files and chats placed in the text. A ref inside code reads as its name
 * ([nameOf], null when there is no such file or chat) and shows after the code. HTML is text. Returns the refs shown.
 */
internal fun finishTyped(document: Node, commands: List<AgentCommand>, nameOf: (Refs.Seg.Ref) -> String?): Set<Refs.Seg.Ref> {
    val shown = LinkedHashSet<Refs.Seg.Ref>()
    var start = true // nothing but the message's start so far: where a `/name` counts
    fun ref(seg: Refs.Seg.Ref): RefNode? = if (nameOf(seg) == null) null else RefNode(seg.kind, seg.n).also { shown += seg }
    fun inline(value: String): List<Node> = buildList {
        value.split('\n').forEachIndexed { i, line ->
            if (i > 0) add(HardLineBreak())
            val indent = line.takeWhile { it == NBSP }.length
            for (seg in Refs.segments(" ".repeat(indent) + line.substring(indent))) when (seg) {
                is Refs.Seg.Ref -> { ref(seg)?.let(::add); start = false }
                is Refs.Seg.Text -> {
                    var from = 0
                    for (r in commandRanges(seg.text, commands)) {
                        if (seg.text[r.first] == '/' && !start) continue
                        if (r.first > from) add(Text(seg.text.substring(from, r.first)))
                        add(CommandNode(seg.text.substring(r)))
                        from = r.last + 1
                    }
                    if (from < seg.text.length) add(Text(seg.text.substring(from)))
                    if (seg.text.isNotBlank()) start = false
                }
            }
        }
    }
    fun code(literal: String?): Pair<String, List<Node>> {
        val refs = ArrayList<Node>()
        val text = Refs.segments(literal.orEmpty()).joinToString("") { seg ->
            when (seg) {
                is Refs.Seg.Text -> seg.text
                is Refs.Seg.Ref -> { ref(seg)?.let(refs::add); nameOf(seg).orEmpty() }
            }
        }
        start = false
        return text to refs
    }
    fun Node.becomes(nodes: List<Node>) { nodes.forEach(::insertBefore); unlink() }
    fun Node.followedBy(nodes: List<Node>) = nodes.asReversed().forEach(::insertAfter)
    fun paragraph(nodes: List<Node>) = Paragraph().apply { nodes.forEach(::appendChild) }
    fun walk(parent: Node) {
        for (node in generateSequence(parent.firstChild) { it.next }.toList()) when (node) {
            is Text -> node.becomes(inline(node.literal))
            is SoftLineBreak -> node.becomes(listOf(HardLineBreak()))
            is HtmlInline -> node.becomes(inline(node.literal))
            is HtmlBlock -> node.becomes(listOf(paragraph(inline(node.literal.trimEnd('\n')))))
            is Code -> code(node.literal).let { (text, refs) -> node.literal = text; node.followedBy(refs) }
            is FencedCodeBlock -> code(node.literal).let { (text, refs) ->
                node.literal = text
                if (refs.isNotEmpty()) node.insertAfter(paragraph(refs))
            }
            is IndentedCodeBlock -> code(node.literal).let { (text, refs) ->
                node.literal = text
                if (refs.isNotEmpty()) node.insertAfter(paragraph(refs))
            }
            else -> walk(node)
        }
    }
    walk(document)
    return shown
}

/** How the owner's text is drawn: what its refs show and do (by [RefNode.id]), and the pill behind a command. */
internal class TypedLook(val refs: PlacedRefs, val pill: Color)

/** Set while a message of the owner's is drawn (Markdown.kt then takes only the width it needs). */
internal val LocalTyped = compositionLocalOf<TypedLook?> { null }

/**
 * A message the owner sent, or a margin note's text ([small]), as Markdown in the bubble's own colours: [ink] on
 * [paper]. Its files and chats show where the owner placed them, the way the composer showed them.
 */
@Composable
fun TypedMarkdown(
    text: String,
    files: List<Attachment>,
    chats: List<ChatRef>,
    known: (String) -> Boolean,
    ink: Color,
    paper: Color,
    onOpenChat: (String) -> Unit,
    commands: List<AgentCommand> = emptyList(),
    small: Boolean = false,
    selectable: Boolean = true,
) {
    val titles = LocalChatTitles.current
    val source = linkChats(text, titles)
    val (document, shown) = remember(source, files, chats, commands) {
        val document = parseTyped(source)
        document to finishTyped(document, commands) { (kind, n) -> if (kind == "chat") chats.getOrNull(n)?.title else files.getOrNull(n)?.name }
    }
    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme, ink, paper) {
        fun tint(alpha: Float) = ink.copy(alpha = alpha).compositeOver(paper)
        scheme.copy(
            primary = ink, onSurface = ink, onSurfaceVariant = tint(0.75f), outlineVariant = tint(0.28f), surface = paper,
            surfaceContainerLow = tint(0.07f), surfaceContainer = tint(0.09f), surfaceContainerHigh = tint(0.12f), surfaceContainerHighest = tint(0.15f),
        )
    }
    val type = MaterialTheme.typography
    MaterialTheme(colorScheme = colors, typography = if (small) remember(type) { type.copy(bodyLarge = type.bodyMedium) } else type) {
        val look = TypedLook(placedRefs(shown, files, chats, known, ink, onOpenChat), ink.copy(alpha = 0.13f))
        CompositionLocalProvider(LocalTyped provides look) {
            if (selectable) SelectionContainer { MarkdownTree(document) } else MarkdownTree(document)
        }
    }
}
