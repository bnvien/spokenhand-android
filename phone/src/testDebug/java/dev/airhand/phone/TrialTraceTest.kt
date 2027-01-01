package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class TrialTraceTest {
    private val view = ScreenView("lab", "Chat", listOf(
        ScreenItem(1, "button", "Open"),
        ScreenItem(2, "field", hint = "Reply"),
        ScreenItem(3, "field", "sensitive", secret = true)))
    private val first = Decision(Act.Tap(1), "Open chat")
    private val second = Decision(Act.Type(2, "Test body"), "Enter reply")

    @Test fun forwardsCheckedPreviewBeforeReplyAndKeepsItsMeasurementsOnce() {
        val trace = TrialTrace()
        val events = mutableListOf<String>()
        val receiver = object : BrainProgress {
            override fun note(note: String) { events.add(note) }
            override fun first(step: Decision) {
                events.add("acted")
                trace.performed(step.act, Done.Changed(view), 40, 150)
            }
        }
        val stream = trace.progress(view, receiver, { 250 }) { events.add("checked") }
        stream.note("opening")
        stream.first(first)
        assertEquals(listOf("opening", "checked", "acted"), events)
        trace.proposal(view, listOf(first.copy(act = Act.Tap(1)), second), 800, mapOf("step" to 250L))
        trace.performed(second.act, Done.Unchanged(view), 10, 90)
        val rows = trace.finish("Stopped")
        assertEquals(listOf(250L, 0L), rows.map { it["decide_ms"] })
        assertEquals(listOf(40L, 10L), rows.map { it["act_ms"] })
        assertEquals(listOf(150L, 90L), rows.map { it["settle_ms"] })
        assertEquals(listOf(mapOf("step" to 250L), null), rows.map { it["call"] })
        assertEquals("Changed in Chat", rows.first()["result"])
    }

    @Test fun blockedPreviewNeverReachesReceiverAndDeclinedPreviewCanRunLater() {
        val trace = TrialTrace()
        var count = 0
        val receiver = object : BrainProgress {
            override fun note(note: String) = Unit
            override fun first(step: Decision) { count++ }
        }
        val blocked = trace.progress(view, receiver, { 20 }) { error("unsafe") }
        blocked.first(first)
        assertEquals(0, count)
        assertSame(BrainProgress.Silent, trace.progress(view, BrainProgress.Silent, { 20 }) {})
        trace.progress(view, receiver, { 20 }) {}.first(first)
        assertEquals(1, count)
        trace.proposal(view, listOf(first), 100)
        trace.performed(first.act, Done.Changed(view), 32, 5)
        val row = trace.finish("Stopped").single()
        assertEquals(100L, row["decide_ms"])
        assertEquals(32L, row["act_ms"])
    }

    @Test fun recordsIndividualActionsButChargesDecisionTimeOnce() {
        val t = TrialTrace()
        t.proposal(view, listOf(first, second), 831)
        t.performed(first.act, Done.Changed(view), 50, 300)
        t.performed(second.act, Done.Unchanged(view), 12, 10)
        val rows = t.finish("Stopped")
        assertEquals(listOf(831L, 0L), rows.map { it["decide_ms"] })
        assertEquals(listOf(50L, 12L), rows.map { it["act_ms"] })
        assertEquals(listOf(300L, 10L), rows.map { it["settle_ms"] })
        assertEquals(listOf("Open", "Reply"), rows.map { it["target"] })
        assertEquals("Unchanged in Chat", rows.last()["result"])
        assertFalse(rows.toString().contains("Test body"))
    }

    @Test fun windowMotionAfterTwoMatchingReadsIsVisibleAsTimesOnly() {
        val base = 5000L
        val clock = SettleTimes(base)
        val before = ScreenReader.signature(view)
        val firstView = view.copy(items = listOf(ScreenItem(1, "button", "private label",
            area = listOf(0, 400, 100, 460), tappable = true)))
        val moved = firstView.copy(items = listOf(firstView.items.single().copy(area = listOf(0, 200, 100, 260))))
        clock.at(SettleTimes.Mark.BEGIN, base + 10)
        clock.at(SettleTimes.Mark.WINDOW, base + 130)
        PhoneHands.recordRead(clock, base + 140, base + 177, firstView, null, before)
        PhoneHands.recordRead(clock, base + 287, base + 324, firstView, firstView, before)
        clock.at(SettleTimes.Mark.WINDOW_GUARD, base + 324)
        clock.at(SettleTimes.Mark.WINDOW, base + 329)
        PhoneHands.recordRead(clock, base + 434, base + 471, moved, firstView, before)
        PhoneHands.recordRead(clock, base + 581, base + 618, moved, moved, before)
        clock.at(SettleTimes.Mark.STABLE, base + 618)
        val trace = TrialTrace()
        trace.proposal(view, listOf(first, second), 1)
        trace.performed(first.act, Done.Changed(moved), 10, 608, clock.snapshot())
        // A late callback cannot change a recorded step or spill into the next one.
        clock.at(SettleTimes.Mark.WINDOW, base + 650)
        trace.performed(second.act, Done.Unchanged(view), 10, 90)
        val rows = trace.finish("Stop")
        val ends = listOf(177L, 324L, 471L, 618L)
        assertEquals(mapOf("begin" to listOf(10L), "window" to listOf(130L, 329L),
            "read" to listOf(140L, 287L, 434L, 581L), "end" to ends, "actionable" to ends,
            "repeat" to listOf(324L, 618L), "moved" to listOf(471L),
            "window_guard" to listOf(324L), "stable" to listOf(618L)), rows.first()["settle_marks"])
        assertFalse("settle_marks" in rows.last())
        assertFalse(rows.toString().contains("private label"))
    }

    @Test fun emptyOriginalAndTextOnlyChangesAreDistinctAndEventsAreBounded() {
        val clock = SettleTimes(1000)
        clock.at(SettleTimes.Mark.CLICK, 999)
        val before = ScreenReader.signature(view)
        PhoneHands.recordRead(clock, 1010, 1020, null, null, before)
        PhoneHands.recordRead(clock, 1030, 1040, view, null, before)
        val changed = view.copy(items = view.items.map { it.copy(text = "new") })
        PhoneHands.recordRead(clock, 1050, 1060, changed, view, before)
        repeat(200) { clock.at(SettleTimes.Mark.CONTENT, 1100L + it) }
        val marks = clock.snapshot()
        assertEquals(listOf(20L), marks["empty"])
        assertEquals(listOf(40L), marks["original"])
        assertEquals(96, marks.getValue("content").size)
        assertEquals(listOf(196L), marks["truncated"])
        assertFalse(marks.keys.any { it in listOf("repeat", "moved", "click") })
    }

    @Test fun callMarksBelongToTheStepThatAskedTheModel() {
        val t = TrialTrace()
        t.proposal(view, listOf(first, second), 831, mapOf("key" to 20L))
        t.failed(500, "Limit", mapOf("key" to 30L))
        t.failed(1, "Offline")
        val rows = t.finish("Stopped")
        assertEquals(listOf(mapOf("key" to 20L), null, mapOf("key" to 30L), null), rows.map { it["call"] })
    }

    @Test fun reportsRefusalCancellationAndDecisionFailure() {
        val t = TrialTrace()
        t.proposal(view, listOf(first, second), 10)
        t.performed(first.act, Done.Refused("Moved"), 0, 0)
        t.closeBatch(listOf(Turn(second, "Skipped")))
        t.failed(500, "Limit")
        val rows = t.finish("Stopped")
        assertEquals(listOf("Refused: Moved", "Skipped", "Limit"), rows.map { it["result"] })
    }

    @Test fun doesNotBorrowResultsFromEarlierIdenticalProposals() {
        val trace = TrialTrace()
        trace.proposal(view, listOf(first, second), 12)
        trace.closeBatch(listOf(Turn(first.copy(act = Act.Tap(1)), "Earlier result")))
        trace.proposal(view, listOf(first, second), 10)
        val rows = trace.finish("Stopped")
        assertEquals(listOf("Not dispatched", "Not dispatched", "Stopped", "Not dispatched"),
            rows.map { it["result"] })
    }

    @Test fun redactsSecretAndShowsTerminalReason() {
        val t = TrialTrace()
        t.proposal(view, listOf(Decision(Act.Tap(3), "Select")), 1)
        val row = t.finish("Trial blocked").single()
        assertEquals("[private]", row["target"])
        assertEquals("Trial blocked", row["result"])
    }
}
