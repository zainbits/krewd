package app.krewd.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkGroupsTest {
    private fun tool(id: String, kind: String = "execute", diff: Boolean = false, status: String = "completed") = ToolItem(
        key = "tool-$id", title = id, kind = kind, status = status, input = null, output = null,
        diffs = if (diff) listOf(FileDiff("/w/$id.py", "@@ @@\n-a\n+b", 1, 1)) else emptyList(),
    )
    private fun thought(id: String) = TextItem("text-$id", "thought", "thinking $id")
    private fun reply(id: String) = TextItem("text-$id", "assistant", "reply $id")

    @Test
    fun runsOfToolCallsAndTheirThoughtsBecomeOneRow() {
        val rows = groupWork(listOf(
            UserItem("user-1", "go"), thought("a"), tool("1"), thought("b"), tool("2", "read"), reply("r1"),
            tool("3"), tool("4", "edit", diff = true), tool("5"), reply("r2"),
        ))
        assertEquals(listOf("user-1", "work-text-a", "text-r1", "work-tool-3", "tool-4", "work-tool-5", "text-r2"), rows.map { it.key })
        val first = rows[1] as WorkItem
        assertEquals(listOf("text-a", "tool-1", "text-b", "tool-2"), first.steps.map { it.key })
        assertEquals(2, first.tools.size)
        assertTrue((rows[4] as ToolItem).showsDiff())
    }

    @Test
    fun thoughtsWithNoToolCallStayAndARunKeepsItsKeyWhileItGrows() {
        val plain = listOf(UserItem("user-1", "go"), thought("a"), reply("r"))
        assertSame(plain, groupWork(plain))
        val growing = listOf<ChatItem>(tool("1"))
        assertEquals("work-tool-1", groupWork(growing).single().key)
        assertEquals("work-tool-1", groupWork(growing + tool("2") + thought("x")).single().key)
        // An edit without changes to show (an older server, a move) is a step like any other.
        assertEquals(1, groupWork(listOf(tool("1"), tool("2", "edit"))).size)
    }

    private fun event(seq: Long, kind: String, payload: JSONObject) = Event(seq, "s", kind, payload)
    private fun edit(seq: Long, id: String, path: String, status: String = "completed", op: String? = null) = event(
        seq, "tool",
        JSONObject().put("tool_call_id", id).put("title", "Edit").put("kind", "edit").put("status", status).put("ms", 1200).put(
            "diffs",
            JSONArray().put(JSONObject().put("path", path).put("patch", "@@ -1,1 +1,2 @@\n a\n+b").put("adds", 1).put("dels", 0).apply { if (op != null) put("op", op) }),
        ),
    )

    @Test
    fun aTurnWithSeveralEditsEndsWithItsChangedFiles() {
        val timeline = Timeline()
        timeline.apply(edit(1, "e1", "/w/a.py"))
        timeline.apply(edit(2, "e2", "/w/b.py", op = "add"))
        timeline.apply(edit(3, "e3", "/w/a.py"))
        timeline.apply(edit(4, "e4", "/w/c.py", status = "failed"))
        timeline.apply(event(5, "tool", JSONObject().put("tool_call_id", "x").put("title", "ls").put("kind", "execute").put("status", "completed").put("exit", 0)))
        timeline.apply(event(6, "turn_end", JSONObject().put("stop_reason", "end_turn")))
        val rows = timeline.snapshot()
        val first = rows[0] as ToolItem
        assertEquals(1200L, first.ms)
        assertEquals("a.py", first.diffs.single().name)
        assertEquals(0, (rows[4] as ToolItem).exit)
        assertNull((rows[4] as ToolItem).ms)
        val changes = rows.last() as ChangesItem
        assertEquals(listOf("/w/a.py", "/w/b.py"), changes.files.map { it.path }) // the failed edit changed nothing
        assertEquals(2, changes.files[0].diffs.size)
        assertEquals(2, changes.files[0].adds)
        assertEquals("add", changes.files[1].op)
        assertEquals(3, changes.adds)
        // The next turn starts clean, and one edit alone gets no summary: its own card shows it.
        timeline.apply(edit(7, "e5", "/w/a.py"))
        timeline.apply(event(8, "turn_end", JSONObject().put("stop_reason", "end_turn")))
        assertTrue(timeline.snapshot().last() is ToolItem)
    }
}
