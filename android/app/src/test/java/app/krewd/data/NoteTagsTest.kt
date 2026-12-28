package app.krewd.data

import org.commonmark.node.Paragraph
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The notes' numbers in a reply. The same cases as the web's noteTags.test.ts. */
class NoteTagsTest {
    private fun at(text: String, count: Int = 3) = noteTags(text, count).map { "${text.substring(it.start, it.end)}=${it.notes.joinToString("+")}" }

    @Test
    fun aReplyNamesNotesByTheirNumber() {
        assertEquals(listOf("[1]=1", "[3]=3"), at("[1] and [3] Agreed."))
        assertEquals(listOf("[1, 2]=1+2", "[1]=1", "[3]=3"), at("Both [1, 2] and [1][3]."))
        assertEquals(listOf("[2]=2"), at("([2])"))
    }

    @Test
    fun otherBracketsStayAsTheyAre() {
        assertEquals(emptyList<String>(), at("list[1], f(x)[2], grid[0][1], [4], [0], [x], [ 1 ], [1, 9]"))
        assertEquals(emptyList<String>(), at("[1]", 0))
    }

    @Test
    fun theParserKeepsANumberInOneText() {
        val p = Parser.builder().build().parse("See [1] and [2, 3].").firstChild as Paragraph
        val texts = generateSequence(p.firstChild) { it.next }.map { (it as Text).literal }.toList()
        assertEquals(listOf("[1]=1", "[2, 3]=2+3"), texts.flatMap { at(it) })
    }

    @Test
    fun theNotesAreThoseOfTheMessageBeforeTheReply() {
        val t = NotedTurn<String>()
        t.joined("a", 2); assertEquals("a", t.now)
        t.replied(); t.joined("b", 0); assertEquals("a", t.now) // steered in, without notes
        t.joined("c", 1); assertEquals("c", t.now)
        t.replied(); t.ended(); assertEquals("c", t.now) // what the agent adds by itself
        t.joined("d", 0); assertNull(t.now)
        t.ended(); t.joined("e", 1); t.joined("f", 1); assertNull(t.now) // ran together
        t.replied(); t.joined("g", 1); assertEquals("g", t.now)
    }

    @Test
    fun aQueuedMessageCountsFromWhenTheAgentGetsIt() {
        val t = Timeline()
        var seq = 0L
        fun ev(kind: String, payload: String) = t.apply(Event(++seq, "c", kind, JSONObject(payload), ""))
        fun answers(id: String) = t.snapshot().filterIsInstance<TextItem>().first { it.key == "text-$id" }.noted?.notes?.map { it.note }
        ev("user", """{"text":"go"}"""); ev("text", """{"message_id":"r1","text":"Working"}""")
        ev("user", """{"text":"","message_id":"m1","notes":[{"quote":"q","note":"n"}]}""")
        ev("text", """{"message_id":"r2","text":"still"}""")
        assertNull(answers("r2"))
        ev("turn_end", "{}"); ev("message", """{"id":"m1","state":"delivered"}"""); ev("text", """{"message_id":"r3","text":"[1] yes"}""")
        assertEquals(listOf("n"), answers("r3"))
    }
}
