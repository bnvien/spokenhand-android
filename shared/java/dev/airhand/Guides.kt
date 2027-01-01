package dev.airhand

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import kotlin.math.abs

/** Non-focusable accessibility overlays. The action outline never intercepts input. */
class Guides(private val context: Context, private val icon: Int, private val orbDescription: String) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density get() = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()
    private var orb: View? = null
    // The owner's own position wins, kept per screen size so the cover and the inner screen each keep theirs.
    private val places by lazy { context.getSharedPreferences("orb", Context.MODE_PRIVATE) }
    private var placedFor: String? = null
    private fun screenKey() = screenKey(wm.currentWindowMetrics.bounds)
    private var outline: View? = null

    private fun params(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    )

    fun showOrb(closeIcon: Int, hide: () -> Unit, activate: () -> Unit) {
        if (orb != null) return
        // The icon sits at the top centre and does not move.
        val layout = params(dp(66), dp(66)).apply {
            gravity = Gravity.TOP or Gravity.START
            // Absolute screen coordinates, the same window settings the running icon uses, so the two sit in
            // exactly one spot. Without LAYOUT_IN_SCREEN and the cutout mode Android still pushes it below the status bar.
            fitInsetsTypes = 0
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        place(layout)
        val view = VoiceOrb(activate).apply {
            setOnLongClickListener {
                if (isShown && orb === this) offerHide(layout, closeIcon, hide)
                true
            }
        }
        wm.addView(view, layout)
        orb = view
        remember(view)
    }

    private var chip: View? = null
    private val dismiss = Runnable { dismissChip() }

    private fun dismissChip() {
        val view = chip ?: return
        chip = null
        view.removeCallbacks(dismiss)
        runCatching { wm.removeViewImmediate(view) }
    }

    // A separate non-modal window leaves taps outside the chip with the app underneath.
    private fun offerHide(frame: WindowManager.LayoutParams, closeIcon: Int, hide: () -> Unit) {
        dismissChip()
        val layout = params(-2, dp(48)).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            fitInsetsTypes = 0
            flags = frame.flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            layoutInDisplayCutoutMode = frame.layoutInDisplayCutoutMode
            y = frame.y + frame.height
        }
        val button = android.widget.Button(context).apply {
            text = "Hide"
            isAllCaps = false
            textSize = 15f
            setTextColor(0xff11443e.toInt())
            setCompoundDrawablesRelativeWithIntrinsicBounds(closeIcon, 0, 0, 0)
            compoundDrawableTintList = textColors
            compoundDrawablePadding = dp(4)
            setPadding(dp(14), 0, dp(18), 0)
            background = GradientDrawable().apply {
                setColor(0xfff1f7f3.toInt())
                setStroke(dp(1), 0xff6e8c84.toInt())
                cornerRadius = dp(24).toFloat()
            }
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) dismissChip()
                false
            }
            setOnClickListener {
                if (chip === this && orb?.isShown == true) {
                    dismissChip()
                    hide()
                }
            }
        }
        if (runCatching { wm.addView(button, layout) }.isSuccess) {
            chip = button
            button.postDelayed(dismiss, 4_000)
        }
    }

    private inner class VoiceOrb(activate: () -> Unit) : ImageButton(this@Guides.context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var dragged = false
        private val hold = Runnable {
            if (!dragged && isShown) {
                dragged = true // Lifting after a hold must never start listening.
                performLongClick()
            }
        }

        fun cancelGesture() {
            removeCallbacks(hold)
            dragged = true
        }

        init {
            // Inactive = the whole icon in a dim grey, no ring. Same size and padding as the
            // running icon, so it does not move when tapped.
            background = null
            setPadding(dp(6), dp(6), dp(6), dp(6))
            colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })
            imageAlpha = 140
            scaleType = ScaleType.FIT_CENTER
            setImageResource(icon)
            contentDescription = orbDescription
            elevation = dp(6).toFloat()
            setOnClickListener { activate() }
        }

        override fun performClick() = super.performClick()

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    dismissChip()
                    postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = downX - event.rawX
                    val dy = downY - event.rawY
                    // Fixed in place: a slide is not a tap, and nothing moves.
                    if (abs(dx) + abs(dy) > slop) cancelGesture()
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelGesture()
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(hold)
                    if (!dragged) performClick()
                }
            }
            return true
        }
    }

    /** Keep the dragged position when a voice panel or a running task owns the screen. */
    fun setOrbVisible(show: Boolean) {
        if (!show) {
            (orb as? VoiceOrb)?.cancelGesture()
            dismissChip()
        }
        orb?.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** The session's leaving mark can cover the idle glyph. A tap can still reopen immediately. */
    fun drawOrb(draw: Boolean) {
        (orb as? VoiceOrb)?.imageAlpha = if (draw) 140 else 0
    }

    fun fitOrb() {
        val view = orb ?: return
        val layout = view.layoutParams as WindowManager.LayoutParams
        if (placedFor != screenKey()) {
            dismissChip()
            place(layout)
        }
        val bounds = wm.currentWindowMetrics.bounds
        topCentre(layout)
        wm.updateViewLayout(view, layout)
        remember(view)
    }

    /** Start at the right edge, a little above the middle and clear of the search bar and dock,
     * unless the owner moved it on this screen. */
    private fun place(layout: WindowManager.LayoutParams) {
        val key = screenKey()
        val height = wm.currentWindowMetrics.bounds.height()
        topCentre(layout)
        placedFor = key
    }

    /** Top centre, just under the status bar, in absolute screen coordinates. */
    private fun topCentre(layout: WindowManager.LayoutParams) {
        val metrics = wm.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
        layout.x = metrics.bounds.left + (metrics.bounds.width() - layout.width) / 2
        // Always at the top. The bottom position from Dec 18 is gone.
        layout.y = metrics.bounds.top + iconTop(bars.top, layout.height, density)
    }

    fun highlight(rect: Rect) {
        clearOutline()
        if (rect.isEmpty) return
        val view = View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                setColor(0x2425d69c)
                setStroke(dp(3), 0xff00876e.toInt())
                cornerRadius = dp(10).toFloat()
            }
        }
        val layout = params(rect.width(), rect.height()).apply {
            gravity = Gravity.TOP or Gravity.START
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            x = rect.left
            y = rect.top
        }
        wm.addView(view, layout)
        outline = view
    }

    fun clearOutline() {
        outline?.let { runCatching { wm.removeViewImmediate(it) } }
        outline = null
    }

    fun close() {
        setOrbVisible(false)
        clearOutline()
        orb?.let { runCatching { wm.removeViewImmediate(it) } }
        orb = null
    }

    /** The orb's place on the screen, so the running task's icon takes exactly that place. */
    private fun remember(view: View) {
        val layout = view.layoutParams as? WindowManager.LayoutParams ?: return
        val left = layout.x
        val top = layout.y
        orbScreen = placedFor
        orbOnScreen = Rect(left, top, left + layout.width, top + layout.height)
    }

    companion object {
        private var orbScreen: String? = null
        private var orbOnScreen: Rect? = null
        private fun screenKey(bounds: Rect) = "${bounds.width()}x${bounds.height()}"
        /** A remembered place on the cover display cannot anchor the open display, or vice versa. */
        fun orbOnScreen(bounds: Rect) = orbOnScreen?.takeIf { orbScreen == screenKey(bounds) }
        /** The icon's middle stands so far below the status bar, on one line with the round buttons of the chat. */
        const val LINE_DP = 35
        /** Where a window [height] high begins, below [bars], with the icon in its middle. Shared with the running icon. */
        fun iconTop(bars: Int, height: Int, density: Float) = bars + Math.round(LINE_DP * density - height / 2f)
    }
}
