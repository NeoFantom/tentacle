package dev.tentacle.console

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import dev.tentacle.BuildConfig
import dev.tentacle.R
import dev.tentacle.core.CardFlipState
import dev.tentacle.core.cardGeometry
import dev.tentacle.core.androidViewRotations
import dev.tentacle.core.androidCameraDistance
import kotlin.math.abs
import kotlin.math.cos

/** Live, attached faces under a separate, always front-facing flip button. */
@SuppressLint("ViewConstructor")
internal class FaceDeck(context: Context, private val changed: () -> Unit) : FrameLayout(context) {
    private class Face(context: Context, private val webContent: Boolean) : FrameLayout(context) {
        private val hole = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var shade = 0f
        var sheen = 0f
        var sheenPosition = 0f
        var active = false
            set(value) {
                field = value
                descendantFocusability = if (value) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
                importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (!value) clearFocus()
            }

        init { isClickable = true }

        override fun dispatchDraw(canvas: Canvas) {
            val density = resources.displayMetrics.density
            val radius = 22f * density
            val cy = 30f * density
            hole.rewind()
            hole.addCircle(width / 2f, cy, radius, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipOutPath(hole)
            super.dispatchDraw(canvas)
            if (shade > 0f) canvas.drawColor(Color.argb((shade * 255).toInt(), 0, 0, 0))
            if (sheen > 0f) {
                // CSS's 300%-wide, 105-degree band, shifted by the current turn.
                val span = width * 3f
                val centre = width * 1.5f - width * 2f * sheenPosition
                val gradientLength = span * .9659258f + height * .25881905f
                val dx = gradientLength * .9659258f
                val dy = gradientLength * .25881905f
                paint.shader = LinearGradient(centre - dx / 2, height / 2f - dy / 2,
                    centre + dx / 2, height / 2f + dy / 2,
                    intArrayOf(Color.TRANSPARENT, Color.argb((255 * .55f * sheen).toInt(), 255, 255, 255), Color.TRANSPARENT),
                    floatArrayOf(.3f, .5f, .7f), Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
                paint.shader = null
            }
            canvas.restoreToCount(save)
            if (webContent) {
                // WebView functors can ignore non-rectangular clips. An opaque disc is
                // also drawn after the functor, guaranteeing the same black aperture.
                paint.color = Color.BLACK
                canvas.drawCircle(width / 2f, cy, radius, paint)
            }
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean = active && super.dispatchTouchEvent(event)
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = active && super.dispatchGenericMotionEvent(event)
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = active && super.dispatchKeyEvent(event)
    }

    private val phone = Face(context, false)
    private val console = Face(context, true)
    private val card = FrameLayout(context)
    private val ball = FlipBallView(context)
    private val springs = CardFlipState()
    private val choreographer = Choreographer.getInstance()
    private var lastFrame = 0L
    private var callbackPosted = false
    private var onFlipComplete: (() -> Unit)? = null
    private var hardwareLayer = false
    var consoleOnTop = false
        private set
    var flipping = false
        private set
    val savedConsoleOnTop: Boolean get() = springs.targetConsole

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            callbackPosted = false
            val dt = if (lastFrame == 0L) 0.0 else (frameTimeNanos - lastFrame) / 1_000_000_000.0
            lastFrame = frameTimeNanos
            springs.advanceFrame(dt)
            render()
            if (springs.isAtRest()) finish() else scheduleFrame()
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        clipChildren = false
        clipToPadding = false
        isFocusableInTouchMode = true
        card.clipChildren = false
        card.clipToPadding = false
        card.addView(console, faceParams())
        card.addView(phone, faceParams())
        // At -180 degrees the back face is pre-reflected so its contents read normally.
        console.scaleX = -1f
        addView(card, faceParams())
        addView(ball, LayoutParams(dp(92), dp(60), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        ball.setOnClickListener { toggle() }
        activateFront()
    }

    fun setPhone(view: View) { phone.addView(view, faceParams()) }
    fun setConsole(view: View) { console.addView(view, faceParams()) }
    var prepareConsole: () -> Unit = {}
    /** Called with whether the on-screen keyboard currently takes the bottom of the window. */
    var imeChanged: (Boolean) -> Unit = {}

    fun toggle() {
        if (!springs.targetConsole) prepareConsole()
        showConsole(!springs.targetConsole)
    }

    /** Debug-only A/B switch; default avoids an unmeasured extra hardware layer. */
    fun debugHardwareLayer(enabled: Boolean) {
        if (BuildConfig.DEBUG) hardwareLayer = enabled
    }

    fun showConsole(show: Boolean, animate: Boolean = true, after: () -> Unit = {}) {
        if (show == springs.targetConsole && (flipping || show == consoleOnTop)) {
            if (flipping) onFlipComplete = after else after()
            return
        }
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        findFocus()?.clearFocus()
        requestFocus()
        onFlipComplete = after
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || !isLaidOut) {
            springs.snap(show)
            finish()
            return
        }
        springs.flip()
        if (!flipping) lastFrame = System.nanoTime()
        flipping = true
        activateFront()
        if (hardwareLayer) card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        changed()
        scheduleFrame()
    }

    private fun scheduleFrame() {
        if (callbackPosted) return
        callbackPosted = true
        choreographer.postFrameCallback(frame)
    }

    private fun finish() {
        flipping = false
        lastFrame = 0L
        card.setLayerType(View.LAYER_TYPE_NONE, null)
        render()
        activateFront()
        changed()
        val complete = onFlipComplete
        onFlipComplete = null
        complete?.invoke()
    }

    /** Finish at the intended face when the Activity stops or changes configuration. */
    fun stopFlip(complete: Boolean = false) {
        choreographer.removeFrameCallback(frame)
        callbackPosted = false
        val pending = onFlipComplete
        onFlipComplete = null
        springs.snap(springs.targetConsole)
        finish()
        if (complete) pending?.invoke()
    }

    private fun render() {
        if (card.width == 0 || card.height == 0) return
        val angle = springs.card.x
        val lift = springs.lift.x.coerceAtLeast(0.0)
        val density = resources.displayMetrics.density.toDouble()
        val geometry = cardGeometry(angle, lift, springs.direction,
            card.width.toDouble(), card.height.toDouble(), density, springs.pop.x)
        card.pivotX = card.width / 2f
        card.pivotY = card.height / 2f
        // Compensate View's depth-pixel units so Skia's effective camera is p physical px.
        card.cameraDistance = androidCameraDistance(geometry.perspective,
            resources.displayMetrics.densityDpi.toDouble()).toFloat()
        val rotations = androidViewRotations(angle, lift, springs.direction)
        card.rotationX = rotations.rotationX.toFloat()
        card.rotationY = rotations.rotationY.toFloat()
        card.rotation = rotations.rotationZ.toFloat()
        card.scaleX = geometry.retreatScale.toFloat()
        card.scaleY = geometry.retreatScale.toFloat()
        // Convert CSS X-Z-Y into RenderNode X-Y-Z. This preserves the exact
        // orientation without a Canvas perspective matrix around the WebView.
        val facing = cos(Math.toRadians(angle))
        val back = facing < 0
        if (back != consoleOnTop) {
            consoleOnTop = back
            (if (back) console else phone).bringToFront()
            activateFront()
            changed()
        }
        phone.shade = (.55 * (1 - facing.coerceAtLeast(0.0))).toFloat()
        console.shade = (.55 * (1 - (-facing).coerceAtLeast(0.0))).toFloat()
        val sheen = (.32 * (abs(springs.card.v) / 500).coerceIn(0.0, 1.0)).toFloat()
        val position = ((((angle % 360) + 360) % 360 / 180) % 1).toFloat()
        listOf(phone, console).forEach { it.sheen = sheen; it.sheenPosition = position; it.invalidate() }
        ball.translationX = (card.left + geometry.ballX - ball.left - ball.width / 2.0).toFloat()
        ball.translationY = (card.top + geometry.ballY - ball.top - ball.height / 2.0).toFloat()
        ball.scaleX = geometry.ballScale.toFloat()
        ball.scaleY = geometry.ballScale.toFloat()
        // At rest the ball shows the face you are on (phone hemisphere over the phone face,
        // the computer's over the console); the spring motion itself is unchanged.
        ball.render(springs.ball.x + 180.0, springs.pop.x)
        ball.contentDescription = context.getString(if (springs.targetConsole) R.string.flip_to_phone else R.string.flip_to_console)
    }

    private fun activateFront() {
        phone.active = !flipping && !consoleOnTop
        console.active = !flipping && consoleOnTop
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        render()
    }

    // Both faces share one safe viewport and one hole coordinate system.
    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            setPadding(safe.left, safe.top, safe.right, safe.bottom)
            imeChanged(insets.isVisible(WindowInsets.Type.ime()))
        } else {
            @Suppress("DEPRECATION")
            setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            @Suppress("DEPRECATION")
            imeChanged(insets.systemWindowInsetBottom > resources.displayMetrics.heightPixels / 5)
        }
        return insets
    }

    override fun onDetachedFromWindow() {
        stopFlip()
        super.onDetachedFromWindow()
    }

    private fun faceParams() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
