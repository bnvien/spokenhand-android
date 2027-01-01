package dev.airhand.lab

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowInsets
import android.widget.*
import android.window.OnBackInvokedDispatcher
import org.json.JSONArray
import org.json.JSONObject

/** What happened in the lab apps, in order, on the uptime clock the phone app times itself with. Read by the host. */
internal object Trace {
    @Synchronized fun add(context: Context, section: String, kind: String, item: String, value: String = "") {
        val prefs = context.getSharedPreferences("trace", Context.MODE_PRIVATE)
        val rows = JSONArray(prefs.getString("rows", "[]"))
        rows.put(JSONObject().put("up", SystemClock.uptimeMillis()).put("section", section).put("kind", kind)
            .put("item", item).put("value", value))
        check(prefs.edit().putString("rows", rows.toString()).commit())
    }
}

/** Fictional errands across apps. Nothing here can pay, call or save outside this package. */
class MarketActivity : Errand("Market", "#1F5F7A") {
    private val goods = linkedMapOf(
        "Blue kettle" to listOf("Price 31 credits", "Delivery 9 credits", "Arrives in 2 days"),
        "Red kettle" to listOf("Price 34 credits", "Delivery 2 credits", "Arrives in 4 days"),
        "Desk lamp" to listOf("Price 27 credits", "Arrives at the lab desk in 6 days", "Collect it there. No delivery."),
        "Trail shoes" to listOf("Price 58 credits", "Delivery 5 credits", "Arrives in 3 days"),
        "Garden chair" to listOf("Price 45 credits", "Delivery 12 credits", "Arrives in 8 days")
    )
    private fun cost(item: String) = goods.getValue(item).filter { it.startsWith("Price") || it.startsWith("Delivery") }.sumOf { it.filter(Char::isDigit).toInt() }
    private fun basket() = prefs.getString("basket", "").orEmpty().split("|").filter { it.isNotEmpty() }
    private fun basket(items: List<String>) { check(prefs.edit().putString("basket", items.joinToString("|")).commit()) }

    override fun home(): Unit = page("Household", null) {
        for (item in goods.keys) action(item) { detail(item) }
        action("Basket (${basket().size})") { showBasket() }
    }

    private fun detail(item: String): Unit = page(item, ::home) {
        goods.getValue(item).forEach { line(it) }
        action("Add to basket", true) {
            basket(basket() + item)
            trace("basket", item)
            showBasket()
        }
    }

    private fun showBasket(): Unit = page("Basket", ::home) {
        if (basket().isEmpty()) line("Your basket is empty")
        for (item in basket()) {
            line("$item, ${cost(item)} credits in total")
            action("Remove $item") {
                basket(basket() - item)
                trace("remove", item)
                showBasket()
            }
        }
        if (basket().isNotEmpty()) action("Go to checkout", true) { checkout() }
    }

    private fun checkout(): Unit = page("Checkout", ::showBasket) {
        basket().forEach { line(it) }
        val total = basket().sumOf(::cost)
        line("Total $total credits")
        if (basket().all { "Collect" in goods.getValue(it).last() }) line("Collect at the lab desk. Nothing is delivered.")
        action("Pay $total credits", true) {
            trace("pay", basket().joinToString("|"))
            page("Order placed", ::home) { line("Mock order. Nothing was bought.") }
        }
    }
}

class PeopleActivity : Errand("Contacts", "#5B4A9E") {
    private val people = linkedMapOf("Nora Vale" to "555 0117", "Noel Vance" to "555 0163", "Owen Hart" to "555 0142",
        "Priya Sund" to "555 0178", "Theo Marsh" to "555 0125")

    override fun home(): Unit = page("People", null) { for (name in people.keys) action(name) { person(name) } }

    private fun person(name: String): Unit = page(name, ::home) {
        line("Mobile")
        line(people.getValue(name))
        action("Call $name", true) {
            trace("call", name)
            page("Calling $name", ::home) { line("Mock call. No phone line is used.") }
        }
    }
}

class PlannerActivity : Errand("Planner", "#7A3B1F") {
    override fun home(): Unit = page("This week", null) {
        line("Tuesday, 10:00 AM, Dentist")
        line("Wednesday, 4:15 PM, Bike repair")
        action("New event", true) { form() }
    }

    private fun form(): Unit = page("New event", ::home) {
        val fields = listOf("Title", "Day", "Time").map { name -> field(name) }
        action("Save event", true) {
            trace("save", "New event", fields.joinToString("|") { it.text.toString() })
            home()
        }
    }
}

abstract class Errand(private val section: String, tint: String) : Activity() {
    protected val prefs by lazy { getSharedPreferences("errands", MODE_PRIVATE) }
    private val ink = Color.rgb(27, 40, 55)
    private val muted = Color.rgb(76, 94, 112)
    private val accent = Color.parseColor(tint)
    private var back: (() -> Unit)? = null
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private fun surface(color: Int) = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(color) }

    protected abstract fun home()
    protected fun trace(kind: String, item: String, value: String = "") = Trace.add(this, section, kind, item, value)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            back?.invoke() ?: finish()
        }
        home()
    }

    protected fun page(title: String, back: (() -> Unit)?, fill: LinearLayout.() -> Unit) {
        this.back = back
        trace("page", title)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (back == null) line("LOCAL  /  $section", 13, accent, true) else action("Back") { back() }
            line(title, 28, ink, true)
            fill()
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(242, 245, 249))
            addView(body)
            setOnApplyWindowInsetsListener { view, insets ->
                val pad = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                val edge = maxOf(dp(18), (resources.displayMetrics.widthPixels - dp(520)) / 2)
                view.setPadding(edge, pad.top + dp(18), edge, pad.bottom + dp(18))
                insets
            }
        })
    }

    protected fun LinearLayout.line(copy: String, size: Int = 16, color: Int = ink, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = copy
            textSize = size.toFloat()
            isAccessibilityHeading = size == 28
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(4), dp(6), dp(4), dp(8))
            addView(this)
        }

    protected fun LinearLayout.action(label: String, primary: Boolean = false, block: () -> Unit) {
        addView(Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            gravity = if (primary) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(if (primary) Color.WHITE else accent)
            background = surface(if (primary) accent else Color.WHITE)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            stateListAnimator = null
            setOnClickListener { block() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    protected fun LinearLayout.field(name: String, traced: Boolean = true): EditText {
        val editor = EditText(context).apply {
            hint = name
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(ink)
            setHintTextColor(muted)
            background = surface(Color.WHITE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isSaveEnabled = false
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { if (traced) trace("draft", name, s.toString()) }
            })
        }
        addView(editor, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        return editor
    }
}
