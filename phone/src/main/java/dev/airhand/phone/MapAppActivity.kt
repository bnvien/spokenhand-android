package dev.airhand.phone

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import dev.airhand.screenAvailable
import java.util.concurrent.Executors

/**
 * Setup › Skills › App maps: which apps are mapped, and the ticks that map or update them. A new map counts at once. What a run has to
 * tell stands on a card above the list until the owner taps OK, also after a restart. An arrow opens the map of one app, to read or to delete.
 */
class MapAppActivity : Screen() {
    override val followsNight = true
    private val worker = Executors.newSingleThreadExecutor()
    private var all: List<MapPages.Choice> = emptyList()
    /** The card's notes as a list, headings as words, and apps. */
    private var shown: List<Any> = emptyList()
    private val ticked = mutableSetOf<String>()
    private var words = ""
    /** The map that is open above the list. The list stays as it is meanwhile. */
    private var opened: AppMap? = null
    private lateinit var front: View
    private lateinit var find: EditText
    private var done: View? = null
    private lateinit var cost: TextView
    private lateinit var start: TextView
    private val back = android.window.OnBackInvokedCallback { close() }

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        slides(fromLeft = false)
        words = state?.getString(WORDS).orEmpty()
        ticked += state?.getStringArrayList(TICKED).orEmpty()
        build()
        kept(state?.getString(OPENED))?.let(::show)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(WORDS, words)
        outState.putStringArrayList(TICKED, ArrayList(ticked))
        outState.putString(OPENED, opened?.app)
        super.onSaveInstanceState(outState)
    }

    /** The maps may be others now, and the apps newer. */
    override fun onResume() {
        super.onResume()
        opened?.let { map -> val now = AppMaps.now(map); if (now == null) close() else if (now !== map) show(now) }
        load()
    }

    /** The message of a run was there to be read once. A fold keeps it. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) { intent.removeExtra(MAPPED); done?.visibility = View.GONE }
    }

    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
    private fun ready() = hasWindowFocus() && screenAvailable() && !isFinishing && front.translationX == 0f
    private fun kept(app: String?) = AppMaps.kept.firstOrNull { it.app == app }

    // ---- The list

    private val rows = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(place: Int) = shown[place]
        override fun getItemId(place: Int) = place.toLong()
        override fun getViewTypeCount() = 3
        override fun getItemViewType(place: Int) = when (shown[place]) { is MapPages.Choice -> 0; is String -> 1; else -> 2 }
        override fun getView(place: Int, old: View?, parent: ViewGroup): View = when (val item = shown[place]) {
            is MapPages.Choice -> (old as? Row ?: Row()).apply { fill(item, first = shown[place - 1] is String, last = shown.getOrNull(place + 1) !is MapPages.Choice) }
            is String -> heading(item)
            else -> notes()
        }
    }

    /** One app: a box to tick, and an arrow to its map. */
    private inner class Row : LinearLayout(this@MapAppActivity) {
        private lateinit var choice: MapPages.Choice
        private val line = View(context).apply { setBackgroundColor(ScreenTone.between(night)) }
        private val tick = ImageView(context).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            imageTintList = ColorStateList.valueOf(raised)
        }
        private val words = stack()
        private val name = words.subheading("")
        private val under = words.label("", 14, quiet)
        private val box = row().apply {
            id = R.id.map_app
            minimumHeight = dp(54)
            setPadding(dp(14), dp(8), dp(6), dp(8))
            addView(tick, dp(24), dp(24))
            gap(12)
            flex(words)
            isFocusable = true
            setOnClickListener { tick(choice) }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.CheckBox"
                    info.isCheckable = true
                    @Suppress("DEPRECATION")
                    info.isChecked = choice.app in ticked
                }
            }
        }
        private val arrow = ImageButton(context).apply {
            id = R.id.map_open
            setImageResource(R.drawable.setup_next)
            imageTintList = ColorStateList.valueOf(link)
            pressable(Color.TRANSPARENT, 24)
            setOnClickListener { if (ready()) kept(choice.app)?.let { slide(deeper = true) { show(it) } } }
        }

        init {
            orientation = VERTICAL
            addView(line, -1, dp(1))
            addView(row().apply { flex(box); addView(arrow, dp(48), -1) }, -1, -2)
        }

        fun fill(item: MapPages.Choice, first: Boolean, last: Boolean) {
            choice = item
            val state = MapPages.state(item.mapped, item.pages, item.updated, MapPages.day(item.ran, false, ::near))
            name.text = item.label
            under.text = state
            under.visibility = if (state.isEmpty()) GONE else VISIBLE
            box.contentDescription = listOf(item.label, state.replace(" · ", ", ")).filter { it.isNotEmpty() }.joinToString(", ")
            arrow.contentDescription = "Map of ${item.label}"
            arrow.visibility = if (item.pages > 0) VISIBLE else INVISIBLE
            val on = item.app in ticked
            tick.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; if (on) setColor(link) else setStroke(dp(2), ScreenTone.line(night)) }
            tick.setImageResource(if (on) R.drawable.setup_check else 0)
            line.visibility = if (first) GONE else VISIBLE
            val top = if (first) dp(22).toFloat() else 0f
            val low = if (last) dp(22).toFloat() else 0f
            background = GradientDrawable().apply { setColor(raised); cornerRadii = floatArrayOf(top, top, top, top, low, low, low, low) }
        }
    }

    private fun heading(words: String) = row().apply {
        minimumHeight = dp(52)
        setPadding(dp(6), dp(8), dp(6), 0)
        flex(stack().apply { subheading(words).isAccessibilityHeading = true })
        val updated = shown.filterIsInstance<MapPages.Choice>().filter { it.mapped && it.updated && it.readable }
        if (words == MapPages.MAPPED && updated.isNotEmpty()) addView(quietly(MapPages.UPDATED) { ticked += updated.map { it.app }; fresh() }.apply { id = R.id.map_updated }, -2, -2)
    }

    /** A button without a surface. */
    private fun quietly(words: String, act: () -> Unit) = action(words, Color.TRANSPARENT, link) { if (ready()) act() }.apply { textSize = 14f; minHeight = dp(48); minimumHeight = dp(48); setPadding(dp(10), 0, dp(10), 0) }

    /** What the last runs have to tell, an app on each card, with one OK for all. */
    private fun notes() = stack().apply {
        val notes = phone.maps.shelf()?.notes.orEmpty()
        for (note in notes) {
            addView(stack().apply {
                background = surface(solid, 22)
                // OK has room enough of its own.
                setPadding(dp(16), dp(14), dp(6), if (note === notes.last()) 0 else dp(14))
                addView(stack().apply {
                    id = R.id.map_note
                    isScreenReaderFocusable = true
                    subheading(note.title)
                    for ((line, stopped) in note.lines) { gap(6); label(line, 14, if (stopped) red else ScreenTone.warning(night)) }
                }, LinearLayout.LayoutParams(-1, -2).apply { marginEnd = dp(10) })
                if (note === notes.last()) addView(quietly("OK", ::told).apply { id = R.id.map_ok }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
            }, -1, -2)
            gap(12)
        }
    }

    private fun told() { if (runCatching { phone.maps.told() }.isSuccess) fresh() else sheet(MapPages.TITLE, "Couldn’t save. Try again.", null, null, link) {} }

    private fun build() {
        title = MapPages.TITLE
        find = field("Search apps", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
            id = R.id.map_find
            background = surface(raised, 26).apply { setStroke(dp(1), ScreenTone.line(night)) }
            setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(R.drawable.chat_search)?.mutate()?.apply { setTint(quiet); setBounds(0, 0, dp(20), dp(20)) }, null, null, null)
            compoundDrawablePadding = dp(10)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setText(words)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { words = s.toString(); fresh() }
            })
        }
        val list = ListView(this).apply {
            id = R.id.map_apps
            adapter = rows
            divider = null
            itemsCanFocus = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }
        front = framed().apply {
            val mapped = intent.getIntExtra(MAPPED, 0)
            if (mapped > 0) addView(message(MapPages.done(mapped)).also { done = it }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
            addView(find, -1, -2)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            gap(10)
            cost = label("", 14, quiet).apply { id = R.id.map_cost; gravity = Gravity.CENTER_HORIZONTAL }
            gap(10)
            start = action("", sea, Color.WHITE) { if (ready()) begin(chosen().map { it to kept(it.app) }) }.apply { id = R.id.map_start }
            addView(start, -1, -2)
        }
        setContentView(front)
        fresh()
    }

    /** Good news, and nothing to press: blue among the green, with square corners and a bar at its beginning. */
    private fun message(words: String) = TextView(this).apply {
        text = words
        textSize = SUBHEADING.toFloat()
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(Color.parseColor(if (night) "#CFE7FF" else "#0B3F73"))
        id = R.id.map_done
        background = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(Color.parseColor(if (night) "#4AA8FF" else "#1B7FE0")),
            android.graphics.drawable.ColorDrawable(Color.parseColor(if (night) "#18303E" else "#CFE6F4")))).apply { setLayerInsetStart(1, dp(5)) }
        setPadding(dp(21), dp(13), dp(16), dp(13))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun load() {
        if (worker.isShutdown) return
        worker.execute {
            val found = MapPages.installed(this)
            runOnUiThread { if (!isDestroyed) { all = found; fresh() } }
        }
    }

    private fun fresh() {
        val notes = phone.maps.shelf()?.notes.orEmpty()
        // While there is something to read, that comes first and nothing is searched.
        find.visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
        shown = listOfNotNull(notes.takeIf { it.isNotEmpty() }) + MapPages.sections(MapPages.found(all, if (notes.isEmpty()) words else ""))
        rows.notifyDataSetChanged()
        val apps = chosen()
        cost.text = MapPages.estimate(apps.size)
        start.text = MapPages.button(apps)
        start.isEnabled = apps.isNotEmpty()
        start.alpha = if (apps.isEmpty()) .45f else 1f
    }

    /** Those that are ticked, in the order of the list, also while the search hides them. */
    private fun chosen() = all.filter { it.app in ticked && it.readable }

    private fun tick(choice: MapPages.Choice) {
        if (!ready()) return
        if (!choice.readable) return sheet(choice.label, if (choice.entry.activity.isEmpty()) MapPages.GONE else MapPages.UNREADABLE, null, null, link) {}
        if (!ticked.remove(choice.app)) ticked += choice.app
        fresh()
    }

    private fun near(at: Long) = ListDate.near(at, always = false, time = ::clock)

    // ---- One map

    private fun show(map: AppMap) {
        if (opened == null) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        opened = map
        title = map.title
        val pages = map.pages
        val installed = MapFacts.version(this, map.app.substringBefore('/'))
        scrollPage().column().apply {
            setupHead(map.title, ::close)
            label(MapPages.state(pages.mapped, pages.pages.size, pages.updated(installed), MapPages.day(pages.ran, true, ::near)), 14, quiet).id = R.id.map_state
            gap(12)
            addView(card().apply {
                for ((i, part) in (listOfNotNull(map.ways.ifEmpty { null }?.let { MapText.Shown(it, null) }) + MapText.shown(pages, installed)).withIndex()) {
                    if (i > 0) gap(16)
                    val (words, name) = MapPages.part(part)
                    label("", 15, if (part.version == null) dark else ScreenTone.faint(night)).apply {
                        id = R.id.map_part
                        setLineSpacing(0f, 1.2f)
                        text = SpannableString(words).apply { setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, name, 0) }
                    }
                }
            }, -1, -2)
            gap(14)
            addView(action("Delete", solid, link) { if (ready()) delete(map) }.apply { id = R.id.map_delete }, -1, -2)
        }
    }

    private fun delete(map: AppMap) = sheet("Delete this map?", null, null, "Delete", red) {
        if (runCatching { phone.maps.delete(map.app, map.name.takeIf { map.own == null }) }.isSuccess) { close(); load() }
            else sheet(map.title, "Couldn’t delete. Try again.", null, null, link) {}
    }

    private fun close() {
        opened ?: return
        opened = null
        title = MapPages.TITLE
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        slide(deeper = false) {
            setContentView(front)
            front.requestApplyInsets()
        }
    }

    /** The page with its head, as wide as the others of Setup, for a list that scrolls by itself. */
    private fun framed() = stack().apply {
        setBackgroundColor(paper)
        setupHead(MapPages.TITLE, ::finish)
        setOnApplyWindowInsetsListener { v, insets ->
            val size = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            val edge = maxOf(dp(16), (resources.displayMetrics.widthPixels - size.left - size.right - dp(520)) / 2)
            v.setPadding(size.left + edge, size.top + dp(20), size.right + edge, size.bottom + dp(8))
            insets
        }
    }

    internal companion object {
        private const val MAPPED = "mapped"
        /** The page after a run that has mapped so many apps. */
        fun after(from: android.content.Context, mapped: Int) = android.content.Intent(from, MapAppActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra(MAPPED, mapped)

        private const val WORDS = "words"
        private const val TICKED = "ticked"
        private const val OPENED = "opened"
    }
}
