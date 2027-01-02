package dev.airhand.lab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The same swipe can turn a page or archive mail. Only some rows tell Android about their actions. */
class SwipeActivity : Activity() {
    private var page = 1
    private fun scene() = runCatching { intent.getStringExtra("scene") }.getOrNull() ?: "photos"

    private fun View.offer(move: AccessibilityAction, star: Boolean = false, use: () -> Unit) {
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(move)
                if (star) info.addAction(AccessibilityAction(R.id.star, "Add star"))
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (star && action == R.id.star) { host.isSelected = true; return true }
                if (action != move.id) return super.performAccessibilityAction(host, action, args)
                use()
                return true
            }
        }
    }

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

    /** Says "story down" or "story up" once for each way it goes, when it has gone for a while. */
    private fun ScrollView.tellsHeight() {
        var way = 0; var from = 0
        setOnScrollChangeListener { _, _, y, _, _ ->
            val now = Integer.signum(y - from)
            if (Math.abs(y - from) > 200) { from = y; if (now != way) { way = now; Log.i("LabSwipe", if (now > 0) "story down" else "story up") } }
        }
    }

    /** A side menu around a pager: a finger moving right opens it while the pager shows its first page, one moving left closes it. */
    private inner class Menu : FrameLayout(this) {
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private var x = 0f; private var y = 0f
        private val menu = ScrollView(context).apply {
            setBackgroundColor(Color.rgb(39, 53, 78)); visibility = GONE
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                repeat(24) { i -> addView(TextView(context).apply { text = "Collection ${i + 1}"; textSize = 20f; setTextColor(Color.WHITE); setPadding(40, 50, 40, 50); isClickable = true }, -1, -2) }
            })
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); if (menu.parent == null) post { addView(menu) } }
        private fun mine(d: Float) = if (menu.visibility == VISIBLE) d < 0 else d > 0 && getChildAt(0).scrollX == 0
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { x = e.x; y = e.y }
            val d = e.x - x
            return e.actionMasked == MotionEvent.ACTION_MOVE && Math.abs(d) > slop / 2 && Math.abs(d) > Math.abs(e.y - y) && mine(d)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val d = e.x - x
            if (e.actionMasked == MotionEvent.ACTION_UP && Math.abs(d) > width / 3 && mine(d)) {
                val open = menu.visibility != VISIBLE
                menu.visibility = if (open) VISIBLE else GONE
                getChildAt(0).visibility = if (open) INVISIBLE else VISIBLE
                Log.i("LabSwipe", if (open) "menu open" else "menu closed")
            }
            return true
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (scene() == "editor-bar" || scene() == "editor-swap") return setContentView(LinearLayout(this).apply {
            isFocusableInTouchMode = true
            setPadding(60, 130, 60, 130)
            val editor = android.widget.EditText(context).apply {
                id = R.id.shop_search
                hint = "Tìm tranh"
                isSingleLine = true
                visibility = View.GONE
            }
            val bar = if (scene() == "editor-bar") android.widget.Button(context).apply {
                text = "Tìm tranh"
                id = R.id.shop_search
            } else android.widget.EditText(context).apply { hint = "Bộ sưu tập" }
            bar.setOnClickListener {
                bar.visibility = View.GONE
                editor.visibility = View.VISIBLE
                editor.requestFocus()
            }
            addView(bar, -1, -2)
            addView(editor, -1, -2)
        })
        if (scene() == "album") return setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(60, 130, 60, 130)
            addView(android.widget.EditText(context).apply {
                id = R.id.shop_search
                hint = "Tìm tranh"
                isSingleLine = true
            })
            addView(FrameLayout(context).apply {
                contentDescription = "Bộ sưu tập"
                setOnClickListener { Log.i("LabSwipe", "album") }
                addView(TextView(context).apply { text = "Bộ sưu tập"; textSize = 22f })
                addView(android.widget.ImageButton(context).apply {
                    setImageResource(android.R.drawable.ic_menu_gallery)
                    setOnClickListener {
                        contentDescription = "Đã chọn"
                        setImageResource(android.R.drawable.checkbox_on_background)
                        Log.i("LabSwipe", "gallery")
                    }
                }, FrameLayout.LayoutParams(180, 180, android.view.Gravity.CENTER))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(android.widget.Button(context).apply {
                text = "Xóa tranh"
                setOnTouchListener(Pad { Log.i("LabSwipe", "swiped") })
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        if (scene().startsWith("drawer") || scene() == "feed") return drawer(scene() == "drawer-rtl")
        if (scene().startsWith("page-")) return setContentView(TextView(this).apply {
            val left = scene() == "page-left"
            text = "First page"; textSize = 30f; gravity = android.view.Gravity.CENTER
            offer(if (left) AccessibilityAction.ACTION_PAGE_LEFT else AccessibilityAction.ACTION_PAGE_RIGHT) {
                text = "Next page"
                Log.i("LabSwipe", "turned")
            }
            setOnTouchListener(Pad { Log.i("LabSwipe", "finger") })
        })
        // A pager around the feed it shows, both as large as the page. "stack-finger" offers no scroll action of its own,
        // "-offer" always offers both page actions and refuses the one that leads past an end.
        if (scene().startsWith("stack")) return setContentView((if (scene().startsWith("stack-menu")) Menu() else FrameLayout(this)).apply { addView(HorizontalScrollView(context).apply {
            val wide = resources.displayMetrics.widthPixels
            addView(LinearLayout(context).apply {
                for (name in listOf("Home story", "Friends story")) addView(ScrollView(context).apply {
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        repeat(24) { i -> addView(TextView(context).apply { text = "$name ${i + 1}"; textSize = 22f; setPadding(40, 90, 40, 90); isClickable = true }, -1, -2) }
                    })
                    tellsHeight()
                }, wide, -1)
            })
            var at = 0
            setOnScrollChangeListener { _, x, _, _, _ -> (if (x > wide / 2) 1 else 0).let { if (it != at) { at = it; Log.i("LabSwipe", "feed ${it + 1}") } } }
            if (scene() == "stack-finger") accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    for (a in listOf(AccessibilityAction.ACTION_SCROLL_FORWARD, AccessibilityAction.ACTION_SCROLL_BACKWARD, AccessibilityAction.ACTION_SCROLL_LEFT,
                        AccessibilityAction.ACTION_SCROLL_RIGHT, AccessibilityAction.ACTION_PAGE_LEFT, AccessibilityAction.ACTION_PAGE_RIGHT)) info.removeAction(a)
                }
            }
            if (scene().endsWith("-offer")) accessibilityDelegate = object : View.AccessibilityDelegate() {
                private val pages = listOf(AccessibilityAction.ACTION_PAGE_LEFT, AccessibilityAction.ACTION_PAGE_RIGHT)
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    pages.forEach(info::addAction)
                }
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    if (pages.none { it.id == action }) return super.performAccessibilityAction(host, action, args)
                    val next = if (action == pages[1].id) 1 else 0
                    if (next == at) { Log.i("LabSwipe", "refused"); return false }
                    smoothScrollTo(next * wide, 0)
                    return true
                }
            }
        }) })
        // As "twins-apart", with the list that moves up and down in front.
        if (scene() == "twins-apart-tall") return setContentView(FrameLayout(this).apply {
            addView(FrameLayout(context).apply { addView(HorizontalScrollView(context).apply {
                addView(View(context).apply { minimumWidth = resources.displayMetrics.widthPixels * 2 })
                setOnScrollChangeListener { _, _, _, _, _ -> Log.i("LabSwipe", "back moved") }
            }) })
            addView(FrameLayout(context).apply { addView(ScrollView(context).apply {
                addView(TextView(context).apply { text = (1..80).joinToString("\n\n") { "Older story $it" }; textSize = 22f })
                tellsHeight()
            }) })
        })
        // The same place, but no common parent: nothing tells which list is in front.
        if (scene() == "twins-apart") return setContentView(FrameLayout(this).apply {
            val wide = resources.displayMetrics.widthPixels
            addView(FrameLayout(context).apply { addView(ScrollView(context).apply {
                addView(View(context).apply { minimumHeight = wide * 4 })
                setOnTouchListener(Pad { Log.i("LabSwipe", "back moved") })
            }) })
            addView(FrameLayout(context).apply { addView(HorizontalScrollView(context).apply {
                addView(LinearLayout(context).apply {
                    for (name in listOf("First card", "Next card")) addView(TextView(context).apply { text = name; textSize = 28f; gravity = android.view.Gravity.CENTER }, wide, -1)
                })
                var at = 0
                setOnScrollChangeListener { _, x, _, _, _ -> (if (x > wide / 2) 1 else 0).let { if (it != at) { at = it; Log.i("LabSwipe", "feed ${it + 1}") } } }
            }) })
        })
        if (scene().startsWith("twins")) return setContentView(FrameLayout(this).apply {
            val metrics = resources.displayMetrics
            if (scene() == "twins-wide") addView(HorizontalScrollView(context).apply {
                contentDescription = "Cards"
                addView(View(context).apply { minimumWidth = metrics.widthPixels * 2 })
                setOnScrollChangeListener { _, _, _, _, _ -> Log.i("LabSwipe", "back moved") }
            }) else addView(ScrollView(context).apply {
                contentDescription = "Cards"
                addView(View(context).apply { minimumHeight = metrics.heightPixels * 2 })
                setOnTouchListener(Pad { Log.i("LabSwipe", "back moved") })
            })
            addView(HorizontalScrollView(context).apply {
                contentDescription = "Cards"
                addView(LinearLayout(context).apply {
                    for (name in listOf("First card", "Next card")) addView(TextView(context).apply {
                        text = name; textSize = 28f; gravity = android.view.Gravity.CENTER
                    }, metrics.widthPixels, -1)
                })
                setOnScrollChangeListener { _, x, _, _, _ -> if (x == width) Log.i("LabSwipe", "front moved") }
                setOnTouchListener(Pad { Log.i("LabSwipe", "finger") })
            })
        })
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 160, 0, 60) }
        val mail = scene().startsWith("mail")
        root.addView(TextView(this).apply { text = if (mail) "Inbox" else "Photos"; textSize = 24f; setPadding(40, 20, 40, 20) })
        if (mail) {
            val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            listOf("Ari Lane", "Jo Diaz", "Sam Park", "Sam Reed", "Lab Desk", "Kit Moss", "Uma Bell", "Lee Ford").forEach { name ->
                rows.addView(TextView(this).apply {
                    text = "$name, lab news"; textSize = 20f; setPadding(40, 60, 40, 60); isClickable = true
                    fun archive() { rows.removeView(this); Log.i("LabSwipe", "archived $name") }
                    when (scene()) {
                        "mail" -> offer(AccessibilityAction(R.id.row_action, "Delete"), star = true, use = ::archive)
                        "mail-dismiss" -> offer(AccessibilityAction.ACTION_DISMISS, use = ::archive)
                        "mail-quiet" -> isLongClickable = true
                    }
                    setOnTouchListener(Pad { archive() })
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

    /** A narrow column of links over a feed. The links take the finger, the gaps close the menu. */
    private fun drawer(rtl: Boolean) {
        val stack = FrameLayout(this)
        stack.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        fun page(menu: Boolean) = ScrollView(this).apply {
            setBackgroundColor(if (menu) Color.rgb(39, 53, 78) else Color.WHITE)
            val links = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            repeat(24) { i ->
                links.addView(TextView(context).apply {
                    text = if (menu) "Collection ${i + 1}" else "Post ${i + 1}"
                    setBackgroundColor(if (menu) Color.rgb(238, 245, 255) else Color.WHITE)
                    setTextColor(Color.DKGRAY)
                    textSize = 20f
                    gravity = android.view.Gravity.CENTER
                    isClickable = true
                    if (!menu) offer(AccessibilityAction(R.id.row_action, if (rtl) "Bookmark" else "Like")) { isSelected = !isSelected }
                    setOnTouchListener(Pad { Log.i("LabSwipe", "row moved") })
                }, LinearLayout.LayoutParams(-1, (resources.displayMetrics.density * 72).toInt()).apply {
                    val inset = if (menu) resources.displayMetrics.widthPixels / 4 else 0
                    if (rtl) leftMargin = inset else rightMargin = inset
                })
            }
            addView(links)
            if (menu) setOnTouchListener(Pad { way ->
                if (way == (if (rtl) 1 else -1)) {
                    stack.removeView(this)
                    stack.getChildAt(0).visibility = View.VISIBLE
                    Log.i("LabSwipe", "closed")
                }
            })
        }
        stack.addView(page(false))
        if (scene() != "feed") {
            stack.getChildAt(0).visibility = View.INVISIBLE
            stack.addView(page(true))
        }
        setContentView(stack)
    }
}
