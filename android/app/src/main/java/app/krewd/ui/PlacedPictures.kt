/**
 * Handed-back pictures inside a reply, where it names them (the web's rehypePictures, same rules):
 *  - a line that is only a picture's path (or a Markdown image of it) becomes the picture;
 *  - else, after a line that ends with its path, the picture follows that line;
 *  - else it follows the paragraph, heading or table that names it.
 * Named more than once, a line of its own wins, then the first place. Never inside a code block.
 */
package app.krewd.ui

import app.krewd.data.NamedPicture
import app.krewd.data.namedPictures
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
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text

/**
 * Pictures in a reply, by their index in its list. [plain]: the text they stand for (a paragraph that was only their
 * paths), or null when they were put in beside the blocks, whose numbering they then leave alone.
 */
internal class PictureBlock(val shows: List<Int>, val plain: String?) : CustomBlock()

/** A paragraph with pictures among its lines, as its blocks. It is still one part of the reply; [plain] is its text. */
internal class PicturedParagraph(val plain: String) : CustomBlock()

private class Line(val nodes: List<Node>, val named: List<NamedPicture>, val alone: Boolean, val ends: Boolean) {
    val shows = ArrayList<Int>()
}

private class Spot(val block: Node, val lines: List<Line>)

/** Puts the pictures at [paths] into the parsed reply [document]. [plainOf]: a block's text as the owner sees it. */
internal fun placePictures(document: Node, paths: List<String>, plainOf: (Node) -> String) {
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
    units.filter { u -> u.lines.any { it.shows.isNotEmpty() } }.forEach { place(it, plainOf) }
    if (left.isNotEmpty()) document.appendChild(PictureBlock(left, null))
}

private fun place(unit: Spot, plainOf: (Node) -> String) {
    val block = unit.block
    val plain = plainOf(block)
    // The paragraph again: runs of its text, and groups of pictures.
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
        if (last is PictureRun) last.shows += shows else parts += PictureRun(shows.toMutableList())
    }
    if (after.isNotEmpty()) block.insertAfter(PictureBlock(after, null))
    parts.removeAll { it is TextRun && it.trimmed().isEmpty() }
    val only = parts.singleOrNull()
    if (parts.none { it is PictureRun }) return // all of them follow the block
    val (first, second) = parts.first() to parts.getOrNull(1)
    if (only is PictureRun) {
        block.insertBefore(PictureBlock(only.shows, plain))
    } else if (parts.size == 2 && first is TextRun && second is PictureRun) {
        // Only the text and what follows it: the text is the part, the pictures are beside it.
        block.insertBefore(Paragraph().apply { first.trimmed().forEach(::appendChild) })
        block.insertBefore(PictureBlock(second.shows, null))
    } else {
        val whole = PicturedParagraph(plain)
        for (part in parts) when (part) {
            is TextRun -> whole.appendChild(Paragraph().apply { part.trimmed().forEach(::appendChild) })
            is PictureRun -> whole.appendChild(PictureBlock(part.shows, null))
        }
        block.insertBefore(whole)
    }
    block.unlink()
}

private class PictureRun(val shows: MutableList<Int>)

private class TextRun(val nodes: MutableList<Node>) {
    /** Without the breaks around a picture's place, which would leave empty lines beside it. */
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
    val named = namedPictures(text, paths)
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
