package app.krewd.data

import android.content.Context
import android.os.SystemClock
import app.krewd.constants.Timing
import java.io.IOException
import java.net.HttpURLConnection
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the server is and how to trust it: addresses tried in order (home network, Tailscale, a domain...),
 * the token, and the pin of the server's own certificate.
 */
data class ConnectionSettings(
    val addresses: List<String>,
    val token: String,
    val pin: String,
    /** Set once this phone is paired with an owner passkey: it then signs in with its own keys. */
    val deviceId: String = "",
) {
    val paired: Boolean get() = deviceId.isNotBlank()
    val configured: Boolean get() = (token.isNotBlank() || paired) && addresses.isNotEmpty()

    companion object {
        /** Addresses from text: one per line or comma, trimmed, without a trailing slash; http is upgraded. */
        fun parseAddresses(text: String): List<String> =
            text.split('\n', ',').map { normalize(it) }.filter { it.isNotEmpty() }.distinct()

        fun normalize(address: String): String {
            var a = address.trim().trimEnd('/')
            if (a.isEmpty()) return a
            if (!a.contains("://")) a = "https://$a"
            // Krewd serves HTTPS on every network address, and the app never sends anything in plain HTTP.
            if (a.startsWith("http://")) a = "https://" + a.removePrefix("http://")
            return a
        }

        /** On the home network (a private address or .local): tried first, since it is the fastest route. */
        fun isLocal(address: String): Boolean = label(address) == "Home"

        /** Home addresses first, then the others in the order the owner gave them. */
        fun ranked(addresses: List<String>): List<String> = addresses.sortedBy { if (isLocal(it)) 0 else 1 }

        /** A short name for an address: "Home" (private or .local), "Tailscale" (.ts.net or 100.64.0.0/10), else its host. */
        fun label(address: String): String {
            val host = runCatching { java.net.URI(address).host }.getOrNull().orEmpty()
            return when {
                host.endsWith(".ts.net") || isTailscale(host) -> "Tailscale"
                host.endsWith(".local") || isPrivate(host) -> "Home"
                host.isNotEmpty() -> host
                else -> address
            }
        }

        /** Tailscale's own addresses: 100.64.0.0/10 (shared address space). */
        private fun isTailscale(host: String): Boolean {
            val p = host.split('.').mapNotNull { it.toIntOrNull() }
            return p.size == 4 && p[0] == 100 && p[1] in 64..127
        }

        private fun isPrivate(host: String): Boolean {
            val p = host.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return false
            return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
        }
    }
}

class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("krewd", Context.MODE_PRIVATE)

    /** Unsent composer text, per chat and for the new-task sheet. Phone only, never synced to the server. */
    private val drafts = context.getSharedPreferences("krewd_drafts", Context.MODE_PRIVATE)

    /**
     * Handed-back files saved on this phone: download key to "done|uri" (finished) or "part|uri" (broke off,
     * resumable). Phone only, never synced to the server.
     */
    private val downloads = context.getSharedPreferences("krewd_downloads", Context.MODE_PRIVATE)

    fun downloads(): Map<String, String> = downloads.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    fun setDownload(key: String, value: String?) {
        downloads.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }

    /** Called with (server key, value) whenever a synced setting changes here, to keep it on the server too. */
    @Volatile var onChange: ((String, Any?) -> Unit)? = null

    private fun synced(key: String, value: Any?) = onChange?.invoke(key, value)

    /** Settings kept on the server (see [apply]): the app's own picks, not this phone's connection or keys. */
    fun syncedValues(): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        prefs.all.forEach { (k, v) ->
            when {
                k.startsWith("engine_") && v is String -> out["engine." + k.removePrefix("engine_")] = JSONObject(v)
                k == "saved_prompts" && v is String -> out[k] = org.json.JSONArray(v)
                k in SYNCED && v != null -> out[k] = v
            }
        }
        return out
    }

    /** The server's copy wins (a new phone starts where the old one was); nothing is sent back for it. */
    fun apply(server: JSONObject) {
        val edit = prefs.edit()
        server.keys().forEach { key ->
            val v = server.get(key)
            when {
                key.startsWith("engine.") && v is JSONObject -> edit.putString("engine_" + key.removePrefix("engine."), v.toString())
                key == "saved_prompts" && v is org.json.JSONArray -> edit.putString(key, v.toString())
                (key == "last_engine" || key == "files_view") && v is String -> edit.putString(key, v)
                key in BOOLEANS && v is Boolean -> edit.putBoolean(key, v)
                key in FLOATS && v is Number -> edit.putFloat(key, v.toFloat())
            }
        }
        edit.apply()
    }

    fun load(): ConnectionSettings {
        // Before 0.14 there were two fields, a home address (plain HTTP) and a Tailscale address.
        val addresses = prefs.getString("addresses", null)?.let(ConnectionSettings::parseAddresses)
            ?: listOfNotNull(prefs.getString("lan_url", null), prefs.getString("tailnet_url", null))
                .flatMap(ConnectionSettings::parseAddresses).distinct()
        return ConnectionSettings(
            addresses = addresses,
            token = prefs.getString("token", "")!!,
            pin = prefs.getString("pin", "")!!,
            deviceId = prefs.getString("device_id", "")!!,
        )
    }

    fun save(settings: ConnectionSettings) {
        prefs.edit()
            .putString("addresses", settings.addresses.joinToString("\n"))
            .putString("token", settings.token.trim())
            .putString("pin", settings.pin.trim())
            .putString("device_id", settings.deviceId.trim())
            .remove("lan_url").remove("tailnet_url").remove("network")
            .apply()
    }

    /** The owner's last picks per agent (engine id): applied to that agent's new tasks. */
    fun engine(id: String): EngineDefaults = prefs.getString("engine_$id", null)?.let(EngineDefaults::parse) ?: EngineDefaults()

    fun updateEngine(id: String, change: (EngineDefaults) -> EngineDefaults) {
        val next = change(engine(id)).toJson()
        prefs.edit().putString("engine_$id", next).apply()
        synced("engine.$id", JSONObject(next))
    }

    /** The agent picked last on the new-task card. */
    fun lastEngine(): String? = prefs.getString("last_engine", null)

    fun setLastEngine(id: String) {
        prefs.edit().putString("last_engine", id).apply()
        synced("last_engine", id)
    }

    /** The phone keyboard's height as last seen (dp, from the screen's bottom edge), per orientation; null: never seen.
     *  The bottom panel takes the same height (ui/BottomSlot.kt). This phone only. */
    fun keyboardHeight(wide: Boolean): Float? =
        prefs.getFloat(if (wide) "keyboard_height_wide" else "keyboard_height_tall", 0f).takeIf { it > 0f }

    fun setKeyboardHeight(wide: Boolean, dp: Float) {
        prefs.edit().putFloat(if (wide) "keyboard_height_wide" else "keyboard_height_tall", dp).apply()
    }

    /** The picture-in-picture size the owner picked: width (dp) for horizontal tabs, height for vertical ones. */
    fun pipSize(wide: Boolean): Float = prefs.getFloat(if (wide) "pip_wide_width" else "pip_tall_height", if (wide) 180f else 240f)

    fun setPipSize(wide: Boolean, dp: Float) {
        val key = if (wide) "pip_wide_width" else "pip_tall_height"
        prefs.edit().putFloat(key, dp).apply()
        synced(key, dp)
    }

    /** Saved prompts for the new-task sheet, newest first. */
    fun savedPrompts(): List<String> = runCatching {
        org.json.JSONArray(prefs.getString("saved_prompts", "[]")).strings()
    }.getOrDefault(emptyList())

    /**
     * This phone's copy of the saved prompts, for showing them offline. Since 0.52.0 the server's list is the real
     * one (`/api/prompts`, shared with the web): adding and removing go there, and this only keeps its answer.
     */
    fun cacheSavedPrompts(list: List<String>) {
        prefs.edit().putString("saved_prompts", org.json.JSONArray(list).toString()).apply()
    }

    /** Whether this phone has saved prompts the server may not have yet (kept here before 0.52.0). */
    fun hasSavedPrompts(): Boolean = savedPrompts().isNotEmpty()

    /** High quality live view: 60 fps and sharper frames, at about three times the data. Off: 30 fps. */
    fun highQuality(): Boolean = prefs.getBoolean("browser_high_quality", false)

    fun setHighQuality(on: Boolean) {
        prefs.edit().putBoolean("browser_high_quality", on).apply()
        synced("browser_high_quality", on)
    }

    /**
     * Settings > Share location without asking: an agent's location request (`krewd location`) is answered with this
     * phone's position by itself, no tap. This phone's own choice (it holds the permission), never synced.
     */
    fun autoShareLocation(): Boolean = prefs.getBoolean("location_auto_share", false)

    fun setAutoShareLocation(on: Boolean) {
        prefs.edit().putBoolean("location_auto_share", on).apply()
    }

    /** Swipe a part of an agent's reply to the right to leave a margin note on it (tap and the selection menu always work). */
    fun swipeToNote(): Boolean = prefs.getBoolean("swipe_to_note", true)

    fun setSwipeToNote(on: Boolean) {
        prefs.edit().putBoolean("swipe_to_note", on).apply()
        synced("swipe_to_note", on)
    }

    /** Liquid glass and its stretch on the chat title, composer and nav bar (off: plain panels). */
    fun glassEnabled(): Boolean = prefs.getBoolean("glass_enabled", true)

    fun setGlassEnabled(on: Boolean) {
        prefs.edit().putBoolean("glass_enabled", on).apply()
        synced("glass_enabled", on)
    }

    /** How see-through the chat's liquid glass is: 0 = ultra-clear, 1 = fully tinted. */
    fun glassClarity(): Float = prefs.getFloat("glass_clarity", DEFAULT_GLASS_CLARITY)

    fun setGlassClarity(value: Float) {
        prefs.edit().putFloat("glass_clarity", value).apply()
        synced("glass_clarity", value)
    }

    /** Code blocks open wrapped or scrolling sideways: the last pick of their Wrap button. */
    fun codeWrap(): Boolean = prefs.getBoolean("code_wrap", false)

    fun setCodeWrap(on: Boolean) {
        prefs.edit().putBoolean("code_wrap", on).apply()
        synced("code_wrap", on)
    }

    /** A chat's Files show as a list (else a grid): the owner's pick for all their devices. */
    fun filesAsList(): Boolean = prefs.getString("files_view", null) == "list"

    fun setFilesAsList(on: Boolean) {
        val view = if (on) "list" else "grid"
        prefs.edit().putString("files_view", view).apply()
        synced("files_view", view)
    }

    /** Cursor (true) or touch input for the browser, remembered per agent, with the last pick as the fallback. */
    fun cursorMode(engineId: String?): Boolean =
        engineId?.let { engine(it).cursor } ?: prefs.getBoolean("browser_cursor", true)

    fun setCursorMode(engineId: String?, cursor: Boolean) {
        prefs.edit().putBoolean("browser_cursor", cursor).apply()
        synced("browser_cursor", cursor)
        if (engineId != null) updateEngine(engineId) { it.copy(cursor = cursor) }
    }

    /** Unsent text for [key] (a session id, or [app.krewd.NEW_DRAFT]); empty when there is none. */
    fun textDraft(key: String): String = drafts.getString(key, null).orEmpty()

    fun setTextDraft(key: String, text: String) {
        if (text.isBlank()) drafts.edit().remove(key).apply() else drafts.edit().putString(key, text).apply()
    }

    /** Chats attached with @ to the unsent message for [key], kept with its text. */
    fun chatDraft(key: String): List<ChatRef> = runCatching {
        ChatRef.list(JSONArray(drafts.getString("chats:$key", null) ?: "[]"))
    }.getOrDefault(emptyList())

    fun setChatDraft(key: String, chats: List<ChatRef>) {
        if (chats.isEmpty()) drafts.edit().remove("chats:$key").apply()
        else drafts.edit().putString("chats:$key", JSONArray(chats.map { it.toJson() }).toString()).apply()
    }

    /** Margin notes waiting in a chat's composer. Phone only, like the text. */
    fun noteDraft(key: String): List<ReplyNote> = runCatching {
        ReplyNote.list(JSONArray(drafts.getString("notes:$key", null) ?: "[]"))
    }.getOrDefault(emptyList())

    fun setNoteDraft(key: String, notes: List<ReplyNote>) {
        if (notes.isEmpty()) drafts.edit().remove("notes:$key").apply()
        else drafts.edit().putString("notes:$key", JSONArray(notes.map { it.toJson() }).toString()).apply()
    }

    /** The queued message being edited in each chat, by chat. */
    fun edits(): Map<String, MessageEdit> = drafts.all.keys.filter { it.startsWith("editing:") }.mapNotNull { key ->
        runCatching { key.removePrefix("editing:") to MessageEdit.from(JSONObject(drafts.getString(key, null)!!)) }.getOrNull()
    }.toMap()

    fun setEdit(sessionId: String, edit: MessageEdit?) {
        if (edit == null) drafts.edit().remove("editing:$sessionId").apply()
        else drafts.edit().putString("editing:$sessionId", edit.toJson().toString()).apply()
    }

    fun noteDraftKeys(): List<String> = drafts.all.keys.filter { it.startsWith("notes:") }.map { it.removePrefix("notes:") }

    /** Every draft key with chats attached, to load them at start. */
    fun chatDraftKeys(): List<String> = drafts.all.keys.filter { it.startsWith("chats:") }.map { it.removePrefix("chats:") }

    companion object {
        private val SYNCED = setOf(
            "last_engine", "pip_wide_width", "pip_tall_height", "browser_high_quality", "browser_cursor", "swipe_to_note", "code_wrap",
            "glass_clarity", "glass_enabled", "files_view",
        )
        private val FLOATS = setOf("pip_wide_width", "pip_tall_height", "glass_clarity")
        const val DEFAULT_GLASS_CLARITY = 0.35f
        private val BOOLEANS = setOf("browser_high_quality", "browser_cursor", "swipe_to_note", "code_wrap", "glass_enabled")
    }
}

/** Who the app is to the server: the setup token, or (once paired) this phone, with a short session it renews. */
class Credentials(val token: String, val deviceId: String) {
    @Volatile var session: String? = null
    val paired: Boolean get() = deviceId.isNotBlank()

    companion object {
        fun of(settings: ConnectionSettings) = Credentials(settings.token, settings.deviceId)
    }
}

/** One agent's remembered settings: its config picks (model, effort, mode...), legacy mode, auto-approve and browser input. */
data class EngineDefaults(
    val config: Map<String, String> = emptyMap(),
    val mode: String? = null,
    val autoApprove: Boolean = false,
    val cursor: Boolean? = null,
) {
    fun toJson(): String = JSONObject()
        .put("config", JSONObject(config))
        .put("mode", mode ?: JSONObject.NULL)
        .put("auto_approve", autoApprove)
        .put("cursor", cursor ?: JSONObject.NULL)
        .toString()

    companion object {
        fun parse(text: String): EngineDefaults = runCatching {
            val o = JSONObject(text)
            val c = o.optJSONObject("config") ?: JSONObject()
            EngineDefaults(
                config = c.keys().asSequence().associateWith { c.optString(it) },
                mode = o.optStringOrNull("mode"),
                autoApprove = o.optBoolean("auto_approve"),
                cursor = if (o.isNull("cursor") || !o.has("cursor")) null else o.optBoolean("cursor"),
            )
        }.getOrDefault(EngineDefaults())
    }
}

class ApiException(val code: Int, message: String) : IOException(message) {
    /**
     * The server looked at the request and said no (a 4xx other than sign-in, timeout or rate limit): trying the
     * same request again would fail the same way. 5xx and the rest are worth another try later.
     */
    val refusal: Boolean get() = code in 400..499 && code !in setOf(401, 408, 425, 429)
}

/** Blocking HTTP client for the Krewd server; call it from Dispatchers.IO. */
class KrewdApi(
    val baseUrl: String,
    private val creds: Credentials,
    private val pin: String,
    /** Only while pairing a phone that does not know the server's certificate yet: see [Tls.Capture]. */
    private val capture: Tls.Capture? = null,
) {
    /** The server's health answer from [probe] (version and so on). */
    @Volatile var health: JSONObject? = null
        private set

    /** The long poll in progress, so [abortPoll] can end it from another thread. */
    @Volatile private var polling: HttpURLConnection? = null

    /** How this server was checked on the first request ([probe]). */
    @Volatile var verified: Verified = Verified.Plain
        private set

    /** Encrypted and checked (pinned or vouched for by an authority): keys and secrets may go over it. */
    val secure: Boolean get() = verified != Verified.Plain

    val label: String get() = ConnectionSettings.label(baseUrl)

    fun health(timeoutMs: Int = Timing.CONNECT_TIMEOUT_MS): JSONObject =
        JSONObject(call("GET", "/api/health", null, timeoutMs, timeoutMs, auth = false))

    /** The first request to an address: answers health and records how the server was checked. */
    fun probe(timeoutMs: Int): JSONObject {
        val conn = open("$baseUrl/api/health")
        return conn.keepAlive {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            val code = conn.responseCode
            if (code !in 200..299) throw ApiException(code, "HTTP $code")
            verified = Tls.verifiedBy(conn, pin)
            JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).also { health = it }
        }
    }

    /** The pin of the server's own certificate (GET /api/tls), or null when it has none. */
    fun tlsPin(): String? = obj("GET", "/api/tls").optStringOrNull("pin")

    private fun open(url: String): HttpURLConnection = if (capture != null) Tls.openCapturing(url, capture) else Tls.open(url, pin)

    fun captured(): Tls.Capture? = capture

    /** The pin of the certificate this connection saw, which the phone signs (the server checks it is its own). */
    fun pinSeen(): String = when {
        capture != null -> capture.pin.orEmpty()
        verified == Verified.Pin -> pin
        else -> ""
    }

    private fun bearer(): String = if (creds.paired) creds.session ?: renewSession() else creds.token

    /** A new session for this phone: sign a fresh nonce with its device key. */
    fun renewSession(): String = synchronized(creds) {
        creds.session?.let { return it }
        val nonce = nonce("session").getString("nonce")
        val pinSeen = pinSeen()
        val sig = Keys.signWithDevice("krewd-device-v1\nsession\n$nonce\n$pinSeen".toByteArray())
        val body = JSONObject().put("device_id", creds.deviceId).put("nonce", nonce).put("pin_seen", pinSeen)
            .put("sig", android.util.Base64.encodeToString(sig, android.util.Base64.NO_WRAP))
        val session = JSONObject(call("POST", "/api/security/session", body, auth = false)).getString("session")
        creds.session = session
        session
    }

    fun nonce(purpose: String): JSONObject =
        JSONObject(call("POST", "/api/security/nonce", JSONObject().put("purpose", purpose), auth = false))

    /** Adds this phone (see security.py on the server); the first one also sends the setup token. */
    fun pair(body: JSONObject, withToken: Boolean): JSONObject = JSONObject(call(
        "POST", "/api/security/pair", body, auth = false,
        headers = if (withToken && creds.token.isNotBlank()) mapOf("Authorization" to "Bearer ${creds.token}") else emptyMap(),
    ))

    fun securityState(): JSONObject = obj("GET", "/api/security")

    fun revokeDevice(id: String, body: JSONObject) {
        call("POST", "/api/security/devices/$id/revoke", body)
    }

    fun addOwnerKey(body: JSONObject): JSONObject = JSONObject(call("POST", "/api/security/keys", body))

    fun removeOwnerKey(id: String, body: JSONObject): JSONObject =
        JSONObject(call("POST", "/api/security/keys/" + java.net.URLEncoder.encode(id, "UTF-8") + "/remove", body))

    fun serverPrefs(): JSONObject = obj("GET", "/api/prefs")

    /** Saves a prompt at the top of the server's list (shared with the web); the list as it is now. */
    fun savePrompt(text: String): List<String> =
        obj("POST", "/api/prompts", JSONObject().put("text", text)).optJSONArray("prompts").strings()

    fun removePrompt(text: String): List<String> =
        obj("POST", "/api/prompts/remove", JSONObject().put("text", text)).optJSONArray("prompts").strings()

    fun setPref(key: String, value: Any?) {
        call("PUT", "/api/prefs/" + java.net.URLEncoder.encode(key, "UTF-8"), JSONObject().put("value", value ?: JSONObject.NULL))
    }

    fun secrets(): List<SecretAsk> = arr("GET", "/api/secrets").objects().map(SecretAsk::from)
    fun asks(): List<AgentAsk> = arr("GET", "/api/asks").objects().map(AgentAsk::from)

    /** A request with an exact body and extra headers, for requests the owner's fingerprint signs. */
    fun send(method: String, path: String, text: String, headers: Map<String, String>, readTimeoutMs: Int = 60_000): String =
        call(method, path, null, readTimeoutMs = readTimeoutMs, text = text, headers = headers)

    fun state(): ServerState = serverState(obj("GET", "/api/state"))

    private fun serverState(o: JSONObject) = ServerState(
        lastSeq = o.optLong("last_seq"),
        engines = o.optJSONArray("engines").objects().map {
            EngineInfo(
                id = it.optString("id"),
                name = it.optString("name"),
                isDefault = it.optBoolean("default"),
                agent = AgentInfo.from(it.optJSONObject("agent")),
                config = ConfigOption.list(it.optJSONArray("config_options")),
                steering = it.optBoolean("steering"),
                problem = it.optStringOrNull("problem"),
                commands = AgentCommand.list(it.optJSONArray("commands")),
            )
        },
        workdir = o.optString("workdir"),
    )

    /**
     * Everything the app loads on connect in one call (GET /api/snapshot), or null from a server without it (it then
     * loads the lists one by one). [Snapshot.raw] is the answer as it came, for the copy kept on the phone.
     */
    fun snapshot(timeoutMs: Int = 15_000): Snapshot? {
        val text = try {
            call("GET", "/api/snapshot", null, readTimeoutMs = timeoutMs)
        } catch (e: ApiException) {
            if (e.code == 404) return null
            throw e
        }
        return parseSnapshot(JSONObject(text))
    }

    fun parseSnapshot(o: JSONObject) = Snapshot(
        raw = o,
        state = serverState(o),
        version = o.optString("version"),
        sessions = o.optJSONArray("sessions").objects().map(SessionInfo::from),
        approvals = o.optJSONArray("approvals").objects().map(Approval::from),
        secrets = o.optJSONArray("secrets").objects().map(SecretAsk::from),
        asks = o.optJSONArray("asks").objects().map(AgentAsk::from),
        proposals = o.optJSONArray("proposals").objects().map(Proposal::from),
        routines = o.optJSONArray("routines").objects().map(Routine::from),
        reminders = o.optJSONArray("reminders").objects().map(Reminder::from),
        waits = o.optJSONArray("waits").objects().map(Wait::from),
        needs = o.optJSONArray("needs").objects().map(NeedItem::from),
        board = o.optJSONObject("board")?.optJSONObject("board")?.let(Board::from),
        cards = o.optJSONObject("board")?.optJSONArray("cards").objects().map(BoardCard::from),
        projects = o.optJSONArray("projects")?.objects()?.map(Project::from),
        prefs = o.optJSONObject("prefs") ?: JSONObject(),
    )

    /**
     * Opens the live connection (/api/live) and says hello with this phone's session and the last event seen. The
     * caller reads `ready`, `events`, `pong` and `error` messages from it (see docs/api.md).
     */
    fun openLive(after: Long, timeoutMs: Int): LiveSocket {
        val url = baseUrl.trimEnd('/') + "/api/live"
        val socket = LiveSocket.connect(url, pin, timeoutMs)
        try {
            socket.send(JSONObject().put("type", "hello").put("token", bearer()).put("after", after).toString())
        } catch (e: Exception) {
            socket.close()
            throw e
        }
        return socket
    }

    /**
     * Opens this phone's link for phone control (/api/phone/link, see phone/PhoneLink.kt) and says hello with the
     * phone's session. The caller reads `ready`, `grant`, `release`, `cmd`, `pong` and `error` messages from it.
     */
    fun openPhoneLink(name: String, timeoutMs: Int): LiveSocket {
        val socket = LiveSocket.connect(baseUrl.trimEnd('/') + "/api/phone/link", pin, timeoutMs)
        try {
            socket.send(JSONObject().put("type", "hello").put("token", bearer()).put("name", name).toString())
        } catch (e: Exception) {
            socket.close()
            throw e
        }
        return socket
    }

    /**
     * Opens a tab's socket (/api/browser/tabs/{id}/live, see docs/api.md "A tab's socket") and says hello with this
     * phone's session and the picture it can show: [width] x [height] pixels, [sharp] for a full-size frame once the
     * page is still. Throws [LiveSocket.Refused] (403 or 404) from a server older than 0.57, which has no such socket.
     */
    fun openTabLive(tabId: String, high: Boolean, width: Int, height: Int, sharp: Boolean, timeoutMs: Int): TabLive {
        val socket = LiveSocket.connect(baseUrl.trimEnd('/') + "/api/browser/tabs/$tabId/live", pin, timeoutMs)
        try {
            socket.send(
                JSONObject().put("type", "hello").put("token", bearer()).put("quality", if (high) "high" else "standard")
                    .put("width", width).put("height", height).put("sharp", sharp).toString(),
            )
        } catch (e: Exception) {
            socket.close()
            throw e
        }
        return TabLive(socket, tabId)
    }

    /** The session ran out while the live connection was open (its `error` said 401): the next [openLive] makes a new one. */
    fun dropSession() {
        if (creds.paired) creds.session = null
    }

    /** The connection log entries the server does not have yet (temporary, see ConnLog). */
    fun clientLog(entries: org.json.JSONArray) {
        call("POST", "/api/client-log", JSONObject().put("client", "android").put("entries", entries), readTimeoutMs = 15_000)
    }

    fun sessions(): List<SessionInfo> = arr("GET", "/api/sessions").objects().map(SessionInfo::from)

    fun archivedSessions(): List<SessionInfo> = arr("GET", "/api/sessions?archived=true").objects().map(SessionInfo::from)

    /** Side sessions, sub-agents and messages to other chats that agents drafted and wait for the owner to send. */
    fun proposals(): List<Proposal> = arr("GET", "/api/proposals?status=pending").objects().map(Proposal::from)

    fun sendProposal(id: String, body: JSONObject): Proposal = Proposal.from(obj("POST", "/api/proposals/$id/send", body))

    fun dismissProposal(id: String): Proposal = Proposal.from(obj("POST", "/api/proposals/$id/dismiss", JSONObject()))

    fun createSession(
        text: String,
        autoApprove: Boolean,
        engine: String?,
        config: Map<String, String>,
        attachments: List<String> = emptyList(),
        tabs: List<BrowserTab> = emptyList(),
        mode: String? = null,
        chats: List<ChatRef> = emptyList(),
        parentId: String? = null,
        returns: Boolean = false,
        title: String? = null,
    ): SessionInfo {
        val body = JSONObject().put("text", text).put("auto_approve", autoApprove)
        if (attachments.isNotEmpty()) body.put("attachments", JSONArray(attachments))
        if (tabs.isNotEmpty()) body.put("tabs", tabsJson(tabs))
        if (chats.isNotEmpty()) body.put("chats", chatsJson(chats))
        if (parentId != null) body.put("parent_id", parentId).put("returns", returns)
        if (!title.isNullOrBlank()) body.put("title", title)
        if (mode != null) body.put("mode", mode)
        if (engine != null) body.put("engine", engine)
        if (config.isNotEmpty()) body.put("config", JSONObject(config))
        return SessionInfo.from(obj("POST", "/api/sessions", body))
    }

    fun updateSession(id: String, changes: JSONObject): SessionInfo =
        SessionInfo.from(obj("PATCH", "/api/sessions/$id", changes))

    /** The owner has seen the chat up to event [seq]; with [unread] its newest reply counts as unseen again. */
    fun markRead(id: String, seq: Long?, unread: Boolean = false): SessionInfo {
        val body = JSONObject()
        if (seq != null) body.put("seq", seq)
        if (unread) body.put("unread", true)
        return SessionInfo.from(obj("POST", "/api/sessions/$id/read", body))
    }

    /**
     * Sends a message. [clientId] makes a resend safe (the server keeps one copy); [delivery] is steer,
     * queue or interrupt, or null for the server's default. Returns the stored message.
     */
    fun send(
        id: String, text: String, attachments: List<String>, tabs: List<BrowserTab>, delivery: String?, clientId: String,
        chats: List<ChatRef> = emptyList(), notes: List<ReplyNote> = emptyList(), voice: Boolean = false,
        /** The queued message this is an edit of: it takes this content, in its place. */
        edits: String? = null,
        /** In the chat of a card that is not in progress: "free" (first in line while a heavy card runs) or "now". */
        whenSent: String? = null,
    ): JSONObject {
        val body = JSONObject().put("text", text).put("client_id", clientId)
        if (whenSent != null) body.put("when", whenSent)
        if (voice) body.put("voice", true) // sent from voice mode: the agent gets Krewd's voice rules once
        if (notes.isNotEmpty()) body.put("notes", JSONArray(notes.map { it.toJson() }))
        if (attachments.isNotEmpty()) body.put("attachments", JSONArray(attachments))
        if (tabs.isNotEmpty()) body.put("tabs", tabsJson(tabs))
        if (chats.isNotEmpty()) body.put("chats", chatsJson(chats))
        if (delivery != null) body.put("delivery", delivery)
        if (edits != null) return obj("PUT", "/api/sessions/$id/messages/$edits", body)
        return obj("POST", "/api/sessions/$id/messages", body).optJSONObject("message") ?: JSONObject()
    }

    private fun chatsJson(chats: List<ChatRef>) = JSONArray(chats.map { JSONObject().put("id", it.id) })

    private fun tabsJson(tabs: List<BrowserTab>) =
        JSONArray(tabs.map { JSONObject().put("id", it.id).put("title", it.title).put("url", it.url) })

    // Voice input (voice.py on the server): 16 kHz mono 16-bit PCM about every 250 ms, numbered per voice session.

    fun voiceStatus(): JSONObject = obj("GET", "/api/voice")

    /** Starts the chat's voice session (it also wakes the server's live model): `{voice_id, enrolled}`. */
    fun voiceStart(id: String): JSONObject = obj("POST", "/api/sessions/$id/voice", JSONObject())

    /** The next audio (about 250 ms, may be empty) in; the words heard so far out, by segment from [after]. */
    fun voiceLive(id: String, voiceId: String, seq: Long, after: Long, flush: Boolean, end: Boolean, pcm: ByteArray): JSONObject {
        val q = StringBuilder("seq=$seq&after=$after")
        if (flush) q.append("&flush=true")
        if (end) q.append("&end=true")
        return JSONObject(call("POST", "/api/sessions/$id/voice/$voiceId/live?$q", null,
            readTimeoutMs = 60_000, raw = pcm)) // a flush waits for the final words; a resend of the same seq is safe
    }

    fun voiceStop(id: String, voiceId: String) {
        call("DELETE", "/api/sessions/$id/voice/$voiceId", null, readTimeoutMs = 30_000)
    }

    fun voiceEnroll(pcm: ByteArray): JSONObject =
        JSONObject(call("POST", "/api/voice/voiceprint", null, readTimeoutMs = 60_000, raw = pcm))

    fun voiceForget() {
        call("DELETE", "/api/voice/voiceprint", null)
    }

    /** Emergency restart of the server and its agents; it is back after about 10 to 15 seconds. */
    fun restartServer() {
        obj("POST", "/api/admin/restart", JSONObject())
    }

    fun deleteSession(id: String) {
        obj("DELETE", "/api/sessions/$id")
    }

    fun cancel(id: String) {
        obj("POST", "/api/sessions/$id/cancel", JSONObject())
    }

    /**
     * All of a chat's events after [after], a page at a time: the server caps one answer at [EVENTS_PAGE], and a
     * long chat has more than that (one page alone cut off its newest messages).
     */
    fun sessionEvents(id: String, after: Long): List<Event> {
        val all = ArrayList<Event>()
        var from = after
        while (true) {
            val o = obj("GET", "/api/sessions/$id/events?after=$from&limit=$EVENTS_PAGE")
            val page = o.optJSONArray("events").objects().map(Event::from)
            all += page
            val last = o.optLong("last_seq", from)
            if (page.size < EVENTS_PAGE || last <= from) return all
            from = last
        }
    }

    /** Long-poll: returns as soon as there are events after [after], or empty after the wait. [abortPoll] ends it. */
    fun events(after: Long): Pair<List<Event>, Long> {
        val wait = Timing.LONG_POLL_SECONDS
        val o = JSONObject(call("GET", "/api/events?after=$after&wait=$wait", null, Timing.CONNECT_TIMEOUT_MS, wait * 1000 + Timing.READ_MARGIN_MS, poll = true))
        return o.optJSONArray("events").objects().map(Event::from) to o.optLong("last_seq", after)
    }

    /**
     * Ends the long poll at once (it then throws), for when its connection may have died: the app came back to
     * the front, the network changed, or a better route was found. Safe from any thread.
     */
    fun abortPoll() {
        polling?.let { runCatching { it.disconnect() } }
    }

    /** Move the chat to another agent after the running turn; the current agent writes a handover first. */
    fun switchEngine(id: String, engine: String) {
        obj("POST", "/api/sessions/$id/engine", JSONObject().put("engine", engine))
    }

    /** Take back one of the owner's queued messages before it runs (409 once sent or stopped); [restore] undoes it. */
    fun withdraw(sessionId: String, messageId: String) {
        obj("POST", "/api/sessions/$sessionId/messages/$messageId/withdraw", JSONObject())
    }

    fun restore(sessionId: String, messageId: String) {
        obj("POST", "/api/sessions/$sessionId/messages/$messageId/restore", JSONObject())
    }

    /** Keep a queued message from the agent while the owner edits it (409 once sent), until [send] with `edits` or [release]. */
    fun hold(sessionId: String, messageId: String) {
        obj("POST", "/api/sessions/$sessionId/messages/$messageId/hold", JSONObject())
    }

    /** The edit was cancelled: the message goes on as it was; [delivery] "steer" when its turn has gone. */
    fun release(sessionId: String, messageId: String, delivery: String?) {
        obj("POST", "/api/sessions/$sessionId/messages/$messageId/release", JSONObject().apply { delivery?.let { put("delivery", it) } })
    }

    /** Compact the chat's agent context after the running turn (the agent's own /compact, or a handover). */
    fun compact(id: String) {
        obj("POST", "/api/sessions/$id/compact", JSONObject())
    }

    // projects (projects.py on the server): one list for chats and the board's cards

    fun renameProject(id: String, name: String): Project = Project.from(obj("PATCH", "/api/projects/$id", JSONObject().put("name", name)))

    /** Its chats and cards stay. [unused]: only when nothing is in it (Undo of a new one). */
    fun deleteProject(id: String, unused: Boolean = false) { call("DELETE", "/api/projects/$id?unused=$unused", null) }

    fun restoreProject(id: String) { call("POST", "/api/projects/$id/restore", JSONObject()) }

    // the task board (board.py on the server)

    private fun card(method: String, path: String, body: JSONObject? = JSONObject()): BoardCard =
        BoardCard.from(obj(method, "/api/board/cards$path", body))

    fun boardResources(): BoardResources = BoardResources.from(obj("GET", "/api/board/resources"))

    /** Adds a card to Backlog or, with [assign], to Assigned. [clientId] makes a resend safe. */
    fun addCard(text: String, project: String?, urgent: Boolean, assign: Boolean, attachments: List<String>, clientId: String): BoardCard =
        card("POST", "", JSONObject().put("text", text).put("urgent", urgent).put("assign", assign)
            .put("attachments", JSONArray(attachments)).put("client_id", clientId).apply { project?.let { put("project", it) } })

    fun editCard(id: String, changes: JSONObject): BoardCard = card("PATCH", "/$id", changes)
    fun deleteCard(id: String) { call("DELETE", "/api/board/cards/$id", null) }

    /** To a stage, or ([placed]) to a place in it: in front of [before], or at its end. */
    fun moveCard(id: String, stage: Stage, placed: Boolean = false, before: String? = null): BoardCard =
        BoardCard.from(JSONObject(call("POST", "/api/board/cards/$id/move", JSONObject().put("stage", stage.id).put("placed", placed)
            .put("before", before ?: JSONObject.NULL), readTimeoutMs = STOP_TIMEOUT_MS)))

    /** [how]: null (check first), "wait" (first in line) or "now". */
    fun startCard(id: String, how: String?): StartAnswer =
        StartAnswer.from(obj("POST", "/api/board/cards/$id/start", JSONObject().put("how", how ?: JSONObject.NULL)))

    fun pauseCard(id: String): BoardCard = BoardCard.from(JSONObject(call("POST", "/api/board/cards/$id/pause", JSONObject(), readTimeoutMs = STOP_TIMEOUT_MS)))
    fun approveCard(id: String): BoardCard = card("POST", "/$id/approve")
    fun replyCard(id: String, text: String): BoardCard = card("POST", "/$id/reply", JSONObject().put("text", text))

    /** What could stop so that a card fits; [ask]: the manager says what it would stop (it wakes for that). */
    fun cardStops(id: String, ask: Boolean): StopList = StopList.from(obj("GET", "/api/board/cards/$id/stops?ask=$ask"))

    /** Stops [sessionId], closes what it left, and starts the card if it fits then. */
    fun stopFor(id: String, sessionId: String): StartAnswer =
        StartAnswer.from(JSONObject(call("POST", "/api/board/cards/$id/stop-for", JSONObject().put("session_id", sessionId), readTimeoutMs = STOP_TIMEOUT_MS)))

    fun sweepBoard() { call("POST", "/api/board/sweep", JSONObject()) }
    fun boardSettings(changes: JSONObject): Board = Board.from(obj("PATCH", "/api/board/settings", changes))

    /** The whole board to another agent; [running]: "switch" its cards in progress too, or let them "finish". */
    fun switchBoard(engine: String, running: String): Board =
        Board.from(JSONObject(call("PUT", "/api/board/engine", JSONObject().put("engine", engine).put("running", running), readTimeoutMs = STOP_TIMEOUT_MS)))

    fun compactManager() { call("POST", "/api/board/manager/compact", JSONObject()) }
    fun freshManager() { call("POST", "/api/board/manager/fresh", JSONObject()) }

    // routines

    // profiles and sign-ins (Settings)

    fun profiles(): ProfilesState {
        val o = obj("GET", "/api/profiles")
        return ProfilesState(
            o.optJSONArray("profiles").objects().map(ProfileInfo::from),
            o.optJSONArray("presets").objects().map(ProfilePreset::from),
            o.optBoolean("managed"),
        )
    }

    /** Create (id null) or change a profile. A body with a key must go over Tailscale: see [KrewdApi.forKeys]. */
    fun saveProfile(id: String?, fields: JSONObject): ProfileInfo =
        // The server asks the gateway for the key's models first, so this can take a while.
        ProfileInfo.from(JSONObject(call(if (id == null) "POST" else "PATCH", if (id == null) "/api/profiles" else "/api/profiles/$id", fields, readTimeoutMs = 60_000)))

    fun deleteProfile(id: String) {
        call("DELETE", "/api/profiles/$id", null)
    }

    fun logins(): List<AgentLogin> = obj("GET", "/api/agents").optJSONArray("agents").objects().map(AgentLogin::from)

    fun startLogin(engine: String): LoginFlow? = LoginFlow.from(JSONObject(call("POST", "/api/agents/$engine/login", null, readTimeoutMs = 45_000)))

    /** Waits while the agent finishes signing in (up to about a minute and a half). */
    fun submitLoginCode(engine: String, code: String): LoginFlow? =
        LoginFlow.from(JSONObject(call("POST", "/api/agents/$engine/login/code", JSONObject().put("code", code), readTimeoutMs = 120_000)))

    fun cancelLogin(engine: String) {
        call("DELETE", "/api/agents/$engine/login", null)
    }

    /** Signs an agent out: [account] of an agent with several, else its one sign-in. */
    fun logout(engine: String, account: String? = null) {
        call("POST", "/api/agents/$engine/logout" + (account?.let { "?account=$it" } ?: ""), null, readTimeoutMs = 60_000)
    }

    /** Run an agent on one of its accounts, and off any profile; its chats and routines follow. */
    fun setAgentAccount(engine: String, account: String) {
        call("PUT", "/api/agents/$engine/account", JSONObject().put("account", account), readTimeoutMs = 60_000)
    }

    /** Forget an added account (signs it out first). */
    fun removeAgentAccount(engine: String, account: String) {
        call("DELETE", "/api/agents/$engine/accounts/$account", null, readTimeoutMs = 60_000)
    }

    /** Run an agent on a profile (null: its sign-in account); its chats and routines follow. */
    fun setAgentProfile(engine: String, profile: String?) {
        call("PUT", "/api/agents/$engine/profile", JSONObject().put("profile", profile ?: JSONObject.NULL))
    }

    /** The context limit of an agent's chats (null: the default). */
    fun setContextLimit(engine: String, limit: Int?) {
        call("PUT", "/api/agents/$engine/context-limit", JSONObject().put("limit", limit ?: JSONObject.NULL))
    }

    fun reminders(): List<Reminder> = arr("GET", "/api/reminders").objects().map(Reminder::from)

    /** Krewd's default instructions for a reminder's agent, to prefill the editor. */
    fun reminderTemplate(): String = obj("GET", "/api/reminders/template").optString("instructions")

    fun createReminder(fields: JSONObject): Reminder = Reminder.from(obj("POST", "/api/reminders", fields))

    fun updateReminder(id: String, changes: JSONObject): Reminder = Reminder.from(obj("PATCH", "/api/reminders/$id", changes))

    fun deleteReminder(id: String) {
        obj("DELETE", "/api/reminders/$id")
    }

    /** Krewd no longer waits for it (a failed one: it leaves the list). What it waited for goes on. */
    fun cancelWait(id: String) {
        obj("DELETE", "/api/waits/$id")
    }

    /** Wakes the chat now, whatever it waits for. */
    fun wakeWait(id: String) {
        obj("POST", "/api/waits/$id/wake", JSONObject())
    }

    /** Forgets every fired reminder whose agent is not working; their chats stay. The number forgotten. */
    fun clearReminders(): Int = obj("POST", "/api/reminders/clear", JSONObject()).optInt("deleted")

    /** Starts a fired reminder's agent now, in a new chat. */
    fun runReminder(id: String): Reminder = Reminder.from(obj("POST", "/api/reminders/$id/run", JSONObject()))

    fun routines(): List<Routine> = arr("GET", "/api/routines").objects().map(Routine::from)

    fun routine(id: String): Routine = Routine.from(obj("GET", "/api/routines/$id"))

    fun createRoutine(fields: JSONObject): Routine = Routine.from(obj("POST", "/api/routines", fields))

    fun updateRoutine(id: String, changes: JSONObject): Routine = Routine.from(obj("PATCH", "/api/routines/$id", changes))

    fun deleteRoutine(id: String) {
        obj("DELETE", "/api/routines/$id")
    }

    fun runRoutine(id: String, trigger: String? = null): RoutineRun =
        RoutineRun.from(obj("POST", "/api/routines/$id/run", JSONObject().apply { if (trigger != null) put("trigger", trigger) }))

    fun setRoutineNotes(id: String, notes: String): Routine =
        Routine.from(obj("PUT", "/api/routines/$id/notes", JSONObject().put("notes", notes)))

    /** Skips the next [runs] firings (0 clears) or, with [today], every firing left today; null trigger: all. */
    fun skipRuns(id: String, trigger: String?, runs: Int?, today: Boolean): Routine = Routine.from(
        obj("POST", "/api/routines/$id/skip", JSONObject().apply {
            if (trigger != null) put("trigger", trigger)
            if (runs != null) put("runs", runs)
            put("today", today)
        }),
    )

    fun cancelFollowUp(id: String, triggerId: String) {
        obj("DELETE", "/api/routines/$id/later/$triggerId")
    }

    fun previewSchedule(schedule: String, timezone: String?): SchedulePreview = try {
        val body = JSONObject().put("schedule", schedule)
        if (timezone != null) body.put("timezone", timezone)
        val o = obj("POST", "/api/routines/preview", body)
        SchedulePreview(
            o.optString("schedule_text"),
            o.optJSONArray("next_runs")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            null,
        )
    } catch (e: ApiException) {
        SchedulePreview(null, emptyList(), e.message)
    }

    fun approvals(): List<Approval> = arr("GET", "/api/approvals").objects().map(Approval::from)

    // Push, alerts and Needs you (alerts.py on the server)

    /** Registers this phone's FCM token; the answer says whether Krewd has its FCM key. */
    fun registerPush(token: String, appVersion: String): JSONObject =
        obj("POST", "/api/push/register", JSONObject().put("token", token).put("app_version", appVersion))

    fun alert(id: String, timeoutMs: Int = 8_000): AlertInfo =
        AlertInfo.from(JSONObject(call("GET", "/api/alerts/$id", null, connectTimeoutMs = minOf(timeoutMs, Timing.CONNECT_TIMEOUT_MS), readTimeoutMs = timeoutMs)))

    fun ackAlert(id: String) {
        obj("POST", "/api/alerts/$id/ack", JSONObject())
    }

    fun testAlert(level: String): AlertInfo = AlertInfo.from(obj("POST", "/api/alerts/test", JSONObject().put("level", level)))

    fun needs(): List<NeedItem> = arr("GET", "/api/needs").objects().map(NeedItem::from)

    /** done, dismissed, snooze (with [until]) or open. */
    fun needAction(id: String, action: String, until: java.time.Instant? = null): NeedItem =
        NeedItem.from(obj("POST", "/api/needs/$id", JSONObject().put("action", action).apply { until?.let { put("until", it.toString()) } }))

    fun decide(id: String, optionId: String): Approval =
        Approval.from(obj("POST", "/api/approvals/$id", JSONObject().put("option_id", optionId)))

    /**
     * Opens the live JPEG stream of one browser tab; read it with [FrameStream.read] off the main thread. The way of
     * servers older than 0.57: [openTabLive] is the one that adapts to the link.
     */
    fun openBrowserStream(tabId: String, high: Boolean = false, width: Int = 0, height: Int = 0): FrameStream {
        val quality = if (high) "high" else "standard"
        val conn = open("$baseUrl/api/browser/tabs/$tabId/stream?quality=$quality&width=$width&height=$height")
        conn.connectTimeout = Timing.CONNECT_TIMEOUT_MS
        conn.readTimeout = 30_000 // the server repeats the last frame every 10 s
        conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
        conn.setRequestProperty("Accept", "multipart/x-mixed-replace")
        return FrameStream(conn, tabId)
    }

    /** Streams a file to the server (no size limit in memory). Returns the upload id. */
    fun upload(name: String, mime: String?, input: java.io.InputStream): String {
        val conn = open("$baseUrl/api/uploads?name=" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
        return conn.keepAlive {
            conn.requestMethod = "POST"
            conn.connectTimeout = Timing.CONNECT_TIMEOUT_MS
            conn.readTimeout = 120_000
            conn.doOutput = true
            conn.setChunkedStreamingMode(64 * 1024)
            conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
            conn.setRequestProperty("Content-Type", mime ?: "application/octet-stream")
            conn.outputStream.use { out -> input.use { it.copyTo(out, 64 * 1024) } }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                if (code == 401 && creds.paired) creds.session = null // the next try signs in again
                val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                throw ApiException(code, detail?.takeIf { it.isNotBlank() } ?: "Upload failed (HTTP $code)")
            }
            JSONObject(text).getString("id")
        }
    }

    /**
     * Streams a file an agent handed back (GET /api/files), telling [progress] the bytes so far and the total (the
     * response's length, else [size]; 0 when neither is known). With [from] > 0 it asks for the rest only (a Range
     * request) and [output] is told whether the server sent just the rest (append) or the whole file (start over).
     * [onConnect] gets the connection before anything is read, so the caller can disconnect it to stop a download
     * that is waiting on the network.
     */
    fun downloadFile(
        path: String,
        size: Long? = null,
        from: Long = 0,
        onConnect: (HttpURLConnection) -> Unit = {},
        output: (resumed: Boolean) -> java.io.OutputStream,
        progress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        val conn = open("$baseUrl/api/files?path=" + java.net.URLEncoder.encode(path, "UTF-8").replace("+", "%20"))
        onConnect(conn)
        try {
            conn.connectTimeout = Timing.CONNECT_TIMEOUT_MS
            conn.readTimeout = 120_000
            conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
            if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
            val code = conn.responseCode
            // What was saved already is no part of the file now (it is the whole file, or the file shrank): start over.
            if (code == 416 && from > 0) {
                conn.disconnect()
                return downloadFile(path, size, 0, onConnect, output, progress)
            }
            if (code !in 200..299) {
                throw ApiException(code, if (code == 404) "The file is no longer there" else "Download failed (HTTP $code)")
            }
            val resumed = code == 206 && from > 0
            val start = if (resumed) from else 0L
            val total = conn.contentLengthLong.takeIf { it > 0 }?.plus(start) ?: size ?: 0L
            output(resumed).use { out ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var done = start
                    progress(done, total)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        progress(done, total)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** A file sent with a message (GET /api/attachments/{name}). */
    fun attachment(name: String): ByteArray {
        val conn = open("$baseUrl/api/attachments/" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
        return conn.keepAlive {
            conn.connectTimeout = Timing.CONNECT_TIMEOUT_MS
            conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
            val code = conn.responseCode
            if (code !in 200..299) throw ApiException(code, if (code == 404) "The file is no longer there" else "Image failed (HTTP $code)")
            conn.inputStream.use { it.readBytes() }
        }
    }

    /** An image from a tool result (GET /api/tool-images/{name}). */
    fun toolImage(name: String): ByteArray = imageBytes("/api/tool-images/" + java.net.URLEncoder.encode(name, "UTF-8"))

    /** The small copy of a shared picture (GET /api/files/thumb). */
    fun smallPicture(path: String, version: String, width: Int): ByteArray = imageBytes(
        "/api/files/thumb?path=${java.net.URLEncoder.encode(path, "UTF-8")}&w=$width&v=${java.net.URLEncoder.encode(version, "UTF-8")}",
    )

    /** What the preview of a shared file says (GET /api/files/about). A long sound or a page takes the server a few seconds. */
    fun fileAbout(path: String): FileAbout =
        FileAbout.from(JSONObject(call("GET", "/api/files/about?path=" + java.net.URLEncoder.encode(path, "UTF-8"), null, readTimeoutMs = 45_000)))

    /** A shared file from byte [from], until and with [to] or to its end, for the player: the caller reads and closes the answer. */
    fun openFile(path: String, from: Long, to: Long?, again: Boolean = true): HttpURLConnection {
        val conn = open("$baseUrl/api/files?path=" + java.net.URLEncoder.encode(path, "UTF-8"))
        val code = conn.keepAlive {
            conn.connectTimeout = Timing.CONNECT_TIMEOUT_MS
            conn.readTimeout = 15_000
            conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
            conn.setRequestProperty("Range", "bytes=$from-${to ?: ""}")
            conn.responseCode
        }
        if (code == 206) return conn
        conn.disconnect()
        if (code == 401 && again && creds.paired) {
            creds.session = null
            return openFile(path, from, to, again = false)
        }
        throw ApiException(code, if (code == 404) "The file is no longer there" else "Could not read the file (HTTP $code)")
    }

    private fun imageBytes(path: String): ByteArray {
        val conn = open(baseUrl + path)
        return conn.keepAlive {
            conn.connectTimeout = Timing.CONNECT_TIMEOUT_MS
            conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
            val code = conn.responseCode
            if (code !in 200..299) throw ApiException(code, if (code == 404) "The image is no longer there" else "Image failed (HTTP $code)")
            conn.inputStream.use { it.readBytes() }
        }
    }

    /** Every file of a chat (GET /api/sessions/{id}/files). The first look at a long chat goes through its history. */
    fun chatFiles(id: String): ChatFileList = ChatFileList.from(JSONObject(call("GET", "/api/sessions/$id/files", null, readTimeoutMs = 60_000)))

    /** A small JPEG of a browser tab (GET /api/browser/tabs/{id}/snapshot), [width] pixels wide. */
    fun tabSnapshot(tabId: String, width: Int): ByteArray {
        val conn = open("$baseUrl/api/browser/tabs/" + java.net.URLEncoder.encode(tabId, "UTF-8") + "/snapshot?width=$width")
        return conn.keepAlive {
            conn.connectTimeout = Timing.CONNECT_TIMEOUT_MS
            conn.readTimeout = 15_000
            conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
            val code = conn.responseCode
            if (code !in 200..299) throw ApiException(code, "Snapshot failed (HTTP $code)")
            conn.inputStream.use { it.readBytes() }
        }
    }

    internal fun rawCall(method: String, path: String, body: JSONObject? = null, readTimeoutMs: Int = 20_000): String =
        call(method, path, body, readTimeoutMs = readTimeoutMs)

    private fun obj(method: String, path: String, body: JSONObject? = null) =
        JSONObject(call(method, path, body))

    private fun arr(method: String, path: String) = JSONArray(call(method, path, null))

    private fun call(
        method: String,
        path: String,
        body: JSONObject?,
        connectTimeoutMs: Int = Timing.CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = 20_000,
        auth: Boolean = true,
        text: String? = null,
        headers: Map<String, String> = emptyMap(),
        retried: Boolean = false,
        poll: Boolean = false,
        raw: ByteArray? = null,
    ): String {
        val conn = open(baseUrl + path)
        if (poll) polling = conn
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Accept", "application/json")
            if (auth) conn.setRequestProperty("Authorization", "Bearer ${bearer()}")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val payload = text ?: body?.toString()
            if (raw != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/octet-stream")
                conn.setFixedLengthStreamingMode(raw.size)
                conn.outputStream.use { it.write(raw) }
            } else if (payload != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(payload.toByteArray()) }
            }
            val code = conn.responseCode
            if (code == 401 && auth && creds.paired && !retried) {
                // The session ran out (or the server restarted): get a new one with the phone's key, once.
                creds.session = null
                conn.errorStream?.use { it.readBytes() } // read to the end, so the connection is reused
                return call(method, path, body, connectTimeoutMs, readTimeoutMs, auth, text, headers, retried = true, poll = poll, raw = raw)
            }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                throw ApiException(code, detail?.takeIf { it.isNotBlank() } ?: "HTTP $code")
            }
            return text
        } catch (e: Throwable) {
            conn.disconnect() // a broken connection is not put back for reuse
            throw e
        } finally {
            if (poll && polling === conn) polling = null
        }
    }

    companion object {
        /** Events per page of a chat's history (the server allows up to 20,000). */
        const val EVENTS_PAGE = 5000

        /** Stopping a task waits for its turn and its programs to end. */
        private const val STOP_TIMEOUT_MS = 75_000

        /** A client for requests that carry a key or a secret: only over a checked HTTPS connection. */
        fun forKeys(current: KrewdApi, settings: ConnectionSettings, creds: Credentials): KrewdApi {
            if (current.secure) return current
            for (address in settings.addresses) {
                val api = KrewdApi(address, creds, settings.pin)
                if (runCatching { api.probe(Timing.CONNECT_TIMEOUT_MS) }.isSuccess && api.secure) return api
            }
            throw ApiException(0, "Keys only go over HTTPS, and no address answered over HTTPS")
        }

        /** Probes run here, so a slow address can finish (and be dropped) after [race] has picked another. */
        private val probes = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Tries every address at once and picks the best one that answers: a home address wins, then the owner's
         * order. When a lower-ranked address answers first, the better ones get [graceMs] more to answer.
         */
        suspend fun race(
            settings: ConnectionSettings, creds: Credentials, addresses: List<String> = settings.addresses,
            graceMs: Long = Timing.HOME_GRACE_MS,
        ): KrewdApi {
            val ranked = ConnectionSettings.ranked(addresses)
            if (ranked.isEmpty()) throw IOException("No server address set")
            val results = Channel<Pair<Int, Result<KrewdApi>>>(Channel.UNLIMITED)
            ranked.forEachIndexed { i, address ->
                probes.launch {
                    val api = KrewdApi(address, creds, settings.pin)
                    val timeout = if (ConnectionSettings.isLocal(address)) Timing.HOME_PROBE_MS else Timing.CONNECT_TIMEOUT_MS
                    results.trySend(i to runCatching { api.probe(timeout); api })
                }
            }
            val pick = RacePick<KrewdApi>(ranked.size)
            // Name lookups are outside the connect timeout, so the whole race has its own limit too.
            val deadline = SystemClock.elapsedRealtime() + Timing.RACE_LIMIT_MS
            var graceEnd = Long.MAX_VALUE
            while (true) {
                pick.winner()?.let { return it }
                val now = SystemClock.elapsedRealtime()
                val until = minOf(graceEnd, deadline)
                if (now >= until) {
                    pick.best()?.let { return it }
                    break
                }
                val (i, result) = withTimeoutOrNull(until - now) { results.receive() } ?: continue
                if (result.isSuccess && graceEnd == Long.MAX_VALUE) graceEnd = SystemClock.elapsedRealtime() + graceMs
                pick.done(i, result)
                if (pick.allDone() && pick.best() == null) break
            }
            throw pick.error() ?: IOException("No address answered")
        }
    }
}

/** Which raced address wins: index 0 is the best ranked. Kept apart from the network so it can be tested. */
internal class RacePick<T>(size: Int) {
    private val finished = BooleanArray(size)
    private val found = arrayOfNulls<Any>(size)
    private val errors = arrayOfNulls<Throwable>(size)

    fun done(i: Int, result: Result<T>) {
        finished[i] = true
        result.onSuccess { found[i] = it }.onFailure { errors[i] = it }
    }

    @Suppress("UNCHECKED_CAST")
    fun best(): T? = found.firstOrNull { it != null } as T?

    /** The best answer once every better-ranked address has failed: nothing better can come. */
    fun winner(): T? {
        val i = found.indexOfFirst { it != null }
        return if (i >= 0 && (0 until i).all { finished[it] }) best() else null
    }

    fun allDone(): Boolean = finished.all { it }

    /** The error of the last-ranked address that failed (usually the one meant for away from home). */
    fun error(): Throwable? = errors.lastOrNull { it != null }
}

/** Runs [block] on [this] connection; on a failure the connection is dropped instead of kept for reuse. */
internal inline fun <T> HttpURLConnection.keepAlive(block: () -> T): T = try {
    block()
} catch (e: Throwable) {
    disconnect()
    throw e
}
