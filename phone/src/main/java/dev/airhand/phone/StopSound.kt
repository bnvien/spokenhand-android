package dev.airhand.phone

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** What [StopEar] needs from its models, so that its judgement can be tested without them. */
internal interface StopSounds : AutoCloseable {
    /** The next [StopEar.STEP] of one stream, from [StopEar.NEED] frames of sound: what was heard in it. */
    fun next(frames: Array<FloatArray>): Heard

    /** [pieces]: what the small recogniser wrote, with the frame of each. [stop]: for each frame how sure it is of a spoken stop and which word. */
    class Heard(val pieces: List<Piece>, val stop: List<Pair<String, Float>>)
    /** A part of a word. A new word begins with a blank. */
    class Piece(val text: String, val frame: Int)
}

/** 16 kHz sound as the small recogniser was taught it: 80 bands, 25 ms at a time, every 10 ms (the usual Kaldi filter bank). */
internal class SoundBands {
    private var kept = FloatArray(RATE)
    private var from = 0L
    private var size = 0
    private var next = 0L

    fun add(samples: FloatArray) {
        if (size + samples.size > kept.size) kept = kept.copyOf(max(kept.size * 2, size + samples.size))
        samples.copyInto(kept, size)
        size += samples.size
    }

    /** The next 10 ms, or null until enough sound is there. */
    fun next(): FloatArray? {
        val start = next * HOP - (LENGTH - HOP) / 2
        if (start + LENGTH > from + size) return null
        val re = FloatArray(FFT)
        val im = FloatArray(FFT)
        var mean = 0f
        for (i in 0 until LENGTH) {
            // Before the first sample the sound is mirrored.
            val at = (start + i).let { if (it < 0) -it - 1 else it }
            re[i] = kept[(at - from).toInt()]
            mean += re[i]
        }
        mean /= LENGTH
        for (i in 0 until LENGTH) re[i] -= mean
        for (i in LENGTH - 1 downTo 1) re[i] -= 0.97f * re[i - 1]
        re[0] -= 0.97f * re[0]
        for (i in 0 until LENGTH) re[i] *= window[i]
        fft(re, im)
        next++
        val drop = (next * HOP - (LENGTH - HOP) / 2 - from).coerceIn(0, size.toLong()).toInt()
        if (drop > RATE / 2) { kept.copyInto(kept, 0, drop, size); size -= drop; from += drop }
        return FloatArray(BANDS) { b ->
            var sum = 0f
            val weights = bands[b].second
            for (k in weights.indices) { val i = bands[b].first + k; sum += weights[k] * (re[i] * re[i] + im[i] * im[i]) }
            ln(max(sum, Math.ulp(1f)))
        }
    }

    companion object {
        const val RATE = 16_000
        const val HOP = 160
        const val LENGTH = 400
        const val BANDS = 80
        private const val FFT = 512
        private val window = FloatArray(LENGTH) { (0.5 - 0.5 * cos(2 * Math.PI * it / (LENGTH - 1))).pow(0.85).toFloat() }
        private fun mel(hz: Double) = 1127.0 * ln(1 + hz / 700.0)
        private val bands: List<Pair<Int, FloatArray>> = run {
            val low = mel(20.0)
            val step = (mel(RATE / 2 - 400.0) - low) / (BANDS + 1)
            List(BANDS) { b ->
                val left = low + b * step
                val all = (0 until FFT / 2).associateWith { i ->
                    val m = mel(i * RATE.toDouble() / FFT)
                    if (m <= left || m >= left + 2 * step) 0.0 else if (m <= left + step) (m - left) / step else (left + 2 * step - m) / step
                }.filterValues { it > 0 }
                all.keys.min() to FloatArray(all.size) { all.getValue(all.keys.min() + it).toFloat() }
            }
        }
        private val turnRe = FloatArray(FFT / 2) { cos(2 * Math.PI * it / FFT).toFloat() }
        private val turnIm = FloatArray(FFT / 2) { -sin(2 * Math.PI * it / FFT).toFloat() }

        private fun fft(re: FloatArray, im: FloatArray) {
            var j = 0
            for (i in 1 until FFT) {
                var bit = FFT shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
            }
            var length = 2
            while (length <= FFT) {
                for (i in 0 until FFT step length) for (k in 0 until length / 2) {
                    val c = turnRe[k * (FFT / length)]
                    val s = turnIm[k * (FFT / length)]
                    val a = i + k
                    val b = a + length / 2
                    val x = re[b] * c - im[b] * s
                    val y = re[b] * s + im[b] * c
                    re[b] = re[a] - x; im[b] = im[a] - y
                    re[a] += x; im[a] += y
                }
                length *= 2
            }
        }
    }
}

/**
 * One stream of sound checked by the small recogniser on the phone. It writes what it hears, and beside it a part trained on
 * nothing but this says how sure it is that the word was "stop" or "cancel": the recogniser alone writes "step" or "stuff" for every
 * fifth real "stop". What counts as a stop stays with [hears]: a word the sound says is a stop stands in the sentence as that
 * word, so "don't stop" and the warning's own words are read as everywhere else ([SpokenStop]).
 */
internal class StopEar(private val sounds: StopSounds, private val hears: (String) -> Boolean,
                       /** The warning says such a word itself ([SpokenStop.within]): what follows the word shows whose it was, so wait one look. */
                       private val wait: Boolean = false, private val sure: Float = SURE,
                       /** Quiet put before the sound, so that a second stream looks at it between the looks of the first. */
                       ahead: Int = 0) : AutoCloseable {
    private val bands = SoundBands().apply { if (ahead > 0) add(FloatArray(ahead)) }
    private val frames = ArrayDeque<FloatArray>()
    private class Word(val text: StringBuilder, val frame: Int)
    private val words = ArrayList<Word>()
    private val stops = ArrayList<Pair<String, Int>>()
    private var frame = 0
    /** How long each look took, in microseconds. */
    val looks = ArrayList<Long>()

    /** The next sound. The sentence so far when it is a stop, otherwise null. */
    fun hear(samples: FloatArray): String? {
        bands.add(samples)
        while (true) frames.addLast(bands.next() ?: break)
        while (frames.size >= NEED) {
            val began = System.nanoTime()
            val heard = sounds.next(Array(NEED) { frames[it] })
            repeat(STEP) { frames.removeFirst() }
            val said = verdict(heard)
            looks += (System.nanoTime() - began) / 1_000
            if (said != null) return said
        }
        return null
    }

    private fun verdict(heard: StopSounds.Heard): String? {
        for (piece in heard.pieces) {
            if (piece.text.startsWith(BLANK) || words.isEmpty()) words += Word(StringBuilder(piece.text.removePrefix(BLANK)), piece.frame)
            else words.last().text.append(piece.text)
        }
        for ((i, stop) in heard.stop.withIndex()) if (stop.second > sure) stops += stop.first to frame + i
        val before = frame
        frame += heard.stop.size
        val due = if (wait) before else frame
        fun line(some: List<Word>) = some.joinToString(" ") { it.text }
        // A pause ends a sentence: "No, don't!" and, a moment later, "Stop!" is a stop. The warning's own words are compared as a whole.
        val last = if (wait) 0 else (words.size - 1 downTo 1).firstOrNull { words[it].frame - words[it - 1].frame > PAUSE } ?: 0
        val sentence = words.drop(last)
        // The words as written. Of a sentence that waits, a word from this look is not checked yet.
        val fresh = sentence.lastOrNull().let { it != null && it.frame >= due && SpokenStop.within(it.text.toString()) }
        line(if (fresh) sentence.dropLast(1) else sentence).let { if (it.isNotBlank() && hears(it)) return it }
        for ((word, at) in stops.filter { it.second < due }) {
            // What was written while the word was being said is the word itself, perhaps misheard.
            val earlier = sentence.filter { it.frame < at - WORD }
            val same = wait || earlier.isEmpty() || at - WORD - earlier.last().frame <= PAUSE
            val said = (line(if (same) earlier else emptyList()) + " $word " + line(sentence.filter { it.frame > at })).trim()
            if (hears(said)) return said
        }
        stops.removeAll { it.second < due }
        return null
    }

    override fun close() = sounds.close()

    companion object {
        /** Frames of 10 ms: one look takes [NEED] and moves on by [STEP]. */
        const val NEED = 45
        const val STEP = 32
        const val BLANK = "\u2581"
        /** From the start of a spoken stop to the moment the ear is sure of it, in frames of 40 ms. */
        private const val WORD = 9
        /** From the start of one word to the start of the next: longer, and a new sentence has begun. */
        private const val PAUSE = 20
        /** Chosen on speakers and recordings of its own, never on a lab round (tools/stop_ear/README.md). */
        const val SURE = 0.87f
    }
}
