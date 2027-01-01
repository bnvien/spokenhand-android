package dev.airhand.lab

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Debug only: controls at exact places of the screen, such as right under the floating icon, and a log of every touch the page gets
 * with Android's own time of it. "spots" says what stands where: name:kind:left,top,right,bottom, joined by ";". Kinds are button,
 * field, list, paper, item (it can be dragged) and place (it takes a dropped item). No content, no network.
 */
class UnderActivity : Activity() {
    private lateinit var page: FrameLayout
    private var got = 0
    private fun note(what: String) = Log.i("LabUnder", "${SystemClock.uptimeMillis()} $what")

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = 3 }
        window.setDecorFitsSystemWindows(false)
        page = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        setContentView(page)
        lay(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); lay(intent) }

    @SuppressLint("ClickableViewAccessibility")
    private fun lay(intent: Intent) {
        page.removeAllViews()
        for (spot in intent.getStringExtra("spots").orEmpty().split(";").filter { it.isNotBlank() }) {
            val (name, kind, at) = spot.split(":")
            val (l, t, r, b) = at.split(",").map(String::toInt)
            val view: View = when (kind) {
                "field" -> EditText(this).apply {
                    hint = name
                    isSingleLine = true
                    imeOptions = EditorInfo.IME_ACTION_SEND
                    // Android tells a key of the keyboard twice, down and up.
                    setOnEditorActionListener { field, _, e -> if (e?.action != android.view.KeyEvent.ACTION_UP) { note("sent $name ${field.text}"); field.text = ""; got() }; true }
                }
                // Nothing to press, such as a map.
                "paper" -> View(this).apply { setBackgroundColor(0xFFF1EBDD.toInt()) }
                "list" -> ListView(this).apply { adapter = ArrayAdapter(this@UnderActivity, android.R.layout.simple_list_item_1, List(80) { "Row ${it + 1}" }) }
                else -> TextView(this).apply {
                    text = name
                    gravity = Gravity.CENTER
                    setBackgroundColor(if (kind == "place") 0xFFD7E8D7.toInt() else 0xFFD9E4F5.toInt())
                    isClickable = true
                    isLongClickable = true
                    val ear = GestureDetector(this@UnderActivity, object : GestureDetector.SimpleOnGestureListener() {
                        override fun onSingleTapUp(e: MotionEvent): Boolean { note("tap $name"); return true }
                        override fun onDoubleTap(e: MotionEvent): Boolean { note("double $name"); return true }
                        override fun onLongPress(e: MotionEvent) {
                            note("hold $name")
                            if (kind == "item") startDragAndDrop(null, View.DragShadowBuilder(this@apply), name, 0)
                        }
                    })
                    setOnTouchListener { _, e -> ear.onTouchEvent(e); if (e.actionMasked == MotionEvent.ACTION_UP) got(); true }
                    if (kind == "place") setOnDragListener { _, e -> if (e.action == android.view.DragEvent.ACTION_DROP) { note("dropped ${e.localState} on $name"); got() }; true }
                }
            }
            page.addView(view, FrameLayout.LayoutParams(r - l, b - t).apply { leftMargin = l; topMargin = t })
        }
        page.addView(TextView(this).apply { id = android.R.id.summary; text = "Ready"; textSize = 18f },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = 60; bottomMargin = 160 })
        val gone = intent.getIntExtra("gone", 0)
        if (gone > 0) page.postDelayed({ page.getChildAt(0)?.let { page.removeView(it); note("gone") } }, gone.toLong())
        page.post { note("laid") }
    }

    /** The page changes with every touch it gets, as a page does. */
    private fun got() { got++; findViewById<TextView>(android.R.id.summary)?.text = "Touches $got" }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val i = event.actionIndex
        val at = "${(event.rawX - event.x + event.getX(i)).toInt()} ${(event.rawY - event.y + event.getY(i)).toInt()} at=${event.eventTime}"
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> note("down $at")
            MotionEvent.ACTION_POINTER_DOWN -> note("second $at")
            MotionEvent.ACTION_UP -> note("up $at")
            MotionEvent.ACTION_CANCEL -> note("cancel $at")
        }
        return super.dispatchTouchEvent(event)
    }
}
