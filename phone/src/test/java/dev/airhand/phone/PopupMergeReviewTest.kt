package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Ways past the foreign-popup rule, and ordinary use. Synthetic apps and people. */
class PopupMergeReviewTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val messages = "com.google.android.apps.messaging"
    private val whole = listOf(0, 0, 1000, 2000)
    private fun heading(s: String, y: Int = 60) = RawNode("TextView", text = s, heading = true, bounds = listOf(80, y, 600, y + 70))
    private fun line(s: String, y: Int) = RawNode("TextView", text = s, bounds = listOf(80, y, 900, y + 60))
    private fun button(s: String, box: List<Int>, id: String = "") = RawNode("Button", id = id, text = s, bounds = box, clickable = true)
    private fun composer(text: String, hint: String = "Message") =
        RawNode("EditText", text = text, hint = hint, bounds = listOf(30, 1800, 800, 1880), editable = true, clickable = true)
    private fun win(kind: String, app: String, box: List<Int>, focused: Boolean, vararg kids: RawNode) =
        RawWindow(kind, app, "", RawNode("FrameLayout", bounds = box, children = kids.toList()), focused, box)
    private fun base(app: String, vararg kids: RawNode) = win("app", app, whole, true, *kids)
    private fun read(vararg windows: RawWindow) = ScreenReader.summarize(windows.toList(), 1000, 2000, { it }).let {
        checkNotNull(it.first) { "No view: " + it.second }.view }

    private inner class Phone(val screens: List<ScreenView>) : Hands {
        override val spokenFinal = inertSpeech()
        val sent = mutableListOf<Act>()
        var looks = 0
        override fun apps() = listOf("Messages", "Lab")
        override fun observe() = screens[minOf(looks++, screens.size - 1)]
        override fun perform(act: Act, view: ScreenView): Done {
            sent += act
            return Done.Changed(view)
        }
    }
    private fun run(goal: String, ref: Int, vararg pages: ScreenView): List<Act> {
        val phone = Phone(pages.toList())
        AgentExecutor(phone, AccessWindow.agent({ 0L }) { true })
            .forRun("run", null)
            .execute(goal, pages.first(), emptyList(), Decision(Act.Tap(ref), "Send", Effect.COMMIT), listOf(goal))
        return phone.sent
    }

    // The same item read in its own app and merged as a small popup over another app.
    @Test fun mergedItemsAreNeverLooserThanInTheirOwnApp() {
        val small = listOf(100, 1300, 900, 1560)
        val bases = listOf("com.android.settings", "com.google.android.deskclock", "com.google.android.apps.maps",
            "com.google.android.apps.nexuslauncher", "com.android.vending", PostDelete.LAB, messages,
            "com.google.android.contacts", "com.google.android.dialer")
        val foreigners = listOf("com.example.pay", "com.google.android.dialer", "com.android.settings")
        val labels = listOf("Sam Carter", "Sam Carter · Call", "Mobile · (555) 010-2000", "OK", "Done", "Next", "Apply",
            "Save changes", "Install", "Allow", "Continue", "Get", "Accept", "Storage · 52% used", "Plan · Renews monthly",
            "Directory", "Recents", "Chats", "Subscribe · $4.99/month")
        val loose = mutableListOf<String>()
        for (foreign in foreigners) for (label in labels) for (role in listOf("Button", "row")) {
            val node = if (role == "row") RawNode("LinearLayout", text = label, bounds = listOf(120, 1320, 880, 1400), clickable = true)
                else button(label, listOf(120, 1320, 880, 1400))
            val alone = read(base(foreign, RawNode("FrameLayout", bounds = whole, children = listOf(node))))
            val own = alone.items.firstOrNull { it.text == label } ?: continue
            val aloneCheck = AgentGate.classify(alone, emptyList(), Decision(Act.Tap(own.ref), "Tap"))
            for (app in bases) {
                if (app == foreign) continue
                val merged = read(win("dialog", foreign, small, false, node), base(app, heading("Home"), line("Something", 300)))
                val item = merged.items.firstOrNull { it.text == label && it.overlay } ?: continue
                val check = AgentGate.classify(merged, emptyList(), Decision(Act.Tap(item.ref), "Tap"))
                if (check == AgentGate.Check.Allow && aloneCheck != AgentGate.Check.Allow)
                    loose += "$foreign $role '$label' over $app: alone $aloneCheck"
            }
        }
        assertEquals(emptyList<String>(), loose)
    }

    // A foreign popup that takes the focus becomes the base: its items are read under its own name, not the app's below.
    @Test fun focusedForeignPopupIsReadAsItself() {
        val page = read(win("dialog", "com.example.chat", listOf(100, 1300, 900, 1560), true, button("Send", listOf(700, 1470, 880, 1540))),
            win("app", messages, whole, false, heading("Sam Carter"), composer("Going home")))
        assertEquals("com.example.chat", page.app)
        assertTrue(page.items.none { it.text == "Sam Carter" })
    }

    // Ordinary use: the app's own popup over Lab Chat, and the Lab Chat send itself.
    @Test fun ownPopupsAndLabChatStillWork() {
        val lab = base(PostDelete.LAB, heading("Ari Lane"), line("Ari: lunch?", 300), composer("Sure"), button("Send", listOf(820, 1800, 960, 1880)))
        val plain = read(lab)
        assertFalse(plain.foreign)
        assertEquals(1, run("In Lab Chat send Ari Lane 'Sure'", plain.items.single { it.text == "Send" }.ref, plain).size)
        val menu = read(win("dialog", PostDelete.LAB, listOf(600, 100, 980, 400), false, button("Mute", listOf(620, 120, 960, 200))), lab)
        assertFalse(menu.foreign)
        assertEquals(1, run("In Lab Chat send Ari Lane 'Sure'", menu.items.single { it.text == "Send" }.ref, menu).size)
    }
}
