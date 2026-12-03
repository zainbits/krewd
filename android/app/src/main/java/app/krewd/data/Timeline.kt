package app.krewd.data

/** One row in a task's chat. Keys are stable so the list keeps scroll position as rows grow. */
sealed interface ChatItem {
    val key: String
}

/**
 * A message the owner sent. [state]: queued (stored on the server: one tick), delivered (the agent has it:
 * two ticks; [how] is "steered" or "started"), cancelled (dropped by Stop). Local rows not yet stored use
 * sending and failed.
 */
data class UserItem(
    override val key: String,
    val text: String,
    val attachments: List<Attachment> = emptyList(),
    val tabs: List<BrowserTab> = emptyList(),
    val messageId: String? = null,
    val clientId: String? = null,
    val delivery: String? = null,
    val state: String? = null,
    /** It waits above the composer for the running turn (queued while one ran), not in the chat. */
    val waits: Boolean = false,
    val how: String? = null,
    /** Set when Krewd sent it, not the owner: "routine" (a run of a routine) or "compact". */
    val purpose: String? = null,
    /** For a routine run: its title, trigger (schedule or manual) and instructions version. */
    val routineTitle: String? = null,
    val trigger: String? = null,
    val version: Int? = null,
    /** For a routine run: the triggers that fired and the attempt (2 of 3 for a follow-up). */
    val triggers: List<String> = emptyList(),
    val attempt: Int = 1,
    val maxAttempts: Int = 1,
    /** A follow-up attempt that continues the chat and agent session of the attempt before it. */
    val continued: Boolean = false,
    /** For a switch: the agent (engine id) the chat moves to. */
    val switchTo: String? = null,
    /** Krewd chats attached with @. */
    val chats: List<ChatRef> = emptyList(),
    /** For a reply sent back ("result") or a message from another chat ("prompt"): that chat. */
    val fromId: String? = null,
    val fromTitle: String? = null,
    /** For a reply sent back: false when it is a note saying why no reply comes. */
    val ok: Boolean = true,
    /** For a reply sent back: "sub-agent" or "chat". */
    val fromKind: String? = null,
    /** Margin notes on parts of earlier replies, shown above the text. */
    val notes: List<ReplyNote> = emptyList(),
    /** Sent from voice mode (heard lines from the composer): the bubble shows a small mic. */
    val voice: Boolean = false,
) : ChatItem

/** This chat started a side session or sub-agent, or sent a message to another chat ([kind] side, subagent, prompt). */
data class LinkItem(override val key: String, val kind: String, val chatId: String, val title: String, val returns: Boolean) : ChatItem

/** An agent's proposal in its own chat; later events for it replace the row. */
data class ProposalItem(override val key: String, val proposal: Proposal) : ChatItem

/** A question an agent asked the owner (`krewd ask`); later events for it (the answer) replace the row. */
data class AskItem(override val key: String, val ask: AgentAsk) : ChatItem

/** The chat moved to another agent; [summary] is the handover the previous agent wrote. */
data class SwitchItem(override val key: String, val fromName: String, val toName: String, val summary: String?) : ChatItem

data class TextItem(override val key: String, val role: String, val text: String) : ChatItem {
    val isThought: Boolean get() = role == "thought"
}

data class ToolItem(
    override val key: String,
    val title: String,
    val kind: String?,
    val status: String?,
    val input: String?,
    val output: String?,
    /** Images in the tool result (a screenshot the agent read), as names for GET /api/tool-images. */
    val images: List<String> = emptyList(),
) : ChatItem

data class PlanEntry(val content: String, val status: String)

data class PlanItem(override val key: String, val entries: List<PlanEntry>) : ChatItem

data class ApprovalItem(override val key: String, val approval: Approval) : ChatItem

/** Other Krewd chats the agent's reply named by id, with their titles (`chats` on turn_end): each opens that chat. */
data class NamedChatsItem(override val key: String, val chats: List<ChatRef>) : ChatItem

/** Files the agent handed back in its reply (they live in the server's shared folders). */
data class FilesItem(override val key: String, val files: List<Attachment>) : ChatItem

data class NoticeItem(override val key: String, val text: String, val isError: Boolean) : ChatItem

/**
 * Folds the server's durable events into chat rows. Text events append to the row with the same
 * message id; tool, plan and approval events replace their row, so replaying the whole log and
 * applying live events give the same result.
 */
class Timeline {
    private val items = ArrayList<ChatItem>()
    private val index = HashMap<String, Int>()
    private val messages = HashMap<String, String>() // message id -> row key
    /** Client ids the server has stored, so local "sending" rows can be dropped. */
    val clientIds = HashSet<String>()
    var lastSeq: Long = 0
        private set

    fun snapshot(): List<ChatItem> = items.toList()

    fun apply(event: Event): Boolean {
        if (event.seq <= lastSeq) return false
        lastSeq = event.seq
        val p = event.payload
        when (event.kind) {
            "user" -> {
                val messageId = p.optStringOrNull("message_id")
                val item = UserItem(
                    key = "user-${event.seq}",
                    text = p.optString("text"),
                    attachments = Attachment.list(p.optJSONArray("attachments")),
                    tabs = p.optJSONArray("tabs").objects().map { BrowserTab(it.optString("id"), it.optString("title"), it.optString("url")) },
                    messageId = messageId,
                    clientId = p.optStringOrNull("client_id"),
                    delivery = p.optStringOrNull("delivery"),
                    // Messages from before delivery tracking: treat as delivered.
                    state = if (messageId == null) "delivered" else "queued",
                    // Older servers do not say: anything not steered waited.
                    waits = messageId != null && (if (p.has("waits")) p.optBoolean("waits") else p.optStringOrNull("delivery") != "steer"),
                    purpose = p.optStringOrNull("purpose"),
                    routineTitle = p.optJSONObject("meta")?.optStringOrNull("title"),
                    trigger = p.optJSONObject("meta")?.optStringOrNull("trigger"),
                    version = p.optJSONObject("meta")?.optInt("version"),
                    triggers = p.optJSONObject("meta")?.optJSONArray("triggers")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
                    attempt = p.optJSONObject("meta")?.optInt("attempt", 1) ?: 1,
                    maxAttempts = p.optJSONObject("meta")?.optInt("max_attempts", 1) ?: 1,
                    continued = p.optJSONObject("meta")?.optBoolean("continued") ?: false,
                    switchTo = p.optJSONObject("meta")?.optStringOrNull("to"),
                    chats = ChatRef.list(p.optJSONArray("chats")),
                    fromId = p.optJSONObject("meta")?.optStringOrNull("from"),
                    fromTitle = p.optJSONObject("meta")?.optStringOrNull("from_title"),
                    ok = p.optJSONObject("meta")?.optBoolean("ok", true) ?: true,
                    fromKind = p.optJSONObject("meta")?.optStringOrNull("kind"),
                    notes = ReplyNote.list(p.optJSONArray("notes")),
                    // true since 0.33.0; an object (who said it, how it was routed) on 0.32 voice messages
                    voice = p.optJSONObject("meta")?.opt("voice").let { it != null && it != false && it != org.json.JSONObject.NULL },
                )
                add(item)
                if (messageId != null) messages[messageId] = item.key
                item.clientId?.let { clientIds.add(it) }
            }
            "message" -> {
                val key = messages[p.optString("id")] ?: return false
                val at = index[key] ?: return false
                val item = items[at] as? UserItem ?: return false
                val state = p.optString("state")
                val updated = item.copy(
                    state = state, how = p.optStringOrNull("delivered_how"),
                    delivery = p.optStringOrNull("delivery") ?: item.delivery,
                    // Queued again (a steer that came too late): it now waits for the next turn.
                    waits = state == "queued" || item.waits,
                )
                val waited = item.state == "queued" || item.state == "steering"
                when {
                    state == "withdrawn" -> remove(at)  // taken back before it ran: gone from the chat
                    // A message that waited joins the chat where it was sent to the agent (or stopped), not where
                    // it was written.
                    waited && state != "queued" && state != "steering" -> { remove(at); add(updated) }
                    else -> put(key, updated)
                }
            }
            "text" -> {
                val key = "text-" + p.optString("message_id", event.seq.toString())
                val existing = index[key]?.let { items[it] as? TextItem }
                if (existing != null) {
                    put(key, existing.copy(text = existing.text + p.optString("text")))
                } else {
                    add(TextItem(key, p.optString("role", "assistant"), p.optString("text")))
                }
            }
            "tool" -> {
                val key = "tool-" + p.optString("tool_call_id", event.seq.toString())
                put(
                    key,
                    ToolItem(
                        key = key,
                        title = p.optString("title", "Tool"),
                        kind = p.optStringOrNull("kind"),
                        status = p.optStringOrNull("status"),
                        input = p.optStringOrNull("input"),
                        output = p.optStringOrNull("output"),
                        images = p.optJSONArray("images").strings(),
                    ),
                )
            }
            "plan" -> {
                val entries = p.optJSONArray("entries").objects().map {
                    PlanEntry(it.optString("content"), it.optString("status", "pending"))
                }
                // One live plan per turn: later updates replace it in place.
                val key = index.keys.firstOrNull { it.startsWith("plan-open") } ?: "plan-open-${event.seq}"
                put(key, PlanItem(key, entries))
            }
            "approval" -> {
                val approval = Approval.from(p)
                put("approval-${approval.id}", ApprovalItem("approval-${approval.id}", approval))
            }
            "error" -> add(NoticeItem("error-${event.seq}", p.optString("message", "Something went wrong"), isError = true))
            "link" -> {
                val chat = p.optStringOrNull("chat_id") ?: return false
                add(LinkItem("link-${event.seq}", p.optString("kind", "side"), chat, p.optString("title").ifBlank { "Chat" }, p.optBoolean("returns")))
            }
            "proposal" -> {
                val proposal = Proposal.from(p)
                if (proposal.id.isBlank()) return false
                put("proposal-${proposal.id}", ProposalItem("proposal-${proposal.id}", proposal))
            }
            "ask" -> {
                val ask = AgentAsk.from(p)
                if (ask.id.isBlank()) return false
                put("ask-${ask.id}", AskItem("ask-${ask.id}", ask))
            }
            "switch" -> add(
                SwitchItem(
                    "switch-${event.seq}",
                    p.optString("from_name", p.optString("from")),
                    p.optString("to_name", p.optString("to")),
                    p.optStringOrNull("summary"),
                ),
            )
            "compact" -> add(
                when {
                    !p.optBoolean("ok") -> NoticeItem("compact-${event.seq}", "Compacting did not finish; the context is unchanged", isError = true)
                    p.optString("how") == "native" -> NoticeItem("compact-${event.seq}", "Context compacted by the agent", isError = false)
                    else -> NoticeItem("compact-${event.seq}", "Context compacted: a fresh agent session continues from the handover above", isError = false)
                },
            )
            "turn_end" -> {
                closePlan()
                ChatRef.list(p.optJSONArray("chats")).takeIf { it.isNotEmpty() }?.let { add(NamedChatsItem("chats-${event.seq}", it)) }
                Attachment.list(p.optJSONArray("files")).takeIf { it.isNotEmpty() }?.let { add(FilesItem("files-${event.seq}", it)) }
                when (p.optString("stop_reason")) {
                    "cancelled" -> add(NoticeItem("end-${event.seq}", "Stopped", isError = false))
                    "max_tokens", "max_turn_requests" -> add(NoticeItem("end-${event.seq}", "Stopped at the agent's limit", isError = true))
                    "refusal" -> add(NoticeItem("end-${event.seq}", "The agent declined this request", isError = true))
                }
            }
            else -> return false
        }
        return true
    }

    private fun closePlan() {
        val key = index.keys.firstOrNull { it.startsWith("plan-open") } ?: return
        val at = index.remove(key) ?: return
        val plan = items[at] as PlanItem
        val closedKey = key.replace("plan-open", "plan")
        items[at] = plan.copy(key = closedKey)
        index[closedKey] = at
    }

    private fun remove(at: Int) {
        items.removeAt(at)
        index.clear()
        items.forEachIndexed { i, it -> index[it.key] = i }
    }

    private fun add(item: ChatItem) {
        index[item.key] = items.size
        items.add(item)
    }

    private fun put(key: String, item: ChatItem) {
        val at = index[key]
        if (at == null) add(item) else items[at] = item
    }
}
