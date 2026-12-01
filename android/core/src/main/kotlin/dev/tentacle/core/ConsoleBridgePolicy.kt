package dev.tentacle.core

import java.net.URI

/** Restricts the phone bridge to the configured console, excluding uploaded display pages. */
object ConsoleBridgePolicy {
    fun allowed(configuredUrl: String, currentUrl: String): Boolean {
        if (!ConsoleUrl.sameOrigin(configuredUrl, currentUrl)) return false
        val configuredPath = webPath(configuredUrl) ?: return false
        val currentPath = webPath(currentUrl) ?: return false
        val basePath = configuredPath.let { if (it.endsWith('/')) it else "$it/" }
        val pagesPath = "${basePath}pages"
        return currentPath != pagesPath && !currentPath.startsWith("$pagesPath/")
    }

    private fun webPath(value: String): String? = try {
        val decoded = URI(value).path ?: return null
        URI(null, null, decoded, null).normalize().path.ifEmpty { "/" }
    } catch (_: Exception) {
        null
    }
}
