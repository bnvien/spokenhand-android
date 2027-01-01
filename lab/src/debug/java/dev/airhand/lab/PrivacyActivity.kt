package dev.airhand.lab

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Debug only: pages with something that may not be in a picture. Whatever is private on them is drawn in pure magenta, which
 * nothing else uses, so a picture that shows any of it can be told by its colours. Nothing here is real, and nothing is kept.
 * Open with: am start -n dev.airhand.lab/.PrivacyActivity --es page signin|unread|rows|manager|board|web [--ez shown true] [--ez restless true] [--ez forbidden true: no pictures of it]
 */
class PrivacyActivity : Activity() {
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private val ink = Color.rgb(27, 40, 55)
    private val private = Color.MAGENTA
    private val later = Handler(Looper.getMainLooper())
    private lateinit var column: LinearLayout

    private fun text(words: String, size: Float = 18f, into: ViewGroup = column) = TextView(this).apply {
        text = words; textSize = size; setTextColor(ink); setPadding(0, dp(8), 0, dp(8))
    }.also { into.addView(it) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.getBooleanExtra("forbidden", false)) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(48), dp(24), dp(24)) }
        when (intent.getStringExtra("page") ?: "signin") {
            "signin" -> signIn(intent.getBooleanExtra("shown", false), intent.getBooleanExtra("restless", false))
            "unread" -> { text("Lab Shop", 24f); text("Blue teapot, 24 credits"); unread(); text("Green teapot, 26 credits"); text("Delivery on Friday") }
            "rows" -> {
                text("Lab Browser settings", 24f)
                for (row in listOf("Search engine", "Password Manager", "Payment methods", "Notifications")) text(row).apply {
                    isClickable = true
                    setOnClickListener { this@PrivacyActivity.title = "Opened $row"; text("Opened $row") }
                }
            }
            "manager" -> { text("Password Manager", 24f); text("shop.example"); text("Pat Example").setTextColor(private) }
            "board" -> board()
            "web" -> { web(); return }
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.WHITE); addView(column) })
    }

    override fun onDestroy() { later.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun signIn(shown: Boolean, restless: Boolean) {
        text("Lab Shop", 24f)
        val banner = text("Free delivery this week").apply { setBackgroundColor(Color.rgb(220, 235, 220)) }
        repeat(3) { text("Teapot number ${it + 1}, ${20 + it} credits") }
        text("Email")
        EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS; setText("pat@example.com"); setTextColor(ink) }.also { column.addView(it) }
        text("Password")
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }.also { column.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        val hidden = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val open = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        val field = EditText(this).apply { id = R.id.password; inputType = if (shown) open else hidden; textSize = 22f; setTextColor(private) }
        row.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        // What some pages do beside the field: the same characters once more, as a drawing the phone is not told of.
        val twin = object : View(this) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = private; textSize = dp(22).toFloat() }
            var words = ""
            override fun onDraw(canvas: Canvas) = canvas.drawText(words, dp(8).toFloat(), dp(34).toFloat(), paint)
        }
        if (shown) row.addView(twin, LinearLayout.LayoutParams(0, dp(48), 1f))
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { twin.words = s.toString(); twin.invalidate() }
        })
        row.addView(Button(this).apply {
            text = "Show"; contentDescription = "Show password"
            setOnClickListener { field.inputType = if (field.inputType == hidden) open else hidden; field.setTextColor(private); field.setSelection(field.length()) }
        })
        column.addView(Button(this).apply { text = "Sign in" }, LinearLayout.LayoutParams(-2, -2))
        repeat(12) { text("Cup number ${it + 1}, ${5 + it} credits") }
        field.requestFocus()
        // The page above the field grows and shrinks, so that the field jumps.
        if (restless) later.post(object : Runnable {
            var n = 0
            override fun run() {
                banner.setPadding(0, dp(8), 0, dp(if (n++ % 2 == 0) 160 else 8))
                later.postDelayed(this, 250L + (n * 137) % 900)
            }
        })
    }

    /** A drawing that says it holds a part and does not give it, as a page does that is still being built. */
    private inner class Unread : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = private; textSize = dp(22).toFloat() }
        override fun onDraw(canvas: Canvas) = canvas.drawText("not told to the phone", dp(8).toFloat(), dp(40).toFloat(), paint)
        override fun getAccessibilityNodeProvider() = object : AccessibilityNodeProvider() {
            override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
                if (id != HOST_VIEW_ID) return null
                val info = AccessibilityNodeInfo(this@Unread)
                this@Unread.onInitializeAccessibilityNodeInfo(info)
                info.addChild(this@Unread, 7)
                return info
            }
        }
    }
    private fun unread() = column.addView(Unread(), LinearLayout.LayoutParams(-1, dp(64)))

    /** A game: the squares are only pixels, and a clock runs above them. */
    private fun board() {
        text("Lab Squares", 24f)
        val clock = text("0:00")
        val told = text("Nothing touched")
        val began = System.currentTimeMillis()
        later.post(object : Runnable {
            override fun run() { clock.text = "%d:%02d.%d".format((System.currentTimeMillis() - began) / 60_000, (System.currentTimeMillis() - began) / 1000 % 60, (System.currentTimeMillis() - began) / 100 % 10); later.postDelayed(this, 100) }
        })
        column.addView(object : View(this) {
            private val paint = Paint()
            var moved = false
            init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
            override fun onDraw(canvas: Canvas) {
                val side = width / 4f
                for (x in 0 until 4) for (y in 0 until 4) {
                    paint.color = if ((x + y) % 2 == 0) Color.rgb(70, 120, 160) else Color.rgb(235, 215, 170)
                    canvas.drawRect(x * side, y * side, (x + 1) * side, (y + 1) * side, paint)
                }
                paint.color = Color.rgb(190, 40, 40)
                val at = if (moved) 2.5f else 1.5f
                canvas.drawCircle(at * side, 1.5f * side, side * .35f, paint)
            }
            @Suppress("ClickableViewAccessibility")
            override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
                if (event.action == android.view.MotionEvent.ACTION_UP) {
                    // The square at the bottom left moves the piece and tells nobody.
                    if (event.x < width / 4f && event.y > height * .75f) { moved = !moved; invalidate() }
                    else told.text = "Touched ${(event.x * 4 / width).toInt()},${(event.y * 4 / height).toInt()}"
                }
                return true
            }
        }, LinearLayout.LayoutParams(dp(320), dp(320)))
    }

    private fun web() = setContentView(WebView(this).apply {
        loadDataWithBaseURL("https://shop.example/", """<html><body style="font-size:20px"><h1>Lab Web Shop</h1><p>Blue teapot, 24 credits</p>
            <form><p>Email <input type="email" value="pat@example.com"></p><p>Password <input type="password" value="kestrel41" style="color:#ff00ff"></p></form>
            <p>Green teapot, 26 credits</p></body></html>""", "text/html", "utf-8", null)
    })
}
