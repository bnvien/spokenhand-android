package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Unknown values stay hidden while the readable parts remain available. */
class FieldContentsTest {
    private val whole = listOf(0, 0, 1000, 1000)
    private fun node(role: String, text: String = "", hint: String = "", id: String = "", desc: String = "", box: List<Int> = listOf(60, 310, 920, 365), kids: List<RawNode> = emptyList(),
                     click: Boolean = false, editable: Boolean = role == "EditText", scroll: Boolean = false, showing: Boolean = false, key: Any? = null, heading: Boolean = false, visible: Boolean = true) =
        RawNode(role, id, text, desc, hint, box, editable = editable, clickable = click, scrollable = scroll, children = kids, showingHint = showing, key = key, heading = heading, visible = visible)
    private fun field(text: String = "", hint: String = "", id: String = "", desc: String = "", box: List<Int> = listOf(60, 310, 920, 365), key: Any? = null, kids: List<RawNode> = emptyList()) =
        node("EditText", text, hint, id, desc, box, key = key, kids = kids)
    private fun label(text: String, top: Int = 265, left: Int = 60, right: Int = 920, click: Boolean = false, id: String = "") = node("TextView", text, box = listOf(left, top, right, top + 35), click = click, id = id)
    private fun window(vararg kids: RawNode, kind: String = "app", app: String = "a", focused: Boolean = true, box: List<Int> = whole, title: String = "", id: Int = 1) =
        RawWindow(kind, app, title, node("FrameLayout", box = box, kids = kids.toList()), focused, box, id = id)
    private fun look(vararg windows: RawWindow, run: FieldContents = FieldContents()) = ScreenReader.summarize(windows.toList(), 1000, 1000, { "App" }, fields = run)

    private fun open(name: String, vararg windows: RawWindow, run: FieldContents = FieldContents()): ScreenView {
        val (summary, reason) = look(*windows, run = run)
        assertNull(name, reason)
        return checkNotNull(summary).view
    }

    @Test fun ordinaryUseStaysOpen() {
        for ((hint, value) in listOf("Message" to "Lunch at noon", "Reply" to "See you there", "Note" to "Buy milk", "Edit note" to "Hat and water bottle", "Search" to "bike trail", "Search settings" to "password", "Subject" to "Report 7",
            "Address" to "45 Pine Street", "Email" to "a@example.org", "Hour" to "07", "Minutes" to "45", "Quantity" to "3", "Amount" to "72.41", "To" to "Ari", "To" to "202-555-0150", "Phone" to "555-0142", "ZIP code" to "94110", "Task title" to "Call Pat", "First name" to "Sam"))
            assertEquals(value, open(hint, window(field(value, hint))).items.single().text)
        for ((id, value) in listOf("url_bar" to "example.com/login", "search_src_text" to "pins", "compose_message_text" to "Blue ticket", "material_hour_text_input" to "10", "numberpicker_input" to "30", "recipient" to "Ari", "qty" to "2"))
            open(id, window(field(value, id = id)))
        open("label", window(label("Phone (Mobile)"), field("+1")))
        // A chat, a web page or a search may speak of codes.
        for (hint in listOf("Message", "Text message", "Reply", "Search or type web address")) open(hint, window(label("Enter the code 4826", 200), label("Verification code", 265), field("On my way", hint)))
        open("dial pad", window(field("202-5", id = "digits"), node("LinearLayout", id = "dialpad", box = listOf(0, 500, 1000, 900))))
        open("stepper", window(node("LinearLayout", box = listOf(0, 290, 600, 370), kids = listOf(node("Button", desc = "Decrease", click = true, box = listOf(0, 300, 100, 360)),
            field("3", box = listOf(120, 300, 200, 360)), node("Button", desc = "Increase", click = true, box = listOf(220, 300, 320, 360))))))
        open("shop form", window(label("Promo code", 420), field("12 Oak Lane", "Address")))
    }

    @Test fun followUpCanOnlyRewriteTheExactDraftThisSessionStarted() {
        val session = SessionMemory()
        fun draft(text: String = "", key: Int = 1, app: String = "a", id: Int = 1) =
            window(field(text, "Message", key = key), app = app, id = id)
        fun write(before: RawWindow, text: String) =
            session.actions.newFields().typed(before, before.root!!.children.single(), text)
        fun canRewrite(page: RawWindow): Boolean {
            val view = open("follow-up", page, run = session.actions.newFields())
            return view.items.single { it.editable }.airhandText
        }
        for (other in listOf(draft("Draft", key = 2), draft("Draft", app = "b"), draft("Draft", id = 2),
                draft("Draft "), draft("draft"))) {
            write(draft(), "Draft")
            assertTrue(canRewrite(draft("Draft")))
            assertFalse(canRewrite(other))
        }
        write(draft("Owner"), "Owner and more")
        assertFalse(canRewrite(draft("Owner and more")))
        write(draft("Message"), "First")
        assertTrue(canRewrite(draft("First")))
        write(draft("First"), "Second")
        assertTrue(canRewrite(draft("Second")))
        session.end()
        assertFalse(canRewrite(draft("Second")))
    }

    @Test fun rewriteOnlyOurOwnTextAndNeverAnAppendedPrefix() {
        fun draft(text: String, key: Int = 1) = window(field(text, "Message", key = key))
        val run = FieldContents()
        fun edit(old: String, value: String) = draft(old).let { run.typed(it, it.root!!.children.single(), value) }
        fun own(text: String, key: Int = 1) = open("draft", draft(text, key), run = run).items.single().airhandText
        edit("", "My draft")
        assertTrue(own("My draft"))
        edit("My draft", "My correction")
        assertTrue(own("My correction"))
        assertFalse(own("My correction", 2))
        edit("", "My draft")
        assertFalse(own("A user edit"))
        edit("A user edit", "A user edit and more")
        assertFalse(own("A user edit and more"))
        edit("A user edit and more", "A user edit and more again")
        assertFalse(own("A user edit and more again"))
    }

    @Test fun recordedScreensStayOpen() {
        var fields = 0
        for (file in File("src/test/resources/screens").listFiles()!!.filter { it.name.endsWith(".windows.json") }) {
            val (windows, width, height) = ScreenJson.readWindows(file.readText())
            val (summary, reason) = ScreenReader.summarize(windows, width, height, { "App" })
            assertTrue(file.name, reason == null || reason == Private.BLOCKED)
            fields += summary?.view?.items.orEmpty().count { it.editable }
        }
        assertTrue(fields > 10)
    }
    // The rule for a rebuilt field.
    private fun notesPage(body: String, key: Any?, kids: List<RawNode> = emptyList()) =
        window(label("Team", 20), node("EditText", body, "Edit note", key = key, kids = kids), app = "dev.airhand.lab")
    private fun typedIn(run: FieldContents = FieldContents()) = run.also { r ->
        notesPage("Morning session", "old").let { w -> r.typed(w, w.root!!.children[1], "4826") } }

    @Test fun probeMovedValueNeverGrantsRewriting() {
        val run = typedIn()
        val w = notesPage("4826", "new")
        assertTrue(open("rebuilt", w, run = run).items.none { it.airhandText })
        assertFalse(run.mayRewrite(w, w.root!!.children[1]))
    }
}
