package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConsoleNotifyTest {
    @Test
    fun `parseNotifyFrame parses valid relay notify events and ignores other frames`() {
        val raw = """
            {
              "t": "notify",
              "key": "workstation:12345",
              "machine": "workstation",
              "machineName": "Dev Box",
              "sid": "session-abc",
              "title": "Fix   reconnect\nloop",
              "account": "main",
              "cwd": "/home/user/projects/demo",
              "preview": "All tests pass now.\nReady to ship.",
              "ts": 1700000000123
            }
        """.trimIndent()
        val event = ConsoleNotify.parseNotifyFrame(raw)
        assertNotNull(event)
        assertEquals("workstation:12345", event!!.key)
        assertEquals("workstation", event.machine)
        assertEquals("Dev Box", event.machineName)
        assertEquals("session-abc", event.sid)
        assertEquals("Fix reconnect loop", event.title)
        assertEquals("main", event.account)
        assertEquals("/home/user/projects/demo", event.cwd)
        assertEquals("All tests pass now. Ready to ship.", event.preview)
        assertEquals(1700000000123L, event.ts)

        assertNull(ConsoleNotify.parseNotifyFrame("""{"t":"sessions","list":[{"title":"notify"}]}"""))
        assertNull(ConsoleNotify.parseNotifyFrame("""{"t":"agent","online":true}"""))
        assertNull(ConsoleNotify.parseNotifyFrame("""{"t":"notify","key":""}"""))
        assertNull(ConsoleNotify.parseNotifyFrame("""{"t":"notify","key":"bad key#1"}"""))
        assertNull(ConsoleNotify.parseNotifyFrame("""not valid json notify"""))
    }

    @Test
    fun `formatTitle prefers title, falls back to cwd leaf then key, and appends machineName`() {
        val withTitle = ConsoleReplyEvent(
            key = "box:1",
            machine = "box",
            machineName = "Workstation",
            sid = "s1",
            title = "Refactor parser",
            account = "main",
            cwd = "/home/user/projects/app",
            preview = "Done.",
            ts = 1L,
        )
        assertEquals("Refactor parser · Workstation", ConsoleNotify.formatTitle(withTitle))
        assertEquals("Done.", ConsoleNotify.formatBody(withTitle, "Reply finished"))

        val withCwdOnly = withTitle.copy(title = "", cwd = "/home/user/projects/tentacle/")
        assertEquals("tentacle · Workstation", ConsoleNotify.formatTitle(withCwdOnly))

        val withWindowsCwd = withTitle.copy(title = "", cwd = "C:\\Users\\demo\\repo\\")
        assertEquals("repo · Workstation", ConsoleNotify.formatTitle(withWindowsCwd))

        val withKeyOnly = withTitle.copy(title = "", cwd = "", machineName = "")
        assertEquals("box:1", ConsoleNotify.formatTitle(withKeyOnly))

        val emptyPreview = withTitle.copy(preview = "   ")
        assertEquals("Reply finished", ConsoleNotify.formatBody(emptyPreview, "Reply finished"))

        val longTitle = withTitle.copy(title = "A".repeat(80), machineName = "Lab")
        val formattedLong = ConsoleNotify.formatTitle(longTitle)
        assertTrue(formattedLong.endsWith("… · Lab"))
        assertTrue(formattedLong.length < 75)
    }

    @Test
    fun `ConsoleCookie extracts only the tcs cookie token`() {
        assertEquals("tcs=abcDEF_123-456", ConsoleCookie.extractTcs("tcs=abcDEF_123-456"))
        assertEquals(
            "tcs=token_value_1234567890",
            ConsoleCookie.extractTcs("other=1; tcs=token_value_1234567890; theme=dark"),
        )
        assertNull(ConsoleCookie.extractTcs(null))
        assertNull(ConsoleCookie.extractTcs("other=1; foo=bar"))
        assertNull(ConsoleCookie.extractTcs("tcs="))
        assertNull(ConsoleCookie.extractTcs("tcs=bad value with spaces"))
    }

    @Test
    fun `ConsoleReplyTracker suppresses exact and rapid duplicates while allowing distinct replies`() {
        val tracker = ConsoleReplyTracker(cooldownMs = 3_000L, maxTrackedSessions = 2)
        val first = ConsoleReplyEvent("box:1", "box", "Box", "s1", "Demo", "main", "/p", "Done", 1000L)

        assertTrue(tracker.shouldNotify(first, nowMs = 10_000L))
        // Exact same ts and preview suppressed even later.
        assertFalse(tracker.shouldNotify(first, nowMs = 20_000L))
        // Rapid identical preview within cooldown suppressed even with a different ts.
        assertFalse(tracker.shouldNotify(first.copy(ts = 1001L), nowMs = 12_000L))
        // Same preview after cooldown with a new ts is allowed.
        assertTrue(tracker.shouldNotify(first.copy(ts = 1002L), nowMs = 13_500L))
        // Distinct preview is allowed immediately.
        assertTrue(tracker.shouldNotify(first.copy(ts = 1003L, preview = "Next reply"), nowMs = 13_600L))
        // Different session key is independent.
        assertTrue(tracker.shouldNotify(first.copy(key = "box:2"), nowMs = 13_600L))
        // Third session evicts oldest tracked session ("box:1").
        assertTrue(tracker.shouldNotify(first.copy(key = "box:3"), nowMs = 13_700L))
        assertTrue(tracker.shouldNotify(first.copy(ts = 1003L, preview = "Next reply"), nowMs = 13_800L))
    }

    @Test
    fun `ConsoleReconnectPolicy backs off exponentially, resets on stable runs, and pauses on auth failure`() {
        val policy = ConsoleReconnectPolicy()
        assertEquals(2_000L, policy.onDisconnected(connectedDurationMs = 0L))
        assertEquals(4_000L, policy.onDisconnected(connectedDurationMs = 1_000L))
        assertEquals(8_000L, policy.onDisconnected(connectedDurationMs = 2_000L))
        assertEquals(16_000L, policy.onDisconnected(connectedDurationMs = 0L))
        assertEquals(32_000L, policy.onDisconnected(connectedDurationMs = 0L))
        assertEquals(60_000L, policy.onDisconnected(connectedDurationMs = 0L))
        assertEquals(60_000L, policy.onDisconnected(connectedDurationMs = 0L))

        // Stable connection resets backoff back to initial 2s.
        assertEquals(2_000L, policy.onDisconnected(connectedDurationMs = 10_000L))

        // Auth rejection blocks only the exact (url, cookie) pair.
        policy.markAuthRejected("wss://example.com/ws", "tcs=expired")
        assertTrue(policy.isAuthBlocked("wss://example.com/ws", "tcs=expired"))
        assertFalse(policy.isAuthBlocked("wss://example.com/ws", "tcs=fresh"))
        assertFalse(policy.isAuthBlocked("wss://other.example.com/ws", "tcs=expired"))

        assertTrue(ConsoleReconnectPolicy.isAuthFailureStatus(401))
        assertTrue(ConsoleReconnectPolicy.isAuthFailureStatus(403))
        assertFalse(ConsoleReconnectPolicy.isAuthFailureStatus(502))
        assertTrue(ConsoleReconnectPolicy.isAuthFailureCloseCode(1008))
        assertTrue(ConsoleReconnectPolicy.isAuthFailureCloseCode(4401))
        assertFalse(ConsoleReconnectPolicy.isAuthFailureCloseCode(1000))
    }
}
