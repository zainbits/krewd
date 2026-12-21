package app.krewd.ui

import app.krewd.data.ToolItem
import org.junit.Assert.assertEquals
import org.junit.Test

class StepCopyTest {
    private fun shell(command: String, output: String?, exit: Int? = 0, status: String = "completed") = ToolItem(
        key = command, title = command, kind = "execute", status = status,
        input = org.json.JSONObject().put("command", command).toString(), output = output, exit = exit,
    )

    @Test fun logHasCommandOutputAndExit() {
        val item = shell("ls -la", "a\nb", exit = 1, status = "failed")
        assertEquals("$ ls -la\na\nb\n(exit 1)", stepLog(item, toolView(item)))
    }

    @Test fun tailKeepsTheEndAndSaysWhatWasLeftOut() {
        val text = (1..50).joinToString("\n") { "line $it" }
        val tail = tailLines(text, 40)
        assertEquals("… 10 earlier lines", tail.lines().first())
        assertEquals("line 50", tail.lines().last())
        assertEquals(41, tail.lines().size)
        assertEquals("short", tailLines("short", 40))
    }

    @Test fun commandsOnlyIsAScript() {
        val read = ToolItem(key = "r", title = "Read /tmp/x.txt", kind = "read", status = "completed",
            input = org.json.JSONObject().put("path", "/tmp/x.txt").toString(), output = "hello")
        val text = runText(listOf(shell("cd /tmp", null), read, shell("make", "ok")), withOutput = false)
        assertEquals("cd /tmp\n# Read /tmp/x.txt\nmake", text)
    }

    @Test fun withOutputSeparatesSteps() {
        val text = runText(listOf(shell("echo a", "a"), shell("echo b", "b")), withOutput = true)
        assertEquals("$ echo a\na\n(exit 0)\n\n$ echo b\nb\n(exit 0)", text)
    }
}
