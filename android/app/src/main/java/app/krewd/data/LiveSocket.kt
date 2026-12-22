package app.krewd.data

import java.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.SSLSocket

/**
 * A small WebSocket client (RFC 6455) for Krewd's live connection (/api/live), over the same TLS trust as every other
 * request ([Tls]: the server's own certificate by its pin, anything else through the system's authorities and host
 * name check). No extensions; the server's pings are answered, and the app sends its own `{"type":"ping"}` messages
 * to check the link (see KrewdViewModel). Blocking: [read] (text only) or [readMessage] (text and binary: a tab's
 * frames, see [TabLive]) on one thread, [send] from any.
 */
class LiveSocket private constructor(private val socket: Socket) {
    private val input: InputStream = BufferedInputStream(socket.getInputStream())
    private val output: OutputStream = socket.getOutputStream()
    private val writeLock = Any()
    private val random = SecureRandom()
    @Volatile var closed = false
        private set

    /** A message from the server. */
    sealed interface Message {
        class Text(val text: String) : Message
        class Binary(val bytes: ByteArray) : Message
    }

    /** The next text message, blocking (binary ones are skipped); throws when the connection ends (a close from the server too). */
    fun read(): String {
        while (true) (readMessage() as? Message.Text)?.let { return it.text }
    }

    /** The next message, text or binary, blocking; throws when the connection ends (a close from the server too). */
    fun readMessage(): Message {
        val message = ByteArrayOutputStream()
        var kind = 0 // the opcode of the message being put together from its pieces, 0 between messages
        while (true) {
            val b0 = readByte()
            val b1 = readByte()
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0F
            var length = (b1 and 0x7F).toLong()
            if (length == 126L) length = ((readByte() shl 8) or readByte()).toLong()
            else if (length == 127L) { length = 0; repeat(8) { length = (length shl 8) or readByte().toLong() } }
            if (length > MAX_MESSAGE) throw IOException("live message too large ($length bytes)")
            val mask = if (b1 and 0x80 != 0) ByteArray(4).also { readFully(it) } else null
            val payload = ByteArray(length.toInt()).also { readFully(it) }
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (opcode) {
                OP_TEXT, OP_BINARY, OP_CONTINUATION -> {
                    if (opcode != OP_CONTINUATION) {
                        // A message in one piece (every frame of a tab is): no second copy of its bytes.
                        if (fin) return if (opcode == OP_TEXT) Message.Text(String(payload, Charsets.UTF_8)) else Message.Binary(payload)
                        message.reset()
                        kind = opcode
                    }
                    if (kind == 0) throw IOException("live connection: continuation without a message")
                    message.write(payload)
                    if (message.size() > MAX_MESSAGE) throw IOException("live message too large")
                    if (fin) {
                        return if (kind == OP_TEXT) Message.Text(message.toString(Charsets.UTF_8.name())) else Message.Binary(message.toByteArray())
                    }
                }
                OP_PING -> frame(OP_PONG, payload)
                OP_PONG -> {}
                OP_CLOSE -> {
                    val code = if (payload.size >= 2) ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF) else 1005
                    val reason = if (payload.size > 2) String(payload, 2, payload.size - 2, Charsets.UTF_8) else ""
                    runCatching { frame(OP_CLOSE, payload.copyOfRange(0, minOf(2, payload.size))) }
                    close()
                    throw Closed(code, reason)
                }
                else -> throw IOException("live connection: unknown frame $opcode")
            }
        }
    }

    fun send(text: String) = frame(OP_TEXT, text.toByteArray(Charsets.UTF_8))

    /** Ends the connection now (also unblocks [read]); safe from any thread, more than once. */
    fun close() {
        if (closed) return
        closed = true
        runCatching { synchronized(writeLock) { writeFrame(OP_CLOSE, byteArrayOf(0x03, 0xE8.toByte())) } }
        runCatching { socket.close() }
    }

    private fun frame(opcode: Int, payload: ByteArray) {
        if (closed) throw IOException("live connection closed")
        synchronized(writeLock) { writeFrame(opcode, payload) }
    }

    /** Client frames are always masked (RFC 6455 5.3). */
    private fun writeFrame(opcode: Int, payload: ByteArray) {
        val head = ByteArrayOutputStream(14)
        head.write(0x80 or opcode)
        when {
            payload.size < 126 -> head.write(0x80 or payload.size)
            payload.size < 65536 -> { head.write(0x80 or 126); head.write(payload.size shr 8); head.write(payload.size and 0xFF) }
            else -> { head.write(0x80 or 127); for (i in 7 downTo 0) head.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt()) }
        }
        val mask = ByteArray(4).also(random::nextBytes)
        head.write(mask)
        val masked = ByteArray(payload.size) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() }
        output.write(head.toByteArray())
        output.write(masked)
        output.flush()
    }

    private fun readByte(): Int {
        val b = input.read()
        if (b < 0) throw EOFException("live connection ended")
        return b
    }

    private fun readFully(into: ByteArray) {
        var at = 0
        while (at < into.size) {
            val n = input.read(into, at, into.size - at)
            if (n < 0) throw EOFException("live connection ended")
            at += n
        }
    }

    /** The server closed the connection with [code] (4401: not allowed). */
    class Closed(val code: Int, val reason: String) : IOException("live connection closed ($code${if (reason.isNotBlank()) ": $reason" else ""})")

    /** The server answered the upgrade with [status] instead of 101 (404: a server without /api/live). */
    class Refused(val status: Int) : IOException("live connection refused (HTTP $status)")

    companion object {
        private const val OP_CONTINUATION = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA
        private const val MAX_MESSAGE = 32L shl 20
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /** The answer a server must give to [key] (RFC 6455 section 1.3). */
        fun acceptFor(key: String): String = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest("$key$GUID".toByteArray(Charsets.US_ASCII)),
        )

        /**
         * Opens [url] (https: or http:, path included) and upgrades it to a WebSocket within [timeoutMs] (connect,
         * TLS and the upgrade each), checking the server like [Tls.open] does with [pin].
         */
        fun connect(url: String, pin: String, timeoutMs: Int): LiveSocket {
            val uri = URI(url)
            val secure = uri.scheme == "https"
            val host = uri.host ?: throw IOException("no host in $url")
            val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(host, port), timeoutMs)
                plain.soTimeout = timeoutMs
                plain.tcpNoDelay = true
                plain.keepAlive = true
                val socket: Socket = if (secure) {
                    val tls = Tls.socketFactory(pin).createSocket(plain, host, port, true) as SSLSocket
                    tls.sslParameters = tls.sslParameters.apply { serverNames = listOf(javax.net.ssl.SNIHostName(host)) }
                    tls.startHandshake()
                    if (!Tls.hostnameVerifier(pin).verify(host, tls.session)) {
                        throw javax.net.ssl.SSLPeerUnverifiedException("the certificate is not for $host")
                    }
                    tls
                } else plain
                val key = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
                val path = (uri.rawPath ?: "/").ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                val hostHeader = if ((secure && port == 443) || (!secure && port == 80)) host else "$host:$port"
                val request = "GET $path HTTP/1.1\r\nHost: $hostHeader\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nUser-Agent: Krewd-Android\r\n\r\n"
                socket.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
                val live = LiveSocket(socket)
                val status = live.readLine()
                val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("bad answer: $status")
                val headers = HashMap<String, String>()
                while (true) {
                    val line = live.readLine()
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                if (code != 101) throw Refused(code)
                if (headers["sec-websocket-accept"] != acceptFor(key)) throw IOException("the server's WebSocket answer did not match")
                return live
            } catch (e: Exception) {
                runCatching { plain.close() }
                throw e
            }
        }
    }

    /** One line of the HTTP upgrade answer (before any frames), without its CRLF. */
    private fun readLine(): String {
        val line = StringBuilder()
        while (true) {
            val b = readByte()
            if (b == '\n'.code) return line.toString().trimEnd('\r')
            line.append(b.toChar())
            if (line.length > 8192) throw IOException("answer line too long")
        }
    }

    /** How long a [read] may wait for the next frame before it throws (the ping schedule sets it). */
    fun readTimeout(ms: Int) {
        socket.soTimeout = ms
    }
}
