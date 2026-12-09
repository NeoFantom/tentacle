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

    /** Derives the relay WebSocket endpoint (`wss://...<base>ws` or `ws://...<base>ws`). */
    fun webSocketUrl(consoleUrl: String): String? {
        val uri = parseWebUri(consoleUrl) ?: return null
        val wsScheme = if (uri.scheme.equals("https", ignoreCase = true)) "wss" else "ws"
        val authority = authorityWithoutDefaultPort(uri)
        val basePath = consoleBasePath(uri)
        return "$wsScheme://$authority${basePath}ws"
    }

    /** Returns `scheme://host[:port]` (omitting default ports 80/443) for the HTTP Origin header. */
    fun origin(consoleUrl: String): String? {
        val uri = parseWebUri(consoleUrl) ?: return null
        val scheme = uri.scheme.lowercase()
        return "$scheme://${authorityWithoutDefaultPort(uri)}"
    }

    /** Builds the console page URL targeting a specific session (`<base>#s/<key>`). */
    fun sessionUrl(consoleUrl: String, key: String): String? {
        val uri = parseWebUri(consoleUrl) ?: return null
        if (!isValidSessionKey(key)) return null
        val scheme = uri.scheme.lowercase()
        val authority = authorityWithoutDefaultPort(uri)
        val basePath = consoleBasePath(uri)
        return "$scheme://$authority$basePath#s/$key"
    }

    /** Extracts the active session key from a same-origin console URL (`#s/<key>`), if present. */
    fun sessionKeyFromUrl(configuredUrl: String, currentUrl: String): String? {
        if (!sameOrigin(configuredUrl, currentUrl)) return null
        val uri = parseWebUri(currentUrl) ?: return null
        val fragment = uri.rawFragment ?: return null
        if (!fragment.startsWith("s/")) return null
        val key = fragment.substring(2)
        return key.takeIf { isValidSessionKey(it) }
    }

    /** Checks that a session key is safe to embed in a `#s/<key>` URL fragment. */
    fun isValidSessionKey(key: String): Boolean {
        if (key.isEmpty() || key.length > 200) return false
        return key.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == ':' || ch == '-' || ch == '_' || ch == '.'
        }
    }

    private fun authorityWithoutDefaultPort(uri: URI): String {
        val host = uri.host
        val isDefault = uri.port < 0 ||
            (uri.scheme.equals("http", ignoreCase = true) && uri.port == 80) ||
            (uri.scheme.equals("https", ignoreCase = true) && uri.port == 443)
        return if (isDefault) host else "$host:${uri.port}"
    }

    private fun consoleBasePath(uri: URI): String {
        val raw = uri.rawPath.orEmpty()
        val normalized = if (raw.endsWith("/index.html")) raw.removeSuffix("index.html") else raw
        return when {
            normalized.isEmpty() -> "/"
            normalized.endsWith('/') -> normalized
            else -> "$normalized/"
        }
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
