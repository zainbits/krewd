package app.krewd.ui

import app.krewd.data.Attachment
import app.krewd.data.assignPictures
import app.krewd.data.noteQuote
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as the web's pictures.test.ts. */
class PlacedPicturesTest {
    private val a = "/home/me/outputs/1-board.png"
    private val b = "/home/me/outputs/2-start.png"

    private fun file(path: String, size: Long = 10) =
        Attachment(path.substringAfterLast('/'), path, size, if (path.endsWith(".png")) "image/png" else "application/pdf")

    /** The reply's blocks: `p(...)`, `h(...)`, pictures as [0,1], a paragraph with pictures among its lines as {...}. */
    private fun shape(text: String, vararg paths: String = arrayOf(a, b)): String {
        fun kids(n: Node) = generateSequence(n.firstChild) { it.next }.toList()
        fun show(n: Node): String = when (n) {
            is PictureBlock -> n.shows.toString().replace(" ", "")
            is PicturedParagraph -> kids(n).joinToString("", "{", "}") { show(it) }
            is Paragraph -> kids(n).joinToString("", "p(", ")") { show(it) }
            is Heading -> kids(n).joinToString("", "h(", ")") { show(it) }
            is ListItem -> kids(n).joinToString("", "-(", ")") { show(it) }
            is TableBlock -> "table"
            is FencedCodeBlock -> "code"
            is BlockQuote -> kids(n).joinToString("", ">(", ")") { show(it) }
            is Text -> n.literal
            is Code -> n.literal
            is SoftLineBreak -> " "
            else -> kids(n).joinToString("") { show(it) }
        }
        val doc = Parser.builder().extensions(listOf(TablesExtension.create())).build().parse(text)
        placePictures(doc, paths.toList()) { "plain" }
        return show(doc)
    }

    @Test fun `a path on its own line becomes the picture`() {
        assertEquals("p(Two mocks:)p(The board)[0]p(When you start)[1]p(Defaults)", shape("Two mocks:\n\n**The board**\n$a\n\n**When you start**\n`$b`\n\n**Defaults**"))
        assertEquals("[0]p(then)[1]", shape("$a\n\nthen\n\n![mock]($b)"))
        assertEquals("[0,1]", shape("$a\n$b"))
        assertEquals("{p(before)[0]p(after)}", shape("before\n~/outputs/1-board.png\nafter", a))
    }

    @Test fun `a path in a sentence keeps the text`() {
        assertEquals("{p(Board: $a)[0]p(Start: $b.)[1]}", shape("Board: $a\nStart: $b."))
        assertEquals("p(See $a for the board. It is new.)[0]p(Next)", shape("See $a for the board.\nIt is new.\n\nNext", a))
        assertEquals("h(Board $a)[0]p(text)", shape("## Board $a\n\ntext", a))
    }

    @Test fun `lists, quotes and tables`() {
        assertEquals("-(p(one: $a)[0])-(p(two)-([1]))", shape("- one: `$a`\n- two\n  - $b"))
        assertEquals("table[0]p(end)", shape("| a | b |\n|---|---|\n| x | $a |\n\nend", a))
        assertEquals(">([0])", shape("> $a", a))
    }

    @Test fun `named twice its own line wins and every picture shows once`() {
        assertEquals("p(I made $a now.)[0]", shape("I made $a now.\n\n$a", a))
        assertEquals("[0]p($a)", shape("$a\n\n$a", a))
        assertEquals("p(nothing here)[0]", shape("nothing here", a))
        assertEquals("codep(${a}x)[0]", shape("```\n$a\n```\n\n${a}x", a))
    }

    @Test fun `a turn gives each picture to the last reply that names it`() {
        val pdf = file("/home/me/outputs/plan.pdf")
        val (placed, rest) = assignPictures(
            listOf("r1" to "Drawing $a", "r2" to "Here:\n$a\n${pdf.path}\n```\ncp $b x\n```"), listOf(file(a), file(b), pdf),
        )
        assertEquals(mapOf("r2" to listOf(file(a))), placed)
        assertEquals(listOf(file(b), pdf), rest)
        assertEquals(1, assignPictures(listOf("r" to a), listOf(file(a, 50L shl 20))).second.size)
    }

    @Test fun `a note on a picture or file shows its name`() {
        assertEquals("Picture · 1-board.png", shownQuote(file(a).noteQuote()))
        assertEquals("File · plan.pdf", shownQuote(file("/home/me/outputs/plan.pdf").noteQuote()))
    }
}
