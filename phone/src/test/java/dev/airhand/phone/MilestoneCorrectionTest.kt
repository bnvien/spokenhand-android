package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class MilestoneCorrectionTest {
    private val permit = AccessWindow.agent({ 0L }) { true }
    private lateinit var loop: MilestoneLoop
    private val packets = mutableListOf<Map<String, Any?>>()
    private val reads = mutableListOf<String>()
    private val progress = mutableListOf<String>()
    private var onRead: (Int) -> Unit = {}
    private var onCall: (Int) -> Unit = {}
    private val rooms = object : MilestoneLoop.Sources {
        override fun index() = mapOf("small" to "Room", "large" to "Hall")
        override fun read(key: String): String {
            reads += key
            onRead(reads.size)
            return if (key == "small") "Seats 12" else "Seats 30"
        }
    }

    private fun read(key: String) =
        """{"action":"read","milestones":[{"source":"$key","purpose":"Capacity"}],"answer":""}"""
    private fun draft(text: String) = """{"action":"draft","milestones":[],"answer":"$text"}"""
    private fun run(vararg replies: String): MilestoneLoop.Result {
        loop = MilestoneLoop(rooms, { input ->
            packets += checkNotNull(EngineJson.read(input))
            onCall(packets.size)
            replies[packets.lastIndex]
        }, permit, progress::add)
        assertFalse(loop.correct("Too soon"))
        return loop.run("Find space for ten")
    }

    @Test fun editFromAnotherThreadDuringPlanningDiscardsEvenMalformedLateReply() {
        onCall = { if (it == 2) {
            val task = FutureTask { loop.correct("Actually twenty") }
            Thread(task).start()
            assertTrue(task.get(2, TimeUnit.SECONDS))
        } }
        val result = run(read("small"), "bad", read("large"), draft("Hall"))
        assertEquals("Hall", result.text)
        assertEquals(12L, (packets[2]["calls_left"] as Number).toLong())
        assertEquals(listOf("Actually twenty"), packets[2]["user_updates"])
        assertEquals(mapOf("small" to "Seats 12"), packets[2]["untrusted_evidence"])
        assertEquals(listOf("small", "large", "small", "large"), reads)
        assertFalse(loop.correct("Too late"))
    }

    @Test fun answerInFlightIsDiscardedAndLatestEditWins() {
        onCall = { if (it == 2) {
            assertTrue(loop.correct("Make it 40"))
            assertTrue(loop.correct("Actually 25"))
        } }
        val result = run(read("small"), draft("Old"), read("large"), draft("Hall"))
        assertEquals("Hall", result.text)
        assertEquals(listOf("Make it 40", "Actually 25"), packets.last()["user_updates"])
        assertTrue(packets.drop(2).none { "Old" in it.toString() })
        assertEquals(0, result.revisions)
        assertTrue(progress.none { "Old" in it })
    }

    @Test fun editDuringLastRecheckInvalidatesPendingDraft() {
        onRead = { if (it == 2) assertTrue(loop.correct("Make it 11")) }
        assertEquals("For 11", run(read("small"), draft("Old"), draft("For 11")).text)
        assertEquals(3, reads.size)
    }

    @Test fun staleReadDoesNotDispatch() {
        onCall = { if (it == 1) assertTrue(loop.correct("Make it 24")) }
        assertEquals("Hall", run(read("small"), read("large"), draft("Hall")).text)
        assertFalse("small" in reads)
    }

    @Test fun excessCorrectionsCannotReleaseOldAnswer() {
        onCall = { if (it == 2) {
            assertTrue(loop.correct("20"))
            assertTrue(loop.correct("24"))
            assertFalse(loop.correct("30"))
        } }
        assertEquals(MilestoneLoop.State.STOPPED, run(read("small"), draft("Old")).state)
    }

    @Test fun stopPreventsCorrectionFromReopeningRequest() {
        onCall = { permit.close(); assertFalse(loop.correct("Continue")) }
        assertEquals(MilestoneLoop.State.STOPPED, run(read("small")).state)
        assertTrue(reads.isEmpty())
    }
}
