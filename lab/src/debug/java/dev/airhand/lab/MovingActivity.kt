package dev.airhand.lab

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.sin

/**
 * A drawing that never stops moving and that two fingers make larger or smaller, as a map with a playing forecast does. It reports a change
 * every [every] milliseconds for as long as it is in front, and the hour under it changes every [hour] milliseconds (0: never). [towns]: how many
 * names stand below, so that reading the page takes as long as on a real one. How large it is drawn stands in the log. With "turn", the
 * first change of size makes the page private: "secure" is a window Android protects, "secret" an open password field; "closed" and
 * "locked" are the same from the start. Fictional text only.
 */
class MovingActivity : Activity() {
    private val still get() = intent.getBooleanExtra("still", false)
    private val later = Handler(Looper.getMainLooper())
    private val every get() = intent.getIntExtra("every", 30).toLong()
    private val hour get() = intent.getIntExtra("hour", 0).toLong()
    private lateinit var column: LinearLayout
    private lateinit var sky: Sky
    private lateinit var clock: TextView
    private var hours = 0
    private var turned = false

    private fun turn(how: String?) {
        if (turned) return
        turned = true
        when (how) {
            "secure", "closed" -> window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            "secret", "locked" -> column.addView(EditText(this).apply {
                hint = "Password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText("synthetic-value") }, 0)
        }
        android.util.Log.i("AirhandLabPage", "turned=$how")
    }

    private inner class Sky : View(this) {
        private var scale = 1f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fingers = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { scale = (scale * d.scaleFactor).coerceIn(.2f, 8f); invalidate(); return true }
            override fun onScaleEnd(d: ScaleGestureDetector) {
                android.util.Log.i("AirhandLabPage", "scale=$scale")
                intent.getStringExtra("turn")?.takeIf { it == "secure" || it == "secret" }?.let(::turn)
            }
        })
        override fun onTouchEvent(e: MotionEvent): Boolean { fingers.onTouchEvent(e); return true }
        override fun onDraw(canvas: Canvas) {
            val t = android.os.SystemClock.uptimeMillis() / 400f
            canvas.drawColor(Color.rgb(20, 40, 70))
            if (still) {
                // The scale changes only in the picture, never in the screen text.
                canvas.scale(scale, scale, width / 2f, height / 2f)
                for (i in 0..39) {
                    paint.color = Color.HSVToColor(floatArrayOf(i * 9f, .6f, .9f))
                    canvas.drawCircle((i % 10 + .5f) * width / 10, (i / 10 + .5f) * height / 4, minOf(width / 24f, height / 10f), paint)
                }
                return
            }
            for (i in 0 until 24) {
                paint.color = Color.HSVToColor(floatArrayOf((i * 17 + t * 20) % 360, .6f, .9f))
                canvas.drawCircle(width / 2f + (i % 8 - 4 + sin(t + i)) * 140 * scale, height / 2f + (i / 8 - 4 + sin(t * .7f + i)) * 140 * scale, 26 * scale, paint)
            }
            paint.color = Color.WHITE; paint.textSize = 22f
            canvas.drawText("* snow   ~ wind   o rain", 40f, 60f, paint)
            // Slower than a real one. A test phone that draws in software has no time left for anything else otherwise.
            postInvalidateDelayed(100)
        }
    }

    private val report = object : Runnable {
        override fun run() {
            // As a web page does: straight from the view, without Android's own pause between two of them.
            sky.parent?.requestSendAccessibilityEvent(sky, AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
                setSource(sky); packageName = this@MovingActivity.packageName; className = View::class.java.name })
            later.postDelayed(this, every)
        }
    }
    private val tick = object : Runnable {
        override fun run() { clock.text = "Forecast for hour ${++hours}"; if (hour > 0) later.postDelayed(this, hour) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 160, 0, 80) }
        sky = Sky().apply { contentDescription = "Map" }
        clock = TextView(this).apply { textSize = 20f; setPadding(30, 20, 30, 20) }
        column.addView(sky, LinearLayout.LayoutParams(-1, 0, 1f))
        if (intent.getBooleanExtra("panel", false)) column.addView(android.widget.Button(this).apply {
            text = "Forecast details"
            setOnClickListener { android.util.Log.i("AirhandLabPage", "panel pressed") }
        }, -1, windowManager.currentWindowMetrics.bounds.height() / 2)
        column.addView(clock)
        for (row in 0 until intent.getIntExtra("towns", 48) / 12) column.addView(LinearLayout(this).apply {
            for (i in 1..12) addView(TextView(context).apply { text = "T${row * 12 + i}"; textSize = 9f }, LinearLayout.LayoutParams(0, -2, 1f)) })
        setContentView(column)
        intent.getStringExtra("turn")?.takeIf { it == "closed" || it == "locked" }?.let(::turn)
    }

    override fun onResume() { super.onResume(); if (!still) later.post(report); later.post(tick) }
    override fun onPause() { later.removeCallbacks(report); later.removeCallbacks(tick); super.onPause() }
}
