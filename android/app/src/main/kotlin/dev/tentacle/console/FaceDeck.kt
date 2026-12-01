package dev.tentacle.console

import android.annotation.SuppressLint
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import dev.tentacle.core.CardFlipDirection
import dev.tentacle.core.cardFlipMotion

/** Two attached, visible faces; only the front face accepts input or accessibility focus. */
@SuppressLint("ViewConstructor") // Created by the host with a callback, never inflated from XML.
internal class FaceDeck(context: Context, private val changed: () -> Unit) : FrameLayout(context) {
    private class Face(context: Context) : FrameLayout(context) {
        var active = false
            set(value) {
                field = value
                descendantFocusability = if (value) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
                importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (!value) clearFocus()
            }

        init { isClickable = true }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean = active && super.dispatchTouchEvent(event)
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = active && super.dispatchGenericMotionEvent(event)
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = active && super.dispatchKeyEvent(event)
    }

    private val phone = Face(context)
    private val console = Face(context)
    private var animator: ObjectAnimator? = null
    private var onFlipComplete: (() -> Unit)? = null
    var consoleOnTop = false
        private set
    var flipping = false
        private set
    private var targetConsole = false
    val savedConsoleOnTop: Boolean get() = if (flipping) targetConsole else consoleOnTop

    init {
        cameraDistance = 12000f * resources.displayMetrics.density
        isFocusableInTouchMode = true
        addView(console, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(phone, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        activateFront()
    }

    fun setPhone(view: View) { phone.addView(view, faceParams()) }
    fun setConsole(view: View) {
        console.addView(view, faceParams())
        activateFront()
    }

    fun showConsole(show: Boolean, animate: Boolean = true, after: () -> Unit = {}) {
        if (flipping && animate) return
        if (!animate) stopFlip()
        if (show == consoleOnTop) { after(); return }
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        findFocus()?.clearFocus()
        requestFocus()
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || !isLaidOut) {
            swap(show)
            after()
            return
        }
        targetConsole = show
        onFlipComplete = after
        flipping = true
        phone.active = false
        console.active = false
        changed()
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        val motion = cardFlipMotion(if (show) CardFlipDirection.TO_CONSOLE else CardFlipDirection.TO_PHONE)
        val outgoing = ObjectAnimator.ofFloat(this, View.ROTATION_Y, motion.outgoing.startDegrees, motion.outgoing.endDegrees).apply {
            duration = motion.outgoing.durationMs
            interpolator = AccelerateInterpolator()
        }
        outgoing.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                swap(show)
                rotationY = motion.incoming.startDegrees
                val incoming = ObjectAnimator.ofFloat(this@FaceDeck, View.ROTATION_Y,
                    motion.incoming.startDegrees, motion.incoming.endDegrees).apply {
                    duration = motion.incoming.durationMs
                    interpolator = DecelerateInterpolator()
                }
                incoming.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        animator = null
                        rotationY = 0f
                        setLayerType(View.LAYER_TYPE_NONE, null)
                        flipping = false
                        activateFront()
                        changed()
                        val complete = onFlipComplete
                        onFlipComplete = null
                        complete?.invoke()
                    }
                })
                animator = incoming
                incoming.start()
            }
        })
        animator = outgoing
        outgoing.start()
    }

    /** Finish at the intended face when the Activity stops or changes configuration. */
    fun stopFlip(complete: Boolean = false) {
        val pending = onFlipComplete
        onFlipComplete = null
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        if (flipping) swap(targetConsole)
        flipping = false
        rotationY = 0f
        setLayerType(View.LAYER_TYPE_NONE, null)
        activateFront()
        changed()
        if (complete) pending?.invoke()
    }

    private fun swap(show: Boolean) {
        consoleOnTop = show
        (if (show) console else phone).bringToFront()
        activateFront()
        changed()
    }

    private fun activateFront() {
        phone.active = !flipping && !consoleOnTop
        console.active = !flipping && consoleOnTop
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = flipping || super.dispatchTouchEvent(event)
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = flipping || super.dispatchGenericMotionEvent(event)
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = flipping || super.dispatchKeyEvent(event)

    // A face may consume insets. Always deliver the original to its sibling as well,
    // including on older Android versions where normal dispatch stops at consumption.
    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        phone.dispatchApplyWindowInsets(insets)
        console.dispatchApplyWindowInsets(insets)
        return insets
    }

    private fun faceParams() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
}
