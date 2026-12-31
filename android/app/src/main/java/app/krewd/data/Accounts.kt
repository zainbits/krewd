package app.krewd.data

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** How much of one of the plan's limits is used: [minutes] is the window's length (300 is 5 hours, 10080 a week). */
data class UsageWindow(val minutes: Int, val usedPercent: Int, val resetsAt: Instant? = null) {
    fun description(zone: ZoneId = ZoneId.systemDefault()): String {
        val time = resetsAt?.atZone(zone)?.format(DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a"))
        val reset = if (time == null) "Reset unknown" else "Resets $time"
        return "${windowName(minutes)}: $usedPercent% used\n$reset"
    }
}

/**
 * One of an agent's sign-ins (Codex can have several, one of them [active]). [email] and [plan] are what the agent
 * told after the sign-in, and stay when it is signed out. [main] is the machine's own sign-in, which is never removed.
 */
data class AgentAccount(
    val id: String,
    val main: Boolean,
    val active: Boolean,
    val email: String?,
    val plan: String?,
    val loggedIn: Boolean?,
    /** The sign-in is there, but the provider no longer takes it. */
    val expired: Boolean,
    val usage: List<UsageWindow>,
) {
    /** It cannot run the agent until the owner signs in to it again. */
    val needsSignIn: Boolean get() = loggedIn == false || expired

    /** What to call it: its email, or what is known of it without one. */
    val label: String get() = email ?: if (loggedIn == false) "No account yet" else "Sign-in account"

    /** Its pill under Runs on. */
    val pill: String get() = when {
        needsSignIn && email == null -> "Sign in"
        needsSignIn -> "$label · Sign in again"
        else -> listOfNotNull(label, plan?.let(::planName)).joinToString(" · ")
    }

    /** The account picker shows sign-in state only. */
    val status: String get() = when {
        loggedIn == null -> "Checking…"
        expired -> "The sign-in has expired"
        loggedIn == false -> "Signed out"
        else -> "Signed in"
    }

    companion object {
        fun from(o: JSONObject) = AgentAccount(
            id = o.optString("id"),
            main = o.optBoolean("main"),
            active = o.optBoolean("active"),
            email = o.optStringOrNull("email"),
            plan = o.optStringOrNull("plan"),
            loggedIn = if (o.isNull("logged_in") || !o.has("logged_in")) null else o.optBoolean("logged_in"),
            expired = o.optBoolean("expired"),
            usage = o.optJSONObject("usage")?.optJSONArray("windows").objects().map { window ->
                val reset = try {
                    window.optStringOrNull("resets_at")?.let(Instant::parse)
                } catch (_: DateTimeParseException) {
                    null
                }
                UsageWindow(window.optInt("minutes"), window.optInt("used_percent"), reset)
            },
        )
    }
}

/** "plus" as the agent names the plan reads "Plus". */
fun planName(plan: String): String = plan.replace('_', ' ').replaceFirstChar { it.uppercase() }

fun windowName(minutes: Int): String = when {
    minutes == 7 * 24 * 60 -> "Weekly"
    minutes % (24 * 60) == 0 -> "${minutes / (24 * 60)}-day"
    minutes % 60 == 0 -> "${minutes / 60}-hour"
    else -> "$minutes-minute"
}
