/**
 * What the pill at the top of every page says while Krewd is away (ui/ConnPill.kt; the web's lib/connPill.ts has the
 * same words and test cases: change both). The server says "restarting" just before it stops; a crash or a lost network
 * says nothing, so that is only "Reconnecting".
 */
package app.krewd.data

import app.krewd.Connection

class PillWords(val waiting: Boolean, val text: String, val why: Boolean = false)

/** A restart takes about 15 s; after this it is a slow one. */
private const val SLOW_MS = 30_000L
/** The server did not come back: it was stopped, or it cannot start. */
const val RESTART_LOST_MS = 90_000L
/** A drop shorter than this is not worth a word. */
private const val DROP_MS = 2_000L

/** [restartingSince]: when the server said it restarts; [downSince]: when the connection was lost (0: neither). */
fun pillWords(connection: Connection, restartingSince: Long, downSince: Long, now: Long): PillWords? {
    val restart = if (restartingSince > 0) now - restartingSince else -1
    if (restart in 0 until RESTART_LOST_MS) {
        return PillWords(true, "${if (restart < SLOW_MS) "Restarting Krewd…" else "Still restarting…"} ${restart / 1000} s")
    }
    if (downSince == 0L || now - downSince < DROP_MS) return null
    return when (connection) {
        is Connection.Reconnecting -> PillWords(true, "Reconnecting…")
        Connection.NoNetwork -> PillWords(false, "No network")
        is Connection.Offline -> PillWords(false, "Can’t reach Krewd", why = true)
        else -> null
    }
}

/** Whether to say "Krewd is back": after a restart it announced, or when another version answers. */
fun isBack(restartingSince: Long, before: String, now: String): Boolean =
    restartingSince > 0 || (before.isNotEmpty() && now.isNotEmpty() && before != now)
