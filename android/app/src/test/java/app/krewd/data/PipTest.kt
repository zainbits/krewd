package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A view 180 wide in a chat 400 wide (the same cases as the web's lib/pip.test.ts), and tabs picked by hand (the app only). */
class PipTest {
    private val view = BrowserView("T1", "https://example.com", live = true, key = "k1")
    private val fold = PipFold("k1", right = true, y = 120f)

    @Test
    fun theSideIsTheHalfItsMiddleIsIn() {
        assertTrue(pipOnRight(208f, 180f, 400f))
        assertFalse(pipOnRight(12f, 180f, 400f))
        assertFalse(pipOnRight(109f, 180f, 400f))
        assertTrue(pipOnRight(111f, 180f, 400f))
    }

    @Test
    fun itFoldsWithMoreThan40OfItPastAnEdge() {
        assertFalse(pipFolds(260f, 180f, 400f, 300f, 52f))
        assertTrue(pipFolds(261f, 180f, 400f, 300f, 53f))
        assertFalse(pipFolds(-40f, 180f, 400f, 100f, -52f))
        assertTrue(pipFolds(-41f, 180f, 400f, 100f, -53f))
    }

    @Test
    fun itFoldsWithTheFingerAtTheEdgeWhenItWentThere() {
        assertTrue(pipFolds(230f, 180f, 400f, 381f, 22f))
        assertFalse(pipFolds(230f, 180f, 400f, 380f, 22f))
        assertTrue(pipFolds(-8f, 180f, 400f, 19f, -20f))
        // Picked up near the edge and moved up or a little: still a drag to a corner.
        assertFalse(pipFolds(208f, 180f, 400f, 385f, 0f))
        assertFalse(pipFolds(12f, 180f, 400f, 15f, -10f))
    }

    @Test
    fun aFoldLastsForItsTurnAndGoesWithItsTab() {
        assertEquals(Pip("T1"), pipOf(view, null, null, emptySet()))
        assertEquals(Pip("T1", fold), pipOf(view, null, fold, emptySet()))
        // Another tab, or the turn's end, keeps the key: still folded.
        assertEquals(Pip("T2", fold), pipOf(view.copy(tab = "T2", live = false), null, fold, emptySet()))
        // A later turn that browses comes with a new key: open.
        assertEquals(Pip("T1"), pipOf(view.copy(key = "k2"), null, fold, emptySet()))
        // Gone from the server (a minute without the browser, or its tab closed), or found closed.
        assertNull(pipOf(null, null, fold, emptySet()))
        assertNull(pipOf(view, null, fold, setOf("T1")))
    }

    @Test
    fun aTabPickedByHandWinsAndStaysWhenFolded() {
        assertEquals(Pip("T2"), pipOf(view, "T2", null, emptySet()))
        assertEquals(Pip("T2"), pipOf(null, "T2", null, emptySet()))
        assertEquals(Pip("T2", fold), pipOf(view, "T2", fold, emptySet()))
        assertEquals(Pip("T2", fold), pipOf(null, "T2", fold, emptySet()))
        assertNull(pipOf(null, "T2", fold, setOf("T2")))
        // Folded, a later turn that browses opens its own tab; the pick is over.
        assertEquals(Pip("T1"), pipOf(view.copy(key = "k2"), "T2", fold, emptySet()))
        val none = PipFold(null, right = false, y = 90f)
        assertEquals(Pip("T2", none), pipOf(null, "T2", none, emptySet()))
        assertEquals(Pip("T1"), pipOf(view, "T2", none, emptySet()))
    }
}
