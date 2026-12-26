package app.krewd.ui

import app.krewd.data.SessionInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeSearchTest {
    private fun chat(id: String, title: String, last: String, day: Int) = SessionInfo.from(
        JSONObject().put("id", id).put("engine", "claude").put("title", title).put("status", "idle").put("last_text", last).put("updated_at", "2026-12-${day}T08:00:00Z"),
    )

    private val chats = listOf(
        chat("a", "Flat hunt", "The **landlord** replied, see [the letter](https://example.com/secret)", 20),
        chat("b", "Landlord letter", "Sent", 10),
        chat("c", "Trip to Goa", "Booked", 22),
        chat("d", "landlord call", "Notes saved", 15),
    )

    private fun ids(typed: String) = findChats(typed, chats).joinToString("") { it.id }

    @Test fun `title matches come first, newest first, then the latest message`() = assertEquals("dba", ids("landlord"))

    @Test fun `every word must match, in any order and case, across title and message`() {
        assertEquals("a", ids(" LETTER  flat "))
        assertEquals("", ids("landlord goa"))
    }

    @Test fun `a hidden link address does not match`() = assertEquals("", ids("example.com"))
}
