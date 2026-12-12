package app.krewd.data

/**
 * Files and chats placed inside a message's text (server `refs.py`, web `lib/refs.ts`). A sent message's text holds
 * `[[file:N]]` and `[[chat:N]]`: the N-th (from 0) of its own attachments or chats, shown in the line where the owner
 * put them; the agent reads the file's path or the chat's title and id there. A draft holds `[[file:L<localId>]]` and
 * `[[chat:<id>]]` until it is sent ([outgoing]).
 */
object Refs {
    private val SENT = Regex("""\[\[(file|chat):(\d{1,3})]]""")
    private val DRAFT = Regex("""\[\[(file|chat):([0-9A-Za-z-]+)]]""")

    sealed class Seg {
        data class Text(val text: String) : Seg()
        data class Ref(val kind: String, val n: Int) : Seg()
    }

    fun fileToken(localId: Long) = "[[file:L$localId]]"
    fun chatToken(id: String) = "[[chat:$id]]"

    /** A draft ref's kind and key at [start] in [text], with its end; null when none starts there. */
    data class DraftRef(val kind: String, val key: String, val range: IntRange)

    fun draftRefs(text: CharSequence): List<DraftRef> =
        DRAFT.findAll(text).map { DraftRef(it.groupValues[1], it.groupValues[2], it.range) }.toList()

    fun hasSentRefs(text: String) = SENT.containsMatchIn(text)

    /** A sent message's text in parts: plain text and refs, in order. */
    fun segments(text: String): List<Seg> {
        val out = ArrayList<Seg>()
        var at = 0
        for (m in SENT.findAll(text)) {
            if (m.range.first > at) out += Seg.Text(text.substring(at, m.range.first))
            out += Seg.Ref(m.groupValues[1], m.groupValues[2].toInt())
            at = m.range.last + 1
        }
        if (at < text.length) out += Seg.Text(text.substring(at))
        return out
    }

    /** A sent message's text with names in place of its refs (a preview, a message taken back to edit). */
    fun plain(text: String, fileNames: List<String>, chats: List<ChatRef>): String = SENT.replace(text) { m ->
        val n = m.groupValues[2].toInt()
        if (m.groupValues[1] == "file") fileNames.getOrNull(n) ?: m.value else chats.getOrNull(n)?.title ?: m.value
    }

    /** A draft's text without its refs (is anything typed?). */
    fun words(text: String): String = DRAFT.replace(text, "").trim()

    /**
     * The text to send: draft refs become refs by position in the message's [files] and [chats] (all of them go
     * with it, in their order; what the text does not place is listed after it for the agent). Refs to anything
     * not there are dropped.
     */
    fun outgoing(text: String, files: List<PendingFile>, chats: List<ChatRef>): String = DRAFT.replace(text) { m ->
        val key = m.groupValues[2]
        if (m.groupValues[1] == "file") {
            val i = files.indexOfFirst { "L${it.localId}" == key }
            if (i < 0) "" else "[[file:$i]]"
        } else {
            val i = chats.indexOfFirst { it.id == key }
            if (i < 0) "" else "[[chat:$i]]"
        }
    }.trim()
}
