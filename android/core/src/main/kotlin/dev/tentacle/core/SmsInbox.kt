package dev.tentacle.core

import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One row as read from the system SMS provider, before any policy is applied. */
data class SmsRecord(
    val id: Long,
    val threadId: Long,
    val address: String?,
    val body: String?,
    val dateMs: Long,
    val dateSentMs: Long?,
    /** Raw `Telephony.Sms.TYPE` value. */
    val type: Int,
    val read: Boolean,
    val subscriptionId: Int?,
)

data class SmsMessage(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    val dateSentMs: Long?,
    val box: String,
    val read: Boolean,
    val subscriptionId: Int?,
) {
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "id" to id, "thread_id" to threadId, "address" to address, "body" to body,
        "date_ms" to dateMs, "date_sent_ms" to dateSentMs, "box" to box, "read" to read,
        "subscription_id" to subscriptionId,
    )
}

/** Validated `GET /v1/sms` query. */
data class SmsQuery(
    val sinceMs: Long = 0,
    val waitSeconds: Int = 0,
    val box: String = "all",
    val address: String? = null,
    val text: String? = null,
    val limit: Int = SmsInbox.DEFAULT_LIMIT,
) {
    /** Provider `type` values to select, or null for every box. */
    val types: Set<Int>? get() = when (box) {
        "inbox" -> setOf(SmsInbox.TYPE_INBOX)
        "sent" -> setOf(SmsInbox.TYPE_SENT)
        else -> null
    }

    fun matches(message: SmsMessage): Boolean =
        message.dateMs > sinceMs &&
            (box == "all" || message.box == box) &&
            (address == null || message.address.contains(address, ignoreCase = true)) &&
            // Search the body actually shared, so hidden payment text cannot be probed.
            (text == null || message.body.contains(text, ignoreCase = true))

    companion object {
        /** Throws [ApiException] 400 for invalid input, mirroring the other feeds. */
        fun parse(query: Map<String, String>): SmsQuery {
            val since = query["since"]?.let {
                it.toLongOrNull() ?: throw ApiException(400, "bad_request", "Invalid since")
            } ?: 0L
            if (since < 0) throw ApiException(400, "bad_request", "Since must not be negative")
            val wait = query["wait"]?.let {
                it.toIntOrNull() ?: throw ApiException(400, "bad_request", "Invalid wait")
            } ?: 0
            if (wait !in 0..60) throw ApiException(400, "bad_request", "Wait must be between 0 and 60 seconds")
            val limit = query["limit"]?.let {
                it.toIntOrNull() ?: throw ApiException(400, "bad_request", "Invalid limit")
            } ?: SmsInbox.DEFAULT_LIMIT
            if (limit !in 1..SmsInbox.MAX_LIMIT) {
                throw ApiException(400, "bad_request", "Limit must be between 1 and ${SmsInbox.MAX_LIMIT}")
            }
            val box = query["box"]?.lowercase(Locale.ROOT) ?: "all"
            if (box !in setOf("inbox", "sent", "all")) {
                throw ApiException(400, "bad_request", "Box must be inbox, sent or all")
            }
            fun filter(key: String): String? {
                val value = query[key] ?: return null
                if (value.length > 200) throw ApiException(400, "bad_request", "$key is too long")
                return value.takeIf { it.isNotEmpty() }
            }
            return SmsQuery(since, wait, box, filter("address"), filter("q"), limit)
        }
    }
}

/** Read access to the platform SMS store. The Android implementation stays thin. */
interface SmsSource {
    fun permissionGranted(): Boolean

    /**
     * Visits rows with `date > sinceMs`, newest first, optionally limited to [types].
     * Stops as soon as [visit] returns false.
     */
    fun scan(sinceMs: Long, types: Set<Int>?, visit: (SmsRecord) -> Boolean)
}

/** Android-independent SMS sharing policy and long-poll coordination. Holds no messages. */
class SmsInbox(
    private val source: SmsSource,
    private val isEnabled: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Re-read the provider at least this often while waiting, in case a change signal is missed. */
    private val recheckMs: Long = 5_000,
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var generation = 0L

    val enabled: Boolean get() = isEnabled()

    /** Called by the provider observer and when the switch changes; wakes waiting requests. */
    fun notifyChanged() {
        lock.withLock {
            generation++
            changed.signalAll()
        }
    }

    fun query(query: SmsQuery): SmsResult {
        val enabled = isEnabled()
        val granted = source.permissionGranted()
        val messages = if (enabled && granted) read(query) else emptyList()
        // Turning sharing off during a read must not leak what was just read.
        val stillEnabled = enabled && isEnabled()
        return SmsResult(if (stillEnabled) messages else emptyList(), clock(), stillEnabled, granted)
    }

    /** Blocks up to [timeoutMs] for a matching message, returning early when sharing stops. */
    fun await(query: SmsQuery, timeoutMs: Long): SmsResult {
        require(timeoutMs >= 0) { "timeoutMs must not be negative" }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val seen = lock.withLock { generation }
            val result = query(query)
            val remaining = deadline - System.nanoTime()
            if (result.messages.isNotEmpty() || !result.enabled || !result.permissionGranted || remaining <= 0) {
                return result
            }
            lock.withLock {
                if (generation == seen) {
                    changed.awaitNanos(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(recheckMs)))
                }
            }
        }
    }

    private fun read(query: SmsQuery): List<SmsMessage> {
        val found = mutableListOf<SmsMessage>()
        source.scan(query.sinceMs, query.types) { record ->
            val message = normalize(record)
            if (query.matches(message)) found.add(message)
            found.size < query.limit
        }
        // Providers normally honour the sort order; enforce the contract regardless.
        return found.sortedWith(compareByDescending<SmsMessage> { it.dateMs }.thenByDescending { it.id })
    }

    companion object {
        const val DEFAULT_LIMIT = 200
        const val MAX_LIMIT = 500
        const val HIDDEN_PAYMENT_TEXT = PhoneNotifications.HIDDEN_PAYMENT_TEXT

        // Telephony.TextBasedSmsColumns.MESSAGE_TYPE_* values.
        const val TYPE_INBOX = 1
        const val TYPE_SENT = 2
        const val TYPE_DRAFT = 3
        const val TYPE_OUTBOX = 4
        const val TYPE_FAILED = 5
        const val TYPE_QUEUED = 6

        fun box(type: Int): String = when (type) {
            TYPE_INBOX -> "inbox"
            TYPE_SENT -> "sent"
            TYPE_DRAFT -> "draft"
            TYPE_OUTBOX -> "outbox"
            TYPE_FAILED -> "failed"
            TYPE_QUEUED -> "queued"
            else -> "other"
        }

        fun normalize(record: SmsRecord): SmsMessage {
            val body = record.body.orEmpty()
            return SmsMessage(
                id = record.id,
                threadId = record.threadId,
                address = record.address.orEmpty().trim(),
                body = if (VerificationCodes.isPaymentMessage(body)) HIDDEN_PAYMENT_TEXT else body,
                dateMs = record.dateMs.coerceAtLeast(0),
                dateSentMs = record.dateSentMs?.takeIf { it > 0 },
                box = box(record.type),
                read = record.read,
                subscriptionId = record.subscriptionId?.takeIf { it >= 0 },
            )
        }
    }
}

data class SmsResult(
    val messages: List<SmsMessage>,
    val nowMs: Long,
    val enabled: Boolean,
    val permissionGranted: Boolean,
) {
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "messages" to if (enabled) messages.map { it.toJson() } else emptyList<Any>(),
        "now_ms" to nowMs,
        "enabled" to enabled,
        "permission" to if (permissionGranted) "granted" else "denied",
    )
}
