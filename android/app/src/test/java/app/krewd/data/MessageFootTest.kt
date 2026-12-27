package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** The line under each message. The same cases as the web's message.test.ts. */
class MessageFootTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun local(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0): Instant = LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant()
    private val now = local(2026, 12, 27, 14, 40)
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) = messageTime(local(y, mo, d, h, mi, s), now, zone)

    @Test
    fun aTimeReadsAsPeopleSayIt() {
        assertEquals("just now", at(2026, 12, 27, 14, 39, 30))
        assertEquals("just now", at(2026, 12, 27, 14, 40, 20)) // the server's clock is a little ahead
        assertEquals("14:39", at(2026, 12, 27, 14, 39))
        assertEquals("00:05", at(2026, 12, 27, 0, 5))
        assertEquals("Yesterday 09:10", at(2026, 12, 26, 9, 10))
        assertEquals("25 Dec, 23:59", at(2026, 12, 25, 23, 59))
        assertEquals("3 Sep, 18:05", at(2026, 9, 3, 18, 5))
        assertEquals("24 Dec 2025, 18:05", at(2025, 12, 24, 18, 5))
        assertEquals("Yesterday 23:50", messageTime(local(2026, 12, 31, 23, 50), local(2027, 1, 1, 0, 10), zone))
        assertNull(messageInstant(null))
        assertNull(messageInstant("soon"))
    }

    @Test
    fun itSleepsUntilTheWordsChange() {
        assertEquals(Duration.ofSeconds(30), messageTimeHolds(local(2026, 12, 27, 14, 39, 30), now, zone))
        assertEquals(Duration.ofSeconds(80), messageTimeHolds(local(2026, 12, 27, 14, 40, 20), now, zone))
        assertEquals(Duration.ofHours(9).plusMinutes(20).plusSeconds(1), messageTimeHolds(local(2026, 12, 27, 9, 0), now, zone))
    }

    @Test
    fun aSentMessageCopiesAsText() {
        val m = UserItem(
            key = "u", text = "See [[file:0]] and [[chat:0]] ",
            attachments = listOf(Attachment("plan.pdf", "/x/plan.pdf", 3, "application/pdf")),
            chats = ChatRef.list(org.json.JSONArray("""[{"id":"c1","title":"Garden plans"}]""")),
        )
        assertEquals("See plan.pdf and Garden plans", sentText(m))
        assertEquals("", sentText(m.copy(text = "")))
        val notes = ReplyNote.list(org.json.JSONArray("""[{"quote":"Bench one\nBench two","note":"like [[file:0]]"},{"quote":"Two weeks","note":""}]"""))
        assertEquals("> Bench one\n> Bench two\nlike plan.pdf\n\n> Two weeks\n\nGo on", sentText(m.copy(text = "Go on", notes = notes)))
    }

    @Test
    fun aMessageHasTheTimeItWasSentAndAReplyTheTimeItWasFinished() {
        val t = Timeline()
        fun ev(seq: Long, kind: String, payload: String, at: String) =
            // Through the copy kept on the phone too, which must keep the times.
            t.apply(Event.from(Event(seq, "s", kind, JSONObject(payload), at).toJson()))
        ev(1, "user", """{"text":"Hi","message_id":"m1","delivery":"queue","waits":true}""", "2026-12-27T10:00:00+00:00")
        ev(2, "message", """{"id":"m1","state":"delivered"}""", "2026-12-27T10:05:00+00:00")
        ev(3, "text", """{"message_id":"r1","role":"assistant","text":"Hel"}""", "2026-12-27T10:05:10+00:00")
        ev(4, "text", """{"message_id":"r1","role":"assistant","text":"lo"}""", "2026-12-27T10:05:20.123456+00:00")
        val (user, reply) = t.snapshot()
        assertEquals("2026-12-27T10:00:00+00:00", (user as UserItem).at)
        assertEquals("Hello" to "2026-12-27T10:05:20.123456+00:00", (reply as TextItem).let { it.text to it.at })
        assertNull(Event.from(JSONObject("""{"seq":1,"session_id":"s","kind":"user"}""")).at) // a copy from before 0.70
    }
}
