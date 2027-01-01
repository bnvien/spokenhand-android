package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The carried-over text: variations. */
class CarrySafe2Test {
    // Checks the picture code kept for later, behind the switch.
    @get:org.junit.Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private fun node(role: String, text: String = "", desc: String = "", hint: String = "", id: String = "", box: List<Int> = listOf(0, 100, 1000, 140),
                     children: List<RawNode> = emptyList(), clickable: Boolean = false, secret: Boolean = false, visible: Boolean = true,
                     enabled: Boolean = true, scrollable: Boolean = false, unread: Boolean = false) =
        RawNode(role, id, text, desc, hint, box, visible = visible, enabled = enabled, clickable = clickable, editable = role == "EditText",
            scrollable = scrollable, children = children, secret = secret, unread = unread)
    private val whole = listOf(0, 0, 1000, 1000)
    private fun window(kind: String, children: List<RawNode>, focused: Boolean = true, box: List<Int> = whole, desc: String = "") =
        RawWindow(kind, "a", "", node("FrameLayout", desc = desc, box = box, children = children), focused, box)
    /** As on the phone: a page for credentials is replaced as a whole. */
    private fun summary(vararg windows: RawWindow) = ScreenReader.summarize(windows.toList(), 1000, 1000, { "App" }).let { (summary, reason) ->
        summary ?: Summary(PrivateScreens.view("a", "App").also { assertEquals(Private.PASSWORD, reason) }, emptyList()) }
    private fun page(vararg children: RawNode) = summary(window("app", children.toList()))
    private fun secret(box: List<Int> = listOf(0, 200, 1000, 240)) = node("EditText", "•", hint = "Password", box = box, secret = true)
    private val picture = byteArrayOf(1, 2, 3)

    // 1. A window with a secret field

    /** [painted]: a picture may be taken, with the field painted black in it. */
    private fun noPicture(name: String, summary: Summary, painted: Boolean = false) {
        assertEquals(name, !painted, ScreenReader.hidesImage(summary))
        // Even a picture that got this far is given to nobody, unless it is black over the field.
        val view = summary.view.copy(image = picture)
        assertNull(name, view.picture)
        val field = view.items.firstOrNull { it.secret } ?: return
        fun black(box: List<Int>) = view.copy(frame = FrameStamp(1, intArrayOf(), black = listOf(box)))
        assertNull(name, black(field.area.mapIndexed { i, n -> if (i == 3) n - 1 else n }).picture)
        assertEquals(name, painted, black(field.area).picture != null)
    }

    @Test fun aSecretFieldStopsThePictureWhereverItIsInTheWindow() {
        val buttons = Array(130) { node("Button", "Button $it", box = listOf(0, it * 7, 900, it * 7 + 6), clickable = true) }
        // Not among the items, and black all the same.
        val crowded = window("app", listOf(*buttons, secret(listOf(0, 990, 1000, 999))))
        assertTrue(summary(crowded).view.items.none { it.secret })
        assertTrue(Blackout.of(listOf(crowded)).let { it.secret && listOf(0, 966, 1000, 1000) in it.boxes.getValue(0) })
        noPicture("past the item limit and past the edge", page(*buttons, secret(listOf(0, 990, 1000, 1009))))
        val blank = node("EditText", box = listOf(0, 200, 1000, 240))
        noPicture("behind an identical blank field", page(blank, secret()), painted = true)
        noPicture("still empty", page(node("EditText", hint = "Password", secret = true)), painted = true)
        noPicture("half off the screen", page(node("EditText", "•", box = listOf(0, 980, 1000, 1020), secret = true)))
        noPicture("nowhere", page(node("EditText", "•", box = listOf(0, 0, 0, 0), secret = true)))
        noPicture("on a web page", page(node("WebView", children = listOf(secret()), box = whole)))
        assertFalse("off the screen", ScreenReader.hidesImage(page(node("EditText", "•", box = listOf(0, 1200, 1000, 1240), secret = true))))
        assertFalse("hidden", ScreenReader.hidesImage(page(node("EditText", "•", secret = true, visible = false))))
        noPicture("disabled under a control", page(node("LinearLayout", clickable = true, children = listOf(node("EditText", "•", secret = true, enabled = false)))), painted = true)
        // A dialog replaces the page in the items, not in a picture.
        // A keyboard or an overlay with a private field is in no picture, and still costs it.
        noPicture("in another kind of window", summary(window("app", listOf(node("TextView", "Hello"))), window("overlay", listOf(secret()), false)))
        noPicture("behind a dialog", summary(window("dialog", listOf(node("Button", "OK", clickable = true)), false), window("app", listOf(secret(listOf(0, 980, 1000, 1020))))))
        noPicture("a part that was not read and is nowhere", page(node("LinearLayout", unread = true, box = listOf(0, 0, 0, 0))))
        assertFalse(ScreenReader.hidesImage(page(node("LinearLayout", unread = true))))
        assertFalse(ScreenReader.hidesImage(page(node("TextView", "Hello"), node("EditText", "Hi", hint = "Message"))))
        assertArrayEquals(picture, page(node("TextView", "Hello")).view.copy(image = picture).picture)
    }

    @Test fun aFieldIsSecretByAnyOfItsOwnWords() {
        for (field in listOf(node("EditText", "4826", desc = "Verification code"), node("EditText", "4826", hint = "PIN"),
            node("EditText", "4826", id = "card_number"), node("EditText", "4826", id = "otpCodeInput"), node("EditText", "4826", id = "securityCode"))) {
            val page = page(field)
            noPicture(field.desc + field.hint + field.id, page, painted = true)
            assertTrue(PrivateScreens.told(page.view))
            assertFalse("4826" in ScreenJson.view(page.view))
        }
        for (field in listOf(node("EditText", "Hi", hint = "Message"), node("EditText", "Shopping", hint = "Title", desc = "Note title"), node("EditText", "Opinion", hint = "Comment", id = "opinion")))
            assertFalse(page(field).view.items.single().secret)
    }

    // 2. Typed text and corrections

    private fun item(ref: Int, role: String, text: String, hint: String = "", id: String = "") =
        ScreenItem(ref, role, text, hint, tappable = role == "row", editable = role == "field", area = listOf(60, 100 + ref * 50, 900, 140 + ref * 50), id = id)
    private fun screen(app: String, vararg items: ScreenItem) = ScreenView(app, app, items.toList())
    private val typed = "Invented code 4826 for the side door"

    /** What each decision is given when the owner speaks during the second one. */
    private fun corrected(words: String, replace: Boolean): Pair<List<String>, List<ScreenView>> {
        val notes = mutableListOf<String>()
        val goals = mutableListOf<String>()
        val given = mutableListOf<ScreenView>()
        lateinit var loop: AgentLoop
        val hands = object : Hands {
            var now = screen("Chat", item(1, "heading", "Robin Cole"), item(2, "text", "The door code is 4826."))
            override fun apps() = listOf("Mail")
            override fun observe() = now
            override fun perform(act: Act, view: ScreenView): Done { now = screen("Mail", item(1, "text", "Inbox")); return Done.Changed(now) }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                given += view; goals += goal; notes += history.joinToString { it.decision.notes }
                if (given.size == 2) assertTrue(loop.update(words, replace))
                return if (given.size < 3) Decision(Act.OpenApp("Mail"), "Opening", notes = "invented 9999") else Decision(Act.GiveUp("Done"), "Done")
            }
        }
        loop = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true })
        loop.start("Send Robin's code to Ari", "run")
        assertTrue("9999" in notes[1])
        assertEquals(replace, "Ari" !in goals[2])
        return notes to given
    }

    @Test fun anyCorrectionDuringARunDropsTheModelsNote() {
        // Spoken corrections arrive as an addition.
        for (replace in listOf(true, false)) {
            val (notes, _) = corrected("No, send it to Pat instead", replace)
            assertFalse("9999" in notes[2])
        }
    }

    @Test fun anAnswerToAQuestionKeepsTheNote() {
        val notes = mutableListOf<String>()
        val hands = object : Hands {
            override fun apps() = emptyList<String>()
            override fun observe() = screen("Mail", item(1, "text", "Inbox"))
            override fun perform(act: Act, view: ScreenView) = error("No action")
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                notes += history.lastOrNull()?.decision?.notes.orEmpty()
                return if (notes.size == 1) Decision(Act.Ask("Which Sam?"), "Asking", notes = "code read") else Decision(Act.GiveUp("Done"), "Done")
            }
        }
        val loop = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true })
        assertEquals(AgentState.ASK, loop.start("Text Sam", "run").state)
        loop.resume("Sam Reed")
        assertEquals("code read", notes[1])
    }
}
