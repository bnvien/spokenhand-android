package dev.airhand.phone

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import kotlin.math.ceil

/** The voice caption's visual window. Its top stays fixed relative to the icon once full. */
internal class RollingCaption(private val view: TextView, private val outline: Int, stroke: Float) {
    private val ink = Paint(view.paint).apply {
        textAlign = Paint.Align.CENTER
        strokeWidth = stroke
        strokeJoin = Paint.Join.ROUND
    }
    private val metrics = ink.fontMetricsInt
    // The outline extends below the descent. It must clear the clip after exactly one step.
    private val step = metrics.descent - metrics.ascent + ceil(stroke / 2f).toInt()
    private var window: CaptionWindow? = null
    private val slide = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 150L
        interpolator = DecelerateInterpolator()
        addUpdateListener { view.invalidate() }
    }

    fun stop() = slide.cancel()

    fun measure(width: Int): Int {
        val rows = window?.takeIf { it.width == width && it.limit == view.maxLines }
            ?: CaptionWindow(width, view.maxLines, ink::measureText).also { window = it }
        when (rows.update(view.text.toString(), ValueAnimator.areAnimatorsEnabled())) {
            CaptionWindow.Change.RESET -> stop()
            CaptionWindow.Change.ROLL -> {
                if (slide.isRunning) slide.end()
                slide.start()
            }
            CaptionWindow.Change.APPEND -> Unit // A word arriving mid-slide must not restart it.
        }
        return (rows.measuredLines - 1) * step + metrics.bottom - metrics.top
    }

    fun draw(canvas: Canvas) {
        val progress = if (slide.isRunning) slide.animatedFraction else 1f
        val x = view.width / 2f
        val top = view.paddingTop + metrics.ascent - metrics.top
        window?.frame(progress, top, step) { words, y, clipTop ->
            if (clipTop != null) {
                canvas.save()
                canvas.clipRect(0, clipTop, view.width, view.height)
            }
            val baseline = (y - metrics.ascent).toFloat()
            ink.style = Paint.Style.STROKE
            ink.color = outline
            canvas.drawText(words, x, baseline, ink)
            ink.style = Paint.Style.FILL
            ink.color = view.currentTextColor
            canvas.drawText(words, x, baseline, ink)
            if (clipTop != null) canvas.restore()
        }
    }
}
