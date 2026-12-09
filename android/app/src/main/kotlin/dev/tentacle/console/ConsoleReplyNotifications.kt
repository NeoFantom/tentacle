package dev.tentacle.console

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import dev.tentacle.AppLanguage
import dev.tentacle.AppLog
import dev.tentacle.MainActivity
import dev.tentacle.R
import dev.tentacle.core.ConsoleNotify
import dev.tentacle.core.ConsoleReplyEvent

/**
 * High-priority system notifications for AI Console reply completion.
 *
 * Uses a dedicated `IMPORTANCE_HIGH` channel (`console_replies`) separate from the low-priority
 * foreground service notification so heads-up alerts, vibration, sound, and wearable forwarders
 * (such as companion apps forwarding notifications to smart bands) trigger reliably.
 */
internal object ConsoleReplyNotifications {
    const val CHANNEL_ID = "console_replies"
    const val ACTION_OPEN_SESSION = "dev.tentacle.OPEN_CONSOLE_SESSION"
    const val EXTRA_SESSION_KEY = "console_session_key"
    private const val NOTIFICATION_ID = 100
    private const val SUMMARY_NOTIFICATION_ID = 101
    private const val GROUP_KEY = "dev.tentacle.console_replies"
    private const val TAG_PREFIX = "console:"

    fun createChannel(context: Context) {
        val localized = AppLanguage.wrap(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val channel = NotificationChannel(
            CHANNEL_ID,
            localized.getString(R.string.console_reply_channel),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = localized.getString(R.string.console_reply_channel_desc)
            enableVibration(true)
            setSound(soundUri, audioAttributes)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    fun post(context: Context, event: ConsoleReplyEvent): Boolean {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        if (!canPost(app, manager)) return false
        createChannel(app)
        val localized = AppLanguage.wrap(app)
        val title = ConsoleNotify.formatTitle(event)
        val body = ConsoleNotify.formatBody(event, localized.getString(R.string.console_reply_fallback))

        val openIntent = Intent(app, MainActivity::class.java)
            .setAction(ACTION_OPEN_SESSION)
            .setData(sessionIntentUri(event.key))
            .putExtra(EXTRA_SESSION_KEY, event.key)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(
            app,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val timestamp = if (event.ts > 0L) event.ts else System.currentTimeMillis()
        val notification = Notification.Builder(localized, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_server)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(tap)
            .setWhen(timestamp)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setGroup(GROUP_KEY)
            .build()

        return try {
            manager.notify(sessionTag(event.key), NOTIFICATION_ID, notification)
            syncGroupSummary(app, localized, manager)
            true
        } catch (_: SecurityException) {
            false
        } catch (error: RuntimeException) {
            AppLog.append("Console reply notification failed type=${error.javaClass.simpleName}")
            false
        }
    }

    fun cancel(context: Context, key: String) {
        if (key.isEmpty()) return
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.cancel(sessionTag(key), NOTIFICATION_ID)
        syncGroupSummary(app, AppLanguage.wrap(app), manager)
    }

    private fun syncGroupSummary(context: Context, localized: Context, manager: NotificationManager) {
        val childCount = runCatching {
            manager.activeNotifications.count {
                it.notification.group == GROUP_KEY &&
                    (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
            }
        }.getOrDefault(0)
        if (childCount < 2) {
            manager.cancel(GROUP_KEY, SUMMARY_NOTIFICATION_ID)
            return
        }
        val openConsole = PendingIntent.getActivity(
            context,
            SUMMARY_NOTIFICATION_ID,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_SESSION)
                .setData(Uri.Builder().scheme("tentacle-console").authority("summary").build())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val summary = Notification.Builder(localized, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_server)
            .setContentTitle(localized.getString(R.string.console_reply_group_title))
            .setContentText(localized.getString(R.string.console_reply_group_text, childCount))
            .setContentIntent(openConsole)
            .setGroup(GROUP_KEY)
            .setGroupSummary(true)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(GROUP_KEY, SUMMARY_NOTIFICATION_ID, summary) }
    }

    private fun canPost(context: Context, manager: NotificationManager): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun sessionTag(key: String): String = "$TAG_PREFIX$key"

    private fun sessionIntentUri(key: String): Uri = Uri.Builder()
        .scheme("tentacle-console")
        .authority("session")
        .appendPath(key)
        .build()
}
