package dev.airhand.phone

import android.view.accessibility.AccessibilityNodeInfo.RangeInfo

/**
 * A slider set to a value in one step. The planner types the value, the phone hands it to Android's own action for
 * range values and reads back where the slider stands. Works for whatever offers that action, by no name or app.
 */
internal object SliderLevel {
    /** How long an app may take to move its slider. */
    const val FOLLOW_MS = 600L
    const val NOT_OFFERED = "This control cannot be set to a value. Drag or tap it instead."
    const val NOT_TAKEN = "The app did not take the value. Drag or tap the slider instead."
    const val UNREAD = "The value was sent, but the slider can no longer be read, so where it stands is unknown. Look at the screen."

    private val number = Regex("""[\s\p{Z}]*([+-]?\d+(?:[.,]\d+)?)[\s\p{Z}]*(%?)[\s\p{Z}]*""")

    /** The slider's own number for [text]: a percent of the way from the least to the most, or a number in between. Else null. */
    fun wanted(text: String, type: Int, min: Float, max: Float): Float? {
        val (digits, percent) = number.matchEntire(text)?.destructured ?: return null
        val said = digits.replace(',', '.').toFloatOrNull() ?: return null
        if (max <= min) return null
        val value = if (percent.isEmpty()) said else if (said in 0f..100f) min + (max - min) * said / 100 else return null
        if (value !in min..max) return null
        return if (type == RangeInfo.RANGE_TYPE_INT) Math.round(value).toFloat() else value
    }

    /** It stands where it was sent, give or take a hundredth of its way. */
    fun at(current: Float, wanted: Float, min: Float, max: Float) = kotlin.math.abs(current - wanted) <= (max - min) / 100

    fun unusable(level: String) = "The value was not usable. The slider stands at $level. Type a percent such as 40%, or a number in its range."
    fun stands(level: String) = "The phone set the slider and read it back: it stands at $level."
    fun already(level: String) = "The slider already stands at $level. Nothing had to change."
    /** [moved]: it went somewhere, only not where it was sent. */
    fun missed(level: String, moved: Boolean) = if (moved) "The slider went to $level instead. It may only take certain steps."
        else "The app did not follow: the slider still stands at $level. Drag or tap it instead."
}
