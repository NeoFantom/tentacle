package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ConsoleWebSocketTest {
    @Test
    fun `computeAcceptKey matches RFC 6455 section 1_3 vector`() {
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            WebSocketFrames.computeAcceptKey("dGhlIHNhbXBsZSBub25jZQ=="),
        )
    }

    @Test
    fun `writeClientFrame masks payloads across short, 16-bit and 64-bit lengths`() {
        val mask = byteArrayOf(0x37, 0xFA.toByte(), 0x21, 0x3D)
        for (size in listOf(0, 5, 125, 126, 300, 65_535, 65_536)) {
            val payload = ByteArray(size) { (it * 31 and 0xFF).toByte() }
            val out = ByteArrayOutputStream()
            WebSocketFrames.writeClientFrame(out, WebSocketFrames.OPCODE_TEXT, payload, mask)
            val wire = out.toByteArray()

            assertEquals(0x81, wire[0].toInt() and 0xFF)
            assertTrue((wire[1].toInt() and 0x80) != 0, "Client frame must set MASK bit")
            val (decodedLen, offset) = when {
                size < 126 -> (wire[1].toInt() and 0x7F) to 2
                size <= 0xFFFF -> {
                    assertEquals(126, wire[1].toInt() and 0x7F)
                    val len16 = ((wire[2].toInt() and 0xFF) shl 8) or (wire[3].toInt() and 0xFF)
                    len16 to 4
                }
                else -> {
                    assertEquals(127, wire[1].toInt() and 0x7F)
                    var len64 = 0L
                    for (i in 0 until 8) {
                        len64 = (len64 shl 8) or (wire[2 + i].toLong() and 0xFFL)
                    }
                    len64.toInt() to 10
                }
            }
            assertEquals(size, decodedLen)
            val wireMask = wire.copyOfRange(offset, offset + 4)
            assertArrayEquals(mask, wireMask)
            val unmasked = ByteArray(size) { i ->
                (wire[offset + 4 + i].toInt() xor mask[i and 3].toInt()).toByte()
            }
            assertArrayEquals(payload, unmasked)
        }
    }

    @Test
    fun `readFrame parses short, 16-bit and 64-bit unmasked server frames`() {
        for (size in listOf(0, 12, 126, 70_000)) {
            val payload = ByteArray(size) { (it and 0xFF).toByte() }
            val wire = ByteArrayOutputStream()
            writeServerFrame(wire, fin = true, opcode = WebSocketFrames.OPCODE_TEXT, payload = payload)
            val frame = WebSocketFrames.readFrame(ByteArrayInputStream(wire.toByteArray()), 100_000)!!
            assertTrue(frame.fin)
            assertEquals(WebSocketFrames.OPCODE_TEXT, frame.opcode)
            assertArrayEquals(payload, frame.payload)
        }
    }

    @Test
    fun `readFrame rejects masked server frames, RSV bits, fragmented control and oversized frames`() {
        val maskedServer = byteArrayOf(0x81.toByte(), 0x80.toByte(), 1, 2, 3, 4)
        assertThrows(ConsoleWebSocket.ProtocolException::class.java) {
            WebSocketFrames.readFrame(ByteArrayInputStream(maskedServer), 1024)
        }

        val rsvSet = byteArrayOf(0xC1.toByte(), 0x00)
        assertThrows(ConsoleWebSocket.ProtocolException::class.java) {
            WebSocketFrames.readFrame(ByteArrayInputStream(rsvSet), 1024)
        }

        val fragmentedPing = byteArrayOf(0x09, 0x00)
        assertThrows(ConsoleWebSocket.ProtocolException::class.java) {
            WebSocketFrames.readFrame(ByteArrayInputStream(fragmentedPing), 1024)
        }

        val bigControl = byteArrayOf(0x89.toByte(), 126, 0, 126) + ByteArray(126)
        assertThrows(ConsoleWebSocket.ProtocolException::class.java) {
            WebSocketFrames.readFrame(ByteArrayInputStream(bigControl), 1024)
        }

        val oversized = ByteArrayOutputStream().also {
            writeServerFrame(it, fin = true, opcode = WebSocketFrames.OPCODE_TEXT, payload = ByteArray(200))
        }.toByteArray()
        assertThrows(ConsoleWebSocket.ProtocolException::class.java) {
            WebSocketFrames.readFrame(ByteArrayInputStream(oversized), 100)
        }
    }

    @Test
    fun `handshake, immediate text, fragmented message with interleaved ping-pong, and close work end-to-end`() {
        val receivedRequest = AtomicReference<String>()
        val pongPayload = AtomicReference<ByteArray>()
        val clientCloseCode = AtomicReference<Int>()
        val serverDone = CountDownLatch(1)

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val serverThread = Thread {
                try {
                    server.accept().use { peer ->
                        val input = BufferedInputStream(peer.getInputStream())
                        val out = peer.getOutputStream()
                        val req = readHttpHeaders(input)
                        receivedRequest.set(req)
                        val key = extractHeader(req, "Sec-WebSocket-Key")!!
                        val accept = WebSocketFrames.computeAcceptKey(key)

                        // Send 101 + an immediate text frame in the same write to verify no bytes are lost.
                        val combined = ByteArrayOutputStream()
                        combined.write(
                            (
                                "HTTP/1.1 101 Switching Protocols\r\n" +
                                    "Upgrade: websocket\r\n" +
                                    "Connection: keep-alive, Upgrade\r\n" +
                                    "Sec-WebSocket-Accept: $accept\r\n\r\n"
                                ).toByteArray(StandardCharsets.ISO_8859_1),
                        )
                        writeServerFrame(
                            combined,
                            fin = true,
                            opcode = WebSocketFrames.OPCODE_TEXT,
                            payload = """{"t":"agent","online":true}""".toByteArray(StandardCharsets.UTF_8),
                        )
                        out.write(combined.toByteArray())
                        out.flush()

                        // Send a fragmented notify frame interrupted by a Ping.
                        val part1 = """{"t":"notify","key":"box:42","""
                        val part2 = """"preview":"Hello from test"}"""
                        writeServerFrame(out, fin = false, opcode = WebSocketFrames.OPCODE_TEXT,
                            payload = part1.toByteArray(StandardCharsets.UTF_8))
                        val pingData = "heartbeat-1".toByteArray(StandardCharsets.UTF_8)
                        writeServerFrame(out, fin = true, opcode = WebSocketFrames.OPCODE_PING, payload = pingData)
                        out.flush()

                        val pong = readClientMaskedFrame(input)
                        assertEquals(WebSocketFrames.OPCODE_PONG, pong.opcode)
                        pongPayload.set(pong.payload)

                        writeServerFrame(out, fin = true, opcode = WebSocketFrames.OPCODE_CONTINUATION,
                            payload = part2.toByteArray(StandardCharsets.UTF_8))
                        writeServerFrame(out, fin = true, opcode = WebSocketFrames.OPCODE_CLOSE,
                            payload = WebSocketFrames.encodeClosePayload(1000, "bye"))
                        out.flush()

                        val closeReply = readClientMaskedFrame(input)
                        assertEquals(WebSocketFrames.OPCODE_CLOSE, closeReply.opcode)
                        clientCloseCode.set(WebSocketFrames.parseClosePayload(closeReply.payload).code)
                    }
                } finally {
                    serverDone.countDown()
                }
            }
            serverThread.start()

            val messages = CopyOnWriteArrayList<String>()
            var opened = false
            val client = ConsoleWebSocket(
                url = "ws://127.0.0.1:${server.localPort}/cc/ws",
                cookie = "tcs=abcdef1234567890abcdef",
                origin = "http://127.0.0.1:${server.localPort}",
                connectTimeoutMs = 5_000,
                readTimeoutMs = 5_000,
            )
            val result = client.connectAndRead(
                onOpen = { opened = true },
                onText = { messages += it },
            )

            assertTrue(serverDone.await(5, TimeUnit.SECONDS))
            assertTrue(opened)
            assertEquals(1000, result.code)
            assertEquals("bye", result.reason)
            assertEquals(
                listOf(
                    """{"t":"agent","online":true}""",
                    """{"t":"notify","key":"box:42","preview":"Hello from test"}""",
                ),
                messages,
            )
            assertEquals("heartbeat-1", String(pongPayload.get(), StandardCharsets.UTF_8))
            assertEquals(1000, clientCloseCode.get())
            val req = receivedRequest.get()
            assertTrue(req.startsWith("GET /cc/ws HTTP/1.1\r\n"))
            assertTrue(req.contains("Cookie: tcs=abcdef1234567890abcdef\r\n"))
            assertTrue(req.contains("Origin: http://127.0.0.1:${server.localPort}\r\n"))
        }
    }

    @Test
    fun `handshake throws HandshakeException on 401 and 403 and rejects bad accept key`() {
        for (status in listOf(401, 403)) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                Thread {
                    server.accept().use { peer ->
                        readHttpHeaders(peer.getInputStream())
                        peer.getOutputStream().write(
                            "HTTP/1.1 $status Forbidden\r\nContent-Length: 0\r\n\r\n"
                                .toByteArray(StandardCharsets.ISO_8859_1),
                        )
                        peer.getOutputStream().flush()
                    }
                }.start()

                val client = ConsoleWebSocket("ws://127.0.0.1:${server.localPort}/ws", connectTimeoutMs = 5_000)
                val ex = assertThrows(ConsoleWebSocket.HandshakeException::class.java) {
                    client.connectAndRead(onText = {})
                }
                assertEquals(status, ex.statusCode)
            }
        }

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            Thread {
                server.accept().use { peer ->
                    readHttpHeaders(peer.getInputStream())
                    peer.getOutputStream().write(
                        (
                            "HTTP/1.1 101 Switching Protocols\r\n" +
                                "Upgrade: websocket\r\n" +
                                "Connection: Upgrade\r\n" +
                                "Sec-WebSocket-Accept: wrong-accept-value\r\n\r\n"
                            ).toByteArray(StandardCharsets.ISO_8859_1),
                    )
                    peer.getOutputStream().flush()
                }
            }.start()

            val client = ConsoleWebSocket("ws://127.0.0.1:${server.localPort}/ws", connectTimeoutMs = 5_000)
            assertThrows(ConsoleWebSocket.ProtocolException::class.java) {
                client.connectAndRead(onText = {})
            }
        }
    }

    private fun writeServerFrame(out: OutputStream, fin: Boolean, opcode: Int, payload: ByteArray) {
        out.write((if (fin) 0x80 else 0) or opcode)
        val len = payload.size
        when {
            len < 126 -> out.write(len)
            len <= 0xFFFF -> {
                out.write(126)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(127)
                val len64 = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    out.write(((len64 ushr shift) and 0xFFL).toInt())
                }
            }
        }
        out.write(payload)
    }

    private fun readClientMaskedFrame(input: InputStream): WebSocketFrames.RawFrame {
        val b0 = input.read()
        val b1 = input.read()
        assertTrue((b1 and 0x80) != 0, "Client frame must be masked")
        val len7 = b1 and 0x7F
        val len = when {
            len7 < 126 -> len7
            len7 == 126 -> ((input.read() and 0xFF) shl 8) or (input.read() and 0xFF)
            else -> error("Unexpected 64-bit test frame")
        }
        val mask = ByteArray(4) { input.read().toByte() }
        val payload = ByteArray(len) { i -> (input.read() xor (mask[i and 3].toInt() and 0xFF)).toByte() }
        return WebSocketFrames.RawFrame((b0 and 0x80) != 0, b0 and 0x0F, payload)
    }

    private fun readHttpHeaders(input: InputStream): String {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) break
            buf.write(b)
            matched = when (matched) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
        }
        return buf.toString(StandardCharsets.ISO_8859_1)
    }

    private fun extractHeader(headers: String, name: String): String? =
        headers.split("\r\n")
            .firstOrNull { it.startsWith("$name:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
}
