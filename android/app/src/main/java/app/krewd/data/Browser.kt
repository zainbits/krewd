package app.krewd.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** A tab of the agents' browser. [sessionId] is the task whose agent last used it, if any. */
/**
 * A tab of the agents' browser. [sessionId]: the chat whose agent last drove it. [agentActive]: that agent
 * is working now, so the phone only watches (view only). [vertical]: the owner's phone-sized layout for it.
 */
data class BrowserTab(
    val id: String,
    val title: String,
    val url: String,
    val sessionId: String? = null,
    val agentActive: Boolean = false,
    val vertical: Boolean = false,
) {
    val host: String get() = url.substringAfter("://").substringBefore('/').removePrefix("www.")
}

/**
 * The tab the chat's picture-in-picture shows (server `browser_view`): set while a turn uses the browser and after
 * it (paused), until it folds (a minute of agent work without the browser) or the tab closes, goes blank or goes to
 * another chat. [live]: the running turn is using it now. [key] changes with each turn that browses; the owner's
 * close holds for one key.
 */
data class BrowserView(val tab: String, val url: String, val live: Boolean, val key: String) {
    val host: String get() = url.substringAfter("://").substringBefore('/').removePrefix("www.")
}

/**
 * The tab a chat's picture-in-picture shows: the one the owner [picked] by hand, else the agent's [view] unless the
 * owner closed it for this turn ([hiddenKey]); never a tab the live view found closed ([gone]).
 */
fun pipTabOf(view: BrowserView?, picked: String?, hiddenKey: String?, gone: Set<String>): String? {
    picked?.let { return it.takeIf { tab -> tab !in gone } }
    view ?: return null
    return view.tab.takeIf { hiddenKey != view.key && it !in gone }
}

data class BrowserTabs(val available: Boolean, val reason: String?, val tabs: List<BrowserTab>)

/**
 * One frame of the agents' browser: the picture, the page viewport it shows (CSS pixels), whether the
 * phone-sized view is on, and the page's scroll position and height (for the scroll bar).
 */
data class BrowserFrame(
    val tabId: String,
    val bitmap: Bitmap,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val vertical: Boolean = false,
    val scrollY: Float = 0f,
    val contentHeight: Float = 0f,
) {
    /**
     * Width over height of the page's viewport. From the viewport, not the picture: the picture's size changes
     * (smaller while the page moves, full size once still) and its rounding would make the view jump by a pixel.
     */
    val ratio: Float
        get() = if (viewportWidth > 0 && viewportHeight > 0) viewportWidth.toFloat() / viewportHeight
        else bitmap.width.toFloat() / bitmap.height
}

/**
 * The head of a frame on a tab's socket. The message is a 2-byte length, that many bytes of JSON (this head), then
 * the picture from [offset] on (JPEG, or WebP for the full-size frame on a slow link). [number] is what the phone
 * confirms; [sharp] marks the full-size frame of a still page.
 */
class TabFrameHead(
    val number: Long,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val vertical: Boolean,
    val scrollY: Float,
    val contentHeight: Float,
    val sharp: Boolean,
    val offset: Int,
) {
    companion object {
        /** Null for a message that is not a frame (too short, or its head is not JSON). */
        fun parse(message: ByteArray): TabFrameHead? {
            if (message.size < 2) return null
            val length = ((message[0].toInt() and 0xFF) shl 8) or (message[1].toInt() and 0xFF)
            if (length == 0 || 2 + length >= message.size) return null
            val o = runCatching { JSONObject(String(message, 2, length, Charsets.UTF_8)) }.getOrNull() ?: return null
            return TabFrameHead(
                number = o.optLong("n"), viewportWidth = o.optInt("w"), viewportHeight = o.optInt("h"),
                vertical = o.optString("view") == "vertical", scrollY = o.optDouble("sy", 0.0).toFloat(),
                contentHeight = o.optDouble("ch", 0.0).toFloat(), sharp = o.optBoolean("sharp"), offset = 2 + length,
            )
        }
    }
}

/**
 * Decodes a tab's frames into the memory of earlier frames of the same size, instead of a new bitmap of several
 * megabytes thirty times a second. Four bitmaps take turns, so the one being written is three frames behind the one
 * on screen. A frame of another size (the full-size one of a still page) gets a new bitmap.
 */
class FrameBitmaps {
    private val ring = arrayOfNulls<Bitmap>(4)
    private var at = 0

    fun decode(bytes: ByteArray, offset: Int, length: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, offset, length, bounds)
        val old = ring[at]?.takeIf { !it.isRecycled && it.isMutable && it.width == bounds.outWidth && it.height == bounds.outHeight }
        val options = BitmapFactory.Options().apply { inMutable = true; inBitmap = old }
        val bitmap = try {
            BitmapFactory.decodeByteArray(bytes, offset, length, options)
        } catch (e: IllegalArgumentException) {
            // The old bitmap could not take this picture after all: a new one.
            BitmapFactory.decodeByteArray(bytes, offset, length, BitmapFactory.Options().apply { inMutable = true })
        } ?: return null
        ring[at] = bitmap
        at = (at + 1) % ring.size
        return bitmap
    }
}

/**
 * A tab's socket (docs/api.md, "A tab's socket"): its pictures come down, input goes up. [read] blocks on one
 * thread and confirms each frame once it is decoded and handed over, which is what lets the server send no more
 * frames than the link carries (a slow link gets a smaller picture instead of a late one). [input] and [resize]
 * send from any other thread, never the main one.
 */
class TabLive(
    private val socket: LiveSocket,
    val tabId: String,
    /** Turns a picture's bytes (the message, where it starts, its length) into a bitmap; null when it cannot. */
    private val decode: (ByteArray, Int, Int) -> Bitmap? = FrameBitmaps()::decode,
) {
    private val results = ConcurrentHashMap<Long, (JSONObject) -> Unit>()
    private val nextId = AtomicLong(1)

    /**
     * Reads until the connection ends (it throws then; [ApiException] when the server said why: 404 the tab is
     * closed, 401 the session ran out, 503 the browser is not running).
     */
    fun read(onFrame: (BrowserFrame) -> Unit) {
        socket.readTimeout(READ_TIMEOUT_MS)
        try {
            while (true) {
                when (val message = socket.readMessage()) {
                    is LiveSocket.Message.Binary -> {
                        val head = TabFrameHead.parse(message.bytes) ?: continue
                        val bitmap = decode(message.bytes, head.offset, message.bytes.size - head.offset)
                        if (bitmap != null) {
                            onFrame(BrowserFrame(tabId, bitmap, head.viewportWidth, head.viewportHeight, head.vertical, head.scrollY, head.contentHeight))
                        }
                        // Also for a picture that would not decode: the server waits for this before it sends more.
                        socket.send("{\"type\":\"ack\",\"n\":${head.number}}")
                    }
                    is LiveSocket.Message.Text -> {
                        val o = runCatching { JSONObject(message.text) }.getOrNull() ?: continue
                        when (o.optString("type")) {
                            "keepalive" -> socket.send("{\"type\":\"alive\"}")
                            "result" -> results.remove(o.optLong("id"))?.invoke(o)
                            "error" -> throw ApiException(o.optInt("status", 500), o.optString("detail", "The live view failed"))
                        }
                    }
                }
            }
        } catch (e: LiveSocket.Closed) {
            // The server's close codes are 4000 + the HTTP status it would have answered with.
            if (e.code in 4400..4599) throw ApiException(e.code - 4000, e.reason.ifBlank { "The live view ended" })
            throw e
        } finally {
            results.clear()
        }
    }

    /**
     * Sends one input event (as for POST .../input) without waiting for it: the server does them in order.
     * [onResult] gets the answer to a click ({ok, editable, password}, or {ok: false, status, detail}), on the
     * reading thread.
     */
    fun input(event: JSONObject, onResult: ((JSONObject) -> Unit)? = null) {
        val message = JSONObject().put("type", "input").put("event", event)
        if (onResult != null) {
            val id = nextId.getAndIncrement()
            results[id] = onResult
            message.put("id", id)
        }
        socket.send(message.toString())
    }

    /** The picture now covers [width] x [height] pixels (zoomed in, rotated, a resized picture-in-picture). */
    fun resize(width: Int, height: Int) {
        socket.send(JSONObject().put("type", "size").put("width", width).put("height", height).toString())
    }

    val closed: Boolean get() = socket.closed

    fun close() = socket.close()

    companion object {
        /** The server sends a frame or a keepalive at least every 10 s. */
        const val READ_TIMEOUT_MS = 30_000
    }
}

fun KrewdApi.browserTabs(): BrowserTabs {
    val o = JSONObject(rawCall("GET", "/api/browser/tabs"))
    return BrowserTabs(
        available = o.optBoolean("available"),
        reason = o.optStringOrNull("reason"),
        tabs = o.optJSONArray("tabs").objects().map {
            BrowserTab(
                it.optString("id"), it.optString("title"), it.optString("url"), it.optStringOrNull("session_id"),
                agentActive = it.optBoolean("agent_active"), vertical = it.optString("view") == "vertical",
            )
        },
    )
}

/**
 * Sends mouse, scroll, key, typed text or navigation input to the tab. Typed text is not kept anywhere.
 * After a click the answer says whether a text field now has focus ({editable, password}).
 */
fun KrewdApi.browserInput(tabId: String, event: JSONObject): JSONObject =
    JSONObject(rawCall("POST", "/api/browser/tabs/$tabId/input", event))

fun KrewdApi.newTab(url: String?): BrowserTab {
    val o = JSONObject(rawCall("POST", "/api/browser/tabs", JSONObject().apply { if (url != null) put("url", url) }))
    return BrowserTab(o.optString("id"), o.optString("title"), o.optString("url"))
}

fun KrewdApi.closeBrowserTab(tabId: String) {
    rawCall("DELETE", "/api/browser/tabs/$tabId")
}

/**
 * Closes every tab no agent's turn holds right now (the server keeps a blank tab per browser so its window stays).
 * Returns how many closed and how many an agent's turn held.
 */
fun KrewdApi.closeUnusedTabs(): Pair<Int, Int> {
    val o = JSONObject(rawCall("POST", "/api/browser/tabs/close-unused", JSONObject().put("keep", org.json.JSONArray())))
    return o.optInt("count") to o.optInt("held")
}

/** Vertical: lay the page out for the phone ([width] x [height] CSS pixels at [scale]); horizontal: the normal window. */
fun KrewdApi.setTabView(tabId: String, vertical: Boolean, width: Int = 0, height: Int = 0, scale: Float = 0f) {
    val body = JSONObject().put("mode", if (vertical) "vertical" else "horizontal")
    if (vertical) body.put("width", width).put("height", height).put("scale", scale.toDouble())
    rawCall("POST", "/api/browser/tabs/$tabId/view", body)
}

/**
 * Reads the server's multipart JPEG stream for one tab and calls [onFrame] for each frame until the
 * stream ends or [connection] is disconnected from another thread.
 */
class FrameStream(val connection: HttpURLConnection, val tabId: String) {
    fun read(onFrame: (BrowserFrame) -> Unit) {
        val code = connection.responseCode
        if (code !in 200..299) throw ApiException(code, if (code == 404) "That tab is closed" else "HTTP $code")
        BufferedInputStream(connection.inputStream, 64 * 1024).use { input ->
            while (true) {
                var line = input.readLine() ?: return
                while (line.isBlank()) line = input.readLine() ?: return
                if (!line.startsWith("--frame")) continue
                var length = -1
                var viewport = "0x0"
                var view = "horizontal"
                var scroll = "0/0"
                while (true) {
                    val header = input.readLine() ?: return
                    if (header.isEmpty()) break
                    val name = header.substringBefore(':').trim().lowercase()
                    val value = header.substringAfter(':').trim()
                    if (name == "content-length") length = value.toInt()
                    if (name == "x-viewport") viewport = value
                    if (name == "x-view") view = value
                    if (name == "x-scroll") scroll = value
                }
                if (length <= 0) continue
                val bytes = input.readExactly(length)
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                val (w, h) = viewport.split('x').map { it.toIntOrNull() ?: 0 }.let { (it.getOrElse(0) { 0 }) to (it.getOrElse(1) { 0 }) }
                val (sy, ch) = scroll.split('/').map { it.toFloatOrNull() ?: 0f }.let { it.getOrElse(0) { 0f } to it.getOrElse(1) { 0f } }
                onFrame(BrowserFrame(tabId, bitmap, w, h, view == "vertical", sy, ch))
            }
        }
    }

    fun close() = connection.disconnect()
}

private fun InputStream.readLine(): String? {
    val out = StringBuilder()
    while (true) {
        val b = read()
        if (b == -1) return if (out.isEmpty()) null else out.toString()
        if (b == '\n'.code) return out.toString().trimEnd('\r')
        out.append(b.toChar())
    }
}

private fun InputStream.readExactly(n: Int): ByteArray {
    val buffer = ByteArray(n)
    var read = 0
    while (read < n) {
        val got = read(buffer, read, n - read)
        if (got < 0) throw IOException("stream ended inside a frame")
        read += got
    }
    return buffer
}
