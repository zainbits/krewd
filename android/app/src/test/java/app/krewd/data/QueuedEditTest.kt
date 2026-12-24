package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A waiting message that is held, edited, taken back or put back keeps its place until it is delivered. */
class QueuedEditTest {
    private val timeline = Timeline()
    private var seq = 0L
    private fun event(type: String, json: String) = timeline.apply(Event(++seq, "s", type, JSONObject(json)))
    private fun sent(id: String, state: String = "queued") = event("user", """{"message_id":"$id","text":"$id","state":"$state","waits":${state == "queued"}}""")
    private fun state(id: String, state: String, more: String = "") = event("message", """{"id":"$id","state":"$state"$more}""")
    private fun texts() = timeline.snapshot().filterIsInstance<UserItem>().map { it.text }
    private fun item(id: String) = timeline.snapshot().filterIsInstance<UserItem>().first { it.messageId == id }

    @Test
    fun `an edit keeps the message's place`() {
        sent("go", "delivered"); sent("a"); sent("b"); sent("c")
        state("b", "editing")
        assertTrue(item("b").undelivered)
        state("b", "queued", ""","content":{"text":"b2","notes":[],"attachments":[],"tabs":[],"chats":[]}""")
        assertEquals(listOf("go", "a", "b2", "c"), texts())
        assertTrue(item("b").edited)
        assertFalse(item("a").edited)
    }

    @Test
    fun `a removed message comes back in its place`() {
        sent("a"); sent("b"); sent("c")
        state("b", "withdrawn")
        assertEquals(listOf("a", "c"), texts())
        state("b", "queued")
        assertEquals(listOf("a", "b", "c"), texts())
    }

    @Test
    fun `a held message is marked once its turn ends and joins the chat when it is sent`() {
        sent("a"); sent("b")
        state("a", "editing")
        assertFalse(item("a").passed)
        event("turn_end", "{}")
        state("b", "delivered")
        assertTrue(item("a").passed)
        state("a", "delivered")
        assertEquals(listOf("b", "a"), texts())
        assertFalse(item("a").passed)
    }
}
