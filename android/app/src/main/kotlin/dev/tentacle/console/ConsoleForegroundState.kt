package dev.tentacle.console

import dev.tentacle.core.ConsoleUrl

/**
 * Tracks whether the Console face is actively visible in the foreground and which
 * session key (`#s/<key>`) is currently open, so reply notifications for that exact
 * session are suppressed while the owner is reading it.
 */
internal object ConsoleForegroundState {
    @Volatile
    private var currentViewingKey: String? = null

    fun update(activeConsole: Boolean, configuredUrl: String, currentUrl: String): String? {
        val viewing = if (activeConsole) ConsoleUrl.sessionKeyFromUrl(configuredUrl, currentUrl) else null
        currentViewingKey = viewing
        return viewing
    }

    fun clear() {
        currentViewingKey = null
    }

    fun isViewing(key: String): Boolean = key.isNotEmpty() && currentViewingKey == key
}
