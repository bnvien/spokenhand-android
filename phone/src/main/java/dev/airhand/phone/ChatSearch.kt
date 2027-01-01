package dev.airhand.phone

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView

/** The way from the chat's Search button to its search field and back, as in the agreed sketch. Numbers only. */
internal object SearchWay {
    /** So many screens from the newest message Search joins the arrow. Once there it stays a little longer, so it never flickers at the edge. */
    private const val COMES = 3f
    private const val STAYS = 2.75f
    fun far(was: Boolean, behind: Int, screen: Int) = screen > 0 && behind > screen * (if (was) STAYS else COMES)

    /** Where the button and the arrow stand: together in the middle. [aside]: how far the arrow has made way to the right. */
    class Pair(val left: Float, val width: Float, val aside: Float)

    /** [part]: how far the button has come in, 0 to 1. The gap to the arrow grows with it, so the two never touch. */
    fun beside(middle: Float, wide: Float, arrow: Float, gap: Float, part: Float) =
        Pair(middle - (arrow + part * (wide + gap)) / 2, part * wide, part * (wide + gap) / 2)

    class Span(private val ms: Int, private val after: Int = 0) {
        val end = ms + after
        fun at(time: Float) = ((time - after) / ms).coerceIn(0f, 1f)
    }

    /** What changes on the way: its value at the button and at the field, and when it changes, to the field and back. */
    enum class Part(val shut: Float, val open: Float, val there: Span, val back: Span, val calm: Boolean = false) {
        /** From the button's width and height to the field's. */
        GROWN(0f, 1f, Span(260), Span(260, 100), calm = true),
        CHAT(1f, 0f, Span(190, 40), Span(220, 90)),
        BAR(1f, 0f, Span(120), Span(150, 220)),
        ARROW(1f, 0f, Span(90), Span(120, 260)),
        LENS(1f, 0f, Span(130, 60), Span(130, 180)),
        BACK(0f, 1f, Span(150, 150), Span(110, 60)),
        LABEL(1f, 0f, Span(100), Span(120, 240)),
        WORDS(0f, 1f, Span(120, 200), Span(90)),
        FOUND(0f, 1f, Span(1), Span(100))
    }
    /** The field's way up or down when no keyboard moves that could take it along. */
    val UP = Span(300, 70)
    val DOWN = Span(280)
    fun end(open: Boolean) = Part.entries.maxOf { (if (open) it.there else it.back).end }

    /** Where every part is now. A turn in the middle goes on from there, so nothing ever jumps. */
    class Walk {
        private val now = FloatArray(Part.entries.size) { Part.entries[it].shut }
        private val from = now.copyOf()
        private var open = false
        fun turn(open: Boolean) { this.open = open; now.copyInto(from) }
        fun at(time: Float) = Part.entries.forEachIndexed { i, p ->
            val done = (if (open) p.there else p.back).at(time)
            now[i] = mix(from[i], if (open) p.open else p.shut, if (p.calm) calm(done) else done)
        }
        operator fun get(part: Part) = now[part.ordinal]
    }

    fun mix(from: Float, to: Float, part: Float) = if (part >= 1f) to else from + (to - from) * part

    /** The sketch's curve, cubic-bezier(.3, 0, .1, 1). */
    fun calm(x: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        fun bend(a: Float, b: Float, t: Float) = 3 * a * t * (1 - t) * (1 - t) + 3 * b * t * t * (1 - t) + t * t * t
        var low = 0f
        var high = 1f
        repeat(20) { val t = (low + high) / 2; if (bend(.3f, .1f, t) < x) low = t else high = t }
        return bend(0f, 1f, (low + high) / 2)
    }

    /** How far the keyboard is on its way [from] one height [to] another. */
    fun along(from: Int, to: Int, now: Int) = if (from == to) 1f else ((now - from).toFloat() / (to - from)).coerceIn(0f, 1f)

    /** How far the chat is scrolled when the message at [top], [high] high, stands in the middle of what is in view, or begins there if it is higher. */
    fun scroll(top: Int, high: Int, view: IntRange, end: Int): Int {
        val room = view.last - view.first
        return (if (high > room) top - view.first else top + high / 2 - (view.first + view.last) / 2).coerceIn(0, maxOf(0, end))
    }
}

/**
 * The Search button, which is the search field, too: one surface that grows. Its place is set for every frame ([ChatActivity]); its parts keep
 * their places inside it. As a button it is one thing for a screen reader, as a field the arrow back and the words.
 */
@SuppressLint("ViewConstructor")
internal class SearchField(context: Context, private val face: GradientDrawable, link: Int, val words: EditText, val back: ImageButton) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (density * n + .5f).toInt()
    private val lens = ImageView(context).apply {
        setImageResource(R.drawable.chat_search)
        imageTintList = ColorStateList.valueOf(link)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val label = TextView(context).apply {
        text = NAME
        textSize = 15f
        setTextColor(link)
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private var grown = 0f
    /** The button's width. */
    val small: Int

    init {
        setWillNotDraw(false)
        for (v in listOf(lens, label, back, words)) addView(v)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        label.measure(free, free)
        small = dp(14 + 17 + 7) + label.measuredWidth + dp(18)
        // [Press] gives the look of a button. Its surface is drawn here, because a finger has more room than the eye sees.
        Press.look(this, face as PressFace, shrink = true)
        background = null
        face.callback = this
        field(false)
    }

    /** Whether it is the field now, for touches and for a screen reader. */
    fun field(on: Boolean) {
        isEnabled = !on
        isClickable = !on
        isFocusable = !on
        contentDescription = if (on) null else NAME
        importantForAccessibility = if (on) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
        for (v in listOf(words, back)) v.visibility = if (on) VISIBLE else INVISIBLE
    }

    fun look(walk: SearchWay.Walk) {
        grown = walk[SearchWay.Part.GROWN]
        lens.alpha = walk[SearchWay.Part.LENS]
        label.alpha = walk[SearchWay.Part.LABEL]
        back.alpha = walk[SearchWay.Part.BACK]
        words.alpha = walk[SearchWay.Part.WORDS]
        // The magnifier goes to where the arrow back comes.
        lens.translationX = (dp(4 + 24) - dp(14) - dp(17) / 2f) * grown
        invalidate()
    }

    fun put(left: Float, top: Float, right: Float, bottom: Float) {
        setLeftTopRightBottom(Math.round(left), Math.round(top), Math.round(right), Math.round(bottom))
        // Its parts are laid out for the whole height and stay in the middle of the one it has now.
        for (i in 0 until childCount) getChildAt(i).translationY = (height - dp(HIGH)) / 2f
    }

    override fun getAccessibilityClassName(): CharSequence = if (isClickable) android.widget.Button::class.java.name else super.getAccessibilityClassName()
    override fun verifyDrawable(who: Drawable) = who === face || super.verifyDrawable(who)

    override fun onDraw(canvas: Canvas) {
        val inset = Math.round(dp((TOUCH - EYE) / 2) * (1 - grown))
        face.setBounds(0, inset, width, height - inset)
        face.cornerRadius = (height - 2 * inset) / 2f
        face.draw(canvas)
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        fun exactly(n: Int) = MeasureSpec.makeMeasureSpec(maxOf(0, n), MeasureSpec.EXACTLY)
        lens.measure(exactly(dp(17)), exactly(dp(17)))
        label.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), exactly(dp(HIGH)))
        back.measure(exactly(dp(48)), exactly(dp(48)))
        words.measure(exactly(width - dp(WORDS + 22)), exactly(dp(HIGH)))
        setMeasuredDimension(width, dp(HIGH))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun put(v: View, x: Int) { val y = (dp(HIGH) - v.measuredHeight) / 2; v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) }
        put(lens, dp(14))
        put(label, dp(14 + 17 + 7))
        put(back, dp(4))
        put(words, dp(WORDS))
    }

    companion object {
        private const val NAME = "Search"
        /** The field is as high as the message bar. The button is [EYE] high to the eye and [TOUCH] for a finger. */
        const val HIGH = 56
        const val TOUCH = 48
        private const val EYE = 40
        private const val WORDS = 54
    }
}

/** A ring around a found message that comes and goes once. It stands outside the bubble. */
internal class FoundGlow(tone: Int, private val density: Float) : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone; style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
    /** 0 to 1, the whole time of the glow. */
    var time = 0f
        set(now) { field = now; invalidateSelf() }

    override fun draw(canvas: Canvas) {
        ink.alpha = (255 * bright(time)).toInt()
        val out = 1.25f * density
        val round = 20 * density + out
        canvas.drawRoundRect(bounds.left - out, bounds.top - out, bounds.right + out, bounds.bottom + out, round, round, ink)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) { ink.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        const val MS = 1_300L
        /** Soon at its brightest, then slowly gone. */
        fun bright(time: Float) = Ease.both((if (time < .2f) time / .2f else (1 - time) / .8f).coerceIn(0f, 1f))
    }
}
