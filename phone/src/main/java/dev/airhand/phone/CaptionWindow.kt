package dev.airhand.phone

import java.text.BreakIterator
import kotlin.math.roundToInt

/** A growing transcript. Only its last line can gain words. Measure with the same paint used for drawing. */
internal class CaptionWindow(val width: Int, val limit: Int, private val measure: (String) -> Float) {
    companion object {
        private const val NORMAL_LINES = 2
        fun linesAt(fontScale: Float) = NORMAL_LINES + if (fontScale >= 1.3f) 1 else 0
        private val tokens = Regex("""\S+|\n""")
    }

    private var transcript = ""
    private val rows = ArrayDeque<String>()
    val lines: List<String> get() = rows
    private var leaving = ""

    // Once full, keep room below the resting lines for the first word at the start of every roll.
    val measuredLines: Int get() = if (rows.size == limit) limit + 1 else rows.size

    /** A replacement or correction starts fresh. A repeated measure of the same words is a no-op. */
    enum class Change { RESET, APPEND, ROLL }

    fun update(words: String, animate: Boolean = true): Change {
        if (words == transcript) return if (animate) Change.APPEND else Change.RESET
        val fresh = transcript.isEmpty() || !words.startsWith(transcript)
        if (fresh) {
            transcript = ""
            rows.clear()
        }
        var rolled = false
        fun nextLine() {
            if (rows.size == limit) {
                // If several lines arrive together, finish all but the last roll immediately.
                leaving = rows.removeFirst()
                rolled = true
            }
            rows.addLast("")
        }
        for (token in tokens.findAll(words, transcript.length)) {
            val word = token.value
            if (word == "\n") {
                nextLine()
                continue
            }
            if (rows.isEmpty()) nextLine()
            val separated = token.range.first > 0 && words[token.range.first - 1].isWhitespace()
            val line = rows.last()
            val candidate = if (line.isEmpty() || !separated) line + word else "$line $word"
            if (measure(candidate) <= width) {
                rows[rows.lastIndex] = candidate
                continue
            }
            if (separated && line.isNotEmpty()) nextLine()
            if (rows.last().isEmpty() && measure(word) <= width) {
                rows[rows.lastIndex] = word
                continue
            }
            // An overlong word or the continuation of a partial word. Keep the part already on screen.
            val chars = BreakIterator.getCharacterInstance().apply { setText(word) }
            var start = chars.first()
            var end = chars.next()
            while (end != BreakIterator.DONE) {
                val part = word.substring(start, end)
                if (rows.last().isNotEmpty() && measure(rows.last() + part) > width) nextLine()
                rows[rows.lastIndex] += part
                start = end
                end = chars.next()
            }
        }
        transcript = words
        return when {
            fresh || !animate -> Change.RESET
            rolled -> Change.ROLL
            else -> Change.APPEND
        }
    }

    /** Move every line by the same whole pixels. Only the departing line has a clip edge.
     * At rest [progress] is 1. The newest words are drawn even at 0. */
    fun frame(progress: Float, top: Int, step: Int, draw: (text: String, y: Int, clipTop: Int?) -> Unit) {
        val offset = (progress * step).roundToInt()
        if (offset < step) draw(leaving, top - offset, top)
        for (i in rows.indices) draw(rows[i], top + (i + 1) * step - offset, null)
    }
}
