package app.krewd.data

import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.max
import kotlin.math.roundToInt

/** Where a card stands. [title] is what the board calls it. In the order of the stage chips and the computer's columns. */
enum class Stage(val id: String, val title: String) {
    Backlog("backlog", "Backlog"), Assigned("assigned", "Assigned"), Progress("progress", "In progress"),
    Paused("paused", "Paused"), Review("review", "Review"), Done("done", "Done");

    companion object {
        /** The phone's one list: what waits for the owner first, then what works, then what comes next. */
        val LIST = listOf(Review, Progress, Assigned, Paused, Backlog, Done)
        fun of(id: String?): Stage = entries.firstOrNull { it.id == id } ?: Backlog
    }
}

/** A line of the talk on a card between the owner, the manager and Krewd itself. */
data class CardNote(val by: String, val text: String, val at: String)

/** A card of the task board (server board.py). [state] only while in progress: starting, running, background, needs, stopping. */
data class BoardCard(
    val id: String,
    val title: String,
    val idea: String,
    val files: List<Attachment>,
    val prompt: String?,
    /** none, own (the idea is the prompt), check (the manager wrote one, waiting for the owner's OK) or ok. */
    val promptState: String,
    val guessed: String,
    val project: String?,
    val stage: Stage,
    val state: String?,
    val line: String,
    val position: Double,
    val byOwner: Boolean,
    val urgent: Boolean,
    val needRam: Long?,
    val needVram: Long?,
    val minutes: Int?,
    /** Null: nobody planned it yet. */
    val heavy: Boolean?,
    val planned: Boolean,
    val thread: List<CardNote>,
    /** The manager asked the owner something. */
    val asks: Boolean,
    val progress: Int?,
    val sessionId: String?,
    val engine: String?,
    /** Changes of the owner's that wait for the running heavy card. */
    val parked: Boolean,
    val runningAt: String?,
    val stageAt: String,
    val updatedAt: String = "",
    /** The chat whose agent added it, while that chat is there. */
    val fromChat: CardRef? = null,
    val createdAt: String = "",
    val blockKind: String? = null,
    val blockText: String? = null,
    val blockId: String? = null,
    val serverReady: Boolean? = null,
) {
    val action get() = when (blockKind) {
        "question" -> "Answer"
        "approval" -> "Review"
        "secret", "location", "phone" -> "Open request"
        "failure", "interrupted" -> "Recovery"
        else -> "Open chat"
    }
    val needsYou: Boolean get() = state == "needs"
    val toCheck: Boolean get() = promptState == "check"
    /** The server starts it by itself once it is its turn. */
    val ready: Boolean get() = serverReady ?: (planned && !toCheck && !asks)

    /** "Heavy · GPU + RAM", "Light", or null while it is not planned. */
    val weight: String? get() = when (heavy) {
        null -> null
        false -> "Light"
        true -> listOfNotNull("GPU".takeIf { (needVram ?: 0) >= HEAVY_VRAM }, "RAM".takeIf { (needRam ?: 0) >= HEAVY_RAM })
            .joinToString(" + ").let { if (it.isEmpty()) "Heavy" else "Heavy · $it" }
    }

    companion object {
        // As in the server's board.py.
        private const val HEAVY_RAM = 3L shl 30
        private const val HEAVY_VRAM = 3L shl 29

        fun from(o: JSONObject) = BoardCard(
            id = o.getString("id"),
            title = o.optString("title"),
            idea = o.optString("idea"),
            files = Attachment.list(o.optJSONArray("files")),
            prompt = o.optStringOrNull("prompt"),
            promptState = o.optString("prompt_state", "none"),
            guessed = o.optStringOrNull("guessed").orEmpty(),
            project = o.optStringOrNull("project"),
            stage = Stage.of(o.optString("stage")),
            blockKind = o.optJSONObject("blocker")?.optStringOrNull("kind"),
            blockText = o.optJSONObject("blocker")?.optStringOrNull("text"),
            blockId = o.optJSONObject("blocker")?.optStringOrNull("id"),
            serverReady = if (o.has("ready")) o.optBoolean("ready") else null,
            state = o.optStringOrNull("state"),
            line = o.optStringOrNull("line").orEmpty(),
            position = o.optDouble("position", 0.0),
            byOwner = o.optBoolean("by_owner"),
            urgent = o.optBoolean("urgent"),
            needRam = o.optLongOrNull("need_ram"),
            needVram = o.optLongOrNull("need_vram"),
            minutes = o.optLongOrNull("minutes")?.toInt(),
            heavy = if (o.isNull("heavy")) null else o.optBoolean("heavy"),
            planned = o.optStringOrNull("planned_at") != null,
            thread = o.optJSONArray("thread").objects().map { CardNote(it.optString("by"), it.optString("text"), it.optString("at")) },
            asks = o.optBoolean("asks"),
            progress = o.optLongOrNull("progress")?.toInt(),
            sessionId = o.optStringOrNull("session_id"),
            engine = o.optStringOrNull("engine"),
            parked = o.optBoolean("parked"),
            runningAt = o.optStringOrNull("running_at"),
            stageAt = o.optString("stage_at"),
            updatedAt = o.optString("updated_at"),
            fromChat = o.optJSONObject("from_chat")?.let { CardRef(it.optString("id"), it.optString("title")) },
            createdAt = o.optString("created_at"),
        )
    }
}

/** One agent's settings for the whole board. */
data class BoardPicks(val config: Map<String, String>, val autoApprove: Boolean)

/** A card (or a chat) named somewhere else ("Waits for X"). */
data class CardRef(val id: String, val title: String) {
    companion object {
        fun list(a: org.json.JSONArray?): List<CardRef> = a.objects().map { CardRef(it.optString("id"), it.optString("title")) }.filter { it.id.isNotBlank() }
    }
}

/** Where a card stands, in the chat that made it, and how the words look. */
enum class MadeTone { Plain, Needs, Works, Done }

fun madeLine(card: BoardCard, times: Map<String, String>, now: Instant = Instant.now()): Pair<String, MadeTone> = when (card.stage) {
    Stage.Backlog -> (card.project?.let { "Backlog · $it" } ?: "Backlog") to MadeTone.Plain
    Stage.Assigned -> when {
        card.asks -> "Question for you" to MadeTone.Needs
        card.toCheck -> "Prompt to check" to MadeTone.Needs
        else -> when (val time = cardTime(card, times, now)) {
            "new" -> "Assigned · the next sweep plans it"
            "next" -> "Assigned · next in line"
            null, "" -> "Assigned"
            else -> "Assigned · starts $time"
        } to MadeTone.Plain
    }
    Stage.Progress -> when {
        card.needsYou -> (if (card.line.isBlank()) "Needs you" else "Needs you: ${card.line.trim()}") to MadeTone.Needs
        else -> (card.progress?.let { "In progress · $it%" } ?: "In progress") to MadeTone.Works
    }
    Stage.Paused -> "Paused" to MadeTone.Plain
    Stage.Review -> "Ready for review" to MadeTone.Works
    Stage.Done -> "Done" to MadeTone.Done
}

/** The cards a chat's agent added, first made first. */
fun madeIn(cards: List<BoardCard>, chat: String?): List<BoardCard> =
    if (chat == null) emptyList() else cards.filter { it.fromChat?.id == chat }.sortedBy { it.createdAt }

/** Which chat the manager would stop for a card, and why. */
data class StopAdvice(val sessionId: String, val why: String)

/** The board itself: its manager, its agent, and what the server knows about the cards' times. */
data class Board(
    val engine: String,
    val engineName: String,
    val picks: Map<String, BoardPicks>,
    val limit: Long,
    val limitDefault: Long,
    val limitMin: Long,
    val limitMax: Long,
    val limitSupported: Boolean,
    val wakes: Boolean,
    val wakesToday: Int,
    /** The manager's own chat, once it has one. */
    val sessionId: String?,
    val working: Boolean,
    val sweeping: Boolean,
    val used: Long?,
    val size: Long?,
    val sweptAt: String?,
    /** The one line at the top. */
    val note: String,
    /** A card in progress that needs the owner: nothing else starts by itself. */
    val blocked: CardRef?,
    /** The heavy card that runs now. */
    val heavy: CardRef?,
    /** When a running card should end, and an assigned one start (ISO times by card id). */
    val times: Map<String, String>,
    val projects: List<String>,
    val failed: Boolean = false,
) {
    /** How full the manager's context is, 0 to 1. */
    val context: Float? get() = if (used != null && size != null && size > 0) (used.toFloat() / size).coerceIn(0f, 1f) else null

    companion object {
        fun from(o: JSONObject): Board {
            val limit = o.optJSONObject("context_limit") ?: JSONObject()
            val usage = o.optJSONObject("usage")
            fun card(key: String) = o.optJSONObject(key)?.let { CardRef(it.optString("id"), it.optString("title")) }
            return Board(
                engine = o.optString("engine"),
                engineName = o.optString("engine_name").ifBlank { o.optString("engine") },
                picks = o.optJSONObject("picks").entries { p ->
                    BoardPicks(p.optJSONObject("config").texts(), p.optBoolean("auto_approve"))
                },
                limit = limit.optLong("value"), limitDefault = limit.optLong("default"), limitMin = limit.optLong("min"),
                limitMax = limit.optLong("max"), limitSupported = limit.optBoolean("supported"),
                wakes = o.optBoolean("wakes"), wakesToday = o.optInt("wakes_today"),
                sessionId = o.optStringOrNull("session_id"),
                failed = o.optString("status") == "failed", working = o.optString("status") == "working", sweeping = o.optBoolean("sweeping"),
                used = usage?.optLongOrNull("used"), size = usage?.optLongOrNull("size"),
                sweptAt = o.optStringOrNull("swept_at"),
                note = listOfNotNull(o.optStringOrNull("note")).joinToString(" "),
                blocked = card("blocked"), heavy = card("heavy"),
                times = o.optJSONObject("times").texts(),
                projects = o.optJSONArray("projects").strings(),
            )
        }

        private fun JSONObject?.texts(): Map<String, String> =
            this?.keys()?.asSequence()?.filter { !isNull(it) }?.associateWith { optString(it) }.orEmpty()

        private fun <T> JSONObject?.entries(make: (JSONObject) -> T): Map<String, T> =
            this?.keys()?.asSequence()?.mapNotNull { k -> optJSONObject(k)?.let { k to make(it) } }?.toMap().orEmpty()
    }
}

/** RAM and GPU memory in use on the computer; [outRam] and [outVram] by chats that are not on the board. */
data class BoardResources(
    val ramTotal: Long, val ramUsed: Long, val gpuTotal: Long, val gpuUsed: Long,
    val outChats: Int, val outRam: Long, val outVram: Long,
) {
    companion object {
        fun from(o: JSONObject): BoardResources {
            val out = o.optJSONObject("outside") ?: JSONObject()
            return BoardResources(
                o.optLong("ram_total"), o.optLong("ram_used"), o.optLong("gpu_total"), o.optLong("gpu_used"),
                out.optInt("chats"), out.optLong("ram"), out.optLong("vram"),
            )
        }
    }
}

/** Why a card should not start right now, from the server's numbers. */
data class StartCheck(val reason: String, val text: String, val minutes: Int?, val aheadOf: String?, val canWait: Boolean)

/** The answer to starting a card: it started, or [check] says why it should wait. */
data class StartAnswer(val started: Boolean, val check: StartCheck?, val card: BoardCard) {
    companion object {
        fun from(o: JSONObject) = StartAnswer(
            o.optBoolean("started"),
            o.optJSONObject("check")?.let {
                StartCheck(it.optString("reason"), it.optString("text"), it.optLongOrNull("minutes")?.toInt(), it.optStringOrNull("ahead_of"), it.optBoolean("can_wait"))
            },
            BoardCard.from(o.getJSONObject("card")),
        )
    }
}

/** A task that could stop to make room: a card, or a chat that is not on the board ([cardId] null). */
data class StopItem(
    val sessionId: String, val cardId: String?, val title: String, val engine: String,
    val ram: Long, val vram: Long, val status: String, val line: String, val enough: Boolean,
)

/** A program Krewd cannot trace to a chat: shown, never stopped. */
data class OtherProgram(val name: String, val ram: Long, val vram: Long)

data class StopList(
    val fits: Boolean, val text: String?, val items: List<StopItem>, val others: List<OtherProgram>,
    val advice: StopAdvice?, val thinking: Boolean,
) {
    companion object {
        fun from(o: JSONObject) = StopList(
            fits = o.optBoolean("fits"),
            text = o.optStringOrNull("text"),
            items = o.optJSONArray("items").objects().map {
                StopItem(
                    it.optString("session_id"), it.optStringOrNull("card_id"), it.optString("title"), it.optString("engine"),
                    it.optLong("ram"), it.optLong("vram"), it.optString("status"), it.optStringOrNull("line").orEmpty(), it.optBoolean("enough"),
                )
            },
            others = o.optJSONArray("others").objects().map { OtherProgram(it.optString("name"), it.optLong("ram"), it.optLong("vram")) },
            advice = o.optJSONObject("suggest")?.let { StopAdvice(it.optString("session_id"), it.optStringOrNull("why").orEmpty()) },
            thinking = o.optBoolean("thinking"),
        )
    }
}

/** The cards of each stage in their order. Done: the last finished first. */
fun cardsByStage(cards: List<BoardCard>): Map<Stage, List<BoardCard>> =
    Stage.entries.associateWith { stage -> cards.filter { it.stage == stage }.sortedBy { it.position } }

/** [ids] with [id] moved to [to] (a place in the list without it). */
fun movedTo(ids: List<String>, id: String, to: Int): List<String> {
    val rest = ids.filterNot { it == id }
    val at = to.coerceIn(0, rest.size)
    return rest.subList(0, at) + id + rest.subList(at, rest.size)
}

/** "4 GB", "0.6 GB", as the server and the manager say it. */
fun sizeWords(bytes: Long): String = sizeNumber(bytes) + " GB"

/** "14 of 16 GB". */
fun usedWords(used: Long, total: Long): String = "${sizeNumber(used)} of ${sizeNumber(total)} GB"

private fun sizeNumber(bytes: Long): String {
    val gb = bytes / (1L shl 30).toDouble()
    return if (gb >= 10) gb.roundToInt().toString() else String.format(java.util.Locale.US, "%.1f", gb).removeSuffix(".0")
}

/** "40 min", "2 h", "1.5 h". */
fun minutesWords(minutes: Int): String {
    val whole = max(1, minutes)
    return if (whole < 90) "$whole min" else String.format(java.util.Locale.US, "%.1f", whole / 60.0).removeSuffix(".0") + " h"
}

private fun minutesUntil(iso: String?, now: Instant): Int? {
    val at = iso?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() } ?: return null
    return ((Duration.between(now, at).seconds + 59) / 60).toInt()
}

/**
 * The words at a card's right: when a running one should end ("~40 min"), when an assigned one should start
 * ("in ~40 min", "new" before the manager has seen it), else null (the age of its stage shows).
 */
fun cardTime(card: BoardCard, times: Map<String, String>, now: Instant = Instant.now()): String? {
    val left = minutesUntil(times[card.id], now)
    return when (card.stage) {
        Stage.Progress -> if (left != null && left > 0 && !card.needsYou) "~${minutesWords(left)}" else null
        Stage.Assigned -> when {
            !card.planned && !card.asks -> "new"
            left == null -> ""
            left <= 1 -> "next"
            else -> "in ~${minutesWords(left)}"
        }
        else -> null
    }
}

/** The line under a card's title. */
fun cardLine(card: BoardCard, blocked: CardRef?): String = when {
    card.needsYou && !card.blockText.isNullOrBlank() -> card.blockText
    card.stage == Stage.Assigned && card.asks -> card.thread.lastOrNull { it.by == "manager" }?.text ?: "The manager asked you something"
    card.stage == Stage.Assigned && card.toCheck -> "Check the prompt, then it can start"
    card.stage == Stage.Assigned && blocked != null && card.ready -> "Waits for “${blocked.title}”, which needs you"
    card.line.isNotBlank() -> card.line
    card.stage == Stage.Assigned && !card.planned -> "Added after the last sweep"
    card.stage == Stage.Backlog || card.stage == Stage.Assigned -> Refs.plain(card.idea, card.files.map { it.name }, emptyList())
        .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ").takeIf { it != card.title }.orEmpty()
    else -> ""
}

/** What a card in a stage may be moved to by hand (To do again needs a chat for Paused and Review). */
fun stagesFor(card: BoardCard): List<Stage> = Stage.entries.filter { it != card.stage && (card.sessionId != null || it != Stage.Paused && it != Stage.Review) }
