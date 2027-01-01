package dev.airhand.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface

/** Paints a [Drawing], on the glass and on the picture for the chat. */
internal object DrawingInk {
    /** [w] and [h]: the screen in pixels of this [canvas]. [unit]: one dp in them. Words are always SpokenHand's own: bold, with a white edge and nothing behind them. */
    fun draw(canvas: Canvas, drawing: Drawing, w: Int, h: Int, unit: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        for (s in drawing.shapes) {
            val (kind, at) = s.steps.first()
            if (kind == 'T') {
                paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = s.long(at[2], w).coerceIn(11 * unit, 64 * unit)
                val y = s.y(at[1], w, h) - (paint.ascent() + paint.descent()) / 2
                for (edge in listOf(true, false)) {
                    paint.style = if (edge) Paint.Style.STROKE else Paint.Style.FILL
                    paint.strokeWidth = 3 * unit
                    paint.color = if (edge) (if (s.ink == LiveLook.WHITE) 0xFF222222.toInt() else LiveLook.WHITE) else s.ink ?: s.fill!!
                    canvas.drawText(s.words, s.x(at[0], w), y, paint)
                }
                continue
            }
            val path = Path()
            if (kind == 'O') s.box(w, h).let { (l, t, r, b) -> path.addOval(RectF(l, t, r, b), Path.Direction.CW) }
            else for ((step, to) in s.steps) {
                val p = to.chunked(2).flatMap { listOf(s.x(it[0], w), s.y(it[1], w, h)) }
                when (step) { 'M' -> path.moveTo(p[0], p[1]); 'L' -> path.lineTo(p[0], p[1]); 'Q' -> path.quadTo(p[0], p[1], p[2], p[3])
                    'C' -> path.cubicTo(p[0], p[1], p[2], p[3], p[4], p[5]); else -> path.close() }
            }
            s.fill?.let { paint.style = Paint.Style.FILL; paint.color = it; canvas.drawPath(path, paint) }
            s.ink?.let { paint.style = Paint.Style.STROKE; paint.color = it; paint.strokeWidth = s.wide * unit; canvas.drawPath(path, paint) }
        }
    }

    /** The JPEG of [page], a picture in the screen's own pixels, with [drawing] on it, within [front] as on the glass. [density]: of the screen. Recycles [page]. */
    fun on(page: Bitmap, drawing: Drawing, front: Box?, density: Float): ByteArray = try {
        val canvas = Canvas(page)
        front?.let { canvas.clipRect(it.left, it.top, it.right, it.bottom) }
        draw(canvas, drawing, page.width, page.height, density)
        ChatPictures.written(page, ChatPhotos.DRAWING_BYTES, listOf(1f, .7f, .5f))
    } finally { page.recycle() }
}
