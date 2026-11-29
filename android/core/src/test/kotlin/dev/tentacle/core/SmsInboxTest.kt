package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private class FakeSmsSource(var granted: Boolean = true) : SmsSource {
    val rows = mutableListOf<SmsRecord>()
    val scans = mutableListOf<Pair<Long, Set<Int>?>>()
    var visited = 0

    override fun permissionGranted() = granted

    @Synchronized
    override fun scan(sinceMs: Long, types: Set<Int>?, visit: (SmsRecord) -> Boolean) {
        scans.add(sinceMs to types)
        for (row in rows.sortedByDescending { it.dateMs }) {
            if (row.dateMs <= sinceMs || (types != null && row.type !in types)) continue
            visited++
            if (!visit(row)) return
        }
    }

    @Synchronized
    fun add(id: Long, date: Long, body: String, address: String = "10086", type: Int = SmsInbox.TYPE_INBOX) {
        rows.add(SmsRecord(id, 7, address, body, date, date - 3, type, read = false, subscriptionId = 1))
    }
}

class SmsInboxTest {
    private val source = FakeSmsSource()
    private var enabled = true
    private val inbox = SmsInbox(source, { enabled }, clock = { 99_000L }, recheckMs = 50)

    @Test
    fun `query parsing applies defaults and rejects invalid values`() {
        assertEquals(SmsQuery(), SmsQuery.parse(emptyMap()))
        val parsed = SmsQuery.parse(mapOf("since" to "5", "wait" to "60", "box" to "SENT",
            "address" to "123", "q" to "code", "limit" to "500"))
        assertEquals(SmsQuery(5, 60, "sent", "123", "code", 500), parsed)
        assertEquals(setOf(SmsInbox.TYPE_SENT), parsed.types)
        assertNull(SmsQuery.parse(mapOf("box" to "all", "address" to "", "q" to "")).types)
        assertNull(SmsQuery.parse(mapOf("address" to "")).address)
        listOf(
            mapOf("since" to "-1"), mapOf("since" to "x"), mapOf("wait" to "61"), mapOf("wait" to "-1"),
            mapOf("limit" to "0"), mapOf("limit" to "501"), mapOf("box" to "draft"),
            mapOf("q" to "x".repeat(201)),
        ).forEach { query ->
            val error = assertThrows(ApiException::class.java) { SmsQuery.parse(query) }
            assertEquals(400, error.status)
        }
    }

    @Test
    fun `box mapping covers every provider type`() {
        assertEquals(
            listOf("other", "inbox", "sent", "draft", "outbox", "failed", "queued", "other"),
            (0..7).map(SmsInbox::box),
        )
    }

    @Test
    fun `normalization hides payment bodies and cleans optional fields`() {
        val payment = SmsInbox.normalize(SmsRecord(1, 2, " 95588 ", "您尾号1234的卡消费100元，验证码 654321",
            10, 0, 1, true, -1))
        assertEquals(SmsInbox.HIDDEN_PAYMENT_TEXT, payment.body)
        assertEquals("95588", payment.address)
        assertNull(payment.dateSentMs)
        assertNull(payment.subscriptionId)
        val plain = SmsInbox.normalize(SmsRecord(3, 4, null, null, 20, 19, 2, false, 2))
        assertEquals("", plain.address)
        assertEquals("", plain.body)
        assertEquals(19L, plain.dateSentMs)
        assertEquals(2, plain.subscriptionId)
        assertEquals("sent", plain.box)
        assertEquals(
            listOf("id", "thread_id", "address", "body", "date_ms", "date_sent_ms", "box", "read", "subscription_id"),
            plain.toJson().keys.toList(),
        )
    }

    @Test
    fun `filters by since box address and text newest first with limit`() {
        source.add(1, 100, "【工信部】验证码123456 https://example.invalid", address = "1238100012")
        source.add(2, 200, "Hello there", address = "+15550001")
        source.add(3, 300, "Reply", address = "+15550001", type = SmsInbox.TYPE_SENT)
        source.add(4, 400, "Your PAYMENT code 1111", address = "12381")

        assertEquals(listOf(4L, 3L, 2L, 1L), inbox.query(SmsQuery()).messages.map { it.id })
        assertEquals(listOf(4L, 3L), inbox.query(SmsQuery(sinceMs = 200)).messages.map { it.id })
        assertEquals(listOf(3L), inbox.query(SmsQuery(box = "sent")).messages.map { it.id })
        assertEquals(setOf(SmsInbox.TYPE_SENT), source.scans.last().second)
        assertEquals(listOf(4L, 1L), inbox.query(SmsQuery(address = "12381")).messages.map { it.id })
        assertEquals(listOf(1L), inbox.query(SmsQuery(text = "验证码")).messages.map { it.id })
        // Searching never matches text hidden by the payment rule.
        assertEquals(emptyList<Long>(), inbox.query(SmsQuery(text = "1111")).messages.map { it.id })
        assertEquals(listOf(2L), inbox.query(SmsQuery(text = "HELLO")).messages.map { it.id })
        source.visited = 0
        assertEquals(listOf(4L, 3L), inbox.query(SmsQuery(limit = 2)).messages.map { it.id })
        assertEquals(2, source.visited)
    }

    @Test
    fun `disabled or denied returns nothing without reading the provider`() {
        source.add(1, 100, "hi")
        enabled = false
        val off = inbox.query(SmsQuery())
        assertFalse(off.enabled)
        assertEquals(emptyList<SmsMessage>(), off.messages)
        assertEquals(mapOf("messages" to emptyList<Any>(), "now_ms" to 99_000L, "enabled" to false,
            "permission" to "granted"), off.toJson())
        enabled = true
        source.granted = false
        val denied = inbox.query(SmsQuery())
        assertEquals("denied", denied.toJson()["permission"])
        assertTrue(denied.messages.isEmpty())
        assertTrue(source.scans.isEmpty())
    }

    @Test
    fun `await wakes on change and returns immediately when sharing stops`() {
        source.add(1, 100, "old")
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pending = pool.submit<SmsResult> { inbox.await(SmsQuery(sinceMs = 100), 5_000) }
            Thread.sleep(100)
            assertFalse(pending.isDone)
            source.add(2, 150, "new")
            inbox.notifyChanged()
            assertEquals(listOf(2L), pending.get(2, TimeUnit.SECONDS).messages.map { it.id })

            val stopped = pool.submit<SmsResult> { inbox.await(SmsQuery(sinceMs = 150), 5_000) }
            Thread.sleep(100)
            enabled = false
            inbox.notifyChanged()
            val result = stopped.get(2, TimeUnit.SECONDS)
            assertFalse(result.enabled)
            assertTrue(result.messages.isEmpty())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `await rechecks the provider when no change signal arrives and times out empty`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pending = pool.submit<SmsResult> { inbox.await(SmsQuery(), 3_000) }
            Thread.sleep(80)
            source.add(5, 500, "missed signal")
            assertEquals(listOf(5L), pending.get(2, TimeUnit.SECONDS).messages.map { it.id })
            val started = System.nanoTime()
            assertTrue(inbox.await(SmsQuery(sinceMs = 500), 200).messages.isEmpty())
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 150)
        } finally {
            pool.shutdownNow()
        }
    }
}

class SmsHttpTest {
    @TempDir
    lateinit var tempDir: Path

    private val loopback: String = InetAddress.getLoopbackAddress().hostAddress

    private fun server(inbox: SmsInbox?, sms: Map<String, Boolean>? = null): HttpServer {
        val root = Files.createDirectories(tempDir.resolve("primary")).toFile()
        return HttpServer(
            port = 0, bind = loopback, tokenProvider = { "token" },
            api = FileApi(listOf(StorageRoot("primary", root, "Internal"))),
            smsInbox = inbox,
            info = {
                PingInfo("0.1.0-test", "Test", 35, true, listOf(StorageRoot("primary", root, "Internal")),
                    "UTC", sms = sms)
            },
        ).also { it.start() }
    }

    private fun get(server: HttpServer, target: String, token: String = "token"): Pair<Int, String> {
        Socket(loopback, server.boundPort).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write(("GET $target HTTP/1.1\r\nHost: localhost\r\n" +
                "Authorization: Bearer $token\r\nConnection: close\r\n\r\n").toByteArray(StandardCharsets.US_ASCII))
            val text = socket.getInputStream().readBytes().toString(StandardCharsets.UTF_8)
            return text.substringAfter(' ').substringBefore(' ').toInt() to text.substringAfter("\r\n\r\n")
        }
    }

    @Test
    fun `sms endpoint requires a token returns json and validates the query`() {
        val source = FakeSmsSource().apply { add(1, 100, "【工信部】验证码123456", address = "12381000") }
        val server = server(SmsInbox(source, { true }), sms = mapOf("enabled" to true))
        try {
            assertEquals(401, get(server, "/v1/sms", token = "wrong").first)
            val (status, body) = get(server, "/v1/sms?address=12381&box=inbox&q=%E9%AA%8C%E8%AF%81%E7%A0%81")
            assertEquals(200, status)
            val json = Json.parse(body) as Map<*, *>
            assertEquals(true, json["enabled"])
            assertEquals("granted", json["permission"])
            val message = (json["messages"] as List<*>).single() as Map<*, *>
            assertEquals("12381000", message["address"])
            assertEquals("inbox", message["box"])
            assertEquals(400, get(server, "/v1/sms?limit=0").first)
            assertEquals(400, get(server, "/v1/sms?box=spam").first)
            val ping = Json.parse(get(server, "/v1/ping").second) as Map<*, *>
            assertEquals(mapOf("enabled" to true), ping["sms"])
        } finally {
            server.stop()
        }
    }

    @Test
    fun `sms endpoint is absent without an inbox and ping omits the field`() {
        val server = server(null)
        try {
            assertEquals(404, get(server, "/v1/sms").first)
            assertFalse((Json.parse(get(server, "/v1/ping").second) as Map<*, *>).containsKey("sms"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `sms endpoint reports sharing off immediately even while waiting`() {
        val server = server(SmsInbox(FakeSmsSource(), { false }))
        try {
            val started = System.nanoTime()
            val (status, body) = get(server, "/v1/sms?wait=30")
            assertEquals(200, status)
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
            val json = Json.parse(body) as Map<*, *>
            assertEquals(false, json["enabled"])
            assertEquals(emptyList<Any>(), json["messages"])
        } finally {
            server.stop()
        }
    }

    @Test
    fun `sms long poll wakes when a message lands`() {
        val source = FakeSmsSource()
        val inbox = SmsInbox(source, { true })
        val server = server(inbox)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pending = pool.submit<Pair<Int, String>> { get(server, "/v1/sms?since=10&wait=3") }
            Thread.sleep(200)
            source.add(9, 20, "fresh")
            inbox.notifyChanged()
            val (status, body) = pending.get(3, TimeUnit.SECONDS)
            assertEquals(200, status)
            assertEquals(listOf(9L), ((Json.parse(body) as Map<*, *>)["messages"] as List<*>)
                .map { ((it as Map<*, *>)["id"] as Number).toLong() })
        } finally {
            pool.shutdownNow()
            server.stop()
        }
    }
}
