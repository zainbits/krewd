package app.krewd.ui

import app.krewd.data.Attachment
import app.krewd.data.FileLook
import app.krewd.data.arrangeFiles
import app.krewd.data.assignFiles
import app.krewd.data.clock
import app.krewd.data.FileAbout
import app.krewd.data.fileWords
import app.krewd.data.look
import app.krewd.data.noteQuote
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as the web's handed.test.ts. */
class PlacedFilesTest {
    private val a = "/home/me/outputs/1-board.png"
    private val b = "/home/me/outputs/2-start.png"

    private val parser = Parser.builder().extensions(listOf(TablesExtension.create())).build()

    private fun file(path: String, size: Long = 10) =
        Attachment(path.substringAfterLast('/'), path, size, if (path.endsWith(".png")) "image/png" else "application/pdf")

    /** The reply's blocks: `p(...)`, `h(...)`, previews as [0,1], a paragraph with previews among its lines as {...}. */
    private fun shape(text: String, vararg paths: String = arrayOf(a, b), links: Boolean = false): String {
        fun kids(n: Node) = generateSequence(n.firstChild) { it.next }.toList()
        fun show(n: Node): String = when (n) {
            is FileBlock -> n.shows.toString().replace(" ", "")
            is FiledParagraph -> kids(n).joinToString("", "{", "}") { show(it) }
            is Paragraph -> kids(n).joinToString("", "p(", ")") { show(it) }
            is Heading -> kids(n).joinToString("", "h(", ")") { show(it) }
            is ListItem -> kids(n).joinToString("", "-(", ")") { show(it) }
            is TableBlock -> "table"
            is FencedCodeBlock -> "code"
            is BlockQuote -> kids(n).joinToString("", ">(", ")") { show(it) }
            is Text -> n.literal
            is Code -> n.literal
            is SoftLineBreak -> " "
            is IndentedCodeBlock -> "code"
            is Link -> kids(n).joinToString("", "<", "|${n.destination.substringAfterLast('/')}>") { show(it) }
            else -> kids(n).joinToString("") { show(it) }
        }
        val doc = parser.parse(text)
        if (links) linkFiles(doc, paths.toList()) else placeFiles(doc, paths.toList()) { "plain" }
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

    @Test fun `previews in a row are one group`() {
        assertEquals("p(Done:)[0,1]p(end)", shape("Done:\n\n$a\n\n`$b`\n\nend"))
        assertEquals("p(See $a)[0,1]", shape("See $a\n\n$b"))
    }

    @Test fun `blocks after previews keep their numbers`() {
        fun parts(text: String, vararg paths: String) = parser.parse(text).also { d -> placeFiles(d, paths.toList()) { "plain" } }
            .let { d -> generateSequence(d.firstChild) { it.next }.sumOf { (it as? FileBlock)?.parts ?: 1 } }
        assertEquals(4, parts("Done:\n\n$a\n\n`$b`\n\nend", a, b))
        assertEquals(2, parts("See $a\n\n$b", a, b))
        assertEquals(3, parts("Made:\n\n- $a\n- $b\n\nend", a, b))
        assertEquals(1, parts("- the plan: /home/me/outputs/p.pdf\n- the app, /home/me/outputs/q.apk, is new", "/home/me/outputs/p.pdf", "/home/me/outputs/q.apk"))
    }

    @Test fun `a list of files is one group`() {
        val (p, q) = "/home/me/outputs/plan.pdf" to "/home/me/outputs/app.apk"
        assertEquals("p(Made:)[0,1]p(end)", shape("Made:\n\n- $p\n- `$q`\n\nend", p, q))
        assertEquals("-(p(the plan: $p))-(p(the app, $q, is new))[0,1]", shape("- the plan: $p\n- the app, $q, is new", p, q))
        assertEquals("-(p(light: $a)[0])-(p(dark: $b)[1])", shape("- light: $a\n- dark: $b"))
        assertEquals("-(p(the plan: $p)[0])-(p(nothing))", shape("- the plan: $p\n- nothing", p))
    }

    @Test fun `other mentions are links that open the file`() {
        assertEquals("p(See <$a|1-board.png>, <$b|2-start.png> and <~/outputs/2-start.png|2-start.png>.)", shape("See $a, `$b` and ~/outputs/2-start.png.", links = true))
        assertEquals("p(open $a <x|2-start.png>)code", shape("`open $a` [x]($b)\n\n    $a", links = true))
    }

    @Test fun `what a group shows, and where`() {
        assertEquals("Picture Video Pdf Page Text Text Sound App File File File File",
            listOf("a.png", "a.mp4", "a.pdf", "a.html", "a.md", "a.csv", "a.mp3", "a.apk", "a.dmg", "a.xlsx", "a.zip", "a").joinToString(" ") { Attachment(it, "/$it", 1, "").look.name })
        assertEquals(FileLook.File, file("/a.png", 50L shl 20).look)
        fun show(looks: String) = arrangeFiles(looks.map { mapOf('v' to FileLook.Video, 'a' to FileLook.App, 's' to FileLook.Sound).getValue(it) })
            .run { listOf(if (rowsFirst) "first" else "", rows.joinToString(","), large ?: "", tiles.joinToString(","), more).joinToString("|") }
        assertEquals("||0||0", show("v"))
        assertEquals("|||0,1|0", show("vv"))
        assertEquals("||0|1,2|0", show("vvv"))
        assertEquals("|||0,1,2,3,4,5|0", show("vvvvvv"))
        assertEquals("||0|1,2,3|4", show("vvvvvvvv"))
        assertEquals("first|0||1,2|0", show("avv"))
        assertEquals("|1,2|0||0", show("vas"))
        assertEquals("first|0,1,2,3,4|||0", show("aaaaa"))
        assertEquals("first|0,1,2,3|||3", show("aaaaaaa"))
    }

    @Test fun `the line under a name`() {
        fun words(name: String, about: FileAbout?) = fileWords(Attachment(name, "/$name", 2048, ""), about)
        assertEquals("Video · 0:42 · 9.3 MB", words("a.mp4", FileAbout(9_700_000, "1", seconds = 41.6)))
        assertEquals("PDF · 1 page · 2 KB", words("a.pdf", FileAbout(2048, "1", pages = 1)))
        assertEquals("Markdown · 2 KB", words("a.md", null))
        assertEquals("Web page · 2 KB", words("a.html", FileAbout(2048, "1")))
        assertEquals("ZIP · 12 files · 2 KB", words("a.zip", FileAbout(2048, "1", entries = 12)))
        assertEquals(listOf("0:00", "1:00", "12:34", "1:02:09"), listOf(0.0, 59.6, 754.0, 3729.0).map(::clock))
    }

    @Test fun `a turn gives each file to the last reply that names it, and says which each names`() {
        val pdf = file("/home/me/outputs/plan.pdf")
        val files = assignFiles(listOf("r1" to "Drawing $a", "r2" to "Here:\n$a\n${pdf.path}\n```\ncp $b x\n```"), listOf(file(a), file(b), pdf))
        assertEquals(mapOf("r2" to listOf(file(a), pdf)), files.placed)
        assertEquals(mapOf("r1" to listOf(file(a)), "r2" to listOf(file(a), pdf)), files.named)
        assertEquals(listOf(file(b)), files.rest)
    }

    @Test fun `a note on a picture or file shows its name`() {
        assertEquals("Picture · 1-board.png", shownQuote(file(a).noteQuote()))
        assertEquals("File · plan.pdf", shownQuote(file("/home/me/outputs/plan.pdf").noteQuote()))
    }
}
