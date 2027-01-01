package dev.airhand.phone

/** What a wish about a volume means on this phone, whose volumes may have 7 steps or 150. Pure numbers. */
internal object VolumeLevel {
    /** A plain up or down, in percent points of the whole range: clearly heard, also where a single step is not. */
    const val PLAIN = 20
    private val signed = Regex("([+-])(\\d{1,3})%?")
    private val plain = Regex("(\\d{1,3})%?")

    /** How far up or down, in percent points, or null for a value that names the level itself. */
    fun points(value: String): Int? = when (value) {
        "up" -> PLAIN
        "down" -> -PLAIN
        else -> signed.matchEntire(value)?.destructured?.let { (sign, n) -> n.toInt().takeIf { it in 1..100 }?.let { if (sign == "-") -it else it } }
    }
    fun percent(value: String): Int? = plain.matchEntire(value)?.groupValues?.get(1)?.toInt()?.takeIf { it in 0..100 }

    /** The step to set. Louder by some amount is never the loudest and quieter is never silence, except from the step next to
     * it: those two are asked for by name. */
    fun target(value: String, now: Int, min: Int, max: Int): Int {
        val points = points(value)
        return when {
            points != null -> {
                val steps = Math.round(kotlin.math.abs(points) * max / 100f).coerceAtLeast(1)
                if (points > 0) minOf(now + steps, maxOf(max - 1, now + 1)) else maxOf(now - steps, minOf(min + 1, now - 1))
            }
            value == "mute" -> min
            value == "max" -> max
            else -> Math.round(checkNotNull(percent(value)) * max / 100f)
        }.coerceIn(min, max)
    }

    fun percentOf(step: Int, max: Int) = if (max == 0) 0 else Math.round(step * 100f / max)

    /** Whether it was done, and in words what was read back. An ending planned with the step is only said when it was. */
    fun outcome(name: String, value: String, before: Int, target: Int, after: Int, max: Int): Pair<Boolean, String> {
        val level = "${percentOf(after, max)}% ($after of $max)"
        return when {
            after != target && after == before -> false to "$name stayed at $level; Android did not change it."
            after != target -> false to "$name is now $level, which is not what was asked. Android did not take the value."
            value == "mute" && after > 0 -> false to "$name cannot be silent on this phone. It is at its lowest, $level."
            after == before && points(value) != null -> false to "$name is already at its ${if (after == max) "highest" else "lowest"}, $level. Nothing changed."
            after == before -> true to "$name was already at $level."
            else -> true to "$name is now $level; it was ${percentOf(before, max)}%."
        }
    }

    /** While a voice plays on the call volume, Android holds apps back to about its loudness, however high the media volume stands.
     * It shows in Android's own numbers: the highest step is not at full loudness then, and [nowDb] is as loud as it. */
    fun capped(nowDb: Float, highestDb: Float) = highestDb < -1f && nowDb >= highestDb
    fun unheard(told: String) = "$told But it sounds no louder: during the call with the owner Android plays apps no louder than about " +
        "${SystemControl.CALL_VOLUME.wire}. Raise that as well, or say so."

    /** For the planner, once a request: where each volume stands, and which one Airhand's own voice uses in a call with it. */
    fun line(levels: List<Pair<SystemControl, Int>>, talking: Boolean, capped: Boolean = false): String = if (levels.isEmpty()) "" else
        "Volumes now: " + levels.joinToString { (control, percent) -> "${control.wire} $percent%" } + "." +
            if (talking) " Your own voice plays on ${SystemControl.CALL_VOLUME.wire} now; sound of apps on ${SystemControl.MEDIA_VOLUME.wire}." +
                (if (capped) " Now Android plays apps no louder than about ${SystemControl.CALL_VOLUME.wire}, so louder apps need both raised." else "") else ""
}
