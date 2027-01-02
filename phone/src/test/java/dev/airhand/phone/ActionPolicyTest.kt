package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ActionPolicyTest {
    private val page = ScreenView("lab", "Notes", listOf(ScreenItem(1, "button", "Save", tappable = true)))
    private val permit get() = AccessWindow.agent({ 0L }) { true }

    private class Device(val page: ScreenView, speaks: Boolean = true, stop: Boolean = false) : Hands {
        val events = mutableListOf<String>()
        override val spokenFinal = if (!speaks) null else inertSpeech { if (stop) it.interrupted = true }
        override fun apps() = listOf("Notes")
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done {
            events += "tap"
            return Done.Changed(page)
        }
    }

    @Test fun onlyCommitIsAskedAboutBeforeTheTap() {
        for ((effect, expected) in mapOf(
            Effect.NONE to listOf("tap"),
            Effect.CHANGE to listOf("tap"),
            Effect.COMMIT to listOf("question", "tap")
        )) {
            val device = Device(page)
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String) =
                    if (history.isEmpty()) Decision(Act.Tap(1), "Save", effect)
                    else Decision(Act.Finish("Saved", "Notes"), "Done")
            }
            val loop = AgentLoop(brain, device, permit, LiveApproval().apply { voiceExchange = ReviewExchange() }, readAnswer = YES_TO_ALL)
            assertEquals(AgentState.FINISH, loop.withYeses("Save the note") { device.events += "question" }.state)
            assertEquals(effect.name, expected, device.events)
        }
    }

    @Test fun aFinishCannotReportSuccessForARefusedCommit() {
        // Without a voice to ask with, nothing happens.
        val device = Device(page, speaks = false)
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) =
                if (history.isEmpty()) Decision(Act.Tap(1), "Save", Effect.COMMIT)
                else Decision(Act.Finish("Saved", "Notes"), "Done")
        }
        val result = AgentLoop(brain, device, permit).start("Save the note", "test")
        assertEquals(AgentState.FAILED, result.state)
        assertFalse("Saved" in result.summary)
        assertTrue(device.events.isEmpty())
    }

    @Test fun aStopBehindTheYesPreventsDispatch() {
        val device = Device(page, stop = true)
        val result = AgentExecutor(device, permit).inACall().withAYes(page, Decision(Act.Tap(1), "Save", Effect.COMMIT), listOf("Save"), between = { device.events += "question" })
        assertTrue(result is Done.Refused && result.untouched)
        assertEquals(listOf("question"), device.events)
    }
}
