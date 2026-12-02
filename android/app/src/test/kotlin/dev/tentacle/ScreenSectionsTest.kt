package dev.tentacle

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ScreenSectionsTest {
    @Test fun `a fresh screen keeps pairing details and connection forms collapsed`() {
        val sections = ScreenSections()
        ScreenSection.entries.forEach { assertFalse(sections.isOpen(it), it.name) }
    }

    @Test fun `closing one disclosure preserves the others`() {
        val sections = ScreenSections()
        sections.setOpen(ScreenSection.SERVER_SETUP, true)
        sections.setOpen(ScreenSection.SERVER_KEYS, true)
        sections.setOpen(ScreenSection.SERVER_SETUP, false)

        assertFalse(sections.isOpen(ScreenSection.SERVER_SETUP))
        assertTrue(sections.isOpen(ScreenSection.SERVER_KEYS))
        assertFalse(sections.isOpen(ScreenSection.TAILNET_ADVANCED))
    }

    @Test fun `recreation restores open and closed sections without sharing mutable state`() {
        val original = ScreenSections()
        original.setOpen(ScreenSection.PAIRING_DETAILS, true)
        original.setOpen(ScreenSection.TAILNET_ADVANCED, true)
        original.setOpen(ScreenSection.PAIRING_DETAILS, false)
        val saved = original.snapshot()
        val restored = ScreenSections(saved)
        saved.clear()
        original.setOpen(ScreenSection.TAILNET_ADVANCED, false)

        assertTrue(restored.isOpen(ScreenSection.TAILNET_ADVANCED))
        assertFalse(restored.isOpen(ScreenSection.PAIRING_DETAILS))
    }

    @Test fun `restoring ignores obsolete section names`() {
        // REQUESTS and SETTINGS were disclosures before the phone face had tabs.
        val sections = ScreenSections(listOf("REQUESTS", "SETTINGS", "SERVER_KEYS"))
        assertEquals(listOf("SERVER_KEYS"), sections.snapshot())
    }
}
