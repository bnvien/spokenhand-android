package dev.airhand.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ScrollView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** "Say what went wrong" for a flagged request: a short note, spoken (on-device when possible) or typed. */
class FlagNoteActivity : Activity() {
    companion object {
        private const val ID = "recording"
        private const val SPEAK = 1
        fun open(context: Context, id: String) = context.startActivity(Intent(context, FlagNoteActivity::class.java)
            .putExtra(ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private lateinit var field: EditText

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val id = intent.getStringExtra(ID) ?: return finish()
        val pad = (16 * resources.displayMetrics.density).toInt()
        // Floating keyboards may not report any bottom inset. Keep Save
        // above the editor, away from the bottom of the display.
        val wide = resources.configuration.screenWidthDp >= 760
        window.setGravity(if (wide) Gravity.TOP or Gravity.START else Gravity.TOP)
        window.attributes = window.attributes.apply { y = pad * if (wide) 2 else 5 }
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        var saving = false
        fun save() {
            if (isFinishing || saving) return
            saving = true
            val draft = field.text.toString()
            (application as PhoneApp).recorder.flag(id, draft.trim()) { saved ->
                runOnUiThread {
                    saving = false
                    if (!isDestroyed && !isFinishing) {
                        if (!saved) field.error = "Could not save the note. Try again."
                        else if (field.text.toString() == draft) finish()
                    }
                }
            }
        }
        field = EditText(this).apply {
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_DONE) false else { save(); true }
            }
            hint = "What went wrong?"
            filters = arrayOf(android.text.InputFilter.LengthFilter(600))
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        field.setText(state?.getString("draft").orEmpty())
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@FlagNoteActivity).apply { text = "Say what went wrong"
                textSize = Screen.HEADING.toFloat()
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                isAccessibilityHeading = true
            })
            addView(Button(this@FlagNoteActivity).apply {
                text = "Save note"
                setOnClickListener { save() }
            }, -1, -2)
            addView(field, -1, -2)
            addView(TextView(this@FlagNoteActivity).apply {
                text = "If you tap Speak, Android may send your audio off this phone even though $APP_NAME requests offline recognition."
                textSize = 14f
            })
            addView(Button(this@FlagNoteActivity).apply {
                text = "Speak"
                setOnClickListener {
                    android.app.AlertDialog.Builder(this@FlagNoteActivity)
                        .setMessage("Android may send your audio off this phone even with the offline preference. Use speech recognition?")
                        .setNegativeButton("Type instead", null)
                        .setPositiveButton("Use speech") { _, _ -> speak() }.show()
                }
            })
            addView(Button(this@FlagNoteActivity).apply { text = "Skip"; setOnClickListener { finish() } })
        }
        setContentView(ScrollView(this).apply { addView(form) })
        if (wide) window.setLayout((resources.displayMetrics.widthPixels * 0.43f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("draft", field.text.toString())
    }

    private fun speak() {
        val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say what went wrong")
        // With English it stays the phone's own choice, as before.
        if (!Languages.now.isEnglish) ask.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Languages.now.speech)
        runCatching { startActivityForResult(ask, SPEAK) }
    }

    @Deprecated("Activity result")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != SPEAK || result != RESULT_OK) return
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            if (field.text.isNotBlank()) field.append(" ")
            field.append(it)
        }
    }
}
