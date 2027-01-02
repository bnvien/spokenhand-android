package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The lock around the last tap, once the owner has said yes. The clock, the icon and Android are stand-ins, the lock is the real one. */
class FinalGateTest {
    private val page = ScreenView("chat", "Chat", emptyList())

    private inner class Tap(private val kind: AgentGate.Kind = AgentGate.Kind.SEND) {
        var now = 0L
        /** Runs after the clock was read and before its value is used. */
        var clockRead: () -> Unit = {}
        var current = true
        var available = true
        val marks = mutableListOf<String>()
        private lateinit var ticket: FinalGate.Ticket
        fun frame(usable: Boolean = true, at: Long = now) = gate.stopFrame(ticket, usable, at)
        /** What the main thread does when it is asked for Stop. */
        var drawing: () -> Boolean = { frame(); true }
        var taps = 0
        /** On its way to Android, before its last check. */
        var onTheWay: () -> Unit = {}
        var took = true
        var comes: () -> Done = { Done.Changed(page) }
        val gate = FinalGate({ now.also { clockRead() } }, { ticket = it; drawing() }, timing = { marks += it })
        private val action = ActionFacts("Chat", kind, "Go", listOf("Mira"), listOf("See you at six"), emptyList())
        val asked = HeldStep(Decision(Act.Tap(1), "Doing it", Effect.COMMIT), action, page, "", "")
        fun run(yes: HeldStep? = asked, about: ActionFacts = action) = gate.run(yes, about, { current }, { available }) { allowed ->
            onTheWay()
            if (!allowed()) Done.Refused(Hands.CHANGED, untouched = true) else {
                taps++
                if (took) gate.dispatched()
                comes()
            }
        }
    }
    private fun Done.untouched() = this is Done.Refused && untouched

    private val stops = mapOf<String, Tap.() -> Unit>(
        "the icon, a touch, a hang-up or a dark screen" to { gate.interrupt() },
        "Stop by voice" to { gate.voiceStop() },
        "Stop typed" to { assertTrue(gate.typedStop("Stop")) },
        "other words typed" to { assertFalse(gate.typedStop("Open the calendar")) },
        "a new request" to { current = false },
        "no voice any more" to { available = false })

    @Test fun whateverStopsItBeforeAndroidHasItStopsItAndOnlyThatOne() {
        for ((how, stop) in stops) for (late in listOf(false, true)) with(Tap()) {
            if (late) onTheWay = { stop() } else { drawing = { frame(); stop(); true }; onTheWay = { throw AssertionError("$how: it does not even set out") } }
            assertTrue("$how $late", run().untouched())
            assertEquals("$how $late", 0, taps)
            assertNull("$how $late", gate.late)
            assertFalse("$how $late", gate.active)
            current = true
            available = true
            onTheWay = {}
            drawing = { frame(); true }
            assertTrue("$how $late: the next yes counts", run() is Done.Changed)
            assertEquals("$how $late", 1, taps)
        }
    }

    @Test fun aRequestOrACallThatIsOverDoesNotEvenAskForTheIcon() {
        for (end in listOf<Tap.() -> Unit>({ current = false }, { available = false })) with(Tap()) {
            var touched = false
            end()
            drawing = { touched = true; true }
            assertTrue(run().untouched())
            assertFalse(touched)
            assertEquals(0, taps)
        }
    }

    /** The main thread is busy, and the stop comes before it gets to the icon. */
    @Test fun aStopWhileTheMainThreadIsBusyWins() {
        for (voice in listOf(false, true)) with(Tap()) {
            val waiting = CountDownLatch(1)
            val goOn = CountDownLatch(1)
            drawing = { waiting.countDown(); goOn.await(5, TimeUnit.SECONDS).also { frame() } }
            lateinit var result: Done
            val worker = thread { result = run() }
            assertTrue(waiting.await(5, TimeUnit.SECONDS))
            if (voice) gate.voiceStop() else gate.interrupt()
            goOn.countDown()
            worker.join(5_000)
            assertFalse(worker.isAlive)
            assertTrue(result.untouched())
            assertEquals(0, taps)
        }
    }

    @Test fun withoutAnIconThatCanBePressedNothingIsTapped() {
        val none = mapOf<String, Tap.() -> Boolean>("no icon" to { frame(usable = false); false }, "it was not drawn in time" to { false }, "nobody knows whether it was" to { frame(); false }, "the keyboard is over it" to { frame(); frame(usable = false); true },
            "it cannot be drawn" to { error("no window") })
        for ((why, draw) in none) with(Tap()) {
            drawing = { draw() }
            assertEquals(why, Done.Refused(FinalGate.FAILED, untouched = true), run())
            assertEquals(why, 0, taps)
            assertFalse(why, gate.active)
        }
        with(Tap()) {
            onTheWay = { frame(usable = false) }
            assertTrue("It goes on the way", run().untouched())
            assertEquals(0, taps)
        }
    }

    /** The main thread draws while this one reads the clock: a frame that is newer than the time it read is the newest there can be. */
    @Test fun theIconWasDrawnLessThanHalfASecondAgo() {
        for ((age, went) in listOf(-1L to true, 0L to true, 499L to true, 500L to false, 9_000L to false)) with(Tap()) {
            now = 20_000
            onTheWay = { if (age < 0) clockRead = { clockRead = {}; frame(at = now - age) } else { frame(); now += age } }
            assertEquals("$age", went, run() is Done.Changed)
            assertEquals("$age", if (went) 1 else 0, taps)
        }
    }

    /** The icon goes because they stopped it. That is the reason to give, not the icon. */
    @Test fun aStopStaysAStopWhenTheIconGoesWithIt() = with(Tap()) {
        drawing = { frame(); gate.interrupt(); frame(usable = false); true }
        assertEquals(Done.Refused(FinalGate.INTERRUPTED, untouched = true), run())
    }

    /** A request that was replaced while its tap was on its way: what comes of it is nothing of the new one's. */
    @Test fun whatComesOfAnOldRequestIsNotToldAsTheNewOnes() {
        for (before in listOf(true, false)) with(Tap()) {
            if (before) onTheWay = { gate.newTask() } else comes = { gate.newTask(); Done.Changed(page) }
            assertTrue(run() is Done.Changed)
            assertEquals(1, taps)
            assertNull("$before", gate.late)
            assertFalse("$before", gate.unsent)
        }
    }

    @Test fun thereIsOneAtATimeAndAFaultLeavesTheWayFree() {
        with(Tap()) {
            onTheWay = { onTheWay = {}; assertEquals("A second one meanwhile", Done.Refused(FinalGate.INTERRUPTED, untouched = true), run()) }
            assertTrue(run() is Done.Changed)
            assertEquals(1, taps)
        }
        with(Tap()) {
            comes = { error("lost") }
            assertTrue(runCatching { run() }.isFailure)
            assertFalse(gate.active)
            comes = { Done.Changed(page) }
            assertTrue(run() is Done.Changed)
        }
    }

    /** A call that comes late belongs to the one before and can do nothing to this one. */
    @Test fun whatBelongsToAnEarlierOneChangesNothing() = with(Tap()) {
        val old = checkNotNull(gate.begin())
        gate.end(old)
        onTheWay = { now += 499; gate.stopFrame(old, true, now); now++; gate.end(old); old.interrupted = true }
        assertTrue("A frame of the old one is none", run().untouched())
        onTheWay = { gate.stopFrame(old, false, now); gate.end(old) }
        assertTrue(run() is Done.Changed)
        assertEquals(1, taps)
    }

    /** The pointer makes the icon let touches through. What was queued before or meanwhile must not do that over a final tap. */
    @Test fun anAimFromBeforeOrMeanwhileLeavesTheIconAlone() = with(Tap()) {
        val before = gate.aimToken()
        assertTrue(gate.allowsAim(before))
        var meanwhile: Any? = null
        onTheWay = { meanwhile = gate.aimToken(); assertFalse(gate.allowsAim(before)); assertFalse(gate.allowsAim(meanwhile)) }
        assertTrue(run() is Done.Changed)
        assertFalse(gate.allowsAim(before))
        assertFalse(gate.allowsAim(meanwhile))
        assertTrue(gate.allowsAim(gate.aimToken()))
    }

    /** New words of the owner's wait for the tap and are then a request. Stopped by hand they are none; a "stop" by voice leaves what is said behind it. */
    @Test fun wordsThatCameMeanwhileGoOnOnceBehindIt() {
        for ((stop, goOn) in listOf<Pair<(Tap.() -> Unit)?, Int>>(null to 1, stops.getValue("Stop by voice") to 1, stops.getValue("other words typed") to 0)) with(Tap()) {
            var went = 0
            assertFalse("Nothing to wait for", gate.afterAction { went++ })
            onTheWay = {
                assertTrue(gate.afterAction { assertFalse("It is over", gate.active); went++ })
                stop?.invoke(this)
                assertEquals(0, went)
            }
            run()
            assertEquals(goOn, went)
            onTheWay = {}
            run()
            assertEquals("Once", goOn, went)
        }
    }

    /** The look behind a tap takes a moment. A stop or a lock within it must not hear that nothing went out. */
    @Test fun fromTheMomentAndroidHasItItCountsAsOut() {
        for (kind in listOf(AgentGate.Kind.SEND, AgentGate.Kind.CALL, AgentGate.Kind.BUY)) with(Tap(kind)) {
            var calls = 0
            gate.onCallAccepted = { calls++ }
            onTheWay = { assertTrue(gate.unsent); assertNull(gate.late); assertEquals(0, calls) }
            comes = {
                assertFalse(gate.unsent)
                assertEquals(FinalGate.tooLate(kind, false), gate.late)
                assertEquals("At once, not when it has been seen", if (kind == AgentGate.Kind.CALL) 1 else 0, calls)
                gate.voiceStop()
                Done.Changed(page)
            }
            assertTrue("A stop behind it takes nothing back", run() is Done.Changed)
            assertEquals(FinalGate.tooLate(kind, true), gate.late)
            gate.stepBegins()
            assertEquals("Stopped. " + FinalGate.already(kind, true), gate.late)
            gate.newTask()
            assertNull(gate.late)
            assertFalse(gate.unsent)
            gate.stepBegins()
            assertNull(gate.late)
        }
    }

    @Test fun whatAndroidDidNotTakeDidNotGoOutAndAnUnclearOneMayHave() {
        with(Tap(AgentGate.Kind.CALL)) {
            gate.onCallAccepted = { fail("It was not taken") }
            took = false
            comes = { assertTrue(gate.unsent); Done.Refused(Hands.MISSING, untouched = true) }
            assertEquals(Done.Refused(Hands.MISSING, untouched = true), run())
            assertNull(gate.late)
            assertTrue(gate.unsent)
        }
        with(Tap()) {
            comes = { gate.interrupt(); Done.Refused(SessionActions.UNCERTAIN) }
            assertEquals(Done.Refused(SessionActions.UNCERTAIN), run())
            assertEquals(FinalGate.tooLate(AgentGate.Kind.SEND, false), gate.late)
        }
    }

    /** Two messages in one request: a stop before the second one must still say that the first is out. */
    @Test fun aSecondOneThatDoesNotGoOutTakesNothingFromTheFirst() {
        val first = "Stopped. " + FinalGate.already(AgentGate.Kind.SEND, true)
        for (stopped in listOf(true, false)) with(Tap()) {
            assertTrue(run() is Done.Changed)
            gate.stepBegins()
            if (stopped) onTheWay = { gate.voiceStop(); assertEquals(first, gate.late); assertTrue(gate.unsent) }
            else { took = false; comes = { Done.Refused(Hands.MISSING, untouched = true) } }
            assertTrue(run().untouched())
            assertEquals(first, gate.late)
            assertTrue(gate.unsent)
            onTheWay = {}; took = true; comes = { Done.Changed(page) }
            run()
            assertEquals(FinalGate.tooLate(AgentGate.Kind.SEND, true), gate.late)
            assertFalse(gate.unsent)
        }
    }

    @Test fun whatWasStoppedSaysSoAndWhatCouldNotBeAskedSaysWhy() {
        for ((how, stop) in stops) with(Tap()) {
            drawing = { frame(); stop(); true }
            assertEquals(how, if (how == "no voice any more") FinalGate.FAILED else FinalGate.INTERRUPTED, (run() as Done.Refused).reason)
        }
    }

    /** Nobody said yes, or it was about something else: the lock itself stays shut, whoever calls it. */
    @Test fun withoutAYesToThisVeryActionItStaysShut() = with(Tap()) {
        onTheWay = { throw AssertionError("Nobody said yes") }
        val action = ActionFacts("Chat", AgentGate.Kind.SEND, "Go", listOf("Mira"), listOf("See you at six"), emptyList())
        for (shut in listOf(run(yes = null), run(about = action.copy(recipientOrItem = listOf("Ben"))), run(about = action.copy(content = listOf("See you at nine"))),
            run(about = action.copy(amount = listOf("$5"))), run(about = action.copy(attachments = listOf("plan.pdf"))), run(about = action.copy(kind = AgentGate.Kind.POST)))) {
            assertEquals(Done.Refused(FinalGate.LAST_TAP, untouched = true), shut)
            assertFalse(gate.active)
        }
        assertEquals(0, taps)
    }

    /** The worker was told to end while it waited for the icon. It stays told. */
    @Test fun anEndedWorkerStaysEnded() = with(Tap()) {
        drawing = { throw InterruptedException() }
        assertTrue(run().untouched())
        assertTrue(Thread.interrupted())
        assertEquals(0, taps)
    }
}
