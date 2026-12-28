package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `the used limits read as a line`() {
        assertEquals("5-hour: 42% used · Weekly: 7% used", signedIn.status)
        assertEquals("Signed in", signedIn.copy(usage = emptyList()).status)
        assertEquals("The sign-in has expired", signedIn.copy(expired = true).status)
        assertEquals(listOf("Weekly", "30-day", "1-hour", "90-minute"), listOf(10_080, 43_200, 60, 90).map(::windowName))
    }
}
