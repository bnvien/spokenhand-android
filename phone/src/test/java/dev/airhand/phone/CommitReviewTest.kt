package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class CommitReviewTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val words = "Text Sam Lee Hello"
    private val send = Decision(Act.Tap(1), "Sending", Effect.COMMIT, kind = AgentGate.Kind.SEND)
    private fun chat(name: String = "Sam Lee", body: String = "Hello", label: String = "Send") =
        ScreenView("chat", "Chat", listOf(
            ScreenItem(1, "button", label, tappable = true),
            ScreenItem(2, "heading", name, area = listOf(0, 20, 900, 90)),
            ScreenItem(3, "field", body, "Message", editable = true, area = listOf(0, 750, 950, 880)))).pictured()

    private inner class Phone : Hands {
        override val spokenFinal = inertSpeech { words, _ ->
            assertEquals(expected, words)
            events += "announcement"
            duringSpeech()
        }
        var expected = "Sending a message to Sam Lee. Hello"
        var duringSpeech = {}
        val events = mutableListOf<String>()
        var screen = chat()
        var active = true
        var waiting = false
        var result: Done? = null
        val actions = SessionActions()
        val permit = AccessWindow.agent({ 0L }) { true }
        val reviews = mutableListOf<Pair<List<String>, ActionFacts>>()
        override fun apps() = listOf("Chat")
        override fun observe() = screen
        var fresh: () -> ScreenView = { screen }
        override fun quickLook(): ScreenView { events += "fresh"; return fresh() }
        override fun perform(act: Act, view: ScreenView): Done {
            events += "act"
            return result ?: Done.Changed(screen)
        }
        val brain = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
        fun executor(live: LiveApproval? = null) = AgentExecutor(this, permit, { waiting }, actions).forRun("request", live)
        fun step(step: Decision = send, owner: String = words, live: LiveApproval? = null) =
            executor(live).execute("planner paraphrase", screen, apps(), step, listOf(owner)) { active }
    }

    @Test fun sendsUseLocalSpeechWithoutAReviewerOnPanelAndLive() {
        for (live in listOf(false, true)) with(Phone()) {
            val approval = if (live) LiveApproval().apply { input(words, true, false) } else null
            assertTrue(step(live = approval) is Done.Changed)
            assertEquals(listOf("announcement", "fresh", "act"), events)
            assertTrue(reviews.isEmpty())
        }
    }

    @Test fun aDeleteIsAnnouncedInThePlannersWordsWithoutAReviewer() = with(Phone()) {
        screen = ScreenView("notes", "Notes", listOf(ScreenItem(1, "button", "Delete", tappable = true),
            ScreenItem(2, "heading", "Packing"), ScreenItem(3, "text", "Hat and water")))
        expected = "Deleting the note Packing."
        val result = step(send.copy(note = "Deleting the note Packing"), owner = "Delete the note called Packing")
        assertTrue(result.toString(), result is Done.Changed)
        assertEquals(listOf("announcement", "fresh", "act"), events)
    }

    @Test fun aPostIsAnnouncedAndStopCancelsIt() {
        for (stop in listOf(false, true)) with(Phone()) {
            screen = chat(label = "Post")
            expected = "Posting to the feed: Hello."
            if (stop) duringSpeech = { spokenFinal.window.interrupt() }
            val result = step(send.copy(note = "Posting to the feed", recipient = "Hello", kind = AgentGate.Kind.POST), owner = "Post Hello to the feed")
            if (stop) {
                assertTrue(result.toString(), result is Done.Refused && result.untouched)
                assertEquals(listOf("announcement"), events)
            } else {
                assertTrue(result.toString(), result is Done.Changed)
                assertEquals(listOf("announcement", "fresh", "act"), events)
            }
        }
    }

    @Test fun unrelatedScreenMetadataDoesNotChangeTheAnnouncedMessage() {
        for (next in listOf(chat().copy(partial = true), chat().copy(identifiers = true),
                chat().copy(panes = listOf(Pane("chat", "Chat", "left", true, listOf(0, 0, 500, 1000)))))) with(Phone()) {
            duringSpeech = { screen = next }
            assertTrue(step() is Done.Changed)
            assertEquals(listOf("announcement", "fresh", "act"), events)
        }
    }

    @Test fun aChangedScreenNoLongerStopsTheAnnouncedTapButTheOwnerStill() {
        for (next in listOf(chat("Pat"), chat(body = "Changed"), chat().copy(partial = true, cut = setOf(2)),
                chat().copy(identifiers = true))) with(Phone()) {
            duringSpeech = { screen = next }
            assertTrue(step() is Done.Changed)
            assertEquals(listOf("announcement", "fresh", "act"), events)
        }
        for (pause in listOf(false, true)) with(Phone()) {
            duringSpeech = { if (pause) waiting = true else active = false }
            assertTrue((step() as Done.Refused).untouched)
            assertEquals(listOf("announcement"), events)
        }
    }

    @Test fun stoppedAndFailedAnnouncementsNeverAskThePlannerForAnotherWay() {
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
            duringSpeech = {
                when (mode) {
                    "stop" -> spokenFinal.window.interrupt()
                    "failed" -> error("playback failed")
                }
            }
            val result = AgentLoop(brain, this, permit, actions = actions).start(words, "test")
            assertEquals(AgentState.FAILED, result.state)
            assertEquals(if (mode == "stop") SpokenFinal.INTERRUPTED else SpokenFinal.FAILED, result.summary)
            assertEquals(1, plans)
            assertEquals(1, events.count { it == "announcement" })
            assertFalse("act" in events)
            assertTrue(reviews.isEmpty())
        }
    }

    /** The planner is told and may decide, but the same tap on the same screen is never announced again. */
    @Test fun aMissingControlIsReportedToThePlannerAndTheSameTapIsNotAnnouncedAgain() = with(Phone()) {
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
        var missing = true
        val gone = chat().let { it.copy(items = it.items.drop(1)) }
        fresh = { if (missing) gone.also { missing = false } else screen }
        val result = AgentLoop(brain, this, permit, actions = actions).start(words, "test")
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(Hands.MISSING, result.summary)
        assertEquals(2, plans)
        assertEquals(1, events.count { it == "announcement" })
        assertFalse("act" in events)
    }

    @Test fun changedOwnerWordsInvalidateAnAnnouncement() = with(Phone()) {
        val runner = executor()
        val owner = mutableListOf(words)
        duringSpeech = { owner += "Cancel" }
        val result = runner.execute(words, screen, apps(), send, owner)
        assertTrue(result is Done.Refused && result.untouched)
        assertEquals(listOf("announcement"), events)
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
