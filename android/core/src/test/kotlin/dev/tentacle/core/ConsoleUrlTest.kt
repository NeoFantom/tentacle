package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConsoleUrlTest {
    @Test
    fun `normalize accepts http https and bare hosts`() {
        assertEquals("", ConsoleUrl.normalize("  "))
        assertEquals("http://10.0.2.2:9876/", ConsoleUrl.normalize(" http://10.0.2.2:9876/ "))
        assertEquals("https://example.com/console/", ConsoleUrl.normalize("https://example.com/console/"))
        assertEquals("https://example.com/console", ConsoleUrl.normalize("example.com/console"))
        assertEquals("https://[2001:db8::1]/console?q=one#latest",
            ConsoleUrl.normalize("[2001:db8::1]/console?q=one#latest"))
        assertEquals("HTTPS://EXAMPLE.COM/Console?next=%2Fchat",
            ConsoleUrl.normalize("HTTPS://EXAMPLE.COM/Console?next=%2Fchat"))
    }

    @Test
    fun `normalize rejects unsafe or malformed values`() {
        val rejected = listOf(
            "javascript:alert(1)",
            "file:///example",
            "content://example/item",
            "intent://example/#Intent;end",
            "data:text/html,hello",
            "ftp://example.com/console",
            "https://user@example.com/console",
            "https://user:password@example.com/console",
            "https:///console",
            "https://",
            "https://example.com:70000/",
            "https://example.com:/",
            "https://example.com/bad path",
            "https://example.com/bad\npath",
            "https://example.com/%zz"
        )
        rejected.forEach { assertNull(ConsoleUrl.normalize(it), it) }
    }

    @Test
    fun `same origin compares effective ports and case insensitively`() {
        assertTrue(ConsoleUrl.sameOrigin("https://example.com/console/", "https://EXAMPLE.COM/chat"))
        assertTrue(ConsoleUrl.sameOrigin("https://example.com:443/console/", "HTTPS://example.com/chat"))
        assertTrue(ConsoleUrl.sameOrigin("http://example.com/", "http://EXAMPLE.COM:80/path"))
        assertTrue(ConsoleUrl.sameOrigin("https://[2001:db8::1]/", "https://[2001:DB8::1]:443/path"))
        assertTrue(ConsoleUrl.sameOrigin("http://10.0.2.2:9876/", "http://10.0.2.2:9876/session"))

        assertFalse(ConsoleUrl.sameOrigin("https://example.com/", "http://example.com/"))
        assertFalse(ConsoleUrl.sameOrigin("https://example.com/", "https://example.com:8443/"))
        assertFalse(ConsoleUrl.sameOrigin("https://example.com/", "https://other.example.com/"))
        assertFalse(ConsoleUrl.sameOrigin("https://user@example.com/", "https://example.com/"))
        assertFalse(ConsoleUrl.sameOrigin("not a URL", "https://example.com/"))
    }

    @Test
    fun `webSocketUrl and origin derive relay endpoints cleanly`() {
        assertEquals("wss://example.com/cc/ws", ConsoleUrl.webSocketUrl("https://example.com/cc/"))
        assertEquals("wss://example.com/cc/ws", ConsoleUrl.webSocketUrl("https://example.com/cc"))
        assertEquals("wss://example.com/cc/ws", ConsoleUrl.webSocketUrl("https://example.com/cc/index.html?x=1#s/a:1"))
        assertEquals("wss://example.com/ws", ConsoleUrl.webSocketUrl("https://example.com"))
        assertEquals("ws://192.0.2.10:9876/ws", ConsoleUrl.webSocketUrl("http://192.0.2.10:9876/"))
        assertEquals("wss://[2001:db8::1]/console/ws", ConsoleUrl.webSocketUrl("https://[2001:db8::1]:443/console/"))
        assertNull(ConsoleUrl.webSocketUrl(""))
        assertNull(ConsoleUrl.webSocketUrl("ftp://example.com/"))

        assertEquals("https://example.com", ConsoleUrl.origin("https://example.com/cc/"))
        assertEquals("https://example.com", ConsoleUrl.origin("https://example.com:443/cc/"))
        assertEquals("http://192.0.2.10:9876", ConsoleUrl.origin("http://192.0.2.10:9876/console/"))
        assertEquals("http://example.com", ConsoleUrl.origin("http://example.com:80/"))
        assertEquals("https://[2001:db8::1]:8443", ConsoleUrl.origin("https://[2001:db8::1]:8443/cc/"))
    }

    @Test
    fun `sessionUrl and sessionKeyFromUrl round trip valid keys`() {
        assertEquals(
            "https://example.com/cc/#s/workstation:12345",
            ConsoleUrl.sessionUrl("https://example.com/cc/", "workstation:12345"),
        )
        assertEquals(
            "https://example.com/cc/#s/workstation:12345",
            ConsoleUrl.sessionUrl("https://example.com/cc?old=1#s/other:1", "workstation:12345"),
        )
        assertNull(ConsoleUrl.sessionUrl("https://example.com/cc/", ""))
        assertNull(ConsoleUrl.sessionUrl("https://example.com/cc/", "bad key/with#chars"))

        assertEquals(
            "workstation:12345",
            ConsoleUrl.sessionKeyFromUrl(
                "https://example.com/cc/",
                "https://example.com/cc/#s/workstation:12345",
            ),
        )
        assertNull(
            ConsoleUrl.sessionKeyFromUrl(
                "https://example.com/cc/",
                "https://other.example.com/cc/#s/workstation:12345",
            ),
        )
        assertNull(
            ConsoleUrl.sessionKeyFromUrl(
                "https://example.com/cc/",
                "https://example.com/cc/#other",
            ),
        )
    }
}
