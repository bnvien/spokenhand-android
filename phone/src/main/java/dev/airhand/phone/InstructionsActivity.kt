package dev.airhand.phone

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.airhand.screenAvailable

/** Setup › Instructions: what the planner and the voice are always told, to read. It looks like the page with the skills, and nothing can be changed. */
class InstructionsActivity : Screen() {
    override val followsNight = true

    /** The page with the list. It stays as it is while a text is open. */
    private lateinit var list: View
    private lateinit var scroll: ScrollView
    private var opened: Instruction? = null
    private val back = android.window.OnBackInvokedCallback { close() }

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        slides(fromLeft = false)
        title = TITLE
        val body = scrollPage()
        scroll = body.parent as ScrollView
        scroll.id = R.id.instructions_page
        scroll.isSaveEnabled = false
        list = findViewById<FrameLayout>(android.R.id.content).getChildAt(0)
        body.column().apply {
            setupHead(TITLE, ::finish)
            label(ABOUT, 14, quiet)
            gap(16)
            for (reader in Instruction.Reader.entries) group(reader)
        }
        val top = state?.getInt(TOP) ?: 0
        if (top > 0) scroll.post { scroll.scrollTo(0, top) }
        Instructions.all.firstOrNull { it.name == state?.getString(OPENED) }?.let(::show)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(OPENED, opened?.name)
        outState.putInt(TOP, scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    private fun LinearLayout.group(reader: Instruction.Reader) {
        val texts = Instructions.of(reader)
        if (reader != Instruction.Reader.entries.first()) gap(20)
        addView(row().apply {
            setPadding(dp(6), 0, dp(10), 0)
            isScreenReaderFocusable = true
            isAccessibilityHeading = true
            flex(stack().apply { subheading(reader.title).id = R.id.skill_group })
            gap(8)
            addView(stack().apply { label(SkillGroup.number(texts.sumOf(Instructions::tokens)) + " tokens", 14, quiet, bold = true).id = R.id.skill_sum }, -2, -2)
        }, -1, -2)
        gap(10)
        addView(stack().apply {
            clipToOutline = true
            background = surface(raised, 22)
            for ((i, one) in texts.withIndex()) {
                if (i > 0) addView(View(context).apply { setBackgroundColor(ScreenTone.between(night)) }, -1, dp(1))
                addView(line(one), -1, -2)
            }
        }, -1, -2)
    }

    private fun line(one: Instruction): LinearLayout = row().apply {
        id = R.id.instruction_row
        minimumHeight = dp(52)
        setPadding(dp(16), dp(8), dp(14), dp(8))
        val size = SkillGroup.number(Instructions.tokens(one))
        flex(stack().apply { subheading(one.title) })
        gap(10)
        addView(stack().apply { label(size, 14, quiet) }, -2, -2)
        gap(8)
        addView(ImageView(context).apply {
            setImageResource(R.drawable.setup_next)
            imageTintList = ColorStateList.valueOf(ScreenTone.line(night))
        }, dp(20), dp(20))
        pressable(Color.TRANSPARENT, 14, shrink = false)
        isFocusable = true
        contentDescription = "${one.title}, $size tokens"
        setOnClickListener { if (ready()) slide(deeper = true) { show(one) } }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "open"))
            }
        }
    }

    /** Not while the list is still sliding in. */
    private fun ready() = hasWindowFocus() && screenAvailable() && !isFinishing && list.translationX == 0f

    private fun show(one: Instruction) {
        if (opened == null) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        opened = one
        title = one.title
        scrollPage().column().apply {
            setupHead(one.title, ::close)
            addView(card().apply { label(if (Instruction.Reader.VOICE in one.readers) Languages.now.told(one.text) else one.text, 15).apply { id = R.id.skill_text; setLineSpacing(0f, 1.2f) } }, -1, -2)
        }
    }

    private fun close() {
        opened ?: return
        opened = null
        title = TITLE
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        slide(deeper = false) {
            setContentView(list)
            list.requestApplyInsets()
        }
    }

    internal companion object {
        const val TITLE = "Instructions"
        const val ABOUT = "The rules $APP_NAME always follows. The planner is the AI that works out and does the steps. " +
            "The voice is the AI that talks with you. You can read the rules here, but not change them."
        private const val OPENED = "opened"
        private const val TOP = "top"
    }
}
