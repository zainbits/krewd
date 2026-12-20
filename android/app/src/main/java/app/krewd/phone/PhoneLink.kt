package app.krewd.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import app.krewd.data.KrewdApi
import app.krewd.data.LiveSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.random.Random

/**
 * This phone's link to Krewd for phone control (`/api/phone/link`, docs/api.md "Phone control"), held while the
 * accessibility service is on. One WebSocket over the app's pinned TLS ([LiveSocket]), with the phone's own session.
 * It pings every 60 s (20 s while a chat has the phone), and comes back with a growing pause (2 s up to 60 s, with
 * jitter) after it drops; the screen coming on or a new network tries again at once ([poke]). The server's `grant`
 * and `release` say which chat may use the phone; its `cmd`s are run by [onCommand] and answered with `result`.
 * Stop on the phone is sent at once, or first thing when the link is back.
 */
internal class PhoneLink(
    private val context: Context,
    private val scope: CoroutineScope,
    private val name: String,
    private val api: suspend () -> KrewdApi?,
    private val onGrant: (Grant) -> Unit,
    private val onRelease: () -> Unit,
    private val onCommand: suspend (sessionId: String, op: String, args: JSONObject) -> JSONObject,
    private val onLinked: (Boolean) -> Unit,
) {
    data class Grant(val sessionId: String, val title: String, val reason: String)

    private var job: Job? = null
    @Volatile private var socket: LiveSocket? = null
    @Volatile private var granted = false
    @Volatile private var stopPending = false
    private val pokes = Channel<Unit>(Channel.CONFLATED)

    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { poke() }
    }
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { poke() }
    }

    fun start() {
        if (job != null) return
        context.registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON))
        runCatching { context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network) }
        job = scope.launch(Dispatchers.IO) { loop() }
    }

    fun close() {
        job?.cancel()
        job = null
        socket?.close()
        runCatching { context.unregisterReceiver(screenOn) }
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
    }

    /** Try again now instead of after the pause (the screen came on, a network came up, the app came to the front). */
    fun poke() {
        pokes.trySend(Unit)
    }

    /** The owner tapped Stop: tell Krewd now, or as soon as the link is back. */
    fun stop() {
        granted = false
        stopPending = true
        val s = socket ?: return
        scope.launch(Dispatchers.IO) {
            if (runCatching { s.send(JSONObject().put("type", "stop").toString()) }.isSuccess) stopPending = false
        }
    }

    private suspend fun pause(ms: Long) {
        withTimeoutOrNull(ms) { pokes.receive() }
    }

    private suspend fun loop() {
        var backoff = FIRST_PAUSE_MS
        while (scope.isActive) {
            val client = api()
            if (client == null) {
                pause(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_PAUSE_MS)
                continue
            }
            var pinger: Job? = null
            try {
                val s = client.openPhoneLink(name, CONNECT_MS)
                socket = s
                s.readTimeout(READ_MS)
                val ready = JSONObject(s.read())
                if (ready.optString("type") == "error") {
                    if (ready.optInt("status") == 401) client.dropSession()
                    throw java.io.IOException(ready.optString("detail", "refused"))
                }
                backoff = FIRST_PAUSE_MS
                onLinked(true)
                if (stopPending && runCatching { s.send(JSONObject().put("type", "stop").toString()) }.isSuccess) stopPending = false
                val held = ready.optJSONObject("grant")
                if (held != null && !stopPending) grant(held) else if (granted) release()
                pinger = scope.launch(Dispatchers.IO) {
                    var n = 0
                    while (isActive) {
                        delay(if (granted) PING_BUSY_MS else PING_IDLE_MS)
                        runCatching { s.send(JSONObject().put("type", "ping").put("id", ++n).toString()) }.onFailure { s.close() }
                    }
                }
                while (true) {
                    val m = JSONObject(s.read())
                    when (m.optString("type")) {
                        "grant" -> if (!stopPending) grant(m)
                        "release" -> release()
                        "cmd" -> {
                            val id = m.optString("id")
                            scope.launch(Dispatchers.Default) {
                                val result = runCatching { onCommand(m.optString("session_id"), m.optString("op"), m.optJSONObject("args") ?: JSONObject()) }
                                    .getOrElse { JSONObject().put("ok", false).put("text", "the phone could not do it: ${it.message}") }
                                runCatching { s.send(result.put("type", "result").put("id", id).toString()) }
                            }
                        }
                        "error" -> {
                            if (m.optInt("status") == 401) client.dropSession()
                            throw java.io.IOException(m.optString("detail", "the server ended the link"))
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // dropped, refused or offline: the pause below, then again
            } finally {
                pinger?.cancel()
                socket?.close()
                socket = null
                onLinked(false)
            }
            pause(backoff + Random.nextLong(backoff / 4 + 1))
            backoff = (backoff * 2).coerceAtMost(MAX_PAUSE_MS)
        }
    }

    private fun grant(m: JSONObject) {
        granted = true
        onGrant(Grant(m.optString("session_id"), m.optString("title"), m.optString("reason")))
    }

    private fun release() {
        granted = false
        onRelease()
    }

    companion object {
        private const val CONNECT_MS = 10_000
        private const val PING_IDLE_MS = 60_000L
        private const val PING_BUSY_MS = 20_000L
        /** A read waits longer than the slowest ping schedule, plus the server's answer. */
        private const val READ_MS = 100_000
        private const val FIRST_PAUSE_MS = 2_000L
        private const val MAX_PAUSE_MS = 60_000L
    }
}
