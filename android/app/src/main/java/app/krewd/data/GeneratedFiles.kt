package app.krewd.data

import org.json.JSONArray
import org.json.JSONObject

data class OutputFile(val key: String, val chat: String, val title: String, val name: String, val bytes: Long, val age: Int)
data class OutputPreview(val files: List<OutputFile>, val more: Boolean, val enabled: Boolean)

fun KrewdApi.outputs(days: Int): OutputPreview {
    val response = JSONObject(rawCall("GET", "/api/storage/outputs?days=$days"))
    val files = response.getJSONArray("files")
    return OutputPreview(List(files.length()) { i ->
        val f = files.getJSONObject(i)
        OutputFile(f.getString("key"), f.getString("chat"), f.getString("title"),
            f.getString("name"), f.getLong("bytes"), f.getInt("age"))
    }, response.getBoolean("more"), response.getBoolean("enabled"))
}

fun KrewdApi.deleteOutputs(days: Int, files: List<OutputFile>): String {
    val body = JSONObject().put("days", days).put("keys", JSONArray(files.map { it.key }))
    val r = JSONObject(rawCall("POST", "/api/storage/outputs/delete", body))
    val deleted = r.getInt("deleted")
    val skipped = files.size - deleted
    return "Removed $deleted · ${formatBytes(r.getLong("bytes"))}" +
        if (skipped > 0) " · $skipped skipped (${r.getInt("failed")} errors)" else ""
}
