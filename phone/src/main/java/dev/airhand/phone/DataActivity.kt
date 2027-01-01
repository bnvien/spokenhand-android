package dev.airhand.phone

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import dev.airhand.screenAvailable
import java.time.LocalDate

/** Setup › Export and import: what is in the file, what comes out of one, and a list for each of the three groups. [DataDesk] does the work. */
class DataActivity : Screen() {
    override val followsNight = true
    private val desk get() = phone.data

    private enum class Page { HOME, IMPORT }
    private var page = Page.HOME
    /** The group whose list is open, over [page]. */
    private var kind: DataKind? = null
    private val importing get() = page == Page.IMPORT
    /** Puts what the desk knows now on the page that is there. */
    private var show: () -> Unit = {}
    private var hears = false
    private val back = android.window.OnBackInvokedCallback { back() }

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        slides(fromLeft = false)
        title = TITLE
        if (state == null) desk.fresh()
        if (state?.getBoolean(IMPORTS) == true && desk.incoming != null) page = Page.IMPORT
        kind = state?.getString(KIND)?.let(DataKind::valueOf)?.takeIf { importing || desk.own != null }
        chose = state?.getBoolean(CHOSE) == true
        desk.changed = { if (!isDestroyed) changed() }
        fill()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(IMPORTS, importing)
        outState.putString(KIND, kind?.name)
        // What was unticked stays in the app's memory. Should Android close the app behind its own save dialog, only this is left.
        outState.putBoolean(CHOSE, desk.without.values.any { it.isNotEmpty() })
        super.onSaveInstanceState(outState)
    }
    private var chose = false

    override fun onResume() { super.onResume(); desk.look() }
    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus && desk.own?.talks == null) desk.look()
    }
    override fun onDestroy() {
        if (isFinishing) desk.leave()
        super.onDestroy()
    }

    private fun changed() {
        if (desk.work == null && (page == Page.HOME) == (desk.incoming != null)) {
            // A file is ready, or was done with.
            val deeper = desk.incoming != null
            kind = null
            return slide(deeper) { page = if (deeper) Page.IMPORT else Page.HOME; fill() }
        }
        show()
    }

    private fun back() {
        if (desk.work != null) return desk.cancel()
        if (kind != null) return slide(deeper = false) { kind = null; fill() }
        if (importing) { desk.forget(); return slide(deeper = false) { page = Page.HOME; fill() } }
        finish()
    }

    private fun fill() {
        val deep = importing || kind != null
        if (deep != hears) {
            if (deep) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back) else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
            hears = deep
        }
        val open = kind
        if (open != null) list(open) else if (importing) importPage() else home()
        show()
    }

    // ---- The two pages with the groups

    private fun rows(kind: DataKind): List<DataRow>? = if (importing) desk.incoming?.found?.rows(kind) else desk.own?.rows(kind)
    private fun without(kind: DataKind): MutableSet<String> = (if (importing) desk.incoming?.without else desk.without)?.get(kind) ?: mutableSetOf()
    private fun count(kind: DataKind) = rows(kind).orEmpty().count { it.free && it.id !in without(kind) }
    private val total get() = DataKind.entries.sumOf(::count)

    private fun home() {
        lateinit var state: LinearLayout
        lateinit var export: Button
        lateinit var choose: Button
        val groups = mutableListOf<() -> Unit>()
        column {
            setupHead(TITLE, ::back)
            state = stack().also { addView(it, -1, -2) }
            heading("Export")
            gap(10)
            addView(groups(groups), -1, -2)
            gap(12)
            export = main("Export", R.id.data_go) { ask(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(ZIP).putExtra(Intent.EXTRA_TITLE, "$APP_NAME ${LocalDate.now()}.zip"), OUT) }
            gap(10)
            label("Anyone who has the file can read it. Keep it in a safe place.", 14, quiet)
            gap(24)
            heading("Import")
            gap(10)
            choose = action("Choose file", raised, link) { ask(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(ZIP, "application/x-zip-compressed", "application/octet-stream")), IN) }
                .apply { id = R.id.data_choose }
            addView(choose, -1, -2)
        }
        show = {
            told(state)
            groups.forEach { it() }
            allow(export, desk.work == null && total > 0)
            allow(choose, desk.work == null)
        }
    }

    private fun importPage() {
        lateinit var state: LinearLayout
        lateinit var go: Button
        val groups = mutableListOf<() -> Unit>()
        column {
            setupHead("Import", ::back)
            label(desk.incoming?.name.orEmpty(), 14, quiet)
            gap(14)
            state = stack().also { addView(it, -1, -2) }
            addView(groups(groups), -1, -2)
            gap(12)
            go = main("", R.id.data_go) { if (screenAvailable()) desk.bring() }
            gap(10)
            label("What is on this phone stays. Nothing is replaced or deleted.", 14, quiet)
        }
        show = {
            told(state)
            groups.forEach { it() }
            val n = total
            go.text = if (n > 0) "Import $n" else "Nothing new".takeIf { DataKind.entries.none { k -> rows(k).orEmpty().any { it.free } } } ?: "Import"
            allow(go, desk.work == null && n > 0)
        }
    }

    private fun column(inside: LinearLayout.() -> Unit) = scrollPage().run { column().inside() }
    private fun LinearLayout.main(words: String, name: Int, press: () -> Unit) = action(words, sea, Color.WHITE) { if (desk.work == null) press() }.also { it.id = name; addView(it, -1, -2) }
    private fun allow(button: Button, on: Boolean) { button.isEnabled = on; button.alpha = if (on) 1f else PALE }

    /** What runs now, or how it ended. */
    private var shownWork: DataDesk.Work? = null
    private fun told(state: LinearLayout) {
        val work = desk.work
        // Android would switch the screen off and lock the phone, and then nothing can be read any more.
        if (work != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val bar = state.findViewById<ProgressBar>(R.id.data_progress)
        if (work != null && work === shownWork && bar != null) { bar.isIndeterminate = work.share == 0; bar.progress = work.share; return }
        shownWork = work
        state.removeAllViews()
        val note = desk.note
        if (work != null) state.addView(card().apply {
            subheading(work.words)
            gap(10)
            addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                id = R.id.data_progress
                isIndeterminate = work.share == 0
                progress = work.share
                progressTintList = ColorStateList.valueOf(link)
                indeterminateTintList = ColorStateList.valueOf(link)
            }, -1, dp(12))
            gap(10)
            addView(action("Cancel", paper, quiet) { desk.cancel() }.apply { id = R.id.data_cancel }, -1, -2)
        }, -1, -2)
        else if (note != null) state.addView(row().apply {
            id = R.id.data_note
            val tone = if (note.good) dark else ScreenTone.warning(night)
            background = surface(if (note.good) mint else 0x26FF9F1C, 14)
            clipToOutline = true
            if (!note.good) addView(View(context).apply { setBackgroundColor(tone) }, LinearLayout.LayoutParams(dp(5), -1))
            flex(stack().apply {
                setPadding(dp(14), dp(12), dp(14), dp(12))
                label(note.title, 16, tone, bold = true)
                gap(2)
                label(note.words, 14, if (note.good) quiet else tone)
            })
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, -1, -2)
        if (state.childCount > 0) {
            state.gap(16)
            var page = state.parent
            while (page != null && page !is android.widget.ScrollView) page = page.parent
            (page as? android.widget.ScrollView)?.smoothScrollTo(0, 0)
        }
    }

    /** One card with the three groups: a box for all of it, and the rest of the row opens its list. */
    private fun groups(fresh: MutableList<() -> Unit>) = stack().apply {
        background = surface(raised, 22)
        for ((i, group) in DataKind.entries.withIndex()) {
            if (i > 0) addView(View(context).apply { setBackgroundColor(ScreenTone.between(night)) }, -1, dp(1))
            val box = Box()
            lateinit var under: TextView
            val open = row().apply {
                id = R.id.data_group
                minimumHeight = dp(64)
                setPadding(0, dp(12), dp(14), dp(12))
                pressable(Color.TRANSPARENT, 14, shrink = false)
                isFocusable = true
                flex(stack().apply {
                    subheading(group.title)
                    gap(4)
                    under = label("", 14, quiet)
                })
                gap(8)
                addView(ImageView(context).apply { setImageResource(R.drawable.setup_next); imageTintList = ColorStateList.valueOf(quiet) }, dp(20), dp(20))
                setOnClickListener { if (desk.work == null && !rows(group).isNullOrEmpty() && hasWindowFocus() && screenAvailable()) slide(deeper = true) { kind = group; fill() } }
                says("open")
            }
            val line = row().apply { addView(box.view, LinearLayout.LayoutParams(dp(54), -1)); flex(open) }
            addView(line, -1, -2)
            fresh += {
                val all = rows(group)
                val free = all.orEmpty().count { it.free }
                val on = count(group)
                box.set(group.title, if (on == 0) Mark.NONE else if (on == free) Mark.ALL else Mark.SOME, free > 0 && desk.work == null) { turn(group); show() }
                under.text = if (all == null) (if (desk.own == null) "…" else "Can’t be read right now") else if (all.isEmpty()) "None" else if (!importing) (if (on == free) "All $free" else if (on > 0) "$on of $free" else "None") else {
                    val here = all.size - free
                    if (free > 0) "$free new" + if (here > 0) ", $here ${rest(all)}" else "" else rest(all).let { why -> if (why.startsWith("can")) why.replaceFirstChar(Char::uppercase) else "All $why" }
                }
                line.alpha = if (free == 0 && all != null) PALE else 1f
            }
        }
    }
    /** Why these cannot be ticked, if it is one reason. */
    private fun rest(all: List<DataRow>) = all.filter { !it.free }.map { it.state }.distinct().singleOrNull()?.words?.replaceFirstChar(Char::lowercase)?.replace("memory is off", "left out, Memory is off") ?: "not added"

    private fun turn(group: DataKind) {
        val free = rows(group).orEmpty().filter { it.free }.map { it.id }
        without(group).run { if (none { it in free }) addAll(free) else clear() }
    }

    // ---- One list

    private fun list(group: DataKind) {
        val all = TextView(this).apply {
            id = R.id.data_all
            textSize = 15f
            setTextColor(link)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(14), 0, dp(14), 0)
            pressable(Color.TRANSPARENT, 14)
            isFocusable = true
            says("press")
            setOnClickListener { turn(group); show() }
        }
        val rows = Rows(group)
        val list = ListView(this).apply {
            id = R.id.data_list
            adapter = rows
            divider = null
            itemsCanFocus = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            selector = android.graphics.drawable.ColorDrawable(0)
        }
        val root = stack().apply {
            setBackgroundColor(paper)
            addView(row().apply {
                addView(ImageButton(context).apply {
                    setImageResource(R.drawable.setup_back)
                    imageTintList = ColorStateList.valueOf(link)
                    pressable(raised, 24)
                    contentDescription = "Back"
                    setOnClickListener { back() }
                }, dp(48), dp(48))
                gap(14)
                flex(stack().apply { label(group.title, 23, bold = true).isAccessibilityHeading = true })
            }, -1, -2)
            addView(all, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            setOnApplyWindowInsetsListener { v, insets ->
                val size = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val edge = maxOf(dp(16), (resources.displayMetrics.widthPixels - size.left - size.right - dp(520)) / 2)
                v.setPadding(size.left + edge, size.top + dp(20), size.right + edge, size.bottom)
                insets
            }
        }
        setContentView(root)
        show = {
            rows.now = rows(group).orEmpty()
            val free = rows.now.filter { it.free }
            all.visibility = if (free.isEmpty()) View.INVISIBLE else View.VISIBLE
            all.text = if (free.all { it.id !in without(group) }) "None" else "All"
            rows.notifyDataSetChanged()
        }
    }

    private inner class Rows(private val group: DataKind) : BaseAdapter() {
        var now: List<DataRow> = emptyList()
        override fun getCount() = now.size
        override fun getItem(place: Int) = now[place]
        override fun getItemId(place: Int) = place.toLong()
        override fun getView(place: Int, old: View?, parent: ViewGroup): View {
            val parts = old?.tag as Parts? ?: Parts()
            val item = now[place]
            parts.line.visibility = if (place == 0) View.GONE else View.VISIBLE
            val (top, low) = (if (place == 0) dp(22).toFloat() else 0f) to if (place == count - 1) dp(22).toFloat() else 0f
            parts.card.background = GradientDrawable().apply { setColor(raised); cornerRadii = floatArrayOf(top, top, top, top, low, low, low, low) }
            parts.card.alpha = if (item.free) 1f else PALE
            val turn = { without(group).let { if (!it.remove(item.id)) it += item.id }; show() }
            parts.box.set(item.title, if (item.free && item.id !in without(group)) Mark.ALL else Mark.NONE, item.free, turn)
            parts.name.text = item.title
            parts.under.text = item.detail
            parts.words.setOnClickListener { if (item.free) turn() }
            parts.words.isClickable = item.free
            return parts.view
        }
    }
    private inner class Parts {
        val box = Box()
        val line = View(this@DataActivity).apply { setBackgroundColor(ScreenTone.between(night)) }
        lateinit var name: TextView
        lateinit var under: TextView
        val words = stack().apply {
            minimumHeight = dp(60)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), dp(14), dp(12))
            pressable(Color.TRANSPARENT, 14, shrink = false)
            name = subheading("").apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
            gap(4)
            under = label("", 14, quiet)
        }
        val card = row().apply { addView(box.view, LinearLayout.LayoutParams(dp(54), -1)); flex(words) }
        val view = stack().apply { id = R.id.data_row; addView(line, -1, dp(1)); addView(card, -1, -2); tag = this@Parts }
    }

    private enum class Mark { NONE, SOME, ALL }
    /** The square that ticks a row or a whole group. */
    private inner class Box {
        private var mark = Mark.NONE
        private val face = ImageView(this@DataActivity).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        val view = FrameLayout(this@DataActivity).apply {
            id = R.id.data_box
            minimumHeight = dp(48)
            addView(face, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.CheckBox"
                    info.isCheckable = true
                    // The newer call is not there on Android 15.
                    @Suppress("DEPRECATION")
                    info.isChecked = mark == Mark.ALL
                    if (mark == Mark.SOME) info.stateDescription = "Partly ticked"
                }
            }
        }

        fun set(name: String, now: Mark, on: Boolean, press: () -> Unit) {
            mark = now
            view.contentDescription = name
            view.isEnabled = on
            view.setOnClickListener { press() }
            view.isClickable = on
            face.background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); if (now == Mark.NONE) setStroke(dp(2), ScreenTone.line(night)) else setColor(link) }
            face.imageTintList = ColorStateList.valueOf(if (night) paper else Color.WHITE)
            face.setImageResource(when (now) { Mark.ALL -> R.drawable.setup_check; Mark.SOME -> R.drawable.setup_some; Mark.NONE -> 0 })
        }
    }

    // ---- Android's own dialogs

    @Suppress("DEPRECATION")
    private fun ask(what: Intent, code: Int) {
        if (!hasWindowFocus() || !screenAvailable()) return
        try { startActivityForResult(what.addCategory(Intent.CATEGORY_OPENABLE), code) }
        catch (_: ActivityNotFoundException) { desk.note = DataDesk.Note("Couldn’t open the files", "This phone has no app for that."); show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        val uri = data?.data?.takeIf { result == Activity.RESULT_OK } ?: return
        when (code) {
            IN -> desk.open(uri)
            // Closed behind the dialog, the app no longer knows what was unticked. It does not guess.
            OUT -> if (chose && desk.without.values.all { it.isEmpty() }) desk.lost(uri) else desk.export(uri)
        }
    }

    internal companion object {
        const val TITLE = "Export and import"
        private const val ZIP = "application/zip"
        private const val OUT = 1
        private const val IN = 2
        private const val PALE = .55f
        private const val IMPORTS = "import"
        private const val KIND = "kind"
        private const val CHOSE = "chose"
    }
}
