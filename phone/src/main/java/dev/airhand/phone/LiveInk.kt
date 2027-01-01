package dev.airhand.phone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.exp

/** The pointer, touch marks and outlines. A full-screen layer that never takes touches. */
internal class LiveInk(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    private class Drawn(var mark: Mark) {
        val at = RectF(mark.area.left.toFloat(), mark.area.top.toFloat(), mark.area.right.toFloat(), mark.area.bottom.toFloat())
        var alpha = 0f
        var leaving = false
    }

    private val marks = mutableListOf<Drawn>()
    private var free = Box(0, 0, 0, 0)

    private var pointed = false
    private var fromX = 0f
    private var fromY = 0f
    private var scroll: ScrollMotion? = null
    private var firstScrollFrame = false
    private var reachedEnd = false
    private var endX = 0f
    private var endY = 0f
    private var leftAt = 0L
    private var touch = Aim.Touch.TAP
    private var lastFrame = 0L

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

    var drawWave: ((Canvas, Box) -> Unit)? = null
    /** What the owner asked to have drawn. It paints itself within its bounds. */
    var drawing: ((Canvas) -> Unit)? = null
        set(value) { field = value; invalidate() }

    fun clearForDeparture() {
        drawing = null
        marks.clear()
        hidePointer()
    }

    /** Sends the pointer out from [start] the first time, then from wherever it rests. */
    fun aim(aim: Aim, start: Box) {
        val now = SystemClock.uptimeMillis()
        if (pointed) { fromX = lastX; fromY = lastY }
        else { fromX = start.centerX.toFloat(); fromY = start.centerY.toFloat() }
        scroll = null
        trail.clear()
        touch = aim.touch
        endX = aim.area.centerX.toFloat()
        endY = aim.area.centerY.toFloat()
        leftAt = now
        pointed = true
        postInvalidateOnAnimation()
    }

    fun scroll(motion: ScrollMotion) {
        scroll = motion
        firstScrollFrame = true
        reachedEnd = false
        leftAt = motion.started
        trail.clear()
        if (ValueAnimator.areAnimatorsEnabled())
            trail += Spot(leftAt, motion.x1.toFloat(), motion.y1.toFloat())
        pointed = true
        invalidate()
    }

    fun hidePointer() {
        scroll = null
        pointed = false
        trail.clear()
        invalidate()
    }

    /** [free] is the usable screen. */
    fun mark(wanted: List<Mark>, free: Box) {
        val distinct = wanted.filterNot { it.area.empty }.distinctBy { it.id }
        for (old in marks) if (distinct.none { it.id == old.mark.id }) old.leaving = true
        for (mark in distinct) {
            val old = marks.firstOrNull { it.mark.id == mark.id }
            if (old == null) marks += Drawn(mark)
            else {
                old.mark = mark
                old.leaving = false
            }
        }
        place(free)
    }

    fun place(free: Box) {
        this.free = free
        invalidate()
    }

    private fun position(now: Long): Pair<Float, Float> {
        val t = if (!ValueAnimator.areAnimatorsEnabled()) 1f else ((now - leftAt) / TRAVEL_MS.toFloat()).coerceIn(0f, 1f)
        val eased = 1 - (1 - t) * (1 - t) * (1 - t)
        return fromX + (endX - fromX) * eased to fromY + (endY - fromY) * eased
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val still = !ValueAnimator.areAnimatorsEnabled()
        val step = if (still) 1f else 1 - exp(-(now - lastFrame).coerceIn(0, 64) / 70f)
        lastFrame = now
        var moving = false
        val origin = IntArray(2).also(::getLocationOnScreen)
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        drawWave?.invoke(canvas, free)
        drawing?.let { canvas.save(); it(canvas); canvas.restore() }

        val all = marks.iterator()
        while (all.hasNext()) {
            val drawn = all.next()
            val goal = if (drawn.leaving) 0f else 1f
            drawn.alpha += (goal - drawn.alpha) * step
            if (abs(goal - drawn.alpha) < .03f) drawn.alpha = goal else moving = true
            if (drawn.leaving && drawn.alpha == 0f) { all.remove(); continue }
            val area = drawn.mark.area
            val at = drawn.at
            fun follow(value: Float, target: Int): Float {
                if (abs(target - value) < 1f) return target.toFloat()
                moving = true
                return value + (target - value) * step
            }
            at.set(follow(at.left, area.left), follow(at.top, area.top), follow(at.right, area.right), follow(at.bottom, area.bottom))
            draw(canvas, drawn)
        }
        if (pointed) moving = pointer(canvas, now, still) || moving
        if (moving) postInvalidateOnAnimation()
    }

    /** White outside and pine inside keep every line visible over light, dark and busy screens. */
    private fun stroke(canvas: Canvas, alpha: Float, width: Float = 3.5f, red: Boolean = false, calm: Boolean = false, shape: (Paint) -> Unit) {
        val colors = if (calm) listOf(LiveLook.WHITE to width + 3f, LiveLook.RING to width) else if (red) listOf(LiveLook.WHITE to width + 3f, MARK_RED to width + 1f)
        else listOf(LiveLook.WHITE to width + 4f, LiveLook.PINE to width + 2f, LiveLook.ACCENT to width)
        for ((color, size) in colors) {
            line.color = LiveLook.alpha(color, alpha)
            line.strokeWidth = dp(size)
            shape(line)
        }
    }

    private fun draw(canvas: Canvas, drawn: Drawn) {
        val at = drawn.at
        val alpha = drawn.alpha
        val outline = LivePlacement.outline(drawn.mark.copy(area = Box(at.left.toInt(), at.top.toInt(), at.right.toInt(), at.bottom.toInt())), density)
        val shape = RectF(outline.left.toFloat(), outline.top.toFloat(), outline.right.toFloat(), outline.bottom.toFloat())
        // Stay on the screen, so the edge of a full-width row is not cut off.
        val edge = dp(5f)
        if (width > 0 && shape.width() > edge * 4) shape.intersect(edge, edge, width - edge, height - edge)
        // Marks are red, with only a thin white edge, and have no label card or arrow.
        stroke(canvas, alpha, 4f, red = true, calm = drawn.mark.calm) {
            if (drawn.mark.circle) canvas.drawOval(shape, it) else canvas.drawRoundRect(shape, dp(12f), dp(12f), it)
        }
    }

    /**
     * A dot that travels, marks the touch once, and rests quietly where Airhand last acted.
     * A bigger dot, and a fading trail behind it whenever it moves. A swipe shows the
     * finger pressing down first, then sliding with the trail behind it.
     */
    private fun pointer(canvas: Canvas, now: Long, still: Boolean): Boolean {
        val motion = scroll
        if (motion != null && firstScrollFrame) {
            firstScrollFrame = false
            TimingLog.i("AirhandTiming", "Scroll indicator first_draw_ms=${now - motion.started} duration_ms=${motion.duration}")
        }
        val (x, y) = motion?.position(if (still) motion.started + motion.duration else now) ?: position(now)
        val since = now - leftAt - if (motion != null || still) 0 else TRAVEL_MS
        val length = motion?.duration?.toFloat() ?: if (touch == Aim.Touch.HOLD) 800f else 450f
        if (motion == null && since in 0 until length.toLong()) stroke(canvas, if (still) 1f else 1 - since / length, 3f) {
            canvas.drawCircle(x, y, dp(18f) + if (still) dp(10f) else dp(24f) * since / length, it)
        }
        // Include the exact endpoint once, even when a frame skipped past it.
        val dragging = motion != null && !reachedEnd
        if (dragging && since >= length) reachedEnd = true
        val trailing = if (still) false else trail(canvas, now, x, y, dragging)
        lastX = x
        lastY = y
        val rested = (since - length) / 600f
        val alpha = if (since < length) 1f else (1f - rested * .45f).coerceAtLeast(.55f)
        fill.color = LiveLook.alpha(LiveLook.WHITE, alpha)
        canvas.drawCircle(x, y, dp(15f), fill)
        fill.color = LiveLook.alpha(LiveLook.PINE, alpha)
        canvas.drawCircle(x, y, dp(13f), fill)
        fill.color = LiveLook.alpha(LiveLook.ACCENT, alpha)
        canvas.drawCircle(x, y, dp(7f), fill)
        return since < length + 600 || trailing
    }

    /** Recent places of the dot. Drawn as a line that thins and fades with age. Returns true while any is left. */
    private fun trail(canvas: Canvas, now: Long, x: Float, y: Float, add: Boolean): Boolean {
        val last = trail.lastOrNull()
        if (add && (last == null || abs(last.x - x) + abs(last.y - y) > .5f)) trail += Spot(now, x, y)
        while (trail.isNotEmpty() && now - trail.first().at > TRAIL_MS) trail.removeAt(0)
        if (trail.size < 2) return trail.isNotEmpty() && now - trail.first().at < TRAIL_MS
        for (i in 1 until trail.size) {
            val a = trail[i - 1]
            val b = trail[i]
            val fresh = 1f - (now - b.at) / TRAIL_MS.toFloat()
            if (fresh <= 0f) continue
            line.color = LiveLook.alpha(LiveLook.WHITE, fresh * .8f)
            line.strokeWidth = dp(4f + 18f * fresh)
            canvas.drawLine(a.x, a.y, b.x, b.y, line)
            line.color = LiveLook.alpha(LiveLook.ACCENT, fresh * .9f)
            line.strokeWidth = dp(2f + 14f * fresh)
            canvas.drawLine(a.x, a.y, b.x, b.y, line)
        }
        return true
    }

    private class Spot(val at: Long, val x: Float, val y: Float)
    private val trail = mutableListOf<Spot>()
    private var lastX = 0f
    private var lastY = 0f

    companion object {
        const val TRAVEL_MS = 200L
        private const val MARK_RED = 0xFFE53935.toInt()
        const val TRAIL_MS = 280L
    }
}
