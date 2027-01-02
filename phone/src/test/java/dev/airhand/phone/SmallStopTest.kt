package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** The second listener for a spoken stop: its sound bands, its judgement and its place behind the present way. */
class SmallStopTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    /** Says, look by look, what it was told to. One look is eight frames. */
    private class Script(private vararg val looks: Pair<String, Int?>) : StopSounds {
        var closed = false
        private var at = 0
        override fun next(frames: Array<FloatArray>): StopSounds.Heard {
            val (text, stop) = looks.getOrElse(at) { "" to null }
            val pieces = text.split(' ').filter { it.isNotEmpty() }.mapIndexed { i, word -> StopSounds.Piece(if (word.startsWith("+")) word.drop(1) else StopEar.BLANK + word, at * 8 + i) }
            at++
            return StopSounds.Heard(pieces, List(8) { "stop" to if (it == stop) 0.99f else 0.01f })
        }
        override fun close() { closed = true }
    }
    private fun ear(warning: String, vararg looks: Pair<String, Int?>): Int? {
        val ear = StopEar(Script(*looks), { SpokenStop.heard(it, warning, begun = true) }, SpokenStop.within(warning))
        val look = FloatArray(StopEar.STEP * SoundBands.HOP)
        ear.hear(FloatArray(2_200))
        for (i in looks.indices) if (ear.hear(look) != null) return i
        return null
    }

    @Test fun theBandsAreThoseTheRecogniserWasTaught() {
        val sound = FloatArray(4_000) { val t = it / 16_000.0; (0.3 * sin(2 * PI * 440 * t) + if (t > .1) 0.1 * sin(2 * PI * 3_000 * t) else 0.0).toFloat() }
        val bands = SoundBands()
        sound.toList().chunked(333).forEach { bands.add(it.toFloatArray()) }
        val all = generateSequence { bands.next() }.toList()
        val wanted = mapOf(0 to listOf(-5.645, -0.978, 0.335, -3.613, -5.584, -8.704), 1 to listOf(-12.725, -5.847, -3.524), 5 to listOf(-12.036, -5.843, -3.527),
            12 to listOf(-12.64, -5.846, -3.524), 20 to listOf(-12.059, -5.843, -3.526))
        for ((frame, values) in wanted) for ((i, value) in values.withIndex())
            assertEquals("$frame/$i", value, all[frame][listOf(0, 10, 17, 40, 66, 79)[i]].toDouble(), 0.05)
    }

    @Test fun aStopIsHeardAsWrittenOrBySound() {
        assertEquals(1, ear("Calling Dana.", "CALLING DANA" to null, "STOP" to null))
        // The recogniser wrote another word, or none.
        assertEquals(2, ear("Calling Dana.", "CALLING DANA" to null, "STEP" to null, "" to 1))
        assertEquals(1, ear("Calling Dana.", "CALLING DANA" to null, "" to 5))
        assertNull(ear("Calling Dana.", "CALLING DANA" to null, "STEP" to null, "" to null))
    }

    @Test fun whatIsNoStopStaysNone() {
        assertNull(ear("Calling Dana.", "CALLING DANA" to null, "DON +'T" to null, "STUFF" to 7, "" to null))
        assertNull(ear("Sending a message to Tom. I'll stop by at six.", "SENDING A MESSAGE TO TOM" to null, "ILES STOP" to 3, "BY AT" to null, "SIX" to null))
        assertNull(ear("Calling Mr. Stopford.", "CALLING MR" to null, "STOP" to 6, "+FORD" to null, "" to null))
    }

    @Test fun aStopOverSuchAWarningStillCounts() {
        assertNotNull(ear("Calling Mr. Stopford.", "CALLING MR" to null, "STOPFORD" to 6, "" to null, "STOP" to null, "" to null))
        assertNotNull(ear("Sending a message to Tom. I'll stop by at six.", "SENDING A MESSAGE TO TOM" to null, "NO STOP" to null, "" to null))
    }

    @Test fun aPauseEndsWhatWasSaidBefore() {
        // "No, don't!" and, more than a moment later, "Stop!", written or by sound alone.
        assertNotNull(ear("Calling Dana.", "NO DON +'T" to null, "" to null, "" to null, "" to null, "STOP" to null))
        assertNotNull(ear("Calling Dana.", "NO DON +'T" to null, "" to null, "" to null, "" to null, "" to 6))
        // Without the pause it is none.
        assertNull(ear("Calling Dana.", "NO DON +'T" to null, "STOP" to null, "" to null))
    }

    private fun wait(what: () -> Boolean) { val end = System.nanoTime() + 3_000_000_000; while (!what() && System.nanoTime() < end) Thread.sleep(5) }

    @Test fun whateverOneOfTheTwoHearsStops() {
        val window = ReadbackWindow()
        val ticket = checkNotNull(window.begin())
        ticket.said = "Calling Dana."
        val script = Script("" to 4)
        // The present listener is lent to the warning and hears nothing.
        window.lend(ticket)
        ticket.second = SmallStopListener(window, ticket, { 0 }) { listOf(StopEar(script, window::hearsStop)) }
        repeat(40) { window.microphone(ShortArray(480) { 900 }, 24_000) }
        wait { script.closed }
        assertTrue(ticket.recognized)
        assertTrue(script.closed)
    }

    @Test fun whatItCostIsLoggedOnceWithoutAWord() {
        val window = ReadbackWindow()
        val ticket = checkNotNull(window.begin())
        ticket.said = "Calling Dana."
        val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
        ticket.timing = { lines += it }
        val second = SmallStopListener(window, ticket, { 0 }) { listOf(StopEar(Script("DANA" to null, "HELLO" to null), { false })) }
        ticket.second = second
        repeat(60) { window.microphone(ShortArray(480) { 900 }, 24_000) }
        wait { !second.pending }
        second.close()
        wait { lines.any { "small_ear_cost" in it } }
        val line = lines.single { "small_ear_cost" in it }
        assertTrue(line, Regex("""small_ear_cost looks=\d+ streams=1 look_ms=[\d.]+ p90_ms=[\d.]+ max_ms=[\d.]+ ready_ms=\d+ lag_max_ms=\d+ lag_end_ms=\d+""").matches(line))
    }

    @Test fun withoutItEverythingGoesOnAsBefore() {
        for (ears in listOf<() -> List<StopEar>>({ emptyList() }, { error("no model") })) {
            val window = ReadbackWindow()
            val ticket = checkNotNull(window.begin())
            val second = SmallStopListener(window, ticket, { 0 }, ears)
            ticket.second = second
            wait { !second.available }
            window.microphone(ShortArray(480) { 9_000 }, 24_000)
            assertFalse(second.pending)
            assertFalse(ticket.interrupted)
            assertTrue(window.owns(ticket))
        }
    }

    @Test fun aLaterSoundNeverHidesAWordThatIsNotJudgedYet() {
        for (said in listOf("Calling Dana.", "Calling Mr. Stopford.")) {
            var time = 0L
            val window = ReadbackWindow()
            val ticket = checkNotNull(window.begin())
            ticket.said = said
            ticket.stopWindow = 1_000L..2_500L
            val gate = java.util.concurrent.CountDownLatch(1)
            val second = SmallStopListener(window, ticket, { time }) { gate.await(); listOf(StopEar(Script(), { false })) }
            fun sound(from: Long, to: Long, level: Int) { for (at in from until to step 20) { time = at; second.audio(ShortArray(480) { if (it % 2 == 0) level.toShort() else (-level).toShort() }, 24_000) } }
            sound(0, 2_300, 20)
            sound(2_300, 2_480, 3_000)
            // The window is over, and a door slams.
            sound(2_480, 2_840, 20)
            sound(2_840, 2_900, 3_000)
            assertTrue(said, second.pending)
            // Checked later where the ear waits for what follows the word.
            sound(2_900, 3_400, 20)
            gate.countDown()
            if (SpokenStop.within(said)) { Thread.sleep(200); assertTrue(said, second.pending) } else { wait { !second.pending }; assertFalse(said, second.pending) }
            second.close()
        }
    }

    @Test fun onlySpeechThatBeganInTimeIsWaitedFor() {
        var time = 0L
        val window = ReadbackWindow()
        val ticket = checkNotNull(window.begin())
        ticket.stopWindow = 1_000L..2_500L
        val second = SmallStopListener(window, ticket, { time }) { listOf(StopEar(Script(), { false })) }
        fun sound(from: Long, to: Long, level: Int) { for (at in from until to step 20) { time = at; second.audio(ShortArray(480) { if (it % 2 == 0) level.toShort() else (-level).toShort() }, 24_000) } }
        sound(0, 2_300, 20)
        assertFalse(second.pending)
        sound(2_300, 2_600, 3_000)
        assertTrue(second.pending)
        // Checked once enough sound after the word has gone through.
        sound(2_600, 3_200, 20)
        wait { !second.pending }
        assertFalse(second.pending)
        sound(3_200, 3_300, 3_000)
        assertFalse(second.pending)
        second.close()
    }
}
