package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class PlanMeterTest {
    @Test fun lowerWeekDoesNotReplaceFiveHours() {
        val meter = PlanMeter.from(JSONObject("""{"state":"ok","windows":[
            {"minutes":300,"used_percent":46,"resets_at":"2026-12-29T05:00:00Z"},
            {"minutes":10080,"used_percent":92,"resets_at":null}]}"""))!!
        val first = meter.windows.first()
        assertEquals(54, first.left)
        assertEquals(8, meter.warning?.left)
        val now = Instant.parse("2026-12-29T04:12:00Z")
        assertEquals("in 48m", first.countdown(now))
        assertNull(meter.warning?.resetTime(now, ZoneId.of("Asia/Kolkata")))
        assertNull(PlanMeter.from(JSONObject("""{"state":"hidden"}""")))
    }
}
