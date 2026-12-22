package app.krewd.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

/** [LiveSocket] against a minimal WebSocket server on a loopback socket (plain ws://, the framing is the same over TLS). */
class LiveSocketTest {
    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) return line.toString().trimEnd('\r')
            line.append(b.toChar())
        }
    }

    /** One frame from the client: must be masked; returns (opcode, payload). */
    private fun readFrame(input: InputStream): Pair<Int, String> {
        val b0 = input.read()
        val b1 = input.read()
        assertTrue("client frames are masked", b1 and 0x80 != 0)
        var len = b1 and 0x7F
        if (len == 126) len = (input.read() shl 8) or input.read()
        val mask = ByteArray(4).also { input.readNBytes(it, 0, 4) }
        val data = input.readNBytes(len)
        for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
        return (b0 and 0x0F) to String(data, Charsets.UTF_8)
    }

    /** One unmasked server frame; [fin] false splits a message. */
    private fun writeFrame(out: OutputStream, opcode: Int, payload: ByteArray, fin: Boolean = true) {
        val head = ByteArrayOutputStream()
        head.write((if (fin) 0x80 else 0) or opcode)
        when {
            payload.size < 126 -> head.write(payload.size)
            payload.size < 65536 -> { head.write(126); head.write(payload.size shr 8); head.write(payload.size and 0xFF) }
            else -> { head.write(127); for (i in 7 downTo 0) head.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt()) }
        }
        out.write(head.toByteArray()); out.write(payload); out.flush()
    }

    /** The server's answer to a key, as RFC 6455 section 1.3 defines it. */
    private fun acceptFor(key: String) = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-1").digest("${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray()),
    )

    @Test
    fun `the accept value matches the RFC's own example`() {
        // RFC 6455 section 1.3: this key must give this answer, so the GUID in both client and test is right.
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", acceptFor("dGhlIHNhbXBsZSBub25jZQ=="))
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", LiveSocket.acceptFor("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    private fun serve(script: (InputStream, OutputStream) -> Unit): Int {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            server.accept().use { s ->
                val input = s.getInputStream()
                val out = s.getOutputStream()
                var key = ""
                while (true) {
                    val line = readLine(input)
                    if (line.isEmpty()) break
                    if (line.lowercase().startsWith("sec-websocket-key:")) key = line.substringAfter(':').trim()
                }
                val accept = acceptFor(key)
                out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                out.flush()
                script(input, out)
            }
            server.close()
        }
        return server.localPort
    }

    @Test
    fun `text messages both ways, fragments, server pings and close`() {
        val got = ArrayList<String>()
        val port = serve { input, out ->
            got += readFrame(input).second // the hello
            writeFrame(out, 0x1, """{"type":"ready"}""".toByteArray())
            writeFrame(out, 0x9, "hi".toByteArray()) // a protocol ping: answered with a pong
            val (op, body) = readFrame(input)
            got += "$op:$body"
            val big = "x".repeat(300)
            writeFrame(out, 0x1, big.substring(0, 100).toByteArray(), fin = false)
            writeFrame(out, 0x0, big.substring(100).toByteArray())
            writeFrame(out, 0x8, byteArrayOf(0x0F, 0xA1.toByte()) + "nope".toByteArray()) // close 4001
            runCatching { got += "close:${readFrame(input).first}" }
        }
        val socket = LiveSocket.connect("http://127.0.0.1:$port/api/live", "", 3000)
        socket.send("""{"type":"hello"}""")
        assertEquals("""{"type":"ready"}""", socket.read())
        assertEquals(300, socket.read().length)
        try {
            socket.read()
            fail("a close frame ends the connection")
        } catch (e: LiveSocket.Closed) {
            assertEquals(4001, e.code)
            assertEquals("nope", e.reason)
        }
        Thread.sleep(200)
        assertEquals("""{"type":"hello"}""", got[0])
        assertEquals("10:hi", got[1]) // pong with the ping's payload
        assertEquals("close:8", got[2])
    }

    @Test
    fun `binary messages come whole, in one piece or several, and read skips them`() {
        val picture = ByteArray(70_000) { (it % 251).toByte() } // over 65535 bytes: the 8-byte length
        val port = serve { input, out ->
            readFrame(input)
            writeFrame(out, 0x2, picture)
            writeFrame(out, 0x2, picture.copyOfRange(0, 1000), fin = false)
            writeFrame(out, 0x0, picture.copyOfRange(1000, 3000))
            writeFrame(out, 0x1, "text".toByteArray())
            writeFrame(out, 0x2, byteArrayOf(1, 2, 3))
            writeFrame(out, 0x1, "after".toByteArray())
            Thread.sleep(300)
        }
        val socket = LiveSocket.connect("http://127.0.0.1:$port/api/browser/tabs/T1/live", "", 3000)
        socket.send("""{"type":"hello"}""")
        val whole = socket.readMessage() as LiveSocket.Message.Binary
        assertTrue(whole.bytes.contentEquals(picture))
        val pieces = socket.readMessage() as LiveSocket.Message.Binary
        assertTrue(pieces.bytes.contentEquals(picture.copyOfRange(0, 3000)))
        assertEquals("text", (socket.readMessage() as LiveSocket.Message.Text).text)
        assertEquals("after", socket.read()) // the text-only read passes over the binary message before it
        socket.close()
    }

    @Test
    fun `a refused upgrade says its status`() {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            server.accept().use { s ->
                while (readLine(s.getInputStream()).isNotEmpty()) Unit
                s.getOutputStream().apply { write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); flush() }
            }
        }
        try {
            LiveSocket.connect("http://127.0.0.1:${server.localPort}/api/live", "", 3000)
            fail("404 must refuse")
        } catch (e: LiveSocket.Refused) {
            assertEquals(404, e.status)
        }
        server.close()
    }

    @Test
    fun `a silent server times the read out`() {
        val port = serve { _, _ -> Thread.sleep(2000) }
        val socket = LiveSocket.connect("http://127.0.0.1:$port/api/live", "", 3000)
        socket.readTimeout(300)
        try {
            socket.read()
            fail("nothing heard must time out")
        } catch (_: SocketTimeoutException) {
        }
        socket.close()
    }
}
