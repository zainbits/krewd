/**
 * The numbers of the owner's margin notes, where a reply answers them as "[2]" or "[1, 3]" (the agent gets the notes
 * numbered like that). The web's lib/noteTags.ts has the same rules and test cases: change both.
 */
package app.krewd.data

class NoteTag(val start: Int, val end: Int, val notes: List<Int>)

private val TAG = Regex("\\[(\\d{1,2}(?:\\s*,\\s*\\d{1,2})*)\\]")

/** Where [text] (never code or a link) names notes 1 to [count]. "list[1]" is not one, "[1][2]" is two. */
fun noteTags(text: String, count: Int): List<NoteTag> {
    if (count == 0 || '[' !in text) return emptyList()
    val out = ArrayList<NoteTag>()
    for (m in TAG.findAll(text)) {
        val start = m.range.first
        val before = text.getOrNull(start - 1)
        if (before != null && (before.isLetterOrDigit() || before in "_)]") && out.lastOrNull()?.end != start) continue
        val notes = m.groupValues[1].split(',').map { it.trim().toInt() }
        if (notes.all { it in 1..count }) out += NoteTag(start, m.range.last + 1, notes)
    }
    return out
}

/** A message's margin notes, with the files and chats placed in them. */
data class Noted(val notes: List<ReplyNote>, val files: List<Attachment>, val chats: List<ChatRef>)

/** Which message's notes a reply answers: the one before it. Two with notes that ran together: neither, since both
 *  have a number 1. */
class NotedTurn<T : Any> {
    var now: T? = null
        private set
    private var over = true
    private var unanswered = 0

    fun joined(message: T, notes: Int) {
        if (over) now = null
        if (notes > 0) now = if (++unanswered > 1) null else message
        over = false
    }

    fun replied() { unanswered = 0 }

    fun ended() { over = true; unanswered = 0 }
}
