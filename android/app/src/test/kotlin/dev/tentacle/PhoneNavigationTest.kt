package dev.tentacle

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PhoneNavigationTest {
    @Test fun `starts on home with nothing to go back to`() {
        val nav = PhoneNavigation()
        assertEquals(PhoneTab.HOME, nav.tab)
        assertNull(nav.page)
        assertFalse(nav.canGoBack)
        assertFalse(nav.back())
    }

    @Test fun `back closes the detail page, then returns home`() {
        val nav = PhoneNavigation()
        nav.open(PhonePage.SMS)
        assertEquals(PhoneTab.SETTINGS, nav.tab)
        assertEquals(PhonePage.SMS, nav.page)
        assertTrue(nav.back())
        assertEquals(PhoneTab.SETTINGS, nav.tab)
        assertNull(nav.page)
        assertTrue(nav.back())
        assertEquals(PhoneTab.HOME, nav.tab)
        assertFalse(nav.back())
    }

    @Test fun `each tab keeps its own detail page while another tab is shown`() {
        val nav = PhoneNavigation()
        nav.open(PhonePage.CODES)
        assertFalse(nav.select(PhoneTab.CONNECT))
        assertNull(nav.page)
        nav.select(PhoneTab.SETTINGS)
        assertEquals(PhonePage.CODES, nav.page)
    }

    @Test fun `reselecting the current tab returns it to its root`() {
        val nav = PhoneNavigation()
        nav.open(PhonePage.CONSOLE)
        assertTrue(nav.select(PhoneTab.SETTINGS))
        assertNull(nav.page)
        assertEquals(PhoneTab.SETTINGS, nav.tab)
    }

    @Test fun `recreation restores tab and pages and ignores unknown names`() {
        val nav = PhoneNavigation()
        nav.open(PhonePage.ALERTS)
        nav.select(PhoneTab.REQUESTS)
        val restored = PhoneNavigation(nav.snapshot())
        assertEquals(PhoneTab.REQUESTS, restored.tab)
        restored.select(PhoneTab.SETTINGS)
        assertEquals(PhonePage.ALERTS, restored.page)

        val odd = PhoneNavigation("tab=GONE;page=REMOVED;junk")
        assertEquals(PhoneTab.HOME, odd.tab)
        assertNull(odd.page)
    }
}
