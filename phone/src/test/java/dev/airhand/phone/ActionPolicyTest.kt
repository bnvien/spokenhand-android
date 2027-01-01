package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ActionPolicyTest {
    private val page = ScreenView("lab", "Notes", listOf(ScreenItem(1, "button", "Save", tappable = true)))
    private val permit get() = AccessWindow.agent({ 0L }) { true }

    private class Device(val page: ScreenView, speaks: Boolean = true, stop: Boolean = false) : Hands {
        val events = mutableListOf<String>()
        override val spokenFinal = if (!speaks) null else inertSpeech { _, ticket ->
            events += "warning"
            if (stop) ticket.interrupted = true
        }
        override fun apps() = listOf("Notes")
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done {
            events += "tap"
            return Done.Changed(page)
        }
    }

    @Test fun onlyCommitIsAnnouncedBeforeTheTap() {
        for ((effect, expected) in mapOf(
            Effect.NONE to listOf("tap"),
            Effect.CHANGE to listOf("tap"),
            Effect.COMMIT to listOf("warning", "tap")
        )) {
            val device = Device(page)
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String) =
                    if (history.isEmpty()) Decision(Act.Tap(1), "Save", effect)
                    else Decision(Act.Finish("Saved", "Notes"), "Done")
            }
            val loop = AgentLoop(brain, device, permit)
            assertEquals(AgentState.FINISH, loop.start("Save the note", "test").state)
            assertEquals(effect.name, expected, device.events)
        }
    }

    @Test fun aFinalActionDuringResearchSkipsTheResearchStepAndIsAnnounced() {
        val device = Device(page)
        val kept = mutableListOf<String>()
        fun step(label: String, effect: Effect) = Decision(Act.Tap(1), "Save", effect,
            research = PhoneResearch.Selection("collect", label, listOf(1)))
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = when (history.size) {
                0 -> step("Evidence", Effect.NONE)
                1 -> step("Final", Effect.COMMIT)
                else -> Decision(Act.Finish("Saved", "Notes"), "Done")
            }
        }
        val loop = AgentLoop(brain, device, permit, research = PhoneResearch(onKept = { kept += it }))
        assertEquals(AgentState.FINISH, loop.start("Compare the notes and save one", "test").state)
        assertEquals(listOf("tap", "warning", "tap"), device.events)
        assertEquals(listOf("Evidence: Notes | Save"), kept)
    }

    @Test fun aFinishCannotReportSuccessForARefusedCommit() {
        // Without a voice to say the warning, nothing happens.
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

    @Test fun stopDuringCommitPreventsDispatch() {
        val device = Device(page, stop = true)
        val executor = AgentExecutor(device, permit)
            .forRun("test", null)
        val result = executor.execute("Save", page, device.apps(), Decision(Act.Tap(1), "Save", Effect.COMMIT), listOf("Save"))
        assertTrue(result is Done.Refused && result.untouched)
        assertEquals(listOf("warning"), device.events)
        assertFalse("tap" in device.events)
    }
}
