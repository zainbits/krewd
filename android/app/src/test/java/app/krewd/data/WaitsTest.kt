package app.krewd.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as the web app's waits.test.ts. */
class WaitsTest {
    private fun at(h: Int, m: Int): Instant = LocalDate.now().atTime(h, m).atZone(ZoneId.systemDefault()).toInstant()
    private fun iso(h: Int, m: Int) = at(h, m).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString()
    private val wait = Wait("1", "c", null, "the full render", null, null, failed = false, createdAt = iso(9, 5), own = false)

    @Test fun `says when it is expected, or since when it waits`() {
        assertEquals("Since 09:05", wait.time(at(9, 30)))
        assertEquals("Expected 10:15, in 45 min", wait.copy(expectAt = iso(10, 15)).time(at(9, 30)))
        assertEquals("Expected 10:15, 12 min late", wait.copy(expectAt = iso(10, 15)).time(at(10, 27)))
        assertEquals("At 10:15, in 45 min", wait.copy(at = iso(10, 15)).time(at(9, 30)))
        assertEquals("Since 09:05", wait.copy(expectAt = iso(10, 15), failed = true).time(at(9, 30)))
    }

    @Test fun `warns only where the owner has to know`() {
        assertNull(wait.note)
        assertTrue("Wake it again" in wait.copy(failed = true).note!!)
        assertTrue("lost if Krewd restarts" in wait.copy(own = true).note!!)
        assertEquals("The full render", wait.title)
    }

    @Test fun `reads what the server sends`() {
        val w = Wait.from(JSONObject("""{"id":"w","session_id":"s","title":"Whale","what":"x","at":null,"expect_at":"2026-12-28T10:00:00+00:00","status":"failed","created_at":"2026-12-28T09:00:00+00:00","own":false}"""))
        assertEquals("Whale", w.chat); assertNull(w.at); assertTrue(w.failed)
    }
}
