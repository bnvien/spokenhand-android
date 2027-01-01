package dev.airhand.phone

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.animation.LinearInterpolator
import kotlin.math.roundToInt

/** Main thread, one per service. Only the ink can outlive a session, never its controls. */
internal class SessionWave(private val idleGlyph: (Boolean) -> Unit) {
    private val playback = WavePlayback()

    fun cancel() = playback.cancel()

    fun enter(layer: LiveInk, panel: LivePill) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        panel.entryFrame(true, 0f)
        play(layer, WavePass.entry, panel::iconDisc, panel = panel) { panel.entryFrame(false, 1f) }
    }

    fun leave(layer: LiveInk, disc: Box, mute: LivePill.ButtonImages?, remove: () -> Unit) {
        val pass = playback.departure()
        cancel()
        if (pass == null || !ValueAnimator.areAnimatorsEnabled()) return remove()
        idleGlyph(false)
        play(layer, pass, { disc }, mute = mute) {
            remove()
            idleGlyph(true)
        }
    }

    private fun play(layer: LiveInk, pass: WavePass, anchor: () -> Box?,
                     panel: LivePill? = null, mute: LivePill.ButtonImages? = null, finish: () -> Unit) {
        val timing = WaveTiming(pass, mute != null, ValueAnimator.getDurationScale())
        val drawing by lazy(LazyThreadSafetyMode.NONE) {
            WaveDrawing(layer.resources.configuration.isNightModeActive, layer.resources.displayMetrics.density)
        }
        val clock = ValueAnimator.ofFloat(0f, 1f)
        val run = playback.start(pass) {
            clock.removeAllListeners()
            clock.removeAllUpdateListeners()
            clock.cancel()
            layer.drawWave = null
            layer.invalidate()
            finish()
        }
        layer.drawWave = { canvas, room ->
            val icon = anchor()
            val ms = clock.animatedFraction * timing.duration
            if (icon != null) run.frame(timing.waveFraction(ms))?.let {
                if (panel == null || panel.drawingWave) drawing.draw(canvas, room, icon, it)
                if (mute != null && timing.muteAlpha(ms) > 0f) mute.draw(canvas, timing.muteAlpha(ms))
            }
        }
        clock.duration = timing.duration
        clock.interpolator = LinearInterpolator()
        clock.addUpdateListener {
            if (!ValueAnimator.areAnimatorsEnabled()) return@addUpdateListener run.finish()
            val ms = it.animatedFraction * timing.duration
            if (panel != null) {
                if (timing.skipReveal(ms, panel.besideVisible)) return@addUpdateListener run.finish()
                panel.entryFrame(timing.waveFraction(ms) < 1f, timing.muteAlpha(ms))
            }
            layer.invalidate()
        }
        clock.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = run.finish()
        })
        clock.start()
    }
}

internal class WaveDrawing(night: Boolean, private val density: Float) {
    private val frame = StereoWave(night)
    private val bloom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, frame.haze, null, Shader.TileMode.CLAMP)
    }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = StereoWave.PINE }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }
    private val gradient = LinearGradient(0f, -1f, 0f, 1f, frame.gradient, null, Shader.TileMode.CLAMP)
    private val matrix = Matrix()

    fun draw(canvas: Canvas, room: Box, icon: Box, position: Float) {
        if (room.empty || icon.empty) return
        val unit = icon.width / 54f
        val x = (icon.left + icon.right) * .5f
        val y = (icon.top + icon.bottom) * .5f
        val margin = LivePlacement.EDGE_DP * unit
        frame.sample(position, (room.centerX - x) / unit, (room.width + 2 * margin) / unit, density / unit)
        // The room places the controls. Let the haze and shadows fade past its insets on the full ink layer.
        val save = canvas.save()
        canvas.translate(x, y)
        canvas.scale(unit, unit)
        if (frame.hazeAlpha > 0f) {
            canvas.save()
            canvas.translate(frame.origin, 0f)
            // Under the edge of the screen it would end in a line.
            canvas.scale(frame.hazeRadius, minOf(frame.hazeRadius * .36f, y / unit))
            bloom.alpha = (frame.hazeAlpha * 255).roundToInt()
            canvas.drawCircle(0f, 0f, 1f, bloom)
            canvas.restore()
        }
        if (frame.radius > 0f) {
            disc.setShadowLayer(4f * unit, 0f, 1.6f * unit, 0x4700241f)
            canvas.drawCircle(frame.origin, 0f, frame.radius, disc)
        }
        if (frame.blur == 0f) stroke.clearShadowLayer()
        for (bar in frame.bars) {
            if (bar.alpha == 0f) continue
            val color = bar.solid
            if (color == null) {
                matrix.setScale(1f, bar.half + 2f)
                gradient.setLocalMatrix(matrix)
                stroke.shader = gradient
            } else {
                stroke.shader = null
                stroke.color = color
            }
            stroke.alpha = (bar.alpha * 255).roundToInt()
            // Translucent shadow colors have their own opacity on Android.
            if (frame.blur > 0f) stroke.setShadowLayer(frame.blur * unit, 0f, 0f, LiveLook.alpha(frame.glow, bar.alpha))
            stroke.strokeWidth = bar.width
            canvas.drawLine(bar.x, -bar.half, bar.x, bar.half, stroke)
        }
        canvas.restoreToCount(save)
    }
}
