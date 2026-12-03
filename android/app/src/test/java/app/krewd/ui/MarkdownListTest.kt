package app.krewd.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownListTest {
    private fun ids(text: String) = markdownBlocks(text).map { it.first }

    @Test
    fun listContinuedUnderLabelStaysAList() {
        val text = "**networking.md**\n1. One\n2. Two\n\n**data.md**\n5. Five\n6. Six"
        assertEquals(listOf("b0", "b1.0", "b1.1", "b2", "b3.0", "b3.1"), ids(text))
    }

    @Test
    fun nestedItemsTakeTheirOwnIds() {
        val text = "Intro\n\n1. **One**\n   - Pay\n   - Why\n     - deeper\n\n   Middle\n\n   - Link\n2. Two\n   - Pay"
        assertEquals(
            listOf("b0", "b1.0", "b1.0.0", "b1.0.1", "b1.0.1.0", "b1.0.2", "b1.1", "b1.1.0"),
            ids(text),
        )
    }

    @Test
    fun tableBodyRowsTakeTheirOwnIds() {
        val text = "Jobs\n\n| Company | Pay |\n| --- | --- |\n| OpenAI | top |\n| Kraken | 130k |"
        assertEquals(listOf("b0", "b1", "b1.0", "b1.1"), ids(text))
    }

    @Test
    fun tableRowQuoteCarriesTheHead() {
        val table = org.commonmark.parser.Parser.builder()
            .extensions(listOf(org.commonmark.ext.gfm.tables.TablesExtension.create())).build()
            .parse("| Company | Pay |\n| --- | --- |\n| **OpenAI** | a\\|b |\n| Kraken | 130k |").firstChild as org.commonmark.ext.gfm.tables.TableBlock
        val body = table.lastChild.firstChild as org.commonmark.ext.gfm.tables.TableRow
        val quote = tableRowQuote(table, body)
        assertEquals("| Company | Pay |\n| --- | --- |\n| OpenAI | a\\|b |", quote)
        assertEquals("Company · Pay\nOpenAI · a|b", shownQuote(quote))
        assertEquals("plain words here", shownQuote("plain\n words   here"))
    }

    @Test
    fun lazyLineInsideListIsNotALabel() {
        assertEquals("1. a\nmore\n2. b", listBreaks("1. a\nmore\n2. b"))
    }

    @Test
    fun codeFenceIsLeftAlone() {
        val text = "```\nlabel\n5. not a list\n```"
        assertEquals(text, listBreaks(text))
    }

    @Test
    fun indentedContinuationIsLeftAlone() {
        assertEquals("- item\n  text\n  3. sub", listBreaks("- item\n  text\n  3. sub"))
    }
}
