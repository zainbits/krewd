package app.krewd.data

import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject

/**
 * What a chat waits for (server waits.py): Krewd wakes it when that is over. [failed]: it was woken and its turn ended
 * with an error. [own]: the agent waits by itself (a background command), which ends when Krewd restarts.
 */
data class Wait(
    val id: String,
    val sessionId: String,
    val chat: String?,
    val what: String,
    val at: String?,
    val expectAt: String?,
    val failed: Boolean,
    val createdAt: String,
    val own: Boolean,
    val recovery: String? = null,
    val detail: String? = null,
    val waking: Boolean = false,
    val manager: Boolean = false,
) {
    /** "Expected 20:15, in 45 min"; "Since 18:21" when nobody knows how long it takes. */
    fun time(now: Instant = Instant.now()): String {
        val due = expectAt ?: at
        if (failed || due == null) return "Since ${clock(createdAt, now)}"
        return "${if (expectAt != null) "Expected" else "At"} ${clock(due, now)}, ${left(due, now)}"
    }

    val title: String get() = if (own) "Something the agent watches itself" else what.replaceFirstChar { it.uppercase() }

    /** What the owner has to know about it; null: nothing special. */
    val note: String? get() = when {
        waking -> "Waking… Waiting for the agent to respond."
        recovery != null && !failed -> "One retry scheduled. Cancel to keep it stopped."
        recovery == "quota" -> "Wake now after switching accounts, or schedule one retry at reset."
        recovery == "login" -> "Sign in under Settings → Agents, then wake this chat."
        recovery != null -> detail
        failed -> "It is over, but the agent stopped with an error when Krewd woke it. Wake it again once that is fixed."
        own -> "Krewd cannot wake this chat: the wait is lost if Krewd restarts."
        else -> null
    }

    companion object {
        fun from(o: JSONObject) = Wait(
            id = o.getString("id"),
            sessionId = o.optString("session_id"),
            chat = o.optStringOrNull("title"),
            what = o.optString("what"),
            at = o.optStringOrNull("at"),
            expectAt = o.optStringOrNull("expect_at"),
            failed = o.optString("status") == "failed",
            createdAt = o.optString("created_at"),
            own = o.optBoolean("own"),
            recovery = o.optStringOrNull("recovery"), detail = o.optStringOrNull("detail"),
            waking = o.optBoolean("waking"), manager = o.optBoolean("manager"),
        )

        private fun clock(iso: String, now: Instant): String {
            val zone = ZoneId.systemDefault()
            val t = runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(zone) }.getOrNull() ?: return "-"
            val today = now.atZone(zone).toLocalDate()
            return t.format(DateTimeFormatter.ofPattern(when (t.toLocalDate()) {
                today -> "HH:mm"
                today.plusDays(1) -> "'tomorrow' HH:mm"
                else -> "EEE d MMM HH:mm"
            }))
        }

        private fun left(iso: String, now: Instant): String {
            val at = runCatching { OffsetDateTime.parse(iso).toInstant() }.getOrNull() ?: return "-"
            val m = Math.round(Duration.between(now, at).seconds / 60.0)
            val span = if (Math.abs(m) >= 120) "${Math.round(Math.abs(m) / 60.0)}h" else "${Math.abs(m)} min"
            return if (m < 0) "$span late" else if (m == 0L) "due now" else "in $span"
        }
    }
}
