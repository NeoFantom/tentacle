package dev.tentacle

/** The phone face's top-level destinations, in bottom-bar order. */
enum class PhoneTab { HOME, CONNECT, REQUESTS, SETTINGS }

/** Detail pages and their default tab; Home shortcuts keep their own stack. */
enum class PhonePage(val tab: PhoneTab) {
    ALERTS(PhoneTab.SETTINGS),
    CODES(PhoneTab.SETTINGS),
    PHONE_NOTIFICATIONS(PhoneTab.SETTINGS),
    SMS(PhoneTab.SETTINGS),
    CONSOLE(PhoneTab.SETTINGS),
    UPDATE_SOURCE(PhoneTab.SETTINGS),
}

/**
 * Bottom-navigation state: one selected tab, and at most one open detail page per tab.
 * Back closes the detail page, then returns to Home, then is left to the caller.
 */
class PhoneNavigation(saved: String? = null) {
    var tab: PhoneTab = PhoneTab.HOME
        private set
    private val pages = mutableMapOf<PhoneTab, PhonePage>()

    init {
        saved?.split(';')?.forEach { part ->
            val (key, value) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@forEach
            if (key == "tab") PhoneTab.entries.firstOrNull { it.name == value }?.let { tab = it }
            if (key == "page") PhonePage.entries.firstOrNull { it.name == value }?.let { pages[it.tab] = it }
            if (key == "homePage") PhonePage.entries.firstOrNull {
                it.name == value && it in homePages
            }?.let { pages[PhoneTab.HOME] = it }
        }
    }

    /** The detail page shown now, if the selected tab has one open. */
    val page: PhonePage? get() = pages[tab]

    val canGoBack: Boolean get() = page != null || tab != PhoneTab.HOME

    /** Selects [target]. Reselecting the current tab returns it to its root; returns true then. */
    fun select(target: PhoneTab): Boolean {
        if (target == tab) {
            pages.remove(tab)
            return true
        }
        tab = target
        return false
    }

    /** Home sharing shortcuts open details without switching the selected bottom tab. */
    fun open(target: PhonePage, fromHome: Boolean = false) {
        tab = if (fromHome && target in homePages) PhoneTab.HOME else target.tab
        pages[tab] = target
    }

    fun back(): Boolean = when {
        pages.remove(tab) != null -> true
        tab != PhoneTab.HOME -> { tab = PhoneTab.HOME; true }
        else -> false
    }

    fun snapshot(): String = (listOf("tab=${tab.name}") + pages.map { (owner, page) ->
        "${if (owner == PhoneTab.HOME) "homePage" else "page"}=${page.name}"
    }).joinToString(";")

    private companion object {
        val homePages = setOf(PhonePage.CODES, PhonePage.PHONE_NOTIFICATIONS, PhonePage.SMS)
    }
}
