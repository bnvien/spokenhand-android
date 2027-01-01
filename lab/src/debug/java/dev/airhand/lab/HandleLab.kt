package dev.airhand.lab

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/** Debug only: a page whose wide field goes away after "gone" ms and comes back after "back" ms, as while a page is still
 *  opening. Without "back" it stays away. Invented content, no network. */
class LateActivity : android.app.Activity() {
    override fun onCreate(saved: android.os.Bundle?) {
        super.onCreate(saved)
        val field = android.widget.EditText(this).apply { id = android.R.id.edit; hint = "Search lab notes"; textSize = 24f; setSingleLine() }
        setContentView(android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, 160, 0, 60)
            addView(TextView(context).apply { text = "Lab notes"; textSize = 24f; setPadding(40, 20, 40, 400) })
            addView(field, android.view.ViewGroup.LayoutParams(-1, -2))
        })
        val gone = intent.getIntExtra("gone", 0); val back = intent.getIntExtra("back", 0)
        if (gone > 0) field.postDelayed({ field.visibility = View.GONE }, gone.toLong())
        if (back > 0) field.rootView.postDelayed({ field.visibility = View.VISIBLE }, back.toLong())
    }
}

/**
 * Debug only: a small handle at the right edge that stays over every app without taking the input, as some phones show
 * all the time. Shell only (needs DUMP), after `appops set dev.airhand.lab SYSTEM_ALERT_WINDOW allow`.
 * "do" is show, hide or count; "top" is in pixels; "words" gives it a text. Every call returns how often it was touched.
 */
class HandlePoster : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val windows = app.getSystemService(WindowManager::class.java)
        val act = intent.getStringExtra("do")
        if (act != "count") { shown?.let(windows::removeView); shown = null }
        if (act == "show") {
            touches = 0
            // The share of the screen that such a handle takes on a narrow phone.
            val display = windows.maximumWindowMetrics.bounds
            val words = intent.getStringExtra("words")
            val view = if (words != null) TextView(app).apply { text = words } else View(app).apply { contentDescription = "Open side tools" }
            view.setBackgroundColor(Color.GRAY)
            view.setOnClickListener { touches++ }
            windows.addView(view, WindowManager.LayoutParams(display.width() * 8 / 108, display.height() * 39 / 252, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.END; y = intent.getIntExtra("top", display.height() / 5) })
            shown = view
        }
        if (isOrderedBroadcast) resultData = "touches $touches"
    }

    companion object {
        // Kept for the life of the process, which a visible window keeps alive.
        @SuppressLint("StaticFieldLeak") private var shown: View? = null
        private var touches = 0
    }
}
