package dev.airhand.phone

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** How a swiped bubble moves and where a menu stands. Numbers only, in dp for the swipe and pixels for the menu. */
internal object ChatTouch {
    /** From here on, letting go replies. */
    const val EDGE = 56f
    /** A finger that trembles at the edge does not make it flicker. */
    private const val STEADY = 4f

    /** The bubble follows the finger up to the edge and gets heavier past it. */
    fun way(finger: Float) = if (finger < EDGE) maxOf(0f, finger) else EDGE + (finger - EDGE) * .25f
    /** How far the icon has come in, 0 to 1. */
    fun grown(finger: Float) = (finger / EDGE).coerceIn(0f, 1f)
    fun ready(was: Boolean, finger: Float) = finger >= if (was) EDGE - STEADY else EDGE

    /**
     * The top of a menu for a thing that reaches from [above] to [below]: over it, else under it, first within the chat ([inner]), then
     * within all of the page ([outer]). A thing that fills the page is covered, on the side with more room.
     */
    fun top(above: Int, below: Int, height: Int, gap: Int, inner: IntRange, outer: IntRange): Int {
        val last = maxOf(outer.first, outer.last - height)
        for (room in listOf(inner, outer)) {
            if (above - gap - height >= room.first) return (above - gap - height).coerceIn(outer.first, last)
            if (below + gap + height <= room.last) return (below + gap).coerceIn(outer.first, last)
        }
        return if (above - outer.first >= outer.last - below) outer.first else last
    }

    /** Lined up with the thing's own side of the page, and never past the page's edge. */
    fun left(from: Int, to: Int, width: Int, right: Boolean, page: IntRange) =
        (if (right) to - width else from).coerceIn(page.first, maxOf(page.first, page.last - width))

    /** Words that are more than blanks, or a photo or file. A quote alone is nothing to send. */
    fun sendable(words: CharSequence, photo: Boolean, storing: Boolean) = !storing && (photo || words.isNotBlank())

    /** What stays in the message box, where [now] stands, once [sent] is in the chat: what was typed meanwhile. */
    fun left(now: String, sent: String) = now.trimStart().let { if (it.startsWith(sent)) it.removePrefix(sent).trim() else now }

    /** The widths of the columns: the entries in one row, or in as few even rows as they need to fit in [room]. */
    fun columns(widths: List<Int>, room: Int): List<Int> {
        for (rows in 1..widths.size) {
            val count = (widths.size + rows - 1) / rows
            val columns = (0 until count).map { c -> widths.filterIndexed { i, _ -> i % count == c }.max() }
            if (columns.sum() <= room) return columns
        }
        return listOf(room)
    }
}

/** What the chat shows beside the words of a message, found from all that is loaded, oldest first. */
internal object ChatMarks {
    /** [cancelled]: the owner took this message back. [asked]: the message this one answers, because another one stands between them. */
    data class Mark(val cancelled: Boolean = false, val asked: String? = null) {
        // The words never reach a log through a data class.
        override fun toString() = "Mark($cancelled)"
    }

    /** By the key of the message. Most have none. */
    fun of(items: List<ChatItem>): Map<String, Mark> {
        val taken = items.filter { it.kind == ChatItem.Kind.CANCELLED }.map { it.to }.toSet()
        val place = items.withIndex().associate { (n, item) -> item.key to n }
        val marks = HashMap<String, Mark>()
        items.forEachIndexed { n, item ->
            if (item.owner) { if (item.key in taken) marks[item.key] = Mark(cancelled = true) }
            else if (item.kind != ChatItem.Kind.CANCELLED) place[item.to]?.let { from ->
                // Those that changed the question belong to it.
                if ((from + 1 until n).any { items[it].owner && items[it].key !in item.also }) marks[item.key] = Mark(asked = items[from].line)
            }
        }
        return marks
    }
}

/** The one menu of the chat page: for a held bubble and for selected words the icon over its word, for the plus button a list. */
@SuppressLint("ViewConstructor")
internal class ChatMenu(context: Context, entries: List<Entry>, across: Boolean, tones: Tones, choose: (Int) -> Unit) : ScrollView(context) {
    class Entry(val id: Int, val words: String, val icon: Int, val grave: Boolean = false)
    class Tones(val night: Boolean, val surface: Int, val words: Int, val icon: Int, val grave: Int)

    private var live = true
    private fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
    private fun shape(tone: Int, radius: Int) = GradientDrawable().apply { setColor(tone); cornerRadius = dp(radius).toFloat() }

    init {
        background = shape(tones.surface, 20)
        clipToOutline = true
        elevation = dp(8).toFloat()
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        // A touch between two entries is still one on the menu.
        isClickable = true
        isFocusable = false
        val inside: ViewGroup = if (across) Rows(context) else LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        inside.setPadding(dp(6), dp(6), dp(6), dp(6))
        for (e in entries) inside.addView(LinearLayout(context).apply {
            id = e.id
            orientation = if (across) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (across) Gravity.CENTER else Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            minimumWidth = dp(56)
            setPadding(dp(if (across) 10 else 12), dp(8), dp(if (across) 10 else 16), dp(8))
            Press.look(this, PressFace(Color.TRANSPARENT, tones.night, dp(14).toFloat()) { false }, shrink = true)
            isFocusable = true
            contentDescription = e.words
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                }
            }
            setOnClickListener { if (live) choose(e.id) }
            addView(ImageView(context).apply {
                setImageResource(e.icon)
                imageTintList = ColorStateList.valueOf(if (e.grave) tones.grave else tones.icon)
            }, dp(22), dp(22))
            addView(TextView(context).apply {
                text = e.words
                textSize = if (across) 13f else 16f
                setTextColor(if (e.grave) tones.grave else tones.words)
                if (across) maxLines = 1
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-2, -2).apply { if (across) topMargin = dp(4) else marginStart = dp(12) })
        }, if (across) ViewGroup.LayoutParams(-2, -2) else LinearLayout.LayoutParams(-1, -2))
        addView(inside, LayoutParams(-2, -2))
    }

    fun entry(n: Int): View = (getChildAt(0) as ViewGroup).getChildAt(n)

    override fun dispatchTouchEvent(e: MotionEvent) = live && super.dispatchTouchEvent(e)

    // Android's own setting to remove animations makes these moves end at once.
    fun enter() {
        alpha = 0f
        scaleX = SMALL
        scaleY = SMALL
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(POP).start()
    }

    fun leave(now: Boolean, gone: () -> Unit) {
        live = false
        animate().cancel()
        if (now) return gone()
        animate().alpha(0f).scaleX(SMALL).scaleY(SMALL).setDuration(120).setInterpolator(null).withEndAction(gone).start()
    }

    /** One row as wide as its words, or even rows when large letters need more room than the page has. */
    private class Rows(context: Context) : ViewGroup(context) {
        private var columns = listOf(0)
        private var line = 0
        private fun kids() = (0 until childCount).map(::getChildAt)

        override fun onMeasure(w: Int, h: Int) {
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            kids().forEach { it.measure(free, free) }
            val room = (if (MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(w)) - paddingLeft - paddingRight
            columns = ChatTouch.columns(kids().map { it.measuredWidth }, room)
            line = kids().maxOf { it.measuredHeight }
            kids().forEachIndexed { i, kid -> kid.measure(MeasureSpec.makeMeasureSpec(columns[i % columns.size], MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(line, MeasureSpec.EXACTLY)) }
            val rows = (childCount + columns.size - 1) / columns.size
            setMeasuredDimension(columns.sum() + paddingLeft + paddingRight, line * rows + paddingTop + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var x = paddingLeft
            kids().forEachIndexed { i, kid ->
                if (i % columns.size == 0) x = paddingLeft
                val y = paddingTop + i / columns.size * line
                kid.layout(x, y, x + kid.measuredWidth, y + line)
                x += kid.measuredWidth
            }
        }
    }

    companion object {
        private const val SMALL = .85f
        private val POP = PathInterpolator(.2f, 1.3f, .4f, 1f)
    }
}
