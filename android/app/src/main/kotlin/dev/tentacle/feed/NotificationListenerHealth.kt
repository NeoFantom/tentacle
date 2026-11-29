package dev.tentacle.feed

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import dev.tentacle.AppLog
import dev.tentacle.Settings
import dev.tentacle.codes.CodeNotificationListener

/**
 * Tracks whether the system has the app's notification listener bound, and asks it to rebind
 * when a vendor power mode (e.g. Xiaomi ultra battery saver) disconnected it and never came back.
 */
object NotificationListenerHealth {
    @Volatile var connected: Boolean = false
        private set

    internal fun onConnected() {
        connected = true
        AppLog.append("Notification listener connected")
    }

    internal fun onDisconnected(context: Context) {
        connected = false
        AppLog.append("Notification listener disconnected; requesting rebind")
        requestRebind(context)
    }

    /** Pure decision, unit-tested: only rebind when a consumer wants it and access exists. */
    fun shouldRebind(wanted: Boolean, accessGranted: Boolean, connected: Boolean): Boolean =
        wanted && accessGranted && !connected

    /** Call on service start, boot, activity resume and periodically while serving. */
    fun ensureBound(context: Context, reason: String) {
        val app = context.applicationContext
        val settings = Settings(app)
        val wanted = settings.phoneNotificationsEnabled || (settings.codesEnabled && settings.codesNotifications)
        if (!shouldRebind(wanted, accessGranted(app), connected)) return
        AppLog.append("Notification listener not connected ($reason); requesting rebind")
        requestRebind(app)
    }

    fun accessGranted(context: Context): Boolean {
        val component = component(context)
        if (Build.VERSION.SDK_INT >= 27) {
            return context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(component)
        }
        return android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == component }
    }

    private fun requestRebind(context: Context) {
        runCatching { NotificationListenerService.requestRebind(component(context)) }
            .onFailure { AppLog.append("Notification listener rebind request failed") }
    }

    private fun component(context: Context) =
        ComponentName(context.applicationContext, CodeNotificationListener::class.java)
}
