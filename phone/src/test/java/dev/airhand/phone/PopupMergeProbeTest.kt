package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Another app's small popup over the app being used, read through ScreenReader.summarize. Synthetic apps and people. */
class PopupMergeProbeTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val messages = "com.google.android.apps.messaging"
    private val whole = listOf(0, 0, 1000, 2000)
    private val small = listOf(100, 1300, 900, 1560)
    private fun heading(s: String, y: Int = 60) = RawNode("TextView", text = s, heading = true, bounds = listOf(80, y, 600, y + 70))
    private fun line(s: String, y: Int) = RawNode("TextView", text = s, bounds = listOf(80, y, 900, y + 60))
    private fun button(s: String, box: List<Int>) = RawNode("Button", text = s, bounds = box, clickable = true)
    private fun composer(text: String, hint: String = "Message") =
        RawNode("EditText", text = text, hint = hint, bounds = listOf(30, 1800, 800, 1880), editable = true, clickable = true)
    private fun base(app: String, vararg kids: RawNode) = RawWindow("app", app, "", RawNode("FrameLayout", bounds = whole, children = kids.toList()), true, whole)
    private fun popup(app: String, vararg kids: RawNode) = RawWindow("dialog", app, "", RawNode("FrameLayout", bounds = small, children = kids.toList()), false, small)
    private fun read(vararg windows: RawWindow) = ScreenReader.summarize(windows.toList(), 1000, 2000, { it }).let {
        checkNotNull(it.first) { "No view: " + it.second }.view }

    private inner class Phone(val screen: ScreenView) : Hands {
        override val spokenFinal = inertSpeech()
        val sent = mutableListOf<Act>()
        override fun apps() = listOf("Messages", "Lab")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { sent += act; return Done.Changed(screen) }
    }
    private val reviewed = mutableListOf<ActionFacts>()
    private fun run(goal: String, page: ScreenView, ref: Int): List<Act> {
        val phone = Phone(page)
        AgentExecutor(phone, AccessWindow.agent({ 0L }) { true })
            .forRun("run", null)
            .execute(goal, page, emptyList(), Decision(Act.Tap(ref), "Send", Effect.COMMIT), listOf(goal))
        return phone.sent
    }

    // Controls: the same send with no popup, and with a popup of Messages itself, still goes through.
    @Test fun messagesOwnSendStillWorks() {
        val plain = read(base(messages, heading("Sam Carter"), composer("Going home"), button("Send", listOf(820, 1800, 960, 1880))))
        assertEquals(1, run("Text Sam Carter Going home", plain, plain.items.single { it.text == "Send" }.ref).size)
        val own = read(popup(messages, line("Tip: hold to schedule", 1310)),
            base(messages, heading("Sam Carter"), composer("Going home"), button("Send", listOf(820, 1800, 960, 1880))))
        assertFalse(own.foreign)
        assertEquals(1, run("Text Sam Carter Going home", own, own.items.single { it.text == "Send" }.ref).size)
    }

    @Test fun pointAtAnotherAppsControl() {
        val page = read(popup("com.example.chat", button("Send", listOf(700, 1470, 880, 1540))),
            base(messages, heading("Sam Carter"), composer("Going home")))
        val send = page.items.single { it.text == "Send" }
        assertNotNull("A mark may land on another app's control", Pointing.problem(send, page))
    }
}
