package dev.airhand.phone

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Region
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.AttachedSurfaceControl
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/** The close target and scroll indicator share a strip outside the text, even midway through a page. */
internal object AnswerLayout {
    const val CLOSE = "Close answer"
    const val TARGET_DP = 48
    const val DISC_DP = 28
    const val INSET_DP = 14

    fun width(available: Int, density: Float) = minOf(available, (600 * density + .5f).toInt())
    fun viewport(available: Int, inset: Int) = (available / 2 - 2 * inset).coerceAtLeast(0)

    // A full rolling caption needs a spare line while the old line rolls out.
    fun captionRows(view: LiveView, modelOnly: Boolean, folded: Boolean, scale: Float) =
        if (modelOnly && view.detail != null && !folded && view.mode != LiveView.Mode.PAUSED)
            CaptionWindow.linesAt(scale) + 1 else 0

    // Consulted links are appended last. Use their ranges, never the wording of the answer.
    fun footerStart(display: AnswerCard.Display, consulted: Int): Int? {
        val first = display.links.getOrNull(display.links.size - consulted) ?: return null
        return display.body.lastIndexOf("\n\n", first.start).takeIf { it >= 0 }?.plus(2)
    }
}

/** What a saved photo leaves of the card's height for the answer and the date, until it is tapped. */
private const val UNDER_SHOT_DP = 72

/** The touchable part of the overlay: the pill, its tools and the answer card. */
internal class LivePill(context: Context, private val act: Actions, private val camera: LiveCamera? = null) : LinearLayout(context) {
    interface Actions {
        /** A finger landed on the pill. */
        fun touched() {}
        fun stop()
        fun mute(on: Boolean)
        fun camera(on: Boolean) {}
        fun resume()
        fun clearMarks()
        fun dismissCard()
        fun pinCard()
        fun tools(open: Boolean)
        /** The field needs the keyboard, so the window must be able to take focus. */
        fun typing()
        fun typed(text: String)
        /** The thumbs-down after a request: flags its recording. Never touches a run. */
        fun flag() {}
        /** 0 hides the button, 1 offers 👎, 2 offers a spoken note for the flagged request. */
        fun flagState() = 0
        fun drag(dx: Int, dy: Int, done: Boolean)
        fun otherEnd()
        /** A touch outside this window, at its place on the screen. */
        fun outside(x: Int, y: Int)
    }

    // This is the root of its own translucent window. Clear old pixels when the panel
    // shrinks back to the icon, including the transparent margin around the disc.
    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        canvas.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        super.dispatchDraw(canvas)
    }

    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density + .5f).toInt()
    private fun round(color: Int, radius: Int, edge: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (edge != null) setStroke(dp(1).coerceAtLeast(2), edge)
    }

    val bars = LiveBars(context)
    private val status = text(14f, LiveLook.WHITE, bold = true).apply {
        id = R.id.live_status
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val caption = OutlineText.caption(context).apply {
        id = R.id.live_caption
        // Large text needs more lines for the same words. Set for each caption in show().
        maxLines = LiveView.captionLines(LiveView.Caption.HEARD, resources.configuration.fontScale)
        ellipsize = TextUtils.TruncateAt.END
    }
    private val body = Body().apply {
        id = R.id.live_body
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(dp(14), dp(6), dp(10), dp(6))
        addView(bars)
        addView(column().apply {
            setPadding(dp(8), 0, 0, 0)
            addView(status)
        }, LayoutParams(0, -2, 1f))
        setOnClickListener { act.tools(tools.visibility != VISIBLE) }
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
                val open = tools.visibility == VISIBLE
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,
                    context.getString(if (open) R.string.live_shut else R.string.live_open)))
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.live_body, context.getString(R.string.live_move)))
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == R.id.live_body) { act.otherEnd(); return true }
                // With TalkBack a touch is only explored, so a double-tap on the pill is what stops Airhand's speech.
                if (action == AccessibilityNodeInfo.ACTION_CLICK) act.touched()
                return super.performAccessibilityAction(host, action, args)
            }
        }
    }
    private val stop = button(R.id.live_stop, R.string.stop, LiveLook.PEACH) { act.stop() }.apply {
        contentDescription = context.getString(R.string.live_stop_spoken)
        // Stop stays the larger target, with a clear gap from the microphone beside it.
        minWidth = dp(72)
        minimumWidth = dp(72)
        (layoutParams as LayoutParams).marginStart = dp(12)
    }
    // A 28dp disc in a 48dp touch target. The microphone left of the fixed icon, the camera
    // right of it. A lone button is balanced on the other side.
    private val leftBalance = android.widget.Space(context)
    private val rightBalance = android.widget.Space(context)
    private val mic = micButton(R.id.live_mute).also(SmallButton::shape)
    private val lens = roundButton(R.id.live_camera) { act.camera(camera?.state == LiveCamera.State.OFF) }.also(SmallButton::shape)
    /** Room for the small camera picture, between the icon and its words. The picture has its own window ([CameraStage]). */
    private val window = android.widget.Space(context).apply { visibility = GONE }
    private val resume = button(R.id.live_continue, R.string.live_continue, LiveLook.MINT) { act.resume() }
    /** The line of a run that maps an app: words and one small button on a dark chip, as wide as they need. */
    private val chipWords = text(14f, LiveLook.WHITE).apply { id = R.id.live_line; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val chipButton = text(14f, LiveLook.CHIP_WORDS, bold = true).apply {
        // It looks as high as its words need, and can be touched on 48 dp.
        background = android.graphics.drawable.InsetDrawable(RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), round(LiveLook.CHIP_BUTTON, 16), null), 0, dp(8), 0, dp(8))
        id = R.id.live_skip
        gravity = Gravity.CENTER
        minHeight = dp(48)
        minWidth = dp(56)
        setPadding(dp(13), 0, dp(13), 0)
        isFocusable = true
        setText(R.string.live_go_on)
        setOnClickListener { act.resume() }
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name }
        }
    }
    private val chip = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        background = round(LiveLook.CHIP, 24)
        visibility = GONE
        addView(chipWords, LayoutParams(-2, -2))
        addView(chipButton, LayoutParams(-2, -2).apply { marginStart = dp(11); marginEnd = dp(7) })
    }
    private val clear = button(R.id.live_clear, R.string.live_clear, LiveLook.MINT) { act.clearMarks() }.apply {
        // The drawn labels are not readable by TalkBack, so this button carries them when it appears.
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val flag = button(R.id.live_flag, R.string.live_flag, LiveLook.MINT) { act.flag() }
    private val extras = row().apply {
        setPadding(dp(10), 0, dp(6), dp(6))
        addView(resume, share())
    }
    private val field = EditText(context).apply {
        id = R.id.live_field
        hint = context.getString(R.string.live_field_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        filters = arrayOf(InputFilter.LengthFilter(300))
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        isSingleLine = true
        textSize = 16f
        setTextColor(LiveLook.INK)
        setHintTextColor(LiveLook.QUIET)
        background = round(LiveLook.PAPER, 14)
        minimumHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { act.typing() }
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP) act.typing()
            false
        }
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) send()
            true
        }
    }
    private val tools = column().apply {
        visibility = GONE
        setPadding(dp(10), dp(2), dp(6), dp(6))
        addView(row().apply {
            addView(field, LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
            addView(button(R.id.live_send, R.string.live_send, LiveLook.MINT) { send() }.apply {
                contentDescription = context.getString(R.string.live_send_spoken)
            })
        })
        addView(row().apply {
            addView(button(R.id.live_close, R.string.live_close, LiveLook.MINT) { act.tools(false) }.apply {
                contentDescription = context.getString(R.string.live_shut)
            }, share())
        })
    }

    // No coloured rings. A wave in the icon moves while the owner speaks and holds still
    // in pauses; a stopped or paused session turns the whole icon a dim grey.
    private var heardLevel = 0f
    private var shownLevel = 0f
    private var phase = 0f
    private var lastFrame = 0L
    private var ripple = 0f
    private var working = false
    /** Until the voice is connected and can answer, the bars breathe, dim, so talking too early
     * is visibly not yet a conversation. The start sound plays when it is ready. */
    private var connecting = false
    private var breath = 0f
    // Suppress only this drawing. Stop stays laid out, accessible and clickable from frame one.
    private val stopDrawing = StopIconDrawing()
    var drawingWave: Boolean
        get() = stopDrawing.wave
        set(value) {
            stopDrawing.wave = value
            icon.invalidate()
        }

    /** A small button beside the icon shows, so the entry fades it in. */
    val besideVisible get() = mic.visibility == VISIBLE || lens.visibility == VISIBLE

    fun entryFrame(waving: Boolean, opacity: Float) {
        if (drawingWave != waving) drawingWave = waving
        for (button in listOf(mic, lens)) {
            button.alpha = opacity
            button.isClickable = opacity == 1f
            button.isFocusable = button.isClickable
            button.importantForAccessibility = if (button.isClickable) IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    /** Copy only the small buttons. The ink must never retain a control or its listeners. */
    fun departingButtons(): ButtonImages? = listOf(mic, lens).mapNotNull { button ->
        if (!button.isShown || button.alpha <= 0f || button.width == 0 || button.height == 0) return@mapNotNull null
        val at = IntArray(2).also(button::getLocationOnScreen)
        val image = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
        button.draw(Canvas(image))
        ButtonImage(image, at[0].toFloat(), at[1].toFloat(), button.alpha)
    }.takeIf { it.isNotEmpty() }?.let(::ButtonImages)

    class ButtonImage(val image: Bitmap, val x: Float, val y: Float, val opacity: Float)
    class ButtonImages(private val all: List<ButtonImage>) {
        private val paint = Paint()
        fun draw(canvas: Canvas, fraction: Float) {
            for (one in all) {
                paint.alpha = (255 * one.opacity * fraction).toInt()
                canvas.drawBitmap(one.image, one.x, one.y, paint)
            }
        }
    }

    private val iconAt = IntArray(2)
    fun iconDisc(): Box? {
        if (!icon.isShown || icon.windowVisibility != VISIBLE || alpha == 0f || icon.width == 0) return null
        icon.getLocationOnScreen(iconAt)
        return Box(iconAt[0] + icon.paddingLeft, iconAt[1] + icon.paddingTop,
            iconAt[0] + icon.width - icon.paddingRight, iconAt[1] + icon.height - icon.paddingBottom)
    }

    private val icon = object : android.widget.ImageView(context) {
        // The Airhand mark drawn live (shared/res/drawable/mark.xml, 48 units): a dark disc with five bars.
        // The bars themselves are the wave; they move with the owner's voice.
        private val disc = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF11443E.toInt() }
        private val bar = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB8F5DB.toInt()
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB8F5DB.toInt() }
        // The full square still accepts taps. Clip the entire view (including framework
        // highlights), not only the animated bars. Reuse the path between frames.
        private val discClip = android.graphics.Path()
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val radius = minOf(w - paddingLeft - paddingRight, h - paddingTop - paddingBottom) / 2f
            discClip.rewind()
            if (radius > 0f) discClip.addCircle(w / 2f, h / 2f, radius, android.graphics.Path.Direction.CW)
        }

        override fun draw(canvas: android.graphics.Canvas) {
            if (drawingWave) return
            val save = canvas.save()
            canvas.clipPath(discClip)
            super.draw(canvas)
            canvas.restoreToCount(save)
            stopDrawing.drawn()
        }

        private val xs = floatArrayOf(10f, 17f, 24f, 31f, 38f)
        private val rest = floatArrayOf(2f, 8f, 14f, 8f, 2f)
        private val most = floatArrayOf(12f, 16f, 18f, 16f, 12f)
        override fun onDraw(canvas: android.graphics.Canvas) {
            if (colorFilter != null) return super.onDraw(canvas)
            val now = android.os.SystemClock.uptimeMillis()
            val step = if (lastFrame == 0L) 16f else (now - lastFrame).coerceIn(0, 100).toFloat()
            lastFrame = now
            shownLevel = maxOf(heardLevel, shownLevel - step / 600f).coerceIn(0f, 1f)
            val speaking = !muted && shownLevel > 0.06f
            if (speaking) phase += step / 1000f * 10f
            // While a task runs, the bars become five small dots that light up one after
            // another, left to right, like typing dots (the voice wave wins). A ripple of the bars looked too much
            // like speaking.
            // Mute only stops the owner's wave: a still icon looked as if the task had stopped.
            val rippling = working && !speaking
            val breathing = connecting && !working
            if (breathing) breath += step / 1000f * 4.2f
            if (rippling) ripple += step / 200f
            val size = minOf(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
            val unit = size / 48f
            canvas.save()
            canvas.translate(paddingLeft + (width - paddingLeft - paddingRight - size) / 2f,
                paddingTop + (height - paddingTop - paddingBottom - size) / 2f)
            canvas.drawCircle(24f * unit, 24f * unit, 24f * unit, disc)
            bar.strokeWidth = 3.5f * unit
            if (rippling) {
                // One dot lit at a time, then a short pause before the next round.
                val lit = ripple % (xs.size + 1.5f) - .5f
                for (i in xs.indices) {
                    val glow = (1f - abs(i - lit)).coerceIn(0f, 1f)
                    dot.alpha = (90 + 165 * glow).toInt()
                    canvas.drawCircle(xs[i] * unit, 24f * unit, (2f + 1.2f * glow) * unit, dot)
                }
            } else if (breathing) {
                // All five bars at rest height, fading slowly in and out together (about 1.5 s a breath).
                bar.alpha = (60 + 110 * (.5f + .5f * Math.sin(breath.toDouble()).toFloat())).toInt()
                for (i in xs.indices) canvas.drawLine(xs[i] * unit, (24f - rest[i]) * unit, xs[i] * unit, (24f + rest[i]) * unit, bar)
                bar.alpha = 255
            } else for (i in xs.indices) {
                val wave = if (speaking) .5f + .5f * Math.sin((phase + i * 1.3f).toDouble()).toFloat() else 0f
                val half = rest[i] + (most[i] - rest[i]) * shownLevel * wave
                canvas.drawLine(xs[i] * unit, (24f - half) * unit, xs[i] * unit, (24f + half) * unit, bar)
            }
            canvas.restore()
            if (speaking || rippling || breathing) postInvalidateOnAnimation()
        }
    }.apply {
        id = R.id.live_stop
        setImageResource(R.drawable.mark)
        contentDescription = context.getString(R.string.live_stop_spoken)
        background = null
        setPadding(dp(6), dp(6), dp(6), dp(6))
        setOnClickListener { act.stop() }
    }

    /** The owner's microphone level, 0 to 1: the icon's wave moves while it is up. */
    fun voiceLevel(value: Float) {
        if (muted) return
        heardLevel = value
        if (value > 0.06f) icon.postInvalidateOnAnimation()
    }
    // The model's words centred under the icon, in a see-through box with a coloured border.
    // White text with a dark shadow stays readable on any wallpaper; the green border matches the icon's ring.
    private val words = column().apply {
        background = null
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(14), dp(8), dp(14), dp(10))
        caption.gravity = Gravity.CENTER_HORIZONTAL
        caption.textAlignment = TEXT_ALIGNMENT_CENTER
        addView(caption)
    }
    private val capsule = column().apply {
        addView(row().apply {
            addView(leftBalance, LayoutParams(dp(48), dp(48)))
            addView(mic, LayoutParams(dp(48), dp(48)))
            addView(icon, LayoutParams(dp(66), dp(66)))
            addView(lens, LayoutParams(dp(48), dp(48)))
            addView(rightBalance, LayoutParams(dp(48), dp(48)))
            addView(clear, LayoutParams(-2, -2).apply { marginStart = dp(8) })
            addView(flag, LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }, -2, -2)
        addView(window, LayoutParams(dp(CameraFrame.LONG_DP), dp(CameraFrame.LONG_DP)).apply { topMargin = dp(6) })
        addView(words, LayoutParams(-2, -2).apply { topMargin = dp(6) })
        addView(chip, LayoutParams(-2, -2).apply { topMargin = dp(6) })
        addView(extras, -1, -2)
        addView(tools, -1, -2)
    }

    private val asked = text(13f, LiveLook.SOFT).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val answer = text(16f, LiveLook.WHITE).apply {
        setLinkTextColor(LiveLook.MINT)
        setLineSpacing(0f, 1.12f)
    }
    /** A saved photo above the answer, never cut: a spot number at its edge may be what counts. A tap shows it as wide as the card. */
    private val shot = object : android.widget.ImageView(context) {
        override fun onMeasure(width: Int, height: Int) {
            val image = drawable ?: return super.onMeasure(width, height)
            val wide = MeasureSpec.getSize(width)
            val full = wide * image.intrinsicHeight / image.intrinsicWidth.coerceAtLeast(1)
            val high = if (isSelected) full else minOf(full, maxOf(room - dp(UNDER_SHOT_DP), dp(96)))
            setMeasuredDimension(high * image.intrinsicWidth / image.intrinsicHeight.coerceAtLeast(1), high)
        }
    }.apply {
        scaleType = android.widget.ImageView.ScaleType.FIT_XY
        background = round(LiveLook.PINE, 14)
        clipToOutline = true
        contentDescription = "Saved photo"
        visibility = GONE
        setOnClickListener { isSelected = !isSelected; requestLayout() }
    }
    private val taken = text(12f, LiveLook.alpha(LiveLook.SOFT, .8f)).apply { visibility = GONE }
    private val told = column().apply {
        addView(shot, LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        addView(answer)
        addView(taken, LayoutParams(-2, -2).apply { topMargin = dp(4) })
    }
    private var shownAnswer: AnswerCard? = null
    private var room = 0
    private val pages = object : ScrollView(context) {
        override fun onMeasure(width: Int, height: Int) =
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST))
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            if (t != oldt && card.visibility == VISIBLE) {
                card.invalidate()
                act.pinCard()
            }
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(told)
    }
    private val closeAnswer = object : ImageButton(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1.8f * density
            strokeCap = Paint.Cap.ROUND
        }
        override fun onDraw(canvas: Canvas) {
            val x = width / 2f
            val y = height / 2f
            val r = dp(5).toFloat()
            ink.color = LiveLook.alpha(LiveLook.MINT, if (isPressed) .32f else .14f)
            canvas.drawCircle(x, y, dp(AnswerLayout.DISC_DP) / 2f, ink)
            ink.color = LiveLook.SOFT
            canvas.drawLine(x - r, y - r, x + r, y + r, ink)
            canvas.drawLine(x - r, y + r, x + r, y - r, ink)
        }
    }.apply {
        background = null
        contentDescription = AnswerLayout.CLOSE
        setOnClickListener { act.dismissCard() }
    }
    private val card: FrameLayout = object : FrameLayout(context) {
        private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LiveLook.alpha(LiveLook.MINT, .7f) }
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val range = told.height - pages.height
            val track = height - closeAnswer.height - dp(18)
            if (range <= 0 || track <= 0) return
            val length = (track * pages.height.toFloat() / told.height).coerceIn(minOf(dp(24), track).toFloat(), track.toFloat())
            val top = closeAnswer.height + (track - length) * pages.scrollY / range
            val center = width - closeAnswer.width / 2f
            val radius = dp(4) / 2f
            canvas.drawRoundRect(center - radius, top, center + radius, top + length, radius, radius, thumb)
        }
    }.apply {
        visibility = GONE
        background = round(LiveLook.PINE, 22, LiveLook.EDGE)
        val target = dp(AnswerLayout.TARGET_DP)
        val inset = dp(AnswerLayout.INSET_DP)
        addView(column().apply {
            setPadding(dp(16), inset, target, inset)
            addView(asked)
            addView(pages, -1, -2)
        })
        addView(closeAnswer, FrameLayout.LayoutParams(target, target, Gravity.TOP or Gravity.RIGHT))
    }

    private var muted = false

    init {
        orientation = VERTICAL
        addView(capsule, -1, -2)
        addView(card, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        // After a key, such as the Enter behind an address SpokenHand typed, Android marks a button with a grey square.
        unmarked(this)
    }
    private fun unmarked(view: View) {
        view.defaultFocusHighlightEnabled = false
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) unmarked(view.getChildAt(i))
    }

    fun usableStop(): Boolean {
        val rect = android.graphics.Rect()
        return stopDrawing.ready && icon.isAttachedToWindow && icon.isShown && icon.isEnabled && icon.isClickable &&
            icon.alpha > 0f && alpha > 0f && windowVisibility == VISIBLE && icon.getGlobalVisibleRect(rect) &&
            rect.width() == icon.width && rect.height() == icon.height
    }

    /** Where the icon sits inside the measured pill, so the pill can put it exactly on the floating button. */
    fun iconOffset(): android.graphics.Point {
        layout(0, 0, measuredWidth, measuredHeight)
        val box = android.graphics.Rect(0, 0, icon.width, icon.height)
        offsetDescendantRectToMyCoords(icon, box)
        return android.graphics.Point(box.left, box.top)
    }

    /** The camera's button, and the room for its small picture. [tall] is the room on the screen. */
    private fun showCamera(allowed: Boolean, small: Boolean, tall: Int, card: Boolean) {
        val camera = camera
        lens.visibility = if (allowed) VISIBLE else GONE
        val on = allowed && camera != null && camera.state != LiveCamera.State.OFF
        SmallButton.look(lens, on)
        lens.setImageResource(if (on) R.drawable.live_camera else R.drawable.live_camera_none)
        lens.contentDescription = context.getString(if (on) R.string.live_camera_off else R.string.live_camera_on)
        window.visibility = if (on && small) VISIBLE else GONE
        if (!on || camera == null) return
        val (width, height) = CameraFrame.size(camera.aspect, dp(CameraFrame.LONG_DP), tall, card)
        val size = window.layoutParams
        if (size.width != width || size.height != height) window.layoutParams = size.apply { this.width = width; this.height = height }
    }

    /** The small picture's width and height, wherever it stands. */
    fun cameraSize() = window.layoutParams.width to window.layoutParams.height

    /** Where the small picture goes inside the measured pill. */
    fun cameraSpot(): Box? {
        if (window.visibility != VISIBLE) return null
        layout(0, 0, measuredWidth, measuredHeight)
        val box = android.graphics.Rect(0, 0, window.width, window.height)
        offsetDescendantRectToMyCoords(window, box)
        return box.box()
    }

    /** The room for the first lines of the words inside the measured pill, also before there are any. */
    fun wordsRoom(): Box {
        layout(0, 0, measuredWidth, measuredHeight)
        val beside = if (window.visibility == VISIBLE) window else icon.parent as View
        val at = android.graphics.Rect(0, 0, beside.width, beside.height)
        offsetDescendantRectToMyCoords(beside, at)
        val metrics = caption.paint.fontMetricsInt
        // A rolling caption has one more line while the oldest rolls out.
        val rows = CaptionWindow.linesAt(resources.configuration.fontScale) + 1
        val tall = dp(6) + words.paddingTop + words.paddingBottom + caption.paddingTop + caption.paddingBottom +
            rows * (metrics.bottom - metrics.top + dp(2))
        return Box(0, at.bottom, measuredWidth, at.bottom + tall)
    }

    /** The icon with the buttons beside it, inside the measured pill. */
    fun iconRow(): Box {
        layout(0, 0, measuredWidth, measuredHeight)
        val row = icon.parent as View
        return android.graphics.Rect(0, 0, row.width, row.height).also { offsetDescendantRectToMyCoords(row, it) }.box()
    }

    /** Where the owner's picture lies under this window, on the screen. It takes its touches there, except on a control. */
    fun under(picture: Box?) {
        if (picture == beneath) return
        beneath = picture
        touches()
    }
    private var beneath: Box? = null
    /** Where Airhand's own finger touches the page next, on the screen. Only there the pill lets a touch through, Stop included. */
    fun way(spots: List<Box>) {
        if (spots == way) return
        way = spots
        touches()
    }
    private var way = emptyList<Box>()
    /** The window stands elsewhere, without a new layout. */
    fun moved() { if (way.isNotEmpty()) touches() }
    /** The icon and the small buttons beside it, on the screen. */
    @Volatile var buttons = emptyList<Box>()
        private set
    private var touchable: Region? = null
    private var touchRoot: AttachedSurfaceControl? = null

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        touches()
    }

    private fun touches() {
        // The panel is as wide as its words can be. In the small picture's row the picture and the page keep their touches.
        val root = rootSurfaceControl ?: return
        val lower = beneath
        val region = (if (window.visibility != VISIBLE) lower?.let { picture ->
            val at = (layoutParams as? android.view.WindowManager.LayoutParams) ?: return@let null
            Region(0, 0, width, height).apply {
                op(android.graphics.Rect(picture.left - at.x, picture.top - at.y, picture.right - at.x, picture.bottom - at.y), Region.Op.DIFFERENCE)
                for (part in listOf(icon.parent as View, extras, tools, card)) if (part.isShown) {
                    val own = android.graphics.Rect(0, 0, part.width, part.height)
                    offsetDescendantRectToMyCoords(part, own)
                    op(own, Region.Op.UNION)
                }
            }
        } else {
            val at = android.graphics.Rect(0, 0, window.width, window.height)
            offsetDescendantRectToMyCoords(window, at)
            Region(0, 0, width, height).apply {
                op(android.graphics.Rect(0, at.top, width, at.bottom), Region.Op.DIFFERENCE)
            }
        }) ?: Region(0, 0, width, height)
        // Beside the icon and its small buttons the row is empty: a touch there is for the page, such as the chat's own round
        // buttons, which stand on the same line. On the folded screen the panel reaches over both of them.
        val row = icon.parent as android.view.ViewGroup
        fun own(part: View) = android.graphics.Rect(0, 0, part.width, part.height).also { offsetDescendantRectToMyCoords(part, it) }
        region.op(own(row).apply { left = 0; right = this@LivePill.width }, Region.Op.DIFFERENCE)
        val small = (0 until row.childCount).map(row::getChildAt).filter { it !is android.widget.Space && it.visibility == VISIBLE }.map(::own)
        for (part in small) region.op(part, Region.Op.UNION)
        (layoutParams as? android.view.WindowManager.LayoutParams)?.let { at ->
            buttons = small.map { it.apply { offset(at.x, at.y) }.box() }
            for (spot in way) region.op(android.graphics.Rect(spot.left - at.x, spot.top - at.y, spot.right - at.x, spot.bottom - at.y), Region.Op.DIFFERENCE)
        }
        // Setting it asks for another layout.
        if (region == touchable && root === touchRoot) return
        touchable = region
        touchRoot = root
        root.setTouchableRegion(region)
    }

    /** Centres the icon and its words, for the fixed top-centre place. True if changed. */
    fun alignCenter(): Boolean {
        if (capsule.gravity == Gravity.CENTER_HORIZONTAL) return false
        capsule.gravity = Gravity.CENTER_HORIZONTAL
        return true
    }


    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
    }
    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }

    private fun button(name: Int, label: Int, color: Int, click: () -> Unit) = Button(context).apply {
        if (name != 0) id = name
        isAllCaps = false
        setText(label)
        textSize = 15f
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(LiveLook.INK)
        stateListAnimator = null
        minWidth = dp(56)
        minimumWidth = dp(56)
        minHeight = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = RippleDrawable(ColorStateList.valueOf(0x33008866), round(color, 18), null)
        setOnClickListener { click() }
    }.also { it.layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(2), dp(4), dp(2), dp(4)) } }

    private fun micButton(name: Int) = roundButton(name) { act.mute(!muted) }

    private fun roundButton(name: Int, click: () -> Unit) = ImageButton(context).apply {
        id = name
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        scaleType = android.widget.ImageView.ScaleType.CENTER
        setPadding(dp(10), dp(10), dp(10), dp(10))
        setOnClickListener { click() }
    }.also { it.layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(2), dp(4), dp(2), dp(4)) } }

    private fun mic(muted: Boolean) {
        if (this.muted != muted) {
            this.muted = muted
            heardLevel = 0f
            shownLevel = 0f
            icon.invalidate()
        }
        mic.setImageResource(if (muted) R.drawable.live_mic_off else R.drawable.live_mic)
        SmallButton.look(mic, on = !muted)
        mic.contentDescription = if (muted) "Unmute" else "Mute"
    }

    /** Equal buttons in one row, with room between them. */
    private fun share() = LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(4), dp(2), dp(4)) }

    private fun send() {
        val words = field.text.toString().trim()
        if (words.isEmpty()) return
        field.text.clear()
        act.typed(words)
    }

    // A property accessor would read `field` as its own backing field.
    fun draft(): String = field.text.toString()
    fun draft(words: String) = field.setText(words)

    fun focusField() {
        field.requestFocus()
        field.windowInsetsController?.show(android.view.WindowInsets.Type.ime())
    }

    fun leaveField() {
        field.windowInsetsController?.hide(android.view.WindowInsets.Type.ime())
        field.clearFocus()
    }

    /** [tall] limits the answer card. [folded] hides it while its place is needed for an action. */
    fun show(view: LiveView, marks: List<Mark>, open: Boolean, folded: Boolean, tall: Int, smallCamera: Boolean = false) {
        mic(view.muted)
        bars.show(view.mode, view.muted)
        val paused = view.mode == LiveView.Mode.PAUSED
        val result = !paused && (view.kind == LiveView.Caption.DONE || view.kind == LiveView.Caption.PROBLEM)
        val name = context.getString(if (view.privatePage) R.string.live_private else when (view.mode) {
            LiveView.Mode.LISTENING -> when {
                view.kind == LiveView.Caption.DONE -> R.string.live_finished
                view.kind == LiveView.Caption.PROBLEM -> R.string.live_not_finished
                view.muted -> R.string.live_muted
                else -> R.string.live_listening
            }
            LiveView.Mode.THINKING -> R.string.live_thinking
            LiveView.Mode.WORKING -> R.string.live_working
            LiveView.Mode.PAUSED -> R.string.live_paused
            LiveView.Mode.SHOWING -> R.string.live_showing
        })
        val title = if (view.mode == LiveView.Mode.WORKING && view.note.isNotEmpty() && !view.privatePage) view.note else name
        status.change(if (view.muted && (view.mode != LiveView.Mode.LISTENING || result || view.privatePage))
            context.getString(R.string.live_muted_status, title) else title)

        // The model's caption remains separate from a scrollable research answer.
        val voiceOnly = VoiceCaptions.modelOnly
        // Setup › Calls can hide the mute button. It still shows while muted, so the owner can unmute.
        val muteWanted = (context.applicationContext as? PhoneApp)?.showMuteButton == true || view.muted
        mic.visibility = if (voiceOnly && !paused && muteWanted) VISIBLE else GONE
        val long = view.card && !paused && (!voiceOnly || view.detail != null)
        showCamera(voiceOnly && !paused && CameraButton.shown(camera,
            (context.applicationContext as? PhoneApp)?.showCameraButton == true), smallCamera, tall, long && !folded)
        leftBalance.visibility = if (mic.visibility == GONE && lens.visibility == VISIBLE) INVISIBLE else GONE
        rightBalance.visibility = if (lens.visibility == GONE && mic.visibility == VISIBLE) INVISIBLE else GONE
        val rolling = voiceOnly && !paused && view.kind == LiveView.Caption.SAID
        val words = if (voiceOnly && !paused) view.caption else when {
            paused -> if (view.line.isNotEmpty()) "" else view.note.ifEmpty { context.getString(R.string.live_touch) }
            long -> ""
            view.kind == LiveView.Caption.HEARD -> context.getString(R.string.live_heard, view.caption)
            view.kind == LiveView.Caption.DONE -> context.getString(R.string.live_done, view.caption)
            view.kind == LiveView.Caption.PROBLEM -> context.getString(R.string.live_problem, view.caption)
            else -> view.caption
        }
        val finished = paused || view.kind == LiveView.Caption.WARNING || view.until != 0L && view.kind != LiveView.Caption.HEARD
        val scale = resources.configuration.fontScale
        caption.rolling = rolling && words.isNotEmpty()
        caption.maxLines = if (rolling) CaptionWindow.linesAt(scale)
            else LiveView.captionLines(if (paused) LiveView.Caption.NONE else view.kind, scale)
        // TalkBack reads finished answers and results, not every word while it is being recognized.
        caption.announce(words, finished && !long)
        caption.contentDescription = when {
            view.kind == LiveView.Caption.PROBLEM && !paused -> context.getString(R.string.live_problem_spoken, view.caption)
            view.kind == LiveView.Caption.DONE && !paused -> view.caption
            else -> null
        }
        caption.visibility = if (words.isEmpty()) GONE else VISIBLE
        val rows = AnswerLayout.captionRows(view, voiceOnly, folded, scale)
        val slot = this.words
        val height = if (rows == 0) LayoutParams.WRAP_CONTENT else {
            val metrics = caption.paint.fontMetricsInt
            slot.paddingTop + slot.paddingBottom + caption.paddingTop + caption.paddingBottom +
                metrics.bottom - metrics.top + (rows - 1) * (metrics.descent - metrics.ascent + dp(2))
        }
        if (slot.layoutParams.height != height) slot.layoutParams = slot.layoutParams.apply { this.height = height }
        slot.visibility = if (rows > 0 && words.isEmpty()) INVISIBLE else caption.visibility

        // No Clear button; marks go when the screen changes or with the next mark.
        clear.visibility = GONE
        val flagging = if (result) act.flagState() else 0
        // Flagging a session was dropped; the 👎 button never shows.
        flag.visibility = if (flagging == 0 || true) GONE else VISIBLE
        flag.setText(if (flagging == 2) R.string.live_flag_note else R.string.live_flag)
        flag.contentDescription = context.getString(if (flagging == 2) R.string.live_flag_note_spoken else R.string.live_flag_spoken)
        extras.visibility = if (paused && view.line.isEmpty()) VISIBLE else GONE
        chip.visibility = if (view.line.isEmpty() || folded) GONE else VISIBLE
        chipWords.change(view.line)
        chipButton.visibility = if (view.offer == LiveView.Offer.NONE) GONE else VISIBLE
        chipWords.setPadding(dp(16), dp(8), if (view.offer == LiveView.Offer.NONE) dp(16) else 0, dp(8))
        val pointing = marks.map { it.label }.filter { it.isNotBlank() }.joinToString(". ")
        val spoken = if (pointing.isEmpty()) context.getString(R.string.live_clear_spoken)
            else context.getString(R.string.live_pointing, pointing)
        if (clear.contentDescription?.toString() != spoken) clear.contentDescription = spoken

        tools.visibility = if (open) VISIBLE else GONE
        // Two ring colours only, bright green while listening and grey when inactive.
        // Talking stays behind the scenes; no spinner. Connecting breathes.
        icon.colorFilter = if (paused) Dimmed.filter else null
        icon.imageAlpha = if (paused) Dimmed.ALPHA else 255
        icon.stateDescription = view.voice?.name?.lowercase()?.replaceFirstChar { it.uppercase() }
        val busy = !paused && view.voice == VoiceAgentState.WORKING
        if (busy != working) { working = busy; icon.postInvalidateOnAnimation() }
        val waiting = !paused && view.voice == VoiceAgentState.CONNECTING
        if (waiting != connecting) { connecting = waiting; icon.postInvalidateOnAnimation() }

        card.visibility = if (long && !folded) VISIBLE else GONE
        room = if (view.detail != null) AnswerLayout.viewport(tall, dp(AnswerLayout.INSET_DP)) else tall * 2 / 5
        asked.visibility = if (long && view.detail == null && view.asked.isNotEmpty()) VISIBLE else GONE
        if (shownAnswer !== view.detail) {
            shownAnswer = view.detail
            pages.scrollTo(0, 0)
            answer.text = ""
            answer.movementMethod = null
            val saved = view.detail?.photo
            shot.setImageBitmap(saved?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it.bytes, 0, it.bytes.size) }.getOrNull() })
            shot.isSelected = false
            shot.visibility = if (shot.drawable == null || saved == null) GONE else VISIBLE
            taken.visibility = shot.visibility
            taken.text = saved?.let { MemoryDate.words(it.at) }.orEmpty()
            view.detail?.let { detail ->
                answer.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_NONE
                val display = detail.display()
                val body = android.text.SpannableStringBuilder(display.body)
                display.form.style(body, answer)
                for (link in display.links) {
                    body.setSpan(android.text.style.URLSpan(link.uri.toString()), link.start, link.end,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                AnswerLayout.footerStart(display, detail.consulted.size)?.let { start ->
                    val flags = android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    body.setSpan(android.text.style.RelativeSizeSpan(.875f), start, body.length, flags)
                    body.setSpan(android.text.style.ForegroundColorSpan(LiveLook.alpha(LiveLook.SOFT, .8f)),
                        start, body.length, flags)
                }
                answer.movementMethod = android.text.method.LinkMovementMethod.getInstance()
                answer.text = body
            }
        }
        if (long && view.detail == null) {
            asked.change(view.asked)
            answer.announce(view.caption, finished)
        }
    }

    private fun TextView.change(words: String) { if (text.toString() != words) text = words }

    private fun TextView.announce(words: String, aloud: Boolean) {
        val region = if (aloud) ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
        val turned = region != accessibilityLiveRegion
        accessibilityLiveRegion = region
        if (text.toString() != words || turned && aloud) text = words
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) act.tools(false)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // The feedback buttons must not resume live capture during a note. Mute and the camera must not stop an announced action.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val box = android.graphics.Rect()
            if (listOf(flag, mic, lens).none { it.getGlobalVisibleRect(box) && box.contains(event.x.toInt(), event.y.toInt()) }) act.touched()
        }
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            act.outside(event.rawX.toInt(), event.rawY.toInt())
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    /** A tap opens the tools, a drag moves the pill. */
    private inner class Body : LinearLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var moved = false

        override fun performClick() = super.performClick()
        override fun onInterceptTouchEvent(event: MotionEvent) = true

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    lastX = downX; lastY = downY
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && abs(event.rawX - downX) + abs(event.rawY - downY) > slop) moved = true
                    if (moved) {
                        act.drag((event.rawX - lastX).toInt(), (event.rawY - lastY).toInt(), done = false)
                        lastX = event.rawX; lastY = event.rawY
                    }
                }
                MotionEvent.ACTION_UP -> if (moved) act.drag(0, 0, done = true) else performClick()
                MotionEvent.ACTION_CANCEL -> if (moved) act.drag(0, 0, done = true)
            }
            return true
        }
    }
}

/** A visible, clickable ImageView can still be blank during entry. Invalidating it after
 * cancellation only requests a draw. Wait for the icon itself to draw before using Stop. */
internal class StopIconDrawing {
    var ready = false
        private set
    var wave = false
        set(value) {
            field = value
            ready = false
        }

    fun drawn() { ready = !wave }
}

/** Text whose every letter has an outline: the outline is drawn first from the same layout, then the letters. */
internal class OutlineText(context: Context, private val outline: Int, private val width: Float) : TextView(context) {
    private var roll: RollingCaption? = null
    var rolling: Boolean
        get() = roll != null
        set(value) {
            if (value == rolling) return
            roll?.stop()
            roll = if (value) RollingCaption(this, outline, width) else null
            requestLayout()
        }

    override fun onDetachedFromWindow() {
        roll?.stop()
        super.onDetachedFromWindow()
    }

    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
        super.onTextChanged(text, start, before, count)
        // TextView can skip measurement when its own ellipsized layout stays the same height.
        if (rolling) requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val live = roll ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Let TextView keep the complete reply and live region for accessibility. Only the drawing rolls.
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = live.measure((w - paddingLeft - paddingRight).coerceAtLeast(1)) + paddingTop + paddingBottom
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(resolveSize(h, heightMeasureSpec), MeasureSpec.EXACTLY))
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        roll?.let { return it.draw(canvas) }
        val text = layout
        if (text != null) {
            val p = paint
            val style = p.style
            val color = p.color
            val stroke = p.strokeWidth
            val join = p.strokeJoin
            p.style = android.graphics.Paint.Style.STROKE
            p.strokeWidth = width
            p.strokeJoin = android.graphics.Paint.Join.ROUND
            p.color = outline
            canvas.save()
            canvas.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
            text.draw(canvas)
            canvas.restore()
            p.style = style
            p.strokeWidth = stroke
            p.strokeJoin = join
            p.color = color
        }
        super.onDraw(canvas)
    }

    companion object {        /** White letters, each with a dark outline, on no background, readable on any screen. */
        fun caption(context: Context): OutlineText {
            fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
            return OutlineText(context, 0xFF000000.toInt(), dp(3).toFloat()).apply {
                textSize = 16f
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(LiveLook.WHITE)
                importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
                // Room for the outline at the edges.
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
        }
    }
}

/** The inactive look: the whole icon in a dim grey. Shared with the floating button's inactive look. */
internal object Dimmed {
    val filter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })
    const val ALPHA = 140
}
