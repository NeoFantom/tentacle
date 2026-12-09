package dev.tentacle

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as SystemSettings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.tentacle.core.IpAddresses
import dev.tentacle.core.InstalledVersionHistory
import dev.tentacle.core.ReleaseNotes
import dev.tentacle.core.AppRequest
import dev.tentacle.core.ConsoleUrl
import dev.tentacle.core.RequestStore
import dev.tentacle.core.RequestText
import dev.tentacle.core.ServerInfo
import dev.tentacle.core.ServerInfoParser
import dev.tentacle.console.ConsoleFace
import dev.tentacle.console.ConsoleNotifyStatus
import dev.tentacle.console.ConsoleReplyNotifications
import dev.tentacle.console.FaceDeck
import dev.tentacle.console.FaceTopBar
import dev.tentacle.console.consoleStartsInFront
import dev.tentacle.tailnet.TailnetLogic
import dev.tentacle.tailnet.TailnetStatus
import dev.tentacle.tunnel.TunnelKeys
import dev.tentacle.tunnel.TunnelLogic
import dev.tentacle.tunnel.TunnelStatus
import dev.tentacle.update.AppUpdater
import dev.tentacle.update.AfterUpdate
import dev.tentacle.update.AfterUpdatePolicy
import dev.tentacle.update.ReleaseAsset
import dev.tentacle.update.ReleaseInfo
import dev.tentacle.update.Releases
import dev.tentacle.update.UpdateState
import dev.tentacle.update.UpdatePrompt
import java.net.InetAddress

/**
 * Hosts the live phone and console faces. The phone face is a small app of its own:
 * a status pill, the flip ball and the inbox bell on top, four destinations at the
 * bottom (Home, Connect, Improve, Settings) and detail pages opened from Settings.
 * Home answers "is it working, can the computer reach me, what do I share, what needs
 * fixing"; the other tabs hold one job each.
 */
class MainActivity : Activity() {
    private enum class Tone { GOOD, WARN, BAD, NEUTRAL, BUSY }
    private enum class ButtonKind { PRIMARY, TONAL, OUTLINE }

    private lateinit var settings: Settings
    private lateinit var screenSections: ScreenSections
    private lateinit var nav: PhoneNavigation
    private lateinit var pageHost: FrameLayout
    private lateinit var pageHeader: LinearLayout
    private lateinit var pageHeaderTitle: TextView
    private lateinit var bottomBar: PhoneBottomBar
    private val tabScrolls = linkedMapOf<PhoneTab, ScrollView>()
    private val tabColumns = mutableMapOf<PhoneTab, LinearLayout>()
    private val pageScrolls = linkedMapOf<PhonePage, ScrollView>()
    private val pageColumns = mutableMapOf<PhonePage, LinearLayout>()
    /** The scroll view of whatever page is showing now. */
    private val scroll: ScrollView get() = nav.page?.let(pageScrolls::getValue) ?: tabScrolls.getValue(nav.tab)
    private lateinit var faces: FaceDeck
    private var consoleFace: ConsoleFace? = null
    private var backCallback: OnBackInvokedCallback? = null
    private var debugConsolePending = false
    private var returnToConsoleAfterNotes = false

    private lateinit var updateBanner: LinearLayout
    private lateinit var updateBannerText: TextView
    private lateinit var installUpdate: Button
    private lateinit var allowUpdates: Button

    private lateinit var hero: LinearLayout
    private lateinit var heroBadge: TextView
    private lateinit var heroTitle: TextView
    private lateinit var heroText: TextView
    private lateinit var startStop: Button
    private lateinit var ways: LinearLayout
    private lateinit var phoneTopBar: FaceTopBar
    private var debugFlipsRemaining = 0
    private val debugFlip = object : Runnable {
        override fun run() {
            if (!BuildConfig.DEBUG || !activityVisible || debugFlipsRemaining <= 0) return
            faces.toggle()
            debugFlipsRemaining--
            if (debugFlipsRemaining > 0) faces.postDelayed(this, 1_200L)
        }
    }

    private lateinit var attentionCard: LinearLayout
    private lateinit var attentionItems: LinearLayout

    private lateinit var pairCard: LinearLayout
    private lateinit var settingsTop: TextView
    private lateinit var connectMore: Expander
    private lateinit var pairs: LinearLayout
    private lateinit var tokenText: TextView
    private lateinit var showToken: Button

    private lateinit var requestStore: RequestStore
    private lateinit var requestText: EditText
    private lateinit var requestCounter: TextView
    private lateinit var requestSend: Button
    private lateinit var requestServerNote: TextView
    private lateinit var requestBug: Button
    private lateinit var computerStatus: TextView
    private lateinit var requestHistory: LinearLayout

    private lateinit var tailnetCard: LinearLayout
    private lateinit var tailnetSwitch: Switch
    private lateinit var tailnetStatusText: TextView
    private lateinit var tailnetHint: TextView
    private lateinit var tailnetLogin: Button
    private lateinit var tailnetLogout: Button
    private lateinit var tailnetKey: EditText
    private lateinit var tailnetAdvanced: Expander

    private lateinit var serverCard: LinearLayout
    private lateinit var tunnelSwitch: Switch
    private lateinit var tunnelStatusText: TextView
    private lateinit var serverTarget: TextView
    private lateinit var cloudflareWarning: TextView
    private lateinit var serverSetup: Expander
    private lateinit var serverKeys: Expander
    private lateinit var pasteBox: EditText
    private lateinit var recognizedText: TextView
    private lateinit var hostField: EditText
    private lateinit var portField: EditText
    private lateinit var userField: EditText
    private lateinit var remoteField: EditText
    private lateinit var publicUrlField: EditText
    private lateinit var keyText: TextView
    private lateinit var hostFingerprint: TextView
    private lateinit var trustNewKey: Button

    private lateinit var sharedCodesRow: ListRow
    private lateinit var sharedNotificationsRow: ListRow
    private lateinit var sharedSmsRow: ListRow
    private lateinit var codesRow: ListRow
    private lateinit var phoneNotificationsRow: ListRow
    private lateinit var smsRow: ListRow
    private lateinit var alertsRow: ListRow
    private lateinit var alertHistoryRow: ListRow
    private lateinit var consoleRow: ListRow
    private lateinit var portRow: ListRow
    private lateinit var languageRow: ListRow
    private lateinit var updateRow: ListRow
    private lateinit var updateSourceRow: ListRow
    private lateinit var boot: Switch
    private lateinit var phoneNotificationsSwitch: Switch
    private lateinit var phoneNotificationsOngoing: Switch
    private lateinit var phoneNotificationsStatus: TextView
    private lateinit var phoneNotificationsCount: TextView
    private lateinit var phoneNotificationsHelp: LinearLayout
    private lateinit var codesSwitch: Switch
    private lateinit var smsSwitch: Switch
    private lateinit var smsStatus: TextView
    private lateinit var smsPermissionHelp: LinearLayout
    private var smsXiaomiHelp: TextView? = null
    private lateinit var urgentSwitch: Switch
    private lateinit var notifyHelp: LinearLayout
    private lateinit var testUrgent: Button
    private lateinit var forcedSwitch: Switch
    private lateinit var testForced: Button
    private lateinit var ringStyleButton: Button
    private lateinit var forcedCapButton: Button
    private lateinit var forcedVolume: SeekBar
    private lateinit var forcedVolumeLabel: TextView
    private lateinit var questionsLabel: TextView
    private lateinit var codesNotificationsSwitch: Switch
    private lateinit var codesStatus: TextView
    private lateinit var codesAccessHelp: LinearLayout
    private lateinit var codesSmsHelp: LinearLayout
    private var codesXiaomiHelp: TextView? = null
    private lateinit var updateSourceField: EditText
    private lateinit var consoleUrlText: TextView
    private lateinit var consoleUrlField: EditText
    private lateinit var consoleNotifySwitch: Switch
    private lateinit var consoleNotifyStatusText: TextView
    private var lastConsoleUrl = ""

    private var statusSubscription: AutoCloseable? = null
    private var tunnelSubscription: AutoCloseable? = null
    private var tailnetSubscription: AutoCloseable? = null
    private var updateSubscription: AutoCloseable? = null
    private var requestSubscription: AutoCloseable? = null
    private var consoleNotifySubscription: AutoCloseable? = null
    private var openLoginWhenReady = false
    private var installRequested = false
    private var activityVisible = false
    private var updatePromptDialog: AlertDialog? = null
    private var whatsNewDialog: AlertDialog? = null
    private var afterUpdate = false
    private var debugShowWhatsNew = false
    private var debugUpdateSourceChanged = false
    private var tokenVisible = false
    private var updating = false
    private var lastTunnelError: TunnelStatus.Error? = null
    private var requestRefreshActive = false
    private val requestRefresh = object : Runnable {
        override fun run() {
            if (!requestRefreshActive) return
            refreshRequests()
            refreshCodes()
            refreshPhoneNotifications()
            refreshSms()
            pageHost.postDelayed(this, REQUEST_REFRESH_MS)
        }
    }
    @Volatile private var cloudflareCheck = 0

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        val launcherStart = isLauncherIntent(intent)
        AfterUpdate.cancelNotification(this)
        requestStore = RequestStores.get(this)
        screenSections = ScreenSections(savedInstanceState?.getStringArrayList(SECTIONS_STATE))
        nav = PhoneNavigation(savedInstanceState?.getString(NAV_STATE))
        if (savedInstanceState == null && settings.tunnelEnabled && settings.tunnelHost.isBlank()) {
            screenSections.setOpen(ScreenSection.SERVER_SETUP, true)
        }
        buildScreen()
        savedInstanceState?.getString(REQUEST_DRAFT_STATE)?.let { requestText.setText(it) }
        handlePhoneIntent(intent)
        handleDebugIntent(intent)
        AppUpdater.initialize(this)
        handleDebugUpdate(intent)
        handleUpdateIntent(intent)
        debugShowWhatsNew = debugShowWhatsNew || savedInstanceState?.getBoolean("notes_open") == true
        val pendingNotes = notesPending()
        returnToConsoleAfterNotes = savedInstanceState?.getBoolean("console_after_notes")
            ?: (pendingNotes && settings.consoleUrl.isNotEmpty())
        val requestedSessionKey = extractConsoleSessionKey(intent)
        val openConsoleNotification = requestedSessionKey != null || isConsoleSessionIntent(intent)
        ensureConsole(savedInstanceState?.getBundle("console_face"), initialSessionKey = requestedSessionKey)
        val requestedFace = debugFace(intent) ?: true.takeIf { debugConsolePending || openConsoleNotification }
        val consoleFirst = consoleStartsInFront(settings.consoleUrl.isNotEmpty(), launcherStart,
            savedInstanceState?.getBoolean("console_front"), requestedFace, pendingNotes)
        debugConsolePending = false
        if (consoleFirst) showConsole(animate = false)
        savedInstanceState?.getIntArray(SCROLL_STATE)?.let { positions ->
            allScrolls().zip(positions.toList()).forEach { (view, y) -> view.post { view.scrollTo(0, y) } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        faces.stopFlip()
        val launcherStart = isLauncherIntent(intent)
        val requestedSessionKey = extractConsoleSessionKey(intent)
        val openConsoleNotification = requestedSessionKey != null || isConsoleSessionIntent(intent)
        val requestedFace = debugFace(intent)
            ?: true.takeIf { openConsoleNotification || (BuildConfig.DEBUG && intent.getBooleanExtra("open_console", false)) }
        // Native entry points must reveal the phone before processing dialogs or installation.
        if (!consoleStartsInFront(settings.consoleUrl.isNotEmpty(), launcherStart, requestedConsole = requestedFace)) {
            faces.showConsole(false, animate = false)
        }
        handlePhoneIntent(intent)
        handleDebugIntent(intent)
        handleDebugUpdate(intent)
        syncConsoleFace()
        if (requestedSessionKey != null) {
            ensureConsole().openSession(requestedSessionKey)
        }
        handleUpdateIntent(intent)
        val consoleRequested = consoleStartsInFront(settings.consoleUrl.isNotEmpty(), launcherStart,
            requestedConsole = requestedFace)
        debugConsolePending = false
        if (notesPending() || whatsNewDialog != null) {
            returnToConsoleAfterNotes = settings.consoleUrl.isNotEmpty()
            maybeShowWhatsNew()
        } else if (consoleRequested) showConsole(animate = requestedFace == null)
    }

    private fun extractConsoleSessionKey(intent: Intent): String? {
        val key = intent.getStringExtra(ConsoleReplyNotifications.EXTRA_SESSION_KEY)
            ?.takeIf { ConsoleUrl.isValidSessionKey(it) }
        if (intent.hasExtra(ConsoleReplyNotifications.EXTRA_SESSION_KEY)) {
            intent.removeExtra(ConsoleReplyNotifications.EXTRA_SESSION_KEY)
        }
        return key
    }

    private fun isConsoleSessionIntent(intent: Intent): Boolean {
        if (intent.action != ConsoleReplyNotifications.ACTION_OPEN_SESSION) return false
        intent.action = null
        return true
    }

    private fun isLauncherIntent(intent: Intent): Boolean =
        intent.action == Intent.ACTION_MAIN &&
            intent.categories == setOf(Intent.CATEGORY_LAUNCHER) &&
            intent.data == null && intent.extras?.isEmpty != false

    private fun handlePhoneIntent(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_SHOW_UPDATE, false)) return
        intent.removeExtra(EXTRA_SHOW_UPDATE)
        goHome()
    }

    private fun debugFace(intent: Intent): Boolean? {
        if (!BuildConfig.DEBUG) return null
        val face = intent.getStringExtra("show_face")
        intent.removeExtra("show_face")
        return when (face) { "phone" -> false; "console" -> true; else -> null }
    }

    private fun ensureConsole(state: Bundle? = null, initialSessionKey: String? = null): ConsoleFace {
        consoleFace?.let { return it }
        val face = ConsoleFace(
            this,
            state,
            ::openPhoneFromConsole,
            ::updateFaceNavigation,
            {
                syncConsoleSettings()
                updateFaceNavigation()
            },
            initialSessionKey = initialSessionKey,
        )
        consoleFace = face
        faces.setConsole(face.view)
        face.active = activityVisible && faces.consoleOnTop && !faces.flipping
        if (activityVisible) face.resume()
        return face
    }

    private fun syncConsoleFace() {
        if (settings.consoleUrl.isNotEmpty()) ensureConsole()
        consoleFace?.syncAddress()
        updateFaceNavigation()
    }

    private fun showConsole(animate: Boolean = true) {
        if (whatsNewDialog != null) return
        ensureConsole().syncAddress()
        faces.showConsole(true, animate)
    }

    private fun openPhoneFromConsole(target: String) {
        if (faces.flipping || !faces.consoleOnTop) return
        faces.showConsole(false) {
            when (target) {
                "alerts" -> startActivity(Intent(this, dev.tentacle.notify.NotificationHistoryActivity::class.java))
                "phone", "update" -> goHome()
            }
        }
    }

    private fun handleFaceBack(): Boolean {
        if (faces.flipping) return true
        if (faces.consoleOnTop) {
            val console = consoleFace ?: return false
            if (!console.canGoBack()) return false
            console.goBack()
            return true
        }
        // Inside the phone face: close a detail page, then return Home, then flip.
        if (nav.back()) {
            showNavigation()
            return true
        }
        if (settings.consoleUrl.isEmpty()) return false
        showConsole()
        return true
    }

    private fun updateFaceNavigation() {
        if (!::faces.isInitialized) return
        consoleFace?.active = activityVisible && faces.consoleOnTop && !faces.flipping
        if (Build.VERSION.SDK_INT < 33) return
        val needed = activityVisible && (faces.flipping ||
            if (faces.consoleOnTop) consoleFace?.canGoBack() == true else nav.canGoBack || settings.consoleUrl.isNotEmpty())
        if (needed && backCallback == null) {
            val callback = OnBackInvokedCallback { handleFaceBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            backCallback = callback
        } else if (!needed) {
            backCallback?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
            backCallback = null
        }
    }

    private fun handleDebugIntent(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.hasExtra("flip_layer")) {
            faces.debugHardwareLayer(intent.getBooleanExtra("flip_layer", false))
            intent.removeExtra("flip_layer")
        }
        if (intent.hasExtra("flip_test")) {
            debugFlipsRemaining = intent.getIntExtra("flip_test", 0).coerceAtLeast(0)
            intent.removeExtra("flip_test")
            faces.removeCallbacks(debugFlip)
            if (activityVisible && debugFlipsRemaining > 0) faces.postDelayed(debugFlip, 300L)
        }
        if (intent.hasExtra("urgent_allowed")) {
            settings.urgentAllowed = intent.getBooleanExtra("urgent_allowed", false)
            intent.removeExtra("urgent_allowed")
        }
        if (intent.hasExtra("phone_notifications_enabled")) {
            settings.phoneNotificationsEnabled = intent.getBooleanExtra("phone_notifications_enabled", false)
            intent.removeExtra("phone_notifications_enabled")
        }
        if (intent.hasExtra("sms_enabled")) {
            settings.smsEnabled = intent.getBooleanExtra("sms_enabled", false)
            intent.removeExtra("sms_enabled")
        }
        if (intent.hasExtra("forced_allowed")) {
            settings.forcedAllowed = intent.getBooleanExtra("forced_allowed", false)
            intent.removeExtra("forced_allowed")
        }
        intent.getStringExtra("ring_style")?.let {
            if (it in Settings.RING_STYLES) settings.ringStyle = it
            intent.removeExtra("ring_style")
        }
        if (intent.hasExtra("forced_volume_percent")) {
            val value = intent.getIntExtra("forced_volume_percent", 100)
            if (value in 10..100) settings.forcedVolumePercent = value
            intent.removeExtra("forced_volume_percent")
        }
        if (intent.hasExtra("forced_cap_minutes")) {
            val value = intent.getIntExtra("forced_cap_minutes", 10)
            if (value in Settings.FORCED_CAPS) settings.forcedCapMinutes = value
            intent.removeExtra("forced_cap_minutes")
        }
        intent.getStringExtra("test_level")?.let {
            if (it in listOf("normal", "ring", "urgent", "forced")) testNotify(if (it == "ring") "urgent" else it)
            intent.removeExtra("test_level")
        }
        refreshNotify()
        if (intent.hasExtra("codes_enabled")) {
            settings.codesEnabled = intent.getBooleanExtra("codes_enabled", false)
            intent.removeExtra("codes_enabled")
        }
        intent.getStringExtra("inject_code_text")?.let { text ->
            dev.tentacle.codes.CodeStores.capture(this, text,
                intent.getStringExtra("inject_code_sender").orEmpty(), "notification")
            intent.removeExtra("inject_code_text")
            intent.removeExtra("inject_code_sender")
        }
        // Test hooks for emulator end-to-end runs and screenshots; release builds ignore them.
        if (intent.getBooleanExtra("reset_update_prompt", false)) {
            settings.dismissedUpdateVersion = ""
            shownUpdatePromptVersions.clear()
            intent.removeExtra("reset_update_prompt")
        }
        intent.getStringExtra("update_source")?.let {
            settings.updateSource = it.trim()
            updateSourceField.setText(settings.updateSource)
            debugUpdateSourceChanged = true
            intent.removeExtra("update_source")
        }
        intent.getStringExtra("console_url")?.let { input ->
            ConsoleUrl.normalize(input)?.let { settings.consoleUrl = it }
            intent.removeExtra("console_url")
            syncConsoleSettings()
            ServerService.refreshConsoleNotify(this)
        }
        if (intent.hasExtra("console_notify_enabled")) {
            settings.consoleNotifyEnabled = intent.getBooleanExtra("console_notify_enabled", true)
            intent.removeExtra("console_notify_enabled")
            ServerService.refreshConsoleNotify(this)
        }
        var tailnetChanged = false
        intent.getStringExtra("tailnet_control_url")?.let { settings.tailnetControlUrl = it.trim(); tailnetChanged = true }
        intent.getStringExtra("tailnet_auth_key")?.let { settings.tailnetAuthKey = it.trim(); tailnetChanged = true }
        intent.getStringExtra("tailnet_hostname")?.let {
            settings.tailnetHostname = TailnetLogic.sanitizeHostname(it); tailnetChanged = true
        }
        if (intent.hasExtra("tailnet_enabled")) {
            settings.tailnetEnabled = intent.getBooleanExtra("tailnet_enabled", false); tailnetChanged = true
        }
        var tunnelChanged = false
        intent.getStringExtra("tunnel_host")?.let { settings.tunnelHost = it.trim(); tunnelChanged = true }
        intent.getStringExtra("tunnel_user")?.let { settings.tunnelUser = it.trim(); tunnelChanged = true }
        intent.getStringExtra("public_url")?.let { settings.publicUrl = it.trim(); tunnelChanged = true }
        if (intent.hasExtra("tunnel_port")) { settings.tunnelPort = intent.getIntExtra("tunnel_port", 22); tunnelChanged = true }
        if (intent.hasExtra("tunnel_remote_port")) {
            settings.tunnelRemotePort = intent.getIntExtra("tunnel_remote_port", 8765); tunnelChanged = true
        }
        if (intent.hasExtra("tunnel_enabled")) {
            settings.tunnelEnabled = intent.getBooleanExtra("tunnel_enabled", false); tunnelChanged = true
        }
        val restart = tailnetChanged || tunnelChanged
        if (intent.getBooleanExtra("autostart", false)) ServerService.start(this, restart = restart)
        else if (restart && ServerStatus.value.running) ServerService.start(this, restart = true)
        // Delayed: stopping a service before it reached startForeground() crashes the app.
        if (intent.getBooleanExtra("stop", false)) pageHost.postDelayed({ ServerService.stop(this) }, 1500)
        if (restart) loadServerFields()
        updating = true
        tailnetSwitch.isChecked = settings.tailnetEnabled
        tunnelSwitch.isChecked = settings.tunnelEnabled
        updating = false
        intent.getStringExtra("paste_text")?.let {
            serverSetup.open = true
            selectTab(PhoneTab.CONNECT)
            pasteBox.setText(it)
            recognize()
        }
        intent.getStringExtra("request_text")?.let { selectTab(PhoneTab.REQUESTS); requestText.setText(it) }
        intent.getStringExtra("expand")?.split(',')?.map(String::trim)?.forEach { name ->
            when (name) {
                "more" -> { connectMore.open = true; selectTab(PhoneTab.CONNECT) }
                "tailnet" -> { tailnetAdvanced.open = true; selectTab(PhoneTab.CONNECT) }
                "server" -> { serverSetup.open = true; selectTab(PhoneTab.CONNECT) }
                "keys" -> { serverKeys.open = true; selectTab(PhoneTab.CONNECT) }
                "settings" -> selectTab(PhoneTab.SETTINGS)
                "requests", "requests_more" -> selectTab(PhoneTab.REQUESTS)
            }
        }
        // Screenshots and end-to-end runs: tab=home|connect|requests|settings, page=<PhonePage name>.
        intent.getStringExtra("tab")?.let { name ->
            PhoneTab.entries.firstOrNull { it.name.equals(name, true) }?.let { if (it != nav.tab || nav.page != null) selectTab(it) }
            intent.removeExtra("tab")
        }
        intent.getStringExtra("page")?.let { name ->
            PhonePage.entries.firstOrNull { it.name.equals(name, true) }?.let(::openPage)
            intent.removeExtra("page")
        }
        intent.getStringExtra("scroll_to")?.let { name ->
            val target = when (name) {
                "connect" -> pairCard
                "requests" -> requestText
                "tailnet" -> tailnetCard
                "server" -> serverCard
                "settings" -> settingsTop
                "bottom", "top" -> null
                else -> hero
            }
            pageHost.postDelayed({
                when {
                    target != null -> scrollToCard(target)
                    name == "top" -> scroll.scrollTo(0, 0)
                    else -> scroll.fullScroll(View.FOCUS_DOWN)
                }
            }, 400)
        }
        if (intent.getBooleanExtra("request_send", false)) requestSend.performClick()
        if (intent.getBooleanExtra("request_bug", false)) requestBug.performClick()
        if (intent.getBooleanExtra("open_console", false)) {
            intent.removeExtra("open_console")
            debugConsolePending = true
        }
        if (intent.getBooleanExtra("request_retry_first_failed", false)) {
            intent.removeExtra("request_retry_first_failed")
            refreshRequests()
            requestStore.list().firstOrNull { it.status == "failed" }?.let {
                requestHistory.findViewWithTag<Button>("request_retry:${it.id}")?.performClick()
            }
        }
        if (intent.getBooleanExtra("crash_test", false)) {
            intent.removeExtra("crash_test")
            pageHost.post { throw RuntimeException("Crash test") }
        }
        refresh()
    }

    /** Debug only: exercise update checks or inject availability without a release server. */
    private fun handleDebugUpdate(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        intent.getStringExtra("version_history")?.let {
            settings.installedVersionHistory = it.split(',').map(String::trim).filter(String::isNotEmpty)
            intent.removeExtra("version_history")
        }
        if (intent.getBooleanExtra("show_whats_new", false)) {
            debugShowWhatsNew = true
            intent.removeExtra("show_whats_new")
        }
        if (debugUpdateSourceChanged) {
            debugUpdateSourceChanged = false
            AppUpdater.check(this, force = true)
        }
        val version = intent.getStringExtra("fake_update") ?: return
        AppUpdater.publish(UpdateState.Available(ReleaseInfo(version,
            ReleaseAsset("tentacle-$version.apk", "https://example.com/tentacle-$version.apk", 1), null)))
    }

    private fun handleUpdateIntent(intent: Intent) {
        AfterUpdate.cancelNotification(this)
        if (intent.getBooleanExtra(AfterUpdate.EXTRA_AFTER_UPDATE, false)) {
            afterUpdate = true
            intent.removeExtra(AfterUpdate.EXTRA_AFTER_UPDATE)
        }
        if (activityVisible) maybeShowWhatsNew()
        if (!intent.getBooleanExtra(AppUpdater.EXTRA_INSTALL_UPDATE, false)) return
        intent.removeExtra(AppUpdater.EXTRA_INSTALL_UPDATE)
        installRequested = true
        if (AppUpdater.available != null) {
            installRequested = false
            AppUpdater.downloadAndInstall(this)
        } else AppUpdater.check(this, manual = true)
    }

    override fun onResume() {
        super.onResume()
        refreshPhoneName()
        syncConsoleSettings()
        syncConsoleFace()
        activityVisible = true
        faces.removeCallbacks(debugFlip)
        if (BuildConfig.DEBUG && debugFlipsRemaining > 0) faces.postDelayed(debugFlip, 300L)
        consoleFace?.resume()
        updateFaceNavigation()
        AfterUpdate.cancelNotification(this)
        maybeShowWhatsNew()
        ServerService.refreshNotificationChannel(this)
        AppUpdater.refreshNotificationChannel(this)
        ConsoleReplyNotifications.createChannel(this)
        dev.tentacle.notify.PhoneNotifications.createChannels(this)
        dev.tentacle.feed.NotificationListenerHealth.ensureBound(this, "app opened")
        val returningFromInstallPermission = AppUpdater.state is UpdateState.PermissionRequired
        AppUpdater.refreshInstallPermission(this)
        if (!returningFromInstallPermission) AppUpdater.check(this)
        statusSubscription = ServerStatus.observe { runOnUiThread { refresh(it) } }
        tunnelSubscription = TunnelStatus.observe { runOnUiThread { refresh() } }
        tailnetSubscription = TailnetStatus.observe { state -> runOnUiThread {
            refresh()
            if (openLoginWhenReady && state.loginUrl != null) {
                openLoginWhenReady = false
                openLoginUrl(state.loginUrl)
            }
        } }
        updateSubscription = AppUpdater.observe { state -> runOnUiThread {
            if (!activityVisible) return@runOnUiThread
            refresh()
            if (installRequested && state is UpdateState.Available) {
                installRequested = false
                AppUpdater.downloadAndInstall(this)
            } else if (state is UpdateState.Error || state is UpdateState.Disabled || state is UpdateState.UpToDate) {
                installRequested = false
            }
            maybeShowUpdatePrompt()
        } }
        requestSubscription = requestStore.observe { runOnUiThread { refreshRequests() } }
        consoleNotifySubscription = ConsoleNotifyStatus.observe { runOnUiThread { refreshConsoleNotify() } }
        requestRefreshActive = true
        pageHost.removeCallbacks(requestRefresh)
        pageHost.post(requestRefresh)
        refreshRequests()
    }

    override fun onPause() {
        activityVisible = false
        faces.removeCallbacks(debugFlip)
        updateFaceNavigation()
        consoleFace?.pause()
        faces.stopFlip()
        updatePromptDialog?.dismiss()
        updatePromptDialog = null
        tunnelSubscription?.close()
        tunnelSubscription = null
        tailnetSubscription?.close()
        tailnetSubscription = null
        updateSubscription?.close()
        updateSubscription = null
        statusSubscription?.close()
        statusSubscription = null
        requestSubscription?.close()
        requestSubscription = null
        consoleNotifySubscription?.close()
        consoleNotifySubscription = null
        requestRefreshActive = false
        pageHost.removeCallbacks(requestRefresh)
        tokenVisible = false
        refresh()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::requestText.isInitialized) outState.putString(REQUEST_DRAFT_STATE, requestText.text.toString())
        outState.putStringArrayList(SECTIONS_STATE, screenSections.snapshot())
        outState.putBoolean("console_front", faces.savedConsoleOnTop)
        outState.putBundle("console_face", consoleFace?.saveState())
        outState.putString(NAV_STATE, nav.snapshot())
        outState.putIntArray(SCROLL_STATE, allScrolls().map { it.scrollY }.toIntArray())
        outState.putBoolean("notes_open", whatsNewDialog != null)
        outState.putBoolean("console_after_notes", returnToConsoleAfterNotes)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        faces.stopFlip()
        whatsNewDialog?.setOnDismissListener(null)
        whatsNewDialog?.dismiss()
        whatsNewDialog = null
        consoleFace?.destroy()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        faces.stopFlip(complete = true)
        consoleFace?.configurationChanged()
        faces.requestApplyInsets()
        // The native layout uses match-parent/weighted rows and reflows without rebuilding it.
        pageHost.requestLayout()
    }

    @Deprecated("Framework result API for API 26 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        consoleFace?.onActivityResult(requestCode, resultCode, data)
    }

    @Deprecated("Framework fallback for Android 12 and earlier")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT >= 33) { super.onBackPressed(); return }
        if (!handleFaceBack()) super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == SMS_PERMISSION_REQUEST) {
            if (settings.codesEnabled && !smsCodeAccess()) explainCodeSmsAccess()
        }
        if (requestCode == SMS_READ_PERMISSION_REQUEST) {
            if (settings.smsEnabled && !smsReadAccess()) explainSmsReadAccess()
        }
        refresh()
    }

    // ---------------------------------------------------------------- screen

    private fun buildScreen() {
        phoneTopBar = FaceTopBar(this).apply {
            setAlerts(getString(R.string.notify_inbox_action), false) { openInbox() }
        }
        refreshPhoneName()
        pageHost = FrameLayout(this)
        pageHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(color(R.color.bg))
            setPadding(dp(4), dp(4), dp(16), dp(4))
            visibility = View.GONE
        }
        val back = android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            drawable.mutate().setTint(color(R.color.text_primary))
            background = getDrawable(R.drawable.bg_row)
            contentDescription = getString(R.string.nav_back)
            setOnClickListener { if (nav.back()) showNavigation() }
        }
        pageHeader.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        pageHeaderTitle = text(pageHeader, "", 20f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) }
            accessibilityHeading()
        }
        bottomBar = PhoneBottomBar(this, ::selectTab)
        val phoneScreen = column().apply {
            setBackgroundColor(color(R.color.bg))
            addView(phoneTopBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)))
            addView(pageHeader, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(pageHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bottomBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        faces = FaceDeck(this, ::updateFaceNavigation).apply {
            setPhone(phoneScreen)
            prepareConsole = { ensureConsole().syncAddress() }
            // The keyboard covers the bottom bar's place; give its height to the page instead.
            imeChanged = { visible -> bottomBar.visibility = if (visible) View.GONE else View.VISIBLE }
        }
        window.setBackgroundDrawableResource(android.R.color.black)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.BLACK
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and
            (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR).inv()
        setContentView(faces)

        PhoneTab.entries.forEach { tab -> newPage().let { (view, column) -> tabScrolls[tab] = view; tabColumns[tab] = column } }
        PhonePage.entries.forEach { page -> newPage().let { (view, column) -> pageScrolls[page] = view; pageColumns[page] = column } }

        val home = tabColumns.getValue(PhoneTab.HOME)
        updateBannerSection(home)
        heroSection(home)
        attentionSection(home)
        sharedSection(home)
        connectSection(tabColumns.getValue(PhoneTab.CONNECT))
        requestsSection(tabColumns.getValue(PhoneTab.REQUESTS))
        settingsSection(tabColumns.getValue(PhoneTab.SETTINGS))
        showNavigation()
    }

    private fun refreshPhoneName() {
        val shown = DeviceEnvironment.ownerName(this) ?: DeviceEnvironment.deviceName
        phoneTopBar.setName(shown, getString(R.string.phone_name_description, shown),
            fallback = getString(R.string.this_phone_short))
    }

    /** One scrolling page: a column of cards, centred and capped in width on wide screens. */
    private fun newPage(): Pair<ScrollView, LinearLayout> {
        val column = column().apply { setPadding(dp(16), dp(12), dp(16), dp(24)) }
        val view = AnchoredScrollView(this).apply {
            isFillViewport = true
            clipToPadding = true
            visibility = View.GONE
            addView(column)
        }
        view.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) view.post {
                val side = maxOf(dp(16), (view.width - dp(MAX_CONTENT_DP)) / 2)
                if (column.paddingLeft != side) column.setPadding(side, column.paddingTop, side, column.paddingBottom)
            }
        }
        pageHost.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return view to column
    }

    private fun allScrolls(): List<ScrollView> = tabScrolls.values + pageScrolls.values

    private fun pageTitle(page: PhonePage): String = getString(when (page) {
        PhonePage.ALERTS -> R.string.row_alerts
        PhonePage.CODES -> R.string.codes_title
        PhonePage.PHONE_NOTIFICATIONS -> R.string.row_phone_notifications
        PhonePage.SMS -> R.string.row_sms
        PhonePage.CONSOLE -> R.string.console_url
        PhonePage.UPDATE_SOURCE -> R.string.update_source
    })

    /** Shows the page that [nav] points at and hides the rest. */
    private fun showNavigation(scrollTop: Boolean = false) {
        val page = nav.page
        val visible = scroll
        if (visible.visibility != View.VISIBLE) {
            val focused = currentFocus
            if (focused != null && pageHost.indexOfChild(visible) >= 0 && !isDescendant(visible, focused)) {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(focused.windowToken, 0)
                focused.clearFocus()
            }
        }
        allScrolls().forEach { it.visibility = if (it === visible) View.VISIBLE else View.GONE }
        pageHeader.visibility = if (page != null) View.VISIBLE else View.GONE
        pageHeaderTitle.text = page?.let(::pageTitle).orEmpty()
        bottomBar.select(nav.tab)
        refreshHomeDot()
        if (scrollTop) visible.post { visible.smoothScrollTo(0, 0) }
        updateFaceNavigation()
    }

    private fun refreshHomeDot() {
        if (!::attentionItems.isInitialized) return
        bottomBar.setDot(PhoneTab.HOME, attentionItems.childCount > 0 && nav.tab != PhoneTab.HOME,
            getString(R.string.attention_title))
    }

    private fun isDescendant(ancestor: View, view: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun selectTab(tab: PhoneTab) {
        val reselected = nav.select(tab)
        showNavigation(scrollTop = reselected)
    }

    private fun openPage(page: PhonePage, fromHome: Boolean = false) {
        nav.open(page, fromHome)
        showNavigation()
        scroll.scrollTo(0, 0)
    }

    private fun goHome() {
        nav.select(PhoneTab.HOME)
        if (nav.page != null) nav.select(PhoneTab.HOME)
        showNavigation(scrollTop = true)
    }

    private fun openInbox() {
        startActivity(Intent(this, dev.tentacle.notify.NotificationHistoryActivity::class.java))
    }

    private fun updateBannerSection(parent: LinearLayout) {
        updateBanner = card(parent).apply { background = rounded(color(R.color.accent_container), 20) }
        updateBannerText = text(updateBanner, "", 16f, bold = true).apply { setTextColor(color(R.color.on_accent_container)) }
        installUpdate = button(updateBanner, getString(R.string.update_now), ButtonKind.PRIMARY, fill = true) {
            AppUpdater.downloadAndInstall(this)
        }
        allowUpdates = button(updateBanner, getString(R.string.unknown_apps), ButtonKind.OUTLINE, fill = true) {
            AppUpdater.openUnknownSources(this)
        }
    }

    private fun heroSection(parent: LinearLayout) {
        hero = card(parent)
        val top = row(hero).apply { gravity = Gravity.CENTER_VERTICAL }
        heroBadge = badge(top, "", Tone.NEUTRAL, 36)
        heroTitle = text(top, "", 21f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
            accessibilityHeading()
        }
        heroText = text(hero, "", 15f).apply { setPadding(0, dp(8), 0, dp(12)) }
        startStop = button(hero, getString(R.string.start), ButtonKind.PRIMARY, fill = true) {
            if (ServerStatus.value.running) ServerService.stop(this) else ServerService.start(this)
            refresh()
        }
        ways = column().also {
            hero.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) })
        }
    }

    private fun attentionSection(parent: LinearLayout) {
        attentionCard = card(parent).apply { background = rounded(color(R.color.warn_container), 20) }
        text(attentionCard, getString(R.string.attention_title), 17f, bold = true).apply {
            setTextColor(color(R.color.on_warn_container))
            accessibilityHeading()
        }
        attentionItems = column().also { attentionCard.addView(it) }
    }

    /** What the computer can read from this phone, at a glance; each row opens its page. */
    private fun sharedSection(parent: LinearLayout) {
        val group = group(parent, getString(R.string.shared_title))
        sharedCodesRow = listRow(group, getString(R.string.codes_title)) { openPage(PhonePage.CODES, fromHome = true) }
        sharedNotificationsRow = listRow(group, getString(R.string.row_phone_notifications)) { openPage(PhonePage.PHONE_NOTIFICATIONS, fromHome = true) }
        sharedSmsRow = listRow(group, getString(R.string.row_sms)) { openPage(PhonePage.SMS, fromHome = true) }
    }

    private fun connectSection(parent: LinearLayout) {
        headline(parent, getString(R.string.connect_title))
        pairCard = card(parent)
        text(pairCard, getString(R.string.pair_title), 17f, bold = true).accessibilityHeading()
        val body = pairCard
        text(body, getString(R.string.connect_step_copy))
        text(body, getString(R.string.connect_step_run))
        code(body, "tentacle pair '<link>'")
        button(body, getString(R.string.copy_all_links), ButtonKind.PRIMARY, fill = true) { copyAllLinks() }
            .also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10) }
        connectMore = expander(body, getString(R.string.pairing_details), ScreenSection.PAIRING_DETAILS)
        val more = connectMore.body
        text(more, getString(R.string.single_links), 14f, bold = true)
        pairs = column().also { more.addView(it) }
        text(more, getString(R.string.token_label), 14f, bold = true).setPadding(0, dp(12), 0, dp(2))
        tokenText = code(more, "")
        val tokenActions = buttonRow(more)
        showToken = button(tokenActions, getString(R.string.show), ButtonKind.OUTLINE, fill = true) { tokenVisible = !tokenVisible; refresh() }
        button(tokenActions, getString(R.string.copy_token), ButtonKind.OUTLINE, fill = true) { copy(getString(R.string.token_label), settings.token) }
        button(more, getString(R.string.regenerate), ButtonKind.OUTLINE, fill = true) {
            AlertDialog.Builder(this).setTitle(getString(R.string.regenerate_title))
                .setMessage(getString(R.string.regenerate_message))
                .setNegativeButton(getString(R.string.cancel), null)
                .setPositiveButton(getString(R.string.regenerate)) { _, _ -> settings.regenerateToken(); refresh() }.show()
        }
        text(more, getString(R.string.privacy), 13f, secondary = true).setPadding(0, dp(10), 0, 0)

        sectionLabel(parent, getString(R.string.ways_title))
        text(parent, getString(R.string.ways_lan_note), 14f, secondary = true).setPadding(dp(4), 0, dp(4), dp(10))
        tailnetSection(parent)
        serverSection(parent)
    }

    private fun copyAllLinks() {
        val tailnet = TailnetStatus.value.takeIf { it.mode == TailnetStatus.Mode.RUNNING }?.ip
        val addresses = DeviceEnvironment.addresses(this)
        if (tailnet == null && addresses.isEmpty() && publicPairingUrl() == null) {
            Toast.makeText(this, R.string.no_network, Toast.LENGTH_LONG).show()
        } else copy(getString(R.string.copy_all_links), Pairing.uriAll(tailnet?.let { "http://$it:${settings.port}" },
            addresses, settings.port, publicPairingUrl(), settings.token, DeviceEnvironment.deviceName))
    }

    private fun requestsSection(parent: LinearLayout) {
        headline(parent, getString(R.string.requests_title))
        val body = card(parent)
        text(body, getString(R.string.requests_scope), 14f, secondary = true)
        requestText = EditText(this).apply {
            hint = getString(R.string.requests_hint)
            contentDescription = getString(R.string.requests_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            textSize = 15f
            styleField(this)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = updateRequestInput()
                override fun afterTextChanged(text: Editable?) = Unit
            })
            body.addView(this, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) })
        }
        requestCounter = text(body, "", 13f, secondary = true).apply { gravity = Gravity.END }
        val actions = buttonRow(body)
        requestSend = button(actions, getString(R.string.requests_send), ButtonKind.PRIMARY, fill = true) {
            createRequest("feature")
        }
        requestBug = button(actions, getString(R.string.requests_bug), ButtonKind.OUTLINE, fill = true) {
            createRequest("bug")
        }
        computerStatus = text(body, "", 14f).apply { setPadding(0, dp(12), 0, dp(4)) }
        requestServerNote = text(body, getString(R.string.requests_server_note), 13f, secondary = true)
        sectionLabel(parent, getString(R.string.requests_history))
        requestHistory = column().also { parent.addView(it) }
        updateRequestInput()
        refreshRequests()
    }

    private fun updateRequestInput() {
        if (!::requestText.isInitialized || !::requestCounter.isInitialized) return
        val value = requestText.text.toString()
        val units = RequestText.units(value)
        val withinLimits = units <= RequestText.MAX_UNITS && value.length <= RequestText.MAX_CHARS
        requestCounter.text = getString(R.string.requests_counter, units, RequestText.MAX_UNITS)
        requestCounter.setTextColor(color(if (withinLimits) R.color.text_secondary else R.color.bad))
        if (::requestSend.isInitialized) {
            requestSend.isEnabled = value.isNotBlank() && requestTextValid(value, false)
            requestSend.alpha = if (requestSend.isEnabled) 1f else 0.5f
        }
        if (::requestBug.isInitialized) {
            requestBug.isEnabled = requestTextValid(value, true)
            requestBug.alpha = if (requestBug.isEnabled) 1f else 0.5f
        }
    }

    private fun requestTextValid(value: String, allowEmpty: Boolean): Boolean = try {
        RequestText.validate(value, allowEmpty)
        true
    } catch (_: Exception) {
        false
    }

    private fun createRequest(kind: String) {
        val value = requestText.text.toString()
        val allowEmpty = kind == "bug"
        if (!requestTextValid(value, allowEmpty)) {
            Toast.makeText(this, R.string.requests_invalid, Toast.LENGTH_LONG).show()
            return
        }
        try {
            val log = if (kind == "bug") AppLog.snapshot() else null
            requestStore.create(kind, value, log)
            requestText.text.clear()
            Toast.makeText(this, R.string.requests_sent, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.requests_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshRequests() {
        if (!::requestHistory.isInitialized) return
        val now = System.currentTimeMillis()
        val lastPoll = requestStore.lastPolledMs
        val (pollText, pollTone) = when {
            lastPoll <= 0L -> getString(R.string.requests_never_checked) to Tone.WARN
            now - lastPoll < 2 * 60_000L -> getString(R.string.requests_checked, relativeAge(now - lastPoll)) to Tone.GOOD
            else -> getString(R.string.requests_last_checked, relativeAge(now - lastPoll)) to Tone.WARN
        }
        computerStatus.text = pollText
        computerStatus.setTextColor(statusColor(pollTone))

        val requests = requestStore.list()
        requestHistory.removeAllViews()
        requests.forEach { requestRow(requestHistory, it, now) }
        if (requests.isEmpty()) text(requestHistory, getString(R.string.requests_empty), 14f, secondary = true)
            .setPadding(dp(4), dp(4), dp(4), dp(4))
    }

    private fun requestStatus(status: String): Pair<Int, Tone> = when (status) {
        "working" -> R.string.requests_status_working to Tone.BUSY
        "done" -> R.string.requests_status_done to Tone.GOOD
        "failed" -> R.string.requests_status_failed to Tone.BAD
        else -> R.string.requests_status_waiting to Tone.WARN
    }

    private fun retryRequest(id: String) {
        try {
            requestStore.update(id, "new", "")
            Toast.makeText(this, R.string.requests_retried, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.requests_save_failed, Toast.LENGTH_LONG).show()
        }
        refreshRequests()
    }

    private fun requestRow(parent: LinearLayout, request: AppRequest, now: Long) {
        val box = column().apply {
            background = getDrawable(R.drawable.bg_card)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        parent.addView(box, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) })
        val header = row(box).apply { gravity = Gravity.CENTER_VERTICAL }
        text(header, getString(if (request.kind == "bug") R.string.requests_kind_bug else R.string.requests_kind_change),
            14f, bold = true).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        text(header, getString(R.string.requests_time_ago, relativeAge(now - request.updatedMs)), 12f, secondary = true)
        if (request.text.isNotEmpty()) {
            text(box, request.text, 14f).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
        }
        val (status, tone) = requestStatus(request.status)
        val statusRow = row(box).apply { gravity = Gravity.CENTER_VERTICAL }
        text(statusRow, getString(status), 14f, bold = true).apply {
            setTextColor(statusColor(tone))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        if (request.status == "failed") {
            button(statusRow, getString(R.string.requests_retry), ButtonKind.OUTLINE) {
                retryRequest(request.id)
            }.apply {
                tag = "request_retry:${request.id}"
                textSize = 13f
                setPadding(dp(12), 0, dp(12), 0)
            }
        }
        if (request.message.isNotEmpty()) text(box, request.message, 13f, secondary = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        button(box, getString(R.string.view), ButtonKind.OUTLINE) {
            val details = listOf(request.text, getString(status), request.message).filter { it.isNotBlank() }.joinToString("\n\n")
            val detailText = TextView(this).apply {
                text = details
                textSize = 15f
                setPadding(dp(20), dp(12), dp(20), dp(12))
                setTextColor(color(R.color.text_primary))
                setTextIsSelectable(true)
                // The computer puts the request's tracking-issue link first; make it tappable.
                Linkify.addLinks(this, Linkify.WEB_URLS)
            }
            AlertDialog.Builder(this).setTitle(R.string.requests_details)
                .setView(ScrollView(this).apply { addView(detailText) })
                .setPositiveButton(R.string.close, null).show()
        }
    }

    private fun relativeAge(ageMs: Long): String {
        val seconds = ageMs.coerceAtLeast(0L) / 1000L
        return when {
            seconds < 60 -> getString(R.string.requests_age_seconds, seconds)
            seconds < 60 * 60 -> getString(R.string.requests_age_minutes, seconds / 60)
            seconds < 24 * 60 * 60 -> getString(R.string.requests_age_hours, seconds / (60 * 60))
            else -> getString(R.string.requests_age_days, seconds / (24 * 60 * 60))
        }
    }

    private fun tailnetSection(parent: LinearLayout) {
        tailnetCard = card(parent)
        tailnetSwitch = cardSwitch(tailnetCard, getString(R.string.tailnet_title), settings.tailnetEnabled) {
            settings.tailnetEnabled = it
            if (ServerStatus.value.running) ServerService.start(this, restart = true)
            refresh()
        }
        tailnetStatusText = text(tailnetCard, "", 15f, bold = true)
        text(tailnetCard, getString(R.string.tailnet_summary), 14f, secondary = true)
        tailnetHint = text(tailnetCard, getString(R.string.tailnet_login_hint), 14f)
        tailnetLogin = button(tailnetCard, getString(R.string.tailnet_login), ButtonKind.PRIMARY, fill = true) {
            val url = TailnetStatus.value.loginUrl
            if (url != null) openLoginUrl(url)
            else {
                openLoginWhenReady = true
                ServerService.tailnetLogin(this)
            }
        }
        tailnetAdvanced = expander(tailnetCard, getString(R.string.tailnet_advanced), ScreenSection.TAILNET_ADVANCED)
        val advanced = tailnetAdvanced.body
        val controlUrl = field(advanced, R.string.tailnet_control_url, settings.tailnetControlUrl, getString(R.string.tailnet_control_url_hint))
        tailnetKey = field(advanced, R.string.tailnet_auth_key, "", getString(R.string.tailnet_auth_key_hint)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val hostname = field(advanced, R.string.tailnet_hostname, settings.tailnetHostname, TailnetLogic.defaultHostname(Build.MODEL ?: ""))
        button(advanced, getString(R.string.tailnet_save), ButtonKind.TONAL, fill = true) {
            val url = controlUrl.text.toString().trim().trimEnd('/')
            val name = TailnetLogic.sanitizeHostname(hostname.text.toString())
            if (!TailnetLogic.validControlUrl(url) || name.isEmpty()) {
                Toast.makeText(this, R.string.tailnet_invalid, Toast.LENGTH_LONG).show()
            } else {
                settings.tailnetControlUrl = url
                settings.tailnetHostname = name
                hostname.setText(name)
                val key = tailnetKey.text.toString().trim()
                if (key.isNotEmpty()) settings.tailnetAuthKey = key
                tailnetKey.setText("")
                if (ServerStatus.value.running && settings.tailnetEnabled) ServerService.start(this, restart = true)
                Toast.makeText(this, R.string.connection_saved, Toast.LENGTH_SHORT).show()
                refresh()
            }
        }.also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(12) }
        tailnetLogout = button(advanced, getString(R.string.tailnet_logout), ButtonKind.OUTLINE, fill = true) {
            AlertDialog.Builder(this).setTitle(getString(R.string.tailnet_logout))
                .setMessage(getString(R.string.tailnet_logout_message))
                .setNegativeButton(getString(R.string.cancel), null)
                .setPositiveButton(getString(R.string.tailnet_logout)) { _, _ -> ServerService.tailnetLogout(this) }
                .show()
        }
        text(advanced, getString(R.string.tailnet_proxy_help), 13f, secondary = true).setPadding(0, dp(10), 0, 0)
    }

    private fun serverSection(parent: LinearLayout) {
        serverCard = card(parent)
        tunnelSwitch = cardSwitch(serverCard, getString(R.string.server_title), settings.tunnelEnabled) {
            settings.tunnelEnabled = it
            if (it && settings.tunnelHost.isBlank()) serverSetup.open = true
            if (ServerStatus.value.running) ServerService.start(this, restart = true)
            refresh()
        }
        tunnelStatusText = text(serverCard, "", 15f, bold = true)
        text(serverCard, getString(R.string.server_summary), 14f, secondary = true)
        serverTarget = code(serverCard, "")
        cloudflareWarning = text(serverCard, "", 14f).apply {
            background = rounded(color(R.color.bad_container), 12)
            setTextColor(color(R.color.on_bad_container))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
        }
        serverSetup = expander(serverCard, getString(R.string.server_settings), ScreenSection.SERVER_SETUP)
        val setup = serverSetup.body
        text(setup, getString(R.string.paste_title), 15f, bold = true)
        text(setup, getString(R.string.paste_help), 14f, secondary = true)
        pasteBox = EditText(this).apply {
            hint = getString(R.string.paste_hint)
            contentDescription = getString(R.string.paste_title)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            textSize = 14f
            typeface = Typeface.MONOSPACE
            styleField(this)
            setup.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) })
        }
        val pasteActions = buttonRow(setup)
        button(pasteActions, getString(R.string.paste_from_clipboard), ButtonKind.OUTLINE, fill = true) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (pasted.isNotBlank()) { pasteBox.setText(pasted); recognize() }
        }
        button(pasteActions, getString(R.string.recognize), ButtonKind.TONAL, fill = true) { recognize() }
        recognizedText = text(setup, "", 14f).apply {
            background = rounded(color(R.color.good_container), 12)
            setTextColor(color(R.color.on_good_container))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
        }
        hostField = field(setup, R.string.ssh_host, settings.tunnelHost, getString(R.string.ssh_host_hint))
        val ports = row(setup)
        portField = field(ports, R.string.ssh_port, settings.tunnelPort.toString(), Settings.DEFAULT_TUNNEL_PORT.toString(), numeric = true)
        remoteField = field(ports, R.string.remote_port, settings.tunnelRemotePort.toString(), Settings.DEFAULT_REMOTE_PORT.toString(), numeric = true)
        userField = field(setup, R.string.ssh_user, settings.tunnelUser, Settings.DEFAULT_TUNNEL_USER)
        publicUrlField = field(setup, R.string.public_url, settings.publicUrl, getString(R.string.public_url_hint))
        button(setup, getString(R.string.save), ButtonKind.PRIMARY, fill = true) { saveServer() }
            .also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(14) }

        serverKeys = expander(serverCard, getString(R.string.server_keys), ScreenSection.SERVER_KEYS)
        val keys = serverKeys.body
        text(keys, getString(R.string.server_keys_help), 14f)
        button(keys, getString(R.string.copy_authorized), ButtonKind.TONAL, fill = true) {
            val key = keyText.text.toString()
            val remotePort = remoteField.text.toString().trim().ifEmpty { Settings.DEFAULT_REMOTE_PORT.toString() }.toIntOrNull()
            if (remotePort == null || remotePort !in 1..65535) {
                remoteField.error = getString(R.string.connection_invalid)
            } else if (key.startsWith("ecdsa-")) copy(getString(R.string.public_key),
                TunnelLogic.authorizedKeysLine(key, remotePort))
        }
        text(keys, getString(R.string.public_key), 14f, bold = true).setPadding(0, dp(12), 0, dp(2))
        keyText = code(keys, "").apply { setTextIsSelectable(true) }
        // Key generation may block on entropy; keep it off the UI thread.
        Thread({
            val key = runCatching { TunnelKeys.publicKey(applicationContext) }.getOrNull()
            runOnUiThread { keyText.text = key ?: getString(R.string.key_failed) }
        }, "tentacle-key").start()
        button(keys, getString(R.string.copy_key), ButtonKind.OUTLINE, fill = true) {
            val key = keyText.text.toString()
            if (key.startsWith("ecdsa-")) copy(getString(R.string.public_key), key)
        }
        hostFingerprint = text(keys, "", 13f, secondary = true).apply { setPadding(0, dp(10), 0, dp(4)) }
        trustNewKey = button(keys, getString(R.string.trust_new_key), ButtonKind.OUTLINE, fill = true) {
            ServerService.trustNewHostKey(this)
        }
        checkCloudflare(settings.tunnelHost)
    }

    private fun settingsSection(parent: LinearLayout) {
        settingsTop = headline(parent, getString(R.string.settings))
        val shared = group(parent, getString(R.string.shared_title))
        codesRow = listRow(shared, getString(R.string.codes_title)) { openPage(PhonePage.CODES) }
        phoneNotificationsRow = listRow(shared, getString(R.string.row_phone_notifications)) { openPage(PhonePage.PHONE_NOTIFICATIONS) }
        smsRow = listRow(shared, getString(R.string.row_sms)) { openPage(PhonePage.SMS) }

        val alerts = group(parent, getString(R.string.notify_section))
        alertsRow = listRow(alerts, getString(R.string.row_alerts)) { openPage(PhonePage.ALERTS) }
        alertHistoryRow = listRow(alerts, getString(R.string.row_alert_history)) { openInbox() }

        val console = group(parent, getString(R.string.console_title))
        consoleRow = listRow(console, getString(R.string.console_url)) { openPage(PhonePage.CONSOLE) }
        consoleNotifySwitch = switchRow(
            console,
            getString(R.string.console_notify_title),
            getString(R.string.console_notify_summary),
            settings.consoleNotifyEnabled,
        ) { enabled ->
            settings.consoleNotifyEnabled = enabled
            ServerService.refreshConsoleNotify(this)
            refresh()
        }

        val service = group(parent, getString(R.string.group_service))
        portRow = listRow(service, getString(R.string.server_port), chevron = false) { changePort() }
        boot = switchRow(service, getString(R.string.boot), null, settings.startOnBoot) { settings.startOnBoot = it }
        switchRow(service, getString(R.string.keep_awake), getString(R.string.awake_help), settings.keepAwake) {
            settings.keepAwake = it
            if (ServerStatus.value.running) ServerService.start(this)
        }

        val general = group(parent, getString(R.string.group_general))
        languageRow = listRow(general, getString(R.string.language), chevron = false) { chooseLanguage() }
        listRow(general, getString(R.string.app_log)) { showAppLog() }

        val about = group(parent, getString(R.string.group_about))
        updateRow = listRow(about, getString(R.string.check_updates), chevron = false) { updateAction() }
        listRow(about, getString(R.string.whats_new)) { showWhatsNew() }
        updateSourceRow = listRow(about, getString(R.string.update_source)) { openPage(PhonePage.UPDATE_SOURCE) }
        listRow(about, getString(R.string.about_this_app)) { startActivity(Intent(this, AboutActivity::class.java)) }
        text(parent, getString(R.string.phone_identity, DeviceEnvironment.deviceName, BuildConfig.VERSION_NAME),
            12f, secondary = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) }

        // Detail pages: each keeps the controls it had, in one card under the page title.
        notifySection(card(pageColumns.getValue(PhonePage.ALERTS)))
        codesSection(card(pageColumns.getValue(PhonePage.CODES)))
        phoneNotificationsSection(card(pageColumns.getValue(PhonePage.PHONE_NOTIFICATIONS)))
        smsSection(card(pageColumns.getValue(PhonePage.SMS)))
        consolePage(card(pageColumns.getValue(PhonePage.CONSOLE)))
        updateSourcePage(card(pageColumns.getValue(PhonePage.UPDATE_SOURCE)))
    }

    private fun consolePage(body: LinearLayout) {
        consoleUrlText = text(body, "", 14f, secondary = true)
        consoleUrlField = field(body, R.string.console_url, settings.consoleUrl, getString(R.string.console_url_hint))
        lastConsoleUrl = settings.consoleUrl
        updateConsoleUrlText()
        val consoleActions = buttonRow(body)
        button(consoleActions, getString(R.string.save), ButtonKind.TONAL, fill = true) {
            val normalized = ConsoleUrl.normalize(consoleUrlField.text.toString())
            if (normalized == null) {
                consoleUrlField.error = getString(R.string.console_url_invalid)
            } else {
                settings.consoleUrl = normalized
                lastConsoleUrl = normalized
                consoleUrlField.setText(normalized)
                updateConsoleUrlText()
                syncConsoleFace()
                ServerService.refreshConsoleNotify(this)
                refresh()
            }
        }
        button(consoleActions, getString(R.string.clear), ButtonKind.OUTLINE, fill = true) {
            settings.consoleUrl = ""
            lastConsoleUrl = ""
            consoleUrlField.setText("")
            consoleUrlField.error = null
            updateConsoleUrlText()
            syncConsoleFace()
            ServerService.refreshConsoleNotify(this)
            refresh()
        }
        consoleNotifyStatusText = text(body, "", 13f, secondary = true).apply {
            setPadding(0, dp(12), 0, 0)
        }
    }

    private fun updateSourcePage(body: LinearLayout) {
        updateSourceField = field(body, R.string.update_source, settings.updateSource, getString(R.string.update_source_hint))
        button(body, getString(R.string.save_update_source), ButtonKind.TONAL, fill = true) {
            settings.updateSource = updateSourceField.text.toString().trim()
            AppUpdater.check(this, manual = true)
            refresh()
        }.also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10) }
    }

    private fun updateAction() {
        when (AppUpdater.state) {
            is UpdateState.Available -> AppUpdater.downloadAndInstall(this)
            is UpdateState.PermissionRequired -> {
                if (packageManager.canRequestPackageInstalls()) AppUpdater.downloadAndInstall(this)
                else AppUpdater.openUnknownSources(this)
            }
            UpdateState.Checking, is UpdateState.Downloading, is UpdateState.Installing -> Unit
            else -> AppUpdater.check(this, manual = true)
        }
    }

    private fun syncConsoleSettings() {
        if (!::consoleUrlField.isInitialized) return
        val saved = settings.consoleUrl
        if (saved != lastConsoleUrl) {
            lastConsoleUrl = saved
            consoleUrlField.setText(saved)
        }
        updateConsoleUrlText()
    }

    private fun updateConsoleUrlText() {
        consoleUrlText.text = settings.consoleUrl.ifEmpty { getString(R.string.console_not_set) }
    }

    private fun refreshConsoleNotify() {
        if (!::consoleNotifyStatusText.isInitialized) return
        val statusRes = when {
            settings.consoleUrl.isEmpty() -> R.string.console_notify_status_no_url
            !settings.consoleNotifyEnabled -> R.string.console_notify_status_off
            !ServerStatus.value.running -> R.string.console_notify_status_needs_service
            else -> when (ConsoleNotifyStatus.value.mode) {
                ConsoleNotifyStatus.Mode.CONNECTED -> R.string.console_notify_status_connected
                ConsoleNotifyStatus.Mode.CONNECTING -> R.string.console_notify_status_connecting
                ConsoleNotifyStatus.Mode.RECONNECTING -> R.string.console_notify_status_reconnecting
                ConsoleNotifyStatus.Mode.NEEDS_LOGIN -> R.string.console_notify_status_needs_login
                ConsoleNotifyStatus.Mode.OFF -> R.string.console_notify_status_off
            }
        }
        consoleNotifyStatusText.text = getString(R.string.console_notify_status_line, getString(statusRes))
    }

    private fun notifySection(body: LinearLayout) {
        text(body, getString(R.string.notify_normal_always), bold = true)
        text(body, getString(R.string.notify_normal_help), 13f, secondary = true)
        urgentSwitch = switch(body, getString(R.string.notify_allow_ring), settings.urgentAllowed) { enabled ->
            if (!enabled) {
                settings.urgentAllowed = false
                refreshNotify()
            } else {
                updating = true
                urgentSwitch.isChecked = false
                updating = false
                AlertDialog.Builder(this).setTitle(R.string.notify_allow_ring)
                    .setMessage(R.string.notify_ring_warning)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.codes_turn_on) { _, _ ->
                        settings.urgentAllowed = true
                        refreshNotify()
                    }.show()
            }
        }
        ringStyleButton = button(body, "", ButtonKind.OUTLINE, fill = true) {
            val labels = ringStyleLabels()
            AlertDialog.Builder(this).setTitle(R.string.notify_ring_style)
                .setSingleChoiceItems(labels, Settings.RING_STYLES.indexOf(settings.ringStyle)) { dialog, which ->
                    settings.ringStyle = Settings.RING_STYLES[which]
                    dialog.dismiss()
                    refreshNotify()
                }.setNegativeButton(R.string.cancel, null).show()
        }
        forcedSwitch = switch(body, getString(R.string.notify_allow_forced), settings.forcedAllowed) { enabled ->
            if (!enabled) {
                settings.forcedAllowed = false
                refreshNotify()
            } else {
                updating = true
                forcedSwitch.isChecked = false
                updating = false
                AlertDialog.Builder(this).setTitle(R.string.notify_allow_forced)
                    .setMessage(R.string.notify_forced_warning)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.codes_turn_on) { _, _ ->
                        settings.forcedAllowed = true
                        refreshNotify()
                    }.show()
            }
        }
        forcedVolumeLabel = text(body, "")
        forcedVolume = SeekBar(this).apply {
            max = 90
            contentDescription = getString(R.string.notify_alarm_volume)
            progress = settings.forcedVolumePercent - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) settings.forcedVolumePercent = progress + 10
                    refreshForcedVolumeLabel()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
            body.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        }
        forcedCapButton = button(body, "", ButtonKind.OUTLINE, fill = true) {
            val labels = Settings.FORCED_CAPS.map { getString(R.string.notify_minutes, it) }.toTypedArray()
            AlertDialog.Builder(this).setTitle(R.string.notify_stop_after)
                .setSingleChoiceItems(labels, Settings.FORCED_CAPS.indexOf(settings.forcedCapMinutes)) { dialog, which ->
                    settings.forcedCapMinutes = Settings.FORCED_CAPS[which]
                    dialog.dismiss()
                    refreshNotify()
                }.setNegativeButton(R.string.cancel, null).show()
        }
        questionsLabel = text(body, "", 13f, secondary = true)
        notifyHelp = column().also { body.addView(it) }
        button(body, getString(R.string.notify_test_normal), ButtonKind.OUTLINE, fill = true) { testNotify("normal") }
        testUrgent = button(body, getString(R.string.notify_test_ring), ButtonKind.OUTLINE, fill = true) { testNotify("urgent") }
        testForced = button(body, getString(R.string.notify_test_forced), ButtonKind.OUTLINE, fill = true) { testNotify("forced") }
        refreshNotify()
    }

    private fun ringStyleLabels() = arrayOf(getString(R.string.notify_style_both),
        getString(R.string.notify_style_vibrate), getString(R.string.notify_style_sound))

    private fun refreshForcedVolumeLabel() {
        val value = if (settings.forcedVolumePercent == 100) getString(R.string.notify_volume_maximum)
            else getString(R.string.notify_volume_percent, settings.forcedVolumePercent)
        forcedVolumeLabel.text = getString(R.string.notify_alarm_volume_value, value)
    }

    private fun testNotify(level: String) {
        if (level == "urgent" && !settings.urgentAllowed || level == "forced" && !settings.forcedAllowed) return
        if (level != "normal" && !ServerStatus.value.running) ServerService.start(this)
        Thread({
            val result = runCatching {
                dev.tentacle.notify.PhoneNotifications.get(this).post(
                    title = null, text = getString(R.string.notify_test_text),
                    level = level, id = null)
            }
            runOnUiThread {
                val entry = result.getOrNull()
                val message = when {
                    entry == null -> R.string.notify_test_failed
                    !entry.delivery.shown -> R.string.notify_test_not_shown
                    entry.delivery.reason == "full_screen_not_allowed" -> R.string.notify_test_no_full_screen
                    else -> R.string.notify_test_delivered
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                refreshNotify()
            }
        }, "tentacle-notify-test").start()
    }

    private fun refreshNotify() {
        if (!::notifyHelp.isInitialized) return
        refreshShared()
        val permissions = dev.tentacle.notify.PhoneNotifications.permissions(this)
        updating = true
        urgentSwitch.isChecked = settings.urgentAllowed
        forcedSwitch.isChecked = settings.forcedAllowed
        forcedVolume.progress = settings.forcedVolumePercent - 10
        updating = false
        testUrgent.isEnabled = settings.urgentAllowed
        testForced.isEnabled = settings.forcedAllowed
        ringStyleButton.text = getString(R.string.notify_ring_style_value,
            ringStyleLabels()[Settings.RING_STYLES.indexOf(settings.ringStyle)])
        forcedCapButton.text = getString(R.string.notify_stop_after_value,
            getString(R.string.notify_minutes, settings.forcedCapMinutes))
        refreshForcedVolumeLabel()
        val questionStore = dev.tentacle.notify.PhoneNotifications.questions(this)
        val questions = questionStore.summary()
        val activeLanguage = AppLanguage.currentTag(this).ifEmpty { resources.configuration.locales[0].language }
        val questionLanguage = if (activeLanguage.startsWith("zh", ignoreCase = true)) "zh" else "en"
        val counts = questions["counts"] as Map<*, *>
        val fromComputer = questions["source"] == "computer" && (counts[questionLanguage] as Number).toInt() > 0
        questionsLabel.text = getString(if (fromComputer) R.string.notify_questions_computer
            else R.string.notify_questions_bundled, questionStore.questionsFor(questionLanguage).size)
        notifyHelp.removeAllViews()
        fun fix(message: Int, action: () -> Unit) {
            text(notifyHelp, getString(message), 13f, secondary = true)
            button(notifyHelp, getString(R.string.notify_fix), ButtonKind.OUTLINE, onClick = action)
        }
        if (!permissions.notificationsAllowed) fix(R.string.notify_permission_missing) { requestNotifications() }
        if (Build.VERSION.SDK_INT >= 34 && !permissions.fullScreenAllowed) fix(R.string.notify_full_screen_missing) {
            launch(Intent(SystemSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri()), appDetails())
        }
        fun channelSettings(channel: String) {
            launch(Intent(SystemSettings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(SystemSettings.EXTRA_CHANNEL_ID, channel), appDetails())
        }
        if (!permissions.normalChannelAllowed) fix(R.string.notify_normal_blocked) {
            channelSettings(dev.tentacle.notify.PhoneNotifications.NORMAL_CHANNEL)
        }
        if (!permissions.urgentChannelAllowed) fix(R.string.notify_ring_blocked) {
            channelSettings(dev.tentacle.notify.PhoneNotifications.URGENT_CHANNEL)
        }
    }

    private fun codesSection(body: LinearLayout) {
        codesSwitch = switch(body, getString(R.string.codes_enable), settings.codesEnabled) { enabled ->
            if (!enabled) {
                settings.codesEnabled = false
                refreshCodes()
            } else {
                // A switch is only confirmed after the owner accepts the warning.
                updating = true
                codesSwitch.isChecked = false
                updating = false
                AlertDialog.Builder(this).setTitle(R.string.codes_title)
                    .setMessage(R.string.codes_warning)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.codes_turn_on) { _, _ ->
                        settings.codesEnabled = true
                        refreshCodes()
                        requestCodeSmsAccess()
                    }.show()
            }
        }
        codesStatus = text(body, "", 14f, secondary = true)
        text(body, getString(R.string.codes_hint), 13f, secondary = true)
        codesSmsHelp = column().also { body.addView(it) }
        text(codesSmsHelp, codeSmsAccessMessage(), 13f, secondary = true)
        button(codesSmsHelp, getString(R.string.codes_allow_sms), ButtonKind.OUTLINE, fill = true) {
            requestCodeSmsAccess()
        }
        button(codesSmsHelp, getString(R.string.codes_app_info), ButtonKind.OUTLINE, fill = true) {
            launch(appDetails())
        }
        if (isXiaomi()) codesXiaomiHelp = text(body, getString(R.string.codes_xiaomi_sms_help), 13f, secondary = true)
        codesNotificationsSwitch = switch(body, getString(R.string.codes_notifications), settings.codesNotifications) { enabled ->
            settings.codesNotifications = enabled
            refreshCodes()
            if (enabled && !notificationCodeAccess()) explainCodeAccess()
        }
        text(body, getString(R.string.codes_notifications_hint), 13f, secondary = true)
        codesAccessHelp = column().also { body.addView(it) }
        text(codesAccessHelp, getString(R.string.codes_access_help), 13f, secondary = true)
        button(codesAccessHelp, getString(R.string.codes_open_access), ButtonKind.OUTLINE, fill = true) {
            launch(Intent(SystemSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS), appDetails())
        }
        if (Build.VERSION.SDK_INT >= 33) {
            text(codesAccessHelp, getString(R.string.codes_restricted_help), 13f, secondary = true)
            button(codesAccessHelp, getString(R.string.codes_app_info), ButtonKind.OUTLINE, fill = true) {
                launch(appDetails())
            }
        }
    }

    private fun phoneNotificationsSection(body: LinearLayout) {
        phoneNotificationsSwitch = switch(body, getString(R.string.phone_notifications_enable),
            settings.phoneNotificationsEnabled) { enabled ->
            if (!enabled) {
                settings.phoneNotificationsEnabled = false
                refresh()
            } else {
                updating = true
                phoneNotificationsSwitch.isChecked = false
                updating = false
                AlertDialog.Builder(this).setTitle(R.string.phone_notifications_enable)
                    .setMessage(R.string.phone_notifications_warning)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.codes_turn_on) { _, _ ->
                        settings.phoneNotificationsEnabled = true
                        refresh()
                        if (!notificationCodeAccess()) explainPhoneNotificationsAccess()
                    }.show()
            }
        }
        phoneNotificationsStatus = text(body, "", 14f, secondary = true)
        text(body, getString(R.string.phone_notifications_hint), 13f, secondary = true)
        phoneNotificationsOngoing = switch(body, getString(R.string.phone_notifications_include_ongoing),
            settings.phoneNotificationsIncludeOngoing) { settings.phoneNotificationsIncludeOngoing = it }
        phoneNotificationsHelp = column().also { body.addView(it) }
        text(phoneNotificationsHelp, getString(R.string.phone_notifications_access_help), 13f, secondary = true)
        button(phoneNotificationsHelp, getString(R.string.codes_open_access), ButtonKind.OUTLINE, fill = true) {
            explainPhoneNotificationsAccess()
        }
        if (Build.VERSION.SDK_INT >= 33) {
            text(phoneNotificationsHelp, getString(R.string.codes_restricted_help), 13f, secondary = true)
            button(phoneNotificationsHelp, getString(R.string.codes_app_info), ButtonKind.OUTLINE, fill = true) {
                launch(appDetails())
            }
        }
        if (isXiaomi()) text(phoneNotificationsHelp,
            getString(R.string.phone_notifications_xiaomi_help), 13f, secondary = true)
        button(body, getString(R.string.phone_notifications_excluded_apps), ButtonKind.OUTLINE, fill = true) {
            chooseExcludedNotificationApps()
        }
        phoneNotificationsCount = text(body, "", 14f, secondary = true)
        button(body, getString(R.string.phone_notifications_clear), ButtonKind.OUTLINE, fill = true) {
            dev.tentacle.feed.PhoneNotificationStores.execute(this) { store ->
                store.clear()
                AppLog.append("Phone notifications cleared")
                runOnUiThread { if (!isDestroyed) refreshPhoneNotifications() }
            }
        }
    }

    private fun explainPhoneNotificationsAccess() {
        val message = buildList {
            add(getString(R.string.phone_notifications_access_help))
            if (Build.VERSION.SDK_INT >= 33) add(getString(R.string.codes_restricted_help))
            if (isXiaomi()) add(getString(R.string.phone_notifications_xiaomi_help))
        }.joinToString("\n\n")
        AlertDialog.Builder(this).setTitle(R.string.phone_notifications_needs_access).setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.codes_app_info) { _, _ -> launch(appDetails()) }
            .setPositiveButton(R.string.codes_open_access) { _, _ ->
                launch(Intent(SystemSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS), appDetails())
            }.show()
    }

    private fun chooseExcludedNotificationApps() {
        dev.tentacle.feed.PhoneNotificationStores.execute(this) { store ->
            val apps = store.seenApps().entries.sortedBy { it.value.lowercase(java.util.Locale.ROOT) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (apps.isEmpty()) {
                    AlertDialog.Builder(this).setTitle(R.string.phone_notifications_excluded_apps)
                        .setMessage(R.string.phone_notifications_no_apps)
                        .setPositiveButton(android.R.string.ok, null).show()
                } else {
                    val excluded = settings.phoneNotificationsExcludedPackages.toMutableSet()
                    // Include package names to distinguish apps with the same label.
                    val labels = apps.map { "${it.value} (${it.key})" }.toTypedArray()
                    AlertDialog.Builder(this).setTitle(R.string.phone_notifications_excluded_apps)
                        .setMultiChoiceItems(labels, apps.map { it.key in excluded }.toBooleanArray()) { _, index, checked ->
                            if (checked) excluded.add(apps[index].key) else excluded.remove(apps[index].key)
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            settings.phoneNotificationsExcludedPackages = excluded
                        }.show()
                }
            }
        }
    }

    private fun refreshPhoneNotifications() {
        if (!::phoneNotificationsStatus.isInitialized) return
        refreshShared()
        val enabled = settings.phoneNotificationsEnabled
        val access = notificationCodeAccess()
        phoneNotificationsStatus.setText(when {
            !enabled -> R.string.phone_notifications_off
            !access -> R.string.phone_notifications_needs_access
            else -> R.string.phone_notifications_listening
        })
        phoneNotificationsHelp.visibility = if (enabled && !access) View.VISIBLE else View.GONE
        updating = true
        phoneNotificationsSwitch.isChecked = enabled
        phoneNotificationsOngoing.isChecked = settings.phoneNotificationsIncludeOngoing
        phoneNotificationsOngoing.isEnabled = enabled
        updating = false
        dev.tentacle.feed.PhoneNotificationStores.execute(this) { store ->
            val count = store.count()
            runOnUiThread {
                if (!isDestroyed) phoneNotificationsCount.text = getString(R.string.phone_notifications_count, count)
            }
        }
    }

    private fun smsSection(body: LinearLayout) {
        smsSwitch = switch(body, getString(R.string.sms_enable), settings.smsEnabled) { enabled ->
            if (!enabled) {
                settings.smsEnabled = false
                refresh()
            } else {
                // Confirmed only after the owner accepts the warning.
                updating = true
                smsSwitch.isChecked = false
                updating = false
                AlertDialog.Builder(this).setTitle(R.string.sms_enable)
                    .setMessage(R.string.sms_warning)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.codes_turn_on) { _, _ ->
                        settings.smsEnabled = true
                        AppLog.append("SMS sharing enabled")
                        refresh()
                        requestSmsReadAccess()
                    }.show()
            }
        }
        smsStatus = text(body, "", 14f, secondary = true)
        text(body, getString(R.string.sms_hint), 13f, secondary = true)
        smsPermissionHelp = column().also { body.addView(it) }
        text(smsPermissionHelp, smsReadAccessMessage(), 13f, secondary = true)
        button(smsPermissionHelp, getString(R.string.sms_allow), ButtonKind.OUTLINE, fill = true) {
            requestSmsReadAccess()
        }
        button(smsPermissionHelp, getString(R.string.codes_app_info), ButtonKind.OUTLINE, fill = true) {
            launch(appDetails())
        }
        // MIUI's separate permission cannot be detected; without it service SMS are silently missing.
        if (isXiaomi()) smsXiaomiHelp = text(body, getString(R.string.sms_xiaomi_help), 13f, secondary = true)
    }

    private fun smsReadAccess(): Boolean =
        checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    private fun requestSmsReadAccess() {
        if (smsReadAccess()) return
        if (settings.wasPermissionRequested(Manifest.permission.READ_SMS) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS)) {
            explainSmsReadAccess()
        } else {
            requestRuntimePermission(Manifest.permission.READ_SMS, SMS_READ_PERMISSION_REQUEST)
        }
    }

    private fun smsReadAccessMessage(): String = buildList {
        add(getString(R.string.sms_permission_help))
        if (Build.VERSION.SDK_INT >= 33) add(getString(R.string.codes_restricted_help))
        if (isXiaomi()) add(getString(R.string.sms_xiaomi_help))
    }.joinToString("\n\n")

    private fun explainSmsReadAccess() {
        AlertDialog.Builder(this).setTitle(R.string.sms_needs_permission).setMessage(smsReadAccessMessage())
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.codes_app_info) { _, _ -> launch(appDetails()) }
            .show()
    }

    private fun refreshSms() {
        if (!::smsStatus.isInitialized) return
        refreshShared()
        val enabled = settings.smsEnabled
        val access = smsReadAccess()
        smsStatus.setText(when {
            !enabled -> R.string.sms_off
            !access -> R.string.sms_needs_permission
            else -> R.string.sms_sharing
        })
        smsPermissionHelp.visibility = if (enabled && !access) View.VISIBLE else View.GONE
        smsXiaomiHelp?.visibility = if (enabled && access) View.VISIBLE else View.GONE
        updating = true
        smsSwitch.isChecked = enabled
        updating = false
        // Starts provider observation once sharing and the grant both allow it.
        if (enabled && access) dev.tentacle.sms.SmsInboxes.get(this)
    }

    private fun smsCodeAccess(): Boolean =
        checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    private fun requestCodeSmsAccess() {
        if (smsCodeAccess()) return
        if (settings.wasPermissionRequested(Manifest.permission.RECEIVE_SMS) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.RECEIVE_SMS)) {
            explainCodeSmsAccess()
        } else {
            requestRuntimePermission(Manifest.permission.RECEIVE_SMS, SMS_PERMISSION_REQUEST)
        }
    }

    private fun codeSmsAccessMessage(): String = buildList {
        add(getString(R.string.codes_sms_help))
        if (Build.VERSION.SDK_INT >= 33) add(getString(R.string.codes_restricted_help))
        if (isXiaomi()) add(getString(R.string.codes_xiaomi_sms_help))
    }.joinToString("\n\n")

    private fun explainCodeSmsAccess() {
        AlertDialog.Builder(this).setTitle(R.string.codes_needs_sms).setMessage(codeSmsAccessMessage())
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.codes_app_info) { _, _ -> launch(appDetails()) }
            .show()
    }

    private fun notificationCodeAccess(): Boolean {
        val component = ComponentName(this, dev.tentacle.codes.CodeNotificationListener::class.java)
        if (Build.VERSION.SDK_INT >= 27) {
            return getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)
        }
        return SystemSettings.Secure.getString(contentResolver, "enabled_notification_listeners")
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == component }
    }

    private fun explainCodeAccess() {
        val message = getString(R.string.codes_access_help) +
            if (Build.VERSION.SDK_INT >= 33) "\n\n" + getString(R.string.codes_restricted_help) else ""
        AlertDialog.Builder(this).setTitle(R.string.codes_open_access).setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.codes_app_info) { _, _ -> launch(appDetails()) }
            .setPositiveButton(R.string.codes_open_access) { _, _ ->
                launch(Intent(SystemSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS), appDetails())
            }.show()
    }

    private fun refreshCodes() {
        if (!::codesStatus.isInitialized) return
        refreshShared()
        val enabled = settings.codesEnabled
        val smsAccess = smsCodeAccess()
        val latest = dev.tentacle.codes.CodeStores.get(this).latest()
        codesStatus.text = when {
            !enabled -> getString(R.string.codes_off)
            !smsAccess -> getString(R.string.codes_needs_sms)
            latest == null -> getString(R.string.codes_waiting)
            else -> getString(R.string.codes_last, dev.tentacle.codes.CodeCaptureLog.safeSender(latest.sender, latest.code),
                relativeAge(System.currentTimeMillis() - latest.receivedMs))
        }
        codesSmsHelp.visibility = if (enabled && !smsAccess) View.VISIBLE else View.GONE
        codesXiaomiHelp?.visibility = if (enabled && smsAccess) View.VISIBLE else View.GONE
        codesAccessHelp.visibility = if (enabled && settings.codesNotifications && !notificationCodeAccess())
            View.VISIBLE else View.GONE
        updating = true
        codesSwitch.isChecked = enabled
        codesNotificationsSwitch.isChecked = settings.codesNotifications
        codesNotificationsSwitch.isEnabled = enabled
        updating = false
    }

    // ---------------------------------------------------------------- state

    private fun refresh(state: ServerStatus.State = ServerStatus.value) {
        if (!::updateRow.isInitialized) return
        val tailnet = TailnetStatus.value
        val tunnel = TunnelStatus.value
        // Only worth saying while the server is off: then the computer cannot see new requests.
        if (::requestServerNote.isInitialized) requestServerNote.visibility = if (state.running) View.GONE else View.VISIBLE
        val addresses = DeviceEnvironment.addresses(this)
        val lan = addresses.firstOrNull { it.priority == 0 }
        val filesAllowed = DeviceEnvironment.allFilesAccess(this)
        val tailnetUp = tailnet.mode == TailnetStatus.Mode.RUNNING && tailnet.ip != null
        val tunnelUp = tunnel.mode == TunnelStatus.Mode.CONNECTED

        // Status card: one plain-language state and one action.
        val (tone, title, detail) = when {
            !state.running && state.error != null ->
                Triple(Tone.BAD, R.string.status_failed_title, getString(R.string.status_failed_text))
            !state.running -> Triple(Tone.NEUTRAL, R.string.status_stopped_title, getString(R.string.status_stopped_text))
            !filesAllowed -> Triple(Tone.WARN, R.string.status_attention_title, getString(R.string.status_attention_text))
            lan == null && !tailnetUp && !tunnelUp ->
                Triple(Tone.WARN, R.string.status_no_path_title, getString(R.string.status_no_path_text))
            else -> Triple(Tone.GOOD, R.string.status_ready_title, getString(R.string.status_ready_text, settings.port))
        }
        hero.background = rounded(container(tone), 20, stroke = if (tone == Tone.NEUTRAL) color(R.color.outline) else null)
        setBadge(heroBadge, when (tone) { Tone.GOOD -> "✓"; Tone.WARN -> "!"; Tone.BAD -> "✕"; else -> "■" }, tone)
        heroTitle.text = getString(title)
        heroTitle.setTextColor(onContainer(tone))
        heroText.text = detail
        heroText.setTextColor(onContainer(tone))
        startStop.text = getString(if (state.running) R.string.stop else R.string.start)
        styleButton(startStop, if (state.running) ButtonKind.OUTLINE else ButtonKind.PRIMARY)
        ways.removeAllViews()
        ways.visibility = if (state.running) View.VISIBLE else View.GONE
        if (state.running) {
            // A phone address does not prove a computer is on this network or can reach it.
            wayRow(getString(R.string.way_lan), lan?.host ?: getString(R.string.way_lan_none),
                Tone.NEUTRAL, null)
            if (lan != null) text(ways, getString(R.string.way_lan_note), 13f, secondary = true)
            val (tailnetTone, tailnetText) = when {
                !settings.tailnetEnabled -> Tone.NEUTRAL to getString(R.string.way_off)
                tailnetUp -> Tone.GOOD to tailnet.ip!!
                tailnet.mode == TailnetStatus.Mode.NEEDS_LOGIN -> Tone.WARN to tailnet.display(this)
                tailnet.mode == TailnetStatus.Mode.ERROR -> Tone.BAD to getString(R.string.way_problem)
                else -> Tone.BUSY to getString(R.string.tailnet_status_starting)
            }
            wayRow(getString(R.string.tailnet_builtin_short), tailnetText, tailnetTone, tailnetCard)
            val (tunnelTone, tunnelText) = when {
                !settings.tunnelEnabled -> Tone.NEUTRAL to getString(R.string.way_off)
                tunnelUp -> Tone.GOOD to getString(R.string.way_connected)
                tunnel.mode == TunnelStatus.Mode.ERROR -> Tone.BAD to getString(R.string.way_problem)
                else -> Tone.BUSY to getString(R.string.tunnel_status_connecting)
            }
            wayRow(getString(R.string.public_connection), tunnelText, tunnelTone, serverCard)
        }

        refreshAttention(filesAllowed)
        refreshPairs(addresses, tailnet)
        refreshTailnet(state, tailnet)
        refreshTunnel(state, tunnel)
        refreshUpdates()
        refreshCodes()
        refreshPhoneNotifications()
        refreshSms()
        val unviewed = dev.tentacle.notify.PhoneNotifications.history(this).snapshot().current.size
        val pill = getString(when {
            state.running -> R.string.pill_running
            state.error != null -> R.string.pill_failed
            else -> R.string.pill_stopped
        })
        phoneTopBar.setStatus(pill, when (tone) {
            Tone.GOOD -> FaceTopBar.Tone.GOOD
            Tone.WARN -> FaceTopBar.Tone.WARN
            Tone.BAD -> FaceTopBar.Tone.BAD
            else -> FaceTopBar.Tone.OFF
        }, getString(R.string.pill_description, pill)) { goHome() }
        phoneTopBar.setAlerts(if (unviewed > 0) getString(R.string.notify_inbox_new, unviewed)
            else getString(R.string.notify_inbox_action), unviewed > 0) { openInbox() }
        alertHistoryRow.value.text = if (unviewed > 0) getString(R.string.value_new, unviewed) else ""
        alertHistoryRow.value.setTextColor(statusColor(if (unviewed > 0) Tone.BUSY else Tone.NEUTRAL))
        portRow.value.text = settings.port.toString()
        languageRow.value.text = languageLabel()
        consoleRow.value.text = consoleHost() ?: getString(R.string.console_not_set)
        refreshShared()
        refreshNotify()
        refreshConsoleNotify()
        updating = true
        boot.isChecked = settings.startOnBoot
        consoleNotifySwitch.isChecked = settings.consoleNotifyEnabled
        updating = false
    }

    private fun refreshAttention(filesAllowed: Boolean) {
        attentionItems.removeAllViews()
        if (!filesAllowed) attentionItem(R.string.attention_files, R.string.attention_files_help, R.string.fix_allow) { requestStorage() }
        val notificationsAllowed = getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        if (!notificationsAllowed) {
            attentionItem(R.string.attention_notifications, R.string.attention_notifications_help, R.string.fix_allow) { requestNotifications() }
        }
        if (settings.phoneNotificationsEnabled && !notificationCodeAccess()) {
            attentionItem(R.string.phone_notifications_needs_access, R.string.phone_notifications_access_help,
                R.string.codes_open_access) { explainPhoneNotificationsAccess() }
        }
        if (settings.smsEnabled && !smsReadAccess()) {
            attentionItem(R.string.sms_needs_permission, R.string.sms_permission_help, R.string.fix_allow) {
                requestSmsReadAccess()
            }
        }
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            attentionItem(R.string.attention_battery, R.string.attention_battery_help, R.string.fix_allow) {
                launch(Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()),
                    Intent(SystemSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails())
            }
        }
        if (isXiaomi() && !settings.autostartOpened) {
            attentionItem(R.string.attention_autostart, R.string.attention_autostart_help, R.string.fix_open) {
                // Cannot be detected; opening the page once is the best signal there is.
                settings.autostartOpened = true
                launch(Intent().setComponent(ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity")), appDetails())
            }
        }
        attentionCard.visibility = if (attentionItems.childCount > 0) View.VISIBLE else View.GONE
        // Seen from any other tab, Home carries a dot while something needs fixing.
        refreshHomeDot()
    }

    private fun refreshPairs(addresses: List<Pairing.Address>, tailnet: TailnetStatus.State) {
        tokenText.text = if (tokenVisible) settings.token else "••••••••••••••••"
        showToken.text = getString(if (tokenVisible) R.string.hide else R.string.show)
        pairs.removeAllViews()
        if (tailnet.mode == TailnetStatus.Mode.RUNNING && tailnet.ip != null) {
            pairingRow(getString(R.string.tailnet_builtin_short), "http://${tailnet.ip}:${settings.port}")
        } else if (addresses.isEmpty()) text(pairs, getString(R.string.no_network), 14f, secondary = true)
        addresses.forEach { address ->
            val label = getString(when (address.priority) {
                0 -> R.string.lan
                1 -> R.string.tailscale
                else -> R.string.other
            })
            pairingRow(label, "http://${address.host}:${settings.port}")
        }
        publicPairingUrl()?.let { pairingRow(getString(R.string.public_connection), it) }
    }

    private fun refreshTailnet(state: ServerStatus.State, tailnet: TailnetStatus.State) {
        val enabled = settings.tailnetEnabled
        tailnetStatusText.text = if (enabled && !state.running) getString(R.string.needs_server) else tailnet.display(this)
        tailnetStatusText.setTextColor(statusColor(when {
            !enabled -> Tone.NEUTRAL
            !state.running -> Tone.WARN
            tailnet.mode == TailnetStatus.Mode.RUNNING -> Tone.GOOD
            tailnet.mode == TailnetStatus.Mode.NEEDS_LOGIN -> Tone.WARN
            tailnet.mode == TailnetStatus.Mode.ERROR -> Tone.BAD
            else -> Tone.BUSY
        }))
        val needsLogin = tailnet.mode == TailnetStatus.Mode.NEEDS_LOGIN && tailnet.error == null
        tailnetLogin.visibility = if (needsLogin) View.VISIBLE else View.GONE
        tailnetHint.visibility = tailnetLogin.visibility
        tailnetLogout.visibility = if (tailnet.mode == TailnetStatus.Mode.RUNNING) View.VISIBLE else View.GONE
        tailnetKey.hint = getString(if (settings.tailnetAuthKey.isEmpty()) R.string.tailnet_auth_key_hint
            else R.string.tailnet_auth_key_saved)
        updating = true
        tailnetSwitch.isChecked = enabled
        updating = false
    }

    private fun refreshTunnel(state: ServerStatus.State, tunnel: TunnelStatus.State) {
        val enabled = settings.tunnelEnabled
        val configured = settings.tunnelHost.isNotBlank() && settings.tunnelUser.isNotBlank()
        tunnelStatusText.text = when {
            enabled && !configured -> getString(R.string.server_not_set_up)
            enabled && !state.running -> getString(R.string.needs_server)
            else -> tunnel.display(this)
        }
        tunnelStatusText.setTextColor(statusColor(when {
            !enabled -> Tone.NEUTRAL
            !configured || !state.running -> Tone.WARN
            tunnel.mode == TunnelStatus.Mode.CONNECTED -> Tone.GOOD
            tunnel.mode == TunnelStatus.Mode.ERROR -> Tone.BAD
            else -> Tone.BUSY
        }))
        serverTarget.visibility = if (configured) View.VISIBLE else View.GONE
        if (configured) {
            serverTarget.text = getString(R.string.server_target, settings.tunnelUser, settings.tunnelHost,
                settings.tunnelPort, settings.tunnelRemotePort) + settings.publicUrl.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
        }
        hostFingerprint.text = getString(R.string.host_fingerprint,
            (tunnel.hostKeyFingerprint ?: settings.trustedHostFingerprint).ifEmpty { getString(R.string.not_trusted) })
        trustNewKey.visibility = if (tunnel.error == TunnelStatus.Error.HOST_KEY_CHANGED) View.VISIBLE else View.GONE
        if (tunnel.error != lastTunnelError &&
            (tunnel.error == TunnelStatus.Error.HOST_KEY_CHANGED || tunnel.error == TunnelStatus.Error.KEY_REJECTED)) {
            serverKeys.open = true
        }
        lastTunnelError = tunnel.error
        updating = true
        tunnelSwitch.isChecked = enabled
        updating = false
    }

    private fun refreshUpdates() {
        val updateState = AppUpdater.state
        val release = AppUpdater.available
        updateBanner.visibility = if (release != null) View.VISIBLE else View.GONE
        if (release != null) {
            updateBannerText.text = if (updateState is UpdateState.Available || updateState is UpdateState.Idle)
                getString(R.string.update_status_available, release.version) else AppUpdater.stateText(this)
        }
        installUpdate.isEnabled = release != null &&
            updateState !is UpdateState.Downloading && updateState !is UpdateState.Installing
        installUpdate.alpha = if (installUpdate.isEnabled) 1f else 0.5f
        // One action at a time: "Allow installing updates" replaces Install only once Android asked for it.
        val needsPermission = updateState is UpdateState.PermissionRequired && !packageManager.canRequestPackageInstalls()
        allowUpdates.visibility = if (needsPermission) View.VISIBLE else View.GONE
        installUpdate.visibility = if (needsPermission) View.GONE else View.VISIBLE
        updateRow.subtitle(getString(R.string.version, BuildConfig.VERSION_NAME) + " · " + AppUpdater.stateText(this))
        // Without an update source there is nothing to check: the row only states the version.
        val canCheck = settings.updateSource.isNotBlank()
        updateRow.title.text = if (!canCheck) getString(R.string.version, BuildConfig.VERSION_NAME) else when (updateState) {
            UpdateState.Checking -> getString(R.string.update_checking)
            is UpdateState.Available -> getString(R.string.update_now_version, updateState.release.version)
            is UpdateState.Downloading -> updateState.percent?.let { getString(R.string.update_downloading_percent, it) }
                ?: getString(R.string.update_downloading)
            is UpdateState.PermissionRequired -> if (needsPermission) getString(R.string.update_allow_installs)
                else getString(R.string.update_now_version, updateState.release.version)
            is UpdateState.Installing -> getString(R.string.update_installing)
            else -> getString(R.string.check_updates)
        }
        val actionable = updateState is UpdateState.Available || updateState is UpdateState.PermissionRequired
        updateRow.title.setTextColor(color(if (actionable) R.color.accent else R.color.text_primary))
        updateRow.view.isEnabled = canCheck && updateState !is UpdateState.Checking &&
            updateState !is UpdateState.Downloading && updateState !is UpdateState.Installing
        updateRow.view.alpha = if (updateRow.view.isEnabled || !canCheck) 1f else 0.6f
        if (!canCheck) updateRow.subtitle(AppUpdater.stateText(this))
        updateSourceRow.value.text = sourceLabel(settings.updateSource) ?: getString(R.string.console_not_set)
    }

    private fun maybeShowUpdatePrompt() {
        val state = AppUpdater.state
        if (state !is UpdateState.Available) {
            updatePromptDialog?.dismiss()
            updatePromptDialog = null
            return
        }
        if (!activityVisible || isFinishing || isDestroyed || installRequested || settings.updateSource.isBlank() ||
            whatsNewDialog != null) return
        val version = state.release.version
        if (!UpdatePrompt.shouldShow(version, settings.dismissedUpdateVersion, state.manual,
                updatePromptDialog != null || shownUpdatePromptVersions.any { Releases.compareVersions(it, version) == 0 },
                busy = false)) return
        shownUpdatePromptVersions += version
        updatePromptDialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_prompt_title, version))
            .setMessage(R.string.update_prompt_message)
            .setPositiveButton(R.string.update_now) { _, _ -> AppUpdater.downloadAndInstall(this) }
            .setNegativeButton(R.string.update_later) { _, _ -> settings.dismissedUpdateVersion = version }
            .setOnCancelListener { settings.dismissedUpdateVersion = version }
            .create().also { dialog ->
                dialog.setOnDismissListener { if (updatePromptDialog === dialog) updatePromptDialog = null }
                dialog.show()
            }
    }

    private fun previousInstalledVersion(): String? =
        InstalledVersionHistory.from(settings.installedVersionHistory).previous(BuildConfig.VERSION_NAME)

    @Suppress("DEPRECATION")
    private fun wasUpdated(): Boolean {
        val info = packageManager.getPackageInfo(packageName, 0)
        return AfterUpdatePolicy.isUpdate(previousInstalledVersion(), info.firstInstallTime, info.lastUpdateTime, afterUpdate)
    }

    @Suppress("DEPRECATION")
    private fun notesPending(): Boolean {
        if (debugShowWhatsNew) return true
        val info = packageManager.getPackageInfo(packageName, 0)
        return AfterUpdatePolicy.shouldShowNotes(BuildConfig.VERSION_NAME, settings.notesShownVersion,
            previousInstalledVersion(), info.firstInstallTime, info.lastUpdateTime, afterUpdate)
    }

    @Suppress("DEPRECATION")
    private fun maybeShowWhatsNew() {
        if (!activityVisible || isFinishing || isDestroyed || whatsNewDialog != null) return
        if (notesPending()) {
            debugShowWhatsNew = false
            returnToConsoleAfterNotes = settings.consoleUrl.isNotEmpty()
            showWhatsNew()
        } else settings.notesShownVersion = BuildConfig.VERSION_NAME
    }

    private fun showWhatsNew() {
        if (isFinishing || isDestroyed || whatsNewDialog != null) return
        faces.showConsole(false, animate = false)
        updatePromptDialog?.dismiss()
        val previous = previousInstalledVersion()
        val notes = assets.open("release-notes.json").bufferedReader().use {
            ReleaseNotes.parse(it.readText()).between(previous, BuildConfig.VERSION_NAME)
        }
        val title = if (notes.size > 1 && previous != null) getString(R.string.whats_new_since, previous)
            else getString(R.string.whats_new_version, BuildConfig.VERSION_NAME)
        val chinese = resources.configuration.locales[0].language == "zh"
        val body = if (notes.isEmpty()) getString(R.string.whats_new_empty) else notes.joinToString("\n\n") { note ->
            note.version + "\n" + (if (chinese) note.zh else note.en).joinToString("\n") { "• $it" }
        }
        val offerReopen = wasUpdated() && !SystemSettings.canDrawOverlays(this) && !settings.updateReopenHintDismissed
        val message = column().apply { setPadding(dp(24), dp(8), dp(24), dp(8)) }
        text(message, body)
        if (offerReopen) text(message, getString(if (isXiaomi()) R.string.update_reopen_xiaomi_help
            else R.string.update_reopen_help), 13f, secondary = true)
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(message) })
            .setPositiveButton(android.R.string.ok, null)
        if (offerReopen) {
            builder.setNeutralButton(R.string.update_reopen) { _, _ ->
                settings.updateReopenHintDismissed = true
                openUpdateReopenSettings()
            }.setNegativeButton(R.string.update_reopen_dismiss) { _, _ -> settings.updateReopenHintDismissed = true }
        }
        whatsNewDialog = builder.create().also { dialog ->
            dialog.setOnDismissListener {
                if (whatsNewDialog === dialog) whatsNewDialog = null
                if (returnToConsoleAfterNotes && !isFinishing && !isDestroyed) {
                    returnToConsoleAfterNotes = false
                    if (settings.consoleUrl.isNotEmpty()) showConsole()
                }
            }
            dialog.show()
            settings.notesShownVersion = BuildConfig.VERSION_NAME
        }
    }

    private fun openUpdateReopenSettings() {
        val overlay = Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri())
        if (isXiaomi()) launch(Intent("miui.intent.action.APP_PERM_EDITOR")
            .setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity"))
            .putExtra("extra_pkgname", packageName), overlay, appDetails())
        else launch(overlay, appDetails())
    }

    private fun publicPairingUrl(): String? = settings.publicUrl.takeIf {
        settings.tunnelHost.isNotBlank() && settings.tunnelUser.isNotBlank() && it.isNotBlank()
    }

    // ---------------------------------------------------------------- own server

    private fun loadServerFields() {
        hostField.setText(settings.tunnelHost)
        portField.setText(settings.tunnelPort.toString())
        userField.setText(settings.tunnelUser)
        remoteField.setText(settings.tunnelRemotePort.toString())
        publicUrlField.setText(settings.publicUrl)
        checkCloudflare(settings.tunnelHost)
    }

    private fun recognize() {
        val info = ServerInfoParser.parse(pasteBox.text.toString())
        recognizedText.visibility = View.VISIBLE
        if (info.isEmpty) {
            recognizedText.text = getString(R.string.recognized_nothing)
            recognizedText.background = rounded(color(R.color.warn_container), 12)
            recognizedText.setTextColor(color(R.color.on_warn_container))
            return
        }
        info.host?.let { hostField.setText(it) }
        info.sshPort?.let { portField.setText(it.toString()) }
        info.user?.let { userField.setText(it) }
        info.remotePort?.let { remoteField.setText(it.toString()) }
        info.publicUrl?.let { publicUrlField.setText(it) }
        val found = mutableListOf<String>()
        val defaults = mutableListOf<String>()
        fun item(label: Int, value: Any?, fallback: String?) {
            when {
                value != null -> found += getString(R.string.item_value, getString(label), value.toString())
                fallback != null -> defaults += getString(R.string.item_value, getString(label), fallback)
            }
        }
        item(R.string.ssh_host, info.host, null)
        item(R.string.ssh_port, info.sshPort, portField.text.toString().ifBlank { Settings.DEFAULT_TUNNEL_PORT.toString() })
        item(R.string.ssh_user, info.user, userField.text.toString().ifBlank { Settings.DEFAULT_TUNNEL_USER })
        item(R.string.remote_port, info.remotePort, remoteField.text.toString().ifBlank { Settings.DEFAULT_REMOTE_PORT.toString() })
        item(R.string.public_url, info.publicUrl, null)
        val separator = getString(R.string.list_separator)
        val lines = mutableListOf(getString(R.string.recognized, found.joinToString(separator)))
        if (defaults.isNotEmpty()) lines += getString(R.string.recognized_defaults, defaults.joinToString(separator))
        if (hostField.text.isBlank()) lines += getString(R.string.recognized_missing, getString(R.string.ssh_host))
        if (info.hostFromUrl) lines += getString(R.string.host_from_url_note)
        lines += getString(R.string.recognized_check)
        recognizedText.text = lines.joinToString("\n")
        val complete = hostField.text.isNotBlank() && !info.hostFromUrl
        recognizedText.background = rounded(color(if (complete) R.color.good_container else R.color.warn_container), 12)
        recognizedText.setTextColor(color(if (complete) R.color.on_good_container else R.color.on_warn_container))
        checkCloudflare(hostField.text.toString().trim())
    }

    private fun saveServer() {
        val host = hostField.text.toString().trim().removePrefix("[").removeSuffix("]")
        val user = userField.text.toString().trim().ifEmpty { Settings.DEFAULT_TUNNEL_USER }
        val sshPort = portField.text.toString().trim().ifEmpty { Settings.DEFAULT_TUNNEL_PORT.toString() }.toIntOrNull()
        val remotePort = remoteField.text.toString().trim().ifEmpty { Settings.DEFAULT_REMOTE_PORT.toString() }.toIntOrNull()
        val url = publicUrlField.text.toString().trim().trimEnd('/')
        val validUrl = url.isEmpty() || runCatching {
            val parsed = java.net.URI(url)
            parsed.scheme in listOf("http", "https") && !parsed.host.isNullOrEmpty() && parsed.rawQuery == null &&
                parsed.rawFragment == null && parsed.userInfo == null
        }.getOrDefault(false)
        if (host.isEmpty() || host.any { it.isWhitespace() } || sshPort == null || sshPort !in 1..65535 ||
            remotePort == null || remotePort !in 1..65535 || !validUrl) {
            Toast.makeText(this, R.string.connection_invalid, Toast.LENGTH_LONG).show()
            if (host.isEmpty()) hostField.error = getString(R.string.connection_invalid)
            return
        }
        settings.tunnelHost = host
        settings.tunnelPort = sshPort
        settings.tunnelUser = user
        settings.tunnelRemotePort = remotePort
        settings.publicUrl = url
        loadServerFields()
        if (ServerStatus.value.running) ServerService.start(this, restart = true)
        Toast.makeText(this, R.string.connection_saved, Toast.LENGTH_SHORT).show()
        refresh()
    }

    /** SSH cannot pass an HTTP CDN; warn when the host resolves into Cloudflare's ranges. */
    private fun checkCloudflare(host: String) {
        val generation = ++cloudflareCheck
        cloudflareWarning.visibility = View.GONE
        val name = host.trim().removePrefix("[").removeSuffix("]")
        if (name.isEmpty()) return
        Thread({
            val proxied = runCatching {
                IpAddresses.parse(name)?.let { listOf(it) } ?: InetAddress.getAllByName(name).map { it.address }
            }.getOrDefault(emptyList()).any(IpAddresses::isCloudflare)
            runOnUiThread {
                if (generation != cloudflareCheck || isDestroyed) return@runOnUiThread
                cloudflareWarning.text = getString(R.string.cloudflare_warning, name)
                cloudflareWarning.visibility = if (proxied) View.VISIBLE else View.GONE
            }
        }, "tentacle-dns").start()
    }

    // ---------------------------------------------------------------- actions

    private fun openLoginUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "http" && uri.scheme != "https") return
        launch(Intent(Intent.ACTION_VIEW, uri))
    }

    private fun requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            launch(Intent(SystemSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri()),
                Intent(SystemSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), appDetails())
        } else {
            @Suppress("DEPRECATION")
            requestRuntimePermission(Manifest.permission.READ_EXTERNAL_STORAGE, 1)
        }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestRuntimePermission(Manifest.permission.POST_NOTIFICATIONS, 2)
        } else {
            launch(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName), appDetails())
        }
    }

    private fun requestRuntimePermission(permission: String, requestCode: Int) {
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED ||
            (settings.wasPermissionRequested(permission) && !shouldShowRequestPermissionRationale(permission))) {
            launch(appDetails())
        } else {
            settings.markPermissionRequested(permission)
            requestPermissions(arrayOf(permission), requestCode)
        }
    }

    private fun changePort() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(settings.port.toString())
            selectAll()
            contentDescription = getString(R.string.server_port)
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this).setTitle(getString(R.string.port_title))
            .setView(box).setNegativeButton(getString(R.string.cancel), null).setPositiveButton(getString(R.string.save), null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val port = input.text.toString().toIntOrNull()
                if (port == null || port !in 1024..65535) input.error = getString(R.string.port_error)
                else {
                    val changed = port != settings.port
                    settings.port = port
                    if (changed && ServerStatus.value.running) ServerService.start(this, restart = true)
                    refresh()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun languageLabel(): String = when (AppLanguage.currentTag(this)) {
        "en" -> getString(R.string.language_english)
        "zh-CN" -> getString(R.string.language_chinese)
        else -> getString(R.string.language_system)
    }

    private fun chooseLanguage() {
        val labels = arrayOf(getString(R.string.language_system), getString(R.string.language_english), getString(R.string.language_chinese))
        val tags = arrayOf("", "en", "zh-CN")
        AlertDialog.Builder(this).setTitle(R.string.language)
            .setSingleChoiceItems(labels, tags.indexOf(AppLanguage.currentTag(this))) { dialog, index ->
                AppLanguage.set(this, tags[index])
                dialog.dismiss()
                if (ServerStatus.value.running) ServerService.start(this)
                if (Build.VERSION.SDK_INT < 33) recreate()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun showAppLog() {
        val value = try {
            AppLog.snapshot().lineSequence().toList().takeLast(300).joinToString("\n")
                .ifEmpty { getString(R.string.app_log_empty) }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.app_log_failed, Toast.LENGTH_LONG).show()
            return
        }
        val logText = TextView(this).apply {
            text = value
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(color(R.color.text_primary))
            setTextIsSelectable(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val logScroll = ScrollView(this).apply { addView(logText) }
        // Newest lines are what matter: open at the end.
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        AlertDialog.Builder(this)
            .setTitle(R.string.app_log)
            .setView(logScroll)
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.clear) { _, _ -> confirmClearAppLog() }
            .setPositiveButton(R.string.copy) { _, _ -> copy(getString(R.string.app_log), value) }
            .show()
    }

    private fun confirmClearAppLog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.app_log_clear_title)
            .setMessage(R.string.app_log_clear_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.clear) { _, _ ->
                try {
                    AppLog.clear()
                    Toast.makeText(this, R.string.app_log_cleared, Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(this, R.string.app_log_failed, Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun copy(label: String, value: String) {
        val clip = ClipData.newPlainText(label, value)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        Toast.makeText(this, getString(R.string.copied), Toast.LENGTH_SHORT).show()
    }

    private fun launch(vararg intents: Intent) {
        for (intent in intents) {
            try { startActivity(intent); return } catch (_: Exception) { /* Try the next settings page. */ }
        }
        Toast.makeText(this, getString(R.string.settings_unavailable), Toast.LENGTH_LONG).show()
    }

    private fun packageUri(): Uri = Uri.parse("package:$packageName")
    private fun appDetails(): Intent = Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri())
    private fun isXiaomi(): Boolean = listOf(Build.MANUFACTURER, Build.BRAND).any {
        it.equals("Xiaomi", true) || it.equals("Redmi", true) || it.equals("POCO", true)
    }

    /** Home's and Settings' summary of what the computer may read, plus the alert levels allowed. */
    private fun refreshShared() {
        if (!::alertsRow.isInitialized || !::sharedSmsRow.isInitialized) return
        fun state(enabled: Boolean, access: Boolean): Pair<String, Tone> = when {
            !enabled -> getString(R.string.value_off) to Tone.NEUTRAL
            !access -> getString(R.string.value_needs_permission) to Tone.WARN
            else -> getString(R.string.value_on) to Tone.GOOD
        }
        val codes = state(settings.codesEnabled, smsCodeAccess())
        val notifications = state(settings.phoneNotificationsEnabled, notificationCodeAccess())
        val sms = state(settings.smsEnabled, smsReadAccess())
        listOf(sharedCodesRow to codes, codesRow to codes, sharedNotificationsRow to notifications,
            phoneNotificationsRow to notifications, sharedSmsRow to sms, smsRow to sms).forEach { (row, value) ->
            row.value.text = value.first
            row.value.setTextColor(statusColor(value.second))
        }
        val permissions = dev.tentacle.notify.PhoneNotifications.permissions(this)
        val levels = buildList {
            add(getString(R.string.level_normal))
            if (settings.urgentAllowed) add(getString(R.string.level_ring))
            if (settings.forcedAllowed) add(getString(R.string.level_forced))
        }.joinToString(getString(R.string.list_separator))
        val blocked = !permissions.notificationsAllowed || !permissions.normalChannelAllowed
        alertsRow.value.text = if (blocked) getString(R.string.value_needs_permission) else levels
        alertsRow.value.setTextColor(statusColor(if (blocked) Tone.WARN else Tone.NEUTRAL))
    }

    private fun consoleHost(): String? = settings.consoleUrl.takeIf { it.isNotEmpty() }?.let {
        Uri.parse(it).host ?: it
    }

    private fun sourceLabel(source: String): String? = source.takeIf { it.isNotBlank() }?.let {
        if ("://" in it) Uri.parse(it).host ?: it else it
    }

    // ---------------------------------------------------------------- widgets

    /** A settings-style list row: title (and optional subtitle) with a value and a chevron. */
    private inner class ListRow(val view: LinearLayout, val title: TextView, private val sub: TextView, val value: TextView) {
        fun subtitle(text: String?) {
            sub.text = text.orEmpty()
            sub.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** A titled group of rows in one rounded card, like a phone's own settings app. */
    private fun group(parent: LinearLayout, title: String): LinearLayout {
        sectionLabel(parent, title)
        return column().apply {
            background = getDrawable(R.drawable.bg_card)
            clipToOutline = true
            parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(12) })
        }
    }

    private fun groupItem(group: LinearLayout): LinearLayout {
        if (group.childCount > 0) group.addView(View(this).apply { setBackgroundColor(color(R.color.outline)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(16) })
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(12), dp(10))
            group.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun listRow(group: LinearLayout, title: String, subtitle: String? = null, chevron: Boolean = true,
                        onClick: () -> Unit): ListRow {
        val line = groupItem(group).apply {
            background = getDrawable(R.drawable.bg_row)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val texts = column()
        line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val titleView = text(texts, title, 16f).apply { setPadding(0, 0, 0, 0) }
        val sub = text(texts, subtitle.orEmpty(), 13f, secondary = true).apply {
            setPadding(0, dp(2), 0, 0)
            visibility = if (subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        val value = text(line, "", 14f, secondary = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(170)
            gravity = Gravity.END
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(12)
        }
        if (chevron) line.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            drawable.mutate().setTint(color(R.color.off))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(4) })
        else value.setPadding(0, 0, dp(4), 0)
        return ListRow(line, titleView, sub, value)
    }

    /** A list row whose whole width toggles its switch. */
    private fun switchRow(group: LinearLayout, title: String, subtitle: String?, checked: Boolean,
                          action: (Boolean) -> Unit): Switch {
        val line = groupItem(group).apply { background = getDrawable(R.drawable.bg_row) }
        val texts = column()
        line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        text(texts, title, 16f).setPadding(0, 0, 0, 0)
        if (subtitle != null) text(texts, subtitle, 13f, secondary = true).setPadding(0, dp(2), 0, 0)
        val toggle = Switch(this).apply {
            isChecked = checked
            contentDescription = title
            setOnCheckedChangeListener { _, value -> if (!updating) action(value) }
        }
        line.addView(toggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = dp(12) })
        line.setOnClickListener { toggle.toggle() }
        line.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return toggle
    }

    /** A tab's title at the top of its page. */
    private fun headline(parent: LinearLayout, value: String): TextView = text(parent, value, 24f, bold = true).apply {
        setPadding(dp(4), dp(4), dp(4), dp(12))
        accessibilityHeading()
    }

    /** A small label over a group of cards or rows. */
    private fun sectionLabel(parent: LinearLayout, value: String): TextView = text(parent, value, 14f, bold = true).apply {
        setTextColor(color(R.color.text_secondary))
        setPadding(dp(4), dp(8), dp(4), dp(6))
        accessibilityHeading()
    }

    private fun View.accessibilityHeading() {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    /** A collapsible block: a 48dp header row with a chevron, and a body shown on demand. */
    private inner class Expander(parent: LinearLayout, private val title: String, private val section: ScreenSection) {
        val header: TextView = TextView(this@MainActivity)
        val body: LinearLayout = column()
        var open: Boolean
            get() = screenSections.isOpen(section)
            set(value) {
                screenSections.setOpen(section, value)
                if (!value && body.hasFocus()) {
                    getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(body.windowToken, 0)
                    body.clearFocus()
                }
                body.visibility = if (value) View.VISIBLE else View.GONE
                header.text = (if (value) "▾  " else "▸  ") + title
                header.contentDescription = getString(if (value) R.string.section_collapse else R.string.section_expand, title)
            }

        init {
            header.apply {
                setTextAppearance(android.R.style.TextAppearance_DeviceDefault)
                textSize = 15f
                setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
                setTextColor(color(R.color.accent))
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                background = getDrawable(R.drawable.bg_row)
                isClickable = true
                isFocusable = true
                setOnClickListener { this@Expander.open = !this@Expander.open }
            }
            parent.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4) })
            parent.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            this.open = screenSections.isOpen(section)
        }
    }

    private fun expander(parent: LinearLayout, title: String, section: ScreenSection) =
        Expander(parent, title, section)

    private fun card(parent: LinearLayout): LinearLayout = column().apply {
        background = getDrawable(R.drawable.bg_card)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(12) })
    }

    /** Shows the page that holds [target] and scrolls it into view once laid out. */
    private fun scrollToCard(target: View) {
        val owner = allScrolls().firstOrNull { isDescendant(it, target) } ?: return
        tabScrolls.entries.firstOrNull { it.value === owner }?.let { (tab, _) ->
            nav.select(tab)
            if (nav.page != null) nav.select(tab) // a second select returns the tab to its root
        }
        pageScrolls.entries.firstOrNull { it.value === owner }?.let { (page, _) -> nav.open(page) }
        showNavigation()
        val column = owner.getChildAt(0) as ViewGroup
        // Switching pages and expanding change positions; wait until layout has measured them.
        column.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                column.viewTreeObserver.removeOnGlobalLayoutListener(this)
                val bounds = Rect()
                target.getDrawingRect(bounds)
                column.offsetDescendantRectToMyCoords(target, bounds)
                owner.smoothScrollTo(0, bounds.top - dp(8))
            }
        })
        column.requestLayout()
    }

    private fun cardSwitch(parent: LinearLayout, title: String, checked: Boolean, action: (Boolean) -> Unit): Switch =
        switch(parent, title, checked, action).apply {
            textSize = 18f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setPadding(0, 0, 0, dp(4))
        }

    private fun switch(parent: LinearLayout, title: String, checked: Boolean, action: (Boolean) -> Unit): Switch = Switch(this).apply {
        text = title
        textSize = 15f
        setTextColor(color(R.color.text_primary))
        isChecked = checked
        minHeight = dp(48)
        setOnCheckedChangeListener { _, value -> if (!updating) action(value) }
        parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun wayRow(label: String, status: String, tone: Tone, target: View?) {
        val line = row(ways).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
            setPadding(dp(4), 0, dp(4), 0)
            if (target != null) {
                background = getDrawable(R.drawable.bg_row)
                setOnClickListener { scrollToCard(target) }
            }
        }
        badge(line, when (tone) { Tone.GOOD -> "✓"; Tone.WARN -> "!"; Tone.BAD -> "✕"; Tone.BUSY -> "…"; else -> "–" }, tone, 24)
        text(line, label, 15f).apply {
            setTextColor(onContainer(Tone.NEUTRAL))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
        }
        text(line, status, 14f).apply {
            setTextColor(if (tone == Tone.NEUTRAL) color(R.color.text_secondary) else statusColor(tone))
            gravity = Gravity.END
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(8) }
        }
    }

    private fun attentionItem(title: Int, help: Int, action: Int, onClick: () -> Unit) {
        val line = row(attentionItems).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
        val texts = column()
        line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        text(texts, getString(title), 15f, bold = true).setTextColor(color(R.color.on_warn_container))
        text(texts, getString(help), 13f).apply { setTextColor(color(R.color.on_warn_container)); setPadding(0, 0, 0, 0) }
        button(line, getString(action), ButtonKind.PRIMARY, onClick = onClick)
            .also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(10) }
    }

    private fun pairingRow(label: String, baseUrl: String) {
        val link = Pairing.uri(baseUrl, settings.token, DeviceEnvironment.deviceName)
        val line = row(pairs).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        val texts = column()
        line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        text(texts, label, 14f, bold = true).setPadding(0, 0, 0, 0)
        text(texts, if (tokenVisible) link else baseUrl, 12f, secondary = true).apply {
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, 0)
        }
        button(line, getString(R.string.copy), ButtonKind.OUTLINE) { copy(getString(R.string.copy_all_links), link) }
            .also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) }
    }

    private fun field(parent: LinearLayout, label: Int, initial: String, example: String, numeric: Boolean = false): EditText {
        val holder = column()
        val horizontal = parent.orientation == LinearLayout.HORIZONTAL
        parent.addView(holder, if (horizontal) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (parent.childCount > 0) marginStart = dp(10)
        } else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        text(holder, getString(label), 13f, secondary = true).setPadding(dp(2), dp(10), 0, dp(4))
        return EditText(this).apply {
            setText(initial)
            hint = example
            contentDescription = getString(label)
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            textSize = 15f
            styleField(this)
            holder.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun styleField(edit: EditText) {
        edit.background = getDrawable(R.drawable.bg_field)
        edit.setPadding(dp(12), dp(10), dp(12), dp(10))
        edit.minHeight = dp(48)
        edit.setTextColor(color(R.color.text_primary))
        edit.setHintTextColor(color(R.color.off))
    }

    private fun code(parent: LinearLayout, value: String): TextView = text(parent, value, 13f).apply {
        typeface = Typeface.MONOSPACE
        background = getDrawable(R.drawable.bg_code)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        (layoutParams as LinearLayout.LayoutParams).apply { topMargin = dp(4); bottomMargin = dp(4) }
    }

    private fun badge(parent: LinearLayout, symbol: String, tone: Tone, size: Int): TextView = TextView(this).apply {
        gravity = Gravity.CENTER
        textSize = size * 0.45f
        setTypeface(null, Typeface.BOLD)
        includeFontPadding = false
        setBadge(this, symbol, tone)
        parent.addView(this, LinearLayout.LayoutParams(dp(size), dp(size)))
    }

    private fun setBadge(view: TextView, symbol: String, tone: Tone) {
        view.text = symbol
        view.setTextColor(color(R.color.card))
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (tone == Tone.NEUTRAL) color(R.color.off) else statusColor(tone))
        }
    }

    private fun buttonRow(parent: LinearLayout): LinearLayout = row(parent).apply { setPadding(0, dp(8), 0, 0) }

    private fun button(parent: LinearLayout, title: String, kind: ButtonKind, fill: Boolean = false, onClick: () -> Unit): Button =
        Button(this).apply {
            text = title
            isAllCaps = false
            textSize = 15f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            stateListAnimator = null
            minHeight = dp(48)
            minimumHeight = dp(48)
            minWidth = dp(64)
            minimumWidth = dp(64)
            setPadding(dp(18), 0, dp(18), 0)
            styleButton(this, kind)
            setOnClickListener { onClick() }
            // In a button row (fill) buttons share the width equally; otherwise they wrap their label.
            val horizontal = parent.orientation == LinearLayout.HORIZONTAL
            val params = when {
                horizontal && fill -> LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (parent.childCount > 0) marginStart = dp(8)
                }
                fill -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                else -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            parent.addView(this, params.apply { if (!horizontal) topMargin = dp(6) })
        }

    private fun styleButton(button: Button, kind: ButtonKind) {
        button.background = getDrawable(when (kind) {
            ButtonKind.PRIMARY -> R.drawable.bg_button_primary
            ButtonKind.TONAL -> R.drawable.bg_button_tonal
            ButtonKind.OUTLINE -> R.drawable.bg_button_outline
        })
        button.setTextColor(color(when (kind) {
            ButtonKind.PRIMARY -> R.color.on_accent
            ButtonKind.TONAL -> R.color.on_accent_container
            ButtonKind.OUTLINE -> R.color.accent
        }))
    }

    private fun container(tone: Tone): Int = color(when (tone) {
        Tone.GOOD -> R.color.good_container
        Tone.WARN -> R.color.warn_container
        Tone.BAD -> R.color.bad_container
        else -> R.color.card
    })

    private fun onContainer(tone: Tone): Int = color(when (tone) {
        Tone.GOOD -> R.color.on_good_container
        Tone.WARN -> R.color.on_warn_container
        Tone.BAD -> R.color.on_bad_container
        else -> R.color.text_primary
    })

    private fun statusColor(tone: Tone): Int = color(when (tone) {
        Tone.GOOD -> R.color.good
        Tone.WARN -> R.color.warn
        Tone.BAD -> R.color.bad
        Tone.BUSY -> R.color.accent
        Tone.NEUTRAL -> R.color.text_secondary
    })

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun color(id: Int): Int = getColor(id)
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row(parent: LinearLayout) = LinearLayout(this).also {
        it.orientation = LinearLayout.HORIZONTAL
        parent.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun text(parent: LinearLayout, value: String, size: Float = 15f, bold: Boolean = false, secondary: Boolean = false): TextView =
        TextView(this).apply {
            setTextAppearance(android.R.style.TextAppearance_DeviceDefault)
            text = value
            textSize = size
            setTextColor(color(if (secondary) R.color.text_secondary else R.color.text_primary))
            if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setLineSpacing(0f, 1.15f)
            setPadding(0, dp(3), 0, dp(3))
            parent.addView(this, LinearLayout.LayoutParams(
                if (parent.orientation == LinearLayout.HORIZONTAL) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
        }

    private companion object {
        val shownUpdatePromptVersions = mutableSetOf<String>()
        const val SMS_PERMISSION_REQUEST = 3
        const val SMS_READ_PERMISSION_REQUEST = 4
        const val REQUEST_DRAFT_STATE = "request_draft"
        const val SECTIONS_STATE = "screen_sections"
        const val NAV_STATE = "phone_navigation"
        const val SCROLL_STATE = "phone_scroll_positions"
        const val MAX_CONTENT_DP = 640
        const val EXTRA_SHOW_UPDATE = "show_update"
        const val REQUEST_REFRESH_MS = 10_000L
    }
}
