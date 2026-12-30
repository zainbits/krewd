package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class StorageHistoryTest {
    @Test fun updatesInPlaceAndSeparatesTurns() {
        val timeline = Timeline()
        fun step(seq: Long, id: String, state: String) {
            val data = JSONObject().put("op", "put").put("id", id).put("state", state).put("label", "Saving").put("path", "Download/$id")
            timeline.apply(Event(seq, "chat", "storage_activity", data))
        }
        step(1, "a", "running")
        step(2, "a", "done")
        step(3, "b", "failed")
        assertEquals("1 file saved · 1 needs attention", (timeline.snapshot().single() as StorageItem).summary)
        timeline.apply(Event(4, "chat", "turn_end", JSONObject()))
        step(5, "c", "running")
        timeline.apply(Event(6, "chat", "turn_end", JSONObject()))
        assertEquals(2, timeline.snapshot().size)
        assertEquals("Unconfirmed", (timeline.snapshot().last() as StorageItem).steps.single().label)
        step(7, "c", "done")
        assertEquals(2, timeline.snapshot().size)
        assertEquals("1 file saved", (timeline.snapshot().last() as StorageItem).summary)
    }
}
