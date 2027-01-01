package dev.airhand.phone

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import dev.airhand.screenAvailable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/** One row of a page with a list. [id] says nothing about what stands in it. [kind]: the label of its coloured square. */
internal class ListLine(val id: String, val name: String, val date: String, val size: Long? = null, val kind: String? = null, val photo: Boolean = false) {
    /** Below the name. */
    val under get() = listOfNotNull(date.ifEmpty { null }, size?.let(KindSquare::size)).joinToString(" · ")
    /** For a screen reader. */
    val told get() = listOfNotNull(name, date.ifEmpty { null }, size?.let(KindSquare::size)).joinToString(", ")
    override fun toString() = "ListLine"
}

/** What is marked on a page with a list, and the words that follow from it. [one]: what a row is, "conversation" or "item". */
internal class ListMarks(private val one: String) {
    private val marked = LinkedHashSet<String>()
    /** The rows as they were read last. */
    var lines: List<ListLine> = emptyList()
        private set
    val ids: List<String> get() = marked.toList()
    val chosen: List<ListLine> get() = lines.filter { it.id in marked }
    val everything get() = lines.isNotEmpty() && lines.all { it.id in marked }
    val total get() = if (lines.isEmpty()) "" else words(lines.size, lines.sum(), one)
    val select get() = if (everything) "Select none" else "Select all"
    /** On the red button. Empty while nothing is marked. */
    val delete get() = chosen.let { c -> if (c.isEmpty()) "" else listOfNotNull("Delete ${c.size}", c.sum()?.let(KindSquare::size)).joinToString(" · ") }

    /** Null: they can't be read now, and the marks wait. Else the marks of what is gone go too. */
    fun show(now: List<ListLine>?) {
        lines = now.orEmpty()
        if (now != null) marked.retainAll(now.map { it.id }.toSet())
    }
    /** The marks of a page that Android built anew. */
    fun restore(ids: Collection<String>) { marked += ids }
    operator fun contains(id: String) = id in marked
    fun turn(id: String) { if (!marked.remove(id)) marked += id }
    fun turnAll() { if (everything) marked.clear() else marked += lines.map { it.id } }
    fun clear() = marked.clear()
    /** What to say after [asked] were to be deleted and the list was read again. Empty when all of them are gone. */
    fun missed(asked: Collection<String>): String {
        val left = lines.count { it.id in asked }
        return if (left == 0) "" else if (left == asked.size) FAILED else "Couldn’t delete $left of ${asked.size}. Try again."
    }

    companion object {
        const val FAILED = "Couldn’t delete. Try again."
        private fun List<ListLine>.sum() = mapNotNull { it.size }.let { if (it.isEmpty()) null else it.sum() }
        /** "66 MB · 7 items" */
        fun words(count: Int, size: Long?, one: String) = listOfNotNull(size?.let(KindSquare::size), "$count $one${if (count == 1) "" else "s"}").joinToString(" · ")
    }
}

/** Days as these pages say them: "Today, 1:12 PM", "Yesterday", "Dec 22", and the year when it is another one. */
internal object ListDate {
    fun day(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val year = Instant.ofEpochMilli(now).atZone(zone).year
        return date.format(DateTimeFormatter.ofPattern(if (date.year == year) "MMM d" else "MMM d, yyyy", Locale.US))
    }
    /** [time]: the hour as the phone shows it. [always]: on every day, not only today. */
    fun near(at: Long, always: Boolean, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(), time: (Long) -> String): String {
        val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val day = when (date) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> day(at, now, zone) }
        return if (always || date == today) "$day, ${time(at)}" else day
    }
}

/**
 * The one design of the pages with a list: saved conversations, attachments and Memory. The circle at the left of a row marks
 * it, the rest opens it. The total and "Select all" stay in view, and while something is marked the red button stands below the list.
 */
abstract class ListScreen : Screen() {
    override val followsNight = true
    /** The title of the page. */
    protected abstract val name: String
    internal abstract val marks: ListMarks
    private lateinit var root: View
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var notes: LinearLayout
    private lateinit var space: View
    private lateinit var says: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var total: TextView
    private lateinit var all: TextView
    private lateinit var remove: Button
    /** One after the other: a list is read after what was asked before it is deleted. */
    private val worker = Executors.newSingleThreadExecutor()
    private var found: Found? = null
    private var looks = 0
    private val lookAgain = Runnable { load() }
    /** Where the list stood, until it is shown again: its first row and how far that is scrolled. */
    private var place: Pair<Int, Int>? = null

    /**
     * What there is, off the main thread. No [lines]: they can't be read, and [words] say why. [words] of an empty list say that.
     * [wait]: it may be readable in a moment, just after an unlock. [again]: a button to try it. [wipe]: the button that deletes
     * everything unread.
     */
    internal class Found(val lines: List<ListLine>?, val words: String, val wait: Boolean = false, val again: Boolean = false, val wipe: String? = null)
    internal abstract fun read(): Found
    internal abstract fun open(line: ListLine)
    /** Asks once in the app's own sheet, then [delete]s. [everything]: all that the page has, or what can't be read. */
    internal abstract fun ask(chosen: List<ListLine>, everything: Boolean)
    /** What stands above the list and scrolls with it. */
    protected open fun LinearLayout.notes() {}
    /** Between the title and the list, always in view. */
    protected open fun top(): View? = null
    /** Something was read. True: the page shows it in its own way. */
    internal open fun arrived(found: Found) = false
    /** The small photo of a row, already decoded, or null while it is being loaded. */
    internal open fun photo(line: ListLine, view: ImageView) {}
    internal open fun enlarge(line: ListLine) {}

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        slides(fromLeft = false)
        title = name
        state?.getStringArrayList(MARKED)?.let(marks::restore)
        state?.getIntArray(PLACE)?.let { place = it[0] to it[1] }
        root = built()
        setContentView(root)
        fresh()
    }

    private fun built(): View {
        status = TextView(this).apply {
            id = R.id.kept_status
            textSize = 14f
            setTextColor(quiet)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), 0, dp(6), dp(8))
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        total = TextView(this).apply { id = R.id.kept_total; textSize = 16f; setTextColor(dark); setTypeface(Typeface.DEFAULT, Typeface.BOLD) }
        all = TextView(this).apply {
            id = R.id.kept_all
            textSize = 15f
            setTextColor(link)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            pressable(Color.TRANSPARENT, 14)
            isFocusable = true
            setOnClickListener { marks.turnAll(); fresh() }
        }
        notes = stack()
        space = View(this)
        says = stack()
        bar = row().apply { setBackgroundColor(paper); setPadding(dp(6), 0, 0, dp(4)); flex(total); addView(all) }
        list = ListView(this).apply {
            id = R.id.kept_list
            addHeaderView(stack().apply { addView(notes, -1, -2); addView(space, -1, 0); addView(says, -1, -2) }, null, false)
            adapter = rows
            divider = null
            itemsCanFocus = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            selector = android.graphics.drawable.ColorDrawable(0)
            // Kept by hand ([place]): the rows are not there yet when Android would restore it.
            isSaveEnabled = false
        }
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) {}
            override fun onScroll(view: AbsListView, first: Int, shown: Int, count: Int) = pin()
        })
        // The bar lies over the room that is left for it in the list, and stops at the top while the list goes on.
        bar.addOnLayoutChangeListener { _, _, top, _, low, _, _, _, _ ->
            if (space.layoutParams.height != low - top) space.post { space.layoutParams = space.layoutParams.apply { height = low - top } }
        }
        remove = Button(this).apply {
            id = R.id.kept_delete
            isAllCaps = false
            textSize = 16f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            stateListAnimator = null
            minHeight = dp(54)
            pressable(danger, 27)
            setOnClickListener {
                val wipe = found?.lines == null
                if ((wipe || marks.chosen.isNotEmpty()) && hasWindowFocus() && screenAvailable()) ask(marks.chosen, wipe || marks.everything)
            }
        }
        return stack().apply {
            setBackgroundColor(paper)
            addView(row().apply {
                addView(ImageButton(context).apply {
                    setImageResource(R.drawable.setup_back)
                    imageTintList = ColorStateList.valueOf(link)
                    pressable(raised, 24)
                    contentDescription = "Back"
                    setOnClickListener { finish() }
                }, dp(48), dp(48))
                gap(14)
                flex(stack().apply { label(name, 23, bold = true).isAccessibilityHeading = true })
            }, -1, -2)
            gap(12)
            top()?.let { addView(it, -1, -2); gap(8) }
            addView(status, -1, -2)
            addView(FrameLayout(context).apply { addView(list, -1, -1); addView(bar, -1, -2) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(remove, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            setOnApplyWindowInsetsListener { v, insets ->
                val size = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                // As wide as the other pages of Setup.
                val edge = maxOf(dp(16), (resources.displayMetrics.widthPixels - size.left - size.right - dp(520)) / 2)
                v.setPadding(size.left + edge, size.top + dp(20), size.right + edge, size.bottom + dp(12))
                insets
            }
        }
    }

    private fun pin() {
        val head = list.getChildAt(0)?.takeIf { list.firstVisiblePosition == 0 }
        bar.translationY = maxOf(0, (head?.top ?: 0) + if (head == null) 0 else space.top).toFloat()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(MARKED, ArrayList(marks.ids))
        (place ?: here())?.let { outState.putIntArray(PLACE, intArrayOf(it.first, it.second)) }
        super.onSaveInstanceState(outState)
    }

    override fun onResume() { super.onResume(); looks = 0; load() }
    override fun onPause() { list.removeCallbacks(lookAgain); super.onPause() }
    override fun onDestroy() { worker.shutdown(); super.onDestroy() }

    /** The first row in view, never what stands above the rows: with a keyboard Android goes only to a row. */
    private fun here() = (0 until list.childCount).map { list.firstVisiblePosition + it to list.getChildAt(it).top }.firstOrNull { it.first > 0 }
    private fun backToPlace() {
        val (row, top) = place ?: return
        // Before the page is on the screen, or while another one stands there, Android would forget it.
        if (!list.isAttachedToWindow) { list.post { backToPlace() }; return }
        place = null
        list.setSelectionFromTop(row, top)
        // The red button of restored marks makes the list lower, and Android then goes back to what stood there before.
        list.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                list.viewTreeObserver.removeOnPreDrawListener(this)
                if (here() == row to top) return true
                list.setSelectionFromTop(row, top)
                return false
            }
        })
    }
    /** Another page takes this one's place in the same window, until [backToList]. */
    protected fun leaveList() { if (place == null) place = here() }
    protected fun backToList() { setContentView(root); root.requestApplyInsets(); if (marks.lines.isNotEmpty()) backToPlace() }
    protected fun toTop() { place = null; list.adapter = rows }

    protected fun tell(words: String, bad: Boolean = false) {
        status.text = words
        status.setTextColor(if (bad) red else quiet)
        status.visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
    }

    protected fun work(job: () -> Unit) { if (!worker.isShutdown) worker.execute(job) }

    /** Reads the list. [asked]: what was to be deleted just now, and [done] whether that went well. */
    protected fun load(asked: Collection<String> = emptyList(), done: Boolean = true) {
        list.removeCallbacks(lookAgain)
        work {
            val now = if (screenAvailable()) read() else Found(null, "The phone is locked. Try again.", wait = true, again = true)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                // Just after an unlock the lock can still read as on for a moment.
                if (now.wait && looks++ < 20) { list.postDelayed(lookAgain, 400); return@runOnUiThread }
                found = now
                marks.show(now.lines)
                if (asked.isNotEmpty() || !done) tell(marks.missed(asked).ifEmpty { if (done) "" else ListMarks.FAILED }, bad = true)
                if (!arrived(now)) fresh()
            }
        }
    }

    /** Off the main thread, then the list as it is now. What still stands there could not be deleted. */
    protected fun delete(asked: Collection<String>, job: () -> Boolean) {
        if (!screenAvailable()) return
        tell("")
        remove.isEnabled = false
        work {
            val done = runCatching(job).getOrDefault(false)
            runOnUiThread { if (!isDestroyed) { remove.isEnabled = true; looks = 0; load(asked, done) } }
        }
    }

    /** The page as it is known now. */
    protected fun fresh() {
        val now = found
        val empty = marks.lines.isEmpty()
        notes.removeAllViews()
        notes.notes()
        if (notes.childCount > 0) notes.gap(8)
        total.text = marks.total
        all.text = marks.select
        bar.visibility = if (empty) View.INVISIBLE else View.VISIBLE
        says.removeAllViews()
        if (now != null && empty) says.apply {
            label(now.words, 15, if (now.lines == null) red else quiet).apply { id = R.id.kept_line; gravity = Gravity.CENTER }
            if (now.again) {
                gap(16)
                addView(action("Try again", raised, link) { looks = 0; load() }.apply { id = R.id.kept_again }, -1, -2)
            }
        }
        val words = if (now != null && now.lines == null) now.wipe.orEmpty() else marks.delete
        // While it goes away its words stay.
        if (words.isNotEmpty()) remove.text = words
        remove.visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
        rows.notifyDataSetChanged()
        if (!empty) backToPlace()
    }

    private class Parts(val line: View, val card: View, val mark: View, val dot: ImageView, val open: View, val icon: FrameLayout, val photo: ImageView, val name: TextView, val under: TextView) { var shown: ListLine? = null }
    private val rows = object : BaseAdapter() {
        override fun getCount() = marks.lines.size
        override fun getItem(place: Int) = marks.lines[place]
        override fun getItemId(place: Int) = place.toLong()
        override fun getView(place: Int, old: View?, parent: ViewGroup): View {
            val view = old ?: made()
            val parts = view.tag as Parts
            val item = getItem(place)
            val on = item.id in marks
            parts.shown = item
            parts.line.visibility = if (place == 0) View.GONE else View.VISIBLE
            val top = if (place == 0) dp(22).toFloat() else 0f
            val low = if (place == count - 1) dp(22).toFloat() else 0f
            parts.card.background = GradientDrawable().apply {
                setColor(if (on) ScreenTone.chosen(night) else raised)
                cornerRadii = floatArrayOf(top, top, top, top, low, low, low, low)
            }
            parts.dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; if (on) setColor(sea) else setStroke(dp(2), ScreenTone.line(night)) }
            parts.dot.setImageResource(if (on) R.drawable.setup_check else 0)
            parts.mark.contentDescription = "Select ${item.name}"
            parts.icon.removeAllViews()
            parts.icon.visibility = if (item.kind == null) View.GONE else View.VISIBLE
            item.kind?.let { parts.icon.addView(square(it), -1, -1) }
            parts.photo.visibility = if (item.photo) View.VISIBLE else View.GONE
            parts.photo.contentDescription = "Photo: ${item.name}"
            if (item.photo) photo(item, parts.photo)
            parts.name.text = item.name
            parts.under.text = item.under
            parts.under.visibility = if (item.under.isEmpty()) View.GONE else View.VISIBLE
            parts.open.contentDescription = item.told
            return view
        }
    }

    private fun made(): View {
        lateinit var parts: Parts
        fun press(act: (ListLine) -> Unit) = View.OnClickListener { parts.shown?.let(act) }
        val dot = ImageView(this).apply { setPadding(dp(4), dp(4), dp(4), dp(4)); imageTintList = ColorStateList.valueOf(Color.WHITE) }
        val mark = FrameLayout(this).apply {
            id = R.id.kept_mark
            minimumHeight = dp(48)
            addView(dot, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            isFocusable = true
            setOnClickListener(press { marks.turn(it.id); fresh() })
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.CheckBox"
                    info.isCheckable = true
                    // The newer call is not there on Android 15.
                    @Suppress("DEPRECATION")
                    info.isChecked = parts.shown?.let { it.id in marks } == true
                }
            }
        }
        val icon = FrameLayout(this)
        val photo = ImageView(this).apply {
            id = R.id.kept_photo
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = surface(paper, 10)
            clipToOutline = true
            isFocusable = true
            setOnClickListener(press { if (hasWindowFocus() && screenAvailable()) enlarge(it) })
        }
        fun words(size: Int, tone: Int) = TextView(this).apply {
            textSize = size.toFloat(); setTextColor(tone); includeFontPadding = false; ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val title = words(15, dark).apply { id = R.id.kept_name; maxLines = 2; setTypeface(Typeface.DEFAULT, Typeface.BOLD); setLineSpacing(0f, 1.1f) }
        val under = words(13, quiet).apply { id = R.id.kept_under; maxLines = 1 }
        val open = row().apply {
            id = R.id.kept_open
            minimumHeight = dp(60)
            setPadding(0, dp(10), dp(12), dp(10))
            pressable(Color.TRANSPARENT, 14, shrink = false)
            isFocusable = true
            setOnClickListener(press { if (hasWindowFocus() && screenAvailable()) open(it) })
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "open"))
                }
            }
            addView(icon, LinearLayout.LayoutParams(dp(42), dp(44)).apply { marginEnd = dp(12) })
            addView(photo, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) })
            flex(stack().apply {
                addView(title, -1, -2)
                addView(under, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            })
            gap(8)
            addView(ImageView(context).apply { setImageResource(R.drawable.setup_next); imageTintList = ColorStateList.valueOf(ScreenTone.line(night)) }, dp(20), dp(20))
        }
        val line = View(this).apply { setBackgroundColor(ScreenTone.between(night)) }
        val card = row().apply {
            addView(mark, LinearLayout.LayoutParams(dp(52), -1))
            flex(open)
        }
        return stack().apply {
            id = R.id.kept_row
            addView(line, -1, dp(1))
            addView(card, -1, -2)
            parts = Parts(line, card, mark, dot, open, icon, photo, title, under)
            tag = parts
        }
    }

    private companion object {
        const val MARKED = "marked"
        const val PLACE = "place"    }
}
