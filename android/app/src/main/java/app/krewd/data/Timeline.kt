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
    /** In a card's chat: it waits for the card's turn on the board, not for this chat's turn. */
    val parked: Boolean = false,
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
    /** Changed by the owner while it waited. */
    val edited: Boolean = false,
    /** The owner edits it (state `editing`) and the turn it waited for has ended: it is held for them. */
    val passed: Boolean = false,
    /** When the owner sent it (ISO), also when it waited for its turn. */
    val at: String? = null,
) : ChatItem {
    /** Not with the agent yet: queued, on its way into the turn, or being edited. */
    val undelivered: Boolean get() = state == "queued" || state == "steering" || state == "editing"
}

/** This chat started a side session or sub-agent, or sent a message to another chat ([kind] side, subagent, prompt). */
data class LinkItem(override val key: String, val kind: String, val chatId: String, val title: String, val returns: Boolean) : ChatItem

/** An agent's proposal in its own chat; later events for it replace the row. */
data class ProposalItem(override val key: String, val proposal: Proposal) : ChatItem

/** A question an agent asked the owner (`krewd ask`); later events for it (the answer) replace the row. */
data class AskItem(override val key: String, val ask: AgentAsk) : ChatItem

/** The chat moved to another agent; [summary]: before 0.66 the previous agent wrote a handover. */
data class SwitchItem(override val key: String, val fromName: String, val toName: String, val summary: String?) : ChatItem

data class TextItem(
    override val key: String,
    val role: String,
    val text: String,
    /** Handed-back files this reply shows where it names them, and all it names (Handed.kt), known when its turn ends. */
    val shows: List<Attachment> = emptyList(),
    val names: List<Attachment> = emptyList(),
    /** When its last words came (ISO). */
    val at: String? = null,
    /** The margin notes it answers, by their numbers (NoteTags.kt). */
    val noted: Noted? = null,
) : ChatItem {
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
    /** The files an edit changes, as the server's unified hunks (docs/api.md, Tool calls). */
    val diffs: List<FileDiff> = emptyList(),
    /** How long it took, once it is done; a command's exit code where the agent reports one. */
    val ms: Long? = null,
    val exit: Int? = null,
    /** When the server first heard of the call (its clock, epoch ms): the live timer of a running step. */
    val started: Long? = null,
) : ChatItem {
    val done: Boolean get() = status == "completed" || status == "failed"
    val failed: Boolean get() = status == "failed"
}

/**
 * What one tool call changes in one file. [patch]: `@@ -12,7 +12,9 @@` headers (a bare `@@ @@` when the place in the
 * file is not known), then lines that start with a space, `-` or `+`. [cut]: lines the server left out for size;
 * [big]: too large to diff; [trimmed]: dropped by the chat's Trim. [op]: "add" for a new file, "delete" for a removed one.
 */
data class FileDiff(
    val path: String,
    val patch: String,
    val adds: Int,
    val dels: Int,
    val op: String? = null,
    val cut: Int = 0,
    val big: Boolean = false,
    val trimmed: Boolean = false,
) {
    val name: String get() = path.substringAfterLast('/')
    val folder: String get() = path.substringBeforeLast('/', "")

    companion object {
        fun list(array: org.json.JSONArray?): List<FileDiff> = array.objects().mapNotNull { o ->
            val path = o.optString("path").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            FileDiff(
                path = path,
                patch = o.optString("patch"),
                adds = o.optInt("adds"),
                dels = o.optInt("dels"),
                op = o.optStringOrNull("op"),
                cut = o.optInt("cut"),
                big = o.optBoolean("big"),
                trimmed = o.optBoolean("trimmed"),
            )
        }
    }
}

/** One file's changes in a turn: every edit of it, in order. */
data class FileChange(val path: String, val adds: Int, val dels: Int, val op: String?, val diffs: List<FileDiff>) {
    val name: String get() = path.substringAfterLast('/')
}

/** The files a turn changed, shown when it ends (only when it made more than one edit). */
data class ChangesItem(override val key: String, val files: List<FileChange>) : ChatItem {
    val adds: Int get() = files.sumOf { it.adds }
    val dels: Int get() = files.sumOf { it.dels }
}

/**
 * A run of the agent's work between two replies, shown as one row: tool calls and the thoughts among them
 * ([steps]: [ToolItem]s and thought [TextItem]s, in order). Made by [groupWork], never by the server.
 */
data class WorkItem(override val key: String, val steps: List<ChatItem>) : ChatItem {
    val tools: List<ToolItem> get() = steps.filterIsInstance<ToolItem>()
}

/** An edit whose changes Krewd can show stands in the chat by itself, as its diff; every other tool call joins a run. */
fun ToolItem.showsDiff(): Boolean = diffs.isNotEmpty()

/**
 * Folds each run of tool calls, and the thoughts among them, into one [WorkItem]. A run ends at anything else
 * (a reply, a message, a plan, an approval) and at an edit that shows its diff. Thoughts with no tool call near
 * them stay as they are. The run's key is its first row's, so it stays the same row while it grows.
 */
fun groupWork(items: List<ChatItem>): List<ChatItem> {
    if (items.none { it is ToolItem }) return items
    val out = ArrayList<ChatItem>(items.size)
    val run = ArrayList<ChatItem>()
    fun flush() {
        if (run.any { it is ToolItem }) out.add(WorkItem("work-" + run.first().key, run.toList())) else out.addAll(run)
        run.clear()
    }
    for (item in items) {
        val joins = (item is ToolItem && !item.showsDiff()) || (item is TextItem && item.isThought)
        if (joins) run.add(item) else { flush(); out.add(item) }
    }
    flush()
    return out
}

data class PlanEntry(val content: String, val status: String)

data class PlanItem(override val key: String, val entries: List<PlanEntry>) : ChatItem

data class ApprovalItem(override val key: String, val approval: Approval) : ChatItem

/** Other Krewd chats the agent's reply named by id, with their titles (`chats` on turn_end): each opens that chat. */
data class NamedChatsItem(override val key: String, val chats: List<ChatRef>) : ChatItem

/** Files the agent handed back in its reply (they live in the server's shared folders). */
data class FilesItem(override val key: String, val files: List<Attachment>) : ChatItem

/** The cards the turn put on the task board, as they were called then (`cards` on turn_end). */
data class CardsItem(override val key: String, val cards: List<CardRef>) : ChatItem

data class StorageStep(val id: String, val path: String, val op: String, val state: String, val label: String)
data class StorageItem(override val key: String, val steps: List<StorageStep>) : ChatItem {
    val summary: String get() {
        val done = steps.filter { it.state == "done" }
        val saved = done.all { it.op == "put" }
        val noun = if (saved) "file" else "change"
        val completed = buildString {
            append("${done.size} $noun")
            if (done.size != 1) append("s")
            if (saved) append(" saved")
        }
        val failed = steps.count { it.state == "failed" }
        val active = steps.lastOrNull { it.state == "running" }
        return listOfNotNull(
            completed.takeIf { done.isNotEmpty() },
            active?.label?.plus("…"),
            if (failed > 0) "$failed need" + (if (failed == 1) "s" else "") + " attention" else null,
        ).joinToString(" · ")
    }
}

data class NoticeItem(override val key: String, val text: String, val isError: Boolean) : ChatItem

/**
 * Folds the server's durable events into chat rows. Text events append to the row with the same
 * message id; tool, plan and approval events replace their row, so replaying the whole log and
 * applying live events give the same result.
 */
class Timeline {
    private val items = ArrayList<ChatItem>()
    private val index = HashMap<String, Int>()
    private var storageKey: String? = null
    private val storageRows = HashMap<String, String>()
    private val messages = HashMap<String, String>() // message id -> row key
    /** The running turn's edits that carry a diff (row keys, in order), for its "Changed files" row. */
    private val turnEdits = LinkedHashSet<String>()
    /** The running turn's replies (row keys, in order), for the pictures they name. */
    private val turnReplies = LinkedHashSet<String>()
    /** The message whose margin notes the running turn answers. */
    private val noted = NotedTurn<Noted>()
    /** Client ids the server has stored, so local "sending" rows can be dropped. */
    val clientIds = HashSet<String>()
    var lastSeq: Long = 0
        private set

    /** What the chat shows: a message taken back is out of it, but keeps its place here for Undo. */
    fun snapshot(): List<ChatItem> = items.filterNot { it is UserItem && it.state == "withdrawn" }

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
                    edited = p.optBoolean("edited"),
                    at = event.at,
                )
                add(item)
                if (messageId != null) messages[messageId] = item.key else joined(item)
                item.clientId?.let { clientIds.add(it) }
            }
            "message" -> {
                val key = messages[p.optString("id")] ?: return false
                val at = index[key] ?: return false
                val item = items[at] as? UserItem ?: return false
                val state = p.optString("state")
                // An edit: the message as it is now.
                val now = p.optJSONObject("content")?.let { c ->
                    item.copy(
                        text = c.optString("text"), attachments = Attachment.list(c.optJSONArray("attachments")),
                        tabs = c.optJSONArray("tabs").objects().map { BrowserTab(it.optString("id"), it.optString("title"), it.optString("url")) },
                        chats = ChatRef.list(c.optJSONArray("chats")), notes = ReplyNote.list(c.optJSONArray("notes")), edited = true,
                    )
                } ?: item
                val updated = now.copy(
                    passed = state == "editing" && item.passed,
                    state = state, how = p.optStringOrNull("delivered_how"),
                    delivery = p.optStringOrNull("delivery") ?: item.delivery,
                    // Queued again (a steer that came too late): it now waits for the next turn.
                    waits = state == "queued" || item.waits,
                    parked = p.optBoolean("parked"),
                )
                when {
                    // A message that waited joins the chat where it was sent to the agent (or stopped), not where
                    // it was written.
                    (item.undelivered || item.state == "withdrawn") && !updated.undelivered && state != "withdrawn" -> {
                        remove(at)
                        add(updated)
                        if (state == "delivered") joined(updated)
                    }
                    else -> put(key, updated)
                }
            }
            "text" -> {
                val key = "text-" + p.optString("message_id", event.seq.toString())
                val existing = index[key]?.let { items[it] as? TextItem }
                if (existing != null) {
                    put(key, existing.copy(text = existing.text + p.optString("text"), at = event.at))
                } else {
                    add(TextItem(key, p.optString("role", "assistant"), p.optString("text"), at = event.at, noted = noted.now))
                }
                if (p.optString("role", "assistant") == "assistant") {
                    turnReplies += key
                    noted.replied()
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
                        diffs = FileDiff.list(p.optJSONArray("diffs")),
                        ms = if (p.has("ms")) p.optLong("ms") else null,
                        started = if (p.has("started")) p.optLong("started") else null,
                        exit = if (p.has("exit")) p.optInt("exit") else null,
                    ),
                )
                if (p.optJSONArray("diffs")?.length() ?: 0 > 0) turnEdits.add(key)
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
            "phone_stop" -> add(NoticeItem("phone-stop-${event.seq}", "You stopped phone control on ${p.optString("phone", "the phone")}", isError = false))
            "storage_activity" -> {
                val step = StorageStep(
                    p.getString("id"), p.getString("path"), p.getString("op"),
                    p.getString("state"), p.getString("label"),
                )
                val key = storageRows.getOrPut(step.id) {
                    storageKey ?: "storage-${step.id}".also { storageKey = it }
                }
                val prior = index[key]?.let { items[it] as StorageItem }
                val steps = prior?.steps.orEmpty().toMutableList()
                val at = steps.indexOfFirst { it.id == step.id }
                if (at < 0) steps.add(step) else steps[at] = step
                put(key, StorageItem(key, steps))
            }
            "turn_end" -> {
                storageKey?.let { key ->
                    val row = items[index.getValue(key)] as StorageItem
                    if (row.steps.any { it.state == "running" }) put(key, row.copy(steps = row.steps.map {
                        if (it.state == "running") it.copy(state = "failed", label = "Unconfirmed") else it
                    }))
                }
                storageKey = null
                closePlan()
                noted.ended()
                items.forEachIndexed { i, it -> if (it is UserItem && it.state == "editing") items[i] = it.copy(passed = true) }
                changes(event.seq)?.let(::add)
                ChatRef.list(p.optJSONArray("chats")).takeIf { it.isNotEmpty() }?.let { add(NamedChatsItem("chats-${event.seq}", it)) }
                placeFiles(Attachment.list(p.optJSONArray("files"))).takeIf { it.isNotEmpty() }?.let { add(FilesItem("files-${event.seq}", it)) }
                CardRef.list(p.optJSONArray("cards")).takeIf { it.isNotEmpty() }?.let { add(CardsItem("cards-${event.seq}", it)) }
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

    private fun joined(m: UserItem) = noted.joined(Noted(m.notes, m.attachments, m.chats), m.notes.size)

    /** Gives the turn's replies the files they name; what stays is for the row under them. */
    private fun placeFiles(files: List<Attachment>): List<Attachment> {
        val replies = turnReplies.mapNotNull { key -> (index[key]?.let { items[it] } as? TextItem)?.let { key to it.text } }
        turnReplies.clear()
        val assigned = assignFiles(replies, files)
        assigned.named.forEach { (key, names) ->
            put(key, (items[index.getValue(key)] as TextItem).copy(shows = assigned.placed[key].orEmpty(), names = names))
        }
        return assigned.rest
    }

    /** The files the turn that just ended changed: only when it made more than one edit (one shows its own diff). */
    private fun changes(seq: Long): ChangesItem? {
        val edits = turnEdits.mapNotNull { key -> index[key]?.let { items[it] as? ToolItem } }.filter { !it.failed && it.diffs.isNotEmpty() }
        turnEdits.clear()
        if (edits.size < 2) return null
        val byPath = LinkedHashMap<String, MutableList<FileDiff>>()
        for (edit in edits) for (diff in edit.diffs) byPath.getOrPut(diff.path) { ArrayList() }.add(diff)
        val files = byPath.map { (path, diffs) ->
            val op = when {
                diffs.last().op == "delete" -> "delete"
                diffs.first().op == "add" -> "add"
                else -> null
            }
            FileChange(path, diffs.sumOf { it.adds }, diffs.sumOf { it.dels }, op, diffs)
        }
        return ChangesItem("changes-$seq", files)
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
