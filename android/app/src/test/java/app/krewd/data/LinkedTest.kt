package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkedTest {
    private fun chat(id: String, status: String = "idle", more: String = "{}") = SessionInfo.from(
        JSONObject(more).put("id", id).put("engine", "claude").put("title", "Chat $id").put("status", status).put("updated_at", "2026-12-26T08:00:00Z"),
    )

    private val sub = """{"parent_id":"me","returns":true}"""

    @Test
    fun quietOnesShowNoPill() {
        val linked = linkedChats(chat("me"), listOf(chat("me"), chat("a", more = sub), chat("other")))
        assertEquals(listOf("a"), linked.map { it.session.id })
        assertNull(linkedSummary(linked))
        assertNull(linkedSummary(emptyList()))
    }

    @Test
    fun oneIsNamedAndSeveralAreCounted() {
        val me = chat("me")
        val one = linkedSummary(linkedChats(me, listOf(chat("a", "running", sub), chat("b", more = sub))))!!
        assertEquals("Chat a" to "working", one.title to one.status)
        assertEquals("a", one.single?.session?.id)
        val two = linkedSummary(linkedChats(me, listOf(chat("b", more = """{"parent_id":"me","returns":true,"unread":true}"""), chat("a", "running", sub))))!!
        assertEquals("2 sub-agents" to "1 working", two.title to two.status)
        assertNull(two.single)
        val side = linkedSummary(linkedChats(me, listOf(chat("a", "waiting", """{"parent_id":"me"}"""), chat("b", "running", sub))))!!
        assertEquals("2 linked chats" to "1 needs you", side.title to side.status)
    }

    @Test
    fun aPromptedChatCountsWhileItOwesAReplyAndTheParentNever() {
        val me = chat("me", more = """{"parent_id":"p","waiting_on":["x","p"]}""")
        val linked = linkedChats(me, listOf(chat("p", "running"), chat("x")))
        assertEquals(listOf("x"), linked.map { it.session.id })
        assertEquals("Chat x" to "waiting", linkedSummary(linked)!!.let { it.title to it.status })
    }

    @Test
    fun archivedChildrenAreLeftOut() =
        assertEquals(emptyList<LinkedChat>(), linkedChats(chat("me"), listOf(chat("a", "running", """{"parent_id":"me","archived":true}"""))))
}
