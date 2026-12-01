package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConsoleBridgePolicyTest {
    @Test
    fun `allows the configured origin outside display pages`() {
        assertTrue(ConsoleBridgePolicy.allowed(
            "https://example.com/console/", "https://EXAMPLE.com:443/console/session?id=1#latest"))
        assertTrue(ConsoleBridgePolicy.allowed(
            "http://example.com:8080/console", "http://example.com:8080/console/"))
        assertTrue(ConsoleBridgePolicy.allowed(
            "https://example.com", "https://example.com/chat"))
    }

    @Test
    fun `rejects display pages relative to configured path`() {
        val configured = "https://example.com/console/?view=home#top"
        assertFalse(ConsoleBridgePolicy.allowed(configured, "https://example.com/console/pages"))
        assertFalse(ConsoleBridgePolicy.allowed(configured, "https://example.com/console/pages/"))
        assertFalse(ConsoleBridgePolicy.allowed(configured,
            "https://example.com/console/pages/~token/report/index.html?x=1#section"))
        assertFalse(ConsoleBridgePolicy.allowed(configured,
            "https://example.com/console/other/%2e%2e/pages/report/"))
        assertTrue(ConsoleBridgePolicy.allowed(configured, "https://example.com/pages/report/"))
        assertTrue(ConsoleBridgePolicy.allowed(configured, "https://example.com/console/pages-old/report/"))

        assertFalse(ConsoleBridgePolicy.allowed(
            "https://example.com/console", "https://example.com/console/pages/report/"))
    }

    @Test
    fun `rejects other origins and malformed URLs`() {
        val configured = "https://example.com/console/"
        assertFalse(ConsoleBridgePolicy.allowed(configured, "http://example.com/console/"))
        assertFalse(ConsoleBridgePolicy.allowed(configured, "https://example.com:8443/console/"))
        assertFalse(ConsoleBridgePolicy.allowed(configured, "https://other.example.com/console/"))
        assertFalse(ConsoleBridgePolicy.allowed(configured, "not a URL"))
        assertFalse(ConsoleBridgePolicy.allowed("garbage", "https://example.com/console/"))
        assertFalse(ConsoleBridgePolicy.allowed("", ""))
    }
}
