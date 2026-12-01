package dev.tentacle.console

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Native, dependency-free version of the approved computer-face skeleton. */
internal class ConsoleSkeleton(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val card = if (dark) Color.rgb(38, 34, 28) else Color.WHITE
        val soft = if (dark) Color.rgb(62, 44, 20) else Color.rgb(253, 240, 217)
        val line = if (dark) Color.rgb(72, 63, 49) else Color.rgb(239, 230, 214)
        val amberLine = if (dark) Color.rgb(98, 69, 28) else Color.rgb(243, 220, 178)
        fun rounded(x: Float, y: Float, w: Float, h: Float, r: Float, color: Int) {
            bounds.set(x, y, x + w, y + h)
            paint.color = color
            canvas.drawRoundRect(bounds, r, r, paint)
        }
        val inner = width - 32 * d
        var y = 16 * d
        fun bubble(me: Boolean, lengths: FloatArray, fixedWidth: Float? = null) {
            val w = fixedWidth ?: inner * .78f
            val x = if (me) width - 16 * d - w else 16 * d
            val h = (8 + lengths.size * 19) * d
            rounded(x, y, w, h, 16 * d, if (me) soft else card)
            lengths.forEachIndexed { index, fraction ->
                rounded(x + 14 * d, y + (14 + index * 19) * d,
                    (w - 28 * d) * fraction, 9 * d, 5 * d, if (me) amberLine else line)
            }
            y += h + 12 * d
        }
        bubble(true, floatArrayOf(1f, 2f / 3), 178 * d)
        bubble(false, floatArrayOf(.85f, .70f, .90f, .40f))
        bubble(true, floatArrayOf(1f), 148 * d)
        bubble(false, floatArrayOf(.75f, .88f, .55f))
        val composerY = height - 60 * d
        if (composerY > y) {
            rounded(12 * d, composerY, width - 24 * d, 46 * d, 23 * d, card)
            paint.color = Color.rgb(244, 166, 42)
            canvas.drawCircle(width - 35 * d, composerY + 23 * d, 18 * d, paint)
        }
    }
}
