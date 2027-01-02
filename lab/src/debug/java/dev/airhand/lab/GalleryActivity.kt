package dev.airhand.lab

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.*

/** Debug only: galleries that move sideways. Each logs where it stands ("LabGallery: pos 1.00", 0 is the first
 *  page) at every change, so a check can tell a whole photo from half of one. Invented content, no network. */
class GalleryActivity : Activity() {
    private val colors = listOf("#284FA2", "#1A8C50", "#C85A28", "#7A3FA0", "#B02A50", "#2A8A9A", "#8A7A20", "#505A6A")
    private var said = ""
    private fun pos(p: Float) { val now = "pos %.2f".format(java.util.Locale.US, p); if (now != said) { said = now; Log.i("LabGallery", now) } }
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    private fun photo(n: Int) = TextView(this).apply {
        text = "Photo $n"; textSize = 40f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(colors[(n - 1) % colors.size]))
    }

    /** Pages like the shop's: a vertical page holding a gallery that snaps. [item] and [width] in percent. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun web(width: Int = 100, item: Int = 100, height: Int = 360, rtl: Boolean = false) = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                m.message().removePrefix("pos ").toFloatOrNull()?.let(::pos); return true
            }
        }
        val slides = colors.indices.joinToString("") { i ->
            "<div class=s style='background:${colors[i]}'><button>Photo ${i + 1} of 8</button></div>" }
        val rows = (1..12).joinToString("") { "<p>Detail $it of this invented thing, with some words about it.</p>" }
        loadDataWithBaseURL(null, """<!doctype html><html${if (rtl) " dir=rtl" else ""}><meta name=viewport content="width=device-width,initial-scale=1">
<style>body{margin:0;font:18px sans-serif}.g{display:flex;overflow-x:auto;scroll-snap-type:x mandatory;width:$width%;height:${height}px;margin-inline-start:auto}
.s{flex:0 0 $item%;scroll-snap-align:start;height:100%;display:flex;align-items:center;justify-content:center}
.s button{font-size:30px;color:#fff;background:none;border:0;width:100%;height:100%}p{padding:0 16px}</style>
<p>Sample shop</p><div class=g>$slides</div><p id=n>1/8</p>$rows
<script>const g=document.querySelector('.g');g.addEventListener('scroll',()=>{const p=Math.abs(g.scrollLeft)/document.querySelector('.s').offsetWidth;
console.log('pos '+p.toFixed(3));document.getElementById('n').textContent=(Math.round(p)+1)+'/8'})</script></html>""", "text/html", "utf-8", null)
    }

    /** An app's own pager: pages of its width, settling on the nearest page or on the next one after a fling. */
    private inner class Pages(slider: Boolean = false, alike: Boolean = false, bare: Boolean = false, private val first: Int = 0) : HorizontalScrollView(this) {
        private val row = LinearLayout(context)
        init {
            isHorizontalScrollBarEnabled = false; contentDescription = "Photos"
            for (n in 1..8) row.addView(if (slider) FrameLayout(context).apply {
                addView(photo(n)); addView(SeekBar(context).apply { max = 100; progress = 50
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { Log.i("LabGallery", "slider moved") }
                        override fun onStartTrackingTouch(s: SeekBar) {}
                        override fun onStopTrackingTouch(s: SeekBar) {}
                    }) }, FrameLayout.LayoutParams(-1, dp(80), Gravity.CENTER))
            } else photo(n).apply { if (alike) text = if (bare && n > 1) "" else "Photo by Mara Quill" }, LinearLayout.LayoutParams(1, -1))
            addView(row, LayoutParams(-2, -1))
            addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ -> if (r > l && row.getChildAt(0).layoutParams.width != r - l) {
                for (i in 0 until row.childCount) row.getChildAt(i).layoutParams = LinearLayout.LayoutParams(r - l, -1); post { row.requestLayout(); if (first > 0) postDelayed({ scrollTo(first * width, 0) }, 300) } } }
        }
        private fun page() = if (width == 0) 0 else (scrollX + width / 2) / width
        private var from = 0
        override fun fling(v: Int) = smoothScrollTo((from + if (v > 0) 1 else -1).coerceIn(0, 7) * width, 0)
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_MOVE && scrollX % width == 0) from = page()
            val done = super.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP) post { if (scrollX % width != 0) smoothScrollTo(page() * width, 0) }
            return done
        }
        override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { super.onScrollChanged(l, t, ol, ot); if (width > 0) pos(l.toFloat() / width) }
    }

    /** A viewer that turns only on a fling, never on the distance, and offers no list. */
    private fun flings() = TextView(this).apply {
        var at = 1
        fun show() { text = "Photo $at"; setBackgroundColor(Color.parseColor(colors[at - 1])); pos(at - 1f) }
        textSize = 40f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); show()
        val seen = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
                at = (at + if (vx < 0) 1 else -1).coerceIn(1, 8); show(); return true }
        })
        setOnTouchListener { _, e -> seen.onTouchEvent(e) }
    }

    private fun pager(v: View): View? = if (v.javaClass.simpleName.contains("ViewPager")) v
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { pager(g.getChildAt(it)) } }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val scene = intent.getStringExtra("scene") ?: "web"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(60), 0, dp(30)) }
        val fill = LinearLayout.LayoutParams(-1, 0, 1f)
        when (scene) {
            "web" -> root.addView(web(), fill)
            "web-narrow" -> root.addView(web(width = 45), fill)
            "web-cards" -> root.addView(web(item = 85), fill)
            "web-low" -> root.addView(web(height = 110), fill)
            "web-rtl" -> root.addView(web(rtl = true), fill)
            "pager" -> root.addView(Pages(), fill)
            // Right to left, the first page is at the right end: position 7 here.
            "pager-rtl" -> root.addView(Pages().apply { layoutDirection = View.LAYOUT_DIRECTION_RTL; postDelayed({ scrollTo(7 * width, 0) }, 800) }, fill)
            "slider" -> root.addView(Pages(slider = true), fill)
            "fling" -> root.addView(flings(), fill)
            "calendar" -> root.addView(CalendarView(this).also { c -> c.setDate(1_797_990_000_000L)
                c.viewTreeObserver.addOnPreDrawListener { pager(c)?.takeIf { it.width > 0 }?.let { pos(it.scrollX.toFloat() / it.width) }; true } }, fill)
            // Every photo carries the same words, or with "-bare" none but the first. "-last" begins at the last one, "-film" has a playing film beside it.
            "alike", "alike-bare", "alike-last", "alike-film", "alike-film-last" -> root.addView(LinearLayout(this).apply {
                addView(Pages(alike = true, bare = "bare" in scene, first = if (scene.endsWith("last")) 7 else 0), LinearLayout.LayoutParams(0, -1, 2f))
                if ("film" in scene) addView(View(context).apply { contentDescription = "A film"; var n = 0
                    fun play() { setBackgroundColor(Color.HSVToColor(floatArrayOf(n++ * 47f % 360, .7f, .8f))); postDelayed({ play() }, 120) }
                    play() }, LinearLayout.LayoutParams(0, -1, 1f))
            }, fill)
            "split" -> root.addView(LinearLayout(this).apply {
                addView(ScrollView(context).apply { addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL
                    for (n in 1..20) addView(TextView(context).apply { text = "Row $n"; textSize = 20f; setPadding(30, 40, 30, 40); isClickable = true
                        setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) Log.i("LabGallery", "row touched"); false } }) }) },
                    LinearLayout.LayoutParams(0, -1, 1f))
                addView(Pages(), LinearLayout.LayoutParams(0, dp(260), 1f))
            }, fill)
        }
        setContentView(root)
    }
}
