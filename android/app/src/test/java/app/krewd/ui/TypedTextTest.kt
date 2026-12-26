package app.krewd.ui

import app.krewd.data.AgentCommand
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.*
import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as the web's typed.test.ts, and the agent's commands. */
class TypedTextTest {
    /** The message's blocks: `p(...)`, `h1(...)`, lists as `ul(-(...))`, a line break as `|`, refs as {file:0}. */
    private fun shape(text: String, commands: List<AgentCommand> = emptyList()): String {
        fun kids(n: Node) = generateSequence(n.firstChild) { it.next }.toList()
        fun show(n: Node): String {
            fun all(name: String) = kids(n).joinToString("", "$name(", ")") { show(it) }
            return when (n) {
                is Paragraph -> all("p")
                is Heading -> all("h${n.level}")
                is BulletList -> all("ul")
                is OrderedList -> all("ol${n.markerStartNumber}")
                is ListItem -> all("-")
                is BlockQuote -> all(">")
                is ThematicBreak -> "hr"
                is TableBlock -> "table"
                is StrongEmphasis -> all("b")
                is Emphasis -> all("i")
                is Code -> "`${n.literal}`"
                is FencedCodeBlock -> "code<${n.info}>(${n.literal})"
                is Text -> n.literal
                is HardLineBreak -> "|"
                is RefNode -> "{${n.id}}"
                is CommandNode -> "<${n.literal}>"
                is Document -> kids(n).joinToString("") { show(it) }
                else -> error("unexpected $n")
            }
        }
        val doc = parseTyped(text)
        finishTyped(doc, commands) { "${it.kind}${it.n}.txt" }
        return show(doc)
    }

    @Test fun `Markdown shows as Markdown`() {
        assertEquals("p(b(Bold), i(it) and `code`)", shape("**Bold**, *it* and `code`"))
        assertEquals("h1(Title)p(text)", shape("# Title\ntext"))
        assertEquals("code<js>(let a\n  = 1\n)p(after)", shape("```js\nlet a\n  = 1\n```\nafter"))
        assertEquals("table", shape("| a | b |\n|---|---|\n| 1 | 2 |"))
    }

    @Test fun `lines stay the lines that were typed`() {
        assertEquals("p(one|two)p(three)", shape("one\ntwo\n\nthree"))
        assertEquals("p(b(a)|b(b))", shape("**a**\n**b**"))
        assertEquals("p(if x:|    go())p(    stop())", shape("if x:\n    go()\n\n\tstop()"))
        assertEquals("p(C:\\dir\\|next)", shape("C:\\dir\\\nnext"))
    }

    @Test fun `a line under a list or a quote is its own`() {
        assertEquals("ul(-(p(a))-(p(b)))p(then this)", shape("- a\n- b\nthen this"))
        assertEquals(">(p(they said))p(my answer)", shape("> they said\nmy answer"))
        assertEquals("ul(-(p(a|more)ul(-(p(in))))-(p(b)))", shape("- a\n  more\n  - in\n- b"))
        assertEquals("ul(-(p(a)ul(-(p(in)))))", shape("    - a\n      - in"))
        assertEquals("p(Rest:)ol5(-(p(five))-(p(six)))", shape("Rest:\n5. five\n6. six"))
    }

    @Test fun `nothing typed turns into something else or vanishes`() {
        assertEquals("p(a line)hrp(next)", shape("a line\n---\nnext"))
        assertEquals("p(a)p(===)", shape("a\n==="))
        assertEquals("p([note]: call back)", shape("[note]: call back"))
        assertEquals("p(#)", shape("#"))
        assertEquals("p(<div>|  <b>x</b>|</div>)", shape("<div>\n  <b>x</b>\n</div>"))
        assertEquals("p(use <b>this</b>)", shape("use <b>this</b>"))
    }

    @Test fun `files and chats show where they were placed`() {
        assertEquals("p(see {file:0} and b({chat:1})|{file:1})", shape("see [[file:0]] and **[[chat:1]]**\n[[file:1]]"))
        assertEquals("ul(-(p({file:0})))", shape("- [[file:0]]"))
        assertEquals("code<>(cat file0.txt\n)p({file:0})", shape("```\ncat [[file:0]]\n```"))
    }

    @Test fun `the agent's commands keep their pill`() {
        val commands = listOf("compact", "\$my_skill").map { AgentCommand(it, "", null) }
        assertEquals("p(<${commands[0].label}> now, not /compact)", shape("/compact now, not /compact", commands))
        assertEquals("p(use <${commands[1].label}>, b(<${commands[1].label}>))", shape("use \$my_skill, **\$my_skill**", commands))
        assertEquals("p(b(so) /compact)", shape("**so** /compact", commands))
    }
}
