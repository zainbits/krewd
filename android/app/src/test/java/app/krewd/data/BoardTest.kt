package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class BoardTest {
    private val now: Instant = Instant.parse("2026-12-27T10:00:00Z")

    private fun card(id: String, stage: String, more: String = "") =
        BoardCard.from(JSONObject("""{"id":"$id","title":"$id","stage":"$stage","position":1${if (more.isEmpty()) "" else ",$more"}}"""))

    @Test fun `weights name what is heavy`() {
        assertNull(card("a", "assigned").weight)
        assertEquals("Light", card("a", "assigned", """"heavy":false""").weight)
        assertEquals("Heavy · GPU + RAM", card("a", "assigned", """"heavy":true,"need_ram":4294967296,"need_vram":2147483648""").weight)
        assertEquals("Heavy · RAM", card("a", "assigned", """"heavy":true,"need_ram":4294967296,"need_vram":0""").weight)
        assertEquals("Heavy", card("a", "assigned", """"heavy":true""").weight)
    }

    @Test fun `times read as on the board`() {
        val times = mapOf("a" to "2026-12-27T10:40:00+00:00", "b" to "2026-12-27T12:00:00+00:00")
        val planned = """"planned_at":"2026-12-27T09:00:00+00:00""""
        assertEquals("~40 min", cardTime(card("a", "progress", """"state":"running""""), times, now))
        assertNull(cardTime(card("a", "progress", """"state":"needs""""), times, now))
        assertEquals("in ~2 h", cardTime(card("b", "assigned", planned), times, now))
        assertEquals("new", cardTime(card("c", "assigned"), times, now))
        assertEquals("", cardTime(card("c", "assigned", planned), times, now))
        assertEquals("next", cardTime(card("a", "assigned", planned), mapOf("a" to "2026-12-27T10:00:10+00:00"), now))
        assertNull(cardTime(card("d", "review"), times, now))
    }

    @Test fun `lines say what a card waits for`() {
        val planned = """"planned_at":"2026-12-27T09:00:00+00:00","prompt_state":"own""""
        val blocked = CardRef("x", "Trailer")
        assertEquals("Waits for “Trailer”, which needs you", cardLine(card("a", "assigned", """$planned,"line":"After the reel""""), blocked))
        assertEquals("After the reel", cardLine(card("a", "assigned", """$planned,"line":"After the reel""""), null))
        assertEquals("Check the prompt, then it can start", cardLine(card("a", "assigned", """"prompt_state":"check""""), blocked))
        assertEquals("Added after the last sweep", cardLine(card("a", "assigned"), null))
        assertEquals("One sound?", cardLine(card("a", "assigned", """"asks":true,"thread":[{"by":"manager","text":"One sound?","at":""}]"""), null))
        assertEquals("maybe with combos photo.jpg", cardLine(card("a", "backlog", """"idea":"maybe with\n\ncombos [[file:0]]","files":[{"name":"photo.jpg"}]"""), null))
        assertEquals("", cardLine(card("same", "backlog", """"idea":"same""""), null))
    }

    @Test fun `a made card says where it stands`() {
        val planned = """"planned_at":"2026-12-27T09:00:00+00:00","prompt_state":"own""""
        val times = mapOf("a" to "2026-12-27T10:20:00+00:00", "n" to "2026-12-27T10:00:10+00:00")
        fun line(id: String, stage: String, more: String = "") = madeLine(card(id, stage, more), times, now).let { (text, tone) -> if (tone == MadeTone.Plain) text else "$text [${tone.name.lowercase()}]" }
        assertEquals("Backlog · Krewd", line("a", "backlog", """"project":"Krewd""""))
        assertEquals("Backlog", line("a", "backlog"))
        assertEquals("Assigned · the next sweep plans it", line("a", "assigned"))
        assertEquals("Assigned · starts in ~20 min", line("a", "assigned", planned))
        assertEquals("Assigned · next in line", line("n", "assigned", planned))
        assertEquals("Assigned", line("x", "assigned", planned))
        assertEquals("Prompt to check [needs]", line("a", "assigned", """"prompt_state":"check""""))
        assertEquals("Question for you [needs]", line("a", "assigned", """"asks":true"""))
        assertEquals("In progress · 60% [works]", line("a", "progress", """"state":"running","progress":60"""))
        assertEquals("In progress [works]", line("a", "progress", """"state":"running""""))
        assertEquals("Needs you: Which corner first? [needs]", line("a", "progress", """"state":"needs","line":"Which corner first?""""))
        assertEquals("Paused", line("a", "paused"))
        assertEquals("Ready for review [works]", line("a", "review"))
        assertEquals("Done [done]", line("a", "done"))
    }

    @Test fun `a chat finds the cards it made, first made first`() {
        fun from(chat: String, at: String) = """"from_chat":{"id":"$chat","title":"Mock"},"created_at":"$at""""
        val cards = listOf(
            card("b", "backlog", from("chat", "2026-12-27T10:00:01Z")), card("a", "done", from("chat", "2026-12-27T10:00:00Z")),
            card("c", "backlog", """"from_chat":null"""), card("d", "backlog", from("other", "")),
        )
        assertEquals(listOf("a", "b"), madeIn(cards, "chat").map { it.id })
        assertEquals(emptyList<BoardCard>(), madeIn(cards, null))
    }

    @Test fun `a moved card lands where it was dropped`() {
        assertEquals(listOf("b", "c", "a"), movedTo(listOf("a", "b", "c"), "a", 2))
        assertEquals(listOf("c", "a", "b"), movedTo(listOf("a", "b", "c"), "c", 0))
        assertEquals(listOf("a", "b"), movedTo(listOf("a", "b"), "b", 9))
    }

    @Test fun `sizes and minutes read like the server's`() {
        assertEquals("4 GB", sizeWords(4L shl 30))
        assertEquals("0.6 GB", sizeWords(644245094))
        assertEquals("14 of 16 GB", usedWords(14L shl 30, 16L shl 30))
        assertEquals("89 min", minutesWords(89))
        assertEquals("1.5 h", minutesWords(90))
        assertEquals("2 h", minutesWords(120))
    }

    @Test fun `paused and review need a chat`() {
        assertEquals(listOf(Stage.Assigned, Stage.Progress, Stage.Done), stagesFor(card("a", "backlog")))
        assertTrue(Stage.Paused in stagesFor(card("a", "progress", """"session_id":"s"""")))
    }

    @Test fun `the board's state is read whole`() {
        val board = Board.from(JSONObject("""{"engine":"claude","engine_name":"Claude Code","picks":{"claude":{"config":{"model":"m"},"mode":null,"auto_approve":true}},
            "context_limit":{"value":400000,"default":400000,"min":50000,"max":1000000,"supported":true},"wakes":true,"wakes_today":3,"session_id":null,"status":"asleep",
            "sweeping":false,"usage":{"used":48000,"size":400000},"note":"Swept.","blocked":null,"heavy":{"id":"h","title":"Render"},"times":{"a":"2026-12-27T10:40:00+00:00"},"projects":["Krewd"]}"""))
        assertEquals("m", board.picks.getValue("claude").config["model"])
        assertEquals(0.12f, board.context!!, 0.001f)
        assertEquals("Render", board.heavy?.title)
        assertNull(board.blocked)
        assertFalse(board.working)
        assertEquals("2026-12-27T10:40:00+00:00", board.times["a"])
    }
}
