package dev.tentacle

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** "About this app": what Tentacle and Amoeba are, the two directions, the links, and the version. */
class AboutActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        val scroll = ScrollView(this).apply {
            id = View.generateViewId()
            setBackgroundColor(getColor(R.color.bg))
            addView(body)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        setContentView(scroll)

        label(body, getString(R.string.about_title), 24f, bold = true)
        label(body, getString(R.string.about_intro), 16f)

        val directions = card(body)
        label(directions, getString(R.string.about_two_ways), 17f, bold = true, accent = true)
        label(directions, getString(R.string.about_way_console), 15f)
        label(directions, getString(R.string.about_way_cli), 15f)

        val links = card(body)
        label(links, getString(R.string.about_links_title), 17f, bold = true, accent = true)
        label(links, getString(R.string.about_links_to_phone), 15f)
        label(links, getString(R.string.about_links_choice), 15f)
        label(links, getString(R.string.about_links_to_computer), 15f)
        label(links, getString(R.string.about_links_promise), 14f, secondary = true)

        val features = card(body)
        label(features, getString(R.string.about_features_title), 17f, bold = true, accent = true)
        for (id in FEATURES) label(features, "• " + getString(id), 15f)

        val info = card(body)
        label(info, getString(R.string.about_version, BuildConfig.VERSION_NAME), 15f, bold = true)
        val repo = getString(R.string.update_repo).trim()
        if (repo.isNotEmpty()) {
            val url = "https://github.com/$repo"
            label(info, getString(R.string.about_source, url), 14f, secondary = true)
            Button(this).apply {
                text = getString(R.string.about_open_source)
                isAllCaps = false
                background = getDrawable(R.drawable.bg_button_outline)
                setTextColor(getColor(R.color.accent))
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: Exception) {
                        Toast.makeText(this@AboutActivity, R.string.console_browser_unavailable, Toast.LENGTH_LONG).show()
                    }
                }
                info.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
                    .apply { topMargin = dp(8) })
            }
        }
        label(info, getString(R.string.about_own_config), 14f, secondary = true)
    }

    private fun card(parent: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = getDrawable(R.drawable.bg_card)
        setPadding(dp(16), dp(12), dp(16), dp(14))
        parent.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
    }

    private fun label(parent: LinearLayout, value: String, size: Float, bold: Boolean = false,
                      secondary: Boolean = false, accent: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setLineSpacing(0f, 1.15f)
            setTextColor(getColor(when {
                accent -> R.color.accent
                secondary -> R.color.text_secondary
                else -> R.color.text_primary
            }))
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(5), 0, dp(5))
            parent.addView(this)
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        val FEATURES = intArrayOf(
            R.string.about_f_console,
            R.string.about_f_files,
            R.string.about_f_calls,
            R.string.about_f_codes,
            R.string.about_f_notifications,
            R.string.about_f_sms,
            R.string.about_f_alerts,
            R.string.about_f_requests,
            R.string.about_f_updates,
        )
    }
}
