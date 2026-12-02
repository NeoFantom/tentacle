package dev.tentacle

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Material-style bottom navigation for the phone face: icon in a pill indicator, label below. */
@SuppressLint("ViewConstructor")
internal class PhoneBottomBar(context: Context, private val onSelect: (PhoneTab) -> Unit) : LinearLayout(context) {
    private inner class Item(val tab: PhoneTab, icon: Int, val label: Int) {
        val view = LinearLayout(context)
        val indicator = FrameLayout(context)
        val image = ImageView(context)
        val text = TextView(context)
        val dot = View(context)

        init {
            view.apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                background = context.getDrawable(R.drawable.bg_row)
                contentDescription = context.getString(label)
                setOnClickListener { onSelect(tab) }
            }
            indicator.addView(image.apply { setImageResource(icon); drawable.mutate() },
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(context.getColor(R.color.warn))
            }
            dot.visibility = GONE
            indicator.addView(dot, FrameLayout.LayoutParams(dp(8), dp(8), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(3)
                marginEnd = dp(12)
            })
            view.addView(indicator, LayoutParams(dp(56), dp(30)))
            text.apply {
                setText(label)
                textSize = 12f
                includeFontPadding = false
                maxLines = 1
                gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            view.addView(text, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }

        fun render(selected: Boolean) {
            view.isSelected = selected
            indicator.background = if (selected) GradientDrawable().apply {
                setColor(context.getColor(R.color.accent_container))
                cornerRadius = dp(15).toFloat()
            } else null
            image.drawable.setTint(context.getColor(if (selected) R.color.on_accent_container else R.color.text_secondary))
            text.setTextColor(context.getColor(if (selected) R.color.text_primary else R.color.text_secondary))
            text.typeface = Typeface.create(if (selected) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        }
    }

    private val items = listOf(
        Item(PhoneTab.HOME, R.drawable.ic_nav_home, R.string.tab_home),
        Item(PhoneTab.CONNECT, R.drawable.ic_nav_connect, R.string.tab_connect),
        Item(PhoneTab.REQUESTS, R.drawable.ic_nav_improve, R.string.tab_requests),
        Item(PhoneTab.SETTINGS, R.drawable.ic_nav_settings, R.string.settings),
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.card))
        addView(View(context).apply { setBackgroundColor(context.getColor(R.color.outline)) },
            LayoutParams(LayoutParams.MATCH_PARENT, 1))
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, dp(64)))
        items.forEach { row.addView(it.view, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)) }
        select(PhoneTab.HOME)
    }

    fun select(tab: PhoneTab) = items.forEach { it.render(it.tab == tab) }

    /** A small dot on a destination that has something to look at. */
    fun setDot(tab: PhoneTab, visible: Boolean, description: String = "") {
        val item = items.first { it.tab == tab }
        item.dot.visibility = if (visible) VISIBLE else GONE
        val label = context.getString(item.label)
        item.view.contentDescription = if (visible && description.isNotEmpty()) "$label, $description" else label
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
