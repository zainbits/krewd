package app.krewd.data

import org.json.JSONObject
import java.util.Locale

/*
 * A chat's files (ui/ChatFilesScreen.kt, docs/api.md `GET /api/sessions/{id}/files`): what a tile and a row say. The
 * web's lib/chatFiles.ts has the same words and test cases: change both.
 */

data class ChatFile(
    val file: Attachment,
    /** When the chat last named or wrote it. */
    val at: String?,
    /** A reply named it; else Krewd found it by the chat's own work. */
    val named: Boolean,
    /** Changes with the file, so its small copy can be kept. */
    val version: String,
    /** Below the shared folder; "" at its top. */
    val folder: String,
    val width: Int = 0,
    val height: Int = 0,
    /** A text file's first words. */
    val peek: String = "",
) {
    companion object {
        fun from(o: JSONObject) = ChatFile(
            Attachment(o.optString("name"), o.optString("path"), o.optLong("size"), o.optString("mime")),
            o.optStringOrNull("at"), o.optBoolean("named"), o.optString("version"), o.optString("folder"),
            o.optInt("width"), o.optInt("height"), o.optStringOrNull("peek").orEmpty(),
        )
    }
}

data class ChatFileList(val files: List<ChatFile>, val total: Int) {
    companion object {
        fun from(o: JSONObject): ChatFileList {
            val files = o.optJSONArray("files").objects().map(ChatFile::from)
            return ChatFileList(files, o.optInt("total", files.size))
        }
    }
}

enum class FileKind(names: String) {
    Picture("png jpg jpeg gif webp avif bmp svg heic"),
    Video("mp4 mov mkv webm avi m4v"),
    Sound("mp3 wav ogg m4a flac aac opus"),
    App("apk aab ipa exe msi deb rpm appimage dmg"),
    Pdf("pdf"),
    Page("html htm xhtml"),
    Table("csv tsv xlsx xls ods"),
    Archive("zip gz tgz tar xz 7z rar zst"),
    Text("md markdown txt log json yaml yml toml xml srt vtt doc docx odt rtf patch diff"),
    Other("");

    private val extensions = names.split(' ').filter { it.isNotEmpty() }.toSet()

    companion object {
        fun of(name: String): FileKind = extensionOf(name).lowercase(Locale.ROOT).let { ext -> entries.firstOrNull { ext in it.extensions } ?: Other }
    }
}

private val EXTENSION = Regex("[^.]\\.([A-Za-z0-9]{1,10})$")

private fun extensionOf(name: String): String = EXTENSION.find(name)?.groupValues?.get(1).orEmpty()

/** "APK", "PNG"; "File" without an extension. */
fun typeName(name: String): String = extensionOf(name).uppercase(Locale.ROOT).ifEmpty { "File" }

/** A picture tile's height for its width: the picture's own shape, but a very long or flat one is cut. */
fun tileShape(width: Int, height: Int, name: String = ""): Float =
    if (width > 0 && height > 0) (height.toFloat() / width).coerceIn(0.45f, 1.8f) else SHAPES[FileKind.of(name)] ?: 1f

/** Of a file whose own shape is not in the list. */
private val SHAPES = mapOf(FileKind.Video to 0.5625f, FileKind.Pdf to 1.3f, FileKind.Page to 1.25f)

/** The server makes a small picture of it. */
fun hasPicture(name: String): Boolean = FileKind.of(name).let { it == FileKind.Picture || it in SHAPES }

/** "1 file", "12 files", "the newest 500 of 730 files". */
fun countWords(shown: Int, total: Int): String =
    if (total > shown) "the newest $shown of $total files" else if (total == 1) "1 file" else "$total files"
