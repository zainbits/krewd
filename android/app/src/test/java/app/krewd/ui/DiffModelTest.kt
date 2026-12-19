package app.krewd.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DiffModelTest {
    private val engine = TextMateHighlighter { name -> File("src/main/assets/grammars", name).takeIf { it.isFile }?.inputStream() }

    private fun DiffRows.line(row: Int) = text.substring(start[row], end[row])
    private fun DiffRows.marked(): List<String> = (0 until marks.size step 2).map { text.substring(marks[it], marks[it + 1]) }

    @Test
    fun rowsNumbersAndTheGapBeforeAHunk() {
        val rows = parseDiff("@@ -27,4 +27,5 @@\n line_27 = 27\n-line_28 = 28\n+line_28 = 280\n+extra = 1\n line_29 = 29\n\n")
        assertEquals(6, rows.size)
        assertEquals("⋯ 26 unchanged lines", rows.line(0))
        assertArrayEquals(byteArrayOf(ROW_GAP, ROW_CTX, ROW_DEL, ROW_ADD, ROW_ADD, ROW_CTX), rows.kind)
        assertArrayEquals(intArrayOf(0, 27, 28, 0, 0, 29), rows.oldNo)
        assertArrayEquals(intArrayOf(0, 27, 0, 28, 29, 30), rows.newNo)
        assertEquals(listOf(0, 27, 28, 28, 29, 30), (0 until rows.size).map(rows::numberOf))
        assertEquals(30, rows.maxNo)
        assertEquals("line_28 = 280", rows.line(3))
        assertEquals(rows.text.lines().size, rows.size)
    }

    @Test
    fun hunksWithoutAPlaceHaveNoNumbersAndTheGapBetweenTwoHunksIsCounted() {
        val bare = parseDiff("@@ @@\n-a\n+b\n@@ @@\n c")
        assertArrayEquals(byteArrayOf(ROW_DEL, ROW_ADD, ROW_GAP, ROW_CTX), bare.kind)
        assertEquals("⋯", bare.line(2))
        assertEquals(0, bare.maxNo)
        assertArrayEquals(intArrayOf(0, 0, 1, 1), bare.hunk)
        val two = parseDiff("@@ -1,2 +1,2 @@\n a\n-b\n+B\n@@ -10,1 +10,1 @@\n-x\n+y")
        assertEquals("⋯ 7 unchanged lines", two.line(3)) // lines 3 to 9
        val newFile = parseDiff("@@ -1,0 +1,2 @@\n+hello\n+world")
        assertArrayEquals(byteArrayOf(ROW_ADD, ROW_ADD), newFile.kind)
        assertArrayEquals(intArrayOf(1, 2), newFile.newNo)
        assertEquals(0, parseDiff("").size)
        assertEquals(0, parseDiff("not a patch\nat all").size)
    }

    @Test
    fun emptyLinesAndWideLinesAreKept() {
        val rows = parseDiff("@@ -1,3 +1,3 @@\n \n-\told\n+\t漢字\n ")
        assertEquals(4, rows.size)
        assertEquals("", rows.line(0))
        assertEquals("", rows.line(3))
        assertEquals(12, rows.maxCols) // a tab is 8 cells, each wide character 2
    }

    @Test
    fun changedWordsOfLinesReplacedOneForOne() {
        val one = parseDiff("@@ @@\n-    paths: list[str] = []\n+    diffs: list[dict[str, Any]] = []")
        assertEquals("paths", one.marked().first())
        assertEquals("only the words that changed", "diffs dict[ , Any]".filter { it != ' ' }.toSet(), one.marked().drop(1).joinToString("").filter { it != ' ' }.toSet())
        assertTrue(one.marked().none { it.contains("list") || it.contains("=") })
        val word = parseDiff("@@ @@\n-    return foo(bar)\n+    return foo(baz)")
        assertEquals(listOf("bar", "baz"), word.marked())
        val added = parseDiff("@@ @@\n-call(a)\n+call(a, b)")
        assertEquals(listOf(", b"), added.marked())
        // Rewritten lines, and runs of different length, are not paired.
        assertEquals(emptyList<String>(), parseDiff("@@ @@\n-alpha beta\n+something else entirely").marked())
        assertEquals(emptyList<String>(), parseDiff("@@ @@\n-a = 1\n+a = 2\n+b = 3").marked())
        // Two lines replaced by two: first with first, second with second.
        val two = parseDiff("@@ @@\n-x = 1\n-y = 1\n+x = 2\n+y = 3")
        assertEquals(listOf("1", "2", "1", "3"), two.marked())
    }

    @Test
    fun coloursComeFromEachSideAsContinuousCode() {
        // The middle of a multi-line string: coloured as a string only because its hunk's side is read as one text.
        val patch = "@@ -1,4 +1,4 @@\n text = \"\"\"\n-old words here\n+new words here\n \"\"\"\n x = 1"
        val rows = parseDiff(patch)
        val spans = diffSpans(engine, rows, "source.python", dark = true)
        assertNotNull(spans)
        fun colourAt(row: Int, col: Int): Int? {
            val at = rows.start[row] + col
            for (i in 0 until spans!!.size step 4) if (spans[i] <= at && at < spans[i + 1]) return spans[i + 2]
            return null
        }
        val string = colourAt(0, 8) // the opening quotes
        assertNotNull(string)
        assertEquals("the removed line is inside the string", string, colourAt(1, 2))
        assertEquals("the added line is inside the string", string, colourAt(2, 2))
        assertTrue("code after the string is not string coloured", colourAt(4, 4) != string)
        for (i in 0 until spans!!.size step 4) {
            assertTrue(spans[i] < spans[i + 1] && spans[i + 1] <= rows.text.length)
            val row = (0 until rows.size).first { rows.start[it] <= spans[i] && spans[i] <= rows.end[it] }
            assertTrue("a span stays inside its row", spans[i + 1] <= rows.end[row])
        }
    }

    @Test
    fun aSideNothingIsDrawnFromIsSkippedAndUnknownLanguagesStayPlain() {
        val deletes = parseDiff("@@ -1,3 +1,1 @@\n a = 1\n-b = 2\n-c = 3")
        val calls = ArrayList<String>()
        val counting = TextMateHighlighter { name -> calls.add(name); File("src/main/assets/grammars", name).takeIf { it.isFile }?.inputStream() }
        val spans = diffSpans(counting, deletes, "source.python", dark = false)
        assertTrue(spans!!.isNotEmpty())
        assertTrue("the unchanged line is coloured from the old side", (0 until spans.size step 4).any { spans[it] < deletes.end[0] })
        assertNull(diffSpans(engine, deletes, "source.nothing", dark = false))
        assertEquals("source.python", CodeLanguages.scopeFor("hub.py"))
        assertEquals("source.kotlin", CodeLanguages.scopeFor("build.gradle.kts"))
        assertEquals("source.dockerfile", CodeLanguages.scopeFor("Dockerfile"))
        assertNull(CodeLanguages.scopeFor("notes.txt"))
    }

    @Test
    fun aLargeChangeIsParsedAndColouredQuickly() {
        val patch = buildString {
            append("@@ -1,600 +1,600 @@")
            for (i in 0 until 400) append("\n     val value$i = compute($i) // line $i")
            for (i in 0 until 200) append("\n-    val old$i = \"text $i\"\n+    val new$i = \"text ${i + 1}\"")
        }
        engine.highlight("val warm = 1", "source.kotlin", true) // the grammar's first use compiles it
        val started = System.nanoTime()
        val rows = parseDiff(patch)
        val parsed = System.nanoTime()
        val spans = diffSpans(engine, rows, "source.kotlin", dark = true)
        val coloured = System.nanoTime()
        assertEquals(800, rows.size)
        assertEquals(800, rows.marks.size / 2) // two changed words in each of the 400 replaced lines
        assertTrue(spans!!.size > 800)
        println("diff of 800 lines: parsed in ${(parsed - started) / 1_000_000} ms, coloured in ${(coloured - parsed) / 1_000_000} ms")
        assertTrue("parsing is a small part of a frame's worth of work", (parsed - started) < 200_000_000)
    }
}
