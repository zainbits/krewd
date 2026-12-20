package app.krewd.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneStepsTest {
    @Test
    fun `phone commands are found in shell commands and sorted into reads, screenshots and actions`() {
        assertEquals(PhoneStepKind.Read, phoneKind("krewd phone screen --changes"))
        assertEquals(PhoneStepKind.Shot, phoneKind("cd ~ && krewd phone shot"))
        assertEquals(PhoneStepKind.Act, phoneKind("krewd phone tap 5"))
        assertEquals(PhoneStepKind.Act, phoneKind("krewd phone start --reason \"Tell Mom\""))
        assertNull(phoneKind("echo krewd"))
        assertNull(phoneKind("krewd ask --text phone"))
        assertNull(phoneKind(null))
        // chained: a screenshot anywhere is never shown as a read
        assertEquals(PhoneStepKind.Shot, phoneKind("krewd phone screen; krewd phone shot"))
        assertEquals(PhoneStepKind.Read, phoneKind("krewd phone screen && krewd phone screen --changes"))
        assertEquals(PhoneStepKind.Act, phoneKind("krewd phone tap 5; krewd phone wait; krewd phone screen"))
        assertEquals("Screenshot · with other phone steps", phoneLine("krewd phone screen; krewd phone shot", "Screen: X", ok = true))
    }

    @Test
    fun `a screen read names the app and how much it saw`() {
        val out = "Screen: WhatsApp (com.whatsapp) · 18 elements · keyboard open\n[1] Text \"Mom\""
        assertEquals("Read screen · WhatsApp · 18 elements", phoneLine("krewd phone screen", out, ok = true))
        assertEquals("Read screen · WhatsApp · 18 elements · changes only", phoneLine("krewd phone screen --changes", out, ok = true))
        assertEquals("Read screen", phoneLine("krewd phone screen", null, ok = true))
        assertEquals("Screenshot", phoneLine("krewd phone shot", "Screenshot saved: /x.jpg", ok = true))
    }

    @Test
    fun `an action reads as what the phone did, else as what was asked`() {
        assertEquals("Tapped [5] Item \"Mom\"", phoneLine("krewd phone tap 5", "Tapped [5] Item \"Mom\"", ok = true))
        assertEquals("Tap [5]", phoneLine("krewd phone tap 5", "there is no element 5", ok = false))
        assertEquals("Tap at 100 200", phoneLine("krewd phone tap 100 200", null, ok = true))
        assertEquals("Type into [12]", phoneLine("krewd phone type --into 12 \"hi\"", null, ok = true))
        assertEquals("Open WhatsApp", phoneLine("krewd phone open WhatsApp", null, ok = true))
        assertEquals("Scroll down", phoneLine("krewd phone scroll down --in 3", null, ok = true))
        assertEquals("Back", phoneLine("krewd phone back", "", ok = true))
        assertEquals("Ask to use the phone", phoneLine("krewd phone start --reason x", "Allowed: ...", ok = true))
    }

    @Test
    fun `a run counts screen reads and screenshots apart`() {
        assertEquals("1 screen read, 2 screenshots, 1 phone action".split(", ").toSet(),
            workSummaryOf(listOf(ToolKind.PhoneRead, ToolKind.PhoneShot, ToolKind.PhoneShot, ToolKind.Phone)).split(", ").toSet())
    }
}
