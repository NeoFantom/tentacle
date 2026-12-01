package dev.tentacle.core

import java.net.URI

/** Validation and origin comparison for the owner-configured web console. */
object ConsoleUrl {
    private val explicitScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
    private val forbiddenScheme = Regex("^(javascript|file|content|intent|data):", RegexOption.IGNORE_CASE)

    /** Returns an HTTP(S) URL, an empty string for an empty setting, or null when invalid. */
    fun normalize(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        if (forbiddenScheme.containsMatchIn(trimmed)) return null

        val candidate = when {
            trimmed.startsWith("http:", ignoreCase = true) ||
                trimmed.startsWith("https:", ignoreCase = true) -> trimmed
            explicitScheme.containsMatchIn(trimmed) -> return null
            else -> "https://$trimmed"
        }
        return candidate.takeIf { parseWebUri(it) != null }
    }

    /** Compares scheme, host, and effective port using the HTTP default ports. */
    fun sameOrigin(base: String, url: String): Boolean {
        val left = parseWebUri(base) ?: return false
        val right = parseWebUri(url) ?: return false
        return left.scheme.equals(right.scheme, ignoreCase = true) &&
            left.host.equals(right.host, ignoreCase = true) &&
            effectivePort(left) == effectivePort(right)
    }

    private fun parseWebUri(value: String): URI? {
        val uri = try {
            URI(value)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme ?: return null
        if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) return null
        if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return null
        if (uri.rawAuthority?.endsWith(':') == true) return null
        if (uri.port !in -1..65535) return null
        return uri
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port >= 0 -> uri.port
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> 443
    }
}
