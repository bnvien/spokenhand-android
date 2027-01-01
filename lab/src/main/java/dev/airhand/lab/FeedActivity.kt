package dev.airhand.lab

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.*
import android.window.OnBackInvokedDispatcher
import org.json.JSONArray
import org.json.JSONObject

/**
 * A synthetic feed shaped like common social and video apps: a top tab pager (For you, Following) that pages
 * sideways, each page a vertical feed, one sideways carousel inside the first feed, a bottom bar and a floating
 * compose button. Fictional text only. Each finished movement is kept in shared_prefs/feed.xml for the checks.
 */
class FeedActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("feed", MODE_PRIVATE) }
    private val ink = Color.rgb(27, 40, 55)
    private val muted = Color.rgb(76, 94, 112)
    private val accent = Color.parseColor("#2E6B8F")
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private val tabs = listOf("For you", "Following")
    private lateinit var pager: Pager
    private lateinit var feeds: List<ScrollView>
    private lateinit var carousel: HorizontalScrollView
    private lateinit var tabButtons: List<Button>
    private lateinit var detail: LinearLayout
    private var opened: String? = null

    private fun posts(tab: String) = (1..14).map { n ->
        if (tab == "For you") Post("Post $n", AUTHORS[(n - 1) % AUTHORS.size], TOPICS[(n - 1) % TOPICS.size])
        else Post("Following $n", AUTHORS[(n + 2) % AUTHORS.size], "Update $n from someone you follow.")
    }

    private data class Post(val title: String, val author: String, val text: String)

    private fun surface(color: Int, radius: Int = 16) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }

    private fun log(view: String, direction: String, px: Int) {
        val events = JSONArray(prefs.getString("moves", "[]"))
            .put(JSONObject().put("view", view).put("dir", direction).put("px", px))
        val edit = prefs.edit().putString("moves", events.toString()).putString("tab", tabs[pager.page()])
        feeds.forEachIndexed { i, feed -> edit.putInt("scroll_" + i, feed.scrollY) }
        edit.putInt("carousel", carousel.scrollX).putString("opened", opened ?: "")
        check(edit.commit())
    }

    private fun state() {
        val edit = prefs.edit().putString("tab", tabs[pager.page()]).putString("opened", opened ?: "")
        feeds.forEachIndexed { i, feed -> edit.putInt("scroll_" + i, feed.scrollY) }
        check(edit.putInt("carousel", carousel.scrollX).commit())
    }

    /** One finished movement per gesture: changes are gathered until the view has been still for 300 ms. */
    private fun watch(view: View, name: () -> String, vertical: Boolean) {
        var start = -1
        var last = 0
        val flush = Runnable {
            val moved = last - start
            if (start >= 0 && moved != 0)
                log(name(), if (vertical) (if (moved > 0) "down" else "up") else (if (moved > 0) "right" else "left"), moved)
            start = -1
        }
        view.setOnScrollChangeListener { _, x, y, oldX, oldY ->
            if (start < 0) start = if (vertical) oldY else oldX
            last = if (vertical) y else x
            // Where it stands right now, in pages or clips, for the sideways check.
            if (!vertical) android.util.Log.i("LabGallery", "%s %.2f".format(java.util.Locale.US, name(), x.toFloat() / if (view === pager) view.width else dp(160)))
            view.removeCallbacks(flush)
            view.postDelayed(flush, 300)
        }
    }

    inner class Pager(context: Context) : HorizontalScrollView(context) {
        fun page() = if (width == 0) 0 else ((scrollX + width / 2) / width).coerceIn(0, tabs.size - 1)
        fun show(index: Int, smooth: Boolean = true) =
            if (smooth) smoothScrollTo(index * width, 0) else scrollTo(index * width, 0)
        // Pages snap like a tab pager: a drag or fling ends on the nearest page in its direction.
        override fun fling(velocityX: Int) = show((page() + if (velocityX > 0) 1 else -1).coerceIn(0, tabs.size - 1))
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val handled = super.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)
                post { if (scrollX % width != 0) show(page()) }
            return handled
        }
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            if (::tabButtons.isInitialized) tabButtons.forEachIndexed { i, b -> b.isSelected = i == page() }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Each launch starts a fresh record.
        if (state == null) check(prefs.edit().clear().commit())
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (opened != null) close() else finish()
        }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(242, 245, 249)) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(TextView(this).apply {
            text = "LOCAL  /  Feed"
            textSize = 13f
            setTextColor(accent)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(18), dp(8), dp(18), dp(4))
        })
        val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabButtons = tabs.mapIndexed { i, name ->
            Button(this).apply {
                text = name
                isAllCaps = false
                textSize = 16f
                stateListAnimator = null
                background = null
                setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
                    intArrayOf(accent, muted)))
                isSelected = i == 0
                setOnClickListener { pager.show(i) }
            }.also { tabRow.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        }
        column.addView(tabRow)
        pager = Pager(this).apply { isHorizontalScrollBarEnabled = false; contentDescription = "Feed pages" }
        val pages = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        feeds = tabs.map { tab -> feed(tab) }
        feeds.forEach { pages.addView(it, LinearLayout.LayoutParams(1, -1)) }
        pager.addView(pages, FrameLayout.LayoutParams(-2, -1))
        pager.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val w = r - l
            if (w > 0 && feeds[0].layoutParams.width != w) {
                feeds.forEach { it.layoutParams = LinearLayout.LayoutParams(w, -1) }
                pages.requestLayout()
                pager.post { pager.show(pager.page().coerceAtLeast(start("tab")), false) }
            }
        }
        column.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
        }
        for (name in listOf("Home", "Search", "Inbox", "Profile")) bar.addView(Button(this).apply {
            text = name
            isAllCaps = false
            textSize = 13f
            background = null
            stateListAnimator = null
            setTextColor(if (name == "Home") accent else muted)
            isSelected = name == "Home"
            setOnClickListener { log("bar", name.lowercase(), 0) }
        }, LinearLayout.LayoutParams(0, dp(56), 1f))
        column.addView(bar)
        root.addView(column)
        root.addView(Button(this).apply {
            text = "+"
            contentDescription = "Compose"
            textSize = 26f
            setTextColor(Color.WHITE)
            background = surface(accent, 28)
            stateListAnimator = null
            setOnClickListener { log("compose", "tap", 0) }
        }, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(20)
            bottomMargin = dp(76)
        })
        detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(242, 245, 249))
            visibility = View.GONE
            setPadding(dp(18), dp(18), dp(18), dp(18))
            isClickable = true
        }
        root.addView(detail, FrameLayout.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener { view, insets ->
            val pad = insets.getInsets(WindowInsets.Type.systemBars())
            view.setPadding(0, pad.top, 0, pad.bottom)
            insets
        }
        setContentView(root)
        // Optional starting points for the checks: a feed already moved down, or a post already open.
        // Movements are watched only from there on.
        root.post {
            if (state == null) {
                if (start("down") > 0) feeds[0].scrollTo(0, start("down") * feeds[0].height / 2)
                intent.getStringExtra("open")?.let { title -> show(posts("For you").first { it.title == title }) }
            }
            root.post {
                watch(pager, { "pager" }, false)
                feeds.forEachIndexed { i, feed -> watch(feed, { "feed:" + tabs[i] }, true) }
                watch(carousel, { "carousel" }, false)
                state()
            }
        }
    }

    private fun start(name: String) = intent.getIntExtra(name, 0)

    private fun feed(tab: String) = ScrollView(this).apply {
        contentDescription = "$tab feed"
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(96))
        }
        if (intent.getBooleanExtra("video", false)) {
            list.addView(EditText(context).apply {
                setText("Sample queue")
                isFocusable = false
            })
        }
        posts(tab).forEachIndexed { i, post ->
            list.addView(card(post), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            if (tab == "For you" && i == 1) list.addView(clips(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        addView(list)
    }

    private fun card(post: Post) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = surface(Color.WHITE)
        setPadding(dp(16), dp(12), dp(16), dp(14))
        isClickable = true
        isFocusable = true
        setOnClickListener { open(post) }
        addView(TextView(context).apply {
            text = post.title + " · " + post.author
            textSize = 15f
            setTextColor(ink)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        })
        addView(TextView(context).apply {
            text = post.text
            textSize = 15f
            setTextColor(muted)
            minLines = 3
            setPadding(0, dp(6), 0, 0)
        })
    }

    private fun clips() = HorizontalScrollView(this).apply {
        carousel = this
        contentDescription = "Clips"
        isHorizontalScrollBarEnabled = false
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (n in 1..8) row.addView(TextView(context).apply {
            text = "Clip $n"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = surface(Color.parseColor(if (n % 2 == 0) "#3F7F6E" else "#5A5F9E"))
            isClickable = true
            setOnClickListener { log("clip", "Clip $n", 0) }
        }, LinearLayout.LayoutParams(dp(150), dp(120)).apply { rightMargin = dp(10) })
        addView(row)
    }

    private fun open(post: Post) {
        show(post)
        log("post", "open", 0)
    }

    private fun show(post: Post) {
        opened = post.title
        detail.removeAllViews()
        detail.addView(Button(this).apply {
            text = "Back to Feed"
            isAllCaps = false
            textSize = 16f
            setTextColor(accent)
            background = surface(Color.WHITE)
            stateListAnimator = null
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(-1, -2))
        detail.addView(TextView(this).apply {
            text = post.title
            textSize = 28f
            isAccessibilityHeading = true
            setTextColor(ink)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(4), dp(10), dp(4), dp(6))
        })
        detail.addView(TextView(this).apply { text = post.author; textSize = 15f; setTextColor(muted) })
        detail.addView(TextView(this).apply { text = post.text; textSize = 17f; setTextColor(ink); setPadding(dp(4), dp(10), dp(4), 0) })
        detail.visibility = View.VISIBLE
        coveredFeed(true)
    }

    /** The open post covers the feed. As in a real app's new page, the covered feed leaves the accessibility tree. */
    private fun coveredFeed(covered: Boolean) {
        val root = detail.parent as ViewGroup
        for (i in 0 until root.childCount) root.getChildAt(i).takeIf { it !== detail }?.importantForAccessibility =
            if (covered) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun close() {
        opened = null
        detail.visibility = View.GONE
        coveredFeed(false)
        log("post", "back", 0)
    }

    private companion object {
        val AUTHORS = listOf("Juniper Vale", "Odin Marsh", "Pia Larkspur", "Rowan Teal", "Sky Bramble", "Wren Calloway")
        val TOPICS = listOf("Morning light over the reservoir path.", "Tried the new bread recipe again.",
            "The bike lane by the river is finally open.", "Three tips for a tidy desk.",
            "Rain all week, so here is a cozy reading list.", "Small garden, big tomatoes this year.",
            "Found an old map of the harbor.", "Practicing the same chord for an hour.")
    }
}
