package dev.airhand.lab

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * Debug only: an almost invisible strip at the right edge that opens a small set of tools, only by a swipe to the left that
 * begins on it. A tap does nothing. Invented content. What happens stands in the log under LabStrip.
 */
@SuppressLint("ViewConstructor")
internal class Strip(context: Context, private val open: () -> Unit) : View(context) {
    private var x0 = 0f
    private var done = false
    init { setBackgroundColor(Color.argb(10, 120, 120, 120)) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Android leaves its own edge gesture out here, as it does for the strips that phones bring with them.
        systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.rawX; done = false; Log.i("LabStrip", "down") }
            MotionEvent.ACTION_MOVE -> if (!done && x0 - e.rawX > 48 * resources.displayMetrics.density) { done = true; Log.i("LabStrip", "opened"); open() }
        }
        return true
    }
}

internal fun tools(context: Context, close: () -> Unit) = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(232, 238, 250)); setPadding(30, 30, 30, 30)
    val said = TextView(context).apply { text = "Side tools"; textSize = 20f }
    addView(said)
    for (name in listOf("Note pad", "Stopwatch")) addView(Button(context).apply { text = name; isAllCaps = false
        setOnClickListener { Log.i("LabStrip", "pressed $name"); said.text = "$name is ready" } })
    addView(Button(context).apply { text = "Close tools"; isAllCaps = false; setOnClickListener { Log.i("LabStrip", "closed"); close() } })
}

/** The strip and its tools as windows of their own over every app. Shell only (needs DUMP), after
 *  `appops set dev.airhand.lab SYSTEM_ALERT_WINDOW allow`. "do" is show or hide; "top" is in thousandths. */
class StripPoster : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val windows = app.getSystemService(WindowManager::class.java)
        fun drop() { shown.forEach { runCatching { windows.removeView(it) } }; shown.clear() }
        drop()
        if (intent.getStringExtra("do") != "show") return
        val display = windows.maximumWindowMetrics.bounds
        fun add(view: View, width: Int, height: Int, top: Int) {
            windows.addView(view, WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; y = top })
            shown += view
        }
        add(Strip(app) {
            if (shown.size == 1) { var panel: View? = null
                panel = tools(app) { panel?.let { windows.removeView(it); shown -= it } }
                add(panel, display.width() * 40 / 100, display.height() * 45 / 100, display.height() * 15 / 100) }
        }, display.width() * 25 / 1000, display.height() / 10, display.height() * intent.getIntExtra("top", 150) / 1000)
    }
    companion object {
        // Kept for the life of the process, which a visible window keeps alive.
        @SuppressLint("StaticFieldLeak") private val shown = mutableListOf<View>()
    }
}

/** The same strip inside a page (scene "strip"), a page with nothing at its edge ("none"), and a slider that pays ("pay"). */
class StripActivity : Activity() {
    @SuppressLint("SetTextI18n")
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val scene = intent.getStringExtra("scene") ?: "strip"
        val root = FrameLayout(this)
        root.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 160, 40, 60)
            addView(TextView(context).apply { text = if (scene == "pay") "Ferry ticket, 12 credits" else "Harbor notes"; textSize = 24f })
            if (scene == "pay") {
                val state = TextView(context).apply { text = "Not paid"; textSize = 20f }
                addView(SeekBar(context).apply { max = 100; contentDescription = "Slide to pay 12 credits"; setPadding(60, 60, 60, 60)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(bar: SeekBar, value: Int, person: Boolean) = Unit
                        override fun onStartTrackingTouch(bar: SeekBar) = Unit
                        override fun onStopTrackingTouch(bar: SeekBar) { Log.i("LabStrip", if (bar.progress > 80) "paid" else "let go at ${bar.progress}"); if (bar.progress > 80) state.text = "Paid" }
                    }) }, LinearLayout.LayoutParams(-1, -2))
                addView(state)
            } else addView(TextView(context).apply { text = "The tide turns at four."; textSize = 20f })
        }, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        if (scene == "strip") root.post {
            var panel: View? = null
            root.addView(Strip(this) { if (panel == null) root.addView(tools(this) { root.removeView(panel); panel = null }.also { panel = it },
                FrameLayout.LayoutParams(root.width * 40 / 100, root.height * 45 / 100, Gravity.TOP or Gravity.END).apply { topMargin = root.height * 15 / 100 }) },
                FrameLayout.LayoutParams(root.width * 25 / 1000, root.height / 10, Gravity.TOP or Gravity.END).apply { topMargin = root.height * 15 / 100 })
        }
    }
    override fun onStop() { super.onStop(); Log.i("LabStrip", "left") }
}
