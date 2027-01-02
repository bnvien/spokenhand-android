package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ReviewExchangeTest {
    @Test fun callAndSendAfterClarificationAreAskedAboutAndGetOneTap() {
        for (call in listOf(true, false)) {
            val events = mutableListOf<String>()
            val approval = LiveApproval().apply {
                input("new handoff", false, false)
                voiceExchange = ReviewExchange().owner(if (call) "Call my grandmother" else "Text my grandmother Hi")
                    .ask("How is she saved?").owner("Abuela")
            }
            val screen = ScreenView("directory", "Directory", if (call) listOf(
                ScreenItem(1, "row", "Voice call, +1 202 555 0118", tappable = true, selected = true,
                    area = listOf(40, 300, 960, 400)),
                ScreenItem(2, "heading", "Abuela"),
                ScreenItem(3, "row", "Voice call, +1 202 555 0101", tappable = true),
                ScreenItem(4, "row", "Voice call, +1 202 555 0197", tappable = true))
            else listOf(
                ScreenItem(1, "button", "Send", tappable = true),
                ScreenItem(2, "heading", "Abuela", area = listOf(0, 0, 900, 100)),
                ScreenItem(3, "field", "Hi", "Message", editable = true, area = listOf(0, 700, 800, 800))))
            val hands = object : Hands {
                override val spokenFinal = inertSpeech()
                override fun apps() = listOf("Directory")
                override fun observe() = screen
                override fun quickLook() = screen.also { events += "fresh" }
                override fun perform(act: Act, view: ScreenView): Done {
                    assertEquals(Act.Tap(1), act)
                    events += "tap"
                    return Done.Changed(screen)
                }
            }
            var plans = 0
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision = when (plans++) {
                    0 -> Decision(Act.Ask("Which line?"), "Checking")
                    1 -> AgentWire.parse(mapOf("note" to "Using the selected line", "effect" to if (call) "COMMIT_CALL" else "COMMIT_SEND",
                        "act" to mapOf("op" to "Tap", "ref" to 1, "recipient" to "Abuela",
                            "message" to if (call) "" else "Hi"))).also {
                        assertEquals("Abuela", it.recipient)
                        assertEquals(if (call) "" else "Hi", it.message)
                        events += "decision"
                    }
                    else -> Decision(Act.Finish("Done", "Done"), "Done")
                }
            }
            val loop = AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true }, approval, readAnswer = YES_TO_ALL)
            assertEquals(AgentState.ASK, loop.start("new handoff", "test").state)
            val question = loop.resume("The default")
            assertEquals(AgentState.ASK, question.state)
            events += question.summary
            assertEquals(approval.voiceExchange!!.ask("Which line?").owner("The default").wire(), loop.exchange.wire())
            assertEquals(AgentState.FINISH, loop.resume("Yes", said = listOf(false to question.summary, true to "Yes")).state)
            val words = if (call) "Shall I call the number ending in 0 1 1 8?" else "Shall I send this to Abuela: “Hi”?"
            val order = events.dropWhile { it != "decision" }
            assertEquals("$events", listOf("decision", words), order.take(2))
            assertEquals("$events", listOf("fresh", "tap"), order.take(order.indexOf("tap") + 1).takeLast(2))
            assertEquals(1, events.count { it == "tap" })
        }
    }

    @Test fun neverAuthorizeFromATruncatedExchange() {
        val long = ReviewExchange().owners(List(32) { "x".repeat(4_000) })
        assertThrows(IllegalStateException::class.java) { long.wire() }
    }
}
