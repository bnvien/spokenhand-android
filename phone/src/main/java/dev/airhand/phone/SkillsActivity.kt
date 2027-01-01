package dev.airhand.phone

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.airhand.screenAvailable
import java.util.Locale

/** The two groups of the page with the skills. [choice]: how a skill gets here, on its own page. */
internal enum class SkillGroup(val title: String, val choice: String, val ahead: Boolean) {
    AHEAD("Sent ahead", "Ahead", true),
    NEEDED("Sent when needed", "When needed", false);

    /** Always in the order of the menu, which has no meaning. */
    val skills get() = Skills.all.filter { Skills.ahead(it) == ahead }
    val sum get() = number(skills.sumOf(Skills::tokens)) + " tokens"

    companion object {
        fun of(skill: Skill) = entries.first { it.ahead == Skills.ahead(skill) }
        fun number(tokens: Int): String = "%,d".format(Locale.US, tokens)
    }
}

/**
 * Setup › Skills: the owner decides which skills go to the planner with every conversation and which only when needed. None can be
 * turned off, so there is no switch. It is chosen on the skill's own page and nowhere else, and counts from the next conversation.
 */
class SkillsActivity : Screen() {
    override val followsNight = true

    /** The page with the list. It stays as it is while a skill is open. */
    private lateinit var list: View
    private lateinit var scroll: ScrollView
    private lateinit var groups: LinearLayout
    private val rows = mutableMapOf<Skill, View>()
    private var opened: Skill? = null
    /** The skill at the top of a page that Android builds anew, and how far it stood from there. */
    private var place: Pair<Skill, Int>? = null
    private val back = android.window.OnBackInvokedCallback { close() }
    private val page get() = findViewById<FrameLayout>(android.R.id.content)

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        slides(fromLeft = false)
        title = TITLE
        val body = scrollPage()
        scroll = body.parent as ScrollView
        scroll.id = R.id.skills_page
        scroll.isSaveEnabled = false
        list = page.getChildAt(0)
        body.column().apply {
            setupHead(TITLE, ::finish)
            label(ABOUT, 14, quiet)
            gap(16)
            groups = stack()
            addView(groups, -1, -2)
        }
        fill()
        place = Skills.named(state?.getString(PLACE))?.let { it to state!!.getInt(OFFSET) }
        Skills.named(state?.getString(OPENED))?.let(::show) ?: backToPlace()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(OPENED, opened?.name)
        (place ?: here())?.let { (skill, top) -> outState.putString(PLACE, skill.name); outState.putInt(OFFSET, top) }
        super.onSaveInstanceState(outState)
    }

    // ---- The list

    private fun fill() {
        groups.removeAllViews()
        rows.clear()
        for (group in SkillGroup.entries) groups.apply {
            if (group != SkillGroup.entries.first()) gap(20)
            addView(row().apply {
                setPadding(dp(6), 0, dp(10), 0)
                isScreenReaderFocusable = true
                isAccessibilityHeading = true
                flex(stack().apply { subheading(group.title).id = R.id.skill_group })
                gap(8)
                addView(stack().apply { label(group.sum, 14, quiet, bold = true).id = R.id.skill_sum }, -2, -2)
            }, -1, -2)
            gap(10)
            addView(rowsOf(group.skills.map { skill -> opens(skill).apply { id = R.id.skill_open }.also { rows[skill] = it } }.ifEmpty {
                listOf(row().apply {
                    minimumHeight = dp(ROW)
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                    flex(stack().apply { label("None", 14, quiet) })
                })
            }), -1, -2)
        }
        groups.gap(20)
        groups.addView(rowsOf(listOf(maps())), -1, -2)
    }

    /** One card, with a thin line between its rows. */
    private fun rowsOf(rows: List<View>) = stack().apply {
        clipToOutline = true
        background = surface(raised, 22)
        for ((i, one) in rows.withIndex()) {
            if (i > 0) addView(View(context).apply { setBackgroundColor(ScreenTone.between(night)) }, -1, dp(1))
            addView(one, -1, -2)
        }
    }

    /** The way to the maps of single apps, with a red dot while a run has something to tell. */
    private fun maps() = way(MapPages.TITLE) { startActivity(android.content.Intent(this, MapAppActivity::class.java)) }.apply {
        id = R.id.app_map
        if (phone.maps.shelf()?.notes.isNullOrEmpty()) return@apply
        addView(View(context).apply { background = surface(ScreenTone.BUBBLE, 5) }, 1, LinearLayout.LayoutParams(dp(10), dp(10)))
        contentDescription = "${MapPages.TITLE}, something to read"
    }

    /** A row with its name and size. A tap opens the page behind it. */
    private fun opens(skill: Skill) = way(skill.title) { slide(deeper = true) { show(skill) } }.apply {
        val size = SkillGroup.number(Skills.tokens(skill))
        addView(stack().apply { label(size, 14, quiet) }, 1, LinearLayout.LayoutParams(-2, -2))
        contentDescription = "${skill.title}, $size tokens"
    }

    /** A row that leads to another page. */
    private fun way(name: String, act: () -> Unit) = row().apply {
        minimumHeight = dp(ROW)
        setPadding(dp(16), dp(8), dp(14), dp(8))
        addView(stack().apply { subheading(name) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
        addView(ImageView(context).apply {
            setImageResource(R.drawable.setup_next)
            imageTintList = ColorStateList.valueOf(ScreenTone.line(night))
        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
        pressable(Color.TRANSPARENT, 14, shrink = false)
        isFocusable = true
        contentDescription = name
        setOnClickListener { if (ready()) act() }
        says("open")
    }

    /** Not while the list is still sliding in. */
    private fun ready() = hasWindowFocus() && screenAvailable() && !isFinishing && list.translationX == 0f

    // ---- One skill

    private fun show(skill: Skill) {
        if (opened == null) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        opened = skill
        title = skill.title
        scrollPage().column().apply {
            setupHead(skill.title, ::close)
            label(skill.about, 14, quiet)
            gap(16)
            addView(card().apply {
                choice("Send", SkillGroup.entries.map { it.choice }, SkillGroup.of(skill).ordinal, "Send", own = true) { Skills.move(skill, SkillGroup.entries[it].ahead) }
            }, -1, -2)
            gap(12)
            addView(card().apply { label("", 15).apply { id = R.id.skill_text; text = skill.text; setLineSpacing(0f, 1.2f) } }, -1, -2)
        }
    }

    override fun onResume() {
        super.onResume()
        if (opened == null) { val at = scroll.scrollY; fill(); scroll.post { scroll.scrollTo(0, at) } }
    }

    private fun close() {
        opened ?: return
        opened = null
        title = TITLE
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        fill()
        slide(deeper = false) {
            setContentView(list)
            list.requestApplyInsets()
        }
        backToPlace()
    }

    /** The first skill that is seen, when the page does not stand at its top. */
    private fun here(): Pair<Skill, Int>? = if (scroll.scrollY == 0) null else
        rows.entries.map { it.key to within(it.value) - scroll.scrollY }.filter { it.second >= 0 }.minByOrNull { it.second }
    private fun within(row: View) = Rect().also { scroll.offsetDescendantRectToMyCoords(row, it) }.top

    private fun backToPlace() {
        val (skill, top) = place ?: return
        place = null
        scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                scroll.viewTreeObserver.removeOnPreDrawListener(this)
                val was = scroll.scrollY
                rows[skill]?.let { scroll.scrollTo(0, within(it) - top) }
                return scroll.scrollY == was
            }
        })
    }

    internal companion object {
        const val TITLE = "Skills"
        const val ABOUT = "Know-how for one kind of request, such as shopping. Skills sent ahead are ready from the start of a conversation. " +
            "The others are fetched when a request needs them, which takes a moment longer."
        private const val ROW = 52
        private const val OPENED = "opened"
        private const val PLACE = "place"
        private const val OFFSET = "offset"
    }
}
