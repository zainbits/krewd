package app.krewd.ui

/*
 * A file change as rows to draw (DiffView.kt). The server sends the change as unified hunks (docs/api.md, Tool
 * calls), so nothing is diffed on the phone: [parseDiff] splits the lines once, numbers them and marks the words
 * that changed inside a line that was replaced by one other line.
 *
 * Syntax colours come from the same TextMate engine as code blocks (CodeHighlight.kt). A diff line alone cannot be
 * coloured right (a line inside a multi-line string would look like code), so each hunk is coloured as two pieces of
 * continuous code, like editors do: its new side (unchanged and added lines) and its old side (unchanged and removed
 * lines); [diffSpans] maps the colours back to the rows. A side nothing is drawn from is skipped.
 */

internal const val ROW_CTX: Byte = 0
internal const val ROW_ADD: Byte = 1
internal const val ROW_DEL: Byte = 2
/** A line between hunks that says how many unchanged lines lie there. */
internal const val ROW_GAP: Byte = 3

/** Rows of one file change. Offsets are into [text] (the rows joined by line breaks); a row's [end] is before its break. */
internal class DiffRows(
    val text: String,
    val kind: ByteArray,
    val start: IntArray,
    val end: IntArray,
    /** The row's line number in the old and new file; 0 when it has none there or the place is not known. */
    val oldNo: IntArray,
    val newNo: IntArray,
    /** The hunk each row belongs to (a gap row belongs to the hunk it stands before). */
    val hunk: IntArray,
    /** Changed words inside replaced lines, as [start, end) pairs of offsets into [text]. */
    val marks: IntArray,
    /** The widest row in character cells (tabs as 8, wide characters as 2), for the layout that scrolls sideways. */
    val maxCols: Int,
) {
    val size: Int get() = kind.size
    /** The biggest line number shown, 0 when no row has one. */
    val maxNo: Int = (0 until kind.size).maxOfOrNull { numberOf(it) } ?: 0

    /** The one number a row shows: where the line is now, or where it was for a removed line. */
    fun numberOf(row: Int): Int = if (kind[row] == ROW_DEL) oldNo[row] else newNo[row]
}

private val HEADER = Regex("^@@(?: -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))?)? @@")

/** At most this many removed lines are paired with the added lines after them to find the changed words. */
private const val MAX_PAIRED_LINES = 40

/**
 * Parsed changes by their patch, newest [ROWS_KEPT]: a change scrolled away and back, or shown again full screen,
 * is not split a second time.
 */
internal object DiffRowsCache {
    private const val ROWS_KEPT = 48
    private val kept = object : LinkedHashMap<String, DiffRows>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DiffRows>) = size > ROWS_KEPT
    }

    fun rows(patch: String): DiffRows = synchronized(kept) { kept[patch] } ?: parseDiff(patch).also { synchronized(kept) { kept[patch] = it } }
}

internal fun parseDiff(patch: String): DiffRows {
    val text = StringBuilder(patch.length)
    val kinds = ArrayList<Byte>()
    val starts = IntGrow()
    val ends = IntGrow()
    val olds = IntGrow()
    val news = IntGrow()
    val hunks = IntGrow()
    var hunk = -1
    var oldNo = 0
    var newNo = 0
    var nextNew = 1 // the new file's line after the last hunk, to count the lines between hunks
    var maxCols = 0

    fun row(kind: Byte, line: CharSequence, old: Int, new: Int) {
        if (kinds.isNotEmpty()) text.append('\n')
        starts.add(text.length)
        text.append(line)
        ends.add(text.length)
        kinds.add(kind)
        olds.add(old)
        news.add(new)
        hunks.add(hunk)
        if (kind != ROW_GAP) maxCols = maxOf(maxCols, cols(line))
    }

    var at = 0
    while (at <= patch.length) {
        val nl = patch.indexOf('\n', at).let { if (it < 0) patch.length else it }
        if (nl > at) {
            when (patch[at]) {
                '@' -> {
                    hunk++
                    val m = HEADER.find(patch.substring(at, nl))
                    val numbered = m != null && m.groupValues[1].isNotEmpty()
                    if (numbered) {
                        oldNo = m!!.groupValues[1].toIntOrNull() ?: 0
                        newNo = m.groupValues[3].toIntOrNull() ?: 0
                        val between = newNo - nextNew
                        if (between > 0 && newNo > 0) row(ROW_GAP, "⋯ $between unchanged ${if (between == 1) "line" else "lines"}", 0, 0)
                    } else {
                        oldNo = 0
                        newNo = 0
                        if (hunk > 0) row(ROW_GAP, "⋯", 0, 0)
                    }
                }
                ' ' -> if (hunk >= 0) {
                    row(ROW_CTX, patch.subSequence(at + 1, nl), oldNo, newNo)
                    if (oldNo > 0) oldNo++
                    if (newNo > 0) { newNo++; nextNew = newNo }
                }
                '-' -> if (hunk >= 0) {
                    row(ROW_DEL, patch.subSequence(at + 1, nl), oldNo, 0)
                    if (oldNo > 0) oldNo++
                }
                '+' -> if (hunk >= 0) {
                    row(ROW_ADD, patch.subSequence(at + 1, nl), 0, newNo)
                    if (newNo > 0) { newNo++; nextNew = newNo }
                }
            }
        }
        at = nl + 1
    }
    val kind = ByteArray(kinds.size) { kinds[it] }
    val start = starts.toArray()
    val end = ends.toArray()
    return DiffRows(text.toString(), kind, start, end, olds.toArray(), news.toArray(), hunks.toArray(), wordMarks(text, kind, start, end), maxCols)
}

/** A line's width in character cells, close enough to size the sideways layout. */
private fun cols(line: CharSequence): Int {
    var n = 0
    for (c in line) n += when {
        c == '\t' -> 8
        c.code >= 0x1100 && (c.code <= 0x115F || c.code in 0x2E80..0xA4CF || c.code in 0xAC00..0xD7A3 || c.code in 0xF900..0xFAFF || c.code in 0xFE30..0xFE4F || c.code in 0xFF00..0xFF60 || c.code in 0xFFE0..0xFFE6) -> 2
        else -> 1
    }
    return n
}

/**
 * The changed words of lines that were replaced one for one: where a run of removed lines is followed by as many
 * added lines, each pair is compared word by word (longest common subsequence of its words, spaces and signs) and
 * what only one of the two has is marked. Pairs with little in common were rewritten, not edited, and get no marks.
 */
private fun wordMarks(text: CharSequence, kind: ByteArray, start: IntArray, end: IntArray): IntArray {
    val out = IntGrow()
    val budget = intArrayOf(MAX_WORD_CELLS)
    var i = 0
    while (i < kind.size) {
        if (kind[i] != ROW_DEL) { i++; continue }
        var dels = 0
        while (i + dels < kind.size && kind[i + dels] == ROW_DEL) dels++
        var adds = 0
        while (i + dels + adds < kind.size && kind[i + dels + adds] == ROW_ADD) adds++
        if (dels == adds && dels <= MAX_PAIRED_LINES) {
            for (k in 0 until dels) markPair(text, start[i + k], end[i + k], start[i + dels + k], end[i + dels + k], out, budget)
        }
        i += dels + adds
    }
    return out.toArray()
}

/** Table cells the word comparison may fill for one change (a pair of 40-word lines takes 1,600). */
private const val MAX_WORD_CELLS = 600_000

private fun wordChar(c: Char) = c.isLetterOrDigit() || c == '_'

/** Where the words of [from, to) start: a word, a run of spaces, or one other character each; the last entry is [to]. */
private fun words(text: CharSequence, from: Int, to: Int): IntArray {
    val out = IntGrow(32)
    var i = from
    while (i < to) {
        out.add(i)
        val c = text[i]
        when {
            wordChar(c) -> while (i < to && wordChar(text[i])) i++
            c == ' ' || c == '\t' -> while (i < to && (text[i] == ' ' || text[i] == '\t')) i++
            else -> i++
        }
    }
    out.add(to)
    return out.toArray()
}

private fun sameWord(text: CharSequence, a: Int, aEnd: Int, b: Int, bEnd: Int): Boolean {
    if (aEnd - a != bEnd - b) return false
    for (k in 0 until aEnd - a) if (text[a + k] != text[b + k]) return false
    return true
}

private fun markPair(text: CharSequence, a0: Int, a1: Int, b0: Int, b1: Int, out: IntGrow, budget: IntArray) {
    if (a1 == a0 || b1 == b0) return
    val a = words(text, a0, a1)
    val b = words(text, b0, b1)
    val n = a.size - 1
    val m = b.size - 1
    if (n.toLong() * m > budget[0]) return
    budget[0] -= n * m
    // lcs[i][j]: the longest common run of words of a[i..] and b[j..].
    val width = m + 1
    val lcs = IntArray((n + 1) * width)
    for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
        lcs[i * width + j] = if (sameWord(text, a[i], a[i + 1], b[j], b[j + 1])) lcs[(i + 1) * width + j + 1] + 1
        else maxOf(lcs[(i + 1) * width + j], lcs[i * width + j + 1])
    }
    val marksA = IntGrow(8)
    val marksB = IntGrow(8)
    var shared = 0 // characters both lines have, spaces aside
    var i = 0
    var j = 0
    while (i < n || j < m) {
        when {
            i < n && j < m && sameWord(text, a[i], a[i + 1], b[j], b[j + 1]) -> {
                if (text[a[i]] != ' ' && text[a[i]] != '\t') shared += a[i + 1] - a[i]
                i++; j++
            }
            j < m && (i == n || lcs[i * width + j + 1] >= lcs[(i + 1) * width + j]) -> { span(marksB, b[j], b[j + 1]); j++ }
            else -> { span(marksA, a[i], a[i + 1]); i++ }
        }
    }
    fun inked(from: Int, to: Int): Int { var c = 0; for (k in from until to) if (text[k] != ' ' && text[k] != '\t') c++; return c }
    if (shared * 3 < maxOf(inked(a0, a1), inked(b0, b1))) return
    for (k in 0 until marksA.size) out.add(marksA[k])
    for (k in 0 until marksB.size) out.add(marksB[k])
}

/** Adds [from, to) to the pairs in [marks], joined to the last pair when it continues it. */
private fun span(marks: IntGrow, from: Int, to: Int) {
    if (marks.size >= 2 && marks[marks.size - 1] == from) marks.set(marks.size - 1, to) else { marks.add(from); marks.add(to) }
}

internal class IntGrow(initial: Int = 64) {
    private var data = IntArray(initial)
    var size = 0
        private set
    fun add(value: Int) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = value
    }
    operator fun get(i: Int) = data[i]
    fun set(i: Int, value: Int) { data[i] = value }
    fun toArray(): IntArray = data.copyOf(size)
}

/**
 * Syntax colours for [rows] as [start, end, argb, flags] quadruples of offsets into its text (the format of
 * [Highlighted]), or null when [scope] has no grammar. Runs on the highlighter's own thread.
 */
internal fun diffSpans(engine: TextMateHighlighter, rows: DiffRows, scope: String, dark: Boolean, active: () -> Boolean = { true }): IntArray? {
    val out = IntGrow(256)
    val side = StringBuilder()
    var known = false
    var from = 0
    while (from < rows.size) {
        val hunk = rows.hunk[from]
        var to = from
        var adds = false
        var dels = false
        while (to < rows.size && rows.hunk[to] == hunk) {
            if (rows.kind[to] == ROW_ADD) adds = true
            if (rows.kind[to] == ROW_DEL) dels = true
            to++
        }
        // The new side colours unchanged and added lines. The old side colours removed lines, and the unchanged
        // ones too when nothing was added (then the new side is not needed at all).
        for (old in booleanArrayOf(false, true)) {
            if (old && !dels) continue
            if (!old && dels && !adds) continue
            if (!active()) return if (known) out.toArray() else null
            side.setLength(0)
            val lines = IntGrow()
            val lineRows = IntGrow()
            for (r in from until to) {
                val k = rows.kind[r]
                if (k == ROW_GAP || k == (if (old) ROW_ADD else ROW_DEL)) continue
                if (lines.size > 0) side.append('\n')
                lines.add(side.length)
                lineRows.add(r)
                side.append(rows.text, rows.start[r], rows.end[r])
            }
            if (lines.size == 0) continue
            val result = engine.highlight(side.toString(), scope, dark, active) ?: return null
            known = true
            val spans = result.spans
            var line = 0
            var s = 0
            while (s + 3 < spans.size) {
                val a = spans[s]
                while (line + 1 < lines.size && a >= lines[line + 1]) line++
                val r = lineRows[line]
                val k = rows.kind[r]
                // With both sides coloured, unchanged lines take the new side's colours.
                val wanted = if (old) k == ROW_DEL || (k == ROW_CTX && !adds) else k != ROW_DEL
                if (wanted) {
                    val shift = rows.start[r] - lines[line]
                    val b = minOf(spans[s + 1] + shift, rows.end[r])
                    if (b > a + shift) { out.add(a + shift); out.add(b); out.add(spans[s + 2]); out.add(spans[s + 3]) }
                }
                s += 4
            }
        }
        from = to
    }
    return out.toArray()
}
