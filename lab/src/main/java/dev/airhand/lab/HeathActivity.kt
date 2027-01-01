package dev.airhand.lab

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.*

/**
 * What can lead a run out of an app: a start page that holds something else each time it is shown, a button that opens Android's own choice of
 * a photo in this app's task, one that opens Android's Settings in theirs, and a sheet that takes no notice of Back. Each press goes to the log, under
 * the tag of [OrchardActivity]. Everything is invented.
 */
class HeathActivity : Activity() {
    private val dark = Color.rgb(30, 45, 38)
    private var back: (() -> Unit)? = null
    private var shown = 0
    private val changing = listOf("Variety", "Price", "Ripeness", "Harvest", "About", "Help", "Opening hours", "Newest first", "Delivery times", "Reviews", "Sold by", "Show more", "Reports", "Results", "One more", "Appearance", "Star", "Show")
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    override fun onCreate(state: Bundle?) { super.onCreate(state); onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { back?.invoke() ?: finish() }; home() }

    private fun pressed(what: String, then: () -> Unit) = View.OnClickListener { Log.i("LabOrchard", "pressed $what"); then() }

    private fun page(tab: Int?, up: (() -> Unit)?, fill: LinearLayout.() -> Unit) {
        back = up
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(250, 251, 247))
            fitsSystemWindows = true
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)); fill() }, LinearLayout.LayoutParams(-1, 0, 1f))
            if (tab != null) addView(LinearLayout(context).apply {
                setBackgroundColor(Color.WHITE)
                for ((i, one) in listOf<Pair<String, () -> Unit>>("Home" to ::home, "Orders" to ::orders, "You" to ::you).withIndex()) addView(TextView(context).apply {
                    text = one.first; gravity = Gravity.CENTER; textSize = 14f; isSelected = i == tab; setTextColor(if (i == tab) Color.rgb(20, 110, 70) else dark); setOnClickListener(pressed("tab ${one.first}", one.second))
                }, LinearLayout.LayoutParams(0, dp(56), 1f))
            }, -1, -2)
        })
    }

    private fun LinearLayout.button(name: String, then: () -> Unit) = addView(Button(context).apply { text = name; isAllCaps = false; setOnClickListener(pressed(name, then)) }, -2, -2)
    private fun LinearLayout.words(said: String) = addView(TextView(context).apply { text = said; textSize = 16f; setTextColor(dark); setPadding(dp(4), dp(8), dp(4), dp(8)) }, -1, -2)

    private fun home(): Unit = page(0, null) {
        for (n in 0 until 6) words(changing[(shown * 6 + n) % changing.size])
        shown++
        button("Filters") { filters() }
        @Suppress("DEPRECATION")
        button("Add a photo") { startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 1) }
        button("Settings") { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        button("Offers") { AlertDialog.Builder(this@HeathActivity).setTitle("Offers").setMessage("Seeds for the spring").setPositiveButton("Continue") { _, _ -> }.setCancelable(false).show() }
    }

    private fun filters(): Unit = page(null, ::home) { words("Log out"); words("Email"); button("Sort by") { sorting() } }
    private fun sorting(): Unit = page(null, ::filters) { words("Sad"); words("Wow"); words("Remove") }
    private fun orders(): Unit = page(1, ::home) { words("Sign in"); words("Basket") }
    private fun you(): Unit = page(2, ::home) { words("Light"); words("Dark") }
}
