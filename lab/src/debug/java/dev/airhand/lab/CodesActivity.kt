package dev.airhand.lab

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Debug only. Synthetic pages that ask for a code or a password, drawn natively so they render on the emulator.
 * Open with: am start -n dev.airhand.lab/.CodesActivity --es page six|rows|twofa|pin|revealed|signin
 * Nothing here is real: no account, no network, and digits typed in stay on the page.
 */
class CodesActivity : Activity() {
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private val ink = Color.rgb(27, 40, 55)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = intent.getStringExtra("page") ?: "six"
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }
        fun text(words: String, size: Float = 18f) = TextView(this).apply {
            text = words; textSize = size; setTextColor(ink); setPadding(0, dp(8), 0, dp(8))
        }.also { column.addView(it) }
        fun field(type: Int = InputType.TYPE_CLASS_TEXT, hint: String? = null, id: Int = View.NO_ID) = EditText(this).apply {
            inputType = type
            if (hint != null) this.hint = hint
            if (id != View.NO_ID) this.id = id
            textSize = 20f
        }.also { column.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        fun button(words: String) = Button(this).apply { text = words }.also { column.addView(it, LinearLayout.LayoutParams(-2, -2)) }
        fun boxes(row: LinearLayout, count: Int, all: MutableList<EditText>) {
            repeat(count) {
                val box = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    filters = arrayOf(InputFilter.LengthFilter(1))
                    gravity = Gravity.CENTER
                    textSize = 24f
                }
                all += box
                row.addView(box, LinearLayout.LayoutParams(dp(48), dp(64)).apply { marginEnd = dp(8) })
            }
        }
        /** Each box takes one digit and moves on, as real code pages do. */
        fun chain(all: List<EditText>) = all.forEachIndexed { i, box ->
            box.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { if (s?.length == 1) all.getOrNull(i + 1)?.requestFocus() }
            })
        }
        when (page) {
            "six" -> {
                text("Lab Bank", 24f)
                text("Enter the 6-digit code")
                val row = LinearLayout(this).also { column.addView(it) }
                val all = mutableListOf<EditText>()
                boxes(row, 6, all)
                chain(all)
                button("Continue")
            }
            "rows" -> {
                text("Lab Bank", 24f)
                text("Enter the code we sent you")
                val all = mutableListOf<EditText>()
                repeat(2) { boxes(LinearLayout(this).also { column.addView(it) }, 3, all) }
                chain(all)
                button("Continue")
            }
            "twofa" -> {
                text("Lab Account", 24f)
                text("2FA code")
                field(InputType.TYPE_CLASS_NUMBER)
                button("Verify")
            }
            "pin" -> {
                text("Lab Wallet", 24f)
                text("Unlock")
                field(InputType.TYPE_CLASS_NUMBER, id = R.id.editTextPin)
                button("OK")
            }
            "revealed" -> {
                text("Lab Account", 24f)
                text("Password")
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }.also { column.addView(it, LinearLayout.LayoutParams(-1, -2)) }
                val secret = EditText(this).apply {
                    id = R.id.password
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    textSize = 20f
                }
                row.addView(secret, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(ImageButton(this).apply {
                    setImageResource(android.R.drawable.ic_menu_view)
                    contentDescription = "Hide password"
                })
                button("Sign in")
            }
            else -> {
                text("Sign in to Lab Mail", 24f)
                text("Email")
                field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, id = R.id.email)
                text("Password")
                field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, id = R.id.password)
                button("Sign in")
            }
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.WHITE); addView(column) })
    }
}
