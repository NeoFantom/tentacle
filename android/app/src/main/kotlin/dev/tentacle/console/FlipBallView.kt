package dev.tentacle.console

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import dev.tentacle.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** The always-front-facing flip control. Its parent applies the projected position and scale. */
internal class FlipBallView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val radius = dp(22f)
    private val iconRadius = dp(16f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hemisphere = Path()
    private val computer: Drawable = context.getDrawable(R.drawable.ic_flip_computer)!!.mutate()
    private val phone: Drawable = context.getDrawable(R.drawable.ic_flip_phone_ghost)!!.mutate()
    private val aiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COMPUTER_INK
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        textSize = dp(9.5f)
    }
    private var angleRadians = 0.0
    private var pop = 0.0

    init {
        isClickable = true
        isFocusable = true
        minimumWidth = dp(92f).toInt()
        minimumHeight = dp(60f).toInt()
    }

    fun render(angleDegrees: Double, pop: Double) {
        angleRadians = angleDegrees * PI / 180.0
        this.pop = pop
        invalidate()
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(suggestedMinimumHeight, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        paint.alpha = 255
        // A soft radial shadow avoids a software layer while matching the 0 2 8px prototype shadow.
        paint.shader = RadialGradient(
            cx, cy + dp(2f), radius + dp(8f),
            intArrayOf(0x38000000, 0x18000000, Color.TRANSPARENT),
            floatArrayOf(0f, .72f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy + dp(2f), radius + dp(8f), paint)
        paint.shader = null

        val save = canvas.save()
        canvas.clipPath(Path().apply { addCircle(cx, cy, radius, Path.Direction.CW) })
        paint.color = PHONE_BLUE
        canvas.drawCircle(cx, cy, radius, paint)
        drawAmberHemisphere(canvas, cx, cy)
        drawIcon(canvas, computer, angleRadians, cx, cy, drawAi = true)
        drawIcon(canvas, phone, angleRadians + PI, cx, cy, drawAi = false)

        // CSS radial-gradient(circle) uses farthest-corner sizing before the
        // circular clip; preserve that radius rather than darkening the edge too much.
        paint.shader = RadialGradient(
            cx - radius * .32f, cy - radius * .44f, radius * .84f * sqrt(.66f * .66f + .72f * .72f),
            intArrayOf(0x8CFFFFFF.toInt(), Color.TRANSPARENT), null, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = RadialGradient(
            cx, cy, radius * sqrt(2f),
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, 0x47000000),
            floatArrayOf(0f, .58f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null

        val darken = (.18 * pop.coerceIn(0.0, 1.0) * 255.0).toInt()
        if (darken > 0) {
            paint.color = Color.argb(darken, 0, 0, 0)
            canvas.drawCircle(cx, cy, radius, paint)
        }
        canvas.restoreToCount(save)
    }

    private fun drawAmberHemisphere(canvas: Canvas, cx: Float, cy: Float) {
        val sine = sin(angleRadians)
        val cosine = cos(angleRadians)
        val boundaryX = (if (sine < 0.0) 1.0 else -1.0) * radius * cosine
        val projectedRadius = max(dp(.001f), abs(boundaryX).toFloat())
        hemisphere.reset()
        hemisphere.moveTo(cx, cy - radius)
        val sphere = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        hemisphere.arcTo(sphere, -90f, if (sine < 0.0) -180f else 180f, false)
        val meridian = RectF(cx - projectedRadius, cy - radius, cx + projectedRadius, cy + radius)
        hemisphere.arcTo(meridian, 90f, if (boundaryX > 0.0) -180f else 180f, false)
        hemisphere.close()
        paint.color = COMPUTER_AMBER
        canvas.drawPath(hemisphere, paint)
    }

    private fun drawIcon(
        canvas: Canvas,
        drawable: Drawable,
        longitude: Double,
        cx: Float,
        cy: Float,
        drawAi: Boolean,
    ) {
        val facing = cos(longitude)
        val alpha = (facing * 3.0).coerceIn(0.0, 1.0)
        if (alpha <= 0.0) return
        val translateX = radius * .92f * sin(longitude).toFloat()
        val scaleX = max(.001, facing).toFloat()
        val save = canvas.save()
        canvas.translate(cx + translateX, cy)
        canvas.scale(scaleX, 1f)
        drawable.bounds = android.graphics.Rect(
            -iconRadius.toInt(), -iconRadius.toInt(), iconRadius.toInt(), iconRadius.toInt(),
        )
        drawable.alpha = (alpha * 255.0).toInt()
        drawable.draw(canvas)
        if (drawAi) {
            aiPaint.alpha = (alpha * 255.0).toInt()
            canvas.drawText("AI", 0f, dp(1.6f), aiPaint)
        }
        canvas.restoreToCount(save)
    }

    private fun dp(value: Float): Float = value * density

    private companion object {
        const val PHONE_BLUE = 0xFF1A62D6.toInt()
        const val COMPUTER_AMBER = 0xFFF4A62A.toInt()
        const val COMPUTER_INK = 0xFF3A2300.toInt()
    }
}
