package app.krewd.data

import org.json.JSONObject
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Ordered by the server. The centre always belongs to the first window, even if the other is lower. */
data class PlanLimit(val minutes: Int, val left: Int, val reset: Instant?) {
    val name: String get() = windowName(minutes)

    fun resetTime(now: Instant, zone: ZoneId = ZoneId.systemDefault()): String? {
        val at = reset?.atZone(zone) ?: return null
        val pattern = if (at.toLocalDate() == now.atZone(zone).toLocalDate()) "h:mm a"
        else if (at.toLocalDate().isBefore(now.atZone(zone).toLocalDate().plusDays(7))) "EEE, h:mm a" else "MMM d, h:mm a"
        return at.format(DateTimeFormatter.ofPattern(pattern))
    }

    fun countdown(now: Instant): String? {
        val mins = (Duration.between(now, reset ?: return null).toMillis() + 59_999) / 60_000
        return when {
            mins <= 0 -> "Reset due"
            mins >= 1440 -> "in ${mins / 1440}d ${mins / 60 % 24}h ${mins % 60}m"
            mins >= 60 -> "in ${mins / 60}h ${mins % 60}m"
            else -> "in ${mins}m"
        }
    }
}

data class PlanMeter(val windows: List<PlanLimit>) {
    val warning get() = windows.minByOrNull { it.left }?.takeIf { it.left <= 15 }

    companion object {
        /** null hides the meter (e.g. API billing). An empty list means a plan with no reliable reading. */
        fun from(o: JSONObject): PlanMeter? = when (o.optString("state")) {
            "ok" -> PlanMeter(o.optJSONArray("windows").objects().take(2).map { w ->
                PlanLimit(w.getInt("minutes"), 100 - w.getInt("used_percent"), w.optStringOrNull("resets_at")?.let(Instant::parse))
            })
            "unavailable" -> PlanMeter(emptyList())
            else -> null
        }
    }
}

fun KrewdApi.planMeter(engine: String): PlanMeter? {
    val id = URLEncoder.encode(engine, "UTF-8")
    return PlanMeter.from(JSONObject(rawCall("GET", "/api/usage/$id/meter", readTimeoutMs = 100_000)))
}
