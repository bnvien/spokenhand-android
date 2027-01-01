package dev.airhand.lab

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import android.os.Bundle
import android.widget.*
import android.window.OnBackInvokedDispatcher
import org.json.JSONArray
import java.time.LocalDate

/** Separate app. No shared storage, IPC or test hooks for the assistant. */
class ListActivity : Activity() {
    private val prefs by lazy { getSharedPreferences(listName, MODE_PRIVATE) }
    companion object {
        // Instrumentation uses a separate list each run so synthetic data never hides older rows.
        internal var listName = "list"
        internal var alternate = false
        internal var icons: String? = null
    }
    private val tasks by lazy {
        val json = JSONArray(prefs.getString("tasks", "[]"))
        MutableList(json.length()) { json.getString(it) }
    }
    private var editing = false
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private var pageContent: LinearLayout? = null
    private fun LinearLayout.fitDisplay() {
        val inset = maxOf(dp(22), (resources.displayMetrics.widthPixels - dp(500)) / 2)
        setPadding(inset, dp(58), inset, dp(48))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        pageContent?.fitDisplay()
    }

    private fun page(title: String): LinearLayout {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitDisplay()
            addView(TextView(context).apply {
                text = getString(R.string.brand)
                textSize = 12f
                letterSpacing = 0.12f
                setTextColor(Color.rgb(65, 78, 150))
                setPadding(0, 0, 0, dp(8))
            })
            addView(TextView(context).apply {
                text = title
                textSize = 28f
                setTextColor(Color.rgb(33, 39, 70))
                setPadding(0, 0, 0, dp(14))
            })
        }
        pageContent = body
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(243, 245, 252))
            addView(body)
        })
        return body
    }
    private fun LinearLayout.button(label: String, onClick: () -> Unit) {
        addView(Button(context).apply {
            isAllCaps = false
            text = label
            val primary = label in setOf("New task", "Add a task", "Save", "Done")
            stateListAnimator = null
            textSize = 17f
            setTextColor(if (primary) Color.WHITE else Color.rgb(47, 60, 138))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (primary) Color.rgb(64, 77, 163) else Color.WHITE)
            }
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(10) })
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.decorView.windowInsetsController?.setSystemBarsAppearance(APPEARANCE_LIGHT_STATUS_BARS, APPEARANCE_LIGHT_STATUS_BARS)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (editing) list() else finish()
        }
        list()
    }
    private fun browse() {
        editing = true
        page("Examples").apply {
            repeat(24) { i -> addView(TextView(context).apply {
                text = getString(R.string.sample, i + 1)
                textSize = 18f
                minHeight = dp(56)
            }) }
            button("End of examples") { list() }
        }
    }

    // Instrumentation-only accessibility ambiguity. Both controls have the same geometry,
    // label and class. Only their pixels distinguish creation from read-only browsing.
    private fun LinearLayout.iconRow(layout: String) {
        val row = LinearLayout(context)
        addView(row)
        fun show(icon: ImageButton, add: Boolean) {
            icon.setImageResource(when {
                layout == "blank" -> 0
                add -> R.drawable.add_item
                else -> R.drawable.browse
            })
            icon.setOnClickListener { if (add) edit(null) else browse() }
        }
        val icons = List(2) { index ->
            ImageButton(context).apply {
                contentDescription = getString(R.string.generic_action)
                setPadding(dp(11), dp(11), dp(11), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.WHITE)
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                show(this, index == if (layout == "right") 1 else 0)
                row.addView(this, LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(16) })
            }
        }
        if (layout == "swap") row.postDelayed({
            if (row.isAttachedToWindow) icons.forEachIndexed { i, icon -> show(icon, i == 1) }
        }, 1800)
    }

    private fun list() {
        editing = false
        page(if (alternate) "Today and later" else "My tasks").apply {
            val layout = icons
            if (layout != null) iconRow(layout) else {
                if (!alternate) button("New task") { edit(null) }
                button("Browse examples", ::browse)
            }
            tasks.forEachIndexed { i, title ->
                button(title) { edit(i) }
                prefs.getString("due$i", null)?.let { date ->
                    addView(TextView(context).apply { text = getString(R.string.due, date); textSize = 18f })
                }
            }
            if (alternate) button("Add a task") { edit(null) }
        }
    }
    private fun edit(index: Int?) {
        editing = true
        page(if (index == null) "Add an item" else "Edit task").apply {
            val field = EditText(context).apply {
                hint = "Task title"
                setTextColor(Color.rgb(33, 39, 70))
                textSize = 22f
                minHeight = dp(56)
                setSingleLine()
                if (index != null) setText(tasks[index])
            }
            val due = CheckBox(context).apply {
                text = getString(if (alternate) R.string.due_tomorrow else R.string.tomorrow)
                isChecked = index != null && prefs.getString("due$index", null) == LocalDate.now().plusDays(1).toString()
            }
            if (alternate) {
                button("Cancel") { list() }
                addView(due)
                addView(field)
            } else {
                addView(field)
                addView(due)
            }
            button(if (alternate) "Done" else "Save") {
                val title = field.text.toString().trim()
                if (title.isEmpty()) return@button
                val pos = index ?: tasks.size
                if (index == null) tasks.add(title) else tasks[index] = title
                prefs.edit().putString("tasks", JSONArray(tasks).toString())
                    .putString("due$pos", if (due.isChecked) LocalDate.now().plusDays(1).toString() else null)
                    .apply()
                list()
            }
            if (!alternate) button("Cancel") { list() }
        }
    }
}
