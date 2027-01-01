package dev.airhand.lab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Debug only: pages that answer to a real finger swipe and tell Accessibility nothing about it. "photos" is a viewer
 *  that offers no list; "mail" archives a row swiped sideways. Invented content, no network. */
class SwipeActivity : Activity() {
    private var page = 1
    private fun scene() = runCatching { intent.getStringExtra("scene") }.getOrNull() ?: "photos"

    /** Calls [swiped] with -1 for a finger moving left and 1 for right, past half of the width. */
    private inner class Pad(private val swiped: (Int) -> Unit) : View.OnTouchListener {
        private var x = 0f; private var y = 0f
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x = e.rawX; y = e.rawY; Log.i("LabSwipe", "down") }
                MotionEvent.ACTION_MOVE -> if (Math.abs(e.rawX - x) > Math.abs(e.rawY - y) + 20) v.parent?.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_UP -> { val d = e.rawX - x; if (Math.abs(d) > v.width / 2) swiped(if (d < 0) -1 else 1) }
            }
            return true
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 160, 0, 60) }
        root.addView(TextView(this).apply { text = if (scene() == "mail") "Inbox" else "Photos"; textSize = 24f; setPadding(40, 20, 40, 20) })
        if (scene() == "mail") {
            val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            listOf("Ari Lane", "Jo Diaz", "Sam Park", "Sam Reed", "Lab Desk", "Kit Moss", "Uma Bell", "Lee Ford").forEach { name ->
                rows.addView(TextView(this).apply {
                    text = "$name, lab news"; textSize = 20f; setPadding(40, 60, 40, 60); isClickable = true
                    setOnTouchListener(Pad { rows.removeView(this); Log.i("LabSwipe", "archived $name") })
                }, ViewGroup.LayoutParams(-1, -2))
            }
            root.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            val count = TextView(this).apply { text = "1/3"; textSize = 18f; setPadding(40, 20, 40, 20) }
            val photo = View(this).apply {
                setBackgroundColor(Color.rgb(40, 79, 162)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnTouchListener(Pad { step ->
                    page = (page - step).coerceIn(1, 3); count.text = "$page/3"
                    setBackgroundColor(listOf(Color.rgb(40, 79, 162), Color.rgb(26, 140, 80), Color.rgb(200, 90, 40))[page - 1])
                    Log.i("LabSwipe", "photo $page")
                })
            }
            root.addView(count); root.addView(photo, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
    }
}
