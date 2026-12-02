package dev.tentacle.console

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.tentacle.R

/**
 * The 60dp bar shared by the native phone face and the native console placeholder; the
 * web console draws the same skeleton. Three columns `1fr | 92dp | 1fr`:
 * a status pill on the left (what is running on this face, tap for its overview),
 * the empty centre column under the flip ball, then the face's name right next to
 * the ball and its actions at the far right.
 */
internal class FaceTopBar(context: Context, private val computer: Boolean = false) : FrameLayout(context) {
    enum class Tone { GOOD, WARN, BAD, OFF }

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
    private val soft = when {
        computer && dark -> context.getColor(R.color.warn_container)
        computer -> COMPUTER_SOFT
        dark -> context.getColor(R.color.accent_container)
        else -> PHONE_SOFT
    }
    private val pill = LinearLayout(context)
    private val pillDot = View(context)
    private val pillText = TextView(context)
    private val name = TextView(context)
    private val action: IconAction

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

        // Left column: the status pill, start-aligned and never wider than its column.
        val left = FrameLayout(context)
        row.addView(left, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        pill.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(14), 0)
            minimumHeight = dp(36)
            background = RippleDrawable(ColorStateList.valueOf(0x22000000), stadium(soft), stadium(soft))
            isClickable = true
            isFocusable = true
        }
        left.addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36), Gravity.START or Gravity.CENTER_VERTICAL))
        if (computer) {
            pill.addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_face_menu)
                drawable.mutate().setTint(accent)
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(7) })
        }
        // The computer pill leads with the session-list icon instead, like the web console's.
        pillDot.background = circle(context.getColor(R.color.off))
        pillDot.visibility = if (computer) View.GONE else View.VISIBLE
        pill.addView(pillDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) })
        pillText.apply {
            setTextColor(primary)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        pill.addView(pillText, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        // Centre column: left empty for the flip ball and the hole beneath it.
        row.addView(View(context), LinearLayout.LayoutParams(dp(92), LayoutParams.MATCH_PARENT))

        // Right column: the name right next to the ball, then the actions at the end.
        name.apply {
            setTextColor(primary)
            textSize = 15f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        // Its own weighted column, so the centre slot stays exactly centred whatever the actions take.
        val right = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(right, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        right.addView(name, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        action = IconAction(context, if (computer) R.drawable.ic_face_more else R.drawable.ic_face_alert, accent)
        right.addView(action, LinearLayout.LayoutParams(dp(36), dp(36)))
        if (computer) {
            action.isEnabled = false
            action.alpha = .38f
            pill.isEnabled = false
        }
    }

    /**
     * The face's name, shown immediately right of the ball. When [value] does not fit its
     * column even at a slightly smaller size, [fallback] (a short generic name) is shown
     * instead; TalkBack always reads [description].
     */
    fun setName(value: String, description: String = value, fallback: String? = null) {
        name.contentDescription = description
        nameChoice = listOfNotNull(value, fallback).distinct()
        name.textSize = 15f
        name.text = value
        name.requestLayout()
    }

    private var nameChoice: List<String> = emptyList()

    /** Pick the first name that fits: full size, then 13sp, then the fallback. */
    private fun fitName() {
        val width = name.width - name.paddingLeft - name.paddingRight
        if (width <= 0 || nameChoice.isEmpty()) return
        val paint = android.text.TextPaint(name.paint)
        val density = resources.displayMetrics.scaledDensity
        for (candidate in nameChoice) {
            for (size in floatArrayOf(15f, 13f)) {
                paint.textSize = size * density
                if (paint.measureText(candidate) <= width) {
                    if (name.text.toString() != candidate || name.textSize != size * density) {
                        name.textSize = size
                        name.text = candidate
                    }
                    return
                }
            }
        }
        val last = nameChoice.last()
        if (name.text.toString() != last) { name.textSize = 13f; name.text = last }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed || name.layout?.getEllipsisCount(0)?.let { it > 0 } == true) post { fitName() }
    }

    /** The status pill. [onClick] opens this face's overview; null makes it inert. */
    fun setStatus(text: String, tone: Tone, description: String, onClick: (() -> Unit)? = null) {
        pillText.text = text
        pillDot.background = circle(context.getColor(when (tone) {
            Tone.GOOD -> R.color.good
            Tone.WARN -> R.color.warn
            Tone.BAD -> R.color.bad
            Tone.OFF -> R.color.off
        }))
        pill.contentDescription = description
        if (onClick != null && !computer) pill.setOnClickListener { onClick() }
    }

    fun setAlerts(description: String, unviewed: Boolean, onClick: () -> Unit) {
        action.contentDescription = description
        action.dot.visibility = if (unviewed) View.VISIBLE else View.GONE
        if (!computer) action.setOnClickListener { onClick() }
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
                drawable.mutate().setTint(tint)
            }, LayoutParams(dp(19), dp(19), Gravity.CENTER))
            addView(dot, LayoutParams(dp(7), dp(7), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(3)
                marginEnd = dp(3)
            })
        }
    }

    private fun stadium(fill: Int) = rounded(fill, 18)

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
        const val COMPUTER_INK = 0xFF9A5600.toInt()
        const val COMPUTER_SOFT = 0xFFFDF0D9.toInt()
        const val COMPUTER_TEXT = 0xFF241A0C.toInt()
    }
}
