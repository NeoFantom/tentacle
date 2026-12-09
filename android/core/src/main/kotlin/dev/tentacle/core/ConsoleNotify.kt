package dev.tentacle.core

/** Parsed `t: "notify"` broadcast emitted by the console relay when an AI session finishes a reply. */
data class ConsoleReplyEvent(
    val key: String,
    val machine: String,
    val machineName: String,
    val sid: String,
    val title: String,
    val account: String,
    val cwd: String,
    val preview: String,
    val ts: Long,
)

/** Parsing and presentation helpers for console reply notifications. */
object ConsoleNotify {
    private const val MAX_LABEL_CHARS = 60
    private const val MAX_PREVIEW_CHARS = 200

    /** Parses a raw relay WebSocket JSON frame; returns null for non-`notify` or invalid frames. */
    fun parseNotifyFrame(rawJson: String): ConsoleReplyEvent? {
        if (!rawJson.contains("notify")) return null
        val obj = try {
            Json.parse(rawJson) as? Map<*, *>
        } catch (_: Exception) {
            return null
        } ?: return null
        if (obj["t"] != "notify") return null
        val key = (obj["key"] as? String)?.trim().orEmpty()
        if (!ConsoleUrl.isValidSessionKey(key)) return null
        return ConsoleReplyEvent(
            key = key,
            machine = cleanLine(obj["machine"] as? String),
            machineName = cleanLine(obj["machineName"] as? String),
            sid = cleanLine(obj["sid"] as? String),
            title = cleanLine(obj["title"] as? String),
            account = cleanLine(obj["account"] as? String),
            cwd = cleanLine(obj["cwd"] as? String),
            preview = cleanLine(obj["preview"] as? String).take(MAX_PREVIEW_CHARS),
            ts = (obj["ts"] as? Number)?.toLong() ?: 0L,
        )
    }

    /** Formats a concise notification title readable on both phone shade and smart bands. */
    fun formatTitle(event: ConsoleReplyEvent): String {
        val label = sessionLabel(event).let { truncate(it, MAX_LABEL_CHARS) }
        val host = event.machineName.trim()
        return if (host.isNotEmpty() && !label.equals(host, ignoreCase = true)) {
            "$label · $host"
        } else {
            label
        }
    }

    /** Formats notification body text, falling back when a reply has no text preview. */
    fun formatBody(event: ConsoleReplyEvent, fallback: String): String =
        event.preview.trim().ifEmpty { fallback }

    fun sessionLabel(event: ConsoleReplyEvent): String =
        event.title.trim().ifEmpty { lastPathSegment(event.cwd) }.ifEmpty { event.key }

    fun lastPathSegment(path: String): String {
        val trimmed = path.trim().trimEnd('/', '\\')
        if (trimmed.isEmpty()) return ""
        val slash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        return if (slash >= 0) trimmed.substring(slash + 1) else trimmed
    }

    private fun cleanLine(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        return buildString(value.length) {
            var lastWasSpace = true
            for (ch in value) {
                when {
                    ch == '\r' || ch == '\n' || ch == '\t' || ch == ' ' -> {
                        if (!lastWasSpace) {
                            append(' ')
                            lastWasSpace = true
                        }
                    }
                    ch < ' ' || ch == '\u007f' -> Unit
                    else -> {
                        append(ch)
                        lastWasSpace = false
                    }
                }
            }
        }.trim()
    }

    private fun truncate(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        return value.take(maxChars - 1).trimEnd() + "…"
    }
}

/** Extracts only the console session cookie (`tcs=...`) from a WebView Cookie header string. */
object ConsoleCookie {
    private val safeValue = Regex("^[A-Za-z0-9_-]+$")

    fun extractTcs(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        for (part in cookieHeader.split(';')) {
            val trimmed = part.trim()
            if (trimmed.startsWith("tcs=")) {
                val value = trimmed.substring(4).trim()
                if (safeValue.matches(value)) return "tcs=$value"
            }
        }
        return null
    }
}

/** Suppresses exact duplicate and rapid-fire duplicate notify frames per session key. */
class ConsoleReplyTracker(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val maxTrackedSessions: Int = DEFAULT_MAX_SESSIONS,
) {
    private data class Seen(val ts: Long, val preview: String, val postedAtMs: Long)

    private val seenByKey = linkedMapOf<String, Seen>()

    @Synchronized
    fun shouldNotify(event: ConsoleReplyEvent, nowMs: Long): Boolean {
        val prev = seenByKey[event.key]
        if (prev != null) {
            if (event.ts > 0L && event.ts == prev.ts && event.preview == prev.preview) {
                return false
            }
            val elapsed = nowMs - prev.postedAtMs
            if (elapsed in 0 until cooldownMs && event.preview == prev.preview) {
                return false
            }
        }
        // Re-insert so iteration order reflects most recently active session.
        seenByKey.remove(event.key)
        seenByKey[event.key] = Seen(event.ts, event.preview, nowMs)
        while (seenByKey.size > maxTrackedSessions) {
            val oldest = seenByKey.keys.firstOrNull() ?: break
            seenByKey.remove(oldest)
        }
        return true
    }

    @Synchronized
    fun clear() {
        seenByKey.clear()
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 3_000L
        const val DEFAULT_MAX_SESSIONS = 100
    }
}

/** Exponential backoff and auth-rejection gating for the background console WebSocket. */
class ConsoleReconnectPolicy(
    private val initialDelayMs: Long = INITIAL_DELAY_MS,
    private val maxDelayMs: Long = MAX_DELAY_MS,
    private val stableConnectionMs: Long = STABLE_CONNECTION_MS,
) {
    private var attempt = 0
    private var blockedUrl: String? = null
    private var blockedCookie: String? = null

    fun reset() {
        attempt = 0
    }

    fun clearAuthBlock() {
        blockedUrl = null
        blockedCookie = null
        attempt = 0
    }

    fun markAuthRejected(url: String, cookie: String) {
        blockedUrl = url
        blockedCookie = cookie
        attempt = 0
    }

    fun isAuthBlocked(url: String, cookie: String): Boolean =
        blockedUrl == url && blockedCookie == cookie

    /** Resets backoff if the previous connection stayed healthy long enough. */
    fun onDisconnected(connectedDurationMs: Long): Long {
        if (connectedDurationMs >= stableConnectionMs) {
            attempt = 0
        }
        return nextDelayMillis()
    }

    fun nextDelayMillis(): Long {
        val shift = attempt.coerceAtMost(10)
        val delay = (initialDelayMs shl shift).coerceAtMost(maxDelayMs)
        attempt++
        return delay
    }

    companion object {
        const val INITIAL_DELAY_MS = 2_000L
        const val MAX_DELAY_MS = 60_000L
        const val STABLE_CONNECTION_MS = 5_000L

        fun isAuthFailureStatus(statusCode: Int): Boolean = statusCode == 401 || statusCode == 403
        fun isAuthFailureCloseCode(closeCode: Int?): Boolean = closeCode == 1008 || closeCode == 4401
    }
}
