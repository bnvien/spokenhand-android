package dev.airhand.phone

import android.Manifest
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.ClickableSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StyleSpan
import android.text.util.Linkify
import android.view.ActionMode
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import dev.airhand.screenAvailable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The app's first page: one chat. It keeps what a call brought and is where the owner can type. Everything of the former main
 * page is behind the settings button. Nothing of the chat ever enters the system log.
 */
class ChatActivity : Screen() {
    override val followsNight = true
    private val chat get() = phone.chat
    private val desk get() = phone.desk

    /** Everything but the menus, which stand over it. The chat fills it, and all else stands over the chat. */
    private lateinit var stage: FrameLayout
    private lateinit var root: FrameLayout
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var above: View
    private lateinit var below: View
    private lateinit var setupButton: ImageButton
    private lateinit var bubble: CountBubble
    private lateinit var callButton: ImageButton
    /** The Search button beside the arrow, which grows into the search field. */
    private lateinit var find: SearchField
    /** Stands over the chat while something is searched, and takes the touches that would reach it. */
    private lateinit var veil: FrameLayout
    private lateinit var found: Found
    private lateinit var hits: LinearLayout
    private lateinit var down: ImageButton
    private lateinit var foot: LinearLayout
    private lateinit var notice: TextView
    /** Says that not all of a long text fits. */
    private lateinit var cutLine: TextView
    /** So many characters stood in the bar when the rest of them did not fit. 0: all do. */
    private var cutAt = 0
    private lateinit var bar: ChatBar
    private lateinit var replying: LinearLayout
    private lateinit var attached: LinearLayout
    private lateinit var box: EditText
    private lateinit var hint: TextView
    private lateinit var mic: ImageButton
    private lateinit var sendButton: ImageButton
    /** Under the newest bubble while an answer is made. */
    private lateinit var waiting: LinearLayout
    private lateinit var lookingFor: TextView
    private lateinit var dots: ChatDots
    /** What the system bars, the camera's hole and the keyboard take from the page. */
    private var safe = Insets.NONE
    private var keyboard = false

    /** What is loaded, oldest first. Null until the first look. */
    private var shown: List<Bubble>? = null
    private var whole = false
    private var loading = false
    /** Rises with every change, so a slow look never overwrites a newer one. */
    private var turn = 0
    /** The bubble whose time stands below it. */
    private var timed: String? = null
    private var timeView: TextView? = null
    private var quote: ChatItem.Quote? = null
    /** What goes along with the message in the bar. It outlives a fold and a turn of the screen, also while a file is still being copied. */
    private var draft = Draft()
    private var searching = false
    private var selecting: ActionMode? = null
    private var looks = 0
    private val back = android.window.OnBackInvokedCallback { search(false) }
    private val zone get() = ZoneId.systemDefault()

    private val dictation: Dictation by lazy {
        Dictation(object : Dictation.Page {
            override fun words(all: String) { dictated(all) }
            override fun cut() = cut(box.length())
            override fun listening(on: Boolean) = showListening(on)
            override fun trouble(line: String) { say(line) }
        }, { AndroidEars(this) }, { ms, run -> Runnable { run() }.let { list.postDelayed(it, ms); { list.removeCallbacks(it) } } })
    }

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        title = APP_NAME
        opens(window)
        build()
        // What a call left here. It is this page's from now on.
        val left = if (state == null) phone.draft.also { phone.draft = null } else null
        (left?.words ?: state?.getString("words"))?.let { box.setText(it); box.setSelection(box.length()) }
        if (left?.cut == true || state?.getBoolean("cut") == true) cut(box.length())
        left?.quote?.let(::quote)
        state?.getString("quoteAll")?.let { all -> runCatching { ChatItem.Quote.read(checkNotNull(EngineJson.read(all))) }.getOrNull()?.let(::quote) }
        val kept = left ?: lastNonConfigurationInstance as? Draft
        if (kept != null) draft = kept
        else if (state != null) {
            // The app was closed in between. Files are still there for an hour.
            draft.things = state.getParcelableArrayList("photos", Bundle::class.java).orEmpty().mapNotNull { it.getByteArray("photo") }.map { Thing.Photo(it) } +
                state.getStringArrayList("files").orEmpty().mapNotNull { one -> runCatching { ChatItem.FileRef.read(checkNotNull(EngineJson.read(one))) }.getOrNull() }.map { Thing.Doc(it) }
        }
        // A long time can have passed.
        if (left != null || kept == null && state != null) background {
            val gone = draft.things.filter { it is Thing.Doc && !phone.fileDesk.files.has(it.ref.id) }
            if (gone.isNotEmpty()) runOnUiThread { draft.set(draft.things - gone.toSet()) }
        }
        draft.changed = ::showThings
        draft.stored = ::stored
        phone.chatPage = java.lang.ref.WeakReference(this)
        showThings()
    }

    /** The planner may read this page and what opens over it. */
    override fun opens(window: Window) = OwnPages.open(window)

    /** When a finger last left the page. Android gives the touches of an accessibility service no device. */
    private var fingerAt = 0L

    /** What only the owner does here. [OwnPages.refusal] tells the planner so before it tries. This holds also when the page
     * has changed under its touch. */
    private fun ownersOnly(work: () -> Unit) {
        if (PhoneService.active?.acting == true && android.os.SystemClock.uptimeMillis() - fingerAt > FINGER_MS)
            android.util.Log.i("Airhand", "Chat: a press of the planner was left out")
        else work()
    }

    /** A call takes the place of this page: gives away what stands in the bar. */
    internal fun leave(): Draft = draft.also { left ->
        draft = Draft()
        left.words = box.text.toString()
        left.quote = quote
        left.cut = cutAt > 0
        left.changed = {}
        // A message can still be on its way into the chat.
        left.stored = left::sent
    }

    override fun onRetainNonConfigurationInstance(): Any = draft

    override fun onDestroy() {
        draft.changed = {}
        draft.stored = { _, _, _ -> }
        // Closed for good without being sent.
        if (isFinishing) draft.things.filterIsInstance<Thing.Doc>().map { it.ref.id }.takeIf { it.isNotEmpty() }?.let { ids -> phone.io.execute { ids.forEach(phone.fileDesk.files::removeDraft) } }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // What was not sent yet survives a fold and a turn of the screen.
        outState.putString("words", box.text.toString())
        outState.putBoolean("cut", cutAt > 0)
        quote?.let { outState.putString("quote", it.text); outState.putString("quoteWho", it.who); outState.putString("quoteKey", it.key); outState.putString("quotePhoto", it.photo)
            outState.putString("quoteAll", EngineJson.write(it.map())) }
        var room = 400_000
        outState.putParcelableArrayList("photos", ArrayList(draft.things.filterIsInstance<Thing.Photo>().filter { room -= it.bytes.size; room >= 0 }.map { Bundle().apply { putByteArray("photo", it.bytes) } }))
        outState.putStringArrayList("files", ArrayList(draft.things.filterIsInstance<Thing.Doc>().map { EngineJson.write(it.ref.map()) }))
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent) }

    /** Before the page comes into sight again, such as on the way back from Setup. */
    override fun onStart() { super.onStart(); countMissing() }

    override fun onResume() {
        super.onResume()
        // Named anew in Setup, which lay over this page: the bar and every bubble say it.
        if (named != OwnName.speaker) recreate()
        phone.chatInFront = true
        ChatNotice.clear(this)
        chat.changed = { runOnUiThread { load() } }
        desk.changed = ::work
        phone.callChanged = { runOnUiThread { callButton(); countMissing() } }
        looks = 0
        phone.io.execute { runCatching { desk.orphans() } }
        load()
        waits()
        callButton()
        countMissing()
        if (intent.action == AssistantSession.CHECK_SETUP) {
            intent.action = null
            phone.liveIssue()?.let(::say)
        } else if (notice.text.isNotEmpty() && phone.liveIssue() == null) say("")
        if (!draft.said) showThings()
    }

    override fun onPause() {
        phone.chatInFront = false
        closeMenu(now = true)
        chat.changed = {}
        desk.changed = {}
        phone.callChanged = {}
        list.removeCallbacks(lookAgain)
        list.removeCallbacks(countAgain)
        // In the middle of the way to the search or back: the phone was locked, or a call begins.
        arrive()
        dictation.drop()
        super.onPause()
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) { callButton(); countMissing(); if (shown == null) load() }
    }

    // ---- The page

    private fun round(image: Int, name: String, fill: Int, tint: Int, radius: Int = 24, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(image)
        imageTintList = ColorStateList.valueOf(tint)
        pressable(fill, radius)
        contentDescription = name
        tooltipText = name
        setOnClickListener { click() }
    }

    /** One of the round buttons over the chat: solid, with a fine edge. */
    private fun ImageButton.over(tone: Int, radius: Int) = pressable(tone, radius).setStroke(dp(1), ScreenTone.rim(night))

    /** The buttons and the bar are measured first, because the chat leaves room for them. */
    private inner class Stage : FrameLayout(this@ChatActivity) {
        override fun onMeasure(w: Int, h: Int) {
            measureChildWithMargins(foot, w, 0, h, 0)
            makeRoom(if (foot.visibility == View.GONE) 0 else foot.measuredHeight)
            super.onMeasure(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            placeSearch()
        }
    }

    /** Stays at its end while the reader is there, whatever grows or shrinks: the bar, the keyboard, a photo, the dots. */
    private inner class Pages : ScrollView(this@ChatActivity) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            making = true
            super.onLayout(changed, l, t, r, b)
            if (atEnd) toEnd() else if (moved != 0) scrollBy(0, moved)
            moved = 0
            making = false
            showDown()
            // Too little to scroll, such as after many were deleted: then no finger can ask for the older ones.
            if (!searching && !whole && !loading && end() == 0) older()
        }
    }

    /** Whether the reader is at the newest bubble. Only scrolling changes it. */
    private var atEnd = true
    /** So much further up the bar stands now. What a reader further back had above it stays above it. */
    private var moved = 0

    /** [high]: the message bar with its line above it. */
    private fun makeRoom(high: Int) {
        val under = (foot.layoutParams as FrameLayout.LayoutParams).bottomMargin
        val top = safe.top + dp(TOP + ROUND + 10)
        // 4 more are the last bubble's own.
        val bottom = under + high + dp(26)
        if (list.paddingBottom != bottom || list.paddingTop != top || list.paddingLeft != edgeLeft || list.paddingRight != edgeRight) {
            if (list.paddingBottom > 0) moved += bottom - list.paddingBottom
            list.setPadding(edgeLeft, top, edgeRight, bottom)
        }
        (below.layoutParams as FrameLayout.LayoutParams).let {
            val height = under + high + dp(46)
            if (it.height != height) {
                it.height = height
                below.forceLayout()
                (below.background as GradientDrawable).setColors(BELOW.map { part -> fade(part.first) }.toIntArray(),
                    BELOW.map { part -> minOf(1f, dp(part.second) / height.toFloat()) }.toFloatArray())
            }
        }
        (down.layoutParams as FrameLayout.LayoutParams).bottomMargin = under + high + dp(14)
    }

    private var edgeLeft = 0
    private var edgeRight = 0
    private fun fade(part: Float) = paper and 0xFFFFFF or ((255 * part + .5f).toInt() shl 24)

    private fun build() {
        // A bubble that is lifted or swiped moves past its own row.
        list = stack().apply { clipChildren = false; clipToPadding = false }
        scroll = Pages().apply {
            id = R.id.chat_page
            clipToPadding = false
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            // After a key press Android would lay a veil over all of the chat.
            defaultFocusHighlightEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            addView(FrameLayout(context).apply { addView(list, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)) }, -1, -2)
            setOnScrollChangeListener { _, _, y, _, _ -> scrolled(y) }
        }
        fun shade() = View(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        above = shade().apply {
            background = GradientDrawable().apply { setColors(ABOVE.map { fade(it.first) }.toIntArray(), ABOVE.map { it.second }.toFloatArray()) }
        }
        below = shade().apply { background = GradientDrawable() }
        fun button(image: Int, name: String, view: Int, click: () -> Unit) = round(image, name, solid, link, click = click).apply {
            id = view
            over(solid, ROUND / 2)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val side = (dp(ROUND) - dp(25)) / 2
            setPadding(side, side, side, side)
        }
        setupButton = button(R.drawable.chat_settings, "Setup", R.id.chat_setup, ::settings).apply { accessibilityTraversalBefore = R.id.chat_page }
        bubble = CountBubble(this, paper).apply { id = R.id.chat_missing }
        callButton = button(R.drawable.chat_call, "Start call", R.id.chat_call, { ownersOnly(::toggleCall) }).apply { accessibilityTraversalBefore = R.id.chat_page }
        searchField()
        down = round(R.drawable.chat_down, "To the newest message", solid, link) { scroll.fling(0); scroll.smoothScrollTo(0, end()) }.apply {
            id = R.id.chat_down
            over(solid, 22)
            visibility = View.GONE
        }
        lookingFor = TextView(this).apply {
            id = R.id.chat_looking
            textSize = 16f
            setTextColor(dark)
            setLineSpacing(0f, 1.12f)
        }
        val lens = getDrawable(R.drawable.chat_search)!!.mutate().apply { setTint(link) }
        dots = ChatDots(this, raised, quiet, lens).apply { id = R.id.chat_dots; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        waiting = stack().apply {
            visibility = View.GONE
            addView(FrameLayout(context).apply {
                setPadding(0, dp(4), 0, dp(4))
                addView(Face().apply {
                    background = surface(raised, 20)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    addView(lookingFor, -2, -2)
                }, -2, -2)
            }, -1, -2)
            addView(dots, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
        }
        fun line(name: Int) = TextView(this).apply {
            id = name
            textSize = 14f
            setTextColor(red)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            background = surface(raised, 18).apply { setStroke(dp(1), ScreenTone.rim(night)) }
            setPadding(dp(16), dp(9), dp(16), dp(9))
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        notice = line(R.id.chat_notice).apply { setOnClickListener { settings() } }
        cutLine = line(R.id.chat_cut)
        messageBar()
        foot = stack().apply {
            for (line in listOf(notice, cutLine)) addView(line, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
            addView(bar, -1, -2)
        }
        stage = Stage().apply {
            setBackgroundColor(paper)
            fun put(v: View, width: Int, height: Int, place: Int) = addView(v, FrameLayout.LayoutParams(width, height, place))
            put(scroll, -1, -1, Gravity.TOP)
            put(below, -1, 0, Gravity.BOTTOM)
            put(down, dp(44), dp(44), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            put(foot, -1, -2, Gravity.BOTTOM)
            put(veil, -1, -1, Gravity.TOP)
            put(above, -1, dp(168), Gravity.TOP)
            put(setupButton, dp(ROUND), dp(ROUND), Gravity.TOP or Gravity.LEFT)
            put(bubble, bubble.side, bubble.side, Gravity.TOP or Gravity.LEFT)
            put(callButton, dp(ROUND), dp(ROUND), Gravity.TOP or Gravity.RIGHT)
            put(find, -1, dp(SearchField.HIGH), Gravity.BOTTOM)
            setOnApplyWindowInsetsListener { _, insets ->
                safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                keyboard = insets.isVisible(WindowInsets.Type.ime())
                keys = insets.getInsets(WindowInsets.Type.ime()).bottom
                stand()
                insets
            }
        }
        root = FrameLayout(this).apply { addView(stage, -1, -1) }
        setContentView(root)
        window.isNavigationBarContrastEnforced = false
        sendable()
    }

    /** Puts everything over the chat at its place between the system's bars. */
    private fun stand() {
        val side = maxOf(dp(16), (resources.displayMetrics.widthPixels - safe.left - safe.right - dp(COLUMN)) / 2)
        edgeLeft = safe.left + side
        edgeRight = safe.right + side
        val top = safe.top + dp(TOP)
        fun View.at(up: Int, low: Int = 0, sides: Boolean = true) {
            (layoutParams as FrameLayout.LayoutParams).setMargins(if (sides) edgeLeft else 0, up, if (sides) edgeRight else 0, low)
            requestLayout()
        }
        setupButton.at(top)
        callButton.at(top)
        // On the button's edge, on the way to the corner. A larger one grows away from the icon.
        (bubble.layoutParams as FrameLayout.LayoutParams).setMargins(edgeLeft + dp(ROUND - 21), top + dp(21) - bubble.side, 0, 0)
        find.at(0)
        if (searching) standFound()
        // The search's keyboard does not move the bar, or the chat would not be where it was afterwards.
        if (!searching && !(moving && keyboard)) foot.at(top + dp(ROUND + 8), safe.bottom + dp(if (keyboard) 8 else 4))
    }

    private fun messageBar() {
        replying = row().apply { visibility = View.GONE }
        attached = stack().apply { id = R.id.chat_things }
        // Many things scroll inside, so that the words and the newest bubbles stay in view.
        val inside = object : ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(
                if (View.MeasureSpec.getMode(h) == View.MeasureSpec.UNSPECIFIED) dp(THINGS_HIGH) else minOf(View.MeasureSpec.getSize(h), dp(THINGS_HIGH)), View.MeasureSpec.AT_MOST))
        }.apply { addView(attached, -1, -2); defaultFocusHighlightEnabled = false; isVerticalFadingEdgeEnabled = true }
        val extras = stack().apply {
            visibility = View.GONE
            addView(replying, -1, -2)
            addView(inside, -1, -2)
        }
        box = EditText(this).apply {
            id = R.id.chat_box
            // For a screen reader. The one to be seen is in the middle ([ChatBar]), while the cursor stands at the left. Of the smallest size, so that
            // a long name in large letters does not break this unseen one into two lines, which made the bar higher.
            hint = android.text.SpannableString(message).apply { setSpan(android.text.style.AbsoluteSizeSpan(1), 0, length, 0) }
            setHintTextColor(Color.TRANSPARENT)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            filters = arrayOf(object : android.text.InputFilter.LengthFilter(ChatScreen.MOST) {
                override fun filter(source: CharSequence, start: Int, end: Int, dest: Spanned, from: Int, to: Int): CharSequence? =
                    super.filter(source, start, end, dest, from, to).also { fits -> if (fits != null && fits.length < end - start) cut(dest.length - (to - from) + fits.length) }
            })
            maxLines = 6
            textSize = 16f
            setLineHeight(android.util.TypedValue.COMPLEX_UNIT_SP, 22f)
            isSaveEnabled = false
            setTextColor(dark)
            setPadding(0, 0, 0, 0)
            // Else a sliver of the line above shows once it scrolls.
            includeFontPadding = false
            defaultFocusHighlightEnabled = false
            background = null
        }
        hint = TextView(this).apply {
            text = message
            setTextColor(quiet)
            gravity = Gravity.CENTER
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(10, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        lateinit var plus: ImageButton
        plus = round(R.drawable.chat_add, "Add a photo or file", Color.TRANSPARENT, link) { addThing(plus) }
        mic = round(R.drawable.chat_mic, DICTATE, Color.TRANSPARENT, link, click = ::dictate).apply { id = R.id.chat_mic }
        sendButton = round(R.drawable.chat_send, "Send", sea, Color.WHITE, 19, { ownersOnly(::send) }).apply {
            id = R.id.chat_send_now
            // 38 dp to the eye.
            background = InsetDrawable(background, dp(2), dp(5), dp(8), dp(5))
            setPadding(dp(2), 0, dp(8), 0)
        }
        bar = ChatBar(this, extras, box, hint, plus, mic, sendButton, solid, ScreenTone.line(night)).apply {
            id = R.id.chat_bar
            // Beside the words is the bar, too.
            setOnClickListener { write() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                // Whoever types while dictating has taken over.
                if (!dictating) dictation.drop()
                if (box.length() < cutAt) cut(0)
                sendable()
            }
        })
    }

    private fun write() {
        box.requestFocus()
        box.post { window.decorView.windowInsetsController?.show(WindowInsets.Type.ime()) }
    }

    private fun settings() = ownersOnly { startActivity(Intent(this, SettingsActivity::class.java)) }

    private fun say(words: String) {
        notice.text = words
        notice.visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
    }

    /** The words in the bar were cut to [length], or all of them fit again: 0. A view of its own, so that it stays while [say] has something else to tell. */
    private fun cut(length: Int) {
        cutAt = length
        cutLine.text = if (length > 0) CUT else ""
        cutLine.visibility = if (length > 0) View.VISIBLE else View.GONE
    }

    private fun end() = maxOf(0, scroll.getChildAt(0).height - scroll.height)
    private fun nearEnd() = end() - scroll.scrollY < dp(48)
    private fun toEnd() { scroll.scrollTo(0, end()) }

    private fun behind() = end() - scroll.scrollY

    /** The arrow down, once the newest bubble is out of sight, and further back Search beside it. */
    private fun showDown() {
        if (searching || moving) return
        join(SearchWay.far(far, behind(), scroll.height))
        val on = behind() > dp(160)
        if (down.tag == on) return
        down.tag = on
        down.animate().cancel()
        if (on && down.visibility != View.VISIBLE) { down.alpha = 0f; down.visibility = View.VISIBLE }
        down.animate().alpha(if (on) 1f else 0f).setDuration(200).withEndAction { if (!on) down.visibility = View.GONE }.start()
    }

    /** The page itself makes room for older bubbles or for the bar. That is no scrolling. */
    private var making = false

    private fun scrolled(y: Int) {
        if (!making) {
            atEnd = nearEnd()
            showDown()
        }
        if (y < scroll.height && !whole && !loading && !searching) older()
    }

    // ---- Loading

    private val lookAgain = Runnable { load() }
    private fun background(work: () -> Unit) = Thread(work, "chat-page").start()

    /** Reads the newest part, and as far back as the page already went. */
    private fun load() {
        if (searching || isDestroyed) return
        if (!screenAvailable()) {
            // The page can be back in front before the phone counts as unlocked.
            if (looks++ < 40) { list.removeCallbacks(lookAgain); list.postDelayed(lookAgain, 300) }
            return waits()
        }
        val mine = ++turn
        // All of it is here: then all of it is read, also what comes late with an earlier time, such as a call that was still being saved.
        val from = shown?.firstOrNull()?.at?.let { if (whole) Long.MIN_VALUE else it }
        background {
            val page = if (from == null) chat.page() else chat.onward(from)
            runOnUiThread {
                if (mine != turn || isDestroyed || searching) return@runOnUiThread
                if (page == null) {
                    waits()
                    if (looks++ < 40) list.postDelayed(lookAgain, 400) else if (shown == null) unreadable()
                    return@runOnUiThread
                }
                val first = shown == null
                if (first || page.lastOrNull()?.let { new -> new.item?.owner == true && shown.orEmpty().none { it.id == new.id } } == true) atEnd = true
                if (first) whole = page.size < ChatStore.PAGE
                show(page)
            }
        }
    }

    /** So much may have come from an import that this page must not read all that is new to it. It begins again with the newest part. */
    fun anew() {
        shown = null
        whole = false
        load()
    }

    private fun older() {
        val first = shown?.firstOrNull() ?: return
        loading = true
        val mine = turn
        background {
            val page = chat.page(first.at)
            runOnUiThread {
                loading = false
                if (mine != turn || isDestroyed || searching || page == null) return@runOnUiThread
                whole = page.size < ChatStore.PAGE
                if (page.isEmpty()) return@runOnUiThread
                val before = scroll.getChildAt(0).height
                show(page + shown.orEmpty())
                // The bubbles in view stay where they are.
                scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        scroll.viewTreeObserver.removeOnPreDrawListener(this)
                        making = true
                        scroll.scrollBy(0, scroll.getChildAt(0).height - before)
                        making = false
                        return true
                    }
                })
            }
        }
    }

    private fun unreadable() {
        list.removeAllViews()
        list.label("The chat can’t be read right now.", 15, red).gravity = Gravity.CENTER
    }

    /** The views on the page by bubble, kept as long as their bubble stays the same. */
    private val views = HashMap<String, Pair<Any, View>>()

    private fun show(page: List<Bubble>) {
        shown = page
        closeMenu(now = true)
        list.removeAllViews()
        waits()
        val marks = ChatMarks.of(page.mapNotNull { it.item })
        val seen = page.filter { it.item?.kind != ChatItem.Kind.CANCELLED }
        if (seen.isEmpty()) {
            list.gap(40)
            list.label("Call or type to begin.", 16, quiet).gravity = Gravity.CENTER
            list.gap(40)
            list.addView(waiting, -1, -2)
            views.clear()
            return
        }
        var day: LocalDate? = null
        for (b in seen) {
            val date = Instant.ofEpochMilli(b.at).atZone(zone).toLocalDate()
            if (date != day) {
                day = date
                list.label(dayName(date), 13, quiet).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(8)); isAccessibilityHeading = true }
            }
            val mark = marks[b.id]
            val content: Any = Triple(b.item ?: b.call!!, mark, b.gone)
            val kept = views[b.id]?.takeIf { it.first == content }?.second
            val view = kept ?: bubble(b, mark).also { views[b.id] = content to it }
            (view.parent as? ViewGroup)?.removeView(view)
            list.addView(view, -1, -2)
            if (mark?.cancelled == true) list.label("Cancelled", 13, quiet).apply {
                id = R.id.chat_cancelled
                gravity = Gravity.END
                setPadding(dp(6), dp(1), dp(6), dp(6))
                // The message itself says it.
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (b.id == timed) time(b, list.childCount)
        }
        list.addView(waiting, -1, -2)
        views.keys.retainAll(page.map { it.id }.toSet())
    }

    private fun dayName(date: LocalDate): String {
        val today = LocalDate.now(zone)
        return when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "MMMM d" else "MMMM d, yyyy"))
        }
    }

    // ---- One bubble

    /** As a quote keeps it. [OwnName.of] makes what the owner sees of it. */
    private fun who(item: ChatItem) = if (item.owner) "You" else APP_NAME
    private val message get() = "Message ${OwnName.speaker}"
    /** The name this page was built with. */
    private val named = OwnName.speaker
    private fun when_(b: Bubble) = clock(b.at) +
        if (b.item?.kind == ChatItem.Kind.FROM_CALL) " · from call" else ""

    /** At most so wide, and never wider than is good to read. [own]: the width of a found picture's bubble. */
    private inner class Face(private val own: Int = 0) : LinearLayout(this@ChatActivity) {
        /** Its files. All are as wide as the widest of them or as the words. */
        var tiles: List<View> = emptyList()
        init { orientation = VERTICAL }
        override fun onMeasure(w: Int, h: Int) {
            val room = MeasureSpec.makeMeasureSpec(
                if (own == 0) minOf(MeasureSpec.getSize(w) * 82 / 100, dp(560)) else if (MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED) own else minOf(MeasureSpec.getSize(w), own),
                MeasureSpec.AT_MOST)
            tiles.forEach { it.minimumWidth = dp(190) }
            super.onMeasure(room, h)
            if (tiles.isEmpty()) return
            tiles.forEach { it.minimumWidth = measuredWidth - paddingLeft - paddingRight }
            super.onMeasure(room, h)
        }
    }

    private fun bubble(b: Bubble, mark: ChatMarks.Mark?): View {
        val item = b.item
        val mine = item?.owner == true
        val ink = if (mine) Color.WHITE else dark
        lateinit var body: TextView
        // One found picture stands in the bubble. Several have a row of their own below it.
        val found = item?.pictures?.singleOrNull()
        val files = item?.files.orEmpty()
        val inside = Face(if (found != null) dp(ONE + 2 * RIM) else 0).apply {
            clipToPadding = false
            background = RippleDrawable(ColorStateList.valueOf(0x25008866), surface(if (mine) sea else raised, 20), null)
            // The line to tap at the end brings its own room.
            if (found != null) setPadding(dp(RIM), dp(RIM), dp(RIM), 0)
            else if (files.isNotEmpty()) setPadding(dp(RIM), dp(RIM), dp(RIM), dp(RIM))
            else setPadding(dp(14), dp(12), dp(14), dp(if (b.call != null || item?.kind == ChatItem.Kind.FAILED) 2 else 12))
            mark?.asked?.let {
                addView(asked(it), LinearLayout.LayoutParams(-2, -2).apply { if (found != null) setMargins(dp(8), dp(6), dp(8), 0) })
                gap(6)
            }
            if (found != null) addView(if (found.photo in b.gone) deleted("Picture") else web(found, "Picture from ${found.site}. Open it large"), LinearLayout.LayoutParams(dp(ONE), if (found.photo in b.gone) -2 else height(found)))
            item?.quote?.let { addView(quoted(it, mine), -2, -2); gap(8) }
            if (item != null && item.photo.isNotEmpty()) {
                val here = item.allPhotos - b.gone
                if (here.size == 1) addView(picture(here[0]), LinearLayout.LayoutParams(-2, -2)) else if (here.isNotEmpty()) addView(photos(here), LinearLayout.LayoutParams(-2, -2))
                item.allPhotos.filter { it in b.gone }.forEachIndexed { i, _ ->
                    if (i > 0 || here.isNotEmpty()) gap(RIM)
                    addView(deleted("Photo", 0x33000000).also { tiles += it }, LinearLayout.LayoutParams(-2, -2))
                }
                if (files.isNotEmpty()) gap(RIM) else if (item.text.isNotEmpty()) gap(8)
            }
            files.forEachIndexed { i, f ->
                if (i > 0) gap(RIM)
                val lost = f.id in b.gone
                val tile = tile(f, 0x33000000, below = if (lost) DELETED else f.detail).apply {
                    contentDescription = "${f.kind.said} file ${f.name}, " + if (lost) "deleted" else "${f.detail}. Open it"
                    if (lost) alpha = PALE else setOnClickListener { open(f) }
                }
                tiles += tile
                addView(tile, LinearLayout.LayoutParams(-2, -2))
            }
            if (b.call != null) {
                addView(row().apply {
                    addView(ImageView(context).apply { setImageResource(R.drawable.chat_call); imageTintList = ColorStateList.valueOf(link) }, dp(18), dp(18))
                    gap(8)
                    label("Call", 15, link, bold = true).layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    gap(16)
                    label(ChatText.length(b.call.seconds), 14, quiet).layoutParams = LinearLayout.LayoutParams(-2, -2)
                }, -1, -2)
                gap(6)
            }
            body = TextView(context).apply {
                textSize = 16f
                setTextColor(if (item?.kind == ChatItem.Kind.FAILED && item.text != ChatDesk.STOPPED) red else ink)
                setLinkTextColor(ink)
                if (mine) {
                    // Android's own green for selected words cannot be seen on the green bubble.
                    highlightColor = 0x59FFFFFF
                    val tone = Color.rgb(64, 170, 145)
                    textSelectHandleLeft?.mutate()?.apply { setTint(tone); setTextSelectHandleLeft(this) }
                    textSelectHandleRight?.mutate()?.apply { setTint(tone); setTextSelectHandleRight(this) }
                }
                setLineSpacing(0f, 1.12f)
                text = styled(item?.text ?: b.call!!.text, item?.owner == true || b.call?.owner == true, ink)
                visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
                if (found != null) setPadding(dp(8), dp(9), dp(8), 0)
                else if (files.isNotEmpty()) setPadding(dp(8), dp(8), dp(8), dp(6))
            }
            if (item != null && ChatScreen.private(item) { key -> shown?.firstOrNull { it.item?.key == key }?.item }) body.id = R.id.chat_private
            addView(body, -2, -2)
            if (found != null) addView(site(found, 13, 3, 11), LinearLayout.LayoutParams(-2, -2))
            if (b.call != null) { gap(4); addView(more("Show transcript") { transcript(b.call.row) }.apply { id = R.id.chat_transcript }, beside()) }
            if (item?.kind == ChatItem.Kind.FAILED && item.to.isNotEmpty()) { gap(4); addView(more("Try again") { ownersOnly { desk.again(item) } }.apply { id = R.id.chat_again }, beside()) }
        }
        if (mark?.cancelled == true) inside.alpha = ScreenTone.CANCELLED
        val holder = SwipeRow(b, inside, body)
        holder.addView(inside, FrameLayout.LayoutParams(-2, -2, if (mine) Gravity.END else Gravity.START))
        holder.setPadding(0, dp(4), 0, dp(4))
        // A tap on a link opens it, a tap anywhere else shows the time.
        var x = 0f
        var y = 0f
        body.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) { x = e.x; y = e.y }; false }
        val tap = View.OnClickListener { v ->
            // While its words are selected, a tap on them is for the selection.
            if (body.isTextSelectable) return@OnClickListener
            val span = if (v === body) (body.text as? Spanned)?.let { words ->
                val at = body.getOffsetForPosition(x, y)
                val line = body.layout?.getLineForOffset(at) ?: 0
                val inLine = body.layout?.let { x - body.totalPaddingLeft <= it.getLineRight(line) + dp(4) } != false
                if (inLine) words.getSpans(at, at, ClickableSpan::class.java).firstOrNull() else null
            } else null
            if (span != null) span.onClick(body) else toggleTime(b)
        }
        body.setOnClickListener(tap)
        inside.setOnClickListener(tap)
        // Anywhere on the bubble, its photo and its line to tap included. Android gives the short vibration.
        val hold = View.OnLongClickListener { if (body.isTextSelectable) false else { hold(b, holder); true } }
        fun holds(v: View) {
            if (v.hasOnClickListeners()) v.setOnLongClickListener(hold)
            if (v is ViewGroup) for (i in 0 until v.childCount) holds(v.getChildAt(i))
        }
        holds(inside)
        named(holder, b, mark?.cancelled == true)
        item?.allPhotos?.singleOrNull { it !in b.gone }?.let { loadPicture(holder, it) }
        if (item == null || item.pictures.size < 2) return holder
        return stack().apply {
            clipChildren = false
            clipToPadding = false
            addView(holder, -1, -2)
            addView(pictures(b, item), LinearLayout.LayoutParams(-1, -2).apply { marginStart = -dp(16); marginEnd = -dp(16) })
        }
    }

    // ---- Pictures from the web

    /** The room for a found picture, white behind it, with its own corners. The picture is opened off the main thread. */
    private fun web(p: ChatItem.Picture, name: String) = ImageView(this).apply {
        id = R.id.chat_web
        contentDescription = name
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = surface(Color.WHITE, 15)
        clipToOutline = true
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        setOnClickListener { large(p.photo) }
        background {
            val picture = chat.photo(p.photo)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            runOnUiThread { if (!isDestroyed) { if (picture != null) setImageBitmap(picture) else contentDescription = "This picture can’t be opened" } }
        }
    }

    /** Its own shape at the full width, up to a square. */
    private fun height(p: ChatItem.Picture) = if (p.width <= 0 || p.height <= 0) dp(ONE) else (dp(ONE).toLong() * p.height / p.width).toInt().coerceIn(dp(60), dp(ONE))

    /** The website's name, small and quiet. A tap opens the page. */
    private fun site(p: ChatItem.Picture, size: Int, up: Int, low: Int) = TextView(this).apply {
        id = R.id.chat_site
        text = p.site
        contentDescription = "Open ${p.site}"
        textSize = size.toFloat()
        setTextColor(quiet)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(8), dp(up), dp(8), dp(low))
        visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        setOnClickListener {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.page))) } catch (_: android.content.ActivityNotFoundException) { say("No app can open this.") }
        }
    }

    /** Several pictures, swiped sideways from edge to edge. Each is a bubble that can be held. */
    private fun pictures(b: Bubble, item: ChatItem): View = android.widget.HorizontalScrollView(this).apply {
        id = R.id.chat_row
        clipToPadding = false
        clipChildren = false
        isHorizontalScrollBarEnabled = false
        defaultFocusHighlightEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(dp(16), 0, dp(16), 0)
        addView(row().apply {
            clipChildren = false
            gravity = Gravity.TOP
            item.pictures.forEachIndexed { i, p ->
                val inside = Face(dp(MANY + 2 * RIM)).apply {
                    background = surface(raised, 20)
                    setPadding(dp(RIM), dp(RIM), dp(RIM), 0)
                    if (p.photo in b.gone) addView(FrameLayout(context).apply { isClickable = true; addView(deleted("Picture"), FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }, LinearLayout.LayoutParams(dp(MANY), dp(MANY)))
                    else addView(web(p, "Picture ${i + 1} of ${item.pictures.size} from ${p.site}. Open it large"), LinearLayout.LayoutParams(dp(MANY), dp(MANY)))
                    addView(site(p, 14, 9, 11), LinearLayout.LayoutParams(-2, -2))
                }
                val holder = SwipeRow(b, inside, TextView(context), p)
                holder.addView(inside, FrameLayout.LayoutParams(dp(MANY + 2 * RIM), -2))
                holder.setPadding(0, dp(4), 0, dp(4))
                val hold = View.OnLongClickListener { hold(b, holder, if (p.photo in b.gone) PICTURE.filter { it.id != R.id.chat_share && it.id != R.id.chat_save } else PICTURE); true }
                inside.setOnLongClickListener(hold)
                for (n in 0 until inside.childCount) inside.getChildAt(n).setOnLongClickListener(hold)
                inside.getChildAt(0).accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        for (e in PICTURE) info.addAction(AccessibilityNodeInfo.AccessibilityAction(e.id, e.words))
                    }
                    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                        if (PICTURE.none { it.id == action }) return super.performAccessibilityAction(host, action, args)
                        chosen(b, holder, action)
                        return true
                    }
                }
                addView(holder, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) marginStart = dp(8) })
            }
        }, -2, -2)
    }

    /** Who said it, and the menu for a screen reader. */
    private fun named(row: SwipeRow, b: Bubble, cancelled: Boolean) {
        val (inside, body) = row.face to row.body
        val item = b.item
        val entries = entries(b)
        val name = if (b.call != null) "Call, ${ChatText.length(b.call.seconds)}" else OwnName.of(who(item!!))
        val target = if (body.visibility == View.VISIBLE) body else inside
        target.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.stateDescription = name + ", " + when_(b) + if (cancelled) ", cancelled" else ""
                for (e in entries) info.addAction(AccessibilityNodeInfo.AccessibilityAction(e.id, e.words))
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (entries.none { it.id == action }) return super.performAccessibilityAction(host, action, args)
                chosen(b, row, action)
                return true
            }
        }
        inside.isScreenReaderFocusable = target === inside
        if (target !== inside) inside.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun beside() = LinearLayout.LayoutParams(-2, -2).apply { marginStart = -dp(SIDE); marginEnd = -dp(SIDE) }

    private fun more(words: String, click: () -> Unit) = TextView(this).apply {
        text = words
        textSize = 15f
        setTextColor(link)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(44)
        isFocusable = true
        // Its pressed surface reaches past the words, which stay in line with the text above.
        setPadding(dp(SIDE), 0, dp(SIDE), 0)
        pressable(Color.TRANSPARENT, 14)
        setOnClickListener { click() }
    }

    /** The question an answer belongs to, when another one stands between them. */
    private fun asked(question: String) = TextView(this).apply {
        id = R.id.chat_asked
        text = question.ifBlank { "Photo" }
        contentDescription = "Answer to: $text"
        textSize = 14f
        setTextColor(quiet)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        background = android.graphics.drawable.LayerDrawable(arrayOf(surface(link, 0))).apply { setLayerGravity(0, Gravity.LEFT or Gravity.FILL_VERTICAL); setLayerWidth(0, dp(3)) }
        setPadding(dp(12), 0, 0, 0)
    }

    private fun quoted(q: ChatItem.Quote, mine: Boolean) = stack().apply {
        val accent = if (mine) Color.WHITE else link
        background = android.graphics.drawable.LayerDrawable(arrayOf(surface(accent, 8), surface(if (mine) Color.rgb(7, 72, 60) else paper, 8))).apply {
            setLayerInsetLeft(1, dp(3))
        }
        setPadding(dp(12), dp(8), dp(10), dp(8))
        label(OwnName.of(q.who), 13, accent, bold = true).layoutParams = LinearLayout.LayoutParams(-2, -2)
        gap(2)
        label((q.files.map { it.name } + q.text).filter { it.isNotBlank() }.joinToString("\n").ifBlank { "Photo" }, 14, if (mine) Color.WHITE else dark).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
    }

    private inner class Link(private val intent: Intent, private val tone: Int) : ClickableSpan() {
        override fun onClick(widget: View) {
            // The dialler opens with the number. It never calls by itself.
            try { startActivity(intent) } catch (_: android.content.ActivityNotFoundException) { say("No app can open this.") }
        }
        override fun updateDrawState(paint: android.text.TextPaint) { paint.color = tone; paint.isUnderlineText = true }
    }

    /** Lists, bold words and everything Android has an app for. What the owner typed keeps its marks. */
    private fun TextView.styled(written: String, typed: Boolean, tone: Int): CharSequence {
        val form = if (typed) ChatText.Shown(written) else ChatText.of(written)
        val out = SpannableStringBuilder(form.text)
        Linkify.addLinks(out, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES or Linkify.PHONE_NUMBERS)
        for (span in out.getSpans(0, out.length, android.text.style.URLSpan::class.java)) {
            val from = out.getSpanStart(span)
            val to = out.getSpanEnd(span)
            out.removeSpan(span)
            if (form.literal(from, to)) continue
            val uri = Uri.parse(span.url)
            link(out, from, to, if (uri.scheme == "tel") Intent(Intent.ACTION_DIAL, uri) else Intent(Intent.ACTION_VIEW, uri), tone)
        }
        for ((range, url) in form.links) if (!range.isEmpty()) {
            out.getSpans(range.first, range.last + 1, Link::class.java).forEach(out::removeSpan)
            link(out, range.first, range.last + 1, Intent(Intent.ACTION_VIEW, Uri.parse(url)), tone)
        }
        for (m in ChatText.address.findAll(form.text)) if (!form.literal(m.range.first, m.range.last + 1)) address(out, m.range.first, m.range.last + 1, tone)
        form.style(out, this)
        return out
    }

    private fun link(out: SpannableStringBuilder, from: Int, to: Int, intent: Intent, tone: Int) =
        out.setSpan(Link(intent, tone), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

    private fun address(out: SpannableStringBuilder, from: Int, to: Int, tone: Int) {
        out.getSpans(from, to, Link::class.java).forEach(out::removeSpan)
        link(out, from, to, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(out.substring(from, to)))), tone)
    }

    private fun toggleTime(b: Bubble) {
        timeView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        timeView = null
        if (timed == b.id) { timed = null; return }
        timed = b.id
        val at = views[b.id]?.second?.let(list::indexOfChild)?.takeIf { it >= 0 } ?: return
        time(b, at + 1)
    }

    /** The time stands below its bubble, outside of it. */
    private fun time(b: Bubble, at: Int) {
        timeView = TextView(this).apply {
            text = when_(b)
            textSize = 13f
            setTextColor(quiet)
            gravity = if (b.item?.owner == true) Gravity.END else Gravity.START
            setPadding(dp(6), 0, dp(6), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also { list.addView(it, at, LinearLayout.LayoutParams(-1, -2)) }
    }

    private fun transcript(row: Long) = ownersOnly { startActivity(Intent(this, ConversationsActivity::class.java).putExtra(ConversationsActivity.ROW, row)) }

    /** A swipe to the right replies to the bubble [face]. Up and down stay with the page. [picture]: one of a row, where a swipe moves the row. */
    private inner class SwipeRow(private val bubble: Bubble, val face: View, val body: TextView, val picture: ChatItem.Picture? = null) : FrameLayout(this@ChatActivity) {
        private var x = 0f
        private var y = 0f
        private var swiping = false
        private var ready = false
        /** The touch began where Android's back gesture does. */
        private var atEdge = false
        /** Its menu is open. The rest of this touch belongs to nobody. */
        private var held = false
        private var icon: ImageView? = null
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val density = resources.displayMetrics.density

        init { clipChildren = false; clipToPadding = false }

        fun held() {
            held = true
            parent.requestDisallowInterceptTouchEvent(true)
        }

        private fun back(e: MotionEvent): Boolean {
            val strip = rootWindowInsets?.getInsets(WindowInsets.Type.systemGestures())?.left ?: 0
            val at = IntArray(2).also(::getLocationInWindow)
            return at[0] + e.x < strip
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x = e.x; y = e.y; swiping = false; held = false; atEdge = back(e) }
                MotionEvent.ACTION_MOVE -> if (!swiping && !held && picture == null && !atEdge && selecting == null && e.x - x > slop * 1.5f && e.x - x > 2 * kotlin.math.abs(e.y - y)) {
                    swiping = true
                    begin()
                    parent.requestDisallowInterceptTouchEvent(true)
                }
            }
            return swiping || held
        }

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (held) return true
            if (picture != null) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> return true
                MotionEvent.ACTION_MOVE -> if (swiping || onInterceptTouchEvent(e)) pull((e.x - x - slop) / density)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (swiping) {
                    swiping = false
                    val now = ready && e.actionMasked == MotionEvent.ACTION_UP
                    letGo()
                    if (now) reply(bubble, null)
                }
            }
            return true
        }

        /** The icon stands where the bubble begins, behind it, in the middle of what can be seen of it. */
        private fun begin() {
            face.animate().cancel()
            val i = icon ?: ImageView(context).apply {
                setImageResource(R.drawable.chat_reply)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(8), dp(8), dp(8), dp(8))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { icon = it; addView(it, 0, LayoutParams(dp(ICON), dp(ICON), Gravity.TOP or Gravity.LEFT)) }
            i.animate().cancel()
            i.alpha = 0f
            val seen = android.graphics.Rect()
            if (!getLocalVisibleRect(seen)) seen.set(0, 0, width, height)
            i.translationX = (face.left + dp(4)).toFloat()
            i.translationY = (maxOf(seen.top, face.top) + minOf(seen.bottom, face.bottom) - dp(ICON)) / 2f - paddingTop
            ready = false
            tone(i)
        }

        private fun tone(i: ImageView) {
            i.background = surface(if (ready) sea else raised, ICON / 2)
            i.imageTintList = ColorStateList.valueOf(if (ready) Color.WHITE else link)
        }

        private fun size(i: ImageView, to: Float) { i.scaleX = to; i.scaleY = to }

        private fun pull(finger: Float) {
            val i = icon ?: return
            face.translationX = ChatTouch.way(finger) * density
            val was = ready
            ready = ChatTouch.ready(was, finger)
            if (ready != was) tone(i)
            if (!ready) {
                i.animate().cancel()
                i.alpha = ChatTouch.grown(finger)
                size(i, SMALL + (1 - SMALL) * ChatTouch.grown(finger))
            } else if (!was) {
                i.alpha = 1f
                size(i, 1f)
                i.animate().scaleX(1.22f).scaleY(1.22f).setDuration(90).withEndAction { i.animate().scaleX(1f).scaleY(1f).setDuration(90).start() }.start()
                performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE)
            }
        }

        private fun letGo() {
            face.animate().translationX(0f).setDuration(340).setInterpolator(SPRING).start()
            icon?.let { it.animate().cancel(); it.animate().alpha(0f).scaleX(SMALL).scaleY(SMALL).setDuration(200).start() }
            ready = false
        }
    }

    // ---- The menus of the page: a held bubble, selected words, the plus button

    private var menu: ChatMenu? = null
    /** Where the thing the menu is about stands now, on [root]. */
    private var about: () -> android.graphics.Rect = { android.graphics.Rect() }
    private var placed = android.graphics.Rect()
    private var toRight = false
    private var lifted: SwipeRow? = null
    private val backFromMenu = android.window.OnBackInvokedCallback { closeMenu() }
    private val watch = android.view.ViewTreeObserver.OnPreDrawListener {
        val open = menu
        val now = about()
        if (open != null && now != placed) {
            // The menu goes along with selected words. Any other one closes when the page moves under it.
            if (selecting != null) { placed = now; place(open) } else root.post { if (menu === open) closeMenu() }
        }
        true
    }

    /** The place of [part] of [v], or of all of it. Not its picture while it is lifted: that would be larger. */
    private fun where(v: View, part: android.graphics.Rect = android.graphics.Rect(0, 0, v.width, v.height)): android.graphics.Rect {
        val at = IntArray(2).also(v::getLocationInWindow)
        val zero = IntArray(2).also(root::getLocationInWindow)
        return android.graphics.Rect(part).apply { offset(at[0] - zero[0], at[1] - zero[1]) }
    }

    private fun offer(name: String, entries: List<ChatMenu.Entry>, across: Boolean, right: Boolean, at: () -> android.graphics.Rect, choose: (Int) -> Unit) {
        takeMenu(now = true)
        val tones = ChatMenu.Tones(night, ScreenTone.raised(night), dark, link, red)
        val open = ChatMenu(this, entries, across, tones, choose)
        open.accessibilityPaneTitle = name
        menu = open
        about = at
        placed = at()
        toRight = right
        root.addView(open, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
        place(open)
        open.enter()
        root.viewTreeObserver.addOnPreDrawListener(watch)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, backFromMenu)
        if (selecting == null) {
            // A screen reader stays in the menu until it is closed.
            stage.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            open.post { open.entry(0).performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS.id, null) }
        }
    }

    private fun place(open: ChatMenu) {
        val edge = dp(8)
        val across = safe.left + edge..root.width - safe.right - edge
        val all = safe.top + edge..root.height - safe.bottom - edge
        val chat = setupButton.bottom..if (foot.visibility == View.GONE) all.last else foot.top
        (open.layoutParams as FrameLayout.LayoutParams).let {
            val margins = listOf(across.first, all.first, root.width - across.last, root.height - all.last)
            if (margins != listOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin)) {
                it.setMargins(margins[0], margins[1], margins[2], margins[3])
                open.layoutParams = it
            }
        }
        open.measure(View.MeasureSpec.makeMeasureSpec(maxOf(0, across.last - across.first), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(maxOf(0, all.last - all.first), View.MeasureSpec.AT_MOST))
        val top = ChatTouch.top(placed.top, placed.bottom, open.measuredHeight, dp(8), chat, all)
        val left = ChatTouch.left(placed.left, placed.right, open.measuredWidth, toRight, across)
        open.translationX = (left - across.first).toFloat()
        open.translationY = (top - all.first).toFloat()
        // It grows from the thing it is about.
        open.pivotX = (placed.centerX() - left).coerceIn(0, open.measuredWidth).toFloat()
        open.pivotY = if (top < placed.top) open.measuredHeight.toFloat() else 0f
    }

    /** Closes whichever menu is open, and with it the selection it is about. */
    private fun closeMenu(now: Boolean = false) { takeMenu(now); selecting?.finish() }

    private fun takeMenu(now: Boolean) {
        menu?.let { open ->
            menu = null
            root.viewTreeObserver.removeOnPreDrawListener(watch)
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backFromMenu)
            stage.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            open.leave(now) { root.removeView(open) }
        }
        lifted?.let { lifted = null; lift(it, false, now) }
    }

    /** The bubble comes up a little and the others step back. */
    private fun lift(row: SwipeRow, up: Boolean, now: Boolean) {
        // What holds the row stays, and the rest of it steps back.
        fun step(group: ViewGroup): Unit = (0 until group.childCount).map(group::getChildAt).forEach {
            val around = it !== row && it is ViewGroup && generateSequence(row.parent) { p -> p.parent }.any { p -> p === it }
            it.animate().cancel()
            val to = if (up && it !== row && !around) DIM else 1f
            if (now) it.alpha = to else it.animate().alpha(to).setDuration(160).start()
            if (around) step(it as ViewGroup)
        }
        step(list)
        val size = if (up) 1.03f else 1f
        row.face.animate().cancel()
        row.face.translationX = 0f
        if (now) { row.face.scaleX = size; row.face.scaleY = size }
        else row.face.animate().scaleX(size).scaleY(size).setDuration(180).setInterpolator(SPRING).start()
    }

    /** What can be done with a bubble. Without words there is nothing to copy or select. */
    private fun entries(b: Bubble): List<ChatMenu.Entry> {
        val words = b.plain.isNotEmpty()
        return offered(b, words) + listOfNotNull(b.item?.let { things(it, b.gone) }?.let { ChatMenu.Entry(R.id.chat_delete_thing, "Delete $it", R.drawable.chat_delete, grave = true) })
    }

    /** What a message still has beside its words, in the words of the menu: "file", "photos", "attachments". Null: nothing. */
    private fun things(item: ChatItem, gone: Set<String>): String? {
        val kinds = listOf("file" to item.files.map { it.id }, "photo" to item.allPhotos, "picture" to item.pictures.map { it.photo }).map { (name, ids) -> name to ids.count { it !in gone } }.filter { it.second > 0 }
        return if (kinds.isEmpty()) null else if (kinds.size > 1) "attachments" else kinds[0].let { (name, n) -> if (n == 1) name else name + "s" }
    }

    private fun offered(b: Bubble, words: Boolean): List<ChatMenu.Entry> {
        return MENU.filter { if (it.id == R.id.chat_save) images(b).isNotEmpty() else words || it.id == R.id.chat_reply || it.id == R.id.chat_delete || it.id == R.id.chat_share && b.item?.let { i -> (i.allPhotos + i.files.map { it.id } + i.pictures.singleOrNull()?.photo).any { it != null && it !in b.gone } } == true }
    }

    /** Holding a bubble offers what can be done with all of it. */
    private fun hold(b: Bubble, row: SwipeRow, entries: List<ChatMenu.Entry> = entries(b)) {
        row.held()
        offer("Message", entries, across = true, right = b.item?.owner == true, at = {
            where(row, android.graphics.Rect(row.face.left, row.face.top, row.face.right, row.face.bottom))
        }) { id -> closeMenu(); chosen(b, row, id) }
        lifted = row
        lift(row, up = true, now = false)
    }

    /** The words with Android's handles, first all of them. The menu is about what is selected. */
    private fun select(b: Bubble, row: SwipeRow) {
        closeMenu()
        val body = row.body
        body.customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                selecting = mode
                fill(menu)
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean { fill(menu); return true }
            private fun fill(menu: Menu) {
                menu.clear()
                PART.forEachIndexed { i, e -> menu.add(Menu.NONE, e.id, i, e.words).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS) }
            }
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                val from = minOf(body.selectionStart, body.selectionEnd)
                val to = maxOf(body.selectionStart, body.selectionEnd)
                val part = if (from in 0 until to && to - from < body.text.length) body.text.substring(from, to).trim().takeIf { it.isNotEmpty() } else null
                mode.finish()
                val words = part ?: b.plain
                when (item.itemId) {
                    R.id.chat_reply -> reply(b, part)
                    R.id.chat_copy -> copy(words)
                    R.id.chat_share -> share("", words)
                }
                return true
            }
            override fun onDestroyActionMode(mode: ActionMode) {
                if (selecting === mode) selecting = null
                body.post { if (selecting == null || selected !== body) { body.setTextIsSelectable(false); body.isClickable = true; body.isLongClickable = true } }
            }
        }
        selected = body
        body.setTextIsSelectable(true)
        body.requestFocus()
        body.post {
            // Android offers no other public way to begin a selection with its handles and menu.
            val started = body.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, body.text.length)
            })
            if (!started) { body.setTextIsSelectable(false); hold(b, row, entries(b).filter { it.id != R.id.chat_select }) }
        }
    }

    private var selected: TextView? = null

    /** Android's selection, with this page's menu in the place of the system's bar. */
    private inner class PartMode(private val callback: ActionMode.Callback, private val body: TextView) : ActionMode() {
        private val items = PopupMenu(this@ChatActivity, body).menu
        private var done = false
        private val reveal = Runnable { if (!done) this@ChatActivity.menu?.visibility = View.VISIBLE }

        fun begin(): Boolean {
            type = TYPE_FLOATING
            if (!callback.onCreateActionMode(this, items)) return false
            callback.onPrepareActionMode(this, items)
            // Without this page's own callback it is not a selection of select().
            if (selecting !== this) return false
            offer("Selected words", PART, across = true, right = false, at = ::area) { id -> items.findItem(id)?.let { callback.onActionItemClicked(this, it) } }
            return true
        }

        private fun area(): android.graphics.Rect {
            val part = android.graphics.Rect(0, 0, body.width, body.height)
            (callback as? ActionMode.Callback2)?.onGetContentRect(this, body, part)
            // The handles hang below the words. A menu under them must not cover one.
            return where(body, part).apply { bottom += dp(20) }
        }

        override fun invalidate() { if (!done) callback.onPrepareActionMode(this, items) }
        /** While a handle is moved. */
        override fun hide(duration: Long) {
            body.removeCallbacks(reveal)
            if (duration == 0L) return reveal.run()
            this@ChatActivity.menu?.visibility = View.INVISIBLE
            body.postDelayed(reveal, if (duration < 0) ViewConfiguration.getDefaultActionModeHideDuration() else duration)
        }
        override fun finish() {
            if (done) return
            done = true
            body.removeCallbacks(reveal)
            callback.onDestroyActionMode(this)
            takeMenu(now = false)
        }
        override fun getMenu(): Menu = items
        override fun getMenuInflater() = android.view.MenuInflater(this@ChatActivity)
        override fun setTitle(title: CharSequence?) = Unit
        override fun setTitle(id: Int) = Unit
        override fun getTitle(): CharSequence? = null
        override fun setSubtitle(subtitle: CharSequence?) = Unit
        override fun setSubtitle(id: Int) = Unit
        override fun getSubtitle(): CharSequence? = null
        override fun setCustomView(view: View?) = Unit
        override fun getCustomView(): View? = null
    }

    override fun onWindowStartingActionMode(callback: ActionMode.Callback, type: Int): ActionMode? {
        val body = selected?.takeIf { it.isTextSelectable && it.isFocused }
        if (type != ActionMode.TYPE_FLOATING || body == null) return super.onWindowStartingActionMode(callback, type)
        return PartMode(callback, body).takeIf { it.begin() }
    }

    /** The rest of a touch that only closed a menu. */
    private var spent = false

    /** A touch anywhere else closes a menu, and does nothing more. The handles of a selection are windows of their own. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.deviceId >= 0) fingerAt = e.eventTime
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            spent = false
            fun on(v: View?) = v != null && v.isShown && IntArray(2).also(v::getLocationInWindow).let { e.x.toInt() - it[0] in 0 until v.width && e.y.toInt() - it[1] in 0 until v.height }
            if ((menu != null || selecting != null) && !on(menu) && !(selecting != null && on(selected))) { closeMenu(); spent = true }
        }
        return spent || super.dispatchTouchEvent(e)
    }

    /** The photo that goes with all of a bubble. */
    private fun photo(b: Bubble) = b.item?.let { it.photo.ifEmpty { it.pictures.singleOrNull()?.photo.orEmpty() } }.orEmpty()

    /** The photos and pictures of a bubble that are still there. */
    private fun images(b: Bubble) = b.item?.let { it.allPhotos + it.pictures.map { p -> p.photo } }.orEmpty().filter { it !in b.gone }

    private fun chosen(b: Bubble, row: SwipeRow, id: Int) {
        val words = b.plain
        val one = row.picture
        if (one != null) when (id) {
            R.id.chat_reply -> { quote(ChatItem.Quote(APP_NAME, "", b.id, one.photo)); write() }
            R.id.chat_share -> share(one.photo, "")
            R.id.chat_save -> save(listOf(one.photo))
            R.id.chat_delete -> sheet("Delete this picture?", null, null, "Delete", red) { delete { chat.delete(b.item!!, one) } }
        } else when (id) {
            R.id.chat_reply -> reply(b, null)
            R.id.chat_copy -> copy(words)
            R.id.chat_share -> if (b.item == null || b.item.files.isEmpty() && b.item.photos.isEmpty()) share(photo(b), words) else shareAll(b.item, words)
            R.id.chat_save -> save(images(b))
            R.id.chat_delete_thing -> b.item?.let { item -> things(item, b.gone)?.let { what ->
                val left = item.things.filter { it !in b.gone }
                sheet("Delete ${if (left.size == 1) "this" else "these"} $what?", "The message stays.", null, "Delete", red) { delete { chat.deleteKept(left); true } }
            } }
            R.id.chat_select -> select(b, row)
            R.id.chat_delete -> sheet(if (b.call != null) "Delete this call?" else "Delete this message?", if (b.call != null) "Its transcript goes too." else if (b.item!!.files.isNotEmpty()) (if (b.item.files.size > 1) "Its files go too." else "Its file goes too.") else if (b.item.pictures.size > 1) "Its pictures go too." else null,
                null, "Delete", red) { delete { if (b.item != null) desk.delete(listOf(b.item)) else phone.conversations.delete(b.call!!.row) } }
        }
    }

    private fun copy(words: String) {
        if (words.isNotEmpty()) getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(APP_NAME, words))
    }

    /** [name]: the photo that goes along, or empty. */
    private fun share(name: String, words: String) {
        background {
            val picture = chat.photo(name)?.let { ChatPictures.lendPhoto(this, name, "photo.jpg", it) }
            // Never the words alone, as if that were all.
            val lacks = picture == null && !chat.gone(name)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (lacks) return@runOnUiThread say(NOT_SHARED)
                if (words.isEmpty() && picture == null) return@runOnUiThread
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = if (picture == null) "text/plain" else "image/jpeg"
                    if (words.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, words)
                    if (picture != null) {
                        putExtra(Intent.EXTRA_STREAM, picture)
                        clipData = ClipData.newRawUri(null, picture)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }, null))
            }
        }
    }

    /** Copies in the phone's gallery. They are the owner's from then on: deleting the message leaves them. */
    private fun save(names: List<String>) = background {
        val saved = names.count { name -> runCatching { chat.photo(name)?.let { ChatPictures.keep(this, it) } == true }.getOrDefault(false) }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (saved < names.size) return@runOnUiThread say("Couldn’t save. Try again.")
            phone.tell(if (saved == 1) "Saved to your gallery." else "$saved pictures saved to your gallery.")
        }
    }

    /** A message with files or several photos: each lent for reading to the app that is chosen. */
    private fun shareAll(item: ChatItem, words: String) = background {
        val lent = item.allPhotos.mapIndexedNotNull { i, id -> chat.photo(id)?.let { ChatPictures.lendPhoto(this, id, "photo ${i + 1}.jpg", it) } } + item.files.mapNotNull { phone.fileDesk.lend(it) }
        val there = (item.allPhotos + item.files.map { it.id }).count { !chat.gone(it) }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            if (lent.isEmpty() || lent.size < there) return@runOnUiThread say(NOT_SHARED)
            val types = lent.map { ChatPictures.type(it.lastPathSegment.orEmpty()) }.distinct()
            startActivity(Intent.createChooser(Intent(if (lent.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = types.singleOrNull() ?: "*/*"
                if (words.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, words)
                if (lent.size == 1) putExtra(Intent.EXTRA_STREAM, lent[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(lent))
                clipData = ClipData.newRawUri(null, lent[0]).apply { lent.drop(1).forEach { addItem(ClipData.Item(it)) } }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, null))
        }
    }

    /** In the phone's usual app for it, which may read this one file. */
    private fun open(ref: ChatItem.FileRef) = background { lend(ref, ::say) }

    private fun delete(gone: () -> Boolean) = ownersOnly {
        background {
            val done = runCatching(gone).getOrDefault(false)
            runOnUiThread { if (!isDestroyed && !done) say("Couldn’t delete. Try again.") }
        }
    }

    // ---- Writing

    /** [part]: the selected words, or null for the whole bubble. */
    private fun reply(b: Bubble, part: String?) {
        val words = part ?: b.plain
        quote(ChatItem.Quote(b.item?.let(::who) ?: "Call", words, b.id, photo(b), b.item?.photos.orEmpty(), b.item?.files.orEmpty()))
        write()
    }

    /** The photos, the files and the quote stand in the bar, over the words. */
    private fun extras() {
        (replying.parent as View).visibility = if (quote == null && draft.things.isEmpty()) View.GONE else View.VISIBLE
        attached.setPadding(dp(2), dp(if (quote == null) 2 else 8), 0, 0)
    }

    private fun quote(q: ChatItem.Quote?) {
        quote = q
        replying.removeAllViews()
        replying.visibility = if (q == null) View.GONE else View.VISIBLE
        extras()
        if (q == null) return
        replying.apply {
            flex(quoted(ChatItem.Quote(if (q.who == "You") "Reply to yourself" else if (q.who == "Call") "Reply to the call" else "Reply to ${OwnName.of(q.who)}", q.text, q.key, q.photo, q.photos, q.files), false))
            gap(8)
            addView(round(R.drawable.chat_close, "Remove the quote", Color.TRANSPARENT, link) { quote(null) }, dp(48), dp(48))
        }
    }

    /** The send button is there when there is something to send. */
    private fun sendable() = bar.offer(ready())
    /** Not before every file is there. */
    private fun ready() = ChatTouch.sendable(box.text, draft.things.isNotEmpty(), draft.sending || draft.things.any { it is Thing.Coming })

    private fun send() {
        val words = box.text.toString().trim()
        if (!ready() || !screenAvailable()) return
        dictation.drop()
        val now = draft
        val quoted = quote
        now.sending = true
        sendable()
        say("")
        val going = now.things
        desk.send(words, quoted, going.filterIsInstance<Thing.Photo>().map { it.bytes }, going.filterIsInstance<Thing.Doc>().map { it.ref }) { problem ->
            now.sending = false
            if (problem == null) now.set(now.things - going.toSet())
            now.stored(words, quoted, problem)
        }
    }

    /** The words stay in the box until they are in the chat. The page may have been built anew since they were sent, by a fold or a turn. */
    private fun stored(words: String, quoted: ChatItem.Quote?, problem: String?) {
        if (problem != null) say(problem) else {
            val rest = ChatTouch.left(box.text.toString(), words)
            if (rest.isEmpty()) box.text.clear() else { box.setText(rest); box.setSelection(box.length()) }
            if (quote == quoted) quote(null)
        }
        sendable()
        if (problem == null) askForNotices()
    }

    /** An answer that has come takes the place of the dots, so they stay until it is loaded. */
    private fun work() { if (desk.work != null || searching) waits() else load() }

    /** Three dots under the newest bubble while an answer is made, and what is looked up for it. */
    private fun waits() {
        val now = desk.work?.takeIf { w -> shown.orEmpty().none { it.item?.to == w.key } }
        val was = waiting.visibility == View.VISIBLE
        waiting.visibility = if (now == null) View.GONE else View.VISIBLE
        dots.looking = now?.looking == true
        val note = now?.takeIf { it.looking }?.note.orEmpty().trim()
        if (lookingFor.text.toString() != note) lookingFor.text = note
        ((lookingFor.parent as View).parent as View).visibility = if (note.isEmpty()) View.GONE else View.VISIBLE
        // Android reads out what changes on a view that is there already.
        if (now == null) dots.contentDescription = null
        else if (!was) list.post { if (waiting.visibility == View.VISIBLE) dots.contentDescription = "${OwnName.speaker} is making an answer" }
    }

    // ---- Dictation

    /** The change in the box comes from the recognizer, not from the owner. */
    private var dictating = false

    private fun dictate() {
        if (dictation.on) return dictation.finish()
        if (!screenAvailable() || PhoneService.active?.inSession == true) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC)
        say("")
        dictation.start(box.text.toString())
    }

    private fun dictated(all: String) {
        dictating = true
        box.setText(all)
        box.setSelection(box.length())
        dictating = false
    }

    private fun showListening(on: Boolean) {
        if (on) { mic.imageTintList = null; mic.setImageDrawable(ChatWave(link, resources.displayMetrics.density)) }
        else { mic.imageTintList = ColorStateList.valueOf(link); mic.setImageResource(R.drawable.chat_mic) }
        mic.contentDescription = if (on) "Stop dictation" else DICTATE
        mic.tooltipText = mic.contentDescription
        hint.text = if (on) "Listening…" else message
        bar.edge(if (on) link else null)
    }

    /** With the first message, at once: whoever leaves while the answer is made is the one who needs the notification. */
    private fun askForNotices() {
        if (ChatNotice.allowed(this) || phone.askedForNotices || isFinishing || !phone.chatInFront) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTICES)
    }

    // ---- Photos and files that go along

    internal sealed interface Thing {
        class Photo(val bytes: ByteArray) : Thing
        class Doc(val ref: ChatItem.FileRef) : Thing
        /** Being copied. It stays the same one when its [name] is known. */
        class Coming(var name: String = "") : Thing
    }
    /** Main thread. [changed]: the page that shows it now. */
    internal class Draft {
        var things: List<Thing> = emptyList()
        var changed: () -> Unit = {}
        /** Why something of the last choice was not taken, one line each, and whether the page has said it. */
        var refused: List<String> = emptyList()
            set(lines) { field = lines; said = false }
        var said = true
        /** A message is on its way into the chat. Until it is there no page sends it again. */
        var sending = false
        /** Hears its words, its quote and why it could not be stored, or null. */
        var stored: (String, ChatItem.Quote?, String?) -> Unit = { _, _, _ -> }
        fun set(now: List<Thing>) { things = now; changed() }
        fun named(mark: Thing.Coming, name: String) { mark.name = name; changed() }
        /** [thing], or nothing if it was refused, takes the place of its [mark]. False: that was taken out of the bar meanwhile. */
        fun came(mark: Thing.Coming, thing: Thing?): Boolean {
            val at = things.indexOfFirst { it === mark }
            if (at >= 0) set(things.take(at) + listOfNotNull(thing) + things.drop(at + 1))
            return at >= 0
        }

        // While a call has taken the page's place, all of it waits here, in the memory only.
        var words = ""
        var quote: ChatItem.Quote? = null
        /** The words were cut to what fits. */
        var cut = false
        /** What [stored] does without a page. */
        fun sent(gone: String, quoted: ChatItem.Quote?, problem: String?) {
            if (problem != null) { refused = refused + problem; return }
            words = ChatTouch.left(words, gone)
            cut = false
            if (quote == quoted) quote = null
        }
    }
    private fun free() = ChatScreen.THINGS - draft.things.size

    // Its place in the bar, not its picture: that is smaller for a moment after a finger, and the menu would close again at once.
    private fun addThing(at: View) = offer("Add a photo or file", ADD, across = false, right = false,
        at = { where(at.parent as View, android.graphics.Rect(at.left, at.top, at.right, at.bottom)) }) { id ->
        closeMenu()
        say("")
        if (free() <= 0) say(FileRefusal.MANY.line(""))
        else when (id) { R.id.chat_take -> takePhoto(); R.id.chat_choose -> choosePhoto(); else -> chooseFile() }
    }

    private fun choosePhoto() {
        val several = free().takeIf { it > 1 }
        try { startActivityForResult(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*").apply { if (several != null) putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, several) }, PICK) }
        catch (_: android.content.ActivityNotFoundException) { say("No app can open this.") }
    }

    /** Android's own picker, for every kind: what cannot be read is said by its name. */
    private fun chooseFile() {
        try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), FILE) }
        catch (_: android.content.ActivityNotFoundException) { say("No app can open this.") }
    }

    /** Copies what was picked. Each stands in the bar at once, by its name. [photos]: from the photo picker or the camera. */
    internal fun take(all: List<Uri>, photos: Boolean = false, after: () -> Unit = {}) {
        val now = draft
        val uris = all.take(maxOf(0, free()))
        now.refused = if (uris.size < all.size) listOf(FileRefusal.MANY.line("")) else emptyList()
        val phone = phone
        val main = android.os.Handler(mainLooper)
        val marks = uris.map { it to Thing.Coming() }
        now.set(now.things + marks.map { it.second })
        background {
            for ((uri, mark) in marks) {
                val name = if (photos) "" else phone.fileDesk.named(uri).first
                if (!photos) main.post { now.named(mark, name) }
                var problem: String? = null
                val thing = if (photos || phone.contentResolver.getType(uri)?.startsWith("image/") == true)
                    runCatching { Thing.Photo(ChatPictures.shrink(phone.contentResolver, uri)) }.getOrNull().also { if (it == null) problem = if (photos) "This photo can’t be read." else FileRefusal.BROKEN.line(name) }
                else try { Thing.Doc(phone.fileDesk.take(uri)) } catch (refused: FileRefused) { problem = refused.why.line(name); null }
                main.post {
                    // Its cross was tapped meanwhile.
                    if (!now.came(mark, thing) && thing is Thing.Doc) phone.io.execute { phone.fileDesk.files.removeDraft(thing.ref.id) }
                    problem?.let { now.refused = (now.refused + it).distinct(); now.changed() }
                }
                // While the owner types the question, the pages are read.
                if (thing is Thing.Doc && thing.ref.kind == FileKind.PDF) kotlin.concurrent.thread(isDaemon = true, name = "chat-file") { runCatching { phone.fileDesk.text(thing.ref) } }
            }
            after()
        }
    }

    /** The things in the bar, each with its own cross. */
    private fun showThings() {
        sendable()
        extras()
        // Coming to the front clears the line, so it is said after that.
        if (!draft.said && phone.chatInFront) { say(draft.refused.joinToString("\n")); draft.said = true }
        attached.removeAllViews()
        val all = draft.things
        fun drop(thing: Thing) {
            draft.set(draft.things - thing)
            if (thing is Thing.Doc) phone.io.execute { phone.fileDesk.files.removeDraft(thing.ref.id) }
        }
        val single = all.singleOrNull() as? Thing.Photo
        all.forEachIndexed { i, thing ->
            if (i > 0) attached.gap(10)
            val size = dp(if (single != null) 96 else 64)
            val view = when (thing) {
                is Thing.Photo -> rounded(BitmapFactory.decodeByteArray(thing.bytes, 0, thing.bytes.size)).apply { contentDescription = "Photo to send"; scaleType = ImageView.ScaleType.CENTER_CROP }
                is Thing.Doc -> tile(thing.ref, inBar()).apply { contentDescription = "File to send: ${thing.ref.name}, ${thing.ref.detail}"; isFocusable = true }
                is Thing.Coming -> tile(ChatItem.FileRef("", thing.name.ifEmpty { "…" }, FileKind.TXT, 0), inBar(), ready = false).apply { contentDescription = "Adding ${thing.name}" }
            }
            attached.addView(row().apply {
                val holder = FrameLayout(context).apply { addView(view, if (thing is Thing.Photo) FrameLayout.LayoutParams(size, size) else FrameLayout.LayoutParams(-2, -2)) }
                if (single != null) { addView(holder, -2, -2); gap(8) } else flex(holder)
                val name = when (thing) { is Thing.Photo -> "the photo"; is Thing.Doc -> thing.ref.name; is Thing.Coming -> thing.name }
                addView(round(R.drawable.chat_close, "Remove $name", Color.TRANSPARENT, link) { drop(thing) }.apply { id = R.id.chat_thing_gone }, dp(48), dp(48))
                if (single != null) gravity = Gravity.TOP
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun inBar() = if (night) 0x33000000 else paper

    /** A file: a coloured square with its kind, its name on one line and what it holds. */
    private fun tile(ref: ChatItem.FileRef, tone: Int, ready: Boolean = true, below: String = if (ready) ref.detail else "Adding…", icon: String = ref.kind.label) = row().apply {
        id = R.id.chat_file
        background = RippleDrawable(ColorStateList.valueOf(0x25008866), surface(tone, 15), null)
        setPadding(dp(9), dp(9), dp(14), dp(9))
        minimumWidth = dp(190)
        val ink = if (tone == paper) dark else if (night) dark else Color.WHITE
        addView(square(if (ready) icon else "…"), dp(42), dp(46))
        gap(10)
        addView(stack().apply {
            label(ref.name, 15, ink, bold = true).apply { id = R.id.chat_file_name; isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; layoutParams = LinearLayout.LayoutParams(-2, -2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            gap(4)
            label(below, 13, ink).apply { alpha = .8f; maxLines = 1; layoutParams = LinearLayout.LayoutParams(-2, -2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        }, LinearLayout.LayoutParams(-2, -2))
    }

    /** In the place of a photo or a picture from the web that was deleted while its message stayed. */
    private fun deleted(name: String, tone: Int = if (night) 0x33000000 else paper): View = tile(ChatItem.FileRef("", name, FileKind.TXT, 0), tone, below = DELETED, icon = if (name == "Photo") KindSquare.PHOTO else KindSquare.WEB).apply {
        alpha = PALE
        minimumWidth = 0
        contentDescription = "$name, deleted"
    }

    /** Several photos of one message, two in a row. */
    private fun photos(all: List<String>) = stack().apply {
        all.chunked(2).forEachIndexed { r, pair ->
            if (r > 0) gap(RIM)
            addView(row().apply {
                pair.forEachIndexed { i, name ->
                    if (i > 0) gap(RIM)
                    addView(rounded(null).apply {
                        id = R.id.chat_photo
                        contentDescription = "Photo ${2 * r + i + 1} of ${all.size}. Open it large"
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setOnClickListener { large(name) }
                        background { val picture = chat.photo(name)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                            runOnUiThread { if (!isDestroyed) { if (picture != null) setImageBitmap(picture) else contentDescription = "This photo can’t be opened" } } }
                    }, dp(112), dp(112))
                }
            }, -2, -2)
        }
    }

    private fun takePhoto() {
        // Android asks for the camera here because the app names it for calls.
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA)
        val target = ChatPictures.target(this)
        try {
            startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, target)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newRawUri(null, target) }, TAKE)
        } catch (_: android.content.ActivityNotFoundException) { say("No app can open this.") }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        // Without a grant or a refusal the question was only interrupted. It comes again with the next message.
        if (code == NOTICES && grants.isNotEmpty()) phone.askedForNotices = true
        if (code == MIC && grants.isNotEmpty()) {
            if (grants[0] == PackageManager.PERMISSION_GRANTED) dictate() else say("Allow the microphone in Setup › Permissions.")
        }
        if (code != CAMERA) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) takePhoto() else say("Allow the camera in Android’s app settings.")
    }

    @Deprecated("The platform's own form without AndroidX")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        if (code != PICK && code != TAKE && code != FILE) return
        if (result != RESULT_OK) { if (code == TAKE) background { ChatPictures.forget(this) }; return }
        val clip = data?.clipData
        val uris = if (code == TAKE) listOf(ChatPictures.target(this)) else if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data?.data)
        take(uris, photos = code != FILE) { if (code == TAKE) ChatPictures.forget(this) }
    }

    private fun rounded(picture: Bitmap?) = ImageView(this).apply {
        setImageBitmap(picture)
        clipToOutline = true
        background = surface(mint, 12)
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
    }

    /** The room for a bubble's photo. Its picture is opened off the main thread ([loadPicture]). */
    private fun picture(name: String) = rounded(null).apply {
        id = R.id.chat_photo
        contentDescription = "Photo. Open it large"
        adjustViewBounds = true
        minimumWidth = dp(160)
        minimumHeight = dp(120)
        maxHeight = dp(260)
        maxWidth = dp(320)
        setOnClickListener { large(name) }
    }

    private fun loadPicture(holder: View, name: String) {
        val view = holder.findViewById<ImageView>(R.id.chat_photo) ?: return
        background {
            // As large as the bubble shows it at most. A saved drawing has the whole screen's pixels.
            val picture = chat.photo(name)?.let { ChatPictures.small(it, dp(320)) }
            runOnUiThread { if (!isDestroyed) { if (picture != null) view.setImageBitmap(picture) else view.contentDescription = "This photo can’t be opened" } }
        }
    }

    private fun large(name: String) = background {
        val picture = chat.photo(name)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: return@background
        runOnUiThread { if (!isDestroyed) enlarge(picture, "Photo. Close") }
    }

    /** What is missing for the first request, on the Setup button and in what a screen reader says of it. */
    private fun countMissing() {
        val missing = phone.missing()
        bubble.count = missing.count
        setupButton.stateDescription = missing.spoken
        list.removeCallbacks(countAgain)
        Controls.lookAgain(PhoneService.active != null, Controls.goneFor())?.let { list.postDelayed(countAgain, it) }
    }
    private val countAgain = Runnable { countMissing() }

    // ---- The call

    private fun callButton() {
        val on = PhoneService.active?.inSession == true
        // One microphone: during a call it belongs to the call.
        mic.isEnabled = !on
        mic.alpha = if (on) .35f else 1f
        if (on) dictation.drop()
        if (callButton.tag == on) return
        callButton.setImageResource(if (on) R.drawable.setup_stop else R.drawable.chat_call)
        // Filled only while a call is on. Else it looks like the setup button beside it.
        callButton.imageTintList = ColorStateList.valueOf(if (on) Color.WHITE else link)
        callButton.over(if (on) danger else solid, ROUND / 2)
        val side = (dp(ROUND) - dp(25)) / 2
        callButton.setPadding(side, side, side, side)
        callButton.contentDescription = if (on) "End call" else "Start call"
        callButton.tooltipText = callButton.contentDescription
        callButton.tag = on
    }

    /** What the Start button did: the same checks, said here. The page closes, the home screen comes up and the call opens. */
    private fun toggleCall() {
        if (isFinishing || !screenAvailable()) return
        val service = PhoneService.active
        val on = service?.inSession == true
        // A button that has not caught up must never start a call instead of ending one, or the other way round.
        if (callButton.tag != on) return callButton()
        if (on) {
            service?.endSession()
            say("")
            return callButton()
        }
        // Its line stands above the message bar, which is away during a search.
        fun tell(why: String) { search(false); say(why) }
        phone.liveIssue()?.let { return tell(it) }
        if (service == null) return
        if (phone.liveChoice()?.let(Engines::usable) != true) return tell(Engines.NEEDS_PICTURES)
        if (!service.floating.start()) return tell("Check $APP_NAME controls and try again.")
        window.decorView.windowInsetsController?.hide(WindowInsets.Type.ime())
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        phone.leaveForCall(service)
    }

    // ---- Search

    private val lookFor = Runnable { results() }
    /** The owner is about three screens back, and how far Search has come in beside the arrow for it, 0 to 1. */
    private var far = false
    private var joined = 0f
    private var joining: ValueAnimator? = null

    /** The way to the field and back. [clock] is its time, but the way up and down goes with the keyboard wherever that moves. */
    private val walk = SearchWay.Walk()
    private var clock: ValueAnimator? = null
    private var lift: ValueAnimator? = null
    /** The middle of the field goes from here to [goal], and how much of that way is done. */
    private var liftFrom = 0f
    private var risen = 1f
    private val lateLift = Runnable { liftAlone(0) }
    /** The keyboard's height once it stands, and while it moves. */
    private var keys = 0
    private var keysNow = 0
    private var riding: WindowInsetsAnimation? = null
    private val moving get() = clock != null || risen < 1f
    /** The arrow belongs to where the chat will stand. */
    private var arrow = true
    /** The found message to show once the way back is done. */
    private var chosen: String? = null
    /** What the finger had already pressed the button down to. */
    private var pressed = 1f

    /** Results stay at their end, where the best one is, whatever the keyboard does. */
    private inner class Found : ScrollView(this@ChatActivity) {
        private var last = true
        fun toLast() { last = true; requestLayout() }
        private fun low() = maxOf(0, getChildAt(0).height + paddingTop + paddingBottom - height)
        override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) { super.onScrollChanged(x, y, oldX, oldY); if (!isInLayout) last = y >= low() - dp(8) }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); if (last) scrollTo(0, low()) }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun searchField() {
        val words = field("Search", android.text.InputType.TYPE_CLASS_TEXT).apply {
            id = R.id.chat_words
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = null
            setPadding(0, 0, 0, 0)
            defaultFocusHighlightEnabled = false
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) { list.removeCallbacks(lookFor); if (searching) list.postDelayed(lookFor, 250) }
            })
        }
        val leave = round(R.drawable.setup_back, "Back", Color.TRANSPARENT, link) { if (!moving) search(false) }.apply { id = R.id.chat_back }
        find = SearchField(this, View(this).pressable(solid, 20).apply { setStroke(dp(1), ScreenTone.line(night)) }, link, words, leave).apply {
            id = R.id.chat_find
            visibility = View.GONE
            setOnClickListener { if (!moving) search(true) }
        }
        hits = stack()
        found = Found().apply {
            id = R.id.chat_found
            clipToPadding = false
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            defaultFocusHighlightEnabled = false
            addView(FrameLayout(context).apply { addView(hits, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)) }, -1, -2)
        }
        veil = FrameLayout(this).apply {
            visibility = View.GONE
            setOnTouchListener { _, _ -> true }
            addView(found, -1, -1)
        }
    }

    /** Search glides in beside the arrow, or out, and the arrow makes way for it. */
    private fun join(on: Boolean) {
        if (on == far) return
        far = on
        if (on) find.visibility = View.VISIBLE
        joining?.cancel()
        joining = ValueAnimator.ofFloat(joined, if (on) 1f else 0f).apply {
            duration = 280
            addUpdateListener { joined = it.animatedValue as Float; placeSearch() }
            start()
        }
    }

    /** The middle of the field where it is going: just above the keyboard or where the bar was, or beside the arrow. */
    private fun goal() = if (searching) stage.height - safe.bottom - dp(if (keyboard) 8 else 4) - dp(SearchField.HIGH) / 2f else foot.top - dp(14 + 22).toFloat()
    private fun height() = SearchWay.mix(liftFrom, goal(), risen)

    /** Puts the button or the field at its place for this moment. */
    private fun placeSearch() {
        val at = SearchWay.beside(stage.width / 2f, find.small.toFloat(), dp(44).toFloat(), dp(8).toFloat(), joined)
        down.translationX = at.aside
        val grown = walk[SearchWay.Part.GROWN]
        if (joined == 0f && !searching && !moving && !far) { find.visibility = View.GONE; return }
        val shy = (1 - SearchWay.mix(pressed, 1f, grown)) / 2
        val half = SearchWay.mix(dp(SearchField.TOUCH) * (.5f - shy), dp(SearchField.HIGH) / 2f, grown)
        val middle = height()
        find.alpha = maxOf(joined, grown)
        find.put(SearchWay.mix(at.left + at.width * shy, edgeLeft.toFloat(), grown), middle - half,
            SearchWay.mix(at.left + at.width * (1 - shy), (stage.width - edgeRight).toFloat(), grown), middle + half)
        if (searching) found.translationY = middle - goal()
    }

    private fun standFound() {
        val half = dp(SearchField.HIGH) / 2
        found.setPadding(edgeLeft, safe.top + dp(TOP + ROUND + 10), edgeRight, half + dp(8))
        // Down to the middle of the field: a result that is scrolled away goes behind its round end.
        (found.layoutParams as FrameLayout.LayoutParams).bottomMargin = safe.bottom + dp(if (keyboard) 8 else 4) + half
        found.requestLayout()
    }

    /** Ends a fling now. fling(0) would end it with the next frame that is drawn, and out of sight that is the one after the chat was put elsewhere. */
    private fun stopScrolling() {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
            val now = android.os.SystemClock.uptimeMillis()
            MotionEvent.obtain(now, now, action, 0f, 0f, 0).also { scroll.onTouchEvent(it); it.recycle() }
        }
    }

    private fun search(on: Boolean) {
        if (on == searching) return
        closeMenu(now = true)
        dictation.drop()
        list.removeCallbacks(lookFor)
        liftFrom = height()
        risen = 0f
        searching = on
        turn++
        val keyboardMoves = if (on) !keyboard else keyboard
        if (on) {
            // The chat stays where it is, also in the middle of a fling.
            stopScrolling()
            down.animate().cancel()
            joining?.end()
            find.animate().cancel()
            pressed = find.scaleX
            find.scaleX = 1f
            find.scaleY = 1f
            find.field(true)
            hits.removeAllViews()
            veil.visibility = View.VISIBLE
            standFound()
            keysNow = keys
            if (ValueAnimator.areAnimatorsEnabled()) stage.setWindowInsetsAnimationCallback(ride)
            // One Back is enough, also while the keyboard is open.
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, back)
            find.words.requestFocus()
            find.words.post { if (searching) window.decorView.windowInsetsController?.show(WindowInsets.Type.ime()) }
        } else {
            window.decorView.windowInsetsController?.hide(WindowInsets.Type.ime())
            stand()
        }
        // For a screen reader the round buttons come before the chat, and before the results while they stand there.
        for (button in listOf(setupButton, callButton)) button.accessibilityTraversalBefore = if (on) R.id.chat_found else R.id.chat_page
        arrow = behind() > dp(160)
        walk()
        // The keyboard takes the field along. If none comes, as with a real one, the field goes alone.
        lift?.let { lift = null; it.cancel() }
        list.removeCallbacks(lateLift)
        if (!moving) return
        if (!keyboardMoves) liftAlone(if (on) 70 else 0) else if (riding == null) list.postDelayed(lateLift, if (on) 500 else 250)
    }

    /** The parts that need no keyboard. Without Android's animations all of it is done at once. */
    private fun walk() {
        clock?.let { clock = null; it.cancel() }
        walk.turn(searching)
        if (!ValueAnimator.areAnimatorsEnabled()) return arrive()
        val end = SearchWay.end(searching)
        clock = ValueAnimator.ofFloat(0f, end.toFloat()).apply {
            duration = end.toLong()
            interpolator = null
            addUpdateListener { walk.at(it.animatedValue as Float); look() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { if (clock === animation) { clock = null; settle() } }
            })
            start()
        }
    }

    private fun liftAlone(after: Int) {
        liftFrom = height()
        risen = 0f
        lift = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (searching) 300 else 280
            startDelay = after.toLong()
            setInterpolator { SearchWay.calm(it) }
            addUpdateListener { risen = it.animatedValue as Float; placeSearch() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { if (lift === animation) { lift = null; risen = 1f; settle() } }
            })
            start()
        }
    }

    /** The field is as far on its way as the keyboard is on its own, so they are never apart and never over each other. */
    private val ride = object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
        private var from = 0
        override fun onPrepare(animation: WindowInsetsAnimation) {
            if (animation.typeMask and WindowInsets.Type.ime() == 0) return
            liftFrom = height()
            risen = 0f
            lift?.let { lift = null; it.cancel() }
            list.removeCallbacks(lateLift)
            riding = animation
            from = keysNow
        }
        override fun onProgress(insets: WindowInsets, running: List<WindowInsetsAnimation>): WindowInsets {
            if (riding != null && riding in running) {
                keysNow = insets.getInsets(WindowInsets.Type.ime()).bottom
                risen = SearchWay.along(from, keys, keysNow)
                placeSearch()
            }
            return insets
        }
        override fun onEnd(animation: WindowInsetsAnimation) {
            if (animation !== riding) return
            riding = null
            keysNow = keys
            risen = 1f
            settle()
        }
    }

    private fun look() {
        fun View.seen(part: Float) { alpha = part; visibility = if (part == 0f) View.INVISIBLE else View.VISIBLE }
        scroll.seen(walk[SearchWay.Part.CHAT])
        foot.seen(walk[SearchWay.Part.BAR])
        down.seen(if (arrow) walk[SearchWay.Part.ARROW] else 0f)
        found.alpha = walk[SearchWay.Part.FOUND]
        find.look(walk)
        placeSearch()
    }

    /** Ends the way at once, wherever it is. */
    private fun arrive() {
        if (!moving) return
        clock?.let { clock = null; it.cancel() }
        lift?.let { lift = null; it.cancel() }
        list.removeCallbacks(lateLift)
        riding = null
        keysNow = keys
        risen = 1f
        walk.at(SearchWay.end(searching).toFloat())
        look()
        settle()
    }

    /** At the end of the way there or back. */
    private fun settle() {
        placeSearch()
        if (moving) return
        if (searching) return
        stage.setWindowInsetsAnimationCallback(null)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        pressed = 1f
        find.words.text.clear()
        find.field(false)
        hits.removeAllViews()
        veil.visibility = View.GONE
        stand()
        down.tag = arrow
        if (!arrow) down.visibility = View.GONE
        showDown()
        if (scroll.scrollY < scroll.height && !whole && !loading) older()
        val row = chosen?.let { views[it]?.second }?.let { it as? SwipeRow ?: (it as? ViewGroup)?.getChildAt(0) as? SwipeRow }
        chosen = null
        row?.let(::glow)
        if (getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled)
            (row?.let { if (it.body.visibility == View.VISIBLE) it.body else it.face } ?: find).performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS.id, null)
        // What came during the search.
        load()
    }

    private fun glow(row: SwipeRow) {
        val ring = FoundGlow(if (night) link else Color.rgb(64, 170, 145), resources.displayMetrics.density)
        row.face.foreground = ring
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FoundGlow.MS
            interpolator = null
            addUpdateListener { ring.time = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { if (row.face.foreground === ring) row.face.foreground = null }
            })
            start()
        }
    }

    private fun results() {
        val asked = find.words.text.toString().trim()
        val mine = ++turn
        background {
            val all = if (asked.isEmpty()) emptyList() else chat.find(asked)
            runOnUiThread {
                if (mine != turn || !searching || isDestroyed) return@runOnUiThread
                val first = hits.childCount == 0
                hits.removeAllViews()
                if (asked.isNotEmpty() && all.isNullOrEmpty()) hits.label(if (all == null) "The chat can’t be read right now." else "Nothing found.", 15, quiet).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(12)) }
                // The best one stands nearest to the field.
                for (f in all.orEmpty().asReversed()) {
                    if (hits.childCount > 0) hits.gap(8)
                    hits.addView(stack().apply {
                        id = if (f.call == null) R.id.chat_hit else R.id.chat_hit_call
                        pressable(raised, 16, shrink = false)
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        isFocusable = true
                        label("${f.who} · ${dayName(Instant.ofEpochMilli(f.at).atZone(zone).toLocalDate())}", 13, quiet)
                        gap(4)
                        label(ChatText.around(f.text, asked, alreadyPlain = true), 15).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }
                        setOnClickListener { if (f.call != null) transcript(f.call) else jump(f) }
                    }, -1, -2)
                }
                found.toLast()
                if (first && ValueAnimator.areAnimatorsEnabled()) (0 until hits.childCount).map(hits::getChildAt).filter { it !is android.widget.Space }.asReversed().take(10).forEachIndexed { i, v ->
                    v.alpha = 0f
                    v.translationY = dp(10).toFloat()
                    v.animate().alpha(1f).translationY(0f).setStartDelay(35L * i).setDuration(200).setInterpolator { SearchWay.calm(it) }.start()
                }
            }
        }
    }

    /** Back to the chat, at the message that was found, with its time below it. The chat is put there while it is out of sight. */
    private fun jump(f: ChatStore.Found) {
        if (!searching || chosen != null) return
        val here = shown.orEmpty().firstOrNull { it.id == f.item && views[it.id] != null }
        if (here != null) {
            if (timed != here.id) toggleTime(here)
            return land(here.id)
        }
        val mine = ++turn
        background {
            val page = chat.since(f.at, Long.MAX_VALUE) ?: return@background
            runOnUiThread {
                if (isDestroyed || mine != turn || !searching) return@runOnUiThread
                whole = page.size < ChatStore.PAGE
                timed = f.item
                show(page)
                land(f.item)
            }
        }
    }

    private fun land(item: String?) {
        chosen = item
        atEnd = false
        list.requestLayout()
        scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                scroll.viewTreeObserver.removeOnPreDrawListener(this)
                val view = item?.let { views[it]?.second }
                scroll.scrollTo(0, if (view == null) end() else SearchWay.scroll(list.top + view.top, view.height, list.paddingTop..scroll.height - list.paddingBottom, end()))
                atEnd = nearEnd()
                search(false)
                return true
            }
        })
    }

    internal companion object {
        private const val NOT_SHARED = "This can’t be shared right now."
        private val MENU = listOf(ChatMenu.Entry(R.id.chat_reply, "Reply", R.drawable.chat_reply), ChatMenu.Entry(R.id.chat_copy, "Copy", R.drawable.chat_copy),
            ChatMenu.Entry(R.id.chat_share, "Share", R.drawable.chat_share),
            ChatMenu.Entry(R.id.chat_save, "Save", R.drawable.setup_export), ChatMenu.Entry(R.id.chat_select, "Select text", R.drawable.chat_select),
            ChatMenu.Entry(R.id.chat_delete, "Delete", R.drawable.chat_delete, grave = true))
        /** For selected words. */
        private val PART = MENU.take(3)
        /** For one picture of a row. */
        private val PICTURE = MENU.filter { it.id == R.id.chat_reply || it.id == R.id.chat_share || it.id == R.id.chat_save || it.id == R.id.chat_delete }
        /** A found picture alone and in a row, and the bubble's rim around it, in dp. */
        private const val ONE = 260
        /** So long after a finger left, a press is still the finger's. */
        private const val FINGER_MS = 500L
        private const val MANY = 176
        private const val RIM = 6
        private val ADD = listOf(ChatMenu.Entry(R.id.chat_take, "Take a photo", R.drawable.chat_camera),
            ChatMenu.Entry(R.id.chat_choose, "Choose a photo", R.drawable.chat_picture), ChatMenu.Entry(R.id.chat_pick_file, "File", R.drawable.chat_file))
        /** The most height of what goes along, in dp: three files and a part of the next. */
        private const val THINGS_HIGH = 256
        /** What is left of the other bubbles while one is held. */
        private const val DIM = .28f
        /** How far the surface of a word to tap reaches past it. */
        private const val SIDE = 10
        /** The reply icon of a swipe, and how small it begins. */
        private const val ICON = 36
        private const val SMALL = .4f
        private val SPRING = android.view.animation.PathInterpolator(.2f, 1.5f, .4f, 1f)
        /** Below a thing that is gone while its message stayed, and how pale it is. */
        private const val DELETED = "Deleted"
        private const val PALE = .55f
        private const val DICTATE = "Dictate"
        private val CUT = "Only the first %,d characters fit.".format(java.util.Locale.US, ChatScreen.MOST)
        /** The round buttons at the top, and how far below the status bar they stand. */
        const val ROUND = 54
        /** On the line of the floating icon. */
        const val TOP = dev.airhand.Guides.LINE_DP - ROUND / 2
        /** How the chat fades out: how much of the page's tone lies over it, and where. Above in parts of the way, below in dp from its top. */
        private val ABOVE = listOf(.96f to 0f, .9f to .24f, .68f to .48f, .32f to .74f, 0f to 1f)
        private val BELOW = listOf(0f to 0, .55f to 34, .95f to 72, 1f to 92, 1f to 10_000)
        /** The page's widest column. */
        private const val COLUMN = 840
        private const val NOTICES = 31
        private const val CAMERA = 32
        private const val PICK = 33
        private const val TAKE = 34
        private const val MIC = 35
        private const val FILE = 36
    }
}

/** Use the receiving view's own text size and colour, also on the page over another app. */
internal fun ChatText.Shown.style(out: SpannableStringBuilder, view: TextView) {
    fun dp(n: Int) = (view.resources.displayMetrics.density * n + .5f).toInt()
    fun span(range: IntRange, value: Any) {
        if (!range.isEmpty()) out.setSpan(value, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    for (range in bold) span(range, StyleSpan(Typeface.BOLD))
    for (range in italic) span(range, StyleSpan(Typeface.ITALIC))
    for ((range, scale) in headings) {
        span(range, android.text.style.RelativeSizeSpan(scale))
        if (range.first > 0) span(range, android.text.style.LineHeightSpan { _, start, _, _, _, fm ->
            if (start == range.first) { fm.ascent -= dp(5); fm.top -= dp(5) }
        })
    }
    for ((range, depth) in items) {
        if (depth > 0) span(range, LeadingMarginSpan.Standard(dp(16) * depth))
        val number = numbers[range.first]
        if (number == null) span(range, BulletSpan(dp(10), view.currentTextColor, dp(3)))
        else span(range, LeadingMarginSpan.Standard(0, Math.round(view.paint.measureText(number))))
    }
}
