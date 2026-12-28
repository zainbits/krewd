package app.krewd.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FilePiecesTest {
    private val whole = ByteArray(FilePieces.PIECE.toInt() * 2 + 100) { (it * 31 + it / 997).toByte() }
    private val asked = mutableListOf<Pair<Long, Long>>()
    private val pieces = FilePieces(whole.size.toLong()) { from, to -> asked += from to to; whole.copyOfRange(from.toInt(), to.toInt() + 1) }

    @Test fun `reads across pieces, gets each once and says where the file ends`() {
        val got = ByteArray(whole.size)
        var at = 0
        while (true) {
            val n = pieces.readAt(at.toLong(), got, at, minOf(70_000, whole.size - at).coerceAtLeast(1).coerceAtMost(maxOf(got.size - at, 1)))
            if (n < 0) break
            at += n
        }
        assertEquals(whole.size, at)
        assertArrayEquals(whole, got)
        val p = FilePieces.PIECE
        assertEquals(listOf(0L to p - 1, p to 2 * p - 1, 2 * p to 2 * p + 99), asked)
        pieces.readAt(5, ByteArray(10), 0, 10)
        assertEquals(3, asked.size)
        assertEquals(0, pieces.readAt(5, got, 0, 0))
    }
}
