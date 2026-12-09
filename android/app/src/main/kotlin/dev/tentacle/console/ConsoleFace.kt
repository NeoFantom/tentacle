package dev.tentacle.console

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
import dev.tentacle.BuildConfig
import dev.tentacle.DeviceEnvironment
import dev.tentacle.R
import dev.tentacle.ServerService
import dev.tentacle.ServerStatus
import dev.tentacle.Settings
import dev.tentacle.core.ConsoleBridgePolicy
import dev.tentacle.core.ConsoleCookie
import dev.tentacle.core.ConsoleUrl
import dev.tentacle.core.PhoneStatus
import dev.tentacle.notify.PhoneNotifications
import dev.tentacle.tailnet.TailnetStatus
import dev.tentacle.tunnel.TunnelStatus
import dev.tentacle.update.AppUpdater
import dev.tentacle.update.UpdateState

/** The live console face hosted by [dev.tentacle.MainActivity]. */
class ConsoleFace(
    private val activity: Activity,
    savedInstanceState: Bundle?,
    private val openPhone: (String) -> Unit,
    private val historyChanged: () -> Unit,
    private val addressChanged: () -> Unit,
    initialSessionKey: String? = null,
) {
    private val settings = Settings(activity)
    val view = FrameLayout(activity)
    private var webView: WebView? = null
    private val placeholder = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true // Consume skeleton-area taps instead of passing them to the page underneath.
    }
    private val topBar = FaceTopBar(activity, computer = true)
    private val placeholderBody = FrameLayout(activity)
    private var loadGeneration = 0L
    private var committed = false
    private var finished = false
    private var painted = false
    private var pendingPaintGeneration: Long? = null
    private var revealed = false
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
    private var resumed = false
    private var bridgeInstalled = false
    private var lastPhoneStatus = ""
    private var lastSyncedTcs: String? = null
    private val cookieSyncTask = Runnable { syncCookieWithService(force = true) }
    @Volatile var active = false
        set(value) {
            if (field == value) return
            field = value
            updateForegroundSession()
            webView?.let { it.post { claimLeftEdge(it) } }
        }
    private val subscriptions = mutableListOf<AutoCloseable>()
    private val statusRefresh = object : Runnable {
        override fun run() {
            if (!resumed || !bridgeAllowed()) return
            refreshPhoneStatus()
            webView?.postDelayed(this, STATUS_REFRESH_MS)
        }
    }

    init {
        configuredUrl = settings.consoleUrl
        view.setBackgroundColor(consoleBackground())
        placeholder.setBackgroundColor(consoleBackground())
        showPlaceholderBar(getString(R.string.face_connecting))
        placeholder.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)))
        placeholderBody.addView(ConsoleSkeleton(activity), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        placeholder.addView(placeholderBody, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        panelBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        panel = ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(consoleBackground())
            addView(panelBody)
        }
        placeholderBody.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        view.addView(placeholder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Attached and visible from startup, including while the phone covers this face.
        ensureWebView()
        val initialSessionUrl = initialSessionKey?.let { key ->
            ConsoleReplyNotifications.cancel(activity, key)
            ConsoleUrl.sessionUrl(configuredUrl, key)
        }
        val sameAddress = savedInstanceState?.getString("configured_url") == configuredUrl
        val restored = if (initialSessionUrl == null && sameAddress && configuredUrl.isNotEmpty()) {
            ensureWebView()
            savedInstanceState?.getBundle("web_state")?.let { webView?.restoreState(it) } != null
        } else false
        pageUrl = initialSessionUrl
            ?: if (sameAddress) savedInstanceState?.getString("page_url") ?: configuredUrl else configuredUrl
        if (restored) currentMainFrameUrl = webView?.url.orEmpty()
        when {
            configuredUrl.isEmpty() || (initialSessionUrl == null && sameAddress && savedInstanceState?.getString("screen") == FORM) ->
                showAddressForm(savedInstanceState?.getString("address_draft") ?: configuredUrl)
            initialSessionUrl != null -> loadPage(initialSessionUrl)
            sameAddress && savedInstanceState?.getString("screen") == ERROR ->
                showError(savedInstanceState.getString("error_description").orEmpty())
            restored -> showPage()
            else -> loadPage(configuredUrl)
        }
    }

    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)
    private fun consoleBackground(): Int = if (
        activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    ) Color.rgb(0x14, 0x13, 0x11) else Color.rgb(0xF4, 0xF3, 0xF1)

    private fun ensureWebView(): WebView {
        webView?.let { return it }
        return createWebView().also { created ->
            webView = created
            updateBridge()
            view.addView(created, 0, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (resumed) {
                created.onResume()
                scheduleStatusRefresh()
            }
        }
    }

    private fun scheduleStatusRefresh() {
        webView?.let {
            it.removeCallbacks(statusRefresh)
            if (resumed && bridgeAllowed()) it.postDelayed(statusRefresh, STATUS_REFRESH_MS)
        }
    }

    @SuppressLint("SetJavaScriptEnabled") // The console is an interactive web application.
    private fun createWebView() = object : WebView(activity) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val generation = pendingPaintGeneration ?: return
            pendingPaintGeneration = null
            postOnAnimation {
                if (generation == loadGeneration && screen == PAGE) {
                    painted = true
                    revealPage()
                }
            }
        }
    }.apply {
        setBackgroundColor(consoleBackground())
        addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> claimLeftEdge(v) }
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

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val reqUrl = request.url.toString()
                val path = request.url.path.orEmpty()
                if (ConsoleUrl.sameOrigin(configuredUrl, reqUrl) &&
                    (path.endsWith("/api/login") || path.endsWith("/api/logout"))
                ) {
                    view.postDelayed(cookieSyncTask, LOGIN_COOKIE_SYNC_DELAY_MS)
                    view.postDelayed(cookieSyncTask, LOGIN_COOKIE_SYNC_RETRY_MS)
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                currentMainFrameUrl = url
                if (ConsoleUrl.sameOrigin(configuredUrl, url)) pageUrl = url
                updateForegroundSession()
                if (screen == PAGE) showLoading()
                scheduleStatusRefresh()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                currentMainFrameUrl = url
                if (ConsoleUrl.sameOrigin(configuredUrl, url)) pageUrl = url
                updateForegroundSession()
                historyChanged()
                scheduleStatusRefresh()
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (screen != PAGE || url != pageUrl) return
                committed = true
                val generation = loadGeneration
                view.postVisualStateCallback(generation, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (generation == loadGeneration && screen == PAGE) {
                            // Wait for an actual WebView draw of the committed state,
                            // then a frame before fading the native cover.
                            pendingPaintGeneration = generation
                            view.invalidate()
                        }
                    }
                })
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (ConsoleUrl.sameOrigin(configuredUrl, url)) currentMainFrameUrl = url
                if (screen == PAGE && url == pageUrl) {
                    finished = true
                    revealPage()
                }
                if (resetHistory && screen == PAGE) {
                    view.clearHistory()
                    resetHistory = false
                }
                updateForegroundSession()
                syncCookieWithService()
                historyChanged()
                refreshPhoneStatus(force = true)
                scheduleStatusRefresh()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && request.url.toString() == pageUrl) {
                    showError(error.description.toString())
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame && request.url.toString() == pageUrl && errorResponse.statusCode >= 400) {
                    showError("HTTP ${errorResponse.statusCode}")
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
                if (!active) {
                    callback.onReceiveValue(null)
                    return true
                }
                completeFileChooser(null)
                fileCallback = callback
                try {
                    val pick = params.createIntent().apply {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                    }
                    @Suppress("DEPRECATION") // Framework Activity result API supports API 26 without AndroidX.
                    activity.startActivityForResult(pick, FILE_REQUEST)
                } catch (_: Exception) {
                    completeFileChooser(null)
                    Toast.makeText(activity, R.string.console_file_unavailable, Toast.LENGTH_LONG).show()
                }
                return true
            }
        }
    }

    /**
     * Android's back gesture owns the screen's left edge, which is where people start the swipe that opens
     * the console's session drawer. While this face is in front, give a band of that edge to the page (the
     * system honours at most 200dp per edge); the rest of the edge, and the right edge, still go back.
     */
    private fun claimLeftEdge(v: View) {
        if (Build.VERSION.SDK_INT < 29) return
        if (!active || v.height == 0) {
            v.systemGestureExclusionRects = emptyList()
            return
        }
        val width = maxOf(v.rootWindowInsets?.systemGestureInsets?.left ?: 0, dp(24))
        val band = minOf(dp(EDGE_BAND_DP), v.height)
        val top = ((v.height * 0.55f).toInt() - band / 2).coerceIn(0, v.height - band)
        v.systemGestureExclusionRects = listOf(Rect(0, top, width, top + band))
    }

    private fun routeNavigation(url: String): Boolean {
        val scheme = Uri.parse(url).scheme
        if (!scheme.equals("https", true) && !scheme.equals("http", true)) return true
        if (ConsoleUrl.sameOrigin(configuredUrl, url)) return false
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.console_browser_unavailable, Toast.LENGTH_LONG).show()
        }
        return true
    }

    private fun showPage() {
        screen = PAGE
        addressField = null
        ensureWebView().visibility = View.VISIBLE
        showLoading()
        historyChanged()
    }

    /** The native stand-in for the web console's bar until the page has painted. */
    private fun showPlaceholderBar(status: String) {
        topBar.setName(getString(R.string.face_computer))
        topBar.setStatus(status, FaceTopBar.Tone.OFF, status)
    }

    private fun showLoading() {
        loadGeneration++
        committed = false
        finished = false
        painted = false
        pendingPaintGeneration = null
        revealed = false
        placeholder.animate().cancel()
        placeholder.alpha = 1f
        placeholder.visibility = View.VISIBLE
        setPageInteractive(false)
        panel.visibility = View.GONE
        showPlaceholderBar(getString(R.string.face_connecting))
    }

    private fun revealPage() {
        if (screen != PAGE || !committed || !finished || !painted || revealed) return
        revealed = true
        val generation = loadGeneration
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            placeholder.visibility = View.GONE
            setPageInteractive(true)
            return
        }
        placeholder.animate().alpha(0f).setDuration(200).withEndAction {
            if (generation == loadGeneration && screen == PAGE) {
                placeholder.visibility = View.GONE
                setPageInteractive(true)
            }
        }.start()
    }

    private fun setPageInteractive(interactive: Boolean) {
        webView?.apply {
            if (!interactive && hasFocus()) {
                activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
            }
            isEnabled = interactive
            isFocusable = interactive
            isFocusableInTouchMode = interactive
            descendantFocusability = if (interactive) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = if (interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (!interactive) clearFocus()
        }
    }

    private fun showNativePanel(error: Boolean) {
        loadGeneration++
        pendingPaintGeneration = null
        placeholder.animate().cancel()
        placeholder.alpha = 1f
        placeholder.visibility = View.VISIBLE
        setPageInteractive(false)
        panel.visibility = View.VISIBLE
        panel.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = if (error) dp(270) else 0 }
        showPlaceholderBar(getString(if (error) R.string.face_pill_unreachable else R.string.face_connecting))
    }

    private fun loadPage(url: String) {
        showPage()
        pageUrl = url
        try {
            ensureWebView().loadUrl(url)
        } catch (_: Exception) {
            showError(getString(R.string.console_open_error))
        }
    }

    private fun showError(description: String) {
        if (screen != PAGE) return
        screen = ERROR
        currentMainFrameUrl = ""
        updateForegroundSession()
        historyChanged()
        errorDescription = description
        webView?.stopLoading()
        webView?.removeCallbacks(statusRefresh)
        showNativePanel(error = true)
        panelBody.removeAllViews()
        label(getString(R.string.console_load_error, description.ifBlank { getString(R.string.console_open_error) }))
        action(R.string.console_retry) {
            loadPage(pageUrl.takeIf { ConsoleUrl.sameOrigin(configuredUrl, it) } ?: configuredUrl)
        }
        action(R.string.console_change_address) { showAddressForm(configuredUrl) }
    }

    private fun showAddressForm(draft: String) {
        screen = FORM
        currentMainFrameUrl = ""
        updateForegroundSession()
        historyChanged()
        webView?.stopLoading()
        webView?.removeCallbacks(statusRefresh)
        showNativePanel(error = false)
        panelBody.removeAllViews()
        label(getString(if (configuredUrl.isEmpty()) R.string.console_not_set_up else R.string.console_change_address), 24f)
        label(getString(R.string.console_setup_help))
        label(getString(R.string.console_url), 14f)
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(draft)
            setHint(R.string.console_url_hint)
            contentDescription = getString(R.string.console_url)
            setTextColor(activity.getColor(R.color.text_primary))
            setHintTextColor(activity.getColor(R.color.off))
            background = activity.getDrawable(R.drawable.bg_field)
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
                ensureWebView()
                updateBridge()
                activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
                input.clearFocus()
                resetHistory = true
                addressChanged()
                ServerService.refreshConsoleNotify(activity)
                loadPage(normalized)
            }
        }
    }

    fun canGoBack(): Boolean = screen == PAGE && webView?.canGoBack() == true

    fun goBack() {
        if (!canGoBack()) return
        webView?.goBack()
        historyChanged()
        webView?.post { historyChanged() }
    }

    private fun updateBridge() {
        if (configuredUrl.isNotEmpty() && !bridgeInstalled) {
            webView?.addJavascriptInterface(PhoneBridge(), "TentaclePhone")
            bridgeInstalled = true
        } else if (configuredUrl.isEmpty() && bridgeInstalled) {
            webView?.removeJavascriptInterface("TentaclePhone")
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
            if (!active || !bridgeAllowed()) return false
            if (target !in listOf("phone", "alerts", "update")) return false
            activity.runOnUiThread {
                // Navigation may have changed while this bridge call was queued.
                if (active && bridgeAllowed()) openPhone(target)
            }
            return true
        }
    }

    private fun phoneStatus(): String {
        val tailnet = TailnetStatus.value
        val tunnel = TunnelStatus.value
        val paths = buildList {
            if (DeviceEnvironment.addresses(activity).any { it.priority == 0 }) add("lan")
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
            lang = if (activity.resources.configuration.locales[0].language == "zh") "zh" else "en",
            running = ServerStatus.value.running,
            paths = paths,
            alerts = PhoneNotifications.history(activity).snapshot().current.size,
            update = update,
            connectionError = settings.tailnetEnabled && tailnet.mode == TailnetStatus.Mode.ERROR ||
                settings.tunnelEnabled && tunnel.mode == TunnelStatus.Mode.ERROR,
        ).toJson()
    }

    private fun refreshPhoneStatus(force: Boolean = false) {
        if (!resumed || !bridgeAllowed()) return
        val status = phoneStatus()
        val changed = status != lastPhoneStatus
        lastPhoneStatus = status
        if ((force || changed) && bridgeAllowed()) {
            webView?.evaluateJavascript("window.dispatchEvent(new Event('tentaclephonechange'))", null)
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != FILE_REQUEST) return false
        val selected = try {
            if (resultCode == Activity.RESULT_OK) {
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
        return true
    }

    private fun completeFileChooser(result: Array<Uri>?) {
        val callback = fileCallback
        fileCallback = null
        callback?.onReceiveValue(result)
    }

    fun saveState(): Bundle = Bundle().also { outState ->
        webView?.let { outState.putBundle("web_state", Bundle().also(it::saveState)) }
        outState.putString("configured_url", configuredUrl)
        outState.putString("page_url", pageUrl)
        outState.putString("screen", screen)
        outState.putString("error_description", errorDescription)
        addressField?.let { outState.putString("address_draft", it.text.toString()) }
    }

    fun openSession(key: String) {
        ConsoleReplyNotifications.cancel(activity, key)
        syncAddress()
        val target = ConsoleUrl.sessionUrl(configuredUrl, key) ?: return
        if (screen == PAGE && finished && ConsoleBridgePolicy.allowed(configuredUrl, currentMainFrameUrl)) {
            if (currentMainFrameUrl == target) {
                updateForegroundSession()
                return
            }
            pageUrl = target
            currentMainFrameUrl = target
            updateForegroundSession()
            // Same-document hash change triggers the console's hashchange handler without reloading.
            webView?.loadUrl(target)
        } else {
            loadPage(target)
        }
    }

    private fun updateForegroundSession() {
        val viewing = ConsoleForegroundState.update(active && screen == PAGE, configuredUrl, currentMainFrameUrl)
        if (viewing != null) ConsoleReplyNotifications.cancel(activity, viewing)
    }

    private fun syncCookieWithService(force: Boolean = false) {
        val url = configuredUrl
        if (url.isEmpty()) return
        val cookies = CookieManager.getInstance()
        cookies.flush()
        val tcs = ConsoleCookie.extractTcs(cookies.getCookie(url))
        if (force || tcs != lastSyncedTcs) {
            lastSyncedTcs = tcs
            ServerService.refreshConsoleNotify(activity)
        }
    }

    fun resume() {
        if (resumed) {
            syncAddress()
            updateForegroundSession()
            syncCookieWithService()
            return
        }
        resumed = true
        syncAddress()
        updateForegroundSession()
        syncCookieWithService()
        webView?.onResume()
        historyChanged()
        val changed = { activity.runOnUiThread { refreshPhoneStatus() }; Unit }
        subscriptions += ServerStatus.observe { changed() }
        subscriptions += TailnetStatus.observe { changed() }
        subscriptions += TunnelStatus.observe { changed() }
        subscriptions += AppUpdater.observe { changed() }
        refreshPhoneStatus()
        scheduleStatusRefresh()
    }

    fun pause() {
        resumed = false
        ConsoleForegroundState.clear()
        historyChanged()
        subscriptions.forEach(AutoCloseable::close)
        subscriptions.clear()
        webView?.removeCallbacks(statusRefresh)
        webView?.removeCallbacks(cookieSyncTask)
        CookieManager.getInstance().flush()
        syncCookieWithService()
        webView?.onPause()
    }

    fun destroy() {
        resumed = false
        ConsoleForegroundState.clear()
        subscriptions.forEach(AutoCloseable::close)
        subscriptions.clear()
        disposeWebView()
    }

    private fun disposeWebView() {
        loadGeneration++
        pendingPaintGeneration = null
        placeholder.animate().cancel()
        completeFileChooser(null)
        webView?.let {
            it.removeCallbacks(statusRefresh)
            it.removeCallbacks(cookieSyncTask)
            view.removeView(it)
            it.stopLoading()
            it.destroy()
        }
        webView = null
        bridgeInstalled = false
        currentMainFrameUrl = ""
        ConsoleForegroundState.clear()
    }

    fun syncAddress() {
        val savedUrl = settings.consoleUrl
        if (savedUrl == configuredUrl) return
        currentMainFrameUrl = ""
        configuredUrl = savedUrl
        resetHistory = true
        if (savedUrl.isEmpty()) {
            disposeWebView()
            showAddressForm("")
        } else {
            ensureWebView()
            updateBridge()
            loadPage(savedUrl)
        }
    }

    fun configurationChanged() {
        view.setBackgroundColor(consoleBackground())
        webView?.setBackgroundColor(consoleBackground())
        placeholder.setBackgroundColor(consoleBackground())
        panel.setBackgroundColor(consoleBackground())
    }

    private fun label(value: String, size: Float = 16f) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(activity.getColor(R.color.text_primary))
        setPadding(0, dp(6), 0, dp(10))
        panelBody.addView(this)
    }

    private fun action(title: Int, onClick: () -> Unit) = Button(activity).apply {
        setText(title)
        isAllCaps = false
        minHeight = dp(48)
        background = activity.getDrawable(R.drawable.bg_button_outline)
        setTextColor(activity.getColor(R.color.accent))
        setOnClickListener { onClick() }
        panelBody.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        const val FILE_REQUEST = 5_401
        private const val STATUS_REFRESH_MS = 5_000L
        private const val LOGIN_COOKIE_SYNC_DELAY_MS = 800L
        private const val LOGIN_COOKIE_SYNC_RETRY_MS = 2_500L
        private const val EDGE_BAND_DP = 200
        private const val PAGE = "page"
        private const val FORM = "form"
        private const val ERROR = "error"
    }
}
