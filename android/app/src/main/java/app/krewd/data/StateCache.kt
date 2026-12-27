package app.krewd.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * What the phone keeps of Krewd between runs, so the app opens at once with the last known chats even after Android
 * closed it: the last snapshot's lists (`state.json`, without the requests that need an answer now) and the events
 * of the most recently opened chats (`chats/<id>.jsonl`, newest [MAX_CHATS]). In the app's own no-backup folder.
 * Everything here is a copy: the server's answer replaces it once connected, and a failure just means no copy.
 */
class StateCache(context: Context) {
    private val dir = File(context.noBackupFilesDir, "state-cache")
    private val chats = File(dir, "chats")
    private val stateFile = File(dir, "state.json")

    /** The kept snapshot (lists only), or null. */
    fun readState(): JSONObject? = runCatching { stateFile.takeIf { it.exists() }?.readText()?.let(::JSONObject) }
        .onFailure { android.util.Log.w("Krewd", "kept lists unreadable", it) }.getOrNull()

    /** Keeps [snapshot] without the pending requests (approvals, sign-in requests, questions, proposals): those come fresh. */
    fun saveState(snapshot: JSONObject) = write(stateFile) {
        val kept = JSONObject(snapshot.toString())
        listOf("approvals", "secrets", "asks", "proposals").forEach { kept.remove(it) }
        kept.toString()
    }

    /** A chat's kept events, oldest first, or null when none are kept. */
    fun readChat(id: String): List<Event>? = runCatching {
        val f = chatFile(id) ?: return null
        if (!f.exists()) return null
        f.useLines { lines -> lines.filter { it.isNotBlank() }.map { Event.from(JSONObject(it)) }.toList() }
    }.onFailure { android.util.Log.w("Krewd", "kept chat unreadable", it) }.getOrNull()

    /** Keeps a chat's events (replacing what was kept) and drops the oldest chats beyond [MAX_CHATS]. */
    fun saveChat(id: String, events: List<Event>) {
        val f = chatFile(id) ?: return
        if (events.size > MAX_CHAT_EVENTS) {
            f.delete()
            return
        }
        write(f) { events.joinToString("\n") { it.toJson().toString() } }
        chats.listFiles()?.sortedByDescending { it.lastModified() }?.drop(MAX_CHATS)?.forEach { it.delete() }
    }

    fun forgetChat(id: String) {
        chatFile(id)?.delete()
    }

    /** Another server or a reset phone: nothing of the old one stays. */
    fun clear() {
        dir.deleteRecursively()
    }

    private fun chatFile(id: String): File? =
        if (id.matches(Regex("[0-9a-fA-F-]{8,64}"))) File(chats, "$id.jsonl") else null

    /** Writes through a temporary file, so a kill midway never leaves half a file. */
    private fun write(target: File, text: () -> String) {
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(text())
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }.onFailure { android.util.Log.w("Krewd", "could not keep ${target.name}", it) }
    }

    companion object {
        const val MAX_CHATS = 15
        /** A chat with more events than this is not kept (each save would be slow); it loads from the server. */
        const val MAX_CHAT_EVENTS = 20_000
    }
}

fun Event.toJson(): JSONObject =
    JSONObject().put("seq", seq).put("session_id", sessionId).put("kind", kind).put("payload", payload).put("created_at", at)
