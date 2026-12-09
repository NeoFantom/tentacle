package dev.tentacle.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ConsoleForegroundStateTest {
    @BeforeEach
    fun reset() {
        ConsoleForegroundState.clear()
    }

    @Test
    fun `suppresses only the exact session visible in an active foreground console`() {
        val base = "https://example.com/console/"
        val viewing = ConsoleForegroundState.update(
            activeConsole = true,
            configuredUrl = base,
            currentUrl = "https://example.com/console/#s/box:123",
        )
        assertEquals("box:123", viewing)
        assertTrue(ConsoleForegroundState.isViewing("box:123"))
        assertFalse(ConsoleForegroundState.isViewing("box:456"))

        // Switching to phone face or pausing clears suppression.
        assertNull(ConsoleForegroundState.update(false, base, "https://example.com/console/#s/box:123"))
        assertFalse(ConsoleForegroundState.isViewing("box:123"))

        // Different origin never suppresses.
        assertNull(ConsoleForegroundState.update(true, base, "https://other.example.com/console/#s/box:123"))
        assertFalse(ConsoleForegroundState.isViewing("box:123"))
    }
}
