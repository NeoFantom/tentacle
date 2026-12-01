package dev.tentacle.console

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FaceSelectionTest {
    @Test fun `only a configured launcher defaults to console`() {
        assertTrue(consoleStartsInFront(configured = true, launcher = true))
        assertFalse(consoleStartsInFront(configured = false, launcher = true))
        assertFalse(consoleStartsInFront(configured = true, launcher = false))
        assertFalse(consoleStartsInFront(configured = false, launcher = false))
    }

    @Test fun `recreation preserves either face and the unconfigured setup form`() {
        assertFalse(consoleStartsInFront(configured = true, launcher = true, restoredConsole = false))
        assertTrue(consoleStartsInFront(configured = true, launcher = false, restoredConsole = true))
        assertTrue(consoleStartsInFront(configured = false, launcher = false, restoredConsole = true))
    }

    @Test fun `explicit face requests override restoration and can open setup`() {
        assertFalse(consoleStartsInFront(configured = true, launcher = true,
            restoredConsole = true, requestedConsole = false))
        assertTrue(consoleStartsInFront(configured = false, launcher = false,
            restoredConsole = false, requestedConsole = true))
    }

    @Test fun `pending release notes always start on the phone`() {
        assertFalse(consoleStartsInFront(configured = true, launcher = true, pendingNotes = true))
        assertFalse(consoleStartsInFront(configured = true, launcher = true,
            restoredConsole = true, requestedConsole = true, pendingNotes = true))
    }
}
