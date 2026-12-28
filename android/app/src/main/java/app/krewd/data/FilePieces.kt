package app.krewd.data

import android.media.MediaDataSource
import java.io.IOException

/**
 * A file on the server for the phone's own player, which reads where it likes: got in pieces of [PIECE] bytes with
 * [read] (first and last byte), the newest [KEPT] of them kept. The player calls it on a thread of its own.
 */
class FilePieces(private val size: Long, private val read: (from: Long, to: Long) -> ByteArray) : MediaDataSource() {
    private val kept = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Long, ByteArray>) = size > KEPT
    }
    @Volatile private var closed = false

    override fun getSize(): Long = size

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position >= this.size) return -1
        val n = position / PIECE
        val piece = piece(n)
        val from = (position - n * PIECE).toInt()
        val count = minOf(size, piece.size - from)
        if (count <= 0) throw IOException("The file changed while it was played")
        piece.copyInto(buffer, offset, from, from + count)
        return count
    }

    @Synchronized private fun piece(n: Long): ByteArray {
        if (closed) throw IOException("Closed")
        return kept.getOrPut(n) { read(n * PIECE, minOf(size, (n + 1) * PIECE) - 1) }
    }

    override fun close() { closed = true }

    companion object {
        const val PIECE = 512 * 1024L
        const val KEPT = 16
    }
}
