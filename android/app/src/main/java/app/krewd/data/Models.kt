package app.krewd.data

import org.json.JSONArray
import org.json.JSONObject

data class ModeInfo(val id: String, val name: String, val description: String)

/** A file attached to a message, as stored on the server. */
data class Attachment(val name: String, val path: String, val size: Long, val mime: String) {
    val isImage: Boolean get() = isImageFile(mime, name)

    /** Which download this is on the phone: the same path with a new size is a new file. */
    val downloadKey: String get() = "$path|$size"

    companion object {
        fun list(a: JSONArray?): List<Attachment> = a.objects().map {
            Attachment(it.optString("name"), it.optString("path"), it.optLong("size"), it.optString("mime"))
        }
    }
}

/** A file picked on the phone for the next message: uploading, ready (has an upload id) or failed. */
data class PendingFile(
    val localId: Long,
    val name: String,
    val size: Long?,
    val uploadId: String? = null,
    val error: String? = null,
    val uri: String? = null,
    val mime: String? = null,
    /** This app's own copy of the file (see [app.krewd.data.OutboxStore]): uploads and retries read it, not [uri]. */
    val path: String? = null,
) {
    val uploading: Boolean get() = uploadId == null && error == null
    /** A file the message being edited already has: the server knows it by its path, which stands for its upload id. */
    val onServer: Boolean get() = uploadId?.startsWith("/") == true
    val isImage: Boolean get() = (uri != null || onServer) && isImageFile(mime, name)

    /** The picture to show (only when [isImage]): this app's copy, or the server's. */
    val image: ImageRef get() = uri?.let { ImageRef.Local(it, name, mime) }
        ?: ImageRef.Sent(Attachment(name, uploadId.orEmpty(), size ?: 0, mime.orEmpty()))
}

/**
 * A queued message being edited on this phone (docs/api.md, hold): its text, files, chats and notes are the draft
 * [editKey], next to the chat's own draft, which stays as it is. [tabs]: its browser tabs that stay.
 */
data class MessageEdit(val messageId: String, val tabs: List<BrowserTab> = emptyList()) {
    fun toJson(): JSONObject = JSONObject().put("id", messageId)
        .put("tabs", JSONArray(tabs.map { JSONObject().put("id", it.id).put("title", it.title).put("url", it.url) }))

    companion object {
        fun from(o: JSONObject) = MessageEdit(o.getString("id"),
            o.optJSONArray("tabs").objects().map { BrowserTab(it.optString("id"), it.optString("title"), it.optString("url")) })
    }
}

fun editKey(sessionId: String) = "edit:$sessionId"

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif")

/** Pictures the phone can decode: by MIME type, or by extension when the type is generic. */
fun isImageFile(mime: String?, name: String): Boolean =
    mime?.startsWith("image/") == true && mime != "image/svg+xml" ||
        (mime.isNullOrBlank() || mime == "application/octet-stream") && name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

/** A picture the app can show full screen: picked on this phone, sent with a message, or from a tool result. */
sealed class ImageRef {
    abstract val key: String
    abstract val name: String

    data class Local(val uri: String, override val name: String, val mime: String?) : ImageRef() {
        override val key get() = "local:$uri"
    }

    data class Sent(val file: Attachment) : ImageRef() {
        override val key get() = "sent:${file.path}"
        override val name get() = file.name
    }

    /** A Mermaid diagram the app drew (ui/Mermaid.kt), a PNG in its cache folder. */
    data class Diagram(val path: String) : ImageRef() {
        override val key get() = "diagram:$path"
        override val name get() = "diagram-" + path.substringAfterLast('/').take(12) + ".png"
    }

    /** A picture the agent handed back in its reply (a file in the server's shared folders, GET /api/files). */
    data class Handed(val file: Attachment) : ImageRef() {
        override val key get() = "handed:${file.downloadKey}"
        override val name get() = file.name
    }

    /** A small picture of a file in a shared folder, about [width] pixels wide (GET /api/files/thumb). */
    data class Small(val path: String, override val name: String, val version: String, val width: Int) : ImageRef() {
        override val key get() = "small:$path|$version|$width"
    }

    data class Tool(val file: String) : ImageRef() {
        override val key get() = "tool:$file"
        override val name get() = file
    }
}

fun humanSize(bytes: Long?): String = when {
    bytes == null -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
}

/** The agent's own name and version, from ACP agentInfo. */
data class AgentInfo(val name: String, val title: String?, val version: String?) {
    val label: String get() = listOfNotNull(title ?: name, version).joinToString(" ")

    companion object {
        fun from(o: JSONObject?): AgentInfo? = o?.let {
            AgentInfo(it.optString("name"), it.optStringOrNull("title"), it.optStringOrNull("version"))
        }
    }
}

data class ConfigChoice(val value: String, val name: String, val description: String?)

/** One agent setting (model, effort, mode, ...) exactly as the agent advertises it over ACP. */
data class ConfigOption(
    val id: String,
    val name: String,
    val description: String?,
    val category: String?,
    val current: String?,
    val choices: List<ConfigChoice>,
) {
    fun nameOf(value: String?): String? = choices.firstOrNull { it.value == value }?.name ?: value
    val currentName: String? get() = nameOf(current)
    val isMode: Boolean get() = category == "mode"

    companion object {
        fun list(a: JSONArray?): List<ConfigOption> = a.objects().map { o ->
            ConfigOption(
                id = o.optString("id"),
                name = o.optString("name", o.optString("id")),
                description = o.optStringOrNull("description"),
                category = o.optStringOrNull("category"),
                current = o.optStringOrNull("current"),
                choices = o.optJSONArray("options").objects().map {
                    ConfigChoice(it.optString("value"), it.optString("name", it.optString("value")), it.optStringOrNull("description"))
                },
            )
        }.filter { it.id.isNotEmpty() && it.choices.isNotEmpty() }

        /** Model first, then effort, then the rest in the agent's order. */
        fun ordered(options: List<ConfigOption>): List<ConfigOption> =
            options.sortedBy { when (it.category) { "model" -> 0; "thought_level" -> 1; "mode" -> 2; else -> 3 } }

        /** Short "Sonnet 5.5 · Low" line for lists. */
        fun summary(options: List<ConfigOption>): String = listOfNotNull(
            options.firstOrNull { it.category == "model" }?.currentName,
            options.firstOrNull { it.category == "thought_level" }?.currentName?.takeIf { it.lowercase() != "default" },
        ).joinToString(" · ")
    }
}

data class SessionInfo(
    val id: String,
    val engine: String,
    val title: String,
    val status: String,
    val mode: String?,
    val modes: List<ModeInfo>,
    val autoApprove: Boolean,
    val lastText: String,
    val pinned: Boolean,
    val archived: Boolean,
    val pendingApprovals: Int,
    val updatedAt: String,
    val contextUsed: Long?,
    val contextSize: Long?,
    val agent: AgentInfo?,
    val config: List<ConfigOption>,
    val modelUsed: String?,
    /** The browser tab the agent last used, seen from the browser side. */
    val browserTab: BrowserTab? = null,
    /** The tab to show over the chat as picture-in-picture, decided by the server (see [BrowserView]). */
    val browserView: BrowserView? = null,
    /** Set when this chat is a routine's own chat (every run of the routine comes here). */
    val routineId: String? = null,
    /** How Compact works here: "native" (the agent's own /compact) or "handover" (a fresh agent session). */
    val compact: String = "handover",
    /** The agent's own slash commands and skills, suggested in the composer. */
    val commands: List<AgentCommand> = emptyList(),
    /** Set on a side session: the chat it was started from. */
    val parentId: String? = null,
    val parentTitle: String? = null,
    /** A side session whose finished replies go back to its parent: a sub-agent. */
    val returns: Boolean = false,
    /** Chats that owe this one a reply (its sub-agents at work, chats it sent a message to). */
    val waitingOn: List<String> = emptyList(),
    /** A finished reply the owner has not seen yet (the dot on Home). */
    val unread: Boolean = false,
    /** When the chat began (ISO time); null from an older server. */
    val createdAt: String? = null,
    /** The card this is the chat of (the task board), or null. */
    val cardId: String? = null,
    /** The board manager's own chat: opened from the board, never listed. */
    val manager: Boolean = false,
    /** Its project ([Project]); one that is not in the list was deleted. */
    val projectId: String? = null,
    /** The chat of one run of a routine. */
    val runChat: Boolean = false,
    val hasOwnerAction: Boolean = false,
) {
    val isSide: Boolean get() = parentId != null

    /** "Sub-agent" or "Side" for a side session, null for an ordinary chat. */
    val sideLabel: String? get() = when {
        parentId == null -> null
        returns -> "Sub-agent"
        else -> "Side"
    }

    val contextPercent: Int? get() = if (contextUsed != null && contextSize != null && contextSize > 0) (contextUsed * 100 / contextSize).toInt() else null

    val isBusy: Boolean get() = status == "running" || status == "waiting"

    companion object {
        fun from(o: JSONObject): SessionInfo {
            val modes = o.optJSONObject("modes")?.optJSONArray("availableModes")
            val usage = o.optJSONObject("usage")
            return SessionInfo(
                id = o.getString("id"),
                engine = o.optString("engine"),
                title = o.optString("title").ifBlank { "New task" },
                status = o.optString("status", "idle"),
                mode = o.optStringOrNull("mode"),
                modes = modes.objects().map {
                    ModeInfo(it.optString("id"), it.optString("name", it.optString("id")), it.optString("description"))
                },
                autoApprove = o.optBoolean("auto_approve"),
                lastText = o.optString("last_text"),
                pinned = o.optBoolean("pinned"),
                archived = o.optBoolean("archived"),
                pendingApprovals = o.optInt("pending_approvals"),
                updatedAt = o.optString("updated_at"),
                contextUsed = usage?.optLongOrNull("used"),
                contextSize = usage?.optLongOrNull("size"),
                agent = AgentInfo.from(o.optJSONObject("agent")),
                config = ConfigOption.list(o.optJSONArray("config_options")),
                modelUsed = o.optStringOrNull("model_used"),
                browserTab = o.optJSONObject("browser_tab")?.let {
                    BrowserTab(it.optString("id"), it.optString("title"), it.optString("url"))
                },
                browserView = o.optJSONObject("browser_view")?.let {
                    BrowserView(it.optString("tab"), it.optString("url"), it.optBoolean("live"), it.optString("key"))
                }?.takeIf { it.tab.isNotEmpty() },
                routineId = o.optStringOrNull("routine_id"),
                compact = o.optString("compact", "handover"),
                commands = AgentCommand.list(o.optJSONArray("commands")),
                projectId = o.optStringOrNull("project_id"),
                runChat = o.optBoolean("run_chat"),
                parentId = o.optStringOrNull("parent_id"),
                parentTitle = o.optStringOrNull("parent_title"),
                returns = o.optBoolean("returns"),
                waitingOn = o.optJSONArray("waiting_on").strings(),
                hasOwnerAction = (o.optJSONArray("actions")?.length() ?: 0) > 0,
                unread = o.optBoolean("unread"),
                createdAt = o.optStringOrNull("created_at"),
                cardId = o.optStringOrNull("card_id"),
                manager = o.optBoolean("manager"),
            )
        }
    }
}

/** A Krewd chat attached to a message with @: its id, its title then, and how it relates to the chat it went to. */
data class ChatRef(val id: String, val title: String, val relation: String? = null) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).apply { relation?.let { put("relation", it) } }

    companion object {
        fun list(a: JSONArray?): List<ChatRef> = a.objects().mapNotNull {
            val id = it.optString("id")
            if (id.isBlank()) null else ChatRef(id, it.optString("title").ifBlank { "Chat" }, it.optStringOrNull("relation"))
        }
    }
}

/**
 * A margin note: the owner's reply to one part of an agent's message. [quote] is that part as text, [ref] where
 * it is in the chat ([ReplyNote.ref]: the timeline key of the reply, then `#` and the block, as in `text-m1#b3`).
 */
data class ReplyNote(
    val quote: String,
    val note: String = "",
    val ref: String? = null,
    /** Goes up when the app itself changes [note] (a file put in, a message taken back): its field then shows the new
     *  text with the caret at [caret]. Not kept or sent. */
    val rev: Int = 0,
    val caret: Int = 0,
) {
    /** Which note this is: one part is noted once, so it stays the same as other notes come and go. */
    val key: String get() = "${ref.orEmpty()}\n$quote"

    fun toJson(): JSONObject = JSONObject().put("quote", quote).put("note", note).apply { ref?.let { put("ref", it) } }

    /** The reply's timeline key, without the block. */
    val itemKey: String? get() = ref?.substringBefore('#')

    companion object {
        fun list(a: JSONArray?): List<ReplyNote> = a.objects().mapNotNull {
            val quote = it.optString("quote")
            if (quote.isBlank()) null else ReplyNote(quote, it.optString("note"), it.optStringOrNull("ref"))
        }
    }
}

/**
 * What an agent drafted and only the owner starts: a new side session or sub-agent ([kind] "new"), or a message to
 * another chat ("prompt"). [status]: pending, sent, dismissed, void (its target chat was deleted).
 */
data class Proposal(
    val id: String,
    val sessionId: String,
    val sessionTitle: String?,
    val kind: String,
    val targetId: String?,
    val targetTitle: String?,
    val title: String,
    val text: String,
    val engine: String?,
    val returns: Boolean,
    val status: String,
    val resultId: String?,
    val createdAt: String,
) {
    val pending: Boolean get() = status == "pending"
    val isPrompt: Boolean get() = kind == "prompt"

    /** "a sub-agent", "a side session" or "a message to <chat>". */
    val what: String get() = when {
        isPrompt -> "a message to ${targetTitle ?: "another chat"}"
        returns -> "a sub-agent"
        else -> "a side session"
    }

    companion object {
        fun from(o: JSONObject) = Proposal(
            id = o.optString("id"),
            sessionId = o.optString("session_id"),
            sessionTitle = o.optStringOrNull("session_title"),
            kind = o.optString("kind", "new"),
            targetId = o.optStringOrNull("target_id"),
            targetTitle = o.optStringOrNull("target_title"),
            title = o.optString("title"),
            text = o.optString("text"),
            engine = o.optStringOrNull("engine"),
            returns = o.optBoolean("returns"),
            status = o.optString("status", "pending"),
            resultId = o.optStringOrNull("result_id"),
            createdAt = o.optString("created_at"),
        )
    }
}

/**
 * When a routine runs: a named cron trigger ("check-in", 5-field cron), or a follow-up ("once") that a run
 * asked for as the next attempt of its [parent] trigger.
 */
data class RoutineTrigger(
    val id: String,
    val name: String,
    val kind: String,
    val schedule: String?,
    val scheduleText: String?,
    val enabled: Boolean,
    val maxAttempts: Int,
    val nextRunAt: String?,
    val attempt: Int?,
    val reason: String?,
    val parent: String?,
    /** How many of its next firings are skipped (recorded as skipped runs, not run). */
    val skipRuns: Int = 0,
) {
    val isFollowUp: Boolean get() = kind == "once"

    companion object {
        fun from(o: JSONObject) = RoutineTrigger(
            id = o.optString("id"),
            name = o.optString("name"),
            kind = o.optString("kind", "cron"),
            schedule = o.optStringOrNull("schedule"),
            scheduleText = o.optStringOrNull("schedule_text"),
            enabled = o.optBoolean("enabled", true),
            maxAttempts = o.optInt("max_attempts", 1),
            nextRunAt = o.optStringOrNull("next_run_at"),
            attempt = if (o.isNull("attempt")) null else o.optInt("attempt"),
            reason = o.optStringOrNull("reason"),
            parent = o.optStringOrNull("parent"),
            skipRuns = o.optInt("skip_runs", 0),
        )
    }
}

/** One run of a routine: it went into its own chat as the message at [seq] (null once that chat is deleted). */
data class RoutineRun(
    val id: String,
    val sessionId: String?,
    val seq: Long?,
    val trigger: String,
    /** The triggers that fired for this run ("check-out"); "main" for a routine with one schedule. */
    val triggers: List<String> = emptyList(),
    val attempt: Int = 1,
    val maxAttempts: Int = 1,
    val version: Int,
    val status: String,
    val summary: String?,
    /** Why it failed or what it waits for, as the run reported it (status failed or waiting). */
    val resultReason: String? = null,
    val scheduledFor: String?,
    val startedAt: String?,
    val finishedAt: String?,
    val createdAt: String,
) {
    val active: Boolean get() = status == "queued" || status == "running"

    companion object {
        fun from(o: JSONObject) = RoutineRun(
            id = o.getString("id"),
            sessionId = o.optStringOrNull("session_id"),
            seq = o.optLongOrNull("seq"),
            trigger = o.optString("trigger"),
            triggers = o.optJSONArray("triggers")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            attempt = o.optInt("attempt", 1),
            maxAttempts = o.optInt("max_attempts", 1),
            version = o.optInt("version"),
            status = o.optString("status"),
            summary = o.optStringOrNull("summary"),
            resultReason = o.optStringOrNull("result_reason"),
            scheduledFor = o.optStringOrNull("scheduled_for"),
            startedAt = o.optStringOrNull("started_at"),
            finishedAt = o.optStringOrNull("finished_at"),
            createdAt = o.optString("created_at"),
        )
    }
}

/** A coming firing of a routine; [skipped] ones will be recorded as skipped instead of run. */
data class UpcomingRun(val at: String, val trigger: String, val skipped: Boolean, val attempt: Int?)

/** Instructions Krewd runs on a schedule, every run in its own chat. */
data class Routine(
    val id: String,
    val title: String,
    val instructions: String,
    val schedule: String,
    val scheduleText: String,
    val timezone: String,
    val sessionId: String?,
    val engine: String,
    val autoApprove: Boolean,
    val enabled: Boolean,
    val version: Int,
    val nextRunAt: String?,
    val nextRuns: List<String>,
    val createdBy: String,
    val lastRun: RoutineRun?,
    val sessionStatus: String?,
    /** Only filled when one routine is loaded with its history. */
    val runs: List<RoutineRun>? = null,
    val triggers: List<RoutineTrigger> = emptyList(),
    /** What the routine's agent learned and keeps between runs. */
    val notes: String = "",
    /** The routine's picks for its agent (model, effort, permission mode...), by ACP config option id. */
    val config: Map<String, String> = emptyMap(),
    /** The next firing that really runs (skipped ones left out). */
    val nextLiveAt: String? = null,
    val upcoming: List<UpcomingRun> = emptyList(),
    /** The owner's rule: a failed run rings a Critical alarm (a time-bound job such as a check-in). */
    val alarmOnFail: Boolean = false,
) {
    val skipping: Boolean get() = triggers.any { !it.isFollowUp && it.skipRuns > 0 }
    val cronTriggers: List<RoutineTrigger> get() = triggers.filterNot { it.isFollowUp }
    val followUps: List<RoutineTrigger> get() = triggers.filter { it.isFollowUp }

    companion object {
        fun from(o: JSONObject) = Routine(
            id = o.getString("id"),
            title = o.optString("title"),
            instructions = o.optString("instructions"),
            schedule = o.optString("schedule"),
            scheduleText = o.optString("schedule_text", o.optString("schedule")),
            timezone = o.optString("timezone"),
            sessionId = o.optStringOrNull("session_id"),
            engine = o.optString("engine"),
            autoApprove = o.optBoolean("auto_approve"),
            enabled = o.optBoolean("enabled", true),
            version = o.optInt("version", 1),
            nextRunAt = o.optStringOrNull("next_run_at"),
            nextRuns = o.optJSONArray("next_runs")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            createdBy = o.optString("created_by", "owner"),
            lastRun = o.optJSONObject("last_run")?.let(RoutineRun::from),
            sessionStatus = o.optStringOrNull("session_status"),
            runs = if (o.has("runs")) o.optJSONArray("runs").objects().map(RoutineRun::from) else null,
            triggers = o.optJSONArray("triggers").objects().map(RoutineTrigger::from),
            notes = o.optString("notes"),
            config = o.optJSONObject("config")?.let { c -> c.keys().asSequence().associateWith { c.optString(it) } } ?: emptyMap(),
            nextLiveAt = o.optStringOrNull("next_live_at") ?: o.optStringOrNull("next_run_at"),
            upcoming = o.optJSONArray("upcoming").objects().map { u ->
                UpcomingRun(u.optString("at"), u.optString("trigger"), u.optBoolean("skipped"), if (u.isNull("attempt")) null else u.optInt("attempt"))
            },
            alarmOnFail = o.optBoolean("alarm_on_fail"),
        )
    }
}

/** What a schedule means, checked by the server: its reading in words and next times, or the error. */
data class SchedulePreview(val text: String?, val nextRuns: List<String>, val error: String?)

data class ApprovalOption(val id: String, val name: String, val kind: String) {
    val allows: Boolean get() = kind.startsWith("allow")
}

data class Approval(
    val id: String,
    val sessionId: String,
    val title: String,
    val kind: String?,
    val input: String?,
    val options: List<ApprovalOption>,
    val status: String,
    val decidedBy: String?,
    /** What the edit it asks about would change (docs/api.md, Tool calls). */
    val diffs: List<FileDiff> = emptyList(),
    /** The tool call it asks about, as the timeline's row key ("tool-<id>"), when the agent named one. */
    val toolKey: String? = null,
) {
    val pending: Boolean get() = status == "pending"

    companion object {
        fun from(o: JSONObject): Approval {
            val tool = o.optJSONObject("tool") ?: JSONObject()
            return Approval(
                id = o.getString("id"),
                sessionId = o.getString("session_id"),
                title = tool.optString("title", "Tool"),
                kind = tool.optStringOrNull("kind"),
                input = tool.optStringOrNull("input"),
                options = o.optJSONArray("options").objects().map {
                    ApprovalOption(it.optString("optionId"), it.optString("name"), it.optString("kind"))
                },
                status = o.optString("status"),
                decidedBy = o.optStringOrNull("decided_by"),
                diffs = FileDiff.list(tool.optJSONArray("diffs")),
                toolKey = tool.optStringOrNull("tool_call_id")?.let { "tool-$it" },
            )
        }
    }
}

/** [at]: when the server stored it (`created_at`, ISO). */
data class Event(val seq: Long, val sessionId: String, val kind: String, val payload: JSONObject, val at: String? = null) {
    companion object {
        fun from(o: JSONObject) = Event(
            seq = o.getLong("seq"),
            sessionId = o.getString("session_id"),
            kind = o.getString("kind"),
            payload = o.optJSONObject("payload") ?: JSONObject(),
            at = o.optStringOrNull("created_at"),
        )
    }
}

data class EngineInfo(
    val id: String,
    val name: String,
    val isDefault: Boolean,
    val agent: AgentInfo? = null,
    val config: List<ConfigOption> = emptyList(),
    /** The agent takes messages into a running turn (ACP `_session/steering`). */
    val steering: Boolean = false,
    /** Why the agent cannot run as set up now (its profile has no key, its sign-in account is not signed in). */
    val problem: String? = null,
    /** What the agent last listed as its slash commands and skills, for a new task before its chat exists. */
    val commands: List<AgentCommand> = emptyList(),
)

/**
 * One of an agent's own slash commands or skills (ACP `available_commands_update`). Codex names its skills `$name`;
 * everything else is typed as `/name`. A pick is sent as plain text and the agent runs it.
 */
data class AgentCommand(val name: String, val description: String, val hint: String?) {
    val label: String get() = if (name.startsWith("$")) name else "/$name"

    companion object {
        fun list(a: JSONArray?): List<AgentCommand> = a.objects().mapNotNull {
            val name = it.optString("name")
            if (name.isBlank()) null else AgentCommand(name, it.optString("description"), it.optStringOrNull("hint"))
        }
    }
}

/** A gateway profile managed from Settings. The key itself never comes back from the server. */
data class ProfileInfo(
    val id: String,
    val name: String,
    val openai: String?,
    val anthropic: String?,
    val keySet: Boolean,
    val keyHint: String?,
    /** The agents running on it. */
    val agents: List<String>,
) {
    companion object {
        fun from(o: JSONObject) = ProfileInfo(
            id = o.optString("id"),
            name = o.optString("name"),
            openai = o.optStringOrNull("openai"),
            anthropic = o.optStringOrNull("anthropic"),
            keySet = o.optBoolean("key_set"),
            keyHint = o.optStringOrNull("key_hint"),
            agents = o.optJSONArray("agents").strings(),
        )
    }
}

/** A ready-made gateway: only its key is asked for. */
data class ProfilePreset(val id: String, val name: String, val openai: String?, val anthropic: String?) {
    companion object {
        fun from(o: JSONObject) = ProfilePreset(o.optString("id"), o.optString("name"), o.optStringOrNull("openai"), o.optStringOrNull("anthropic"))
    }
}

data class ProfilesState(val profiles: List<ProfileInfo> = emptyList(), val presets: List<ProfilePreset> = emptyList(), val managed: Boolean = false)

/** A sign-in in progress: the page to open, and a code to type there (Codex) or a code to paste back (Claude Code). */
data class LoginFlow(val state: String, val url: String?, val code: String?, val paste: Boolean, val error: String?, val expiresIn: Int, val account: String? = null) {
    val active: Boolean get() = state == "starting" || state == "waiting" || state == "finishing"

    companion object {
        fun from(o: JSONObject?) = o?.let {
            LoginFlow(it.optString("state"), it.optStringOrNull("url"), it.optStringOrNull("code"), it.optBoolean("paste"), it.optStringOrNull("error"), it.optInt("expires_in"), it.optStringOrNull("account"))
        }
    }
}

/**
 * How much context an agent's chats use before it compacts them (null for agents without such a limit). [overridden]:
 * Claude's own settings file sets it, which wins, to [override] (null: to nothing it can use). [waiting]: a turn still
 * runs on the old limit.
 */
data class ContextLimit(val value: Int, val default: Int, val min: Int, val max: Int, val overridden: Boolean, val override: Int?, val waiting: Boolean) {
    companion object {
        fun from(o: JSONObject): ContextLimit {
            val override = o.optJSONObject("override")
            return ContextLimit(
                o.optInt("value"), o.optInt("default"), o.optInt("min"), o.optInt("max"),
                overridden = override != null, override = override?.optLongOrNull("value")?.toInt(), waiting = o.optBoolean("waiting"),
            )
        }
    }
}

/** Tokens in short: 400000 is "400k", 1000000 is "1M". */
fun tokensShort(n: Int): String = if (n >= 1_000_000) "${(n / 10_000 / 100.0).toString().removeSuffix(".0")}M" else "${(n + 500) / 1000}k"

/** The context card's line: what is used, the window, and what is left of it. */
fun contextLine(used: Long, size: Long): String = "%,d of %,d tokens · %,d left".format(java.util.Locale.US, used, size, (size - used).coerceAtLeast(0))

/**
 * An agent's sign-in account, and the profile it runs on (null: its sign-in account). [accounts]: all its sign-ins, for
 * an agent that can have several (Codex); empty for the others and from a server before 0.75.
 */
data class AgentLogin(
    val engine: String,
    val name: String,
    val loggedIn: Boolean?,
    val account: String?,
    val error: String?,
    val profile: String?,
    val profileChoices: List<String>,
    val flow: LoginFlow?,
    val contextLimit: ContextLimit? = null,
    val accounts: List<AgentAccount> = emptyList(),
    /** The server is asking about a sign-in right now: read again in a moment. */
    val checking: Boolean = false,
    /** A turn still runs on the account or profile the agent had before. */
    val waiting: Boolean = false,
) {
    companion object {
        fun from(o: JSONObject) = AgentLogin(
            engine = o.optString("engine"),
            name = o.optString("name"),
            loggedIn = if (o.isNull("logged_in") || !o.has("logged_in")) null else o.optBoolean("logged_in"),
            account = o.optStringOrNull("account"),
            error = o.optStringOrNull("error"),
            profile = o.optStringOrNull("profile"),
            profileChoices = o.optJSONArray("profile_choices").strings(),
            flow = LoginFlow.from(o.optJSONObject("flow")),
            contextLimit = o.optJSONObject("context_limit")?.let(ContextLimit::from),
            accounts = o.optJSONArray("accounts").objects().map(AgentAccount::from),
            checking = o.optBoolean("checking"),
            waiting = o.optBoolean("waiting"),
        )
    }
}

data class ServerState(val lastSeq: Long, val engines: List<EngineInfo>, val workdir: String)

/** GET /api/snapshot: everything the app loads on connect, and [raw], the answer as it came (kept on the phone). */
data class Snapshot(
    val raw: JSONObject,
    val state: ServerState,
    val version: String,
    val sessions: List<SessionInfo>,
    val approvals: List<Approval>,
    val secrets: List<SecretAsk>,
    val asks: List<AgentAsk>,
    val proposals: List<Proposal>,
    val routines: List<Routine>,
    val reminders: List<Reminder>,
    val waits: List<Wait>,
    val needs: List<NeedItem>,
    /** The task board and its cards; null from a server without one. */
    val board: Board?,
    val cards: List<BoardCard>,
    /** Every project, the one used last first; null from a server without them. */
    val projects: List<Project>?,
    val prefs: JSONObject,
)

fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotEmpty() } }

fun JSONObject.optStringOrNull(name: String): String? =
    if (isNull(name) || !has(name)) null else optString(name).takeIf { it.isNotEmpty() }

fun JSONObject.optLongOrNull(name: String): Long? = if (isNull(name) || !has(name)) null else optLong(name)

/** A sign-in request from an agent: the owner fills it on the phone; the agent never sees the values. */
data class SecretAsk(
    val id: String,
    val sessionId: String,
    val site: String,
    /** The page's origin ("https://www.example.com"), which the sheet hands to password managers. */
    val origin: String,
    val reason: String,
    val fields: List<SecretField>,
    val status: String,
    val error: String?,
    /** `krewd secret run`: the command the values go to (no page). */
    val command: String? = null,
    /** `krewd sudo`: an admin command Krewd runs with sudo once approved; [command] is exactly what runs. */
    val sudo: Boolean = false,
    /** What the owner should read twice before approving an admin command (never a block). */
    val warnings: List<String> = emptyList(),
    /** The folder an admin command runs in. */
    val cwd: String? = null,
) {
    val pending: Boolean get() = status == "pending"

    companion object {
        fun from(o: JSONObject) = SecretAsk(
            id = o.optString("id"),
            sessionId = o.optString("session_id"),
            site = o.optString("site"),
            origin = o.optString("origin"),
            reason = o.optString("reason"),
            fields = o.optJSONArray("fields").objects().map { SecretField(it.optString("name"), it.optString("label"), it.optString("kind")) },
            status = o.optString("status"),
            error = o.optStringOrNull("error"),
            command = o.optStringOrNull("command"),
            sudo = o.optBoolean("sudo"),
            warnings = o.optJSONArray("warnings")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            cwd = o.optStringOrNull("cwd"),
        )
    }
}

/** A question from an agent (`krewd ask`): a normal answer, which goes back to the agent and stays in the chat. */
data class AgentAsk(
    val id: String,
    val sessionId: String,
    val question: String,
    val placeholder: String,
    val multiline: Boolean,
    val status: String,
    val answer: String?,
    /** "text" (a typed answer) or "location" (`krewd location`: this phone's current position, shared with Share). */
    val kind: String = "text",
    val location: SharedLocation? = null,
    /** A phone question (`krewd phone start`): the phones whose Krewd phone control is on now. */
    val phones: List<PhoneChoice> = emptyList(),
    /** A phone question that was answered: the phone the owner allowed. */
    val phone: String? = null,
) {
    val pending: Boolean get() = status == "pending"
    val wantsLocation: Boolean get() = kind == "location"
    val wantsPhone: Boolean get() = kind == "phone"

    companion object {
        fun from(o: JSONObject) = AgentAsk(
            id = o.optString("id"),
            sessionId = o.optString("session_id"),
            question = o.optString("question"),
            placeholder = o.optString("placeholder"),
            multiline = o.optBoolean("multiline"),
            status = o.optString("status"),
            answer = o.optStringOrNull("answer"),
            kind = o.optStringOrNull("kind") ?: "text",
            location = o.optJSONObject("location")?.let(SharedLocation::from),
            phones = o.optJSONArray("phones").objects().map(PhoneChoice::from),
            phone = o.optStringOrNull("phone"),
        )
    }
}

/** A phone an agent could use (its Krewd phone control is on): [busy] is the chat using it now, if any. */
data class PhoneChoice(val id: String, val name: String, val busy: String?) {
    companion object {
        fun from(o: JSONObject) = PhoneChoice(o.optString("id"), o.optString("name"), o.optStringOrNull("busy"))
    }
}

/** A position the owner shared for a location question: what the agent was given. */
data class SharedLocation(
    val latitude: Double,
    val longitude: Double,
    val accuracy: Double? = null,
    /** When the phone took it, Unix seconds. */
    val time: Double? = null,
    val address: String? = null,
    /** Shared by the phone itself (Settings > Share location without asking), not by a tap on Share. */
    val auto: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("latitude", latitude).put("longitude", longitude).put("source", "phone").apply {
        if (auto) put("auto", true)
        accuracy?.let { put("accuracy", it) }
        time?.let { put("time", it) }
        address?.let { put("address", it) }
    }

    val coordinates: String get() = String.format(java.util.Locale.US, "%.5f, %.5f", latitude, longitude)
    val mapUrl: String get() = String.format(java.util.Locale.US, "https://www.google.com/maps/search/?api=1&query=%.6f,%.6f", latitude, longitude)

    companion object {
        fun from(o: JSONObject) = SharedLocation(
            latitude = o.optDouble("latitude"),
            longitude = o.optDouble("longitude"),
            accuracy = if (o.has("accuracy") && !o.isNull("accuracy")) o.optDouble("accuracy") else null,
            time = if (o.has("time") && !o.isNull("time")) o.optDouble("time") else null,
            address = o.optStringOrNull("address"),
            auto = o.optBoolean("auto"),
        )
    }
}

data class SecretField(val name: String, val label: String, val kind: String)

/** One of the owner's phones (Settings > Security). */
data class Device(val id: String, val name: String, val createdAt: String, val lastSeen: String?, val current: Boolean, val key: String? = null) {
    companion object {
        fun from(o: JSONObject) = Device(o.optString("id"), o.optString("name"), o.optString("created_at"),
            o.optStringOrNull("last_seen"), o.optBoolean("current"), o.optStringOrNull("key"))
    }
}

/** An owner passkey: on a security key or kept by the phone's password manager. */
data class OwnerKey(val id: String, val name: String, val credentialId: String?, val transports: List<String> = emptyList()) {
    /** A passkey that lives on a security key (YubiKey: reached over USB or NFC), not in a password manager. */
    val onSecurityKey: Boolean get() = transports.any { it == "usb" || it == "nfc" } && "internal" !in transports

    /** What kind of key this is, for the owner. */
    val label: String get() = if (onSecurityKey) "Passkey on a security key" else "Phone passkey"

    companion object {
        fun from(o: JSONObject) = OwnerKey(o.optString("id"), o.optString("name"), o.optStringOrNull("credential_id"),
            o.optJSONArray("transports")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty())
    }
}

/** Where a file the agent handed back stands on this phone. */
sealed interface FileLoad {
    /** Downloading: [progress] of it has arrived, 0 to 1. */
    data class Running(val progress: Float) : FileLoad

    /** Paused by the owner at [progress] (0 to 1); resumes where it stopped. */
    data class Paused(val progress: Float) : FileLoad

    /** Saved in Downloads/Krewd. */
    data object Done : FileLoad

    /** The download broke off; tapping again resumes it from where it stopped. */
    data object Failed : FileLoad
}

/** Alert levels, lowest first (server alerts.py): info is a card only; action a notification; urgent repeats; critical rings. */
object AlertLevel {
    const val INFO = "info"
    const val ACTION = "action"
    const val URGENT = "urgent"
    const val CRITICAL = "critical"
    fun rank(level: String?): Int = listOf(INFO, ACTION, URGENT, CRITICAL).indexOf(level).coerceAtLeast(0)
}

/** What a push was about (GET /api/alerts/{id}); [open] is false once nothing is asked any more (decided, done). */
data class AlertInfo(
    val id: String,
    val kind: String,
    val level: String,
    val title: String,
    val body: String,
    val sessionId: String?,
    val needsId: String?,
    val open: Boolean,
    /** What else it is about: for an alert about the board, the card it opens (null: the board). */
    val refId: String? = null,
) {
    /** About the task board itself (its manager), not about one chat. */
    val onBoard: Boolean get() = kind == "board" || quiet
    /** Only says that something the owner started is over: no sound. */
    val quiet: Boolean get() = kind == "board_done"

    companion object {
        fun from(o: JSONObject) = AlertInfo(
            id = o.optString("id"),
            kind = o.optString("kind"),
            level = o.optString("level", AlertLevel.ACTION),
            title = o.optString("title", "Krewd"),
            body = o.optString("body"),
            sessionId = o.optStringOrNull("session_id"),
            needsId = o.optStringOrNull("needs_id"),
            open = if (o.has("open")) o.optBoolean("open") else o.isNull("acked_at"),
            refId = o.optStringOrNull("ref_id"),
        )
    }
}

/** A Needs you card (server alerts.py): something to do or decide, with an optional due time. */
data class NeedItem(
    val id: String,
    val key: String,
    val title: String,
    val source: String,
    val link: String?,
    val dueAt: java.time.Instant?,
    val level: String,
    val status: String,
    val snoozedUntil: java.time.Instant?,
    val sessionId: String?,
    val createdBy: String,
    val createdAt: java.time.Instant?,
    /** The start of the event the owner put in their phone's calendar for it; null when it is not in one. */
    val calendarAt: java.time.Instant? = null,
) {
    val open: Boolean get() = status == "open"

    fun snoozed(now: java.time.Instant): Boolean = snoozedUntil?.isAfter(now) == true

    companion object {
        private fun time(o: JSONObject, key: String): java.time.Instant? =
            o.optStringOrNull(key)?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }

        fun from(o: JSONObject) = NeedItem(
            id = o.optString("id"),
            key = o.optString("key"),
            title = o.optString("title"),
            source = o.optString("source"),
            link = o.optStringOrNull("link"),
            dueAt = time(o, "due_at"),
            level = o.optString("level", AlertLevel.ACTION),
            status = o.optString("status", "open"),
            snoozedUntil = time(o, "snoozed_until"),
            sessionId = o.optStringOrNull("session_id"),
            createdBy = o.optString("created_by", "agent"),
            createdAt = time(o, "created_at"),
            calendarAt = time(o, "calendar_at"),
        )

        /**
         * Home's order: what is due within a day first (soonest first), then by level (highest first), then newest.
         * Snoozed cards go last.
         */
        fun sorted(items: List<NeedItem>, now: java.time.Instant): List<NeedItem> {
            val day = now.plusSeconds(24 * 3600)
            return items.sortedWith(
                compareBy<NeedItem> { it.snoozed(now) }
                    .thenBy { if (it.dueAt != null && it.dueAt.isBefore(day)) 0 else 1 }
                    .thenBy { if (it.dueAt != null && it.dueAt.isBefore(day)) it.dueAt else java.time.Instant.MAX }
                    .thenByDescending { AlertLevel.rank(it.level) }
                    .thenByDescending { it.createdAt ?: java.time.Instant.EPOCH },
            )
        }
    }
}

/** Push on this phone and on the server (GET /api/push and the token registration). */
data class PushState(
    val built: Boolean = false,
    val provider: String = "",
    val serverKey: Boolean? = null,
    val project: String? = null,
    val registered: Boolean = false,
    val error: String? = null,
) {
    /** Krewd can wake this phone: alerts come by push, not over the app's live connection. */
    val active: Boolean get() = built && registered && serverKey == true
}

/**
 * A one-time reminder (server reminders.py): Krewd notifies with its [text] at [dueAt] and, with [agent], an agent
 * follows up in its own chat ([sessionId]); [agentStatus] is queued, running, done, error, cancelled or expired.
 */
data class Reminder(
    val id: String,
    val text: String,
    val dueAt: String,
    val timezone: String,
    val agent: Boolean,
    val instructions: String,
    val chats: List<ChatChip>,
    val engine: String,
    val status: String,
    val firedAt: String?,
    val late: Boolean,
    val agentStatus: String?,
    val sessionId: String?,
    val summary: String?,
) {
    val pending: Boolean get() = status == "pending"
    val agentBusy: Boolean get() = agentStatus == "queued" || agentStatus == "running"

    /** An attached chat: its id and title. */
    data class ChatChip(val id: String, val title: String)

    companion object {
        fun from(o: JSONObject) = Reminder(
            id = o.getString("id"),
            text = o.optString("text"),
            dueAt = o.optString("due_at"),
            timezone = o.optString("timezone"),
            agent = o.optBoolean("agent", true),
            instructions = o.optString("instructions"),
            chats = o.optJSONArray("chats")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { ChatChip(it.optString("id"), it.optString("title", "Untitled")) } }
            }.orEmpty(),
            engine = o.optString("engine"),
            status = o.optString("status", "pending"),
            firedAt = o.optStringOrNull("fired_at"),
            late = o.optBoolean("late"),
            agentStatus = o.optStringOrNull("agent_status"),
            sessionId = o.optStringOrNull("session_id"),
            summary = o.optStringOrNull("summary"),
        )

        /** Pending ones by their time, then fired ones, newest first (the server's order). */
        fun sorted(list: List<Reminder>): List<Reminder> =
            list.filter { it.pending }.sortedBy { it.dueAt } + list.filterNot { it.pending }.sortedByDescending { it.firedAt ?: "" }
    }
}
