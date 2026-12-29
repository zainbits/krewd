package app.krewd.data

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.HexFormat

/** Explicitly enabled on this paired device. File commands are independent of accessibility. */
object PhoneStorage {
    private fun prefs(context: Context) = context.getSharedPreferences("phone_storage", Context.MODE_PRIVATE)
    fun enabled(context: Context, id: String) = id.isNotBlank() && prefs(context).getString("device", "") == id

    fun enable(context: Context, id: String, on: Boolean) {
        require(!on || id.isNotBlank() && Environment.isExternalStorageManager())
        prefs(context).edit().putString("device", if (on) id else "").apply()
    }

    @Synchronized
    fun register(context: Context, api: KrewdApi, id: String) {
        val on = enabled(context, id) && Environment.isExternalStorageManager()
        api.rawCall("POST", "/api/phone/storage/register?enabled=$on", JSONObject())
    }

    fun handle(context: Context, api: KrewdApi, id: String, job: String): String? {
        require(java.util.UUID.fromString(job).toString() == job)
        val path = "/api/phone/storage/$job"
        val command = try {
            JSONObject(api.rawCall("POST", "$path/claim", JSONObject()))
        } catch (error: ApiException) {
            // Reconnection can replay an event after the job expired or another delivery already claimed it.
            if (error.code == 404 || error.code == 409) return null
            throw error
        }
        val result = runCatching {
            check(enabled(context, id) && Environment.isExternalStorageManager()) { "Allow all files access in Krewd Settings" }
            val files = SharedStorage(Environment.getExternalStorageDirectory())
            when (command.getString("op")) {
                "list" -> files.list(command.getString("path"), command.getInt("offset"))
                "mkdir" -> files.mkdir(command.getString("path"))
                "move" -> files.move(command.getString("source"), command.getString("path"))
                "put" -> files.put(command.getString("path"), command.getLong("size"), command.getString("sha256")) { out ->
                    val deadline = android.os.SystemClock.elapsedRealtime() + 850_000
                    api.downloadFile(command.getString("source"), output = { out }, progress = { done, _ ->
                        check(enabled(context, id) && Environment.isExternalStorageManager()) { "Storage access turned off" }
                        check(done <= command.getLong("size") && android.os.SystemClock.elapsedRealtime() < deadline) {
                            "Transfer expired or size changed"
                        }
                    })
                }
                else -> error("Unknown storage operation")
            }
        }
        val text = result.getOrElse { it.message ?: "File operation failed" }
        api.rawCall("POST", "$path/result", JSONObject().put("ok", result.isSuccess).put("text", text.take(100000)))
        return if (result.isFailure) text else "Phone storage · ${command.getString("op")} ${command.getString("path")}"
    }
}

/** One path policy for every operation. No delete, overwrite, absolute paths or app-private trees. */
internal class SharedStorage(root: File) {
    private val base = root.canonicalFile

    private fun resolve(path: String): File {
        val parts = path.split('/')
        require(!parts.first().equals("Android", ignoreCase = true))
        require(parts.none { it.isBlank() || it == "." || it == ".." || '\\' in it || '\u0000' in it })
        var file = base
        for (name in parts) {
            file = File(file, name)
            require(!Files.isSymbolicLink(file.toPath())) { "Links are not supported" }
        }
        require(file.canonicalFile == file && file.toPath().startsWith(base.toPath()))
        return file
    }

    fun list(path: String, offset: Int): String {
        val dir = if (path.isEmpty()) base else resolve(path)
        val names = Files.newDirectoryStream(dir.toPath()).use { stream ->
            stream.asSequence().filter { !Files.isSymbolicLink(it) && (dir != base || !it.fileName.toString().equals("Android", true)) }
                .drop(offset).take(201).toList()
        }
        return buildString {
            for (item in names.take(200)) {
                appendLine(JSONObject().put("name", item.fileName.toString()).put("folder", Files.isDirectory(item, NOFOLLOW_LINKS))
                    .put("bytes", item.toFile().length()).toString())
            }
            if (names.size > 200) appendLine("More entries: --offset ${offset + 200}")
        }
    }

    fun mkdir(path: String): String {
        Files.createDirectories(resolve(path).toPath())
        return "Folder ready: $path"
    }

    fun move(from: String, to: String): String {
        val source = resolve(from)
        val target = resolve(to)
        require(!target.toPath().startsWith(source.toPath())) { "Invalid destination" }
        check(!Files.exists(target.toPath(), NOFOLLOW_LINKS)) { "Destination already exists" }
        Files.move(source.toPath(), target.toPath())
        return "Moved to $to"
    }

    fun put(path: String, size: Long, expected: String, transfer: (OutputStream) -> Unit): String {
        val target = resolve(path)
        check(!Files.exists(target.toPath(), NOFOLLOW_LINKS)) { "Destination already exists" }
        val parent = requireNotNull(target.parentFile)
        Files.createDirectories(parent.toPath())
        check(parent.usableSpace > size) { "Not enough free space" }
        val tmp = File.createTempFile(".krewd-", ".part", parent)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(tmp.outputStream(), hash).use(transfer)
            check(tmp.length() == size && HexFormat.of().formatHex(hash.digest()) == expected) { "Transfer verification failed" }
            Files.move(tmp.toPath(), resolve(path).toPath())
        } finally {
            Files.deleteIfExists(tmp.toPath())
        }
        return "Saved and verified $path ($size bytes)"
    }
}
