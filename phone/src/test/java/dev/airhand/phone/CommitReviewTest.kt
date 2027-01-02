package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class CommitReviewTest {
    private val words = "Text Sam Lee Hello"
    private val send = Decision(Act.Tap(1), "Sending", Effect.COMMIT, kind = AgentGate.Kind.SEND)
    private fun chat(name: String = "Sam Lee", body: String = "Hello", label: String = "Send") =
        ScreenView("chat", "Chat", listOf(
            ScreenItem(1, "button", label, tappable = true),
            ScreenItem(2, "heading", name, area = listOf(0, 20, 900, 90)),
            ScreenItem(3, "field", body, "Message", editable = true, area = listOf(0, 750, 950, 880)))).pictured()

    private inner class Phone : Hands {
        override val spokenFinal = inertSpeech { behindTheYes() }
        var expected = "Shall I send this to Sam Lee: “Hello”?"
        /** The page is as it was when they said yes, and then this happens. */
        var behindTheYes = {}
        val events = mutableListOf<String>()
        var screen = chat()
        var active = true
        var waiting = false
        var result: Done? = null
        val actions = SessionActions()
        val permit = AccessWindow.agent({ 0L }) { true }
        override fun apps() = listOf("Chat")
        override fun observe() = screen
        var fresh: () -> ScreenView = { screen }
        override fun quickLook(): ScreenView { events += "fresh"; return fresh() }
        override fun perform(act: Act, view: ScreenView): Done {
            events += "act"
            return result ?: Done.Changed(screen)
        }
        val brain = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
        fun executor() = AgentExecutor(this, permit, { waiting }, actions).inACall()
        fun asked(question: String) { assertEquals(expected, question); events += "question" }
        fun step(step: Decision = send, owner: String = words) =
            executor().withAYes(screen, step, listOf(owner), apps(), between = { asked(it.question) }) { active }
        fun loop(brain: Brain) = AgentLoop(brain, this, permit, LiveApproval().apply { voiceExchange = ReviewExchange() }, actions = actions, readAnswer = YES_TO_ALL).withYeses(words, asked = ::asked)
    }

    @Test fun aSendIsAskedAboutAndThenDone() = with(Phone()) {
        assertTrue(step() is Done.Changed)
        assertEquals(listOf("question", "fresh", "act"), events)
    }

    @Test fun aDeleteIsAskedAboutInThePlannersWords() = with(Phone()) {
        screen = ScreenView("notes", "Notes", listOf(ScreenItem(1, "button", "Delete", tappable = true),
            ScreenItem(2, "heading", "Packing"), ScreenItem(3, "text", "Hat and water")))
        expected = "Deleting the note Packing. Shall I do it?"
        val result = step(send.copy(note = "Deleting the note Packing", kind = AgentGate.Kind.DELETE), owner = "Delete the note called Packing")
        assertTrue(result.toString(), result is Done.Changed)
        assertEquals(listOf("question", "fresh", "act"), events)
    }

    @Test fun aPostIsAskedAboutAndAStopBehindTheYesCancelsIt() {
        for (stop in listOf(false, true)) with(Phone()) {
            screen = chat(label = "Post")
            expected = "Posting to the feed: Hello. Shall I do it?"
            if (stop) behindTheYes = { spokenFinal.window.interrupt() }
            val result = step(send.copy(note = "Posting to the feed", recipient = "Hello", kind = AgentGate.Kind.POST), owner = "Post Hello to the feed")
            if (stop) {
                assertTrue(result.toString(), result is Done.Refused && result.untouched)
                assertEquals(listOf("question"), events)
            } else {
                assertTrue(result.toString(), result is Done.Changed)
                assertEquals(listOf("question", "fresh", "act"), events)
            }
        }
    }

    @Test fun unrelatedScreenMetadataDoesNotChangeTheMessage() {
        for (next in listOf(chat().copy(partial = true), chat().copy(identifiers = true),
                chat().copy(panes = listOf(Pane("chat", "Chat", "left", true, listOf(0, 0, 500, 1000)))))) with(Phone()) {
            behindTheYes = { screen = next }
            assertTrue(step() is Done.Changed)
            assertEquals(listOf("question", "fresh", "act"), events)
        }
    }

    @Test fun aScreenThatChangesOnTheWayToTheTapDoesNotStopItButTheOwnerDoes() {
        for (next in listOf(chat("Pat"), chat(body = "Changed"), chat().copy(partial = true, cut = setOf(2)),
                chat().copy(identifiers = true))) with(Phone()) {
            behindTheYes = { screen = next }
            assertTrue(step() is Done.Changed)
            assertEquals(listOf("question", "fresh", "act"), events)
        }
        for (pause in listOf(false, true)) with(Phone()) {
            behindTheYes = { if (pause) waiting = true else active = false }
            assertTrue((step() as Done.Refused).untouched)
            assertEquals(listOf("question"), events)
        }
    }

    @Test fun aStoppedTapOrAMissingIconNeverAsksThePlannerForAnotherWay() {
        for (mode in listOf("stop", "failed")) with(Phone()) {
            var plans = 0
            val brain = object : Brain {
                override val info = this@with.brain
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision {
                    plans++
                    return send.copy(note = "Sending attempt $plans")
                }
            }
            behindTheYes = {
                when (mode) {
                    "stop" -> spokenFinal.window.interrupt()
                    "failed" -> error("no icon")
                }
            }
            val result = loop(brain)
            assertEquals(AgentState.FAILED, result.state)
            assertEquals(if (mode == "stop") SpokenFinal.INTERRUPTED else SpokenFinal.FAILED, result.summary)
            assertEquals(1, plans)
            assertEquals(1, events.count { it == "question" })
            assertFalse("act" in events)
        }
    }

    /** The planner is told and may decide, but the same tap on the same screen is never asked about again. */
    @Test fun aMissingControlIsReportedToThePlannerAndTheSameTapIsNotAskedAboutAgain() = with(Phone()) {
        var plans = 0
        val brain = object : Brain {
            override val info = this@with.brain
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                plans++
                if (plans == 2) assertTrue(history.last().result, Hands.MISSING in history.last().result)
                return send.copy(note = "Sending attempt $plans")
            }
        }
        // Only the dispatch-time look misses the button; the planner's next look sees the same screen as before.
        var missing = false
        behindTheYes = { missing = true }
        val gone = chat().let { it.copy(items = it.items.drop(1)) }
        fresh = { if (missing) gone.also { missing = false } else screen }
        val result = loop(brain)
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(Hands.MISSING, result.summary)
        assertEquals(2, plans)
        assertEquals(1, events.count { it == "question" })
        assertFalse("act" in events)
    }

    @Test fun changedOwnerWordsInvalidateAYes() = with(Phone()) {
        val runner = executor()
        val owner = mutableListOf(words)
        behindTheYes = { owner += "Cancel" }
        val result = runner.withAYes(screen, send, owner, apps(), between = { events += "question" })
        assertTrue(result is Done.Refused && result.untouched)
        assertEquals(listOf("question"), events)
        assertFalse(runner.attempted)
    }

    @Test fun ordinaryStepsKeepTheirDirectPathAndPreviewCannotCommit() = with(Phone()) {
        screen = chat(label = "Next")
        assertFalse(AgentGate.early(screen, apps(), send))
        for (effect in listOf(Effect.NONE, Effect.CHANGE))
            assertTrue(step(send.copy(effect = effect)) is Done.Changed)
        assertEquals(listOf("act", "act"), events)
    }
}
