package dev.airhand.phone

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import android.widget.Toast
import dev.airhand.Guides

/**
 * Why a call could not start or ended, in words under the icon's place. Android drops a toast
 * from an app whose notifications are off. It needs no call and no icon, so it also shows once both are gone.
 *
 * It goes by itself, at a tap on the words, at a new call and when the phone locks. Main thread only.
 */
internal class IconMessage(
    private val screen: Screen, private val available: () -> Boolean,
    private val uptime: () -> Long, private val later: (Long, Runnable) -> Unit, private val cancel: (Runnable) -> Unit
) {
    interface Screen {
        /** Puts the words on the screen in place of any before. False when Android refuses. */
        fun show(words: String, tapped: () -> Unit): Boolean
        /** Moves them to the icon's place when the screen has changed. */
        fun fit() {}
        fun remove()
        fun toast(words: String)
        /** Android's "time to read" setting can ask for longer. */
        fun reading(words: String, ms: Long): Long = ms
    }

    private var until = 0L
    val showing get() = until != 0L

    fun say(words: String) {
        clear()
        if (words.isBlank() || !available()) return
        if (!screen.show(words, ::clear)) return screen.toast(words)
        until = uptime() + screen.reading(words, time(words))
        later(LOOK_MS, look)
    }

    /** Never on the lock screen: the cover's keyguard can come without the screen going off, so look often. */
    fun check() {
        if (!showing) return
        if (!available() || uptime() >= until) clear() else screen.fit()
    }

    fun clear() {
        if (!showing) return
        until = 0L
        cancel(look)
        screen.remove()
    }

    private val look: Runnable = object : Runnable {
        override fun run() {
            check()
            if (showing) later(minOf(LOOK_MS, until - uptime()).coerceAtLeast(1), this)
        }
    }

    companion object {
        const val LEAST_MS = 6_000L
        const val LOOK_MS = 200L
        fun time(words: String) = maxOf(LEAST_MS, LiveView.readingTime(words))
    }
}

/** The words in a window of their own, drawn as a call's captions are. */
internal class IconMessageWindow(service: Context) : IconMessage.Screen {
    private val app = service.applicationContext
    private val context = ContextThemeWrapper(service, android.R.style.Theme_Material_Light_NoActionBar)
    private val wm = context.getSystemService(WindowManager::class.java)
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    private var text: TextView? = null
    private var tapped: () -> Unit = {}
    /** What the words were laid out for. */
    private var laid: Any? = null
    private fun screen(metrics: WindowMetrics) = context.resources.configuration.let {
        listOf(metrics.room(dp(LivePlacement.EDGE_DP)), Guides.orbOnScreen(metrics.bounds)?.box(), it.densityDpi, it.fontScale) }

    override fun show(words: String, tapped: () -> Unit): Boolean {
        remove()
        this.tapped = tapped
        val metrics = wm.currentWindowMetrics
        val room = metrics.room(dp(LivePlacement.EDGE_DP))
        val view = OutlineText.caption(context).apply {
            text = words
            gravity = Gravity.CENTER_HORIZONTAL
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { this@IconMessageWindow.tapped() }
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> touches(this) }
        }
        // As wide as a call's words, inside the same side padding.
        view.measure(View.MeasureSpec.makeMeasureSpec(minOf(dp(400), room.width) - 2 * dp(14), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val spot = LivePlacement.underIcon(room.copy(top = metrics.iconTop(dp(66), context.resources.displayMetrics.density)), Guides.orbOnScreen(metrics.bounds)?.box(), metrics.bounds.centerY(),
            dp(66), dp(6) + dp(8), view.measuredWidth, view.measuredHeight)
        val params = WindowManager.LayoutParams(spot.width, spot.height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            windowAnimations = 0
            setCanPlayMoveAnimation(false)
            title = "$APP_NAME message"
            x = spot.left
            y = spot.top
        }
        if (runCatching { wm.addView(view, params) }.isFailure) return false
        text = view
        laid = screen(metrics)
        return true
    }

    /** Only the lines themselves take a touch. Beside a short line it reaches the app below. */
    private fun touches(view: TextView) {
        val lines = view.layout ?: return
        val region = Region()
        for (line in 0 until lines.lineCount) {
            val x = view.totalPaddingLeft
            val y = view.totalPaddingTop
            region.op(Rect(x + lines.getLineLeft(line).toInt(), y + lines.getLineTop(line),
                x + lines.getLineRight(line).toInt() + 1, y + lines.getLineBottom(line)), Region.Op.UNION)
        }
        // Setting it asks for another layout.
        val root = view.rootSurfaceControl ?: return
        if (region == touchable) return
        touchable = region
        root.setTouchableRegion(region)
    }
    private var touchable: Region? = null

    override fun fit() {
        val words = text?.text?.toString() ?: return
        if (laid != screen(wm.currentWindowMetrics)) show(words, tapped)
    }

    override fun remove() {
        text?.let { runCatching { wm.removeViewImmediate(it) } }
        text = null
        laid = null
        touchable = null
    }

    override fun toast(words: String) = toast(app, words)

    override fun reading(words: String, ms: Long) = context.getSystemService(AccessibilityManager::class.java)
        .getRecommendedTimeoutMillis(ms.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT).toLong()

    companion object {
        /** Only when there is no overlay: Android can hide it. */
        fun toast(context: Context, words: String) { runCatching { Toast.makeText(context, words, Toast.LENGTH_LONG).show() } }
    }
}

/** The screen without system bars, the camera cutout and a margin of [edge]. */
internal fun WindowMetrics.room(edge: Int): Box {
    val bars = windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    return Box(bounds.left + bars.left + edge, bounds.top + bars.top + edge, bounds.right - bars.right - edge, bounds.bottom - bars.bottom - edge)
}

/** Where the icon's window begins, [height] high. That is above [room]: its own frame around the disc is part of it. */
internal fun WindowMetrics.iconTop(height: Int, density: Float): Int =
    bounds.top + Guides.iconTop(windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).top, height, density)
