package dev.airhand.phone

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView

/** One look for the small buttons. On is green. Off is grey, with a line through the symbol. */
internal object SmallButton {
    /** Solid, so the disc shows on a dark page too and the page's own words do not shine through. */
    const val GREY = 0xFF666666.toInt()

    /** A 36 dp disc in a 48 dp touch target; [large], a 48 dp disc in a 64 dp one. */
    fun shape(button: ImageButton, large: Boolean = false) {
        button.scaleType = ImageView.ScaleType.FIT_CENTER
        look(button, on = false, large)
    }

    /** The dark edge keeps the light disc visible on a light page. */
    fun look(button: ImageButton, on: Boolean, large: Boolean = false) {
        button.background = InsetDrawable(GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (on) LiveLook.MINT else GREY)
            if (on) setStroke((1.5f * button.resources.displayMetrics.density + .5f).toInt(), LiveLook.INK)
        }, dp(button, if (large) 8 else 6))
        button.imageTintList = ColorStateList.valueOf(if (on) LiveLook.INK else Color.WHITE)
        // After the background, which sets its own inset as the padding: the symbol would fill the disc.
        val pad = dp(button, if (large) 19 else 14)
        button.setPadding(pad, pad, pad, pad)
    }

    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density + .5f).toInt()
}

/**
 * The camera's picture, in its own window under the icon, its buttons and the words. It fills the screen, and is small
 * while Airhand works on the phone. One window for both sizes, so the camera runs on while it changes.
 */
internal class CameraStage(context: Context, private val camera: LiveCamera, private val act: Actions) : FrameLayout(context) {
    interface Actions {
        /** The full picture was touched or the small one tapped, not on its button. A drag is no touch. */
        fun touched()
        /** A finger is on the small picture, until [drop]. */
        fun hold()
        /** That finger has moved this far since it landed. */
        fun drag(dx: Int, dy: Int)
        fun drop()
        fun turn()
        /** The small picture was tapped. */
        fun enlarge()
        fun back()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private val edge = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = dp(18).toFloat()
        setStroke(dp(1).coerceAtLeast(2), LiveLook.EDGE)
    }
    /** Until the first picture. Not the icon's green, which would vanish on it. */
    private val plate = GradientDrawable().apply { setColor(Color.BLACK) }
    private val turn = ImageButton(context).apply {
        id = R.id.live_camera_turn
        SmallButton.shape(this)
        setImageResource(R.drawable.live_camera_turn)
        contentDescription = context.getString(R.string.live_camera_turn)
        setOnClickListener { act.turn() }
    }
    private var picture: View? = null

    init {
        id = R.id.live_camera_window
        visibility = GONE
        background = plate
        clipToOutline = true
        addView(turn, LayoutParams(dp(48), dp(48)))
    }

    /** Off: no picture and no window. */
    fun clear() {
        picture?.let(::removeView)
        picture = null
        visibility = GONE
    }

    /** [corner] is where the switch button sits in the full picture, clear of the icon, and [inset] its margins there. */
    fun show(full: Boolean, corner: Int, inset: android.graphics.Rect) {
        if (picture == null) picture = camera.preview(context).also { addView(it, 0, LayoutParams(-1, -1)) }
        plate.cornerRadius = if (full) 0f else dp(18).toFloat()
        foreground = if (full) null else edge
        val place = turn.layoutParams as LayoutParams
        val gravity = if (full) corner else Gravity.BOTTOM or Gravity.RIGHT
        val margins = if (full) inset else android.graphics.Rect()
        if (place.gravity != gravity || margins != android.graphics.Rect(place.leftMargin, place.topMargin, place.rightMargin, place.bottomMargin)) {
            // Alone on a large picture it is larger than the buttons beside the icon.
            SmallButton.shape(turn, large = full)
            turn.layoutParams = place.apply {
                width = dp(if (full) 64 else 48)
                height = width
                this.gravity = gravity
                setMargins(margins.left, margins.top, margins.right, margins.bottom)
            }
        }
        if (full) setOnClickListener(null) else setOnClickListener { act.enlarge() }
        isClickable = !full
        contentDescription = if (full) null else context.getString(R.string.live_camera_full)
        visibility = VISIBLE
    }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    /** The finger on the small picture, or -1. Read on the screen: the window moves along with it. */
    private var finger = -1
    private var fromX = 0f
    private var fromY = 0f
    private var moved = false
    private var onPicture = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moved = false
                onPicture = !android.graphics.Rect(turn.left, turn.top, turn.right, turn.bottom).contains(event.x.toInt(), event.y.toInt())
                if (isClickable) {
                    finger = event.getPointerId(0)
                    fromX = event.rawX
                    fromY = event.rawY
                    act.hold()
                } else {
                    finger = -1
                    if (onPicture) act.touched()
                }
            }
            MotionEvent.ACTION_MOVE -> event.findPointerIndex(finger).takeIf { finger >= 0 && it >= 0 }?.let { at ->
                val dx = event.getRawX(at) - fromX
                val dy = event.getRawY(at) - fromY
                if (!moved && dx * dx + dy * dy > slop * slop) {
                    moved = true
                    // No tap comes of it, also when it began on the button.
                    MotionEvent.obtain(event).let { it.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(it); it.recycle() }
                }
                if (moved) act.drag(Math.round(dx), Math.round(dy))
            }
            MotionEvent.ACTION_UP -> if (finger >= 0 && !moved && onPicture) act.touched()
        }
        if (!moved) super.dispatchTouchEvent(event)
        val over = when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
            MotionEvent.ACTION_POINTER_UP -> event.getPointerId(event.actionIndex) == finger
            else -> false
        }
        if (over && finger >= 0) { finger = -1; act.drop() }
        // Nothing falls through to the page that the picture hides.
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) act.back()
        return true
    }
}
