package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import org.json.JSONObject

class AccountsTest {
    private val signedIn = AgentAccount("main", main = true, active = true, email = "one@example.com", plan = "plus", loggedIn = true, expired = false,
        usage = listOf(UsageWindow(300, 42), UsageWindow(10_080, 7)))

    @Test
    fun `a pill names the email and the plan`() {
        assertEquals("one@example.com · Plus", signedIn.pill)
        assertEquals("one@example.com", signedIn.copy(plan = null).pill)
        assertEquals("Sign-in account", signedIn.copy(email = null, plan = null).pill)
    }

    @Test
    fun `a signed out or expired account keeps its email and asks for a sign-in`() {
        for (gone in listOf(signedIn.copy(loggedIn = false), signedIn.copy(expired = true))) {
            assertTrue(gone.needsSignIn)
            assertEquals("one@example.com · Sign in again", gone.pill)
        }
        assertEquals("Sign in", signedIn.copy(loggedIn = false, email = null, plan = null).pill)
    }

    @Test
    fun `an account being checked is not taken for a signed out one`() {
        val unknown = signedIn.copy(loggedIn = null, usage = emptyList())
        assertFalse(unknown.needsSignIn)
        assertEquals("Checking…", unknown.status)
    }

    @Test
    fun `each limit identifies an unknown reset`() {
        assertEquals("Signed in", signedIn.status)
        assertEquals("Signed in", signedIn.copy(usage = emptyList()).status)
        assertEquals("The sign-in has expired", signedIn.copy(expired = true).status)
        assertEquals(listOf("Weekly", "30-day", "1-hour", "90-minute"), listOf(10_080, 43_200, 60, 90).map(::windowName))
    }

    @Test
    fun accountWindowsStaySeparate() {
        fun account(id: String, active: Boolean, hour: Int, weekly: String) = AgentAccount.from(JSONObject("""
            {"id":"$id","active":$active,"logged_in":true,"usage":{"windows":[
              {"minutes":300,"used_percent":42,"resets_at":"2026-12-30T${hour}:00:00+00:00"},
              {"minutes":10080,"used_percent":7,"resets_at":$weekly}]}}
        """))
        val first = account("a", true, 20, "\"2027-01-02T06:00:00Z\"")
        val other = account("b", false, 10, "null")
        val zone = ZoneId.of("Asia/Kolkata")
        assertTrue(first.usage.first().description(zone).contains("Thu, Dec 31, 1:30 AM"))
        assertTrue(first.usage.last().description(zone).contains("Sat, Jan 2, 11:30 AM"))
        assertTrue(other.usage.first().description(zone).contains("Wed, Dec 30, 3:30 PM"))
        assertTrue(other.usage.last().description(zone).endsWith("Weekly: 7% used\nReset unknown"))
        assertTrue(account("c", false, 15, "\"bad\"").usage.last().description(zone).endsWith("Reset unknown"))
    }
}
