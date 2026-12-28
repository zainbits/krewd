/**
 * Files an agent hands back, shown where its reply names them (the web's lib/handed.ts, same rules and test cases:
 * change both). The server lists a turn's files at its end (`turn_end`, docs/api.md); each goes to the last reply of the
 * turn that names it outside a code block ([assignFiles]), and ui/PlacedFiles.kt puts its preview in its place there.
 * Every other mention in the turn's replies is a link that opens it. What no reply names stays under the reply, small.
 */
package app.krewd.data

import app.krewd.HANDED_IMAGE_MAX

/** Handed-back files Krewd shows in the chat as pictures: images it can decode, small enough to fetch by themselves. */
fun Attachment.showsInline(): Boolean = isImage && size <= HANDED_IMAGE_MAX

/** What a margin note on a handed-back file quotes: the agent reads its path; `shownQuote` shows the kind and name. */
fun Attachment.noteQuote(): String = "${if (showsInline()) "Picture" else "File"} $name: $path"

/** How the server finds paths in a reply (files.py, PATH_RE and TRAILING). */
private val PATH = Regex("(?<![\\w/~.])~?/[^\\s`'\"<>()\\[\\]{}|*]+")

/** File [n] named in a text, from [start] to [end]. */
class NamedFile(val n: Int, val start: Int, val end: Int)

/** Where [text] names the files at [paths] (as the server resolved them: `~` is written out there). */
fun namedFiles(text: String, paths: List<String>): List<NamedFile> = PATH.findAll(text).mapNotNull { m ->
    val written = m.value.trimEnd('.', ',', ';', ':', '!', '?')
    val n = paths.indexOfFirst { it == written || (written.startsWith("~/") && it.endsWith(written.drop(1))) }
    if (n < 0) null else NamedFile(n, m.range.first, m.range.first + written.length)
}.toList()

/** A finished turn's files: those each of its replies shows itself (by its key), those it names, and the rest. */
class AssignedFiles(val placed: Map<String, List<Attachment>>, val named: Map<String, List<Attachment>>, val rest: List<Attachment>)

fun assignFiles(replies: List<Pair<String, String>>, files: List<Attachment>): AssignedFiles {
    if (files.isEmpty()) return AssignedFiles(emptyMap(), emptyMap(), files)
    val paths = files.map { it.path }
    val home = HashMap<Int, String>()
    val named = LinkedHashMap<String, List<Attachment>>()
    for ((key, text) in replies) {
        val here = namedFiles(withoutFences(text), paths).map { it.n }.toSortedSet()
        here.forEach { home[it] = key }
        if (here.isNotEmpty()) named[key] = here.map { files[it] }
    }
    val placed = files.indices.filter { it in home }.groupBy({ home.getValue(it) }, { files[it] })
    return AssignedFiles(placed, named, files.filterIndexed { n, _ -> n !in home })
}

/** How a file shows in the chat: a card with a picture of it or its first words, or ([row]) a row with its name. */
enum class FileLook(val row: Boolean = false) { Picture, Video, Pdf, Page, Text, Sound(true), App(true), File(true) }

private val WORDY = Regex("\\.(md|markdown|txt|csv|tsv|log|srt|vtt|json|ya?ml|toml|ini|xml|patch|diff|py|ts|tsx|js|jsx|kt|kts|java|sh|sql|css|c|h|cpp|go|rs)$", RegexOption.IGNORE_CASE)

val Attachment.look: FileLook
    get() = when {
        showsInline() -> FileLook.Picture
        else -> when (FileKind.of(name)) {
            FileKind.Video -> FileLook.Video
            FileKind.Pdf -> FileLook.Pdf
            FileKind.Page -> FileLook.Page
            FileKind.Sound -> FileLook.Sound
            FileKind.App -> if (name.endsWith(".apk", ignoreCase = true)) FileLook.App else FileLook.File
            else -> if (WORDY.containsMatchIn(name)) FileLook.Text else FileLook.File
        }
    }

/** A group's previews, by their place in it: rows of the full width, one large card, tiles two in a row. [more] are left
 *  out: they are in the chat's Files. */
data class ArrangedFiles(val rows: List<Int>, val rowsFirst: Boolean, val large: Int?, val tiles: List<Int>, val more: Int)

fun arrangeFiles(looks: List<FileLook>): ArrangedFiles {
    val (rows, cards) = looks.indices.partition { looks[it].row }
    val shownRows = if (rows.size > 5) rows.take(4) else rows
    val large = if (cards.size % 2 == 1 || cards.size > 6) cards.first() else null
    // With the large one, three tiles and the place that says how many more.
    val tiles = if (cards.size > 6) cards.subList(1, 4) else cards.drop(if (large == null) 0 else 1)
    return ArrangedFiles(shownRows, rows.firstOrNull() == 0, large, tiles, looks.size - shownRows.size - tiles.size - (if (large == null) 0 else 1))
}

/** What the server knows of a file (`GET /api/files/about`); what it could not read is left out. */
data class FileAbout(
    val size: Long, val version: String, val seconds: Double = 0.0,
    /** A sound's wave, heights from 0 to 100. */
    val bars: List<Int> = emptyList(),
    val pages: Int = 0, val entries: Int = 0,
    /** A text's first words, an app's name and version. */
    val peek: String = "", val label: String = "", val appVersion: String = "",
) {
    companion object {
        fun from(o: org.json.JSONObject) = FileAbout(
            o.optLong("size"), o.optString("version"), o.optDouble("seconds", 0.0),
            o.optJSONArray("bars")?.let { a -> List(a.length()) { a.optInt(it) } }.orEmpty(),
            o.optInt("pages"), o.optInt("entries"), o.optString("peek"), o.optString("label"), o.optString("app_version"),
        )
    }
}

/** "0:42", "1:02:09" */
fun clock(seconds: Double): String {
    val s = Math.round(seconds).coerceAtLeast(0)
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (s < 3600) "${s / 60}:${two(s % 60)}" else "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}"
}

/** The line under a file's name: "Video · 0:42 · 9.3 MB". */
fun fileWords(f: Attachment, about: FileAbout?): String {
    val kind = when (f.look) {
        FileLook.Picture -> "Picture"
        FileLook.Video -> "Video"
        FileLook.Page -> "Web page"
        FileLook.Sound -> "Sound"
        FileLook.App -> "App"
        else -> if (f.name.substringAfterLast('.').lowercase() in setOf("md", "markdown")) "Markdown" else typeName(f.name)
    }
    fun count(n: Int, one: String) = if (n == 0) null else if (n == 1) "1 $one" else "$n ${one}s"
    return listOfNotNull(
        kind, about?.seconds?.takeIf { it > 0 }?.let(::clock), count(about?.pages ?: 0, "page"), count(about?.entries ?: 0, "file"),
        (about?.size ?: f.size).takeIf { it >= 0 }?.let(::humanSize),
    ).joinToString(" · ")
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
