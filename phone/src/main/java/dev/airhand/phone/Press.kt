package dev.airhand.phone

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator

/** A button's surface: its tone, the one while a finger is on it, and the short fade back. Android's setting to remove animations ends a fade at once. */
internal class PressFace(private val fill: Int, private val night: Boolean, radius: Float, private val filled: (Int) -> Boolean) : GradientDrawable() {
    private var down = false
    private var seen = 0
    private var fade: ValueAnimator? = null

    init { cornerRadius = radius; show(goal()) }

    private fun show(tone: Int) { seen = tone; setColor(tone) }
    private fun goal(): Int {
        val pressed = ScreenTone.pressed(fill, night, filled(fill))
        // Nothing to see, in the colour it fades from.
        return if (down) pressed else if (fill ushr 24 == 0) pressed and 0xFFFFFF else fill
    }

    fun press(on: Boolean) {
        if (on == down) return
        down = on
        fade?.cancel()
        if (on) show(goal()) else fadeTo(goal())
    }

    private fun fadeTo(tone: Int) {
        fade = ValueAnimator.ofArgb(seen, tone).apply { duration = Press.BACK; addUpdateListener { show(it.animatedValue as Int) }; start() }
    }
}

/**
 * The one pressed look of the app's buttons: at once on touch, and it only looks on. The touch goes to the button as before, so
 * nothing is delayed or swallowed. Android's own pressed state would come a tenth of a second late on a page that scrolls.
 */
internal object Press {
    const val BACK = 150L
    private const val SMALL = .93f
    private val SPRING = PathInterpolator(.2f, 1.5f, .4f, 1f)

    /**
     * How small a button gets. A wide one shrinks by no more than [most] in all: a finger at its end must stay on it, or Android drops
     * the tap.
     */
    fun size(width: Int, height: Int, most: Float) = maxOf(width, height).let { if (it <= 0) 1f else maxOf(SMALL, 1f - most / it) }

    /** [shrink] is for buttons. Rows and cards that open a page only change their tone. */
    @SuppressLint("ClickableViewAccessibility")
    fun look(view: View, face: PressFace, shrink: Boolean) {
        view.background = face
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        val most = view.resources.displayMetrics.density * 8
        var down = false
        fun up() {
            if (!down) return
            down = false
            face.press(false)
            if (shrink) view.animate().scaleX(1f).scaleY(1f).setDuration(BACK).setInterpolator(SPRING).start()
        }
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (view.isEnabled) {
                    down = true
                    face.press(true)
                    if (shrink && ValueAnimator.areAnimatorsEnabled()) size(view.width, view.height, most).let {
                        view.animate().scaleX(it).scaleY(it).setDuration(50).setInterpolator(null).start()
                    }
                }
                MotionEvent.ACTION_MOVE -> if (e.x < -slop || e.y < -slop || e.x >= view.width + slop || e.y >= view.height + slop) up()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> up()
            }
            false
        }
    }
}
