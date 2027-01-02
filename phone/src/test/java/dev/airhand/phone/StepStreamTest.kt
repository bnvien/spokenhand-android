package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class StepStreamTest {
    private val field = ScreenItem(1, "field", hint = "Search", editable = true, tappable = true)
    // A search app: Enter in its search box needs no review, so it can share a batch.
    private val view = ScreenView("com.android.vending", "Books", listOf(field, ScreenItem(2, "button", "Send", tappable = true),
        ScreenItem(3, "switch", "Dark theme", tappable = true, checked = false), ScreenItem(4, "text", "Library")))
    private val permit = AccessWindow.agent({ 0 }) { true }
    private val first = Decision(Act.Tap(1), "Focus")
    private val prefix = """{"steps":[{"note":"Focus","effect":"NONE","act":{"op":"Tap","target":{"ref":1}}}"""
    private val tail = """,{"note":"Search","effect":"NONE","act":{"op":"Type","target":{"ref":1},"text":"tea","submit":true}}],"notes":""}"""

    private class Events : BrainProgress {
        val notes = mutableListOf<String>()
        val steps = mutableListOf<Decision>()
        override fun note(note: String) { notes += note }
        override fun first(step: Decision) { steps += step }
    }

    @Test fun everySplitBoundaryAnnouncesBeforeTheTailAndStartsOnlyOneCompleteStep() {
        val text = prefix + tail
        for (split in 0..text.length) {
            val progress = Events()
            val stream = StepStream(progress, view, emptyList())
            stream.feed(text.take(split))
            // The note waits until the operation is known.
            assertEquals(split >= prefix.indexOf("\"Tap\"") + 5, progress.notes.isNotEmpty())
            assertEquals(split >= prefix.length, progress.steps.isNotEmpty())
            stream.feed(text.drop(split))
            assertEquals(listOf("Focus"), progress.notes)
            assertEquals(listOf(first), progress.steps)
        }
    }


    @Test fun aCompleteSingleTapUsesThePlannersEffectInADialogToo() {
        for (effect in listOf(Effect.NONE, Effect.CHANGE)) for (ref in listOf(2, 3)) {
            val sink = Events()
            val stream = StepStream(sink, view.copy(dialog = true), emptyList())
            val step = prefix.replace("NONE", effect.name).replace(":1", ":$ref")
            stream.feed(step.dropLast(1))
            assertTrue(sink.steps.isEmpty())
            stream.feed("}")
            assertEquals(listOf(Decision(Act.Tap(ref), "Focus", effect)), sink.steps)
        }
    }

    /** What a final step is about to do is said in its announcement or question, and not before. */
    @Test fun aFinalStepShowsNothingWhileItArrives() {
        for (effect in listOf("COMMIT", "COMMIT_SEND", "COMMIT_BUY")) {
            val sink = Events()
            StepStream(sink, view, emptyList()).feed(prefix.replace("NONE", effect) + "]")
            assertEquals(effect, emptyList<String>() to emptyList<Decision>(), sink.notes to sink.steps)
        }
    }

    @Test fun unsafeOrMalformedStepsNeverStartFromDeltas() {
        val payloads = listOf(
            prefix.replace("NONE", "COMMIT"), prefix.replace("NONE", "COMMIT_BUY"), prefix.replace("Tap", "DoubleTap"),
            prefix.replace("Tap", "LongPress"), prefix.replace(":1", ":4"),
            prefix.replace(":1", ":1,\"ref\":1"), prefix.replace(":1", ":1,\"hidden\":true"),
            prefix.replace("Tap","Type").replace("{\"ref\":1}", "{\"ref\":1},\"text\":\"tea\",\"submit\":false"),
            prefix.replace("Tap","TapAt").replace("\"target\":{\"ref\":1}", "\"x\":1,\"y\":2"),
            prefix.replace("{\"ref\":1}", "{\"ref\":1},\"hidden\":true"),
            prefix.dropLast(1), prefix.replace("Focus", "a".repeat(3000))
        )
        for (payload in payloads) {
            val sink = Events()
            val stream = StepStream(sink, view, listOf())
            payload.forEach { stream.feed(it.toString()) }
            assertTrue(sink.steps.isEmpty())
        }
    }

    private inner class Device : Hands {
        val actions = mutableListOf<Act>()
        var looks = 0
        override fun apps() = listOf("Books")
        override fun observe(): ScreenView { looks++; return view }
        override fun perform(act: Act, view: ScreenView): Done {
            actions += act
            return Done.Unchanged(view)
        }
    }

    private class Streaming(val respond: (BrainProgress, List<Turn>) -> Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String) = error("Expected streaming overload")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String, progress: BrainProgress) = respond(progress, history)
    }

    @Test fun theLoopDispatchesAChangeBeforeTheTailExactlyOnce() {
        val device = Device()
        val brain = Streaming { progress, history ->
            if (history.isNotEmpty()) return@Streaming Decision(Act.Finish("Books", "Library"), "Checking")
            val stream = StepStream(progress, view, device.apps())
            stream.feed(prefix.replace(":1", ":3").replace("NONE", "CHANGE"))
            assertEquals(listOf(Act.Tap(3)), device.actions)
            Decision(Act.Tap(3), "Focus", Effect.CHANGE)
        }
        AgentLoop(brain, device, permit) {}.start("Use the dark palette", "run")
        assertEquals(listOf(Act.Tap(3)), device.actions)
    }

    @Test fun firstStartsBeforeEndAndTypeWaitsForFullAnswer() {
        val device = Device()
        val notes = mutableListOf<String>()
        val brain = Streaming { progress, history ->
            if (history.isEmpty()) {
                val stream = StepStream(progress, view, device.apps())
                stream.feed(prefix)
                assertEquals(listOf(Act.Tap(1)), device.actions)
                assertEquals(listOf("Focus"), notes)
                stream.feed(tail)
                assertEquals(1, device.actions.size)
                first.copy(following = listOf(Decision(Act.Type(1, "tea", true), "Search")))
            } else Decision(Act.Finish("Books", "Library"), "Checking")
        }
        val result = AgentLoop(brain, device, permit) { notes += it }.start("Search tea", "run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf(Act.Tap(1), Act.Type(1, "tea", true)), device.actions)
        assertEquals(listOf("Focus", "Search"), notes)
    }

    @Test fun brokenOrContradictoryTailAllowsARepeatAfterAnotherLook() {
        for (broken in listOf(false, true)) {
            val device = Device()
            var count = 0
            val brain = Streaming { progress, history ->
                when (count++) {
                    0 -> {
                        progress.first(first)
                        progress.first(first.copy(act = Act.Home))
                        if (broken) throw Blocked("Stream interrupted")
                        first.copy(act = Act.Back)
                    }
                    1 -> {
                        assertTrue(history.last().result.contains("invalid"))
                        assertTrue(device.looks >= 2)
                        progress.first(first)
                        first
                    }
                    else -> Decision(Act.Finish("Books", "Library"), "Checking")
                }
            }
            val result = AgentLoop(brain, device, AccessWindow.agent({ 0 }) { true }).start("Books", "run")
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(listOf(Act.Tap(1), Act.Tap(1)), device.actions)
        }
    }

    @Test fun stopDuringANoteSuppressesEvenAnEligiblePreview() {
        val device = Device()
        val brain = Streaming { progress, _ ->
            StepStream(progress, view, device.apps()).feed(prefix)
            first
        }
        val result = AgentLoop(brain, device, permit) { permit.close() }.start("Books", "run")
        assertEquals(AgentState.STOPPED, result.state)
        assertTrue(device.actions.isEmpty())
    }
}
