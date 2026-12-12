package app.krewd.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * The connection log (temporary, while reconnects are being debugged): what the live connection did and why, newest
 * [MAX] entries in a file of the app's own, shown in Settings > Server and sent to the server's
 * client-connection.log once connected, so a drop can be read on the Krewd machine instead of described from memory.
 */
class ConnLog(context: Context) {
    private val file = File(context.noBackupFilesDir, "connection-log.jsonl")
    private val sentFile = File(context.noBackupFilesDir, "connection-log.sent")
    private val entries = ArrayList<JSONObject>()
    /** How many of [entries] (from the start) the server already has. */
    private var sent = 0

    init {
        runCatching {
            if (file.exists()) file.readLines().forEach { line -> runCatching { entries += JSONObject(line) } }
            sent = sentFile.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()?.coerceIn(0, entries.size) ?: 0
        }.onFailure { android.util.Log.w("Krewd", "connection log unreadable, starting a new one", it) }
    }

    @Synchronized
    fun add(kind: String, vararg detail: Pair<String, Any?>) {
        val entry = JSONObject().put("t", Instant.now().toString()).put("kind", kind)
        detail.forEach { (k, v) -> entry.put(k, v ?: JSONObject.NULL) }
        entries += entry
        if (entries.size > MAX) {
            val cut = entries.size - MAX
            entries.subList(0, cut).clear()
            sent = maxOf(0, sent - cut)
        }
        save()
    }

    @Synchronized
    fun all(): List<JSONObject> = entries.toList()

    /** Sends what the server does not have yet with [post] (which throws when it cannot); call off the main thread. */
    fun send(post: (JSONArray) -> Unit) {
        val batch = synchronized(this) { JSONArray(entries.subList(sent, entries.size).toList()) }
        if (batch.length() == 0) return
        post(batch)
        synchronized(this) {
            sent = minOf(entries.size, sent + batch.length())
            save()
        }
    }

    private fun save() {
        runCatching {
            file.writeText(entries.joinToString("\n", postfix = if (entries.isEmpty()) "" else "\n"))
            sentFile.writeText(sent.toString())
        }.onFailure { android.util.Log.w("Krewd", "could not save the connection log", it) }
    }

    companion object {
        const val MAX = 300
    }
}
