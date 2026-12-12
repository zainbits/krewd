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
    fun `a sent text splits into text and refs, and reads with names`() {
        assertEquals(
            listOf(Refs.Seg.Text("see "), Refs.Seg.Ref("file", 0), Refs.Seg.Text(" in "), Refs.Seg.Ref("chat", 1), Refs.Seg.Text("!")),
            Refs.segments("see [[file:0]] in [[chat:1]]!"),
        )
        assertEquals("see shot.png in Trip", Refs.plain("see [[file:0]] in [[chat:1]]", listOf("shot.png"), listOf(ChatRef(a, "Phone"), ChatRef(b, "Trip"))))
        assertEquals("", Refs.words("${Refs.chatToken(a)}  ${Refs.fileToken(3)}"))
    }
}
