package dev.airhand.lab

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Debug only: a page that takes a touch anywhere and logs where it landed, for the Stop icon probe. After "Next" it
 *  keeps changing for a while, as a page that loads does. No content, no network. */
class TouchActivity : Activity() {
    private lateinit var state: TextView
    private var presses = 0

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        state = TextView(this).apply { text = "Ready"; textSize = 20f }
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        repeat(60) { n -> rows.addView(TextView(this).apply { text = "Row ${n + 1}"; textSize = 20f; setPadding(20, 24, 20, 24) }) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(60, 420, 60, 60)
            isClickable = true
            setOnClickListener { Log.i("LabTouch", "page click") }
            addView(state)
            addView(Button(this@TouchActivity).apply { text = "Next"; setOnClickListener { load() } })
            addView(EditText(this@TouchActivity).apply { hint = "Lab field" })
            addView(ScrollView(this@TouchActivity).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun load() {
        val press = ++presses
        repeat(8) { n -> state.postDelayed({ state.text = "Loading $press, part ${n + 1}" }, 100L * n) }
        state.postDelayed({ state.text = "Page $press" }, 800)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) Log.i("LabTouch", "down ${event.rawX.toInt()} ${event.rawY.toInt()}")
        return super.dispatchTouchEvent(event)
    }
}
