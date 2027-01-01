package dev.airhand.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView

/**
 * The chat's message bar: one surface with the plus button, the text, the microphone and, once there is something to send, the
 * send button. Text that needs a second line takes the whole width and the buttons stand below it. [extras] is the photo or the quote
 * that goes along, on top of everything. The text field stays the same view all the time, so the keyboard never notices.
 */
@SuppressLint("ViewConstructor")
internal class ChatBar(context: Context, private val extras: View, private val box: EditText, private val hint: TextView,
                       private val plus: View, private val mic: View, send: View, fill: Int, private val edge: Int, radius: Int = 28) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val face = GradientDrawable().apply { setColor(fill); cornerRadius = density * radius; setStroke(dp(1), edge) }
    /** The send button comes and goes with this. The button itself moves under the finger. */
    private val slot = FrameLayout(context).apply { id = R.id.chat_send; addView(send, FrameLayout.LayoutParams(-1, -1)) }
    private var ready = false
    /** How far the send button has come in, 0 to 1. */
    private var part = 0f
    private var slide: ValueAnimator? = null
    /** The text has a line of its own. */
    private var tall = false

    init {
        background = face
        for (v in listOf(extras, box, hint, plus, mic, slot)) addView(v)
        place()
        box.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) { hint.visibility = if (s.isNullOrEmpty()) View.VISIBLE else View.INVISIBLE; requestLayout() }
        })
    }

    private fun dp(n: Int) = (density * n + .5f).toInt()
    private fun exactly(n: Int) = MeasureSpec.makeMeasureSpec(maxOf(0, n), MeasureSpec.EXACTLY)
    private fun most(n: Int) = MeasureSpec.makeMeasureSpec(maxOf(0, n), MeasureSpec.AT_MOST)

    fun edge(tone: Int?) = face.setStroke(dp(1), tone ?: edge)

    /** Whether there is something to send: the button slides in at the right and the microphone makes room. */
    fun offer(on: Boolean) {
        if (on == ready) return
        ready = on
        slide?.cancel()
        slide = ValueAnimator.ofFloat(part, if (on) 1f else 0f).apply {
            duration = 180
            addUpdateListener { part = it.animatedValue as Float; place() }
            start()
        }
        requestLayout()
    }

    private fun place() {
        mic.translationX = dp(44) * (1 - part)
        slot.alpha = part
        slot.scaleX = .6f + .4f * part
        slot.scaleY = slot.scaleX
        slot.visibility = if (part == 0f) View.INVISIBLE else View.VISIBLE
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val room = if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE / 2 else MeasureSpec.getSize(h)
        // Whatever goes along, the row with the text stays in view.
        extras.measure(exactly(width - 2 * dp(10)), most(room - dp(10 + 56)))
        val top = top()
        for (v in listOf(plus, mic, slot)) v.measure(exactly(dp(48)), exactly(dp(48)))
        // It counts its lines only when it measures anew, and here it is asked for two widths.
        box.forceLayout()
        box.measure(exactly(width - dp(51) - if (ready || box.length() > 0) dp(97) else dp(53)), most(room - top))
        tall = box.length() > 0 && box.lineCount > 1
        val high = if (tall) {
            box.forceLayout()
            box.measure(exactly(width - 2 * dp(18)), most(maxOf(box.lineHeight, room - top - dp(OWN))))
            box.measuredHeight + dp(OWN)
        } else maxOf(dp(56), box.measuredHeight + dp(20))
        hint.measure(exactly(width - 2 * dp(53)), exactly(high))
        setMeasuredDimension(width, top + high)
    }

    private fun top() = if (extras.visibility == View.GONE) 0 else dp(10) + extras.measuredHeight

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        val top = top()
        fun put(v: View, x: Int, y: Int) = v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        put(extras, dp(10), dp(10))
        put(hint, dp(53), top)
        if (tall) put(box, dp(18), top + dp(16)) else put(box, dp(51), top + (height - top - box.measuredHeight) / 2)
        val row = if (tall) height - dp(4 + 48) else top + (height - top - dp(48)) / 2
        put(plus, dp(4), row)
        put(mic, width - dp(97), row)
        put(slot, width - dp(49), row)
    }

    override fun shouldDelayChildPressedState() = false

    private companion object {
        /** What a text with a line of its own needs besides itself: 16 above, 8 below, the row of buttons. */
        const val OWN = 16 + 8 + 48 + 4
    }
}

/** Three dots in a bubble while an answer is made, with a magnifier while something is looked up. They stand still without Android's animations. */
@SuppressLint("ViewConstructor")
internal class ChatDots(context: Context, fill: Int, dot: Int, private val lens: Drawable) : View(context) {
    private val density = resources.displayMetrics.density
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dot }
    var looking = false
        set(on) { if (field != on) { field = on; requestLayout(); invalidate() } }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(((if (looking) 106 else 77) * density + .5f).toInt(), (46 * density + .5f).toInt())

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, base)
        var x = 18 * density
        if (looking) {
            val size = 19 * density
            lens.setBounds(x.toInt(), ((height - size) / 2).toInt(), (x + size).toInt(), ((height + size) / 2).toInt())
            lens.draw(canvas)
            x += 29 * density
        }
        val moves = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        for (n in 0..2) {
            val up = lift(now, n)
            ink.alpha = (255 * if (moves) .35f + .65f * up else .7f).toInt()
            canvas.drawCircle(x + 4.5f * density, height / 2f - if (moves) 2 * density * up else 0f, 4.5f * density, ink)
            x += 16 * density
        }
        if (moves) postInvalidateOnAnimation()
    }

    companion object {
        private const val ROUND = 1_200L
        /** How far dot [n] is up at [now], 0 to 1: one after the other, then a rest. */
        fun lift(now: Long, n: Int): Float {
            val at = Math.floorMod(now - 200L * n, ROUND) / ROUND.toFloat()
            return Ease.both(if (at < .3f) at / .3f else maxOf(0f, 1 - (at - .3f) / .3f))
        }
    }
}

/** The microphone's face while it listens: four bars that go up and down. */
internal class ChatWave(tone: Int, private val density: Float) : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tone }

    override fun getIntrinsicWidth() = (23 * density).toInt()
    override fun getIntrinsicHeight() = (26 * density).toInt()

    override fun draw(canvas: Canvas) {
        val moves = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        for (n in 0..3) {
            val half = density * (if (moves) high(now, n) else 14f) / 2
            val x = bounds.left + 6.5f * density * n
            canvas.drawRoundRect(x, bounds.exactCenterY() - half, x + 3.5f * density, bounds.exactCenterY() + half, 2 * density, 2 * density, ink)
        }
        if (moves) invalidateSelf()
    }

    override fun setAlpha(alpha: Int) { ink.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { ink.colorFilter = filter }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        private const val WAY = 800L
        private val AHEAD = longArrayOf(0, 300, 550, 150)
        /** The height of bar [n] in dp, from 9 to 26 and back. */
        fun high(now: Long, n: Int): Float {
            val at = Math.floorMod(now + AHEAD[n], 2 * WAY) / WAY.toFloat()
            return 9 + 17 * Ease.both(if (at < 1) at else 2 - at)
        }
    }
}

internal object Ease {
    /** Gentle at both ends. */
    fun both(x: Float) = x * x * (3 - 2 * x)
}
