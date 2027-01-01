package dev.airhand.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView

/** Where a large picture stands: [scale] 1 is all of it in view, [x] and [y] how far its middle is from the middle of the screen, in pixels. */
internal class PictureZoom(private val wide: Int, private val high: Int) {
    var scale = 1f; private set
    var x = 0f; private set
    var y = 0f; private set
    private var room = 0 to 0
    /** Pixels of the screen for one of the picture's, all of it in view. */
    var fit = 1f; private set

    /** Another screen, such as an unfolded one: all of the picture again. */
    fun screen(w: Int, h: Int) {
        room = w to h
        fit = minOf(w.toFloat() / wide, h.toFloat() / high)
        scale = 1f; x = 0f; y = 0f
    }

    /** What lies under the fingers, [atX] and [atY] from the middle of the screen, stays under them. */
    fun by(factor: Float, atX: Float, atY: Float) {
        val now = (scale * factor).coerceIn(1f, MOST)
        x = atX - (atX - x) * now / scale
        y = atY - (atY - y) * now / scale
        scale = now
        move(0f, 0f)
    }

    /** No further than the picture's edge, and not at all in a direction in which all of it is in view. */
    fun move(byX: Float, byY: Float) {
        fun most(size: Int, view: Int) = maxOf(0f, (size * fit * scale - view) / 2)
        x = (x + byX).coerceIn(-most(wide, room.first), most(wide, room.first))
        y = (y + byY).coerceIn(-most(high, room.second), most(high, room.second))
    }

    /** Two taps: closer to that place, or all of it again. */
    fun twice(atX: Float, atY: Float) = by(if (scale > 1.05f) 1 / scale else TWICE, atX, atY)

    companion object { const val MOST = 8f; const val TWICE = 2.5f }
}

/** A picture over the whole screen: two fingers zoom, one moves it, two taps go closer and back. A single tap is a click. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class ZoomPicture(context: Context, picture: Bitmap) : ImageView(context) {
    private val zoom = PictureZoom(picture.width, picture.height)
    private val size = picture.width to picture.height
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom.by(d.scaleFactor, d.focusX - width / 2f, d.focusY - height / 2f); place(); return true }
    }).apply { isQuickScaleEnabled = false }
    private val touch = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(from: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean { zoom.move(-dx, -dy); place(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoom.twice(e.x - width / 2f, e.y - height / 2f); place(); return true }
        override fun onSingleTapConfirmed(e: MotionEvent) = performClick()
    })

    init { setImageBitmap(picture); scaleType = ScaleType.MATRIX }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        if (w > 0 && h > 0) { zoom.screen(w, h); place() }
    }

    private fun place() {
        val by = zoom.fit * zoom.scale
        imageMatrix = Matrix().apply { setScale(by, by); postTranslate(width / 2f + zoom.x - size.first * by / 2, height / 2f + zoom.y - size.second * by / 2) }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        touch.onTouchEvent(e)
        return true
    }
}
