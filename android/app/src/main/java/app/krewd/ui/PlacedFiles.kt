/**
 * Handed-back files inside a reply, where it names them (the web's rehypeFiles, same rules):
 *  - a line that is only a file's path (or a Markdown image of it) becomes its preview;
 *  - else, after a line that ends with its path, the preview follows that line;
 *  - else it follows the paragraph, heading or table that names it.
 * Named more than once, a line of its own wins, then the first place. Never inside a code block. Previews in a row are
 * one group, and so are those of a list: in its place when it has nothing but paths, after it when it names files that
 * are no pictures.
 */
package app.krewd.ui

import app.krewd.data.NamedFile
import app.krewd.data.isImageFile
import app.krewd.data.namedFiles
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.node.Code
import org.commonmark.node.CustomBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.ListBlock
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text

/**
 * Files in a reply, by their index in its list. [plain]: the text they stand for (paragraphs or a list that were only
 * their paths), or null when they were put in beside the blocks. [parts]: how many of the reply's blocks they stand for,
 * so the blocks after them keep their numbers.
 */
internal class FileBlock(val shows: List<Int>, val plain: String?, val parts: Int = if (plain == null) 0 else 1) : CustomBlock()

/** A paragraph with previews among its lines, as its blocks. It is still one part of the reply; [plain] is its text. */
internal class FiledParagraph(val plain: String) : CustomBlock()

private class Line(val nodes: List<Node>, val named: List<NamedFile>, val alone: Boolean, val ends: Boolean) {
    val shows = ArrayList<Int>()
}

private class Spot(val block: Node, val lines: List<Line>)

/** Puts the files at [paths] into the parsed reply [document]. [plainOf]: a block's text as the owner sees it. */
internal fun placeFiles(document: Node, paths: List<String>, plainOf: (Node) -> String) {
    if (paths.isEmpty()) return
    val units = ArrayList<Spot>()
    fun visit(parent: Node) {
        for (node in parent.nodes()) when (node) {
            is Paragraph -> units += Spot(node, linesOf(node, paths))
            is Heading, is TableBlock -> units += Spot(node, listOf(lineOf(listOf(node), paths)))
            else -> visit(node)
        }
    }
    visit(document)

    val left = ArrayList<Int>()
    paths.indices.forEach { n ->
        val at = units.flatMap { u -> u.lines.map { u to it } }.filter { (_, line) -> line.named.any { it.n == n } }
        val best = at.firstOrNull { (u, line) -> line.alone && u.block is Paragraph } ?: at.firstOrNull()
        if (best != null) best.second.shows += n else left += n
    }
    gatherLists(document, units, paths, plainOf)
    units.filter { u -> u.lines.any { it.shows.isNotEmpty() } }.forEach { place(it, plainOf) }
    if (left.isNotEmpty()) document.appendChild(FileBlock(left, null))
    joinBlocks(document)
}

/** The previews of a list that names several files, together: see the rules above. Takes them from its lines. */
private fun gatherLists(parent: Node, units: List<Spot>, paths: List<String>, plainOf: (Node) -> String) {
    for (list in parent.nodes()) {
        if (list is ListBlock) {
            val items = list.nodes()
            val own = units.filter { it.block.parent in items }
            val showing = own.filter { u -> u.lines.any { it.shows.isNotEmpty() } }
            val shows = showing.flatMap { u -> u.lines.flatMap { it.shows } }
            val bare = items.size == own.size && items.all { it.firstChild != null && it.firstChild === it.lastChild } &&
                own.all { u -> u.block is Paragraph && u.lines.all { l -> l.alone && l.shows.isNotEmpty() && l.named.all { it.n in l.shows } } }
            if (showing.size > 1 && (bare || shows.any { !isImageFile(null, paths[it]) })) {
                own.forEach { u -> u.lines.forEach { it.shows.clear() } }
                list.insertAfter(FileBlock(shows, if (bare) plainOf(list) else null))
                if (bare) { list.unlink(); continue }
            }
        }
        gatherLists(list, units, paths, plainOf)
    }
}

/** Previews with nothing between them are one group. */
private fun joinBlocks(parent: Node) {
    for (node in parent.nodes()) {
        val before = node.previous
        if (node is FileBlock && before is FileBlock) {
            val plain = listOfNotNull(before.plain, node.plain).joinToString("\n").ifEmpty { null }
            node.insertBefore(FileBlock(before.shows + node.shows, plain, before.parts + node.parts))
            before.unlink()
            node.unlink()
        } else joinBlocks(node)
    }
}

/** Makes every mention of the files at [paths] in a reply's words and inline code a link to the file's path. */
internal fun linkFiles(document: Node, paths: List<String>) {
    for (node in document.nodes()) when (node) {
        is Link -> {}
        is Code -> namedFiles(node.literal, paths).singleOrNull()?.takeIf { it.start == 0 && it.end == node.literal.length }?.let { only ->
            // Only code that is the path itself: a command with a path in it stays a command.
            val link = Link(paths[only.n], null)
            node.insertBefore(link)
            link.appendChild(node)
        }
        is Text -> {
            var from = 0
            for (at in namedFiles(node.literal, paths)) {
                if (at.start > from) node.insertBefore(Text(node.literal.substring(from, at.start)))
                node.insertBefore(Link(paths[at.n], null).apply { appendChild(Text(node.literal.substring(at.start, at.end))) })
                from = at.end
            }
            if (from > 0) {
                if (from < node.literal.length) node.insertBefore(Text(node.literal.substring(from)))
                node.unlink()
            }
        }
        else -> linkFiles(node, paths)
    }
}

private fun place(unit: Spot, plainOf: (Node) -> String) {
    val block = unit.block
    val plain = plainOf(block)
    // The paragraph again: runs of its text, and groups of previews.
    val parts = ArrayList<Any>()
    val after = ArrayList<Int>()
    for (line in unit.lines) {
        val shows = line.shows.sortedBy { n -> line.named.indexOfFirst { it.n == n } }
        val replaced = block is Paragraph && line.alone && shows.isNotEmpty() && line.named.all { it.n in shows }
        if (!replaced) {
            val last = parts.lastOrNull()
            if (last is TextRun) last.nodes += line.nodes else parts += TextRun(line.nodes.toMutableList())
        }
        if (shows.isEmpty()) continue
        if (block !is Paragraph || !(replaced || line.ends)) {
            after += shows
            continue
        }
        while ((parts.lastOrNull() as? TextRun)?.trimmed()?.isEmpty() == true) parts.removeAt(parts.lastIndex)
        val last = parts.lastOrNull()
        if (last is FileRun) last.shows += shows else parts += FileRun(shows.toMutableList())
    }
    if (after.isNotEmpty()) block.insertAfter(FileBlock(after, null))
    parts.removeAll { it is TextRun && it.trimmed().isEmpty() }
    val only = parts.singleOrNull()
    if (parts.none { it is FileRun }) return // all of them follow the block
    val (first, second) = parts.first() to parts.getOrNull(1)
    if (only is FileRun) {
        block.insertBefore(FileBlock(only.shows, plain))
    } else if (parts.size == 2 && first is TextRun && second is FileRun) {
        // Only the text and what follows it: the text is the part, the previews are beside it.
        block.insertBefore(Paragraph().apply { first.trimmed().forEach(::appendChild) })
        block.insertBefore(FileBlock(second.shows, null))
    } else {
        val whole = FiledParagraph(plain)
        for (part in parts) when (part) {
            is TextRun -> whole.appendChild(Paragraph().apply { part.trimmed().forEach(::appendChild) })
            is FileRun -> whole.appendChild(FileBlock(part.shows, null))
        }
        block.insertBefore(whole)
    }
    block.unlink()
}

private class FileRun(val shows: MutableList<Int>)

private class TextRun(val nodes: MutableList<Node>) {
    /** Without the breaks around a preview's place, which would leave empty lines beside it. */
    fun trimmed(): List<Node> {
        fun empty(n: Node) = n is SoftLineBreak || n is HardLineBreak || (n is Text && n.literal.isBlank())
        return nodes.dropWhile(::empty).dropLastWhile(::empty)
    }
}

private fun linesOf(paragraph: Paragraph, paths: List<String>): List<Line> {
    val lines = arrayListOf(ArrayList<Node>())
    for (node in paragraph.nodes()) {
        lines.last() += node
        if (node is SoftLineBreak || node is HardLineBreak) lines += ArrayList<Node>()
    }
    return lines.map { lineOf(it, paths) }
}

private fun lineOf(nodes: List<Node>, paths: List<String>): Line {
    val text = nodes.joinToString("") { written(it) }
    val named = namedFiles(text, paths)
    var from = 0
    val rest = buildString {
        named.forEach { append(text, from, it.start); from = it.end }
        append(text, from, text.length)
    }
    return Line(
        nodes, named,
        alone = named.isNotEmpty() && rest.none { it.isLetterOrDigit() },
        ends = named.isNotEmpty() && text.drop(from).none { it.isLetterOrDigit() },
    )
}

/** A node's text, with the local path a link or an image points at. */
private fun written(node: Node): String {
    if (node is Text) return node.literal
    if (node is Code) return node.literal
    if (node is SoftLineBreak || node is HardLineBreak) return " "
    // Cells and blocks stand apart; words, bold and the like run on.
    val apart = node is org.commonmark.node.Block || node is TableRow || node is TableHead || node is TableBody
    val inner = node.nodes().joinToString(if (apart) " " else "") { written(it) }
    val url = when (node) { is Image -> node.destination; is Link -> node.destination; else -> null } ?: return inner
    if (!url.startsWith("/") && !url.startsWith("~/")) return if (node is Image) "" else inner
    // An image's own words (its alt text) are not shown beside the picture.
    return if (node is Image) " $url " else if (url in inner) inner else "$inner $url "
}

private fun Node.nodes(): List<Node> = generateSequence(firstChild) { it.next }.toList()
