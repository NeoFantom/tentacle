package dev.tentacle.core

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Minimal RFC 6455 WebSocket client built strictly on the JVM standard library. */
class ConsoleWebSocket(
    private val url: String,
    private val cookie: String? = null,
    private val origin: String? = null,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxMessageBytes: Int = DEFAULT_MAX_MESSAGE_BYTES,
    private val sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val verifyHostname: (String, SSLSession) -> Boolean = { host, session ->
        HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)
    },
    private val random: SecureRandom = SecureRandom(),
) : AutoCloseable {
    class HandshakeException(val statusCode: Int, message: String) : IOException(message)
    class ProtocolException(message: String) : IOException(message)
    data class CloseResult(val code: Int?, val reason: String)

    private val stateLock = Any()
    private val writeLock = Any()
    @Volatile private var closed = false
    private var socket: Socket? = null
    private var output: OutputStream? = null

    /**
     * Connects, performs the RFC 6455 HTTP upgrade handshake, invokes [onOpen], and reads frames
     * until the peer closes, [close] is called, or an I/O or protocol error occurs.
     */
    fun connectAndRead(onOpen: () -> Unit = {}, onText: (String) -> Unit): CloseResult {
        val target = parseTarget(url)
        val conn = openSocket(target)
        try {
            // Use one BufferedInputStream for both HTTP headers and subsequent WebSocket frames
            // so initial frames arriving right after the 101 response are never lost.
            val input = BufferedInputStream(conn.getInputStream(), 8192)
            val out = conn.getOutputStream()
            synchronized(stateLock) {
                if (closed) throw IOException("WebSocket closed")
                output = out
            }
            performHandshake(target, input, out)
            conn.soTimeout = readTimeoutMs
            onOpen()
            return readLoop(input, onText)
        } finally {
            closeSocketQuietly()
        }
    }

    fun sendText(text: String) {
        sendFrame(WebSocketFrames.OPCODE_TEXT, text.toByteArray(StandardCharsets.UTF_8))
    }

    fun sendPing(payload: ByteArray = ByteArray(0)) {
        require(payload.size <= WebSocketFrames.MAX_CONTROL_PAYLOAD) { "Ping payload exceeds 125 bytes" }
        sendFrame(WebSocketFrames.OPCODE_PING, payload)
    }

    fun sendPong(payload: ByteArray = ByteArray(0)) {
        require(payload.size <= WebSocketFrames.MAX_CONTROL_PAYLOAD) { "Pong payload exceeds 125 bytes" }
        sendFrame(WebSocketFrames.OPCODE_PONG, payload)
    }

    fun close(code: Int, reason: String = "") {
        val alreadyClosed = synchronized(stateLock) {
            val prev = closed
            closed = true
            prev
        }
        if (!alreadyClosed) {
            runCatching { sendFrame(WebSocketFrames.OPCODE_CLOSE, WebSocketFrames.encodeClosePayload(code, reason)) }
        }
        closeSocketQuietly()
    }

    /** Immediately closes the underlying socket without blocking on a close-frame write. */
    fun abort() {
        synchronized(stateLock) { closed = true }
        closeSocketQuietly()
    }

    override fun close() = close(1000, "")

    private fun openSocket(target: Target): Socket {
        val raw = Socket()
        synchronized(stateLock) {
            if (closed) {
                runCatching { raw.close() }
                throw IOException("WebSocket closed")
            }
            socket = raw
        }
        raw.connect(InetSocketAddress(target.connectHost, target.port), connectTimeoutMs)
        raw.soTimeout = connectTimeoutMs
        if (!target.secure) return raw

        val ssl = sslSocketFactory.createSocket(raw, target.connectHost, target.port, true) as SSLSocket
        synchronized(stateLock) {
            if (closed) {
                runCatching { ssl.close() }
                throw IOException("WebSocket closed")
            }
            socket = ssl
        }
        ssl.sslParameters = ssl.sslParameters.apply {
            endpointIdentificationAlgorithm = "HTTPS"
        }
        ssl.soTimeout = connectTimeoutMs
        ssl.startHandshake()
        if (!verifyHostname(target.connectHost, ssl.session)) {
            throw SSLPeerUnverifiedException("Hostname verification failed for ${target.connectHost}")
        }
        return ssl
    }

    private fun performHandshake(target: Target, input: InputStream, out: OutputStream) {
        val keyBytes = ByteArray(16).also(random::nextBytes)
        val secKey = Base64.getEncoder().encodeToString(keyBytes)
        val expectedAccept = WebSocketFrames.computeAcceptKey(secKey)

        val request = buildString {
            append("GET ").append(target.pathAndQuery).append(" HTTP/1.1\r\n")
            append("Host: ").append(target.hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(secKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            if (!cookie.isNullOrBlank()) {
                require('\r' !in cookie && '\n' !in cookie) { "Invalid cookie header" }
                append("Cookie: ").append(cookie).append("\r\n")
            }
            if (!origin.isNullOrBlank()) {
                require('\r' !in origin && '\n' !in origin) { "Invalid origin header" }
                append("Origin: ").append(origin).append("\r\n")
            }
            append("\r\n")
        }
        synchronized(writeLock) {
            out.write(request.toByteArray(StandardCharsets.ISO_8859_1))
            out.flush()
        }

        val headerBlock = readHeaderBlock(input)
        val lines = headerBlock.split("\r\n")
        val statusLine = lines.firstOrNull().orEmpty()
        val statusParts = statusLine.split(' ', limit = 3)
        val statusCode = statusParts.getOrNull(1)?.toIntOrNull()
            ?: throw ProtocolException("Malformed HTTP status line: $statusLine")
        if (!statusLine.startsWith("HTTP/1.")) {
            throw ProtocolException("Unsupported HTTP version: $statusLine")
        }
        if (statusCode != 101) {
            val reason = statusParts.getOrNull(2).orEmpty()
            throw HandshakeException(statusCode, "WebSocket upgrade rejected with HTTP $statusCode $reason".trim())
        }

        val headers = linkedMapOf<String, MutableList<String>>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers.getOrPut(name) { mutableListOf() }.add(value)
        }
        val upgradeOk = headers["upgrade"].orEmpty().any { it.equals("websocket", ignoreCase = true) }
        val connectionOk = headers["connection"].orEmpty().any { header ->
            header.split(',').any { it.trim().equals("upgrade", ignoreCase = true) }
        }
        val accept = headers["sec-websocket-accept"]?.firstOrNull()
        if (!upgradeOk || !connectionOk) {
            throw ProtocolException("Missing Upgrade/Connection headers in 101 response")
        }
        if (accept != expectedAccept) {
            throw ProtocolException("Invalid Sec-WebSocket-Accept header")
        }
    }

    private fun readHeaderBlock(input: InputStream): String {
        val buf = ByteArrayOutputStream(512)
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("Unexpected EOF during WebSocket handshake")
            buf.write(b)
            if (buf.size() > MAX_HANDSHAKE_BYTES) {
                throw ProtocolException("HTTP handshake headers too large")
            }
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) break
        }
        val raw = buf.toByteArray()
        return String(raw, 0, raw.size - 4, StandardCharsets.ISO_8859_1)
    }

    private fun readLoop(input: InputStream, onText: (String) -> Unit): CloseResult {
        var fragmentOpcode: Int? = null
        val fragmentBuffer = ByteArrayOutputStream()

        while (!closed) {
            val frame = WebSocketFrames.readFrame(input, maxMessageBytes)
                ?: return CloseResult(null, "eof")
            when (frame.opcode) {
                WebSocketFrames.OPCODE_PING -> {
                    sendPong(frame.payload)
                }
                WebSocketFrames.OPCODE_PONG -> {
                    // Unsolicited or solicited pong; keepalive acknowledged.
                }
                WebSocketFrames.OPCODE_CLOSE -> {
                    val result = WebSocketFrames.parseClosePayload(frame.payload)
                    runCatching {
                        sendFrame(WebSocketFrames.OPCODE_CLOSE,
                            WebSocketFrames.encodeClosePayload(result.code ?: 1000))
                    }
                    return result
                }
                WebSocketFrames.OPCODE_TEXT, WebSocketFrames.OPCODE_BINARY -> {
                    if (fragmentOpcode != null) {
                        throw ProtocolException("Received new data frame before previous fragmented message finished")
                    }
                    if (frame.fin) {
                        if (frame.opcode == WebSocketFrames.OPCODE_TEXT) {
                            onText(String(frame.payload, StandardCharsets.UTF_8))
                        }
                    } else {
                        fragmentOpcode = frame.opcode
                        fragmentBuffer.reset()
                        fragmentBuffer.write(frame.payload)
                    }
                }
                WebSocketFrames.OPCODE_CONTINUATION -> {
                    val currentOpcode = fragmentOpcode
                        ?: throw ProtocolException("Unexpected continuation frame")
                    if (fragmentBuffer.size() + frame.payload.size > maxMessageBytes) {
                        throw ProtocolException("Fragmented WebSocket message exceeds $maxMessageBytes bytes")
                    }
                    fragmentBuffer.write(frame.payload)
                    if (frame.fin) {
                        val assembled = fragmentBuffer.toByteArray()
                        fragmentBuffer.reset()
                        fragmentOpcode = null
                        if (currentOpcode == WebSocketFrames.OPCODE_TEXT) {
                            onText(String(assembled, StandardCharsets.UTF_8))
                        }
                    }
                }
                else -> throw ProtocolException("Unsupported WebSocket opcode: ${frame.opcode}")
            }
        }
        return CloseResult(1000, "closed")
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val out = synchronized(stateLock) { output } ?: throw IOException("WebSocket is not connected")
        val mask = ByteArray(4).also(random::nextBytes)
        synchronized(writeLock) {
            WebSocketFrames.writeClientFrame(out, opcode, payload, mask)
            out.flush()
        }
    }

    private fun closeSocketQuietly() {
        val current = synchronized(stateLock) {
            output = null
            socket.also { socket = null }
        }
        runCatching { current?.close() }
    }

    private data class Target(
        val secure: Boolean,
        val connectHost: String,
        val hostHeader: String,
        val port: Int,
        val pathAndQuery: String,
    )

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 60_000
        const val DEFAULT_MAX_MESSAGE_BYTES = 8 * 1024 * 1024
        private const val MAX_HANDSHAKE_BYTES = 16 * 1024

        private fun parseTarget(url: String): Target {
            val uri = try {
                URI(url)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid WebSocket URL: $url", e)
            }
            val scheme = uri.scheme?.lowercase()
            val secure = when (scheme) {
                "wss" -> true
                "ws" -> false
                else -> throw IllegalArgumentException("Unsupported WebSocket scheme: $scheme")
            }
            val rawHost = uri.host?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("WebSocket URL has no host: $url")
            val port = when {
                uri.port > 0 -> uri.port
                secure -> 443
                else -> 80
            }
            val defaultPort = if (secure) 443 else 80
            val hostHeader = if (port == defaultPort) rawHost else "$rawHost:$port"
            val connectHost = rawHost.removePrefix("[").removeSuffix("]")
            val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            return Target(secure, connectHost, hostHeader, port, path + query)
        }
    }
}

/** Pure RFC 6455 framing helpers. */
object WebSocketFrames {
    const val OPCODE_CONTINUATION = 0x0
    const val OPCODE_TEXT = 0x1
    const val OPCODE_BINARY = 0x2
    const val OPCODE_CLOSE = 0x8
    const val OPCODE_PING = 0x9
    const val OPCODE_PONG = 0xA
    const val MAX_CONTROL_PAYLOAD = 125
    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    data class RawFrame(val fin: Boolean, val opcode: Int, val payload: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is RawFrame) return false
            return fin == other.fin && opcode == other.opcode && payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int {
            var result = fin.hashCode()
            result = 31 * result + opcode
            result = 31 * result + payload.contentHashCode()
            return result
        }
    }

    fun computeAcceptKey(secWebSocketKey: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((secWebSocketKey + GUID).toByteArray(StandardCharsets.ISO_8859_1))
        return Base64.getEncoder().encodeToString(digest)
    }

    /** Writes a single FIN=1, MASK=1 client frame per RFC 6455 section 5.3. */
    fun writeClientFrame(out: OutputStream, opcode: Int, payload: ByteArray, maskKey: ByteArray) {
        require(opcode in 0..0xF) { "Invalid opcode: $opcode" }
        require(maskKey.size == 4) { "Mask key must be 4 bytes" }
        val len = payload.size
        out.write(0x80 or opcode)
        when {
            len < 126 -> out.write(0x80 or len)
            len <= 0xFFFF -> {
                out.write(0x80 or 126)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x80 or 127)
                val lenLong = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    out.write(((lenLong ushr shift) and 0xFFL).toInt())
                }
            }
        }
        out.write(maskKey)
        if (len > 0) {
            val masked = ByteArray(len)
            for (i in 0 until len) {
                masked[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
            }
            out.write(masked)
        }
    }

    /** Reads one server-to-client WebSocket frame, or returns null on clean EOF before a frame starts. */
    fun readFrame(input: InputStream, maxPayloadBytes: Int): RawFrame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) throw EOFException("Truncated WebSocket frame header")

        val fin = (b0 and 0x80) != 0
        val rsv = b0 and 0x70
        if (rsv != 0) throw ConsoleWebSocket.ProtocolException("Unexpected RSV bits: $rsv")
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        if (masked) throw ConsoleWebSocket.ProtocolException("Server sent a masked WebSocket frame")

        val isControl = opcode >= 0x8
        if (isControl && !fin) {
            throw ConsoleWebSocket.ProtocolException("Fragmented control frame (opcode=$opcode)")
        }

        val len7 = b1 and 0x7F
        val payloadLen: Long = when {
            len7 < 126 -> len7.toLong()
            len7 == 126 -> {
                val ext = readFully(input, 2)
                (((ext[0].toInt() and 0xFF) shl 8) or (ext[1].toInt() and 0xFF)).toLong()
            }
            else -> {
                val ext = readFully(input, 8)
                if ((ext[0].toInt() and 0x80) != 0) {
                    throw ConsoleWebSocket.ProtocolException("Invalid 64-bit WebSocket payload length")
                }
                var value = 0L
                for (i in 0 until 8) {
                    value = (value shl 8) or (ext[i].toLong() and 0xFFL)
                }
                value
            }
        }
        if (isControl && payloadLen > MAX_CONTROL_PAYLOAD) {
            throw ConsoleWebSocket.ProtocolException("Control frame payload exceeds 125 bytes")
        }
        if (payloadLen > maxPayloadBytes) {
            throw ConsoleWebSocket.ProtocolException("WebSocket frame exceeds limit ($payloadLen > $maxPayloadBytes)")
        }
        val payload = if (payloadLen == 0L) ByteArray(0) else readFully(input, payloadLen.toInt())
        return RawFrame(fin, opcode, payload)
    }

    fun parseClosePayload(payload: ByteArray): ConsoleWebSocket.CloseResult {
        if (payload.size < 2) return ConsoleWebSocket.CloseResult(null, "")
        val code = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        val reason = if (payload.size > 2) {
            String(payload, 2, payload.size - 2, StandardCharsets.UTF_8)
        } else ""
        return ConsoleWebSocket.CloseResult(code, reason)
    }

    fun encodeClosePayload(code: Int, reason: String = ""): ByteArray {
        val reasonBytes = reason.toByteArray(StandardCharsets.UTF_8)
        val trimmedLen = minOf(reasonBytes.size, MAX_CONTROL_PAYLOAD - 2)
        val result = ByteArray(2 + trimmedLen)
        result[0] = ((code ushr 8) and 0xFF).toByte()
        result[1] = (code and 0xFF).toByte()
        if (trimmedLen > 0) System.arraycopy(reasonBytes, 0, result, 2, trimmedLen)
        return result
    }

    private fun readFully(input: InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(buffer, offset, size - offset)
            if (read < 0) throw EOFException("Unexpected EOF while reading WebSocket frame")
            offset += read
        }
        return buffer
    }
}
