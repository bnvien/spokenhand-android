package dev.airhand.phone

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/** The five bars of the Airhand mark. They follow the voice, and draw nothing new when nothing moves. */
internal class LiveBars(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * density
    }
    private var mode = LiveView.Mode.LISTENING
    private var muted = false
    private var shown = 0f

    var level = 0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
            if (mode == LiveView.Mode.LISTENING && !muted && abs(field - shown) > .02f) postInvalidateOnAnimation()
        }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun show(mode: LiveView.Mode, muted: Boolean) {
        if (mode == this.mode && muted == this.muted) return
        this.mode = mode
        this.muted = muted
        invalidate()
    }

    override fun onMeasure(width: Int, height: Int) =
        setMeasuredDimension((34 * density).toInt(), (34 * density).toInt())

    override fun onDraw(canvas: Canvas) {
        val move = ValueAnimator.areAnimatorsEnabled()
        val time = if (move) SystemClock.uptimeMillis() % 100_000 / 1000f else 0f
        val unit = width / 34f
        val middle = height / 2f
        fun bar(x: Float, length: Float) =
            canvas.drawLine(x * unit, middle - length * unit / 2, x * unit, middle + length * unit / 2, paint)
        if (mode == LiveView.Mode.PAUSED) {
            paint.color = LiveLook.PEACH
            bar(12.5f, 15f)
            bar(21.5f, 15f)
            return
        }
        paint.color = if (mode == LiveView.Mode.WORKING) LiveLook.ACCENT else LiveLook.SOFT
        val quiet = muted && mode == LiveView.Mode.LISTENING || mode == LiveView.Mode.SHOWING
        shown += (level - shown) * if (move) .35f else 1f
        for (i in SHAPE.indices) {
            val amount = when {
                quiet -> 0f
                mode == LiveView.Mode.LISTENING -> .4f + .6f * shown
                // A slow wave. Working is the same wave in the accent color, with the note beside it.
                else -> .45f + .35f * sin(time * 4.5f - i * .9f)
            }
            bar(5f + 6f * i, (SHAPE[i] * amount).coerceAtLeast(.5f))
        }
        val settling = mode == LiveView.Mode.LISTENING && !quiet && abs(level - shown) > .02f
        if (move && (settling || mode == LiveView.Mode.THINKING || mode == LiveView.Mode.WORKING))
            postInvalidateOnAnimation()
    }

    private companion object { val SHAPE = floatArrayOf(10f, 18f, 26f, 18f, 10f) }
}
