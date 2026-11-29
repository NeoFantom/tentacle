package dev.tentacle

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            dev.tentacle.update.AfterUpdate.onPackageReplaced(context)
        }
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            dev.tentacle.feed.NotificationListenerHealth.ensureBound(context, "boot")
            if (Settings(context).startOnBoot) ServerService.start(context)
        }
    }
}
