package app.krewd.ui

import app.krewd.data.AlertLevel
import app.krewd.data.NeedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class NeedCalendarTest {
    private fun card(due: Instant?) = NeedItem(
        id = "1a2b3c4d-0000-4000-8000-000000000000", key = "k", title = "Fill the survey", source = "Zoho", link = null,
        dueAt = due, level = AlertLevel.ACTION, status = "open", snoozedUntil = null, sessionId = null,
        createdBy = "agent", createdAt = null,
    )

    @Test
    fun eventNotesNameTheirCard() {
        val item = card(null)
        val notes = "Zoho\nhttps://example.com\n" + calendarMarker(item.id)
        assertEquals("1a2b3c4d", markedCard(notes))
        assertNull(markedCard("Lunch with Sam"))
        assertNull(markedCard(null))
    }

    @Test
    fun eventStartsHalfAnHourBeforeItIsDueOrAtTheNextHour() {
        val now = Instant.parse("2026-12-01T10:20:00Z")
        assertEquals(Instant.parse("2026-12-01T15:30:00Z"), calendarStart(card(Instant.parse("2026-12-01T16:00:00Z")), now))
        assertEquals(Instant.parse("2026-12-01T11:00:00Z"), calendarStart(card(null), now))
        // Due within half an hour (or overdue): the next hour.
        assertEquals(Instant.parse("2026-12-01T11:00:00Z"), calendarStart(card(Instant.parse("2026-12-01T10:40:00Z")), now))
    }
}
