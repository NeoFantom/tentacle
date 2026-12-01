package dev.tentacle.console

import android.app.Activity
import android.content.Intent
import android.os.Build
import dev.tentacle.R

/** Shared navigation contract for moving between the console and native phone screens. */
object PhoneNavigation {
    const val EXTRA_FROM_CONSOLE = "from_console"
    const val EXTRA_FROM_PHONE = "from_phone"
    const val EXTRA_SHOW_UPDATE = "show_update"

    fun configureNative(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN,
                R.anim.phone_up, R.anim.phone_stay)
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,
                R.anim.phone_stay, R.anim.phone_down)
        }
    }

    @Suppress("DEPRECATION")
    fun nativeOpened(activity: Activity) {
        if (Build.VERSION.SDK_INT < 34) {
            activity.overridePendingTransition(R.anim.phone_up, R.anim.phone_stay)
        }
    }

    @Suppress("DEPRECATION")
    fun nativeFinished(activity: Activity) {
        if (Build.VERSION.SDK_INT < 34) {
            activity.overridePendingTransition(R.anim.phone_stay, R.anim.phone_down)
        }
    }

    @Suppress("DEPRECATION")
    fun openConsole(activity: Activity) {
        activity.startActivity(Intent(activity, ConsoleActivity::class.java).putExtra(EXTRA_FROM_PHONE, true))
        if (Build.VERSION.SDK_INT < 34) {
            activity.overridePendingTransition(R.anim.phone_stay, R.anim.phone_down)
        }
    }
}
