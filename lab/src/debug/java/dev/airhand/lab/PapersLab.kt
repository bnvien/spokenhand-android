package dev.airhand.lab

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import android.widget.*

/** Debug only: long texts to read and copy exactly. --es page mail, list, plain, moving, web, drawn, crossing or guide. Invented content, no network. */
class PapersActivity : Activity() {
    private val space by lazy { (resources.displayMetrics.density * 16).toInt() }
    private fun paper(name: String) = assets.open("papers/$name").bufferedReader().use { it.readText() }
    private fun words(text: String, size: Float = 18f) = TextView(this).apply { this.text = text; textSize = size; setPadding(space, space / 2, space, space / 2) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        setContentView(FrameLayout(this).apply {
            setPadding(0, 3 * space, 0, 2 * space)
            addView(when (intent.getStringExtra("page")) {
                "list" -> rows(told = true, moving = false)
                "plain" -> rows(told = false, moving = false)
                "moving" -> rows(told = true, moving = true)
                "web" -> WebView(context).apply { settings.blockNetworkLoads = true; loadDataWithBaseURL(null, paper("page.html"), "text/html", "utf-8", null) }
                "drawn" -> Drawing(context)
                "crossing" -> crossing()
                "guide" -> rows(told = false, moving = false, paper = "guide.txt")
                else -> ScrollView(context).apply { addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    paper("letter.txt").split("\n\n").forEach { addView(words(it)) }
                    addView(Button(context).apply { text = "Reply" })
                }) }
            })
        })
    }

    /** [told]: whether a row says which one it is, as Android's own lists do and others do not. [moving]: new rows arrive above while it is read. */
    private fun rows(told: Boolean, moving: Boolean, paper: String = "list.txt"): ListView {
        val rows = paper(paper).split('\u001e').toMutableList()
        val list = object : ListView(this) {
            override fun onInitializeAccessibilityNodeInfoForItem(view: View, position: Int, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfoForItem(view, position, info)
                if (!told) info.collectionItemInfo = null
            }
        }
        val adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(at: Int) = rows[at]
            override fun getItemId(at: Int) = at.toLong()
            override fun getView(at: Int, old: View?, parent: ViewGroup): View {
                val row = old as? LinearLayout ?: LinearLayout(this@PapersActivity).apply { orientation = LinearLayout.VERTICAL; addView(words("", 20f)); addView(words("")) }
                rows[at].split('\t').forEachIndexed { i, text -> (row.getChildAt(i) as TextView).text = text }
                return row
            }
        }
        list.adapter = adapter
        if (moving) {
            fun more() { rows.addAll(3, List(5) { "New row ${rows.size + it}\tJust arrived" }); rows[8 + rows.size % 7] = "Changed\tin the meantime"; adapter.notifyDataSetChanged(); list.postDelayed(::more, 400) }
            list.setOnScrollListener(object : AbsListView.OnScrollListener {
                private var on = false
                override fun onScrollStateChanged(view: AbsListView, state: Int) { if (!on) { on = true; list.postDelayed(::more, 200) } }
                override fun onScroll(view: AbsListView, first: Int, seen: Int, all: Int) = Unit
            })
        }
        return list
    }

    /** A page that begins with a picture as large as the screen. Its title stands under it in the list, and in a small bar over the list once
     * the picture is scrolled away, as in many apps for travel. */
    private fun crossing() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val high = resources.displayMetrics.heightPixels * 72 / 100
        val bar = words("Ferry to Osterhaven", 16f).apply { visibility = View.GONE }
        val list = rows(told = false, moving = false, paper = "crossing.txt")
        val rows = list.adapter
        list.adapter = null
        list.addHeaderView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(View(context).apply { setBackgroundColor(0xFF3A6EA5.toInt()); contentDescription = null }, LinearLayout.LayoutParams(-1, high))
            addView(words("Ferry to Osterhaven", 30f))
            addView(words("January 6, 2027"))
        }, null, false)
        list.adapter = rows
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
            override fun onScroll(view: AbsListView, first: Int, seen: Int, all: Int) {
                val small = first > 0 || (view.getChildAt(0)?.top ?: 0) < -high * 2 / 3
                // The large title goes as the small one comes.
                (view.getChildAt(0) as? LinearLayout)?.takeIf { first == 0 }?.getChildAt(1)?.visibility = if (small) View.INVISIBLE else View.VISIBLE
                bar.visibility = if (small) View.VISIBLE else View.GONE
            }
        })
        addView(bar)
        addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** An app that draws its words and tells Android nothing. */
    private class Drawing(context: Context) : View(context) {
        private val paint = Paint().apply { textSize = 54f; isAntiAlias = true }
        override fun onDraw(canvas: Canvas) { canvas.drawText("Parcel 88 41 07", 60f, 200f, paint); canvas.drawText("arrives on Thursday", 60f, 290f, paint) }
    }
}

/** Debug only: fields to paste into. --es clip puts that text on the clipboard first, as the owner would by hand. */
class FormActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val space = (resources.displayMetrics.density * 16).toInt()
        // What a field holds goes to the lab's own trace, so that a run can be judged character for character.
        fun field(name: String, type: Int, start: String = "") = EditText(this).apply { hint = name; inputType = type; setText(start); maxLines = 6
            if (name != "Password") addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, from: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, from: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) = Trace.add(this@FormActivity, "Form", "draft", name, s.toString())
            }) }
        val several = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(space, 3 * space, space, space)
            if (intent.getBooleanExtra("direction", false)) {
                addView(field("Direction", InputType.TYPE_CLASS_TEXT, "East"))
                addView(Button(context).apply { text = "Arrow"; isAllCaps = false; setOnClickListener { text = "Pointing east" } })
                return@apply
            }
            addView(field("Note", several))
            addView(field("Answer", several, "Hi Ines,\n\nsee you.\nOle"))
            addView(field("Title", InputType.TYPE_CLASS_TEXT, "Boat: "))
            addView(field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        })
    }
    override fun onWindowFocusChanged(on: Boolean) {
        super.onWindowFocusChanged(on)
        if (on) intent.getStringExtra("clip")?.let { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", it)); intent.removeExtra("clip") }
    }
}
