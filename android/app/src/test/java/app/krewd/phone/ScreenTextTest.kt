package app.krewd.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenTextTest {
    private fun facts(
        cls: String = "android.widget.TextView", text: String? = null, description: String? = null, hint: String? = null,
        clickable: Boolean = false, editable: Boolean = false, scrollable: Boolean = false, checkable: Boolean = false,
        checked: Boolean = false, enabled: Boolean = true, focused: Boolean = false, password: Boolean = false,
        showingHint: Boolean = false, state: String? = null,
    ) = NodeFacts(cls, text, description, hint, state, clickable, false, editable, scrollable, checkable, checked, false,
        enabled, focused, password, showingHint)

    @Test
    fun `elements read as role, label and states`() {
        assertEquals("[3] Button \"Send\" (disabled)", elementLine(3, facts("android.widget.Button", text = "Send", clickable = true, enabled = false), null, null))
        assertEquals("[1] Text \"Did you leave?\"", elementLine(1, facts(text = "Did you leave?"), null, null))
        assertEquals("[7] Button \"Voice message\" @540,2210",
            elementLine(7, facts("android.widget.ImageButton", description = "Voice message", clickable = true), null, 540 to 2210))
        assertEquals("[2] List (scrollable)", elementLine(2, facts("androidx.recyclerview.widget.RecyclerView", scrollable = true), null, null))
        assertEquals("[9] Switch \"Wi-Fi\" (checked)", elementLine(9, facts("android.widget.Switch", text = "Wi-Fi", checkable = true, checked = true, state = "On"), null, null))
    }

    @Test
    fun `a row without its own label is named by the texts inside it`() {
        assertEquals("[5] Item \"Mom · Did you leave? · 7:42 pm\"",
            elementLine(5, facts("android.view.ViewGroup", clickable = true), "Mom · Did you leave? · 7:42 pm", null))
    }

    @Test
    fun `fields show their hint when empty, and passwords never show their text`() {
        assertEquals("[12] Field hint \"Message\" (editable, focused)",
            elementLine(12, facts("android.widget.EditText", text = "Message", hint = "Message", editable = true, focused = true, showingHint = true), null, null))
        val password = facts("android.widget.EditText", text = "hunter2", editable = true, password = true)
        assertNull(password.label)
        assertFalse(elementLine(4, password, null, null).contains("hunter2"))
        assertEquals("[4] Field (password, editable)", elementLine(4, password, null, null))
    }

    @Test
    fun `labels are kept on one line and cut when long`() {
        assertEquals("a ⏎ b", NodeFacts.clean("a\n  b"))
        assertEquals(NodeFacts.MAX_LABEL, NodeFacts.clean("x".repeat(500))!!.length)
        assertNull(NodeFacts.clean("   "))
    }
}
