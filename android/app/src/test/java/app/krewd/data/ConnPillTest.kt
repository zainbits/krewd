package app.krewd.data

import app.krewd.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pill at the top. The same cases as the web's connPill.test.ts. */
class ConnPillTest {
    private val t = 1_000_000L
    private val lost = Connection.Reconnecting()
    private val offline = Connection.Offline("x")
    private fun words(c: Connection, after: Long, restarting: Long = 0, down: Long = 0) = pillWords(c, restarting, down, t + after)

    @Test
    fun aRestartTheServerAnnouncedCountsUpOnAnyConnection() {
        val first = words(Connection.Online("wifi", "0.73.0", true), 0, restarting = t)!!
        assertEquals("Restarting Krewd… 0 s", first.text)
        assertTrue(first.waiting); assertFalse(first.why)
        assertEquals("Restarting Krewd… 8 s", words(lost, 8_900, t, t + 300)?.text)
        assertEquals("Still restarting… 40 s", words(offline, 40_000, t, t)?.text)
        assertEquals("Can’t reach Krewd", words(offline, 90_000, t, t)?.text)
    }

    @Test
    fun withoutAWordFromTheServerItIsALostConnection() {
        assertNull(words(Connection.Online("wifi", "0.73.0", true), 60_000))
        assertNull(words(lost, 1_900, down = t))
        assertEquals("Reconnecting…", words(lost, 2_000, down = t)?.text)
        val gone = words(offline, 16_000, down = t)!!
        assertEquals("Can’t reach Krewd", gone.text)
        assertTrue(gone.why); assertFalse(gone.waiting)
        assertEquals("No network", words(Connection.NoNetwork, 5_000, down = t)?.text)
        assertNull(words(Connection.Connecting, 5_000, down = t))
    }

    @Test
    fun backAfterAnAnnouncedRestartOrAsAnotherVersion() {
        assertTrue(isBack(t, "0.73.0", "0.73.0"))
        assertTrue(isBack(0, "0.72.0", "0.73.0"))
        assertFalse(isBack(0, "0.73.0", "0.73.0"))
        assertFalse(isBack(0, "", "0.73.0"))
    }
}
