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
import dev.tentacle.AppLanguage
import dev.tentacle.R
import dev.tentacle.Settings
import dev.tentacle.core.ConsoleUrl

/** An owner's web console, with authentication and content owned by the web page. */
class ConsoleActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var panel: ScrollView
    private lateinit var panelBody: LinearLayout
    private var addressField: EditText? = null
    private var configuredUrl = ""
    private var pageUrl = ""
    private var screen = PAGE
    private var errorDescription = ""
    private var resetHistory = false
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        configuredUrl = settings.consoleUrl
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
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { goBack() }
        }

        val sameAddress = savedInstanceState?.getString("configured_url") == configuredUrl
        val restored = if (sameAddress && configuredUrl.isNotEmpty()) {
            savedInstanceState?.getBundle("web_state")?.let(webView::restoreState) != null
        } else false
        pageUrl = if (sameAddress) savedInstanceState?.getString("page_url") ?: configuredUrl else configuredUrl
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
                if (ConsoleUrl.sameOrigin(configuredUrl, url)) pageUrl = url
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (resetHistory && screen == PAGE) {
                    view.clearHistory()
                    resetHistory = false
                }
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
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
                input.clearFocus()
                resetHistory = true
                loadPage(normalized)
            }
        }
    }

    @Deprecated("Framework fallback for Android 12 and earlier")
    override fun onBackPressed() = goBack()

    private fun goBack() {
        if (webView.canGoBack()) {
            showPage()
            webView.goBack()
        } else finish()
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
        webView.onResume()
    }

    override fun onPause() {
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

    private companion object {
        const val FILE_REQUEST = 1
        const val PAGE = "page"
        const val FORM = "form"
        const val ERROR = "error"
    }
}
