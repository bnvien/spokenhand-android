package dev.airhand.phone

import android.content.Context
import android.view.View

/**
 * The camera of a live call, as its button and its window see it. Whoever owns the camera implements this: [PhoneCamera]
 * on its own, or the call's connection when it sends the video. Main thread only.
 */
internal interface LiveCamera {
    enum class State { OFF, STARTING, ON }

    /** OFF at the start of every call. */
    val state: State
    /** The camera facing the owner is in use. The back camera is first in every call. */
    val front: Boolean
    /** Width over height of the upright picture, for the size of the small window. */
    val aspect: Float

    /** The camera permission is granted when this is called. */
    fun on()
    /** Safe in any state. The camera is released, also while it is still starting. */
    fun off()
    /** The phone went dark or was locked: off, and its last picture is not kept either. */
    fun lock() = off()
    /** Switches between the back and the front camera. */
    fun turn()

    /**
     * A new view that draws the live picture. Folding and rotation build the window again and ask for another one: only
     * the last one is fed. The view fills the whole screen or a small window, and changes between them while the camera
     * runs: it must fill any size without stretching the picture.
     */
    fun preview(context: Context): View

    /** Called after every change of [state], [front] or [aspect]. Set by the overlay. */
    var changed: () -> Unit
    /** One short line for the owner when the camera could not start or was taken away. [state] is OFF by then. */
    var failed: (String) -> Unit
}

/** The camera button exists only in a call with GPT Live 1.2, while the setting shows it. */
internal object CameraButton {
    const val REFUSED = "Camera not allowed."
    const val BUSY = "Another app is using the camera."
    const val BROKEN = "The camera couldn’t start."

    /** The setting's row in Setup › Calls, and the camera of a new call. */
    fun offered(voiceModel: String) = VoiceAgents.live(voiceModel)
    fun shown(camera: LiveCamera?, setting: Boolean) = camera != null && setting
}

/**
 * Full screen or small. With the camera on, its picture fills the screen. It is small while
 * a request works on the phone, or while something is pointed out on the page, unless the owner enlarges it.
 */
internal data class CameraSize(
    /** A request is running. The page needs the focus then, whatever the size. */
    val running: Boolean = false,
    /** It has acted on the phone. */
    val worked: Boolean = false,
    val enlarged: Boolean = false
) {
    fun begun() = copy(running = true, enlarged = false)
    fun ended() = copy(running = false)
    fun acted() = copy(worked = true)
    fun rested() = if (running) this else CameraSize()
    fun full(marked: Boolean) = enlarged || !worked && !marked
    /** Only an idle full picture takes the focus, for Back. */
    fun focus(marked: Boolean) = !running && full(marked)
}

/** The small window's size and the picture's place in it. */
internal object CameraFrame {
    const val LONG_DP = 160

    /** Width and height for a picture of [aspect] whose longer side is at most [long] and a third of [tall]. */
    fun size(aspect: Float, long: Int, tall: Int, card: Boolean = false): Pair<Int, Int> {
        val side = minOf(long, tall / if (card) 5 else 3).coerceAtLeast(1)
        val ratio = aspect.takeIf { it.isFinite() && it > 0f }?.coerceIn(.5f, 2f) ?: .75f
        return if (ratio < 1f) (side * ratio + .5f).toInt() to side else side to (side / ratio + .5f).toInt()
    }

    /** The upright picture is on its side when the sensor and the display are a quarter turn apart. */
    fun aspect(width: Int, height: Int, sensor: Int, display: Int): Float =
        if (Math.floorMod(sensor - display, 180) == 90) height / width.toFloat() else width / height.toFloat()

    /** The largest 4:3 size up to 1920 wide, enough for the full screen; else the smallest size on offer. */
    fun pick(sizes: List<Pair<Int, Int>>): Pair<Int, Int>? =
        sizes.filter { (w, h) -> w <= 1920 && w * 3 == h * 4 }.maxByOrNull { it.first }
            ?: sizes.minByOrNull { it.first * it.second }
}
