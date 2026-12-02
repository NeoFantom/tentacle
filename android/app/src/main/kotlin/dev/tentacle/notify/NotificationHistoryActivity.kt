package dev.tentacle.notify

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.tentacle.AppLanguage
import dev.tentacle.R
import dev.tentacle.core.NotifyHistory
import dev.tentacle.core.NotifyHistoryEntry
import dev.tentacle.core.NotifyHistoryView
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/**
 * The alert inbox: alerts the computer sent, newest first. New ones (unviewed, plus the
 * tapped notification) come first, older ones are grouped by day. A reading surface only:
 * viewing never acknowledges alerts or controls alarm resources.
 */
class NotificationHistoryActivity : Activity() {
    private val currentIds = linkedSetOf<String>()
    private val expandedIds = mutableSetOf<String>()
    private var lastView: NotifyHistoryView? = null
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private lateinit var subtitle: TextView
    private val refresh = object : Runnable {
        override fun run() {
            refreshHistory()
            scroll.postDelayed(this, 1000)
        }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentIds.addAll(savedInstanceState?.getStringArrayList("current_ids").orEmpty())
        expandedIds.addAll(savedInstanceState?.getStringArrayList("expanded_ids").orEmpty())
        intent.getStringExtra(PhoneNotifications.EXTRA_ID)?.let(currentIds::add)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.BLACK

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg))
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
        root.addView(appBar(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)))
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        scroll = ScrollView(this).apply {
            id = View.generateViewId()
            isFillViewport = true
            addView(body)
        }
        // Wide screens: one centred column, like the phone face.
        scroll.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) scroll.post {
                val side = maxOf(dp(16), (scroll.width - dp(640)) / 2)
                if (body.paddingLeft != side) body.setPadding(side, body.paddingTop, side, body.paddingBottom)
            }
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        refreshHistory()
        val position = savedInstanceState?.getInt("scroll_y") ?: 0
        scroll.post { scroll.scrollTo(0, position) }
    }

    /** Same 60dp height, card colour and divider as the phone face's bar. */
    private fun appBar(): View = FrameLayout(this).apply {
        setBackgroundColor(getColor(R.color.card))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(16), 0)
        }
        addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        row.addView(ImageButton(context).apply {
            setImageResource(R.drawable.ic_back)
            drawable.mutate().setTint(getColor(R.color.text_primary))
            background = getDrawable(R.drawable.bg_row)
            contentDescription = getString(R.string.nav_back)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        row.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
        titles.addView(TextView(context).apply {
            text = getString(R.string.notify_inbox)
            textSize = 19f
            setTextColor(getColor(R.color.text_primary))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
        subtitle = TextView(context).apply {
            textSize = 12.5f
            setTextColor(getColor(R.color.text_secondary))
            includeFontPadding = false
            setPadding(0, dp(3), 0, 0)
        }
        titles.addView(subtitle)
        addView(View(context).apply { setBackgroundColor(getColor(R.color.outline)) },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A new tap starts a new batch: unviewed alerts plus the tapped one, not the previous visit's.
        currentIds.clear()
        intent.getStringExtra(PhoneNotifications.EXTRA_ID)?.let(currentIds::add)
        lastView = null
        refreshHistory()
        scroll.post { scroll.smoothScrollTo(0, 0) }
    }

    override fun onResume() {
        super.onResume()
        scroll.post(refresh)
    }

    override fun onPause() {
        scroll.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("current_ids", ArrayList(currentIds))
        outState.putStringArrayList("expanded_ids", ArrayList(expandedIds))
        outState.putInt("scroll_y", scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    private fun refreshHistory() {
        val history = PhoneNotifications.history(this)
        val view = try {
            history.open(currentIds)
        } catch (_: Exception) {
            if (lastView == null) Toast.makeText(this, R.string.notify_history_save_failed, Toast.LENGTH_LONG).show()
            history.snapshot(currentIds)
        }
        currentIds.clear()
        currentIds.addAll(view.current.map { it.id })
        if (view == lastView) return
        lastView = view
        render(view)
    }

    private fun render(view: NotifyHistoryView) {
        val position = scroll.scrollY
        body.removeAllViews()
        val total = view.current.size + view.history.size
        subtitle.text = if (view.current.isNotEmpty()) getString(R.string.notify_inbox_subtitle_new, view.current.size, total)
            else getString(R.string.notify_inbox_subtitle, total)
        if (total == 0) {
            emptyState()
        } else {
            if (view.current.isNotEmpty()) {
                section(getString(R.string.notify_new_section))
                view.current.forEach { entry(it, fresh = true) }
            }
            var day: String? = null
            view.history.forEach {
                val label = dayLabel(it.receivedMs)
                if (label != day) { section(label); day = label }
                entry(it, fresh = false)
            }
        }
        text(body, getString(R.string.notify_history_help, NotifyHistory.MAX_ENTRIES), 12.5f, secondary = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(16), dp(8), 0)
        }
        scroll.post { scroll.scrollTo(0, position) }
    }

    private fun emptyState() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(72), dp(24), dp(24))
        }
        body.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val circle = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(getColor(R.color.accent_container)) }
        }
        box.addView(circle, LinearLayout.LayoutParams(dp(64), dp(64)))
        circle.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_face_alert)
            drawable.mutate().setTint(getColor(R.color.on_accent_container))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        text(box, getString(R.string.notify_empty_title), 18f, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(4))
        }
        text(box, getString(R.string.notify_empty_text), 14f, secondary = true).gravity = Gravity.CENTER
    }

    private fun section(label: String) {
        text(body, label, 14f, bold = true, secondary = true).apply {
            setPadding(dp(4), dp(14), dp(4), dp(6))
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
    }

    private fun entry(entry: NotifyHistoryEntry, fresh: Boolean) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(getColor(R.color.card))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), getColor(if (fresh) R.color.accent else R.color.outline))
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            foreground = getDrawable(R.drawable.bg_row)
        }
        body.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        card.addView(top)
        val (levelName, fill, ink) = when (entry.level) {
            "forced" -> Triple(R.string.level_forced, R.color.bad_container, R.color.on_bad_container)
            "urgent" -> Triple(R.string.level_ring, R.color.warn_container, R.color.on_warn_container)
            else -> Triple(R.string.level_normal, R.color.neutral_container, R.color.text_secondary)
        }
        top.addView(TextView(this).apply {
            text = getString(levelName)
            textSize = 12f
            setTextColor(getColor(ink))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply { setColor(getColor(fill)); cornerRadius = dp(10).toFloat() }
        })
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        text(top, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.receivedMs)), 12.5f, secondary = true)
        if (entry.title.isNotBlank()) text(card, entry.title, 16f, bold = true).setPadding(0, dp(8), 0, 0)
        val textView = text(card, entry.text, 14.5f).apply { setPadding(0, dp(4), 0, 0) }
        fun show() {
            val open = entry.id in expandedIds
            textView.maxLines = if (open) Int.MAX_VALUE else 3
            textView.ellipsize = if (open) null else TextUtils.TruncateAt.END
            textView.setTextIsSelectable(open)
            card.contentDescription = null
            card.stateDescriptionCompat(getString(if (open) R.string.notify_collapse_hint else R.string.notify_expand_hint))
        }
        card.setOnClickListener {
            if (!expandedIds.remove(entry.id)) expandedIds += entry.id
            show()
        }
        show()
    }

    private fun View.stateDescriptionCompat(value: String) {
        if (Build.VERSION.SDK_INT >= 30) stateDescription = value
    }

    private fun dayLabel(ms: Long): String {
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = ms }
        fun sameDay(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        if (sameDay(now, then)) return getString(R.string.notify_day_today)
        if (sameDay(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }, then)) {
            return getString(R.string.notify_day_yesterday)
        }
        val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or
            (if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR)) DateUtils.FORMAT_NO_YEAR else DateUtils.FORMAT_SHOW_YEAR)
        return DateUtils.formatDateTime(this, ms, flags)
    }

    private fun text(parent: LinearLayout, value: String, size: Float, bold: Boolean = false, secondary: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(getColor(if (secondary) R.color.text_secondary else R.color.text_primary))
            setLineSpacing(0f, 1.15f)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            parent.addView(this, LinearLayout.LayoutParams(
                if (parent.orientation == LinearLayout.HORIZONTAL) ViewGroup.LayoutParams.WRAP_CONTENT
                else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
