package dev.airhand.phone

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import java.io.ByteArrayOutputStream

/** Lab only: fills the pages with lists with invented things and reads what stands on them, through [CallLab]. */
internal object ListLab {
    private const val HOUR = 3_600_000L
    private val asked = listOf("Which desk lamp is best for a small room?", "Remember the washer needs a new filter", "How do I repot a fern?", "Call the dentist on Monday",
        "Is the lighthouse museum open?", "Compare the two kettles for me", "What is 15% of 80?", "Good night")
    private val long = listOf("I take my coffee without sugar", "My dentist is Dr. Hart", "The washer filter is type B", "Nora likes tulips")
    private val short = listOf("The blue lamp costs $31.25", "Parked on level 3, row F")

    fun run(phone: PhoneApp, what: String, words: String) {
        when (what) {
            "list-open" -> phone.startActivity(Intent(phone, when (words) { "talks" -> ConversationsActivity::class.java; "things" -> AttachmentsActivity::class.java; "skills" -> SkillsActivity::class.java; "instructions" -> InstructionsActivity::class.java; else -> MemoryActivity::class.java })
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            // As the chat opens the newest call from its bubble: that conversation's page alone.
            "list-one" -> later { phone.startActivity(Intent(phone, ConversationsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(ConversationsActivity.ROW, phone.conversations.list()!!.first().id)) }
            // So many saved conversations and no other, five hours apart.
            "list-talks" -> later { talks(phone, words.toInt()) }
            // The conversation that goes on now, saved as every other is.
            "list-now" -> later { phone.thread.transcript.owner("Water the fern in the hall"); phone.conversations.now(phone.thread.transcript.snapshot()) }
            // "long short", and "photo" for one with a picture.
            "list-facts" -> later { facts(phone, words) }
            "list-memory" -> phone.rememberFacts = words != "off"
            // Select all, wherever the list has pushed it.
            "list-all" -> LabPage.front?.findViewById<View>(R.id.kept_all)?.performClick()
            // The skills as their files say, as if nothing was ever chosen.
            "list-skills-reset" -> { phone.getSharedPreferences("options", 0).edit().remove("skills_sent").commit(); phone.loadSkills(); CallLab.log("list ready") }
            "list-skills" -> CallLab.log("list skills " + EngineJson.write(skills()))
            "list-instructions" -> CallLab.log("list instructions " + EngineJson.write(instructions()))
            "list-state" -> later { state(phone) }
            // The front window's words and where they are, for a tap by hand.
            "list-sheet" -> {
                val out = mutableListOf<Map<String, Any?>>()
                WindowInspector.getGlobalWindowViews().lastOrNull { it.hasWindowFocus() }?.let { walk(it) { v ->
                    if (v is TextView && v.isShown && !v.text.isNullOrEmpty()) out += mapOf("text" to v.text.toString(), "x" to at(v)[0], "y" to at(v)[1])
                } }
                // Android cuts a line of its log at 4 KB. A long page comes in two.
                val whole = EngineJson.write(mapOf("words" to out, "sign" to Still.sign()))
                if (whole.length > 3_000) CallLab.log("list part " + whole.take(3_000))
                CallLab.log("list sheet " + if (whole.length > 3_000) whole.drop(3_000) else whole)
            }
            // What a screen reader is told of the first rows.
            "list-told" -> {
                val out = mutableListOf<Map<String, Any?>>()
                LabPage.front?.window?.decorView?.let { walk(it) { v ->
                    if (v.isShown && v.id in listOf(R.id.kept_mark, R.id.kept_open, R.id.kept_photo, R.id.kept_short, R.id.kept_long, R.id.setup_power)) v.createAccessibilityNodeInfo().let { n ->
                        out += mapOf("id" to phone.resources.getResourceEntryName(v.id), "kind" to n.className?.toString()?.substringAfterLast('.'), "says" to n.contentDescription?.toString(), "words" to n.text?.toString(),
                            "does" to n.actionList.firstOrNull { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK }?.label?.toString(),
                            "on" to (@Suppress("DEPRECATION") n.isChecked || n.isSelected), "high" to (v.height / phone.resources.displayMetrics.density).toInt(), "wide" to (v.width / phone.resources.displayMetrics.density).toInt())
                    }
                } }
                CallLab.log("list told " + EngineJson.write(mapOf("rows" to out.take(9))))
            }
        }
    }

    private fun later(work: () -> Unit) { kotlin.concurrent.thread { runCatching(work).onFailure { CallLab.log("list failed ${it.javaClass.simpleName}") }; CallLab.log("list ready") } }
    private fun at(v: View) = IntArray(2).also(v::getLocationOnScreen).let { listOf(it[0] + v.width / 2, it[1] + v.height / 2) }
    private fun walk(v: View, see: (View) -> Unit) { see(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), see) }

    /** What stands on the page with the skills and where, and what the planner's conversations have. */
    private fun skills(): Map<String, Any?> {
        val page = LabPage.front as? SkillsActivity
        val titles = mutableListOf<Any?>(); val sums = mutableListOf<Any?>(); val rows = mutableListOf<Map<String, Any?>>(); val apps = mutableListOf<Any?>()
        var text: Any? = null
        fun box(v: View) = IntArray(2).also(v::getLocationOnScreen).let { listOf(it[0], it[1], it[0] + v.width, it[1] + v.height) }
        fun told(one: View) = one.createAccessibilityNodeInfo().let { n -> listOf(n.className?.toString()?.substringAfterLast('.'), n.contentDescription?.toString(), n.stateDescription?.toString(),
            n.actionList.firstOrNull { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK }?.label?.toString()) }
        page?.window?.decorView?.let { walk(it) { v -> if (v.isShown) when (v.id) {
            R.id.skill_group -> titles += (v as TextView).text.toString()
            R.id.skill_sum -> sums += (v as TextView).text.toString()
            R.id.skill_text -> text = (v as TextView).text.toString()
            R.id.skill_open -> rows += mapOf("group" to titles.size, "open" to box(v), "name" to IntArray(2).also(((v as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0)::getLocationOnScreen)[0], "told" to told(v))
            R.id.app_map -> apps += mapOf("told" to told(v), "open" to box(v))
        } } }
        val scroll = page?.findViewById<View>(R.id.skills_page)
        return mapOf("page" to page?.title?.toString(), "titles" to titles, "sums" to sums, "rows" to rows, "text" to text, "apps" to apps, "scroll" to scroll?.scrollY, "window" to scroll?.let(::box),
            "next" to Skills.now().ahead.map { it.title }, "line" to FasterPlanner.holds?.ahead?.map { it.title })
    }

    /** What stands on the page with the instructions. */
    private fun instructions(): Map<String, Any?> {
        val page = LabPage.front as? InstructionsActivity
        val titles = mutableListOf<Any?>(); val sums = mutableListOf<Any?>(); val rows = mutableListOf<List<Any?>>()
        var text: Any? = null
        page?.window?.decorView?.let { walk(it) { v -> if (v.isShown) when (v.id) {
            R.id.skill_group -> titles += (v as TextView).text.toString()
            R.id.skill_sum -> sums += (v as TextView).text.toString()
            R.id.skill_text -> text = (v as TextView).text.toString()
            R.id.instruction_row -> rows += listOf(titles.size, v.contentDescription.toString(), at(v)[0], at(v)[1], v.height, at(v)[0] + v.width / 2)
        } } }
        val scroll = page?.findViewById<View>(R.id.instructions_page)
        return mapOf("page" to page?.title?.toString(), "titles" to titles, "sums" to sums, "rows" to rows, "text" to text, "scroll" to scroll?.scrollY, "end" to scroll?.let { IntArray(2).also(it::getLocationOnScreen)[1] + it.height })
    }

    private fun state(phone: PhoneApp) {
        val facts = runCatching { phone.personalMemory.list() }.getOrNull()
        CallLab.log("list state talks=${phone.conversations.list()?.size} short=${facts?.count { it.short }} long=${facts?.count { !it.short }} " +
            "photos=${java.io.File(phone.noBackupFilesDir, "personal-memory.bin-photos").list().orEmpty().size} live=${phone.thread.transcript.size()} key=${phone.thread.transcript.key.take(8)}")
    }

    private fun talks(phone: PhoneApp, count: Int) {
        check(phone.conversations.deleteAll())
        val now = System.currentTimeMillis()
        for (n in count - 1 downTo 0) {
            val at = now - n * 5 * HOUR - 60_000
            var clock = 0L
            SessionTranscript({ at }, { clock }).run {
                owner(if (count > asked.size) "Note ${n + 1} about the garden path and what grows beside it" else asked[n])
                clock += 4_000
                airhand("Here the whole conversation stands, as it does today.")
                phone.conversations.save(snapshot())
            }
        }
    }

    private fun facts(phone: PhoneApp, words: String) {
        val book = phone.personalMemory
        phone.rememberFacts = true
        book.remove(runCatching { book.list() }.getOrDefault(emptyList()))
        val now = System.currentTimeMillis()
        fun put(list: List<String>, kind: Boolean) = list.forEachIndexed { i, said -> book.remember(PersonalFact("fact", said, short = kind, at = now - (list.size - 1 - i) * 26 * HOUR)) }
        if ("long" in words) put(long, false)
        if ("short" in words) put(short, true)
        if ("photo" in words) book.remember(PersonalFact("fact", "The spare key hangs behind the blue door"), picture = picture())
    }

    private fun picture(): ByteArray {
        val door = android.graphics.Bitmap.createBitmap(640, 480, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(door).apply {
            drawColor(android.graphics.Color.rgb(214, 206, 190))
            drawRect(210f, 50f, 430f, 480f, android.graphics.Paint().apply { color = android.graphics.Color.rgb(52, 98, 158) })
            drawCircle(400f, 280f, 12f, android.graphics.Paint().apply { color = android.graphics.Color.rgb(240, 200, 60) })
        }
        return ByteArrayOutputStream().also { door.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }
}
