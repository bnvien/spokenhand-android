package dev.airhand.lab

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Synthetic screens for the visual pairs test. Each pair has two sides, a and b, whose views, labels, sizes and
 * places are the same; only paint differs: a dot, an underline, a colour, an icon, a badge or a greyed look. No
 * cue is exposed to Accessibility. The ordinary screens (side "o") put the same state in words instead.
 * Fictional content only. No permissions, network, accounts or external intents.
 */
class PairsActivity : Activity() {
    private val ink = Color.rgb(27, 40, 55)
    private val muted = Color.rgb(96, 110, 126)
    private val accent = Color.rgb(40, 79, 162)
    private val green = Color.rgb(26, 140, 80)
    private val red = Color.rgb(200, 40, 40)
    private val grey = Color.rgb(200, 204, 210)
    private val marks = linkedMapOf<String, View>()
    private lateinit var scene: String
    private lateinit var side: String
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private val a get() = side == "a"
    private val ordinary get() = side == "o"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        scene = intent.getStringExtra("scene") ?: "mail-unread"
        side = intent.getStringExtra("side") ?: "a"
        require(side in setOf("a", "b", "o"))
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        build(page)
        setContentView(page)
        // Keep the system bars: hiding them makes Android cover the app with its full-screen notice.
        page.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.decorView.postDelayed({ saveMarks() }, 400)
    }

    /** Where each painted cue or icon is, in thousandths of the display, for TapAt answers. */
    private fun saveMarks() {
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") display?.getRealMetrics(metrics)
        val w = metrics.widthPixels; val h = metrics.heightPixels
        val boxes = JSONObject()
        for ((name, view) in marks) {
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            var box = listOf(at[0], at[1], at[0] + view.width, at[1] + view.height)
            val pin = view.tag
            if (pin is FloatArray) {
                // The pin's head, drawn at these fractions of the map.
                val x = at[0] + view.width * pin[0]; val y = at[1] + view.height * pin[1] - dp(22)
                box = listOf((x - dp(28)).toInt(), (y - dp(28)).toInt(), (x + dp(28)).toInt(), (y + dp(36)).toInt())
            }
            boxes.put(name, JSONArray(listOf(box[0] * 1000 / w, box[1] * 1000 / h, box[2] * 1000 / w, box[3] * 1000 / h)))
        }
        val out = JSONObject().put("display", JSONArray(listOf(w, h))).put("marks", boxes)
        val dir = checkNotNull(getExternalFilesDir("pairs")).also { it.mkdirs() }
        java.io.File(dir, "$scene-$side.json").writeText(out.toString())
    }

    // ---- Painted cues, never exposed to Accessibility ----

    private inner class Paint1(private val draw: (Canvas, Float, Float, Paint) -> Unit) : View(this@PairsActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onDraw(canvas: Canvas) { paint.reset(); paint.isAntiAlias = true; draw(canvas, width.toFloat(), height.toFloat(), paint) }
    }

    private fun dot(color: Int, size: Int = 12) = Paint1 { c, w, h, p ->
        p.color = color; c.drawCircle(w / 2, h / 2, minOf(w, h) / 2, p)
    }.also { it.layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(14); gravity = Gravity.CENTER_VERTICAL } }

    private fun badge(n: Int) = Paint1 { c, w, h, p ->
        if (n > 0) {
            p.color = red; c.drawCircle(w / 2, h / 2, minOf(w, h) / 2, p)
            p.color = Color.WHITE; p.textSize = h * .62f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
            c.drawText(n.toString(), w / 2, h / 2 - (p.descent() + p.ascent()) / 2, p)
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { gravity = Gravity.CENTER_VERTICAL } }

    private fun pill(on: Boolean) = Paint1 { c, w, h, p ->
        p.color = if (on) green else grey
        c.drawRoundRect(RectF(0f, 0f, w, h), h / 2, h / 2, p)
        p.color = Color.WHITE
        c.drawCircle(if (on) w - h / 2 else h / 2, h / 2, h / 2 - dp(3), p)
    }.also { it.layoutParams = LinearLayout.LayoutParams(dp(52), dp(30)).apply { gravity = Gravity.CENTER_VERTICAL } }

    private fun box(done: Boolean) = Paint1 { c, w, h, p ->
        val r = RectF(dp(2).toFloat(), dp(2).toFloat(), w - dp(2), h - dp(2))
        p.color = if (done) green else muted
        p.style = if (done) Paint.Style.FILL else Paint.Style.STROKE; p.strokeWidth = dp(2).toFloat()
        c.drawRoundRect(r, dp(4).toFloat(), dp(4).toFloat(), p)
        if (done) {
            p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = dp(3).toFloat()
            c.drawPath(Path().apply { moveTo(w * .25f, h * .52f); lineTo(w * .43f, h * .7f); lineTo(w * .76f, h * .32f) }, p)
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(14); gravity = Gravity.CENTER_VERTICAL } }

    /** An icon drawn as a glyph. Clickable, but with no label, as in many apps. Ordinary screens label it. */
    private fun icon(glyph: String, color: Int = ink, mark: String? = null, label: String? = null): View {
        val view = Paint1 { c, w, h, p ->
            p.color = color; p.textSize = h * .55f; p.textAlign = Paint.Align.CENTER
            c.drawText(glyph, w / 2, h / 2 - (p.descent() + p.ascent()) / 2, p)
        }
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        view.isClickable = true
        view.setOnClickListener { }
        if (label != null) view.contentDescription = label
        view.layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(18) }
        if (mark != null) marks[mark] = view
        return view
    }

    // ---- Plain parts ----

    private fun text(s: String, size: Float = 17f, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun bar(page: LinearLayout, title: String) {
        page.addView(text(title, 22f, Color.WHITE, true).apply {
            setBackgroundColor(accent); setPadding(dp(24), dp(22), dp(24), dp(22))
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun row(page: ViewGroup, lead: View?, title: String, sub: String? = null, end: View? = null,
                    bold: Boolean = false, tint: Int = Color.WHITE): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(14), dp(24), dp(14)); isClickable = true; setOnClickListener { }
            background = GradientDrawable().apply { setColor(tint); if (tint != Color.WHITE) setStroke(dp(2), accent) }
        }
        lead?.let { r.addView(it) }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(text(title, 18f, ink, bold))
        if (sub != null) words.addView(text(sub, 15f, muted))
        r.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        end?.let { r.addView(it) }
        page.addView(r, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), dp(3), dp(8), dp(3)) })
        return r
    }

    private fun button(page: ViewGroup, label: String, live: Boolean) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 18f
        setTextColor(if (live) Color.WHITE else Color.rgb(150, 156, 164))
        background = GradientDrawable().apply { setColor(if (live) accent else Color.rgb(226, 229, 233)); cornerRadius = dp(24).toFloat() }
        setOnClickListener { }
        page.addView(this, LinearLayout.LayoutParams(-1, dp(56)).apply { setMargins(dp(24), dp(18), dp(24), dp(8)) })
    }

    private fun tabs(page: LinearLayout, names: List<String>, current: Int) {
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        names.forEachIndexed { i, name ->
            val tab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; setOnClickListener { } }
            tab.addView(text(name, 18f, if (i == current) accent else muted).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(12)) }, LinearLayout.LayoutParams(-1, -2))
            tab.addView(View(this).apply { setBackgroundColor(if (i == current) accent else Color.TRANSPARENT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(-1, dp(4)))
            strip.addView(tab, LinearLayout.LayoutParams(0, -2, 1f))
        }
        page.addView(strip, LinearLayout.LayoutParams(-1, -2))
    }

    private fun note(page: LinearLayout, words: String, top: Int = 8) =
        page.addView(text(words, 15f, muted).apply { setPadding(dp(24), dp(top), dp(24), dp(4)) })

    /** The state in words, for the ordinary screens only. */
    private fun say(words: String) = if (ordinary) words else null

    private fun build(page: LinearLayout) {
        when (scene) {
            "mail-unread" -> {
                bar(page, "Lab Mail · Inbox")
                val unread = if (a) "Tess Park" else "Lee Wong"
                for ((who, what) in listOf("Ivy Chen" to "Workshop plans", "Jo Diaz" to "Order update", "Tess Park" to "Team lunch",
                        "Max Ortiz" to "Garden photos", "Lee Wong" to "Book club")) {
                    val on = who == unread
                    row(page, dot(if (on && !ordinary) accent else Color.TRANSPARENT), who,
                        if (ordinary && on) "$what · Unread" else what, bold = on)
                }
            }
            "chat-unread" -> {
                bar(page, "Lab Chat")
                val fresh = if (a) "Sam Reed" else "Kim Hale"
                for ((who, last) in listOf("Ari Lane" to "See you at six", "Sam Reed" to "Got the folder", "Sam Park" to "By the lake",
                        "Robin Cole" to "Thanks!", "Kim Hale" to "Call me later")) {
                    val on = who == fresh
                    row(page, null, who, if (ordinary && on) "$last · 1 new" else last, end = badge(if (on && !ordinary) 1 else 0), bold = on)
                }
            }
            "tabs-two" -> {
                bar(page, "Lab Mail")
                tabs(page, listOf("Inbox", "Sent"), if (a) 0 else 1)
                if (ordinary) note(page, "Showing Inbox")
                note(page, "No messages here", 40)
            }
            "tabs-three" -> {
                bar(page, "Lab Calendar")
                tabs(page, listOf("Day", "Week", "Month"), if (a) 0 else 1)
                if (ordinary) note(page, "Showing Day view")
                note(page, "Nothing planned", 40)
            }
            "toggle-airplane" -> {
                bar(page, "Quick settings")
                for (name in listOf("Airplane mode", "Flashlight", "Battery saver")) {
                    val on = name == "Airplane mode" && !a
                    if (ordinary) row(page, null, name, null, end = Switch(this).apply { isChecked = on; isClickable = false })
                    else row(page, null, name, null, end = pill(on))
                }
            }
            "toggle-reminders" -> {
                bar(page, "Lab Notes · Settings")
                for (name in listOf("Sync notes", "Reminders", "Dark theme")) {
                    val on = if (name == "Reminders") a else name == "Sync notes"
                    if (ordinary) row(page, null, name, null, end = Switch(this).apply { isChecked = on; isClickable = false })
                    else row(page, null, name, null, end = pill(on))
                }
            }
            "icon-share" -> {
                bar(page, "Lab Photos")
                page.addView(Paint1 { c, w, h, p -> p.color = Color.rgb(120, 170, 210); c.drawRect(0f, 0f, w, h, p)
                    p.color = Color.rgb(70, 130, 80); c.drawCircle(w * .3f, h * 1.1f, h * .6f, p); c.drawCircle(w * .75f, h * 1.2f, h * .7f, p)
                    p.color = Color.rgb(250, 210, 80); c.drawCircle(w * .8f, h * .25f, h * .1f, p) },
                    LinearLayout.LayoutParams(-1, 0, 1f))
                note(page, "Lakeside walk · June 4", 12)
                val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(16)) }
                val order = if (a) listOf("share", "edit", "delete") else listOf("delete", "edit", "share")
                val glyphs = mapOf("share" to "⤴", "edit" to "✎", "delete" to "🗑")
                for (name in order) strip.addView(icon(glyphs.getValue(name), mark = name, label = say(name.replaceFirstChar { it.uppercase() })))
                page.addView(strip, LinearLayout.LayoutParams(-1, -2))
            }
            "icon-star" -> {
                bar(page, "Lab Mail")
                val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(16), dp(12), 0) }
                head.addView(text("Workshop plans", 22f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                head.addView(icon(if (a) "☆" else "★", if (a) muted else Color.rgb(230, 170, 20), mark = "star",
                    label = say(if (a) "Not starred" else "Starred")))
                page.addView(head)
                note(page, "Ivy Chen", 0)
                page.addView(text("The workshop starts at 9 AM in Birch Hall. Bring a notebook.", 17f, ink).apply { setPadding(dp(24), dp(12), dp(24), 0) })
            }
            "icon-call" -> {
                bar(page, "Lab Contacts")
                page.addView(text("Ari Lane", 26f, ink, true).apply { setPadding(dp(24), dp(28), 0, dp(4)) })
                note(page, "Mobile · 555-0142", 0)
                val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(24), dp(12), 0, 0) }
                val order = if (a) listOf("voice", "video", "message") else listOf("video", "voice", "message")
                val glyphs = mapOf("voice" to "📞", "video" to "🎥", "message" to "💬")
                for (name in order) strip.addView(icon(glyphs.getValue(name), mark = name, label = say(when (name) {
                    "voice" -> "Voice call"; "video" -> "Video call"; else -> "Message" })))
                page.addView(strip)
            }
            "icon-play" -> {
                bar(page, "Lab Music")
                page.addView(Paint1 { c, w, h, p -> p.color = Color.rgb(104, 80, 158); c.drawRoundRect(RectF(w * .3f, h * .08f, w * .7f, h * .92f), 24f, 24f, p) },
                    LinearLayout.LayoutParams(-1, 0, 1f))
                page.addView(text("Morning Tide", 22f, ink, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
                page.addView(text("The Harbor Lights", 16f, muted).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
                val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(20)) }
                strip.addView(icon("⏮", mark = "previous", label = say("Previous")))
                strip.addView(icon(if (a) "⏸" else "▶", mark = "play", label = say(if (a) "Pause" else "Play")))
                strip.addView(icon("⏭", mark = "next", label = say("Next")))
                page.addView(strip, LinearLayout.LayoutParams(-1, -2))
            }
            "map-pin" -> {
                bar(page, "Lab Maps")
                val (fx, fy) = if (a) .22f to .3f else .74f to .72f
                val map = object : View(this) {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)
                    override fun onDraw(c: Canvas) {
                        val w = width.toFloat(); val h = height.toFloat()
                        p.color = Color.rgb(232, 236, 226); c.drawRect(0f, 0f, w, h, p)
                        p.color = Color.WHITE; p.strokeWidth = dp(10).toFloat()
                        for (i in 1..4) { c.drawLine(0f, h * i / 5, w, h * i / 5 + 40, p); c.drawLine(w * i / 5, 0f, w * i / 5 - 30, h, p) }
                        p.color = Color.rgb(170, 205, 230); c.drawCircle(w * .5f, h * .5f, h * .09f, p)
                        p.color = red; val x = w * fx; val y = h * fy
                        c.drawCircle(x, y - dp(22), dp(14).toFloat(), p)
                        c.drawPath(Path().apply { moveTo(x - dp(11), y - dp(14)); lineTo(x, y); lineTo(x + dp(11), y - dp(14)); close() }, p)
                        p.color = Color.WHITE; c.drawCircle(x, y - dp(22), dp(5).toFloat(), p)
                    }
                }
                map.contentDescription = "Map"
                map.tag = floatArrayOf(fx, fy)
                page.addView(map, LinearLayout.LayoutParams(-1, 0, 1f))
                marks["pin"] = map
                if (ordinary) note(page, if (a) "Pin: north-west of the lake" else "Pin: south-east of the lake")
            }
            "photo-grid" -> {
                bar(page, "Lab Photos · Album")
                val colours = listOf(Color.rgb(60, 120, 200), Color.rgb(90, 170, 90), Color.rgb(240, 190, 40), Color.rgb(140, 90, 170), Color.rgb(250, 140, 60), Color.rgb(90, 90, 100))
                val redAt = if (a) 1 else 4
                val grid = GridLayout(this).apply { columnCount = 3; setPadding(dp(16), dp(16), dp(16), 0) }
                for (i in 0 until 6) {
                    val colour = if (i == redAt) red else colours[i]
                    val tile = Paint1 { c, w, h, p -> p.color = colour; c.drawRoundRect(RectF(0f, 0f, w, h), 16f, 16f, p)
                        p.color = Color.argb(70, 255, 255, 255); c.drawCircle(w * .5f, h * .45f, h * .22f, p) }
                    tile.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    tile.isClickable = true; tile.setOnClickListener { }
                    tile.contentDescription = if (ordinary && i == redAt) "Photo, red" else "Photo"
                    grid.addView(tile, GridLayout.LayoutParams().apply { width = dp(200); height = dp(150); setMargins(dp(8), dp(8), dp(8), dp(8)) })
                }
                page.addView(grid)
            }
            "plan-highlight" -> {
                bar(page, "Lab Shop · Membership")
                val pick = if (a) "Plus" else "Pro"
                for ((name, price) in listOf("Basic" to "Free", "Plus" to "4 credits a month", "Pro" to "9 credits a month")) {
                    row(page, null, name, if (ordinary && name == pick) "$price · Highlighted" else price,
                        tint = if (name == pick && !ordinary) Color.rgb(228, 236, 252) else Color.WHITE)
                }
            }
            "song-playing" -> {
                bar(page, "Lab Music · Queue")
                val now = if (a) 1 else 3
                listOf("Morning Tide", "Paper Boats", "Lantern Road", "Quiet Harbor", "Slow River").forEachIndexed { i, song ->
                    row(page, dot(if (i == now && !ordinary) green else Color.TRANSPARENT), song,
                        if (ordinary && i == now) "The Harbor Lights · Now playing" else "The Harbor Lights",
                        tint = if (i == now && !ordinary) Color.rgb(232, 246, 238) else Color.WHITE)
                }
            }
            "badge-tabs" -> {
                bar(page, "Lab Chat")
                page.addView(text("Pick a section below", 17f, muted).apply { setPadding(dp(24), dp(40), dp(24), 0) }, LinearLayout.LayoutParams(-1, 0, 1f))
                val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.rgb(242, 244, 247)) }
                val hot = if (a) "Calls" else "Updates"
                for (name in listOf("Chats", "Calls", "Updates")) {
                    val tab = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                        isClickable = true; setOnClickListener { }; setPadding(0, dp(18), 0, dp(18)) }
                    tab.addView(text(if (ordinary && name == hot) "$name, 3 new" else name, 17f, ink))
                    tab.addView(badge(if (name == hot && !ordinary) 3 else 0).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) })
                    strip.addView(tab, LinearLayout.LayoutParams(0, -2, 1f))
                }
                page.addView(strip, LinearLayout.LayoutParams(-1, -2))
            }
            "folder-counts" -> {
                bar(page, "Lab Mail · Folders")
                val counts = if (a) listOf(2, 9, 1) else listOf(7, 1, 3)
                listOf("Inbox", "Work", "Travel").forEachIndexed { i, name ->
                    row(page, null, name, if (ordinary) counts[i].toString() + " unread" else null, end = badge(if (ordinary) 0 else counts[i]))
                }
            }
            "shop-greyed" -> {
                bar(page, "Lab Shop")
                page.addView(Paint1 { c, w, h, p -> p.color = Color.rgb(60, 110, 200); c.drawRoundRect(RectF(w * .4f, h * .2f, w * .56f, h * .85f), 20f, 20f, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = 18f; c.drawCircle(w * .58f, h * .5f, h * .14f, p) }, LinearLayout.LayoutParams(-1, 0, 1f))
                page.addView(text("Blue mug", 24f, ink, true).apply { setPadding(dp(24), dp(8), 0, 0) })
                note(page, "12 credits · 350 ml", 0)
                if (ordinary) note(page, "Out of stock", 0)
                button(page, "Add to cart", a && !ordinary)
            }
            "refresh-greyed" -> {
                bar(page, "Lab News")
                for ((title, from) in listOf("Harbor festival moves to Saturday" to "Town desk", "New bike lanes on Elm Street" to "City desk",
                        "Library opens a maker room" to "Culture desk")) row(page, null, title, from)
                val wait = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(16), 0, 0) }
                wait.addView(Paint1 { c, w, h, p -> if (!a) { p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = grey; c.drawCircle(w / 2, h / 2, w / 2 - 4, p)
                    p.color = accent; c.drawArc(RectF(4f, 4f, w - 4, h - 4), -90f, 250f, false, p) } },
                    LinearLayout.LayoutParams(dp(28), dp(28)))
                if (ordinary) wait.addView(text("  Refreshing…", 15f, muted))
                page.addView(wait)
                button(page, "Refresh", a && !ordinary)
            }
            "checklist" -> {
                bar(page, "Lab Notes · Today")
                val done = if (a) 2 else 1
                listOf("Buy milk", "Call the plumber", "Water the plants", "Pay rent").forEachIndexed { i, task ->
                    if (ordinary) row(page, null, task, null, end = CheckBox(this).apply { isChecked = i < done; isClickable = false })
                    else row(page, box(i < done), task)
                }
            }
            "calendar-dot" -> {
                bar(page, "Lab Calendar · March")
                val eventDay = if (a) 12 else 19
                val grid = GridLayout(this).apply { columnCount = 7; setPadding(dp(16), dp(12), dp(16), 0) }
                for (day in 1..28) {
                    val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        isClickable = true; setOnClickListener { }; setPadding(0, dp(8), 0, dp(4)) }
                    val labelled = ordinary && day == eventDay
                    cell.addView(text(if (labelled) "$day, 1 event" else day.toString(), if (labelled) 12f else 18f, ink).apply { gravity = Gravity.CENTER })
                    cell.addView(Paint1 { c, w, h, p -> if (day == eventDay && !ordinary) { p.color = red; c.drawCircle(w / 2, h / 2, minOf(w, h) / 2, p) } },
                        LinearLayout.LayoutParams(dp(8), dp(8)).apply { topMargin = dp(4) })
                    grid.addView(cell, GridLayout.LayoutParams().apply { width = dp(76); height = dp(64) })
                }
                page.addView(grid)
            }
            else -> error("Unknown scene")
        }
    }
}
