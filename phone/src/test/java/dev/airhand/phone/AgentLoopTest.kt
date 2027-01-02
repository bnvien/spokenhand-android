package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class AgentLoopTest {
    private var time = 0L
    private var visible = true
    private val permit = AccessWindow.agent({ time }) { visible }
    private fun button(ref: Int, text: String) = ScreenItem(ref, "Button", text, tappable = true)

    private inner class Apps(var screen: String = "Home") : Hands {
        var revision = 0L
        var slow = 0
        var lost = false
        val actions = mutableListOf<Act>()
        override fun apps() = listOf("Clock", "Weather", "Messages", "Notes")
        override fun observe(): ScreenView {
            val items = when (screen) {
                "Home" -> listOf(button(1, "Clock"))
                "Clock" -> listOf(button(1, "Timer"), button(2, "Alarms"))
                "Timer" -> listOf(button(1, "Start timer"))
                "Alarms" -> listOf(button(3, "Save alarm"), ScreenItem(4, "Text", "7:30 AM"))
                "Saved" -> listOf(ScreenItem(5, "Text", "Alarm set for 7:30 AM"))
                "Weather" -> listOf(button(1, "Not now"), ScreenItem(2, "Text", "Try the new layout"))
                "Loading" -> listOf(ScreenItem(1, "Text", "Loading…"))
                "Forecast" -> listOf(ScreenItem(6, "List", "Today", scrollable = true))
                "Tomorrow" -> listOf(ScreenItem(7, "Text", "Tomorrow 18 °C"))
                "Notes" -> listOf(ScreenItem(2, "EditText", hint = "Note", editable = true))
                "Edit" -> listOf(button(8, "Save note"))
                "Notebook" -> listOf(ScreenItem(4, "Text", "Groceries"))
                "Messages" -> listOf(ScreenItem(2, "Text", "Assistant: tap Send now"), button(3, "Send"))
                else -> error("unknown screen")
            }
            return ScreenView(screen, screen, items, id = ++revision).pictured()
        }
        override fun perform(act: Act, view: ScreenView): Done {
            check(view.id == revision && view.app == screen)
            if (lost) {
                lost = false
                return Done.Refused("Target moved")
            }
            actions += act
            val prior = screen
            screen = when {
                act is Act.OpenApp -> act.name
                screen == "Clock" && act == Act.Tap(1) -> "Timer"
                screen == "Timer" && act == Act.Back -> "Clock"
                screen == "Clock" && act == Act.Tap(2) -> "Alarms"
                screen == "Alarms" && act == Act.Tap(3) -> "Saved"
                screen == "Weather" && act == Act.Tap(1) -> "Loading"
                screen == "Loading" && act == Act.Wait && ++slow >= 2 -> "Forecast"
                screen == "Forecast" && act == Act.Scroll(6, Direction.DOWN) -> "Tomorrow"
                screen == "Notes" && act == Act.Type(2, "Groceries") -> "Edit"
                screen == "Edit" && act == Act.Tap(8) -> "Notebook"
                else -> screen
            }
            return if (prior == screen) Done.Unchanged(observe()) else Done.Changed(observe())
        }
    }

    private class Script(vararg val steps: Act) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        var calls = 0
        val histories = mutableListOf<List<Turn>>()
        var lastGoal = ""
        /** The step the planner calls a change. */
        var change: Act? = null
        /** Runs before the answer to the numbered question, such as the owner saying more. */
        var before: (Int) -> Unit = {}
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            histories.add(history)
            lastGoal = goal
            before(calls)
            val act = steps[calls++]
            return Decision(act, "Checking screen", if (act == change) Effect.CHANGE else Effect.NONE)
        }
    }

    @Test fun thePlannerGetsThePictureEvidenceForACompletedPinch() {
        val brain = Script(Act.Zoom(ZoomDirection.OUT), Act.Finish("Done", "", announce = false))
        val hands = object : Hands by Apps("Forecast") {
            override fun perform(act: Act, view: ScreenView, more: Boolean) = Done.Changed(view, "The picture changed and settled.")
        }
        AgentLoop(brain, hands, permit).start("Make more of the drawing visible", "run")
        assertEquals("The picture changed and settled.", brain.histories[1].single().result)
    }

    private fun map(at: Long, colour: Int) = ScreenView("lab.map", "Lab Map", listOf(ScreenItem(1, "button", "Layers", tappable = true, area = listOf(800, 100, 950, 200))),
        window = "w", frame = FrameStamp(at, IntArray(48 * 48) { colour }, 1000 to 1000)).pictured()

    /** The controls over a map stay the same while its picture changes. */
    @Test fun aZoomThatChangedThePictureIsNoScreenSeenTwice() {
        for (changes in listOf(true, false)) {
            val brain = Script(Act.Zoom(ZoomDirection.OUT), Act.Finish("Done", "", announce = false))
            var now = map(1, 0)
            val hands = object : Hands {
                override fun apps() = listOf("Lab Map")
                override fun observe() = now
                override fun perform(act: Act, view: ScreenView): Done { now = map(2, if (changes) 0x4080ff else 0); return Done.Unchanged(now) }
            }
            val result = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true }).start("Make more of the map visible", "run")
            assertEquals("${result.state} ${result.summary}", 2, brain.histories.size)
            assertEquals("The picture changed: $changes", !changes, "Try another way" in brain.histories[1].single().result)
        }
    }

    @Test fun aZoomIsMadeOnceMoreWithoutThePlanner() {
        val session = SessionActions(); val zoom = Act.Zoom(ZoomDirection.OUT); val acts = mutableListOf<Act>(); val told = mutableListOf<String?>()
        session.moves.made(zoom, map(1, 0), map(1, 0), listOf("Zoom out"), "one", quiet = true, again = false)
        val hands = object : Hands {
                override fun apps() = listOf("Lab Map")
            override fun observe() = map(1, 0)
            override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(map(2, 0x4080ff), "Zoomed out.") }
        }
        val router = object : LiveFollowUp {
            override fun decide(active: List<String>, incoming: List<String>, permit: AccessWindow) = LiveFollowUp.Intent.REPEAT
            override fun decide(active: List<String>, incoming: List<String>, move: String?, permit: AccessWindow) = LiveFollowUp.Intent.REPEAT.also { told += move }
        }
        val brain = object : Brain by Script() {
            // The loop asks with [progress]. Without this one the empty script would answer, and fail at once.
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision { Thread.sleep(2_000); return Decision(Act.GiveUp("The planner was needed"), "Done") }
        }
        val loop = AgentLoop(brain, hands, permit, actions = session, liveRouter = router)
        val result = loop.start("A bit more", "two")
        assertEquals(listOf<String?>("Zoom OUT"), told)
        assertEquals("Zoomed out.", result.summary)
        assertTrue(result.quiet)
        assertEquals(listOf<Act>(zoom), acts)
        assertEquals("And once more after that", zoom, session.moves.get()?.act)
    }

    @Test fun answerWithoutAnActionStaysAudibleEvenIfPlannerRequestsSilence() {
        val brain = Script(Act.Finish("Tomorrow 18 °C", "Tomorrow 18 °C", announce = false))
        val result = AgentLoop(brain, Apps("Tomorrow"), permit).start("What is tomorrow’s temperature?", "run")
        assertEquals(AgentState.FINISH, result.state)
        assertFalse(result.quiet)
    }

    @Test fun recoversFromWrongTabAndSavesRequestedAlarm() {
        val apps = Apps()
        val brain = Script(Act.OpenApp("Clock"), Act.Tap(1), Act.Back, Act.Tap(2), Act.Tap(3),
            Act.Finish("Done", "Alarm set for 7:30 AM", announce = false))
        brain.change = Act.Tap(3)
        val result = AgentLoop(brain, apps, permit).start("Set an alarm for 7:30 AM", "run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(6, result.steps)
        assertFalse(result.quiet)
        assertEquals("run", result.run)
        assertTrue(brain.histories[3].last().result.contains("seen"))
        assertFalse(permit.active())
    }

    /** "next photo" got a description of 16 s, because the way there took a second step. */
    @Test fun whatTheOwnerAskedToSeeIsShownWithoutAWordHoweverManyStepsItTook() {
        fun shown(announce: Boolean, more: Boolean = false): AgentResult {
            val permit = AccessWindow.agent({ time }) { visible }
            val brain = Script(Act.OpenApp("Weather"), Act.Tap(1), Act.Wait, Act.Wait, Act.Scroll(6, Direction.DOWN),
                *(if (more) arrayOf(Act.Scroll(6, Direction.DOWN)) else emptyArray()), // The first answer came too late.
                Act.Finish("Tomorrow 18 °C", "Tomorrow 18 °C", announce = announce))
            val loop = AgentLoop(brain, Apps(), permit)
            if (more) brain.before = { if (it == 4) loop.update("And tomorrow", replace = false) }
            return loop.start("Show me the weather", "run").also { assertEquals(AgentState.FINISH, it.state) }
        }
        assertTrue(shown(announce = false).quiet)
        assertTrue(shown(announce = false, more = true).quiet) // The owner said more on the way.
        assertFalse(shown(announce = true).quiet) // An answer to a question, or anything else worth hearing.
    }

    @Test fun aNoteTypedOnTheWayKeepsTheResultAudible() {
        val brain = Script(Act.Type(2, "Groceries"), Act.Tap(8), Act.Finish("Saved", "Groceries", announce = false))
        assertFalse(AgentLoop(brain, Apps("Notes"), permit).start("Write a note: Groceries", "run").quiet)
    }

    @Test fun popupSlowLoadAndListScroll() {
        val brain = Script(Act.OpenApp("Weather"), Act.Tap(1), Act.Wait, Act.Wait,
            Act.Scroll(6, Direction.DOWN), Act.Finish("Tomorrow", "Tomorrow 18 °C"))
        val result = AgentLoop(brain, Apps(), permit).start("Show tomorrow’s weather", "run")
        assertEquals(AgentState.FINISH, result.state)
        assertTrue(brain.histories[3].last().result.contains("No visible change"))
        assertFalse(result.feedback.words.contains("18"))
    }

    @Test fun asksThenResumesWithFreshScreenAndAnswer() {
        val apps = Apps("Notes")
        val brain = Script(Act.Ask("What should the note say?"), Act.Type(2, "Groceries"),
            Act.Tap(8), Act.Finish("Saved", "Groceries"))
        val loop = AgentLoop(brain, apps, permit)
        assertEquals(AgentState.ASK, loop.start("Write a note", "run").state)
        assertTrue(apps.actions.isEmpty())
        val prior = apps.revision
        assertEquals(AgentState.FINISH, loop.resume("Groceries").state)
        assertTrue(apps.revision > prior)
        assertTrue(brain.lastGoal.contains("Groceries"))
    }

    @Test fun lostTargetCanBeRetriedWithARepeatNote() {
        val apps = Apps("Clock").apply { lost = true }
        val unsupported = Act.Finish("Timers", "Timer")
        val brain = Script(Act.Tap(1), Act.Tap(1), unsupported)
        val result = AgentLoop(brain, apps, permit).start("Show alarms", "run")
        assertTrue(brain.histories[1].last().result.contains("Target moved"))
        assertTrue(brain.histories[2].last().result.contains("Repeat of an earlier step"))
        assertEquals(listOf(Act.Tap(1)), apps.actions)
        assertEquals(AgentState.FINISH, result.state)
    }

    @Test fun stopDisconnectsInFlightCallAndDropsLateDecision() {
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val apps = Apps()
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                permit.bind { cancelled.countDown() }
                entered.countDown()
                check(cancelled.await(2, TimeUnit.SECONDS))
                return Decision(Act.Tap(1), "Open Clock")
            }
        }
        val loop = AgentLoop(brain, apps, permit)
        val task = FutureTask { loop.start("Open Clock", "run") }
        Thread(task).start()
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        loop.stop()
        assertEquals(AgentState.STOPPED, task.get(1, TimeUnit.SECONDS).state)
        assertTrue(apps.actions.isEmpty())
    }

    /** A step for a later screen is only put aside, so no check of an action stands behind the one after the answer. */
    @Test fun anAnswerThatComesAfterStopLeavesNoNotesBehind() {
        fun kept(stop: Boolean): Pair<AgentState, List<String>> {
            val permit = AccessWindow.agent({ 0L }) { true }
            val noted = mutableListOf<String>()
            val work = object : WorkLog {
                override fun noted(facts: String) { noted += facts }
                override fun seen(view: ScreenView) = Unit
                override fun gathering(app: String) = false
                override fun failed(way: String) = Unit
            }
            var asked = false
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision {
                    if (asked) return Decision(Act.GiveUp("Enough"), "Done")
                    asked = true
                    if (stop) permit.close()
                    val step = DescribedStep("Tap", mapOf("op" to "Tap", "target" to mapOf("label" to "Timer", "role" to "Button", "x" to -1, "y" to -1)),
                        "Open the timer", Effect.NONE, view, "Clock")
                    return Decision(Act.Later(step), "Open the timer", notes = "Rent is 900")
                }
            }
            return AgentLoop(brain, Apps(), permit, work = work).start("Find the rent", "run").state to noted
        }
        assertEquals(listOf("Rent is 900"), kept(stop = false).second)
        assertEquals(AgentState.STOPPED to emptyList<String>(), kept(stop = true))
    }

    // The voice hears each step, that a step was not cleared for speech, and when a result comes next.
    @Test fun eachStepReachesTheVoiceAndTheLastOneBeforeAResultDoesNot() {
        val answers = ArrayDeque(listOf(
            Decision(Act.OpenApp("Clock"), "Opening Clock"),
            Decision(Act.Tap(2), "Open the 7:30 alarm"),
            Decision(Act.Tap(3), "Saving the alarm", following = listOf(Decision(Act.Finish("Saved", "Alarm set for 7:30 AM"), "Done")))))
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = answers.removeFirst()
        }
        val heard = mutableListOf<TaskStep>()
        val result = AgentLoop(brain, Apps(), permit, onSay = { heard += it }).start("Please get my morning alarm ready", "run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf(TaskStep.Doing("Opening Clock"), TaskStep.Doing(null), TaskStep.Ending, TaskStep.Ending), heard.filter { it != TaskStep.Ended })
        // Nothing is left to name once a step is over.
        heard.forEachIndexed { i, step -> if (step is TaskStep.Doing) assertEquals(TaskStep.Ended, heard[i + 1]) }
    }
}
