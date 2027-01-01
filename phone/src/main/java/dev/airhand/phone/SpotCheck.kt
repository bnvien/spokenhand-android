package dev.airhand.phone

import kotlin.math.abs

/**
 * A touch by position goes to something the screen data does not list, so only the picture can tell that it is still there.
 * Compares the small square around the spot in the picture the planner chose from with the same square just before the touch.
 * One instance per task. The pictures stay on the phone, and neither is kept.
 */
internal class SpotCheck {
    private var held: Pair<Int, Int>? = null

    /**
     * True when the touch must wait for another look. A spot that never rests, such as a playing video, is held back only
     * once: the planner has then seen it change, and choosing it again is its decision. The same goes for a spot whose
     * picture could not be taken in time ([now] is null). Without a picture to compare with, the screen data decides alone.
     */
    fun holds(x: Int, y: Int, before: IntArray?, now: IntArray?): Boolean {
        val again = held?.let { (a, b) -> abs(a - x) <= NEAR && abs(b - y) <= NEAR } == true
        held = null
        if (again || before == null || now != null && !changed(before, now)) return false
        held = x to y
        return true
    }

    companion object {
        const val REASON = "The picture at that spot changed or could not be checked. Nothing was touched. Look again."
        /** Cells on each side of the compared square. */
        const val GRID = 16
        /** Half the side of the square, as a part of the picture's long side: about a fingertip and its surroundings. */
        const val REACH = .03f
        private const val NEAR = 40
        /** A smaller difference in a colour channel is compression, a shadow or a fade. */
        private const val STEP = 28
        private val middle = GRID / 2 - 3..GRID / 2 + 2

        /** A quarter of the square, or a third of its middle, where the finger lands. */
        fun changed(before: IntArray, now: IntArray): Boolean {
            if (before.size != GRID * GRID || now.size != before.size) return false
            var all = 0
            var inner = 0
            for (i in before.indices) {
                val a = before[i]
                val b = now[i]
                if (listOf(16, 8, 0).none { abs((a shr it and 255) - (b shr it and 255)) > STEP }) continue
                all++
                if (i % GRID in middle && i / GRID in middle) inner++
            }
            return all * 4 > before.size || inner * 3 > middle.count() * middle.count()
        }

        /** The compared square in a picture of [width] by [height]: left, top and side. [x] and [y] are thousandths. */
        fun square(x: Int, y: Int, width: Int, height: Int): Triple<Int, Int, Int>? {
            val side = (maxOf(width, height) * REACH * 2).toInt()
            if (side < GRID || side > minOf(width, height)) return null
            return Triple((x * width / 1000 - side / 2).coerceIn(0, width - side), (y * height / 1000 - side / 2).coerceIn(0, height - side), side)
        }
    }
}
