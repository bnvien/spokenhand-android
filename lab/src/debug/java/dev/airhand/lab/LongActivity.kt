package dev.airhand.lab

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

/**
 * Debug only: a page of [screens] screens. --es kind list, web, box (a web page that scrolls in a part of itself), text, feed (fetches more at its end, for ever), pager (a feed inside a pager of the
 * same size) or still (nothing scrolls). [low]: it begins at its bottom. A finger that pulls it down at its top loads it anew, as feeds and
 * web pages do. Where it is and each loading stand in the log. Invented text, no network.
 */
class LongActivity : Activity() {
    private val kind get() = intent.getStringExtra("kind") ?: "list"
    private val screens get() = intent.getIntExtra("screens", 10)
    private fun tell(what: String) { Log.i("AirhandLabPage", what) }
    private fun line(n: Int) = TextView(this).apply { text = "Letter ${n + 1} from the harbor"; textSize = 20f; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(40, 0, 40, 0) }
    private val high by lazy { resources.displayMetrics.heightPixels / 10 }

    /** Passes every touch on and watches for the pull. */
    private inner class Pull(val page: View) : FrameLayout(this) {
        private var from = -1f
        init { addView(page, -1, -1) }
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> from = if (page.canScrollVertically(-1)) -1f else e.y
                MotionEvent.ACTION_MOVE -> if (from >= 0 && e.y - from > 150) { from = -1f; tell("loaded anew") }
            }
            super.dispatchTouchEvent(e)
            return true
        }
    }

    private fun View.watched() = apply { setOnScrollChangeListener { _, _, _, _, _ -> told(this) } }
    private fun told(page: View) {
        // Of a list View only guesses.
        fun more(way: Int) = (page as? ListView)?.canScrollList(way) ?: page.canScrollVertically(way)
        tell("place=${if (!more(-1)) "top" else if (!more(1)) "bottom" else "between"}")
    }

    private fun list(): ListView = ListView(this).apply {
        var rows = screens * 10
        val all = object : BaseAdapter() {
            override fun getCount() = rows
            override fun getItem(at: Int) = at
            override fun getItemId(at: Int) = at.toLong()
            override fun getView(at: Int, old: View?, parent: ViewGroup): View = line(at).apply { layoutParams = ViewGroup.LayoutParams(-1, high) }
        }
        adapter = all
        var coming = false
        setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: android.widget.AbsListView, state: Int) = Unit
            override fun onScroll(view: android.widget.AbsListView, first: Int, seen: Int, count: Int) {
                told(view)
                if (kind != "feed" || coming || first + seen < count - 2) return
                coming = true
                postDelayed({ rows += 20; all.notifyDataSetChanged(); coming = false }, 300)
            }
        })
        if (intent.getBooleanExtra("low", false)) post { setSelection(rows - 1) }
    }

    /** What a pager tells Android of itself. Its feed is as large as it is. */
    private inner class Pager : FrameLayout(this) {
        init { addView(list(), -1, -1) }
        override fun getAccessibilityClassName(): CharSequence = "androidx.viewpager.widget.ViewPager"
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isScrollable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
        override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) { tell("next tab"); return true }
            return super.performAccessibilityAction(action, args)
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val page = when (kind) {
            "web", "box" -> WebView(this).apply {
                settings.blockNetworkLoads = true
                settings.javaScriptEnabled = true
                val letters = "<div style='position:fixed;top:0;left:0;right:0;background:#eee'>Harbor mail</div><h1>Letters</h1>" + (1..screens * 10).joinToString("") { "<p style='height:8vh;margin:0 0 2vh'>Letter $it from the harbor</p>" }
                // The page tells where its own part is, which the view around it cannot know.
                webChromeClient = object : android.webkit.WebChromeClient() { override fun onConsoleMessage(said: android.webkit.ConsoleMessage) = true.also { tell(said.message()) } }
                if (kind == "web") watched()
                loadDataWithBaseURL(null, if (kind == "web") letters else "<body style='margin:0'><div id=box style='height:100vh;overflow-y:scroll'>$letters</div><script>box.onscroll=()=>" +
                    "console.log('place='+(box.scrollTop<1?'top':box.scrollTop+box.clientHeight>box.scrollHeight-2?'bottom':'between'))</script>", "text/html", "utf-8", null)
                if (intent.getBooleanExtra("low", false)) postDelayed({ if (kind == "web") pageDown(true) else evaluateJavascript("box.scrollTop=1e6", null) }, 1_200)
            }
            "text" -> ScrollView(this).apply {
                addView(column().apply { repeat(screens * 10) { addView(line(it), -1, high) } })
                watched()
                if (intent.getBooleanExtra("low", false)) post { scrollTo(0, 1_000_000) }
            }
            "pager" -> Pager()
            "still" -> column().apply { repeat(4) { addView(line(it), -1, high) } }
            else -> list()
        }
        setContentView(FrameLayout(this).apply { setPadding(0, 160, 0, 80); addView(if (kind == "pager") page else Pull(page), -1, -1) })
    }
}
