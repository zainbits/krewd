package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RefsTest {
    private val a = "8f9a1c2e-0000-4000-8000-000000000001"
    private val b = "8f9a1c2e-0000-4000-8000-000000000002"

    @Test
    fun `a draft goes out with refs by position in the lists sent with it`() {
        val files = listOf(PendingFile(3, "notes.txt", 1), PendingFile(7, "shot.png", 2))
        val chats = listOf(ChatRef(a, "Phone"), ChatRef(b, "Trip"))
        val text = "check ${Refs.chatToken(b)} and ${Refs.fileToken(7)} then ${Refs.chatToken(a)} ${Refs.fileToken(99)} "
        assertEquals("check [[chat:1]] and [[file:1]] then [[chat:0]]", Refs.outgoing(text, files, chats))
    }

    @Test
    fun `files go in at the caret, spaced from the words around them`() {
        assert(Refs.insert("this shows", 4, listOf(Refs.fileToken(3), Refs.fileToken(4))) == ("this [[file:L3]] [[file:L4]]  shows" to 29))
        assertEquals("[[file:L3]] " to 12, Refs.insert("", 9, listOf(Refs.fileToken(3))))
        assertEquals(setOf(3L), Refs.fileIds("a ${Refs.fileToken(3)} ${Refs.chatToken(a)}"))
    }

    @Test
    fun `a sent text splits into text and refs, and reads with names`() {
        assertEquals(
            listOf(Refs.Seg.Text("see "), Refs.Seg.Ref("file", 0), Refs.Seg.Text(" in "), Refs.Seg.Ref("chat", 1), Refs.Seg.Text("!")),
            Refs.segments("see [[file:0]] in [[chat:1]]!"),
        )
        assertEquals("see shot.png in Trip", Refs.plain("see [[file:0]] in [[chat:1]]", listOf("shot.png"), listOf(ChatRef(a, "Phone"), ChatRef(b, "Trip"))))
        assertEquals("", Refs.words("${Refs.chatToken(a)}  ${Refs.fileToken(3)}"))
    }

    @Test
    fun `a sent message opens as a draft and goes out the same`() {
        val chats = listOf(ChatRef(a, "Phone"), ChatRef(b, "Trip"))
        val files = listOf(5L, 6L, 9L).map { PendingFile(it, "f$it", 1, uploadId = "/f$it") }
        val (text, notes) = Refs.incoming("see [[file:1]] in [[chat:0]]", files.map { it.localId }, chats, listOf("this [[file:0]]", ""))
        assertEquals("see [[file:L6]] in [[chat:$a]] [[file:L9]] [[chat:$b]] ", text)
        assertEquals(listOf("this [[file:L5]]", ""), notes)
        assertEquals("see [[file:1]] in [[chat:0]] [[file:2]] [[chat:1]]", Refs.outgoing(text, files, chats))
        assertEquals("this [[file:0]]", Refs.outgoing(notes[0], files, chats))
    }
}
