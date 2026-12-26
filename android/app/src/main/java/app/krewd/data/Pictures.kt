/**
 * Pictures an agent hands back, shown where its reply names them (the web's lib/pictures.ts, same rules). The server
 * lists a turn's files at its end (`turn_end`, docs/api.md); each picture goes to the last reply of the turn that
 * names it outside a code block ([assignPictures]), and ui/PlacedPictures.kt puts it in its place there. What no reply
 * names stays under the reply.
 */
package app.krewd.data

import app.krewd.HANDED_IMAGE_MAX

/** Handed-back files Krewd shows in the chat as pictures: images it can decode, small enough to fetch by themselves. */
fun Attachment.showsInline(): Boolean = isImage && size <= HANDED_IMAGE_MAX

/** What a margin note on a handed-back file quotes: the agent reads its path; `shownQuote` shows the kind and name. */
fun Attachment.noteQuote(): String = "${if (showsInline()) "Picture" else "File"} $name: $path"

/** How the server finds paths in a reply (files.py, PATH_RE and TRAILING). */
private val PATH = Regex("(?<![\\w/~.])~?/[^\\s`'\"<>()\\[\\]{}|*]+")

/** Picture [n] named in a text, from [start] to [end]. */
class NamedPicture(val n: Int, val start: Int, val end: Int)

/** Where [text] names the files at [paths] (as the server resolved them: `~` is written out there). */
fun namedPictures(text: String, paths: List<String>): List<NamedPicture> = PATH.findAll(text).mapNotNull { m ->
    val written = m.value.trimEnd('.', ',', ';', ':', '!', '?')
    val n = paths.indexOfFirst { it == written || (written.startsWith("~/") && it.endsWith(written.drop(1))) }
    if (n < 0) null else NamedPicture(n, m.range.first, m.range.first + written.length)
}.toList()

/** Splits a finished turn's files: the pictures each of its [replies] (key and text) shows itself, and the rest. */
fun assignPictures(replies: List<Pair<String, String>>, files: List<Attachment>): Pair<Map<String, List<Attachment>>, List<Attachment>> {
    val pictures = files.filter { it.showsInline() }
    if (pictures.isEmpty()) return emptyMap<String, List<Attachment>>() to files
    val paths = pictures.map { it.path }
    val home = HashMap<Int, String>()
    for ((key, text) in replies) for (named in namedPictures(withoutFences(text), paths)) home[named.n] = key
    val placed = pictures.indices.filter { it in home }.groupBy({ home.getValue(it) }, { pictures[it] })
    val shown = placed.values.flatten().toSet()
    return placed to files.filter { it !in shown }
}

private val FENCE = Regex("^\\s*(?:[-*+>]\\s+)*(```+|~~~+)")

private fun withoutFences(text: String): String {
    var fence: String? = null
    return text.lines().filter { line ->
        val mark = FENCE.find(line)?.groupValues?.get(1)
        val open = fence
        when {
            open != null -> { if (mark?.startsWith(open) == true) fence = null; false }
            mark != null -> { fence = mark; false }
            else -> true
        }
    }.joinToString("\n")
}
