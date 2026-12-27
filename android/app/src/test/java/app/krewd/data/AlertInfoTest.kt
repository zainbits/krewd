package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertInfoTest {
    private fun alert(kind: String, more: String = "") = AlertInfo.from(JSONObject("""{"id":"a","kind":"$kind","level":"action","title":"T"$more}"""))

    @Test
    fun anAlertAboutTheBoardKnowsItsCard() {
        val asks = alert("board", ""","ref_id":"c1","session_id":null""")
        assertTrue(asks.onBoard)
        assertFalse(asks.quiet)
        assertEquals("c1", asks.refId)
        val done = alert("board_done", ""","ref_id":null""")
        assertTrue(done.onBoard && done.quiet)
        assertNull(done.refId)
    }

    @Test
    fun otherAlertsAreNotAboutTheBoard() {
        // An approval's ref_id is the approval, never a card.
        val approval = alert("approval", ""","ref_id":"x","session_id":"s"""")
        assertFalse(approval.onBoard || approval.quiet)
        assertEquals("s", approval.sessionId)
    }
}
