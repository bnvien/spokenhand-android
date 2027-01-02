package dev.airhand.phone

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView

/**
 * Settings › Shortcuts lists the requests the phone does at once, without the planner.
 * Each can be turned off, and the owner can add phrases for actions the phone already knows.
 */
class ShortcutsActivity : Screen() {
    private lateinit var mine: LinearLayout
    private lateinit var status: TextView
    override val followsNight = true

    override fun onCreate(state: Bundle?) {
        if (night) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        slides(fromLeft = false)
        setupPage("Shortcuts", ::finish).apply {
            label("Simple requests that your phone does by itself, right away. Everything else goes to the planner, which takes " +
                "1–2 seconds longer. If you turn a shortcut off, the planner does those requests too.", 14, quiet)
            gap(16)
            // Each section is one card, so "Add a shortcut" plainly belongs to Yours.
            addView(card().apply {
                heading("Built in")
                for ((i, kind) in Shortcuts.Kind.entries.withIndex()) {
                    if (i > 0) divider() else gap(8)
                    addView(Switch(context).apply {
                        subheading(kind.title)
                        minHeight = dp(48)
                        isSaveEnabled = false
                        isChecked = kind !in Shortcuts.off
                        setOnCheckedChangeListener { _, checked -> Shortcuts.set(kind, checked) }
                    }, -1, -2)
                    label("Words: " + kind.words, 14, quiet)
                    gap(4)
                    label("Does: " + kind.does, 14, quiet)
                }
            }, -1, -2)
            gap(16)
            // What the decision model recognizes, for reading only. The switches above hold for these too.
            addView(card().apply {
                heading(OwnWords.TITLE)
                gap(4)
                label(OwnWords.ABOUT, 14, quiet)
                for ((i, row) in OwnWords.ROWS.withIndex()) {
                    if (i > 0) divider() else gap(12)
                    subheading(row.title)
                    gap(4)
                    label(row.words, 14, quiet)
                }
            }, -1, -2)
            gap(16)
            addView(card().apply {
                heading("Yours")
                gap(4)
                label("Say your words alone, as the whole request. They work even when the built-in kind is off. " +
                    "In Live calls the voice model may reword them first.", 14, quiet)
                status = label("", 14, red).apply { visibility = View.GONE }
                mine = stack()
                addView(mine, -1, -2)
                gap(16)
                addView(action("Add a shortcut", mint, link) { add() }, -1, -2)
            }, -1, -2)
        }
        refresh()
    }

    private fun refresh() {
        mine.removeAllViews()
        mine.apply {
            if (Shortcuts.custom.isEmpty()) { gap(12); label("None yet.", 14, quiet) }
            for (item in Shortcuts.custom) {
                divider()
                // A list row with a trash icon, which asks before deleting.
                addView(row().apply {
                    flex(stack().apply {
                        subheading("“${item.phrase}”")
                        gap(4)
                        label(item.description, 14, quiet)
                    })
                    addView(android.widget.ImageView(context).apply {
                        setImageResource(R.drawable.setup_delete)
                        imageTintList = ColorStateList.valueOf(red)
                        scaleType = android.widget.ImageView.ScaleType.CENTER
                        contentDescription = "Delete shortcut " + item.phrase
                        isClickable = true
                        isFocusable = true
                        pressable(android.graphics.Color.TRANSPARENT, 24)
                        setOnClickListener {
                            if (hasWindowFocus()) sheet("Delete “${item.phrase}”?", null, null, "Delete", red) {
                                Shortcuts.remove(item); refresh()
                            }
                        }
                    }, dp(48), dp(48))
                }, -1, -2)
            }
        }
    }

    private fun tell(message: String) {
        status.text = message
        status.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun add() {
        val actions = Shortcuts.Action.entries
        var chosen = Shortcuts.Action.HOME
        val phrase = field("Words you’ll say, e.g. “go away”", InputType.TYPE_CLASS_TEXT)
        val app = field("App name, e.g. YouTube", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
            .apply { visibility = View.GONE }
        val body = stack().apply {
            addView(phrase, -1, -2)
            gap(12)
            subheading("What it does")
            val group = RadioGroup(context)
            for (action in actions) group.addView(RadioButton(context).apply {
                id = View.generateViewId()
                text = action.title
                textSize = 16f
                setTextColor(dark)
                buttonTintList = ColorStateList.valueOf(link)
                minHeight = dp(44)
                isChecked = action == chosen
                setOnCheckedChangeListener { _, on ->
                    if (on) { chosen = action; app.visibility = if (action == Shortcuts.Action.OPEN_APP) View.VISIBLE else View.GONE }
                }
            }, RadioGroup.LayoutParams(-1, -2))
            addView(group, -1, -2)
            addView(app, -1, -2)
        }
        sheet("Add a shortcut", null, body, "Add", link) {
            tell(Shortcuts.add(phrase.text.toString(), chosen, app.text.toString()).orEmpty())
            refresh()
        }
        phrase.requestFocus()
    }
}
