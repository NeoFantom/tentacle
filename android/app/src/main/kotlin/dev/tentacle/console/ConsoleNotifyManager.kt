package dev.tentacle.console

import android.content.Context
import android.os.SystemClock
import android.webkit.CookieManager
import dev.tentacle.AppLog
import dev.tentacle.Settings
import dev.tentacle.core.ConsoleCookie
import dev.tentacle.core.ConsoleNotify
import dev.tentacle.core.ConsoleReconnectPolicy
import dev.tentacle.core.ConsoleReplyTracker
import dev.tentacle.core.ConsoleUrl
import dev.tentacle.core.ConsoleWebSocket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Maintains the background WebSocket connection to the console relay while [dev.tentacle.ServerService]
 * is running and posts high-priority notifications whenever any AI session finishes replying.
 */
internal class ConsoleNotifyManager(
    context: Context,
    private val settings: Settings,
) : AutoCloseable {
    private data class Target(
        val consoleUrl: String,
        val wsUrl: String,
        val origin: String,
        val cookie: String,
    )

    private val app = context.applicationContext
    private val lock = Any()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "tentacle-console-notify-sched").apply { isDaemon = true }
    }
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "tentacle-console-notify-ws").apply { isDaemon = true }
    }
    private val tracker = ConsoleReplyTracker()
    private val reconnectPolicy = ConsoleReconnectPolicy()

    private var closed = false
    private var generation = 0L
    private var activeTarget: Target? = null
    private var activeClient: ConsoleWebSocket? = null
    private var scheduledRetry: ScheduledFuture<*>? = null
    private var connected = false

    /** Re-evaluates settings and WebView cookies, connecting or reconnecting as needed. */
    fun refresh() {
        synchronized(lock) {
            if (closed) return
        }
        runCatching { scheduler.execute { refreshInternal() } }
    }

    private fun refreshInternal() {
        val enabled = settings.consoleNotifyEnabled
        val consoleUrl = settings.consoleUrl
        val wsUrl = if (enabled) ConsoleUrl.webSocketUrl(consoleUrl) else null
        val origin = if (enabled) ConsoleUrl.origin(consoleUrl) else null
        val cookie = if (wsUrl != null) readTcsCookie(consoleUrl) else null

        synchronized(lock) {
            if (closed) return
            if (!enabled || wsUrl == null || origin == null) {
                disconnectLocked(ConsoleNotifyStatus.Mode.OFF)
                reconnectPolicy.clearAuthBlock()
                return
            }
            if (cookie == null) {
                disconnectLocked(ConsoleNotifyStatus.Mode.NEEDS_LOGIN)
                return
            }
            if (reconnectPolicy.isAuthBlocked(wsUrl, cookie)) {
                disconnectLocked(ConsoleNotifyStatus.Mode.NEEDS_LOGIN)
                return
            }
            val nextTarget = Target(consoleUrl, wsUrl, origin, cookie)
            if (nextTarget == activeTarget && (connected || activeClient != null || scheduledRetry != null)) {
                return
            }
            reconnectPolicy.clearAuthBlock()
            disconnectLocked(ConsoleNotifyStatus.Mode.CONNECTING)
            activeTarget = nextTarget
            val gen = generation
            scheduleConnectLocked(gen, nextTarget, 0L)
        }
    }

    /** Accelerates reconnection after Android reports a network change while backing off. */
    fun onNetworkAvailable() {
        synchronized(lock) {
            if (closed || connected) return
            val target = activeTarget ?: return
            if (reconnectPolicy.isAuthBlocked(target.wsUrl, target.cookie)) return
            if (scheduledRetry != null) {
                scheduledRetry?.cancel(false)
                scheduledRetry = null
                reconnectPolicy.reset()
                scheduleConnectLocked(generation, target, NETWORK_SETTLE_MS)
            }
        }
    }

    override fun close() {
        val clientToAbort = synchronized(lock) {
            if (closed) return
            closed = true
            disconnectLocked(ConsoleNotifyStatus.Mode.OFF, abortInline = false)
        }
        if (clientToAbort != null) {
            Thread({ runCatching { clientToAbort.abort() } }, "tentacle-console-ws-close").apply {
                isDaemon = true
                start()
            }
        }
        scheduler.shutdownNow()
        worker.shutdownNow()
    }

    private fun disconnectLocked(
        nextMode: ConsoleNotifyStatus.Mode,
        abortInline: Boolean = true,
    ): ConsoleWebSocket? {
        generation++
        connected = false
        activeTarget = null
        scheduledRetry?.cancel(false)
        scheduledRetry = null
        val client = activeClient
        activeClient = null
        if (abortInline && client != null) {
            runCatching { client.abort() }
        }
        ConsoleNotifyStatus.publish(ConsoleNotifyStatus.State(nextMode))
        return client
    }

    private fun scheduleConnectLocked(expectedGen: Long, target: Target, delayMs: Long) {
        if (closed || expectedGen != generation) return
        scheduledRetry?.cancel(false)
        scheduledRetry = scheduler.schedule({
            val shouldRun = synchronized(lock) {
                if (closed || expectedGen != generation) return@schedule
                scheduledRetry = null
                true
            }
            if (shouldRun) {
                worker.execute { runSession(expectedGen, target) }
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun runSession(expectedGen: Long, target: Target) {
        val client = ConsoleWebSocket(
            url = target.wsUrl,
            cookie = target.cookie,
            origin = target.origin,
        )
        synchronized(lock) {
            if (closed || expectedGen != generation) return
            activeClient = client
            connected = false
            ConsoleNotifyStatus.publish(ConsoleNotifyStatus.State(ConsoleNotifyStatus.Mode.CONNECTING))
        }

        var openedAtMs = 0L
        var authRejected = false
        var errorSummary: String? = null
        try {
            val closeResult = client.connectAndRead(
                onOpen = {
                    openedAtMs = SystemClock.elapsedRealtime()
                    synchronized(lock) {
                        if (!closed && expectedGen == generation) {
                            connected = true
                            ConsoleNotifyStatus.publish(ConsoleNotifyStatus.State(ConsoleNotifyStatus.Mode.CONNECTED))
                        }
                    }
                    AppLog.append("Console notify connected")
                },
                onText = { frame -> handleTextFrame(frame) },
            )
            if (ConsoleReconnectPolicy.isAuthFailureCloseCode(closeResult.code)) {
                authRejected = true
                errorSummary = "close=${closeResult.code}"
            } else {
                errorSummary = "close=${closeResult.code ?: "eof"}"
            }
        } catch (e: ConsoleWebSocket.HandshakeException) {
            if (ConsoleReconnectPolicy.isAuthFailureStatus(e.statusCode)) {
                authRejected = true
            }
            errorSummary = "http=${e.statusCode}"
        } catch (e: Exception) {
            errorSummary = e.javaClass.simpleName
        } finally {
            runCatching { client.close() }
        }

        synchronized(lock) {
            if (activeClient === client) activeClient = null
            connected = false
            if (closed || expectedGen != generation) return

            if (authRejected) {
                reconnectPolicy.markAuthRejected(target.wsUrl, target.cookie)
                activeTarget = null
                ConsoleNotifyStatus.publish(ConsoleNotifyStatus.State(ConsoleNotifyStatus.Mode.NEEDS_LOGIN))
                AppLog.append("Console notify auth rejected ($errorSummary); waiting for sign-in")
                return
            }

            // Re-check cookie before scheduling retry in case the user logged out or refreshed login.
            val latestCookie = readTcsCookie(target.consoleUrl)
            if (latestCookie == null) {
                activeTarget = null
                ConsoleNotifyStatus.publish(ConsoleNotifyStatus.State(ConsoleNotifyStatus.Mode.NEEDS_LOGIN))
                AppLog.append("Console notify paused (no console cookie)")
                return
            }
            val nextTarget = if (latestCookie != target.cookie) {
                target.copy(cookie = latestCookie).also { activeTarget = it }
            } else target

            val connectedDuration = if (openedAtMs > 0L) SystemClock.elapsedRealtime() - openedAtMs else 0L
            val delayMs = reconnectPolicy.onDisconnected(connectedDuration)
            ConsoleNotifyStatus.publish(ConsoleNotifyStatus.State(ConsoleNotifyStatus.Mode.RECONNECTING))
            AppLog.append("Console notify disconnected ($errorSummary); retrying in ${delayMs / 1000}s")
            scheduleConnectLocked(expectedGen, nextTarget, delayMs)
        }
    }

    private fun handleTextFrame(rawJson: String) {
        val event = ConsoleNotify.parseNotifyFrame(rawJson) ?: return
        if (ConsoleForegroundState.isViewing(event.key)) return
        if (!tracker.shouldNotify(event, SystemClock.elapsedRealtime())) return
        val posted = ConsoleReplyNotifications.post(app, event)
        AppLog.append("Console reply notify key=${event.key} posted=$posted")
    }

    private fun readTcsCookie(consoleUrl: String): String? = runCatching {
        ConsoleCookie.extractTcs(CookieManager.getInstance().getCookie(consoleUrl))
    }.getOrNull()

    companion object {
        private const val NETWORK_SETTLE_MS = 500L
    }
}
