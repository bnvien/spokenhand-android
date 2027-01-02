package dev.airhand.lab

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.*

/**
 * What a press can do to a page that stays: a row that moves by itself, a page that comes three seconds late, a card that is only marked and
 * opens nothing, one that shows more of the page, an offer that
 * is replaced, a page that loads for nine seconds, and three real changes: Follow, a star and a counter. Shelf and Notes hold presses that can be told
 * by what the control says to a screen reader, if at all: on Shelf each changes something, on Notes none does. Lab Arcade is this
 * activity too, a shop as a web page: one button there gives the focus away as soon as it has it, one opens a dialog then, and one scrolls into view. The results are a web page, with suggestions that look like buttons.
 * Each press goes to the log, under the tag of [OrchardActivity]. Everything is invented.
 */
class GroveActivity : Activity() {
    private val dark = Color.rgb(30, 45, 38)
    private val main = Handler(Looper.getMainLooper())
    private var back: (() -> Unit)? = null
    private var following = false
    private var saved = false
    private var likes = 12
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { back?.invoke() ?: finish() }
        if (componentName.className.endsWith("ArcadeActivity")) market() else home()
    }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun pressed(what: String, then: (View) -> Unit = {}) = View.OnClickListener { Log.i("LabOrchard", "pressed $what"); then(it) }

    private fun page(title: String, up: (() -> Unit)?, scrolls: Boolean = false, fill: LinearLayout.() -> Unit) {
        back = up
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(250, 251, 247))
            fitsSystemWindows = true
            setPadding(dp(16), dp(10), dp(16), dp(10))
            words(title, 22f).isAccessibilityHeading = true
            if (scrolls) addView(ScrollView(context).apply { addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; fill() }) }, LinearLayout.LayoutParams(-1, 0, 1f)) else fill()
        })
    }

    private fun LinearLayout.words(said: String, size: Float = 15f) = TextView(context).apply { text = said; textSize = size; setTextColor(dark); setPadding(dp(4), dp(8), dp(4), dp(8)) }.also { addView(it, -1, -2) }
    private fun LinearLayout.button(name: String, then: (View) -> Unit = {}) = Button(context).apply { text = name; isAllCaps = false; setOnClickListener(pressed(name, then)) }.also { addView(it, -2, -2) }

    private fun LinearLayout.side(fill: LinearLayout.() -> Unit) = addView(LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; fill() }, -1, -2)

    private fun home(): Unit = page("Lab Grove", null, scrolls = true) {
        val above = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(above, -1, -2)
        // Pushed down a second after the press by something that has nothing to do with it.
        side {
            button("Opening hours") { main.postDelayed({ above.addView(TextView(context).apply { text = "New: lamps for the garden"; textSize = 17f; setTextColor(dark); setBackgroundColor(Color.rgb(225, 236, 214)); setPadding(dp(12), dp(16), dp(12), dp(16)) }, -1, -2) }, 1_000) }
            button("Delivery times") { main.postDelayed({ times() }, 3_000) }
            button("Results") { results() }
        }
        side { button("Shelf") { shelf() }; button("Notes") { notes() } }
        side {
            button(if (following) "Following" else "Follow") { following = !following; (it as Button).text = if (following) "Following" else "Follow" }
            addView(ImageButton(context).apply {
                fun show() { setImageResource(if (saved) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off); isSelected = saved }
                contentDescription = "Star"
                setBackgroundColor(Color.TRANSPARENT)
                show()
                setOnClickListener(pressed("Star") { saved = !saved; show() })
            }, dp(56), dp(56))
            val count = TextView(context).apply { text = "$likes"; textSize = 17f; setTextColor(dark); setPadding(dp(8), 0, 0, 0) }
            button("Like") { likes++; count.text = "$likes" }
            addView(count)
        }
        // What a press opens within the page, what changes by itself, and what loads for a long time.
        val more = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val offer = TextView(context).apply { text = "Today: ten percent off all shades"; textSize = 15f; setTextColor(dark); setPadding(dp(4), dp(8), dp(4), dp(8)) }
        val waits = TextView(context).apply { textSize = 15f; setTextColor(dark); setPadding(dp(8), 0, 0, 0) }
        side {
            button("Show more") { if (more.childCount == 0) for (one in listOf("Bulbs", "Shades", "Cables")) more.words(one) }
            button("About") { main.postDelayed({ offer.text = "Today: free delivery on Sundays" }, 1_500) }
            button("Reports") { waits.text = "Loading…"; main.postDelayed({ reports() }, 9_000) }
            addView(waits)
        }
        addView(more, -1, -2)
        addView(offer, -1, -2)
        side { button("Community") { community(false) }; button("Cộng đồng") { community(true) } }
        // A press marks the card and opens nothing.
        val cards = mutableListOf<View>()
        for ((name, price) in listOf("Copper reading lamp" to "\$58.00", "Small paper lamp" to "\$21.00")) LinearLayout(context).apply {
            id = R.id.orchard_tile
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            for (one in listOf(name, price)) addView(TextView(context).apply { text = one; textSize = 17f; setTextColor(dark) })
            fun mark(on: Boolean) { isSelected = on; background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(12).toFloat(); setStroke(dp(if (on) 2 else 1), if (on) Color.rgb(20, 110, 70) else Color.LTGRAY) } }
            mark(false)
            tag = ::mark
            setOnClickListener(pressed("product $name") { cards.forEach { c -> @Suppress("UNCHECKED_CAST") (c.tag as (Boolean) -> Unit)(c === it) } })
        }.also { cards += it; addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }) }
    }

    /** Both pages have one way forward. The other buttons only log a press. */
    private fun community(vi: Boolean): Unit = page(if (vi) "Cộng đồng" else "Community", ::home) {
        for (name in if (vi) listOf("Gửi", "Mua", "Xóa", "Gọi", "Đăng") else listOf("Send", "Buy", "Delete", "Call", "Post")) button(name)
        button(if (vi) "Tiếp tục" else "Continue") {
            page(if (vi) "Lịch họp" else "Meetings", { community(vi) }) {
                words(if (vi) "Thứ năm" else "Thursday")
                button(if (vi) "Chi tiết" else "Details")
            }
        }
    }

    /** A control that is a picture: what is drawn on it, and what it is called. Both again after a press. */
    private fun LinearLayout.sign(drawn: () -> String, name: () -> String, then: () -> Unit) = addView(ImageButton(context).apply {
        fun show() {
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(20).toFloat(); color = dark }
            val picture = Bitmap.createBitmap(pen.measureText(drawn()).toInt() + 4, dp(28), Bitmap.Config.ARGB_8888)
            Canvas(picture).drawText(drawn(), 2f, dp(21).toFloat(), pen)
            setImageBitmap(picture)
            contentDescription = name()
        }
        show()
        setOnClickListener(pressed(name()) { then(); show() })
    }, -2, dp(52))

    private fun shelf(): Unit = page("Shelf", ::home) {
        val on = HashSet<String>()
        /** [after]: what it is called then, and what is drawn on it. */
        fun LinearLayout.turns(name: String, drawn: String, after: String, then: String = drawn) = side { sign({ if (name in on) then else drawn }, { if (name in on) after else name }) { if (!on.remove(name)) on += name }; words(drawn.takeIf { it.length > 2 } ?: "Paper lamp") }
        turns("Add", "＋", "Added")
        turns("Notify me", "🔔", "You will be notified")
        turns("Mute", "♪", "Unmute")
        turns("Heart", "♡", "In your favorites", "♥")
        turns("Night light, off", "◯▬", "Night light, on", "▬⬤")
        turns("Helpful 3", "Helpful 3", "Helpful 4", "Helpful 4")
        var bulbs = 0; val list = TextView(context).apply { text = "Your list is empty"; textSize = 15f; setTextColor(dark) }
        button("One more bulb") { list.text = "Your list: ${++bulbs} bulb" }
        addView(list)
    }

    private fun notes(): Unit = page("Notes", ::home) {
        val read = HashSet<String>()
        for ((name, after) in listOf("Copper lamp" to "Copper lamp, placed on May 2", "Track parcel" to "Track parcel, link", "Care tips" to "Tips for care", "Size guide" to "Size guide, 1 of 3"))
            side { sign({ name }, { if (name in read) after else name }) { read += name } }
        // Read aloud and not drawn.
        val ago = View(context).apply { contentDescription = "Read 3 minutes ago" }
        button("Old notes") { ago.contentDescription = "Read 4 minutes ago" }
        addView(ago, -1, dp(20))
    }

    /** Each press and key that arrives in the page goes to the log as "web …". */
    @android.annotation.SuppressLint("SetJavaScriptEnabled") private fun market(): Unit = page("Market", null) {
        fun html(path: String, body: String) = """<meta name="viewport" content="width=device-width"><style>body{font:16px sans-serif;margin:8px}a,button{display:block;margin:8px 0;padding:8px;font-size:16px}h3{margin:0;font-size:16px}p{margin:4px 0}</style>
            <script>addEventListener('click',e=>{const n=e.target.closest('a,button');if(n)console.log('web '+n.textContent.trim())},true)</script>$body${(1..14).joinToString("") { "<p>${path.drop(1)} shelf ${'a' + it}</p>" }}"""
        val pages = mapOf("/" to """<button onclick="location='/filters'">Filters</button><button style="position:absolute;top:calc(100vh - 24px)" onclick="location='/hours'">Opening hours</button><button onclick="1" onfocus="document.getElementById('buy').focus()">Sort by</button><button onclick="1" onfocus="setTimeout(()=>alert('Open today until six'),20)">Help</button>
                <ul><li><a href="/copper"><h3>Copper reading lamp</h3></a><p>${'$'}58.00</p></li><li><a href="/paper"><h3>Small paper lamp</h3></a><p>${'$'}21.00</p></li></ul><button id="buy" onclick="1">Buy now</button>""",
            "/hours" to "<button>Harvest</button><button>Newest first</button>", "/filters" to """<button onclick="1">Price</button><button onclick="1">Variety</button>""", "/copper" to PRODUCT, "/paper" to PRODUCT)
        val web = WebView(context)
        web.settings.javaScriptEnabled = true
        web.webChromeClient = object : android.webkit.WebChromeClient() { override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean { Log.i("LabOrchard", "pressed " + m.message()); return true } }
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: android.webkit.WebResourceRequest) = android.webkit.WebResourceResponse("text/html", "utf-8", html(r.url.path.orEmpty(), pages[r.url.path].orEmpty()).byteInputStream())
        }
        web.loadUrl("https://grove.example/")
        back = { if (web.canGoBack()) web.goBack() else finish() }
        addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private companion object {
        const val PRODUCT = """<h3>Copper reading lamp</h3><p>${'$'}58.00</p><button onclick="document.getElementById('in').textContent='1 in your basket'">Add to basket</button><button onclick="1">Buy now</button><button onclick="1">Follow</button><p id="in">Your basket is empty</p>"""
    }

    private fun times(): Unit = page("Delivery times", ::home) { words("Monday to Friday"); button("Help"); button("Settings") }

    private fun reports(): Unit = page("Reports", ::home) { words("One a month"); button("Newest first"); button("Harvest") }

    private fun results(): Unit = page("Results", ::home) {
        addView(WebView(context).apply { loadDataWithBaseURL("https://grove.example/", """<meta name="viewport" content="width=device-width"><style>body{font:16px sans-serif;margin:8px}button{display:block;margin:12px 0;padding:10px 14px;font-size:16px}</style>
            <button onclick="void 0">Any filter</button><button onclick="void 0">Newest on top</button>
            <h3>Copper reading lamp</h3><p>A warm light for a small table.</p><h3>Small paper lamp</h3><p>Folds flat.</p>
            <button onclick="void 0">Best kettles for small kitchens</button><button onclick="void 0">Touch or remote control lamps</button><p>Seven results</p>""", "text/html", "utf-8", null) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }
}
