package dev.tentacle.console

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import android.window.OnBackInvokedCallback
import dev.tentacle.AppLanguage
import dev.tentacle.BuildConfig
import dev.tentacle.DeviceEnvironment
import dev.tentacle.MainActivity
import dev.tentacle.R
import dev.tentacle.ServerService
import dev.tentacle.ServerStatus
import dev.tentacle.Settings
import dev.tentacle.core.ConsoleBridgePolicy
import dev.tentacle.core.ConsoleUrl
import dev.tentacle.core.PhoneStatus
import dev.tentacle.notify.NotificationHistoryActivity
import dev.tentacle.notify.PhoneNotifications
import dev.tentacle.tailnet.TailnetStatus
import dev.tentacle.tunnel.TunnelStatus
import dev.tentacle.update.AppUpdater
import dev.tentacle.update.UpdateState

/** An owner's web console, with authentication and content owned by the web page. */
class ConsoleActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var panel: ScrollView
    private lateinit var panelBody: LinearLayout
    private var addressField: EditText? = null
    @Volatile private var configuredUrl = ""
    @Volatile private var currentMainFrameUrl = ""
    private var pageUrl = ""
    private var screen = PAGE
    private var errorDescription = ""
    private var resetHistory = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var backCallback: OnBackInvokedCallback? = null
    private var resumed = false
    private var bridgeInstalled = false
    private var lastPhoneStatus = ""
    private val subscriptions = mutableListOf<AutoCloseable>()
    private val statusRefresh = object : Runnable {
        override fun run() {
            if (!resumed) return
            refreshPhoneStatus()
            webView.postDelayed(this, 5_000)
        }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        configuredUrl = settings.consoleUrl
        AppUpdater.initialize(this)
        if (Build.VERSION.SDK_INT >= 34) {
            when {
                intent.getBooleanExtra(EXTRA_HOME, false) ->
                    overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
                intent.getBooleanExtra(PhoneNavigation.EXTRA_FROM_PHONE, false) -> {
                    overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.phone_stay, R.anim.phone_down)
                    overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.phone_up, R.anim.phone_stay)
                }
            }
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.bg))
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                    view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                    WindowInsets.CONSUMED
                } else {
                    @Suppress("DEPRECATION")
                    view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                    @Suppress("DEPRECATION")
                    insets.consumeSystemWindowInsets()
                }
            }
        }
        webView = createWebView()
        updateBridge()
        root.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        panelBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        panel = ScrollView(this).apply {
            isFillViewport = true
            addView(panelBody)
        }
        root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        root.requestApplyInsets()
        val sameAddress = savedInstanceState?.getString("configured_url") == configuredUrl
        val restored = if (sameAddress && configuredUrl.isNotEmpty()) {
            savedInstanceState?.getBundle("web_state")?.let(webView::restoreState) != null
        } else false
        pageUrl = if (sameAddress) savedInstanceState?.getString("page_url") ?: configuredUrl else configuredUrl
        if (restored) currentMainFrameUrl = webView.url.orEmpty()
        when {
            configuredUrl.isEmpty() || sameAddress && savedInstanceState?.getString("screen") == FORM ->
                showAddressForm(savedInstanceState?.getString("address_draft") ?: configuredUrl)
            sameAddress && savedInstanceState?.getString("screen") == ERROR ->
                showError(savedInstanceState.getString("error_description").orEmpty())
            restored -> showPage()
            else -> loadPage(configuredUrl)
        }
    }

    @SuppressLint("SetJavaScriptEnabled") // The console is an interactive web application.
    private fun createWebView() = WebView(this).apply {
        setBackgroundColor(getColor(R.color.bg))
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        // DeviceDefault's light/night themes supply isLightTheme for prefers-color-scheme.
        CookieManager.getInstance().let { cookies ->
            cookies.setAcceptCookie(true)
            cookies.setAcceptThirdPartyCookies(this, false)
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                routeNavigation(request.url.toString())

            @Deprecated("Used by WebView providers on older Android versions")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = routeNavigation(url)

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                currentMainFrameUrl = url
                if (ConsoleUrl.sameOrigin(configuredUrl, url)) pageUrl = url
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                currentMainFrameUrl = url
                if (ConsoleUrl.sameOrigin(configuredUrl, url)) pageUrl = url
                updateBackCallback()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (resetHistory && screen == PAGE) {
                    view.clearHistory()
                    resetHistory = false
                }
                updateBackCallback()
                refreshPhoneStatus(force = true)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && request.url.toString() == pageUrl) {
                    showError(error.description.toString())
                }
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (error.url == pageUrl) showError(getString(R.string.console_ssl_error))
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams): Boolean {
                completeFileChooser(null)
                fileCallback = callback
                try {
                    val pick = params.createIntent().apply {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                    }
                    @Suppress("DEPRECATION") // Framework Activity result API supports API 26 without AndroidX.
                    startActivityForResult(pick, FILE_REQUEST)
                } catch (_: Exception) {
                    completeFileChooser(null)
                    Toast.makeText(this@ConsoleActivity, R.string.console_file_unavailable, Toast.LENGTH_LONG).show()
                }
                return true
            }
        }
    }

    private fun routeNavigation(url: String): Boolean {
        val scheme = Uri.parse(url).scheme
        if (!scheme.equals("https", true) && !scheme.equals("http", true)) return true
        if (ConsoleUrl.sameOrigin(configuredUrl, url)) return false
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.console_browser_unavailable, Toast.LENGTH_LONG).show()
        }
        return true
    }

    private fun showPage() {
        screen = PAGE
        addressField = null
        panel.visibility = View.GONE
        webView.visibility = View.VISIBLE
        updateBackCallback()
    }

    private fun loadPage(url: String) {
        showPage()
        pageUrl = url
        try {
            webView.loadUrl(url)
        } catch (_: Exception) {
            showError(getString(R.string.console_open_error))
        }
    }

    private fun showError(description: String) {
        if (screen != PAGE) return
        screen = ERROR
        currentMainFrameUrl = ""
        updateBackCallback()
        errorDescription = description
        webView.stopLoading()
        webView.visibility = View.GONE
        panel.visibility = View.VISIBLE
        panelBody.removeAllViews()
        label(getString(R.string.console_title), 24f)
        label(getString(R.string.console_load_error, description.ifBlank { getString(R.string.console_open_error) }))
        action(R.string.console_retry) {
            loadPage(pageUrl.takeIf { ConsoleUrl.sameOrigin(configuredUrl, it) } ?: configuredUrl)
        }
        action(R.string.console_change_address) { showAddressForm(configuredUrl) }
    }

    private fun showAddressForm(draft: String) {
        screen = FORM
        currentMainFrameUrl = ""
        updateBackCallback()
        webView.stopLoading()
        webView.visibility = View.GONE
        panel.visibility = View.VISIBLE
        panelBody.removeAllViews()
        label(getString(if (configuredUrl.isEmpty()) R.string.console_not_set_up else R.string.console_change_address), 24f)
        label(getString(R.string.console_setup_help))
        label(getString(R.string.console_url), 14f)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(draft)
            setHint(R.string.console_url_hint)
            contentDescription = getString(R.string.console_url)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.off))
            background = getDrawable(R.drawable.bg_field)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minHeight = dp(48)
        }
        addressField = input
        panelBody.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        action(R.string.save) {
            val normalized = ConsoleUrl.normalize(input.text.toString())
            if (normalized == null || normalized.isEmpty()) {
                input.error = getString(R.string.console_url_invalid)
            } else {
                settings.consoleUrl = normalized
                configuredUrl = normalized
                updateBridge()
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
                input.clearFocus()
                resetHistory = true
                loadPage(normalized)
            }
        }
    }

    @Deprecated("Framework fallback for Android 12 and earlier")
    override fun onBackPressed() {
        if (Build.VERSION.SDK_INT < 33 && screen == PAGE && webView.canGoBack()) goBackInPage()
        else super.onBackPressed()
    }

    private fun goBackInPage() {
        webView.goBack()
        updateBackCallback()
        webView.post { updateBackCallback() }
    }

    private fun updateBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return
        val needed = resumed && screen == PAGE && webView.canGoBack()
        if (needed && backCallback == null) {
            val callback = OnBackInvokedCallback { goBackInPage() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            backCallback = callback
        } else if (!needed) {
            backCallback?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
            backCallback = null
        }
    }

    private fun updateBridge() {
        if (configuredUrl.isNotEmpty() && !bridgeInstalled) {
            webView.addJavascriptInterface(PhoneBridge(), "TentaclePhone")
            bridgeInstalled = true
        } else if (configuredUrl.isEmpty() && bridgeInstalled) {
            webView.removeJavascriptInterface("TentaclePhone")
            bridgeInstalled = false
        }
    }

    private fun bridgeAllowed() = ConsoleBridgePolicy.allowed(configuredUrl, currentMainFrameUrl)

    /** WebView invokes these methods on its bridge thread, never on the UI thread. */
    private inner class PhoneBridge {
        @JavascriptInterface
        fun status(): String {
            if (!bridgeAllowed()) return "{\"v\":1,\"allowed\":false}"
            return phoneStatus()
        }

        @JavascriptInterface
        fun open(target: String): Boolean {
            if (!bridgeAllowed()) return false
            val destination = when (target) {
                "phone", "update" -> MainActivity::class.java
                "alerts" -> NotificationHistoryActivity::class.java
                else -> return false
            }
            runOnUiThread {
                // Navigation may have changed while this bridge call was queued.
                if (!bridgeAllowed()) return@runOnUiThread
                startActivity(Intent(this@ConsoleActivity, destination)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .putExtra(PhoneNavigation.EXTRA_FROM_CONSOLE, true)
                    .putExtra(PhoneNavigation.EXTRA_SHOW_UPDATE, target == "update"))
                PhoneNavigation.nativeOpened(this@ConsoleActivity)
            }
            return true
        }
    }

    private fun phoneStatus(): String {
        val tailnet = TailnetStatus.value
        val tunnel = TunnelStatus.value
        val paths = buildList {
            if (DeviceEnvironment.addresses(this@ConsoleActivity).any { it.priority == 0 }) add("lan")
            if (tailnet.mode == TailnetStatus.Mode.RUNNING && !tailnet.ip.isNullOrEmpty()) add("tailnet")
            if (tunnel.mode == TunnelStatus.Mode.CONNECTED) add("tunnel")
        }
        val update = when (val state = AppUpdater.state) {
            is UpdateState.Available -> state.release.version
            is UpdateState.PermissionRequired -> state.release.version
            is UpdateState.Downloading -> state.release.version
            is UpdateState.Installing -> state.release.version
            else -> null
        }
        return PhoneStatus(
            device = DeviceEnvironment.deviceName,
            app = BuildConfig.VERSION_NAME,
            lang = if (resources.configuration.locales[0].language == "zh") "zh" else "en",
            running = ServerStatus.value.running,
            paths = paths,
            alerts = PhoneNotifications.history(this).snapshot().current.size,
            update = update,
            connectionError = settings.tailnetEnabled && tailnet.mode == TailnetStatus.Mode.ERROR ||
                settings.tunnelEnabled && tunnel.mode == TunnelStatus.Mode.ERROR,
        ).toJson()
    }

    private fun refreshPhoneStatus(force: Boolean = false) {
        if (!resumed) return
        val status = phoneStatus()
        val changed = status != lastPhoneStatus
        lastPhoneStatus = status
        if ((force || changed) && bridgeAllowed()) {
            webView.evaluateJavascript("window.dispatchEvent(new Event('tentaclephonechange'))", null)
        }
    }

    @Deprecated("Framework result API for API 26 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != FILE_REQUEST) return
        val selected = try {
            if (resultCode == RESULT_OK) {
                val uris = linkedSetOf<Uri>()
                data?.data?.let(uris::add)
                data?.clipData?.let { clips ->
                    for (index in 0 until clips.itemCount) clips.getItemAt(index).uri?.let(uris::add)
                }
                uris.takeIf { it.isNotEmpty() }?.toTypedArray()
            } else null
        } catch (_: Exception) {
            null
        }
        completeFileChooser(selected)
    }

    private fun completeFileChooser(result: Array<Uri>?) {
        val callback = fileCallback
        fileCallback = null
        callback?.onReceiveValue(result)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBundle("web_state", Bundle().also { webView.saveState(it) })
        outState.putString("configured_url", configuredUrl)
        outState.putString("page_url", pageUrl)
        outState.putString("screen", screen)
        outState.putString("error_description", errorDescription)
        addressField?.let { outState.putString("address_draft", it.text.toString()) }
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        val savedUrl = settings.consoleUrl
        if (savedUrl != configuredUrl) {
            currentMainFrameUrl = ""
            configuredUrl = savedUrl
            updateBridge()
            resetHistory = true
            if (savedUrl.isEmpty()) showAddressForm("") else loadPage(savedUrl)
        }
        webView.onResume()
        updateBackCallback()
        ServerService.refreshNotificationChannel(this)
        AppUpdater.refreshNotificationChannel(this)
        PhoneNotifications.createChannels(this)
        dev.tentacle.feed.NotificationListenerHealth.ensureBound(this, "console opened")
        AppUpdater.check(this)
        val changed = { runOnUiThread { refreshPhoneStatus() }; Unit }
        subscriptions += ServerStatus.observe { changed() }
        subscriptions += TailnetStatus.observe { changed() }
        subscriptions += TunnelStatus.observe { changed() }
        subscriptions += AppUpdater.observe { changed() }
        refreshPhoneStatus(force = true)
        webView.postDelayed(statusRefresh, 5_000)
    }

    override fun onPause() {
        resumed = false
        updateBackCallback()
        subscriptions.forEach(AutoCloseable::close)
        subscriptions.clear()
        webView.removeCallbacks(statusRefresh)
        CookieManager.getInstance().flush()
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        completeFileChooser(null)
        root.removeView(webView)
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < 34 && intent.getBooleanExtra(PhoneNavigation.EXTRA_FROM_PHONE, false)) {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.phone_up, R.anim.phone_stay)
        }
    }

    private fun label(value: String, size: Float = 16f) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(getColor(R.color.text_primary))
        setPadding(0, dp(6), 0, dp(10))
        panelBody.addView(this)
    }

    private fun action(title: Int, onClick: () -> Unit) = Button(this).apply {
        setText(title)
        isAllCaps = false
        minHeight = dp(48)
        background = getDrawable(R.drawable.bg_button_outline)
        setTextColor(getColor(R.color.accent))
        setOnClickListener { onClick() }
        panelBody.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_HOME = "console_home"
        private const val FILE_REQUEST = 1
        private const val PAGE = "page"
        private const val FORM = "form"
        private const val ERROR = "error"
    }
}
