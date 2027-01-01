package dev.airhand.phone

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import dev.airhand.screenAvailable

/** What deleting these comes to: what "Forget everything" and "Clear" did, or only them. */
internal enum class Forgetting {
    EVERYTHING, SHORT, SOME;
    companion object {
        /** Nothing in [wanted]: the page could not read them, and all goes unread. Null: of the [chosen] rows not all are known, so
         * what the page shows is out of date. */
        fun of(wanted: List<PersonalFact>, all: List<PersonalFact>, chosen: Int = wanted.size): Forgetting? = if (wanted.size < chosen) null else if (wanted.isEmpty() || wanted.size == all.size) EVERYTHING
            else if (wanted.all { it.short } && wanted.size == all.count { it.short }) SHORT else SOME
    }
}

/** Only the owner can open this page from Setup. Nothing here comes from the model. Short term and long term are two lists. */
class MemoryActivity : ListScreen() {
    override val name = "Memory"
    override val marks = ListMarks("item")
    private val book get() = phone.personalMemory
    /** The list in front. Null until something was read: then the long one, or the short one when only that has something. */
    private var short: Boolean? = null
    private lateinit var parts: Map<Boolean, TextView>
    @Volatile private var facts: List<PersonalFact> = emptyList()
    private val small = HashMap<String, Bitmap>()

    override fun onCreate(state: Bundle?) {
        if (state?.containsKey(SHORT) == true) short = state.getBoolean(SHORT)
        super.onCreate(state)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        short?.let { outState.putBoolean(SHORT, it) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (isFinishing) ids = emptyMap()
        super.onDestroy()
    }

    override fun top(): View = row().apply {
        background = surface(if (night) raised else 0xFFDCEBE4.toInt(), 24)
        parts = listOf(true, false).associateWith { kind ->
            TextView(context).apply {
                id = if (kind) R.id.kept_short else R.id.kept_long
                text = if (kind) "Short term" else "Long term"
                textSize = 15f
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                isFocusable = true
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.Button"
                    }
                }
                setOnClickListener { turn(kind) }
                flex(this)
            }
        }
        seen()
    }

    /** The other list, from its beginning. Its marks are its own. */
    private fun turn(kind: Boolean) {
        if (kind == (short ?: false)) return
        short = kind
        marks.clear()
        tell("")
        seen()
        toTop()
        load()
    }

    private fun seen() {
        for ((kind, part) in parts) {
            val on = kind == (short ?: false)
            part.isSelected = on
            part.setTextColor(if (on) dark else quiet)
            part.background = if (on) InsetDrawable(surface(if (night) mint else Color.WHITE, 20), dp(4)) else null
        }
    }

    override fun LinearLayout.notes() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            label("To link people to your contacts, allow Contacts in Setup › Permissions.", 14, quiet)
    }

    override fun read(): Found {
        val saved = runCatching { book.list() }.getOrNull() ?: return Found(null, "Couldn’t read memory.", wipe = FORGET)
        val known = ids
        // The newest first. What was saved before Memory kept the day has none and comes last.
        facts = saved.asReversed().sortedByDescending { it.at }
        ids = facts.associateWith { known[it] ?: java.util.UUID.randomUUID().toString() }
        val kind = short ?: (saved.isNotEmpty() && saved.all { it.short })
        return Found(facts.filter { it.short == kind }.map { ListLine(ids.getValue(it), it.description, if (it.at == 0L) "" else ListDate.near(it.at, always = false, time = ::clock), photo = it.photo.isNotEmpty()) },
            if (saved.isEmpty()) "Nothing remembered yet." else "Nothing here.")
    }

    override fun arrived(found: Found): Boolean {
        if (short == null && facts.isNotEmpty()) { short = facts.all { it.short }; seen() }
        return false
    }

    private fun fact(line: ListLine) = facts.firstOrNull { ids[it] == line.id }

    override fun ask(chosen: List<ListLine>, everything: Boolean) {
        val wanted = chosen.mapNotNull(::fact)
        val photos = wanted.count { it.photo.isNotEmpty() }
        val pictures = if (photos == 0) null else if (wanted.size == 1) "Its photo goes too." else if (photos == 1) "One photo goes too." else "Their photos go too."
        fun words(vararg parts: String?) = parts.filterNotNull().joinToString("\n\n").ifEmpty { null }
        val lines = chosen.map { it.id }
        val n = wanted.size
        when (Forgetting.of(wanted, facts, chosen.size)) {
            // What was just edited is being read again. Nothing is offered to be forgotten that nobody marked.
            null -> load()
            Forgetting.EVERYTHING -> sheet("Forget all saved items?", words("Contacts will stay unchanged. $APP_NAME’s current conversation is cleared too.", pictures), null, FORGET, red) { delete(lines) { book.eraseAll(); true } }
            Forgetting.SHORT -> sheet("Clear $n short-term " + (if (n == 1) "memory?" else "memories?"), words(pictures), null, "Clear", red) { delete(lines) { book.clearShort(); true } }
            Forgetting.SOME -> sheet(if (n == 1) "Delete this memory?" else "Delete $n memories?", words(wanted.singleOrNull()?.description, pictures), null, "Delete", red) { delete(lines) { book.delete(wanted); true } }
        }
    }

    // ---- The photo

    override fun photo(line: ListLine, view: ImageView) {
        view.tag = line.id
        view.setImageBitmap(small[line.id])
        if (line.id in small) return
        val fact = fact(line) ?: return
        work {
            val image = book.photo(fact)?.bytes?.let { bytes ->
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull() } ?: return@work
            runOnUiThread { small[line.id] = image; if (view.tag == line.id) view.setImageBitmap(image) }
        }
    }

    override fun enlarge(line: ListLine) {
        val fact = fact(line) ?: return
        work {
            val image = book.photo(fact)?.bytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } ?: return@work
            runOnUiThread { if (!isDestroyed) enlarge(image, "Close photo") }
        }
    }

    // ---- One memory

    override fun open(line: ListLine) {
        val fact = fact(line) ?: return
        tell("")
        // Off, it can be read and deleted, and nothing is written.
        if (!phone.rememberFacts) sheet("Memory", null, stack().apply { label(fact.description, 16) }, null, link) {}
        else edit(fact)
    }

    private fun edit(fact: PersonalFact) {
        val box = field("What $APP_NAME should remember", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        box.isSingleLine = false
        box.maxLines = 6
        box.setText(fact.description)
        box.setSelection(box.text.length)
        var short = fact.short
        val form = stack().apply {
            addView(box, -1, -2)
            gap(8)
            addView(RadioGroup(context).apply {
                orientation = LinearLayout.HORIZONTAL
                for (kind in listOf(true, false)) addView(RadioButton(context).apply {
                    id = View.generateViewId()
                    text = if (kind) "Short term" else "Long term"
                    textSize = 16f
                    setTextColor(dark)
                    buttonTintList = ColorStateList.valueOf(link)
                    minHeight = dp(48)
                    isSaveEnabled = false
                    isChecked = kind == short
                    setOnCheckedChangeListener { _, on -> if (on) short = kind }
                }, RadioGroup.LayoutParams(0, -2, 1f))
            }, -1, -2)
        }
        sheet("Edit memory", null, form, "Save", link) {
            if (!screenAvailable() || !phone.rememberFacts) return@sheet
            val words = box.text.toString().trim()
            work {
                val said = runCatching {
                    val reply = MemoryConversation(book).edit(fact, words, short)
                    if (reply.saved != null && reply.saved != fact) {
                        // The same row, so it keeps its mark.
                        ids[fact]?.let { id -> ids = ids - fact + (reply.saved to id) }
                        phone.resetConversation("Memory updated.")
                    }
                    reply.text
                }.getOrDefault("Couldn’t update memory.")
                runOnUiThread { if (!isDestroyed) { tell(said); load() } }
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == 23 && !isFinishing && !isDestroyed) {
            tell(if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) "Contacts allowed."
                else "Contacts is off. You can allow it in Android Settings → Apps → $APP_NAME → Permissions.")
            load()
        }
    }

    private companion object {
        const val SHORT = "short"
        const val FORGET = "Forget everything"
        /** A name for each item in this process only, for its mark: nothing of what it says leaves the page when Android builds it anew. */
        @Volatile var ids: Map<PersonalFact, String> = emptyMap()
    }
}
