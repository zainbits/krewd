package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun aClosedViewStaysHiddenForItsTurnOnly() {
        val turn1 = BrowserView("T1", "https://example.com", live = true, key = "k1")
        assertEquals("T1", pipTabOf(turn1, picked = null, hiddenKey = null, gone = emptySet()))
        assertNull(pipTabOf(turn1, picked = null, hiddenKey = "k1", gone = emptySet()))
        // A page change in the same turn keeps the key: still hidden.
        assertNull(pipTabOf(turn1.copy(url = "https://example.com/b"), picked = null, hiddenKey = "k1", gone = emptySet()))
        // A later turn that browses comes with a new key.
        assertEquals("T1", pipTabOf(turn1.copy(key = "k2"), picked = null, hiddenKey = "k1", gone = emptySet()))
        // Folded (no view): nothing.
        assertNull(pipTabOf(null, picked = null, hiddenKey = null, gone = emptySet()))
    }

    @Test
    fun aHandPickedTabWinsUntilItCloses() {
        val view = BrowserView("T1", "https://example.com", live = false, key = "k1")
        assertEquals("T2", pipTabOf(view, picked = "T2", hiddenKey = null, gone = emptySet()))
        assertEquals("T2", pipTabOf(null, picked = "T2", hiddenKey = null, gone = emptySet()))
        assertNull(pipTabOf(null, picked = "T2", hiddenKey = null, gone = setOf("T2")))
        assertNull(pipTabOf(view, picked = null, hiddenKey = null, gone = setOf("T1")))
        assertFalse(view.live)
    }
}
