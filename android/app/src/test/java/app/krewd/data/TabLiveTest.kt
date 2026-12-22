package app.krewd.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import kotlin.concurrent.thread

/** A tab's socket ([TabLive]) against a minimal WebSocket server on a loopback socket; pictures are not decoded here. */
class TabLiveTest {
    private fun frame(head: String, picture: ByteArray): ByteArray {
        val json = head.toByteArray()
        return byteArrayOf((json.size shr 8).toByte(), (json.size and 0xFF).toByte()) + json + picture
    }

    @Test
    fun `a frame's head is read and its picture found`() {
        val message = frame("""{"n":41,"w":1920,"h":993,"view":"vertical","sy":120,"ch":5400,"sharp":true,"mime":"image/webp"}""", byteArrayOf(9, 8, 7))
        val head = TabFrameHead.parse(message)!!
        assertEquals(41L, head.number)
        assertEquals(1920, head.viewportWidth)
        assertEquals(993, head.viewportHeight)
        assertTrue(head.vertical && head.sharp)
        assertEquals(120f, head.scrollY)
        assertEquals(5400f, head.contentHeight)
        assertEquals(9, message[head.offset].toInt())
        assertEquals(3, message.size - head.offset)
        assertFalse(TabFrameHead.parse(frame("""{"n":1,"w":10,"h":10,"view":"horizontal"}""", byteArrayOf(1)))!!.vertical)
    }

    @Test
    fun `what is not a frame is not read as one`() {
        assertNull(TabFrameHead.parse(byteArrayOf()))
        assertNull(TabFrameHead.parse(byteArrayOf(0, 5, 1, 2))) // a head longer than the message
        assertNull(TabFrameHead.parse(frame("""{"n":1}""", byteArrayOf()))) // no picture
        assertNull(TabFrameHead.parse(frame("not json", byteArrayOf(1))))
    }

    // ---- the socket, against a server that plays a script

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) return line.toString().trimEnd('\r')
            line.append(b.toChar())
        }
    }

    /** One (masked) text frame from the client. */
    private fun readText(input: InputStream): String {
        input.read()
        var len = input.read() and 0x7F
        if (len == 126) len = (input.read() shl 8) or input.read()
        val mask = ByteArray(4).also { input.readNBytes(it, 0, 4) }
        val data = input.readNBytes(len)
        for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
        return String(data, Charsets.UTF_8)
    }

    private fun write(out: OutputStream, opcode: Int, payload: ByteArray) {
        val head = ByteArrayOutputStream()
        head.write(0x80 or opcode)
        if (payload.size < 126) head.write(payload.size) else { head.write(126); head.write(payload.size shr 8); head.write(payload.size and 0xFF) }
        out.write(head.toByteArray()); out.write(payload); out.flush()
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
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest("${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray()),
                )
                out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                out.flush()
                script(input, out)
            }
            server.close()
        }
        return server.localPort
    }

    @Test
    fun `frames are confirmed, keepalives answered, input sent and its answer handed back`() {
        val heard = Collections.synchronizedList(ArrayList<String>())
        val port = serve { input, out ->
            write(out, 0x1, """{"type":"ready","version":"0.57.0"}""".toByteArray())
            write(out, 0x2, frame("""{"n":7,"w":1920,"h":1000,"view":"horizontal","sy":0,"ch":0,"sharp":false}""", byteArrayOf(1, 2, 3)))
            heard += readText(input) // the ack
            write(out, 0x1, """{"type":"keepalive"}""".toByteArray())
            heard += readText(input) // alive
            heard += readText(input) // the size
            val click = JSONObject(readText(input))
            heard += click.toString()
            heard += readText(input) // a scroll, which wants no answer
            write(out, 0x1, """{"type":"result","id":${click.getLong("id")},"ok":true,"editable":true,"password":false}""".toByteArray())
            write(out, 0x1, """{"type":"error","status":404,"detail":"that tab is closed"}""".toByteArray())
            Thread.sleep(300)
        }
        val decoded = ArrayList<Int>()
        val live = TabLive(LiveSocket.connect("http://127.0.0.1:$port/api/browser/tabs/T1/live", "", 3000), "T1") { _, offset, length ->
            decoded += length
            decoded += offset // 2 bytes of length and the 73 of the head
            null // no bitmaps in a unit test: the frame is still confirmed
        }
        val answers = Collections.synchronizedList(ArrayList<JSONObject>())
        val reader = thread {
            try {
                live.read { fail("no picture was decoded, so there is no frame") }
                fail("an error message ends the read")
            } catch (e: ApiException) {
                answers += JSONObject().put("ended", e.code)
            }
        }
        Thread.sleep(300)
        live.resize(1080, 608)
        live.input(JSONObject().put("type", "mouse").put("action", "click").put("x", 0.5).put("y", 0.5)) { answers += it }
        live.input(JSONObject().put("type", "scroll").put("dy", 0.1))
        reader.join(3000)
        assertEquals(listOf(3, 75), decoded)
        assertEquals("""{"type":"ack","n":7}""", heard[0])
        assertEquals("""{"type":"alive"}""", heard[1])
        assertEquals(1080, JSONObject(heard[2]).getInt("width"))
        assertEquals("size", JSONObject(heard[2]).getString("type"))
        assertEquals("click", JSONObject(heard[3]).getJSONObject("event").getString("action"))
        assertFalse(JSONObject(heard[4]).has("id"))
        assertTrue(answers[0].getBoolean("editable"))
        assertEquals(404, answers[1].getInt("ended"))
    }

    @Test
    fun `the server's close code says why the view ended`() {
        val port = serve { _, out ->
            write(out, 0x8, byteArrayOf((4503 shr 8).toByte(), (4503 and 0xFF).toByte()) + "the browser is not running".toByteArray())
            Thread.sleep(200)
        }
        val live = TabLive(LiveSocket.connect("http://127.0.0.1:$port/api/browser/tabs/T1/live", "", 3000), "T1") { _, _, _ -> null }
        try {
            live.read { }
            fail("a close ends the read")
        } catch (e: ApiException) {
            assertEquals(503, e.code)
        }
    }
}
