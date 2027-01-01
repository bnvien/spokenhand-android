package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Android's pace for pictures: a refusal for pace says nothing about the page, and every other refusal still does. */
class TaskFramesTest {
    private val layout = TaskFrames.Layout(100, 100, listOf(7 to listOf(0, 0, 100, 100)))
    private fun now() = System.nanoTime() / 1_000_000
    private fun picture(n: Int = 1) = TaskFrames.Picture(ByteArray(n) { 1 }, intArrayOf(n))
    private fun frames(continuous: Boolean = false, pace: (TaskFrames.Layout) -> Long = { 0L }, active: () -> Boolean = { true }, capture: (TaskFrames.Layout) -> TaskFrames.Picture?) =
        TaskFrames(continuous, active, pace, clock = ::now, capture = capture)

    @Test fun onlyAndroidsOwnPaceCountsAsTooSoon() {
        assertEquals(listOf(3), (-5..50).filter { ShotRefusal.of(it) == ShotRefusal.TOO_SOON })
        assertEquals(listOf(6), (-5..50).filter { ShotRefusal.of(it) == ShotRefusal.PROTECTED })
        // Internal, no access, wrong display, wrong window, and whatever Android adds later.
        for (error in listOf(1, 2, 4, 5, 7, 99)) assertEquals(ShotRefusal.FAILED, ShotRefusal.of(error))
    }

    @Test fun thePaceIsCountedFromTheRequestForEachWindow() {
        var at = 1_000L
        val pace = ShotPace { at }
        assertEquals(0L, pace.left(listOf(1, 2)))
        pace.asked(1)
        at += 100
        assertEquals(TaskFrames.INTERVAL - 100, pace.left(listOf(1, 2)))
        assertEquals(0L, pace.left(listOf(2)))
        pace.asked(2)
        assertEquals(TaskFrames.INTERVAL, pace.left(listOf(1, 2)))
        at += TaskFrames.INTERVAL
        assertEquals(0L, pace.left(listOf(1, 2)))
        // Android does not count a request it refused.
        pace.asked(1)
        pace.refused(1)
        assertEquals(0L, pace.left(listOf(1)))
        assertEquals(0L, pace.left(emptyList()))
    }

    @Test fun aPictureTakenTooSoonIsTakenAgainForTheSameLook() {
        var tries = 0
        val frames = frames { if (++tries < 3) throw TaskFrames.NotNow() else picture() }
        val began = now()
        val frame = frames.await(layout, 0L, now() + 2_000)
        assertNotNull(frame)
        assertEquals(3, tries)
        assertTrue(now() - began < 1_000)
    }

    @Test fun theLastPictureStaysWhileTheNextIsTooSoon() {
        var tries = 0
        val frames = frames(continuous = true) { if (++tries == 1) picture() else throw TaskFrames.NotNow() }
        val first = checkNotNull(frames.await(layout, 0L, now() + 1_000))
        Thread.sleep(TaskFrames.INTERVAL + 150)
        assertTrue(tries > 1)
        assertSame(first, frames.await(layout, 0L, now() + 50))
        // It is never passed off as a newer one.
        assertNull(frames.await(layout, now(), now() + 50))
        frames.clear()
        assertNull(frames.await(layout, 0L, now() + 50))
    }

    @Test fun anyOtherFailureStillTakesTheLastPictureAway() {
        var tries = 0
        val frames = frames(continuous = true) { if (++tries == 1) picture() else null }
        assertNotNull(frames.await(layout, 0L, now() + 1_000))
        Thread.sleep(TaskFrames.INTERVAL + 150)
        assertEquals(2, tries)
        assertNull(frames.await(layout, now() + 5_000, now() + 50))
    }

    @Test fun itStopsAskingInTheEnd() {
        var tries = 0
        val frames = frames { tries++; throw TaskFrames.NotNow() }
        assertNull(frames.await(layout, 0L, now() + 3_000))
        assertEquals(TaskFrames.MOST_AGAIN + 1, tries)
    }

    @Test fun aMovingPageIsPicturedOnceItRests() {
        val from = now()
        var taken = 0L
        val frames = TaskFrames(false, { true }, still = { from + 150 - now() }, clock = ::now) { taken = now(); picture() }
        assertNotNull(frames.await(layout, 0L, now() + 1_000))
        assertTrue("${taken - from}", taken - from in 150..230)
        // One that never rests is pictured all the same.
        val began = now()
        val restless = TaskFrames(false, { true }, still = { 40L }, clock = ::now) { taken = now(); picture() }
        assertNotNull(restless.await(layout, 0L, now() + 1_000))
        assertTrue("${taken - began}", taken - began in TaskFrames.RESTLESS..TaskFrames.RESTLESS + 120)
    }

    @Test fun aPageThatIsKnownNeverToRestIsNotWaitedFor() {
        var rests = false
        var taken = 0L
        val frames = TaskFrames(false, { true }, still = { if (rests) 0L else 40L }, clock = ::now) { taken = now(); picture() }
        fun waited(input: Boolean = false): Long {
            if (input) frames.afterInput(now())
            Thread.sleep(TaskFrames.INTERVAL + 60)
            val began = now()
            assertNotNull(frames.await(layout, began, began + 1_000))
            return taken - began
        }
        repeat(TaskFrames.NEVER_RESTS) { assertTrue(waited() >= TaskFrames.RESTLESS - 5) }
        assertTrue(waited() < 100)
        // After an input, or once it did rest, that is no longer known.
        assertTrue(waited(input = true) >= TaskFrames.RESTLESS - 5)
        repeat(2) { waited() }
        rests = true
        assertTrue(waited() < 100)
        rests = false
        assertTrue(waited() >= TaskFrames.RESTLESS - 5)
    }

    /** That one page never rests says nothing about the next, which may still show its loading picture. */
    @Test fun aNewWindowOrLayoutIsWaitedForAgain() {
        val others = listOf(layout.copy(windows = listOf(8 to listOf(0, 0, 100, 100))), layout.copy(windows = listOf(7 to listOf(0, 0, 50, 100))))
        for (other in others) for (cleared in listOf(true, false)) {
            var taken = 0L
            val frames = TaskFrames(false, { true }, still = { 40L }, clock = ::now) { taken = now(); picture() }
            fun waited(on: TaskFrames.Layout): Long {
                Thread.sleep(TaskFrames.INTERVAL + 60)
                val began = now()
                assertNotNull(frames.await(on, began, began + 1_000))
                return taken - began
            }
            repeat(TaskFrames.NEVER_RESTS) { waited(layout) }
            assertTrue(waited(layout) < 100)
            if (cleared) frames.clear()
            assertTrue(waited(other) >= TaskFrames.RESTLESS - 5)
        }
        // The time already waited for the page before does not count either.
        var taken = 0L
        val frames = TaskFrames(false, { true }, still = { 40L }, clock = ::now) { taken = now(); picture() }
        frames.follow(layout)
        Thread.sleep(150)
        val began = now()
        assertNotNull(frames.await(others[0], began, began + 1_000))
        assertTrue(taken - began >= TaskFrames.RESTLESS - 5)
    }

    @Test fun itWaitsForThePaceBeforeItAsks() {
        val asked = CopyOnWriteArrayList<Long>()
        val pace = ShotPace(::now)
        // The check before a picture takes a different time each time, as on the phone.
        val waits = listOf(120L, 10L, 80L, 5L)
        val frames = frames(continuous = true, pace = { pace.left(it.windows.map { w -> w.first }) }) {
            Thread.sleep(waits[asked.size % waits.size])
            pace.asked(7); asked += now()
            picture()
        }
        frames.follow(layout)
        val end = now() + 4_000
        while (asked.size < 4 && now() < end) Thread.sleep(10)
        frames.clear()
        assertTrue(asked.size >= 4)
        // Android refuses at 333 ms or less.
        assertTrue("$asked", asked.zipWithNext().all { (a, b) -> b - a > 333 })
    }
}
