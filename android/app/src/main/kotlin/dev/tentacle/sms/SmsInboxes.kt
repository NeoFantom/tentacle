package dev.tentacle.sms

import android.content.Context
import android.database.ContentObserver
import android.provider.Telephony
import dev.tentacle.AppLog
import dev.tentacle.Settings
import dev.tentacle.core.SmsInbox

/** One process-wide live view of the SMS provider for HTTP workers. It stores no messages. */
object SmsInboxes {
    @Volatile private var instance: SmsInbox? = null
    @Volatile private var observing = false

    fun get(context: Context): SmsInbox {
        val app = context.applicationContext
        val inbox = instance ?: synchronized(this) {
            instance ?: SmsInbox(SmsProviderSource(app), { Settings(app).smsEnabled }).also { instance = it }
        }
        observe(app, inbox)
        return inbox
    }

    /**
     * Wakes waiting requests (so turning sharing off ends them at once) and starts observing
     * the provider if sharing and the permission now allow it.
     */
    fun changed(context: Context) {
        get(context).notifyChanged()
    }

    /**
     * Registering an observer on the SMS provider needs READ_SMS, which may be granted later;
     * retry on each use. Long-polls also re-read the provider every few seconds as a fallback.
     */
    private fun observe(app: Context, inbox: SmsInbox) {
        if (observing || !Settings(app).smsEnabled) return
        synchronized(this) {
            if (observing) return
            try {
                app.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true,
                    object : ContentObserver(null) {
                        override fun onChange(selfChange: Boolean) = inbox.notifyChanged()
                    })
                observing = true
                AppLog.append("SMS provider observer registered")
            } catch (_: SecurityException) {
                // Not granted yet.
            }
        }
    }
}
