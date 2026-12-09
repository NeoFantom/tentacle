package dev.tentacle

import android.content.Context
import dev.tentacle.core.Tokens
import dev.tentacle.core.InstalledVersionHistory
import dev.tentacle.core.Json

class Settings(context: Context) {
    private val contextForCodes = context.applicationContext
    private val bundledUpdateRepo = context.getString(R.string.update_repo).trim()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val token: String
        get() = synchronized(tokenLock) {
            prefs.getString("token", null) ?: Tokens.generate().also {
                prefs.edit().putString("token", it).apply()
            }
        }

    fun regenerateToken(): String = synchronized(tokenLock) {
        Tokens.generate().also { prefs.edit().putString("token", it).apply() }
    }

    var port: Int
        get() = prefs.getInt("port", 8765)
        set(value) {
            require(value in 1024..65535) { "Port must be between 1024 and 65535" }
            prefs.edit().putInt("port", value).apply()
        }

    var codesEnabled: Boolean
        get() = prefs.getBoolean("codes_enabled", false)
        set(value) {
            prefs.edit().putBoolean("codes_enabled", value).apply()
            dev.tentacle.codes.CodeStores.get(contextForCodes).setEnabled(value)
        }

    var codesNotifications: Boolean
        get() = prefs.getBoolean("codes_notifications", false)
        set(value) { prefs.edit().putBoolean("codes_notifications", value).apply() }

    var phoneNotificationsEnabled: Boolean
        get() = prefs.getBoolean("phone_notifications_enabled", false)
        set(value) {
            prefs.edit().putBoolean("phone_notifications_enabled", value).apply()
            dev.tentacle.feed.PhoneNotificationStores.setEnabled(contextForCodes, value)
        }

    /** Off by default; while off the SMS endpoint reports `enabled:false` and reads nothing. */
    var smsEnabled: Boolean
        get() = prefs.getBoolean("sms_enabled", false)
        set(value) {
            prefs.edit().putBoolean("sms_enabled", value).apply()
            dev.tentacle.sms.SmsInboxes.changed(contextForCodes)
        }

    var phoneNotificationsIncludeOngoing: Boolean
        get() = prefs.getBoolean("phone_notifications_include_ongoing", false)
        set(value) { prefs.edit().putBoolean("phone_notifications_include_ongoing", value).apply() }

    var phoneNotificationsExcludedPackages: Set<String>
        get() = prefs.getStringSet("phone_notifications_excluded_packages", emptySet())!!.toSet()
        set(value) { prefs.edit().putStringSet("phone_notifications_excluded_packages", value.toSet()).apply() }

    var urgentAllowed: Boolean
        get() = prefs.getBoolean("urgent_allowed", false)
        set(value) {
            prefs.edit().putBoolean("urgent_allowed", value).apply()
            if (!value) dev.tentacle.notify.PhoneNotifications.stopAlarms(contextForCodes)
        }

    var ringStyle: String
        get() = prefs.getString("ring_style", "both")!!.takeIf { it in RING_STYLES } ?: "both"
        set(value) {
            require(value in RING_STYLES) { "Invalid ring style" }
            prefs.edit().putString("ring_style", value).apply()
        }

    var forcedAllowed: Boolean
        get() = prefs.getBoolean("forced_allowed", false)
        set(value) {
            prefs.edit().putBoolean("forced_allowed", value).apply()
            if (!value) dev.tentacle.notify.PhoneNotifications.stopForcedAlarms(contextForCodes)
        }

    var forcedVolumePercent: Int
        get() = prefs.getInt("forced_volume_percent", 100).coerceIn(10, 100)
        set(value) {
            require(value in 10..100) { "Alarm volume must be between 10 and 100 percent" }
            prefs.edit().putInt("forced_volume_percent", value).apply()
        }

    var forcedCapMinutes: Int
        get() = prefs.getInt("forced_cap_minutes", 10).takeIf { it in FORCED_CAPS } ?: 10
        set(value) {
            require(value in FORCED_CAPS) { "Invalid forced alert sound cap" }
            prefs.edit().putInt("forced_cap_minutes", value).apply()
        }

    var startOnBoot: Boolean
        get() = prefs.getBoolean("start_on_boot", prefs.getBoolean("started_once", false))
        set(value) { prefs.edit().putBoolean("start_on_boot", value).apply() }

    var keepAwake: Boolean
        get() = prefs.getBoolean("keep_awake", false)
        set(value) { prefs.edit().putBoolean("keep_awake", value).apply() }

    var tunnelEnabled: Boolean
        get() = prefs.getBoolean("tunnel_enabled", false)
        set(value) { prefs.edit().putBoolean("tunnel_enabled", value).apply() }

    var tunnelHost: String
        get() = prefs.getString("tunnel_host", "")!!
        set(value) { prefs.edit().putString("tunnel_host", value).apply() }

    var tunnelPort: Int
        get() = prefs.getInt("tunnel_port", DEFAULT_TUNNEL_PORT)
        set(value) { prefs.edit().putInt("tunnel_port", value).apply() }

    var tunnelUser: String
        get() = prefs.getString("tunnel_user", null) ?: DEFAULT_TUNNEL_USER
        set(value) { prefs.edit().putString("tunnel_user", value).apply() }

    var tunnelRemotePort: Int
        get() = prefs.getInt("tunnel_remote_port", DEFAULT_REMOTE_PORT)
        set(value) { prefs.edit().putInt("tunnel_remote_port", value).apply() }

    val trustedHostKey: String
        get() = prefs.getString("trusted_host_key", "")!!

    val trustedHostFingerprint: String
        get() = prefs.getString("trusted_host_fingerprint", "")!!

    val trustedHostEndpoint: String
        get() = prefs.getString("trusted_host_endpoint", "")!!

    @android.annotation.SuppressLint("ApplySharedPref") // Persist the complete pin before using the connection.
    fun trustHostKey(endpoint: String, key: String, fingerprint: String) {
        check(prefs.edit().putString("trusted_host_endpoint", endpoint)
            .putString("trusted_host_key", key).putString("trusted_host_fingerprint", fingerprint).commit())
    }

    var tailnetEnabled: Boolean
        get() = prefs.getBoolean("tailnet_enabled", false)
        set(value) { prefs.edit().putBoolean("tailnet_enabled", value).apply() }

    /** Empty selects Tailscale's default control server; any Headscale URL works. */
    var tailnetControlUrl: String
        get() = prefs.getString("tailnet_control_url", "")!!
        set(value) { prefs.edit().putString("tailnet_control_url", value).apply() }

    /** Optional pre-auth key for the first login. Never displayed; cleared once logged in. */
    var tailnetAuthKey: String
        get() = prefs.getString("tailnet_auth_key", "")!!
        set(value) { prefs.edit().putString("tailnet_auth_key", value).apply() }

    var tailnetHostname: String
        get() = prefs.getString("tailnet_hostname", null)?.takeIf { it.isNotEmpty() }
            ?: dev.tentacle.tailnet.TailnetLogic.defaultHostname(android.os.Build.MODEL ?: "")
        set(value) { prefs.edit().putString("tailnet_hostname", value).apply() }

    /** Control URL the saved node identity belongs to. */
    var tailnetStateControlUrl: String?
        get() = prefs.getString("tailnet_state_control_url", null)
        set(value) { prefs.edit().putString("tailnet_state_control_url", value).apply() }

    var publicUrl: String
        get() = prefs.getString("public_url", "")!!
        set(value) { prefs.edit().putString("public_url", value).apply() }

    var language: String
        get() = prefs.getString("language", "")!!
        set(value) { prefs.edit().putString("language", value).apply() }

    var consoleUrl: String
        get() = prefs.getString("console_url", "")!!
        set(value) { prefs.edit().putString("console_url", value).apply() }

    /** Background console reply notifications (on by default when the console is configured). */
    var consoleNotifyEnabled: Boolean
        get() = prefs.getBoolean("console_notify_enabled", true)
        set(value) { prefs.edit().putBoolean("console_notify_enabled", value).apply() }

    var updateSource: String
        get() = prefs.getString("update_source", null)
            ?: bundledUpdateRepo.takeIf { it.isNotEmpty() }
                ?.let { "https://api.github.com/repos/$it/releases/latest" }.orEmpty()
        set(value) { prefs.edit().putString("update_source", value).apply() }

    var dismissedUpdateVersion: String
        get() = prefs.getString("dismissed_update_version", "")!!
        set(value) { prefs.edit().putString("dismissed_update_version", value).apply() }

    var lastAutomaticUpdateCheckMillis: Long
        get() = prefs.getLong("last_automatic_update_check_millis", 0L)
        set(value) { prefs.edit().putLong("last_automatic_update_check_millis", value).apply() }

    var installedVersionHistory: List<String>
        get() = try {
            (Json.parse(prefs.getString("installed_version_history", "[]")!!) as? List<*>)
                ?.filterIsInstance<String>().orEmpty()
        } catch (_: Exception) { emptyList() }
        set(value) {
            prefs.edit().putString("installed_version_history",
                Json.stringify(InstalledVersionHistory.from(value).versions)).apply()
        }

    @android.annotation.SuppressLint("ApplySharedPref") // Both process startup and the replacement receiver record it.
    fun recordInstalledVersion(version: String = BuildConfig.VERSION_NAME) = synchronized(updateLock) {
        val history = installedVersionHistory
        val next = InstalledVersionHistory.from(history).append(version).versions
        if (next != history) check(prefs.edit().putString("installed_version_history", Json.stringify(next)).commit())
    }

    var notesShownVersion: String
        get() = prefs.getString("notes_shown_version", "")!!
        set(value) { prefs.edit().putString("notes_shown_version", value).apply() }

    var updateReopenHintDismissed: Boolean
        get() = prefs.getBoolean("update_reopen_hint_dismissed", false)
        set(value) { prefs.edit().putBoolean("update_reopen_hint_dismissed", value).apply() }

    val updateStartedMillis: Long
        get() = prefs.getLong("update_started_ms", 0L)

    val updateTargetVersion: String?
        get() = prefs.getString("update_target_version", null)

    @android.annotation.SuppressLint("ApplySharedPref") // Persist before PackageInstaller can replace this process.
    fun markUpdateStarted(version: String, nowMillis: Long) {
        check(prefs.edit().putLong("update_started_ms", nowMillis)
            .putString("update_target_version", version).commit())
    }

    /** Xiaomi autostart cannot be detected; the "needs attention" item hides once its page was opened. */
    var autostartOpened: Boolean
        get() = prefs.getBoolean("autostart_opened", false)
        set(value) { prefs.edit().putBoolean("autostart_opened", value).apply() }

    fun wasPermissionRequested(permission: String): Boolean = prefs.getBoolean("requested:$permission", false)

    fun markPermissionRequested(permission: String) {
        prefs.edit().putBoolean("requested:$permission", true).apply()
    }

    fun markStarted() { prefs.edit().putBoolean("started_once", true).apply() }

    companion object {
        const val PREFS_NAME = "tentacle"
        const val DEFAULT_TUNNEL_USER = "tentacle"
        const val DEFAULT_TUNNEL_PORT = 22
        const val DEFAULT_REMOTE_PORT = 8765
        val RING_STYLES = listOf("both", "vibrate", "sound")
        val FORCED_CAPS = listOf(5, 10, 15, 20, 30)
        private val tokenLock = Any()
        private val updateLock = Any()
    }
}
