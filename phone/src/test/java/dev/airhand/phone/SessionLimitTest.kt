package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A main-thread handler stand-in: jobs run in time order when the clock moves. */
internal class FakeLater {
    var now = 0L
        private set
    private val jobs = mutableListOf<Pair<Long, () -> Unit>>()
    val pending get() = jobs.size

    fun later(ms: Long, job: () -> Unit) { jobs += (now + ms) to job }

    fun advanceTo(at: Long) {
        while (true) {
            val next = jobs.filter { it.first <= at }.minByOrNull { it.first } ?: break
            jobs.remove(next)
            now = next.first
            next.second()
        }
        now = at
    }
}

/** Past the length from Setup, two minutes of silence end a call and use never does. */
class SessionLimitTest {
    private val second = 1_000L
    private val minute = 60_000L
    private val clock = FakeLater()
    private val logs = mutableListOf<String>()
    private val warned = mutableListOf<Long>()
    private var endedAt = -1L
    private var busy = false
    private var stayed = 0

    private fun limit(minutes: Int) = SessionLimit(minutes, clock::later, { busy }, { assertEquals("This call ends in 30 seconds.", it); warned += clock.now },
        { assertEquals("Ends once", -1L, endedAt); endedAt = clock.now }, { stayed++ }, { logs += it })

    @Test fun aSilentCallEndsTwoMinutesAfterAnyLengthWithOneNotice() {
        for (length in listOf(1, 3, 15, 47, 120, 9999)) {
            warned.clear(); endedAt = -1
            val start = clock.now
            limit(length).start()
            clock.advanceTo(start + length * minute + 2 * minute - 1)
            assertEquals("$length", listOf(start + length * minute + 90 * second), warned)
            assertEquals("$length", -1L, endedAt)
            clock.advanceTo(start + (length + 2) * minute)
            assertEquals("$length", start + (length + 2) * minute, endedAt)
            assertEquals(0, clock.pending)
        }
    }

    @Test fun anyWholeNumberOfMinutesIsKept() {
        for (length in listOf(1, 7, 45, 120, 9999)) {
            assertEquals(length, SessionCap.typed("$length"))
            assertEquals(length, SessionCap.minutes(length))
            assertEquals(length, limit(length).minutes)
            assertTrue(SessionCap.most(length) > length * minute + SessionCap.QUIET_MS)
        }
        for (none in listOf("", " ", "0", "000", "-5", "2.5", "12345")) assertEquals(none, null, SessionCap.typed(none))
        assertEquals(15, SessionCap.minutes(0))
    }

    @Test fun aCallInUseGoesOnForTwoHoursWithoutANoticeAndEndsOnceItIsForgotten() {
        val limit = limit(15).apply { start() }
        // A word every 80 seconds: each begins the two minutes anew.
        while (clock.now < 120 * minute) { clock.advanceTo(clock.now + 80 * second); limit.used() }
        assertTrue(warned.isEmpty())
        assertEquals(-1L, endedAt)
        assertEquals("The wake lock is taken anew every minute", 105, stayed)
        val last = clock.now
        clock.advanceTo(last + 5 * minute)
        assertEquals(listOf(last + 90 * second), warned)
        assertEquals(last + 2 * minute, endedAt)
    }

    @Test fun aWordAfterTheNoticeKeepsTheCall() {
        val limit = limit(15).apply { start() }
        clock.advanceTo(16 * minute + 50 * second)
        assertEquals(1, warned.size)
        limit.used()
        clock.advanceTo(18 * minute + 49 * second)
        assertEquals(-1L, endedAt)
        assertEquals("A new silence, a new notice", 2, warned.size)
        clock.advanceTo(18 * minute + 50 * second)
        assertEquals(18 * minute + 50 * second, endedAt)
    }

    @Test fun aLongTaskAcrossTheLengthIsNeverCutAndTheSilenceBeginsBehindIt() {
        limit(15).start()
        clock.advanceTo(14 * minute)
        busy = true
        clock.advanceTo(40 * minute)
        assertTrue(warned.isEmpty())
        busy = false
        clock.advanceTo(42 * minute - 1)
        assertEquals(-1L, endedAt)
        clock.advanceTo(42 * minute)
        assertEquals(42 * minute, endedAt)
        assertEquals(listOf("Session cap: armed minutes=15", "Session cap: reached minutes=15 busy=true",
            "Session cap: end minutes=15 over_ms=${27 * minute}"), logs)
        for (line in logs) assertTrue(line, line.matches(Regex("""Session cap: [a-z]+( [a-z_]+=[0-9a-z]+)+""")))
    }

    @Test fun aCallEndedEarlierCancelsTheTimers() {
        // Before the length, and in the silence behind it.
        for (at in listOf(3 * minute, 16 * minute + 45 * second)) {
            val limit = limit(15).apply { start() }
            clock.advanceTo(clock.now + at)
            limit.close()
            clock.advanceTo(clock.now + 60 * minute)
            assertEquals(-1L, endedAt)
            assertEquals(0, clock.pending)
        }
    }
}
