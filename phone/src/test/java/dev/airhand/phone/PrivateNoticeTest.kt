package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The private-page warning stays readable through ordinary progress, in the order the service sends events. */
class PrivateNoticeTest {
    private val told = PrivateScreens.TOLD
    private val read = LiveView.readingTime(told)

    @Test fun progressDoesNotClearTheWarning() {
        var v = LiveView().on(LiveEvent.Warning(told), 0)
        for (e in listOf(LiveEvent.Thinking, LiveEvent.Working("Looking again"), LiveEvent.Working(told), LiveEvent.Thinking,
                LiveEvent.Heard("go on", final = false), LiveEvent.Heard("go on"), LiveEvent.Listening, LiveEvent.Paused())) {
            v = v.on(e, 1_000)
            assertEquals(e.toString(), told, v.caption)
            assertEquals(LiveView.Caption.WARNING, v.kind)
        }
        // Still there long after its reading time while the page stays private.
        assertEquals(told, v.tick(10 * read).caption)
    }

    @Test fun theStateSaysPrivatePageNotThinking() {
        var v = LiveView().on(LiveEvent.Warning(told), 0).on(LiveEvent.Thinking, 100)
        assertTrue(v.privatePage)
        v = v.on(LiveEvent.Working("Waiting for the screen"), 200)
        assertTrue(v.privatePage)
        // Nothing private on screen any more: back to the ordinary state.
        v = v.on(LiveEvent.Warning(""), 2 * read).on(LiveEvent.Thinking, 2 * read + 1)
        assertTrue(!v.privatePage && v.mode == LiveView.Mode.THINKING)
        assertTrue(!LiveView().on(LiveEvent.Warning(told), 0).privatePage)
    }

    @Test fun itStaysForItsReadingTimeAndThenWhatWaitedFollows() {
        var v = LiveView().on(LiveEvent.Warning(told), 0)
        v = v.on(LiveEvent.Said("Going back"), 500)
        assertEquals(told, v.caption)
        v = v.on(LiveEvent.Warning(""), 1_000)
        assertEquals("Gone before its reading time", told, v.caption)
        assertEquals(told, v.tick(read - 1).caption)
        v = v.tick(read)
        assertEquals("Going back", v.caption)
        assertEquals(LiveView.Caption.SAID, v.kind)
        // Read long enough: it goes as soon as it no longer applies.
        val later = LiveView().on(LiveEvent.Warning(told), 0).on(LiveEvent.Warning(""), read + 1)
        assertEquals(LiveView.Caption.NONE, later.kind)
    }

    @Test fun aResultRightAfterKeepsTheWarningAbove() {
        val v = LiveView().on(LiveEvent.Warning(told), 0).on(LiveEvent.Result("Stopped.", false), 300)
        assertTrue(v.caption.startsWith(told) && v.caption.endsWith("Stopped."))
        assertEquals(LiveView.Caption.PROBLEM, v.kind)
    }

    @Test fun theServiceOrderKeepsItUpWhileTheModelIsAsked() {
        val private = PrivateScreens.view("a", "App")
        val mail = ScreenView("m", "Mail", listOf(ScreenItem(1, "text", "Inbox")))
        val events = mutableListOf<LiveEvent>()
        val shownAtRequest = mutableListOf<String>()
        var v = LiveView()
        var now = 0L
        fun show(e: LiveEvent) { events += e; now += 100; v = v.on(e, now) }
        val hands = object : Hands {
            var screen = private
            override fun apps() = listOf("Mail")
            override fun observe() = screen
            override fun quickLook() = screen.takeUnless { it.unreadable }
            override fun perform(act: Act, view: ScreenView): Done { screen = mail; return Done.Changed(screen) }
        }
        var calls = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                // As PhoneService's wrapper does: Thinking right before the request.
                show(LiveEvent.Thinking)
                shownAtRequest += v.caption
                calls++
                return if (calls == 1) Decision(Act.Back, "Going back") else Decision(Act.GiveUp("Stopping."), "Done")
            }
        }
        AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true },
            onPrivate = { notice -> show(LiveEvent.Warning(notice?.words.orEmpty())) }) { show(LiveEvent.Working(it)) }.start("Show my mail", "run")
        val warned = events.indexOf(LiveEvent.Warning(told))
        val thinking = events.indexOf(LiveEvent.Thinking)
        assertTrue("Warning before the first request: $events", warned in 0 until thinking)
        assertEquals(told, shownAtRequest[0])
        assertEquals(1, events.count { it == LiveEvent.Warning(told) })
        // Leaving the page says so once, and nothing else showed the warning as passing progress.
        assertEquals(1, events.count { it == LiveEvent.Warning("") })
        assertTrue(events.none { it == LiveEvent.Working(told) })
        assertTrue(events.indexOf(LiveEvent.Warning("")) > thinking)
    }
}
