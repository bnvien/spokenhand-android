package dev.airhand.phone

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
import android.widget.*

open class Screen : Activity() {
    internal companion object {
        const val HEADING = 20
        const val SUBHEADING = 16
        /** As long as the slides in res/anim. */
        private const val SLIDE_MS = 300L
    }

    internal val phone get() = application as PhoneApp
    /** Screens that follow the system dark theme. The others keep the light colours. */
    protected open val followsNight = false
    protected val night by lazy {
        followsNight && resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    /** Text. */
    protected val dark by lazy { if (night) Color.rgb(226, 240, 235) else Color.rgb(15, 58, 54) }
    protected val quiet by lazy { if (night) Color.rgb(166, 194, 187) else Color.rgb(65, 96, 91) }
    /** Page background. */
    protected val paper by lazy { if (night) Color.rgb(12, 22, 20) else Color.rgb(241, 247, 243) }
    /** Cards and light buttons. */
    protected val raised by lazy { if (night) Color.rgb(25, 40, 37) else Color.WHITE }
    protected val mint by lazy { if (night) Color.rgb(28, 80, 66) else Color.rgb(201, 244, 222) }
    /** A fill under white text. */
    protected val sea = ScreenTone.SEA
    /** Accent text and controls on a card or the page. */
    protected val link by lazy { if (night) Color.rgb(124, 216, 189) else sea }
    /** Warning text. */
    protected val red by lazy { ScreenTone.red(night) }
    /** A fill under white text for Stop. */
    protected val danger = Color.rgb(151, 49, 46)
    /** What stands over the chat: the round buttons and the message bar. */
    protected val solid by lazy { ScreenTone.solid(night) }
    private val line by lazy { ScreenTone.line(night) }
    protected fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
    protected val wide get() = resources.configuration.screenWidthDp >= 680

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val bars = APPEARANCE_LIGHT_STATUS_BARS or APPEARANCE_LIGHT_NAVIGATION_BARS
        window.decorView.windowInsetsController?.setSystemBarsAppearance(if (night) 0 else bars, bars)
    }

    /** Setup comes from the left, where its button is, and every page behind it from the right, where its arrow
     * points. Each goes back the way it came. For a screen of its own; [slide] does the same within one. */
    protected fun slides(fromLeft: Boolean) {
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, if (fromLeft) R.anim.left_in else R.anim.right_in, if (fromLeft) R.anim.left_aside else R.anim.right_aside)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, if (fromLeft) R.anim.left_back else R.anim.right_back, if (fromLeft) R.anim.left_out else R.anim.right_out)
    }

    /** Ends a running [slide] at once. */
    private var arrive: (() -> Unit)? = null

    /** [change] puts another page into this window. The one before it stays in sight while they move, but takes no touch and is not read out. */
    protected fun slide(deeper: Boolean, change: () -> Unit) {
        arrive?.invoke()
        val content = findViewById<ViewGroup>(android.R.id.content)
        val before = content.getChildAt(0)
        change()
        val page = content.getChildAt(0)
        if (before == null || page == null || before === page || before.parent != null || content.width == 0) return
        val leaving = object : FrameLayout(this) { override fun dispatchTouchEvent(event: MotionEvent) = true }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(before, -1, -1)
        }
        content.addView(leaving, if (deeper) 0 else 1)
        val far = content.width.toFloat()
        val aside = -.3f * far
        val motion = android.view.animation.AnimationUtils.loadInterpolator(this, android.R.interpolator.fast_out_slow_in)
        arrive = {
            arrive = null
            page.animate().cancel()
            leaving.animate().cancel()
            page.translationX = 0f
            leaving.removeAllViews()
            content.removeView(leaving)
        }
        val end = arrive
        page.translationX = if (deeper) far else aside
        page.animate().translationX(0f).setDuration(SLIDE_MS).setInterpolator(motion).withEndAction { if (arrive === end) end?.invoke() }.start()
        leaving.animate().translationX(if (deeper) aside else far).setDuration(SLIDE_MS).setInterpolator(motion).start()
    }

    /** The time as the phone's own clock shows it: 12 or 24 hours, as set in Android. */
    protected fun clock(at: Long): String = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(at))
    /** The same with its date. */
    protected fun dated(at: Long): String = android.text.format.DateFormat.getMediumDateFormat(this).format(java.util.Date(at)) + " " + clock(at)

    protected fun surface(tone: Int, radius: Int) = GradientDrawable().apply {
        setColor(tone)
        cornerRadius = dp(radius).toFloat()
    }

    /** The surface of something to press, with its look while pressed. Every button of these pages gets it here. */
    internal fun View.pressable(tone: Int, radius: Int, shrink: Boolean = true) =
        PressFace(tone, night, dp(radius).toFloat()) { it == sea || it == danger }.also { Press.look(this, it, shrink) }

    protected fun stack() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    protected fun row() = stack().apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    protected fun LinearLayout.gap(d: Int) = addView(Space(context), dp(d), dp(d))
    /** A thin line between the parts of one card. */
    protected fun LinearLayout.divider() = addView(View(context).apply { setBackgroundColor(line) },
        LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(0, dp(18), 0, dp(18)) })
    protected fun LinearLayout.flex(v: View, weight: Float = 1f) =
        addView(v, LinearLayout.LayoutParams(0, -2, weight))
    protected fun LinearLayout.label(copy: String, size: Int = 14, color: Int = dark, bold: Boolean = false) =
        TextView(this@Screen).apply {
            text = copy
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            includeFontPadding = false
            setLineSpacing(0f, 1.08f)
            isSaveEnabled = false
        }.also { addView(it, -1, -2) }

    // One text scale on every page. Page title 23, section heading 20, setting title 16 bold,
    // choices and buttons 16, explanations 14.
    /** The big title of a card or section. */
    protected fun LinearLayout.heading(copy: String) = label(copy, HEADING, bold = true).apply { isAccessibilityHeading = true }
    /** The small title of one setting or list row. */
    protected fun LinearLayout.subheading(copy: String) = label(copy, SUBHEADING, bold = true)
    /** A switch's words are its small title. */
    protected fun Switch.subheading(copy: String) {
        text = copy
        textSize = SUBHEADING.toFloat()
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(dark)
    }

    protected fun action(copy: String, tone: Int = mint, color: Int = dark, doIt: () -> Unit) =
        Button(this).apply {
            isAllCaps = false
            textSize = 16f
            text = copy
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(52)
            minimumHeight = dp(52)
            minWidth = 0
            minimumWidth = 0
            stateListAnimator = null
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setTextColor(color)
            pressable(tone, 16)
            setOnClickListener { doIt() }
        }

    protected fun field(placeholder: String, type: Int) = EditText(this).apply {
        inputType = type
        hint = placeholder
        isSaveEnabled = false
        isSingleLine = true
        setTextColor(dark)
        setHintTextColor(quiet)
        textSize = 16f
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minHeight = dp(52)
        background = surface(paper, 13).apply { setStroke(dp(1), line) }
    }

    /** Starts going through these apps, each with the map it renews, or says why that cannot be now. */
    internal fun begin(apps: List<Pair<MapPages.Choice, AppMap?>>) {
        val title = apps.singleOrNull()?.first?.label ?: MapPages.TITLE
        val service = PhoneService.active
        val issue = phone.liveIssue() ?: if (service == null) "Turn on Screen control in Permissions." else null
        if (issue != null) return sheet(title, issue, null, null, link) {}
        // Before the app comes to the front this page leaves, so that the icon can stand over it.
        if (service?.beginMap(apps) != true) sheet(title, if (apps.size == 1) MapPages.FAILED else MapPages.NOT_BEGUN, null, null, link) {}
    }

    /** What a screen reader says a double tap does. */
    protected fun View.says(what: String) {
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, what))
            }
        }
    }

    /** The square with a file's kind. */
    protected fun square(name: String) = TextView(this).apply {
        text = name
        gravity = Gravity.CENTER
        maxLines = 1
        setTextColor(Color.WHITE)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setAutoSizeTextTypeUniformWithConfiguration(8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        background = surface(KindSquare.tone(name), 9)
        setPadding(dp(3), 0, dp(3), 0)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    protected fun card() = stack().apply {
        background = surface(raised, 24)
        setPadding(dp(20), dp(20), dp(20), dp(20))
    }

    /** A dialog drawn as one of this page's cards, so it matches Setup's dark look. */
    /** [positive] null: there is nothing to agree to, only something to read. */
    protected fun sheet(title: String, message: String?, body: View?, positive: String?, tone: Int, accept: () -> Unit) {
        lateinit var prompt: android.app.AlertDialog
        val content = card().apply {
            heading(title)
            if (message != null) { gap(6); label(message, 14, quiet) }
            if (body != null) { gap(14); addView(body, -1, -2) }
            gap(18)
            addView(row().apply {
                flex(action(if (positive == null) "Close" else "Cancel", raised, quiet) { prompt.dismiss() })
                if (positive == null) return@apply
                gap(10)
                // Red words on the dark look's green cannot be read well.
                val warns = night && tone == red
                flex(action(positive, if (warns) ScreenTone.BUBBLE else mint, if (warns) ScreenTone.ON_BUBBLE else tone) {
                    if (prompt.window?.decorView?.hasWindowFocus() != true) return@action
                    prompt.dismiss()
                    accept()
                }.apply { id = R.id.sheet_yes })
            }, -1, -2)
        }
        prompt = android.app.AlertDialog.Builder(this).setView(content).create()
        prompt.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            if (body != null && positive != null) setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        prompt.window?.let(::opens)
        prompt.show()
        body?.requestFocus()
    }

    /** A window of this page's own is about to open. */
    protected open fun opens(window: android.view.Window) = Unit

    /** One picture over the whole screen, to zoom into. A tap closes it. */
    protected fun enlarge(picture: android.graphics.Bitmap, words: String) = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
        setContentView(ZoomPicture(context, picture).apply {
            setBackgroundColor(Color.BLACK)
            contentDescription = words
            setOnClickListener { dismiss() }
        })
        window?.let(::opens)
    }.show()

    /** A file of the chat in the phone's usual app for it, which may read this one file. Off the main thread. [say]: why it does not open. */
    internal fun lend(ref: ChatItem.FileRef, say: (String) -> Unit) {
        val at = phone.fileDesk.lend(ref)
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (at == null) return@runOnUiThread say("This file can’t be opened right now.")
            try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(at, if (ref.kind == FileKind.TXT) ChatPictures.type(ref.name) else ref.kind.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            catch (_: android.content.ActivityNotFoundException) { say("No app on this phone can open this file.") }
        }
    }

    /** Pages opened from Setup use Setup's header, a round back arrow on the left. */
    protected fun setupPage(title: String, navigate: () -> Unit): LinearLayout {
        return scrollPage().apply { setupHead(title, navigate) }
    }

    protected fun LinearLayout.setupHead(title: String, navigate: () -> Unit) {
        addView(row().apply {
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.setup_back)
                imageTintList = ColorStateList.valueOf(link)
                pressable(raised, 24)
                contentDescription = "Back"
                setOnClickListener { navigate() }
            }, dp(48), dp(48))
            gap(14)
            flex(stack().apply { label(title, 23, bold = true).isAccessibilityHeading = true })
        }, -1, -2)
        gap(20)
    }

    /** A title with two radio buttons on one line. [change] gets true for the first. */
    protected fun LinearLayout.choice(name: String, first: String, second: String, firstChosen: Boolean, change: (Boolean) -> Unit) =
        choice(name, listOf(first, second), if (firstChosen) 0 else 1) { change(it == 0) }

    /** A title with its radio buttons on one line. [change] gets the place of the chosen one. */
    protected fun LinearLayout.choice(name: String, options: List<String>, chosen: Int, change: (Int) -> Unit) = choice(name, options, chosen, name, change)

    /** [title]: null when the section's heading already says it. */
    protected fun LinearLayout.choice(title: String?, options: List<String>, chosen: Int, name: String, change: (Int) -> Unit) =
        choice(title, options, chosen, name, options.size > 2, change)

    /** [own]: each word as wide as it needs. Three, or two long ones, stay on one line then, on the folded screen with the largest text too. */
    protected fun LinearLayout.choice(title: String?, options: List<String>, chosen: Int, name: String, own: Boolean, change: (Int) -> Unit) {
        title?.let { subheading(it) }
        addView(RadioGroup(context).apply {
            orientation = LinearLayout.HORIZONTAL
            contentDescription = name
            for ((place, option) in options.withIndex()) addView(RadioButton(context).apply {
                id = View.generateViewId()
                text = option
                textSize = 16f
                setTextColor(dark)
                buttonTintList = ColorStateList.valueOf(link)
                minHeight = dp(48)
                isSaveEnabled = false
                isChecked = place == chosen
                setOnCheckedChangeListener { _, on -> if (on) change(place) }
            }, RadioGroup.LayoutParams(if (own) -2 else 0, -2, 1f))
        }, -1, -2)
    }

    /** The one column of a page of Setup: as wide as the page, but never wider than is good to read. */
    protected fun LinearLayout.column(): LinearLayout {
        val page = this
        gravity = Gravity.CENTER_HORIZONTAL
        return stack().also { column ->
            addView(column, -1, -2)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val size = minOf(dp(520), page.width - page.paddingLeft - page.paddingRight)
                if (size > 0 && column.layoutParams.width != size) column.layoutParams = column.layoutParams.apply { width = size }
            }
        }
    }

    protected fun scrollPage(footer: LinearLayout? = null): LinearLayout {
        val body = stack()
        val scroll = ScrollView(this).apply {
            id = R.id.page_scroll
            // After a key press Android would lay a grey veil over the whole page.
            defaultFocusHighlightEnabled = false
            setBackgroundColor(paper)
            isFillViewport = true
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            addView(body, -1, -2)
        }
        // Keep the active control and result reachable with the keyboard open on the cover.
        val page = stack().apply {
            setBackgroundColor(paper)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            if (footer != null) addView(footer, -1, -2)
            setOnApplyWindowInsetsListener { v, insets ->
                val size = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or
                    WindowInsets.Type.displayCutout())
                v.setPadding(size.left, size.top, size.right, size.bottom)
                val edge = maxOf(dp(if (wide) 32 else 16), (resources.displayMetrics.widthPixels - dp(960)) / 2)
                body.setPadding(edge, dp(if (footer == null) 20 else 12), edge, dp(if (footer == null) 26 else 10))
                footer?.setPadding(edge, dp(10), edge, dp(12))
                insets
            }
        }
        setContentView(page)
        return body
    }
}

/** The coloured square of a file, a photo or a picture from the web, by its label, and how much room things take in words. */
internal object KindSquare {
    const val PHOTO = "IMG"
    const val WEB = "WEB"
    fun tone(label: String) = when (label) {
        "PDF" -> 0xFFB3403A; "DOC" -> 0xFF2D62A8; "XLS" -> 0xFF2C7A4B; "PPT" -> 0xFFB8571F; PHOTO, WEB -> 0xFF3A7389; else -> 0xFF566B73
    }.toInt()
    fun size(bytes: Long): String = if (bytes < 100_000) "${(bytes + 999) / 1_000} KB" else if (bytes < 9_950_000) "%.1f MB".format(java.util.Locale.ROOT, bytes / 1e6) else "${(bytes + 500_000) / 1_000_000} MB"
    fun total(kept: List<ChatStore.Kept>) = ListMarks.words(kept.size, kept.sumOf { it.size }, "item")
}

/** Colours a test can check. A field's edge is what shows it is a field, so it keeps 3:1 against its card and page. */
internal object ScreenTone {
    /** The app's green: dark enough for white words on it. The icon of the app keeps its own. */
    const val SEA = 0xFF086252.toInt()
    /** The bubble with the number of missing things, and the number on it. The same in both looks. In the dark one also a button that deletes. */
    const val BUBBLE = 0xFFD92D2D.toInt()
    const val ON_BUBBLE = 0xFFFFFFFF.toInt()
    /** What went wrong with nothing harmed. */
    fun warning(night: Boolean) = if (night) rgb(255, 183, 77) else rgb(156, 84, 0)
    /** Warning words (the red of the dark look was too orange). */
    fun red(night: Boolean) = if (night) rgb(255, 82, 82) else rgb(151, 49, 46)
    /** How much is left of a message that was cancelled. Its words can still be read. */
    const val CANCELLED = .82f
    /** Words that count less: a page of a map that was not seen in the installed version. They can still be read on a card. */
    fun faint(night: Boolean) = if (night) rgb(125, 154, 145) else rgb(92, 120, 113)
    fun line(night: Boolean) = if (night) rgb(104, 134, 126) else rgb(110, 140, 132)
    fun raised(night: Boolean) = if (night) rgb(25, 40, 37) else rgb(255, 255, 255)
    fun paper(night: Boolean) = if (night) rgb(12, 22, 20) else rgb(241, 247, 243)
    /** A row that is marked. */
    fun chosen(night: Boolean) = if (night) rgb(20, 59, 51) else rgb(234, 246, 240)
    /** The hair line between two rows of one card. */
    fun between(night: Boolean) = if (night) rgb(38, 59, 54) else rgb(230, 239, 234)
    /** Buttons and the message bar over the chat. Never see-through: words move below them. */
    fun solid(night: Boolean) = if (night) rgb(34, 50, 46) else rgb(255, 255, 255)
    /** The fine edge of the round ones. */
    fun rim(night: Boolean) = if (night) 0x14FFFFFF else 0x1C0F332C

    /** [fill] while a finger is on it: lighter on the dark page, darker on the light one, and darker on a [filled] green or red. */
    fun pressed(fill: Int, night: Boolean, filled: Boolean): Int {
        val over = if (night && !filled) 255 else 0
        val share = if (filled) .32f else if (night) .2f else .15f
        // On a button without a surface the page shows through.
        if (fill ushr 24 == 0) return ((share * 255).toInt() shl 24) or (over shl 16) or (over shl 8) or over
        fun part(shift: Int) = (fill shr shift and 0xFF).let { (it + (over - it) * share + .5f).toInt() }
        return rgb(part(16), part(8), part(0))
    }
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
