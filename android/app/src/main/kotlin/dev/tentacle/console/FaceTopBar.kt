package dev.tentacle.console

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.tentacle.R

/** The 60dp identity bar shared by the native phone face and native console placeholder. */
internal class FaceTopBar(context: Context, private val computer: Boolean = false) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    private val accent = when {
        computer && dark -> context.getColor(R.color.warn)
        computer -> COMPUTER_INK
        dark -> context.getColor(R.color.accent)
        else -> PHONE_BLUE
    }
    private val primary = when {
        computer && !dark -> COMPUTER_TEXT
        !computer && !dark -> PHONE_TEXT
        else -> context.getColor(R.color.text_primary)
    }
    private val secondary = when {
        computer && !dark -> COMPUTER_MUTED
        !computer && !dark -> PHONE_MUTED
        else -> context.getColor(R.color.text_secondary)
    }
    private val name = TextView(context)
    private val status = TextView(context)
    private val statusDot = View(context)
    private val firstAction: IconAction
    private val secondAction: IconAction

    init {
        setBackgroundColor(context.getColor(R.color.card))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, dp(60)))
        addView(View(context).apply {
            setBackgroundColor(if (dark) context.getColor(R.color.outline) else 0x0F000000)
        }, LayoutParams(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM))

        val identity = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(identity, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        val badge = FrameLayout(context).apply {
            background = rounded(
                when {
                    computer && dark -> context.getColor(R.color.warn_container)
                    computer -> COMPUTER_SOFT
                    dark -> context.getColor(R.color.accent_container)
                    else -> PHONE_SOFT
                },
                10,
            )
        }
        identity.addView(badge, LinearLayout.LayoutParams(dp(34), dp(34)))
        badge.addView(ImageView(context).apply {
            setImageResource(if (computer) R.drawable.ic_face_computer else R.drawable.ic_face_phone)
            drawable.setTint(accent)
        }, LayoutParams(dp(22), dp(22), Gravity.CENTER))

        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        identity.addView(labels, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(9)
        })
        name.apply {
            setTextColor(primary)
            textSize = 15f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        labels.addView(name, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val statusLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labels.addView(statusLine, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        statusDot.background = circle(context.getColor(R.color.off))
        statusLine.addView(statusDot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(5) })
        status.apply {
            setTextColor(secondary)
            textSize = 11.5f
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusLine.addView(status, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        row.addView(View(context), LinearLayout.LayoutParams(dp(92), LayoutParams.MATCH_PARENT))
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        row.addView(actions, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        firstAction = IconAction(
            context,
            if (computer) R.drawable.ic_face_menu else R.drawable.ic_face_bell,
            accent,
        )
        secondAction = IconAction(
            context,
            if (computer) R.drawable.ic_face_more else R.drawable.ic_face_gear,
            accent,
        )
        actions.addView(firstAction, LinearLayout.LayoutParams(dp(36), dp(36)))
        actions.addView(secondAction, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(8) })
        if (computer) {
            firstAction.isEnabled = false
            secondAction.isEnabled = false
            firstAction.alpha = .38f
            secondAction.alpha = .38f
        }
    }

    fun setIdentity(name: String, status: String, running: Boolean) {
        this.name.text = name
        this.status.text = status
        statusDot.background = circle(if (running) context.getColor(R.color.good) else context.getColor(R.color.off))
    }

    fun setAlerts(description: String, unviewed: Boolean, onClick: () -> Unit) {
        firstAction.contentDescription = description
        firstAction.dot.visibility = if (unviewed) View.VISIBLE else View.GONE
        if (!computer) firstAction.setOnClickListener { onClick() }
    }

    fun setSettings(description: String, onClick: () -> Unit) {
        secondAction.contentDescription = description
        if (!computer) secondAction.setOnClickListener { onClick() }
    }

    private inner class IconAction(context: Context, icon: Int, tint: Int) : FrameLayout(context) {
        val dot = View(context).apply {
            background = circle(tint)
            visibility = View.GONE
        }

        init {
            isClickable = true
            isFocusable = true
            background = rounded(
                context.getColor(R.color.card),
                18,
                if (dark) context.getColor(R.color.outline) else 0x14000000,
            )
            addView(ImageView(context).apply {
                setImageResource(icon)
                drawable.setTint(tint)
            }, LayoutParams(dp(19), dp(19), Gravity.CENTER))
            addView(dot, LayoutParams(dp(6), dp(6), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(3)
                marginEnd = dp(3)
            })
        }
    }

    private fun rounded(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(1, it) }
    }

    private fun circle(fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        const val PHONE_BLUE = 0xFF1A62D6.toInt()
        const val PHONE_SOFT = 0xFFE3ECFB.toInt()
        const val PHONE_TEXT = 0xFF16202E.toInt()
        const val PHONE_MUTED = 0xFF5F6B7C.toInt()
        const val COMPUTER_INK = 0xFF9A5600.toInt()
        const val COMPUTER_SOFT = 0xFFFDF0D9.toInt()
        const val COMPUTER_TEXT = 0xFF241A0C.toInt()
        const val COMPUTER_MUTED = 0xFF7A6A52.toInt()
    }
}
