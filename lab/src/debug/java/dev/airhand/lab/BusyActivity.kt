package dev.airhand.lab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * A shop page that is never quite still, as real ones are: a banner that changes every [every] milliseconds, for [last]
 * milliseconds after each start and each return to it. With [turn], the first scroll makes the page private: "secure" is a
 * window Android protects, "secret" an open password field; "closed" is protected from the start, as a bank's page is. Started once more on
 * top of itself with [rows], it loads anew in the same window: that many rows, one every [step] milliseconds, and nothing before them.
 * [page] is one that a finger does move: "large" has few tall entries, "sticky" a heading that stays on top of its rows, "pictures" the same
 * over pictures without a word, "end" goes on for only a little more than the screen. Where it is scrolled to stands in the log. Fictional text only.
 */
class BusyActivity : Activity() {
    private val later = Handler(Looper.getMainLooper())
    private lateinit var banner: TextView
    private var n = 0
    /** The banner is a heading and does not change. */
    private var still = false
    private var until = 0L
    private val every get() = intent.getIntExtra("every", 250).toLong()

    private val tick = object : Runnable {
        override fun run() {
            banner.text = "Offer ${++n % 9 + 1} of 9"
            banner.setBackgroundColor(Color.HSVToColor(floatArrayOf(n * 40f % 360, .3f, .9f)))
            if (android.os.SystemClock.uptimeMillis() < until) later.postDelayed(this, every)
        }
    }

    private lateinit var column: LinearLayout
    private var turned = false
    private fun turn() {
        if (turned) return
        turned = true
        when (intent.getStringExtra("turn")) {
            "secure" -> window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            "secret" -> column.addView(android.widget.EditText(this).apply {
                hint = "Password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText("synthetic-value") }, 0)
        }
    }

    private fun stir() {
        if (still) return
        until = android.os.SystemClock.uptimeMillis() + intent.getIntExtra("last", 60_000)
        later.removeCallbacks(tick)
        later.post(tick)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.getStringExtra("turn") == "closed") window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 160, 40, 80) }
        banner = TextView(this).apply { textSize = 24f; setPadding(30, 60, 30, 60) }
        column.addView(banner)
        for (row in 0 until intent.getIntExtra("pictures", 0) / 3) column.addView(LinearLayout(this).apply { for (i in 1..3) addView(picture(row * 3 + i), LinearLayout.LayoutParams(0, 420, 1f)) })
        val page = intent.getStringExtra("page")
        val high = resources.displayMetrics.heightPixels
        when (page) {
            "large" -> for (i in 1..4) column.addView(TextView(this).apply { text = "Post $i of a gardener"; textSize = 22f; setPadding(30, 60, 30, 60) }, LinearLayout.LayoutParams(-1, high * 7 / 10))
            "pictures" -> for (i in 1..12) column.addView(picture(i).apply { contentDescription = null; isClickable = false; setOnClickListener(null); isClickable = false }, LinearLayout.LayoutParams(-1, high / 4))
            "end" -> for (i in 1..4) column.addView(Button(this).apply { text = "Lamp $i, ${20 + i} credits"; isAllCaps = false }, LinearLayout.LayoutParams(-1, high * 24 / 100))
        }
        if (intent.hasExtra("rows")) later.post(load)
        else if (page == null || page == "sticky") for (i in 1..40) column.addView(Button(this).apply { text = "Lamp $i, ${20 + i} credits"; isAllCaps = false; setOnClickListener { stir() } })
        val stays = page == "sticky" || page == "pictures"
        if (stays) banner.apply { still = true; text = "All offers"; translationZ = 20f; setBackgroundColor(Color.WHITE) }
        setContentView(ScrollView(this).apply { addView(column); setOnScrollChangeListener { _, _, y, _, _ -> android.util.Log.i("AirhandLabPage", "y=$y"); if (stays) banner.translationY = y.toFloat(); turn(); stir() } })
    }

    /** With [pictures], rows of drawn pictures stand above the buttons, each named, as in a shop with many goods. */
    private fun picture(i: Int) = android.widget.ImageView(this).apply {
        contentDescription = "Vase $i, ${10 + i} credits"; setPadding(8, 8, 8, 8); scaleType = android.widget.ImageView.ScaleType.FIT_XY
        setImageBitmap(android.graphics.Bitmap.createBitmap(240, 240, android.graphics.Bitmap.Config.ARGB_8888).also { map ->
            val random = java.util.Random(i.toLong())
            val canvas = android.graphics.Canvas(map)
            repeat(300) { canvas.drawCircle(random.nextInt(240).toFloat(), random.nextInt(240).toFloat(), 4f + random.nextInt(30), android.graphics.Paint().apply { color = Color.HSVToColor(floatArrayOf(random.nextInt(360).toFloat(), .6f, .9f)) }) }
        })
        setOnClickListener { stir() }
    }

    private val load = object : Runnable {
        override fun run() {
            val n = column.childCount
            if (n > intent.getIntExtra("rows", 0)) return
            column.addView(Button(this@BusyActivity).apply { text = "Lamp $n, ${20 + n} credits"; isAllCaps = false })
            later.postDelayed(this, intent.getIntExtra("step", 100).toLong())
        }
    }

    override fun onNewIntent(next: android.content.Intent) {
        super.onNewIntent(next)
        if (!next.hasExtra("rows")) return
        intent = next
        later.removeCallbacks(load)
        while (column.childCount > 1) column.removeViewAt(1)
        (column.parent as ScrollView).scrollTo(0, 0)
        android.util.Log.i("AirhandLabPage", "y=0")
        later.post(load)
    }

    override fun onResume() { super.onResume(); stir() }
    override fun onPause() { later.removeCallbacks(tick); later.removeCallbacks(load); super.onPause() }
}
