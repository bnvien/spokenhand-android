package dev.airhand.lab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * Debug only: pages that open like a real shop's. Their bar and tabs stand at once, and what they show comes [ms] later,
 * at once or never. "Feed" never stops changing. Invented text, no network.
 */
class SlowActivity : Activity() {
    private val later = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout
    private val ms get() = intent.getIntExtra("ms", 2_000).toLong()
    private fun button(name: String, act: () -> Unit = {}) = Button(this).apply { text = name; isAllCaps = false; setOnClickListener { act() } }
    private fun line(words: String) = TextView(this).apply { text = words; textSize = 20f; setPadding(40, 40, 40, 40) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 130, 0, 60); setBackgroundColor(Color.WHITE) }
        root.addView(LinearLayout(this).apply { addView(button("Search lamps")); addView(button("Voice")) })
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { isFillViewport = true; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(LinearLayout(this).apply { for (tab in listOf("Home", "Cart", "Menu")) addView(button(tab), LinearLayout.LayoutParams(0, -2, 1f)) })
        setContentView(root)
        for (page in listOf("Late", "Wheel", "Never", "Ready", "Short", "Feed", "Web", "Private", "Codes")) body.addView(button("$page page") { open(page) })
        for (i in 1..4) body.addView(line("Hint $i for the lab"))
    }

    /** An address of this app while it is in front: the page stays as it is for a while, and then the next one comes. */
    override fun onNewIntent(next: android.content.Intent) {
        super.onNewIntent(next)
        if (next.getBooleanExtra("shorter", false)) {
            body.removeViews(6, body.childCount - 6)
            body.removeViews(1, 4)
            (body.getChildAt(1) as Button).apply { setOnClickListener { text = "Lamp details" } }
        } else later.postDelayed({ rows() }, ms)
    }

    private fun rows(n: Int = 12) { body.removeAllViews(); body.addView(line("$n lamps for the desk")); for (i in 1..n) body.addView(button("Lamp $i, ${20 + i} credits")) }

    private fun open(page: String) {
        body.removeAllViews()
        when (page) {
            "Late" -> later.postDelayed({ rows() }, ms)
            "Wheel" -> {
                body.gravity = Gravity.CENTER
                body.addView(ProgressBar(this), LinearLayout.LayoutParams(90, 90))
                later.postDelayed({ body.gravity = Gravity.TOP; rows() }, ms)
            }
            "Ready" -> rows()
            "Short" -> { body.addView(line("Reading light")); body.addView(button("Lamp 1, 21 credits")) }
            "Feed" -> { rows(); stir(0) }
            "Codes" -> startActivity(android.content.Intent(this, CodesActivity::class.java).putExtra("page", "pin"))
            // An open password field with ordinary words beside it.
            "Private" -> { body.addView(line("Vault of the lab")); body.addView(android.widget.EditText(this).apply {
                hint = "Password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD; setText("synthetic-value") }) }
            "Web" -> {
                val web = WebView(this)
                body.addView(web, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.MATCH_PARENT))
                later.postDelayed({ web.loadData((1..12).joinToString("") { "<p><button>Lamp $it, ${20 + it} credits</button></p>" }, "text/html", "utf-8") }, ms)
            }
        }
    }

    private fun stir(n: Int) {
        (body.getChildAt(1) as? Button)?.apply { text = "Offer ${n % 9 + 1} of 9"; setBackgroundColor(Color.HSVToColor(floatArrayOf(n * 40f % 360, .3f, .9f))) }
        later.postDelayed({ stir(n + 1) }, 200)
    }

    override fun onDestroy() { later.removeCallbacksAndMessages(null); super.onDestroy() }
}
