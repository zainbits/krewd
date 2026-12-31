package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanUsageTest {
    @Test
    fun reportKeepsTheAccountsSeparateAndThePickerQuiet() {
        val usage = PlanUsage.from(JSONObject("""
            {"engine":"codex","state":"ok","accounts":[
              {"id":"main","active":true,"logged_in":true,"usage":{"windows":[{"minutes":300,"used_percent":86}]}},
              {"id":"second","active":false,"logged_in":true,"usage":{"windows":[{"minutes":300,"used_percent":25}]}}
            ]}
        """))
        assertEquals(listOf(86, 25), usage.accounts.map { it.usage.single().usedPercent })
        assertTrue(usage.accounts.all { it.status == "Signed in" })
    }

    @Test
    fun activityIsNeverInterpretedAsAPlanLimit() {
        val report = JSONObject("""{"engine":"claude","state":"ok","text":"37% of sessions"}""")
        assertTrue(PlanUsage.from(report).windows.isEmpty())
        report.put("windows", org.json.JSONArray("""[{"minutes":10080,"used_percent":7}]"""))
        val usage = PlanUsage.from(report)
        assertEquals(93, usage.windows.single().left)
        assertEquals("37% of sessions", usage.text)
    }
}
