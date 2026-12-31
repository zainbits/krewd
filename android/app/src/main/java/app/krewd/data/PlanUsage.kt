package app.krewd.data

import org.json.JSONObject

/**
 * One agent's plan usage (`GET /api/usage`): what its own usage command (Claude Code `/usage`, Codex `/status`)
 * answered, as the agent wrote it (Markdown), or why there is none.
 */
data class PlanUsage(
    val engine: String,
    val name: String,
    /** ok, profile (runs on a gateway: no plan limits), signed_out, none (no usage command) or error. */
    val state: String,
    val text: String?,
    val command: String?,
    val profile: String?,
    val error: String?,
    /** When Krewd last asked the agent (ISO 8601), or null when it was not asked. */
    val checkedAt: String?,
    /** Whose limits these are, for an agent that can have several accounts (Codex). */
    val account: String? = null,
    val accounts: List<AgentAccount> = emptyList(),
    val windows: List<PlanLimit> = emptyList(),
) {
    companion object {
        fun from(o: JSONObject) = PlanUsage(
            engine = o.optString("engine"),
            name = o.optString("name").ifBlank { o.optString("engine") },
            state = o.optString("state"),
            text = o.optString("text").takeIf { o.has("text") && !o.isNull("text") && it.isNotBlank() },
            command = o.optString("command").takeIf { o.has("command") && !o.isNull("command") },
            profile = o.optString("profile").takeIf { o.has("profile") && !o.isNull("profile") },
            error = o.optString("error").takeIf { o.has("error") && !o.isNull("error") },
            checkedAt = o.optString("checked_at").takeIf { o.has("checked_at") && !o.isNull("checked_at") },
            account = o.optStringOrNull("account"),
            accounts = o.optJSONArray("accounts").objects().map { AgentAccount.from(it) },
            windows = PlanMeter.from(o)?.windows.orEmpty(),
        )
    }
}

/**
 * Every agent's plan usage. A check starts the agent's own process and asks it, so it can take a few seconds
 * (the server answers from what it kept for a minute; [refresh] asks again, at most every 10 s).
 */
fun KrewdApi.planUsage(refresh: Boolean = false): List<PlanUsage> {
    val res = JSONObject(rawCall("GET", "/api/usage" + if (refresh) "?refresh=true" else "", readTimeoutMs = 150_000))
    val list = res.optJSONArray("agents") ?: return emptyList()
    return (0 until list.length()).map { PlanUsage.from(list.getJSONObject(it)) }
}
