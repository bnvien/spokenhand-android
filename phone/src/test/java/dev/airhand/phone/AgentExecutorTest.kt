package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AgentExecutorTest {
    private fun text(ref: Int, label: String) = ScreenItem(ref, "text", label, area = listOf(70, 40, 450, 100))
    private fun heading(ref: Int, label: String) = text(ref, label).copy(role = "heading")
    private fun field(value: String) = ScreenItem(3, "field", value, "Message", editable = true, area = listOf(30, 780, 900, 860))
    private fun view(label: String, vararg rest: ScreenItem) = ScreenView("Messages", "Messages",
        listOf(ScreenItem(1, "button", label, tappable = true)) + rest)
    private val compose = view("Send", heading(2, "Sam"), field("Going home"))
    private val tap = Decision(Act.Tap(1), "Acting model wants to send to Pat")

    private class Fake(var screen: ScreenView, val receipt: String?) : Hands {
        override val spokenFinal = inertSpeech()
        var lastAct: Act? = null
        var attempts = 0
        var quickReads = 0
        override fun quickLook(): ScreenView {
            quickReads++
            return screen.copy(image = null)
        }
        override fun apps() = listOf("Messages")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            attempts++
            lastAct = act
            if (receipt == null) return Done.Unchanged(view)
            val body = view.items.singleOrNull { it.editable }?.text
            if (body.isNullOrEmpty()) return Done.Changed(view.copy(items = listOf(ScreenItem(9, "text", receipt))))
            return Done.Changed(view.copy(items = view.items.map { if (it.editable) it.copy(text = "") else it } +
                ScreenItem(8, "text", body, area = listOf(460, 570, 890, 645)) +
                ScreenItem(9, "text", receipt, area = listOf(460, 655, 890, 700))))
        }
    }
    private val permit = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }
    private val goal = "Text Sam Going home"

    @Test fun toFieldCanBeFilledButTheBodyCannotImpersonateTheHeader() {
        val body = field("To: Pat")
        val address = ScreenItem(2, "field", "", "To", editable = true, area = listOf(20, 10, 910, 110))
        val blank = view("Send", address, body)
        assertFalse(AgentGate.messageField(blank, Act.Type(2, "Sam")))
        assertTrue(AgentGate.messageField(blank, Act.Type(3, "Hello")))
    }

    @Test fun presenceOnlyChangesInTheFullRowStillReferToTheSameHeader() {
        val header = heading(2, "Sam").copy(role = "row", id = "top_app_bar_title_row", tappable = true)
        val original = view("Send", header, field("Going home"))
        fun changed(title: String) = view("Send", header.copy(text = title,
            rowInfo = RowInfo(title, "", header.id, false)), field("Going home"))
        val device = Fake(changed("Sam · typing…"), "Sent")
        val send = tap.copy(effect = Effect.COMMIT, kind = AgentGate.Kind.SEND)
        fun yes(page: ScreenView) = AgentExecutor(device, permit).inACall().withAYes(page, send, listOf(goal), between = { assertEquals("Shall I send this to Sam: “Going home”?", it.question) })
        assertTrue(yes(device.screen) is Done.Changed)
        assertEquals(1, device.attempts)
        // A live presence change is unrelated: they were asked on a page without it.
        assertTrue(yes(original) is Done.Changed)
        assertEquals(2, device.attempts)
        assertNotEquals(AgentGate.stableItems(original), AgentGate.stableItems(changed("Sam · Pat")))
    }


    @Test fun harmlessRepeatedNavigationStillRunsWithoutReview() {
        val device = Fake(view("Next"), "Changed")
        repeat(2) {
            val runner = AgentExecutor(device, permit).forRun("r$it", null)
            assertTrue(runner.execute("Next", device.screen, device.apps(), tap, listOf("Next")) is Done.Changed)
        }
        assertEquals(2, device.attempts)
    }
}
