package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserViewTest {
    private fun session(view: String?) = SessionInfo.from(JSONObject(
        """{"id": "s1", "status": "running"${if (view != null) ", \"browser_view\": $view" else ""}}"""
    ))

    @Test
    fun theServersViewIsParsed() {
        val view = session("""{"tab": "T1", "url": "https://www.example.com/a", "title": "A", "live": true, "key": "k1"}""").browserView!!
        assertEquals("T1", view.tab)
        assertTrue(view.live)
        assertEquals("k1", view.key)
        assertEquals("example.com", view.host)
        assertNull(session(null).browserView)
        assertNull(session("null").browserView)
    }
}
