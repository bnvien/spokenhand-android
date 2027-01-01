package dev.airhand.phone

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** The slowest slider setting. A tap during entry retraces only what was shown. */
internal class WavePass private constructor(val from: Float, val to: Float, val duration: Long) {
    fun position(fraction: Float) = from + (to - from) * fraction.coerceIn(0f, 1f)

    companion object {
        val entry = WavePass(0f, 1f, 1_600)
        fun exit(shown: Float): WavePass? {
            val start = shown.coerceIn(0f, 1f)
            val ms = (930 * start).roundToInt()
            return if (ms == 0) null else WavePass(start, 0f, ms.toLong())
        }
    }
}

/** One clock keeps the mute fade outside the moving part of either pass. */
internal class WaveTiming(private val pass: WavePass, hasMuteImage: Boolean, scale: Float) {
    private val entering = pass === WavePass.entry
    // Slow system animations must not extend the extra wait on close.
    private val fade = if ((entering || hasMuteImage) && scale > 0f) (150 / maxOf(1f, scale)).toLong() else 0L
    val duration = pass.duration + fade
    private val start = if (entering) 0L else fade

    // VoiceSession enables the voice row after the panel opens. Check it at the handoff.
    fun skipReveal(ms: Float, muteVisible: Boolean) = entering && ms >= pass.duration && !muteVisible

    fun waveFraction(ms: Float) = ((ms - start) / pass.duration).coerceIn(0f, 1f)

    fun muteAlpha(ms: Float): Float {
        if (fade == 0L) return if (entering && ms >= duration) 1f else 0f
        val elapsed = if (entering) ms - pass.duration else fade - ms
        return (elapsed / fade).coerceIn(0f, 1f)
    }
}

/** One visible pass at a time. A retired frame or completion cannot affect a newer session. */
internal class WavePlayback {
    private var active: Run? = null

    inner class Run(val pass: WavePass, private val release: () -> Unit) {
        var shown = pass.from
            private set

        fun frame(fraction: Float): Float? {
            if (active !== this) return null
            shown = pass.position(fraction)
            return shown
        }

        fun finish() {
            if (active !== this) return
            active = null
            release()
        }
    }

    fun cancel() { active?.finish() }
    fun departure() = WavePass.exit(active?.shown ?: 1f)
    fun start(pass: WavePass, release: () -> Unit): Run {
        cancel()
        return Run(pass, release).also { active = it }
    }
}

/**
 * The 520-unit design timeline, in units of a 54-unit disc. X is relative to the icon,
 * Y is the icon's centre. Reuse the same 35 strokes throughout a pass.
 */
internal class StereoWave(val night: Boolean) {
    class Bar {
        var x = 0f
        var half = 0f
        var width = 0f
        var alpha = 0f
        var solid: Int? = null
    }

    val bars = Array(35) { Bar() }
    val base = if (night) 0xff57efc0.toInt() else 0xff086c62.toInt()
    val gradient = intArrayOf(if (night) 0xffa8ffe0.toInt() else 0xff16cd9b.toInt(), base,
        if (night) 0xff00bac1.toInt() else 0xff056279.toInt())
    val haze = if (night) intArrayOf(0x6b25efc1, 0x4523e6d4, 0x002e9888)
        else intArrayOf(0xd6e0fffa.toInt(), 0xaad6fff0.toInt(), 0x00bffbe5)
    val glow = if (night) 0x9e04ffc5.toInt() else 0x8a00c391.toInt()
    var origin = 0f
    var radius = 0f
    var hazeRadius = 0f
    var hazeAlpha = 0f
    var blur = 0f

    private fun clamp(x: Double) = x.coerceIn(0.0, 1.0)
    private fun smooth(x: Double) = clamp(x).let { it * it * (3 - 2 * it) }
    private fun ease(x: Double) = (1 - clamp(x)).let { 1 - it * it * it }
    private fun bell(x: Double) = sin(PI * clamp(x))
    private fun mix(a: Double, b: Double, k: Double) = a + (b - a) * k
    private fun square(x: Double) = x * x

    private fun mint(amount: Double): Int {
        fun channel(shift: Int) = mix(((base shr shift) and 255).toDouble(),
            ((MINT shr shift) and 255).toDouble(), amount).roundToInt()
        return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    fun sample(position: Float, screenCenter: Float, screenWidth: Float, unitsPerDp: Float = 1f) {
        val t = position.coerceIn(0f, 1f) * 520.0
        val rise = ease(t / 90)
        val compress = smooth((t - 157) / 274)
        val light = bell(t / 466)
        val z = smooth((t - 204) / 173) + .08 * bell((t - 340) / 180)
        // Limit only the initial spacing. The centre still travels to the measured icon.
        val step = minOf(screenWidth, MAX_FIELD_DP * unitsPerDp) / 36.0
        val spacing = mix(step, 7.875, compress)
        origin = mix(screenCenter.toDouble(), 0.0, smooth((t - 74) / 289)).toFloat()
        radius = (27 * z).toFloat()
        hazeRadius = (206 - 94 * compress).toFloat()
        hazeAlpha = (light * .58).toFloat()
        blur = if (t < 385) (6 * light).toFloat() else 0f
        val center = 17 * (1 - clamp((t - 14) / 277))
        val color = if (z > 0) mint(smooth((t - 235) / 102)) else null
        for (j in -17..17) {
            val bar = bars[j + 17]
            val d = abs(j)
            val core = d <= 2
            val u = clamp((t - (17 - d) * 4) / 83)
            val fade = if (core) 1.0 else 1 - smooth((t - 158 - (17 - d) * 9) / 126)
            if (u == 0.0 || fade <= .001) {
                bar.alpha = 0f
                continue
            }
            val peak = exp(-square((d - center) / 3.2))
            val echo = exp(-square((d - center - 6) / 2.75))
            val h = rise * (1.65 + (.64 + .36 * cos(j * 2.12)) * (6 + 26 * peak + 13 * echo) +
                2.4 * square(sin(d * .7 - t * .029)))
            val rest = when (d) { 0 -> 15.75; 1 -> 9.0; 2 -> 2.25; else -> .45 }
            val collapse = if (core) compress else smooth((t - 179) / 197)
            val travel = if (core) d * spacing else mix(d * step, d * 3.2 + 11, collapse)
            bar.x = origin + (if (j < 0) -travel else travel).toFloat()
            bar.half = (mix(h, rest, collapse) * ease(u)).toFloat()
            bar.width = mix(5.9, 3.94, collapse).toFloat()
            bar.alpha = (fade * ease(u)).toFloat()
            bar.solid = if (core) color else null
        }
    }

    companion object {
        private const val MAX_FIELD_DP = 344.38f // Cover width in dp, independent of icon pixel rounding.
        const val PINE = 0xff0b3b36.toInt()
        const val MINT = 0xff9ccebd.toInt()
    }
}
