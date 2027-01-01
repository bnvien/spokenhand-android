package dev.airhand.phone

import java.util.concurrent.ConcurrentLinkedQueue
import org.junit.Assert.*
import org.junit.Test

/** Mute stops listening only: the model and the Stop listener get silence, in time. */
class MutedMicTest {
    private class Device : VoiceAudio {
        var mic: ((ShortArray) -> Unit)? = null
        var starts = 0
        var closed = false
        override val rateHz = 24_000
        override fun startMic(samples: (ShortArray) -> Unit) { starts++; mic = samples }
        override fun stopMic() = Unit
        override fun play(samples: ShortArray) = Unit
        override fun flushPlayback() = Unit
        override fun close() { closed = true }
    }
    private val device = Device()
    private val heard = ConcurrentLinkedQueue<ShortArray>()
    private val mic = EarlyMic(device).apply { open(); startMic { heard += it } }
    private val speech = ShortArray(480) { 900 }
    private fun ms() = heard.sumOf { it.size } * 1_000L / 24_000

    @Test fun newCaptureCannotOvertakeTheSecondBufferedSecond() {
        val input = Device()
        val early = EarlyMic(input)
        early.open()
        val capture = checkNotNull(input.mic)
        repeat(100) { i -> capture(ShortArray(480) { if (i < 50) 1 else 2 }) }
        val first = java.util.concurrent.CountDownLatch(1)
        val delivered = java.util.concurrent.CountDownLatch(1)
        val sender = kotlin.concurrent.thread {
            if (first.await(2, java.util.concurrent.TimeUnit.SECONDS)) capture(ShortArray(480) { 3 })
            delivered.countDown()
        }
        early.startMic { frame ->
            heard += frame
            if (frame.first().toInt() == 1) {
                first.countDown()
                delivered.await(2, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
        sender.join()
        early.close()
        assertEquals(listOf(1, 2, 3), heard.map { it.first().toInt() })
    }

    // The nearest ordinary cases: a slow connect gives every sample once, and a mute or an end while it does ends the old words.
    @Test fun whatWasKeptArrivesOnceAndNothingOfItAfterAMuteOrTheEnd() {
        fun kept(during: EarlyMic.(Int) -> Unit): List<Int> {
            val input = Device()
            val early = EarlyMic(input)
            early.open()
            val capture = checkNotNull(input.mic)
            for (i in 1..125) capture(ShortArray(480) { i.toShort() })
            val got = java.util.Collections.synchronizedList(mutableListOf<Int>())
            var pieces = 0
            early.startMic { frame -> got += frame.toList().chunked(480).map { it.first().toInt() }; early.during(++pieces) }
            capture(ShortArray(480) { 126 })
            early.close()
            return got.toList()
        }
        assertEquals((1..126).toList(), kept { })
        assertEquals((1..50).toList(), kept { if (it == 1) mute(true) }.filter { it != 0 })
        assertEquals((1..50).toList(), kept { if (it == 1) stopMic() })
        assertEquals((1..50).toList(), kept { if (it == 1) close() })
    }

    @Test fun silenceKeepsTheClockWhileNothingSaidIsHeard() {
        val before = checkNotNull(device.mic)
        before(speech)
        assertEquals(20, ms())
        val began = System.nanoTime()
        mic.mute(true)
        // The device can still hand over a last frame.
        before(speech)
        Thread.sleep(400)
        val passed = (System.nanoTime() - began) / 1_000_000
        val silent = ms() - 20
        assertTrue("$silent of $passed ms", silent in passed - 150..passed + 20)
        assertTrue(heard.drop(1).all { frame -> frame.all { it == 0.toShort() } })
        mic.mute(false)
        assertEquals(2, device.starts)
        Thread.sleep(50)
        heard.clear()
        Thread.sleep(80)
        assertEquals("No silence beside the real microphone", 0, ms())
        checkNotNull(device.mic)(speech)
        assertEquals(20, ms())
    }

    @Test fun theSilenceEndsWithTheSession() {
        for (end in listOf(mic::stopMic, mic::close)) {
            mic.mute(false)
            mic.startMic { heard += it }
            mic.mute(true)
            Thread.sleep(80)
            assertTrue(ms() > 0)
            end()
            Thread.sleep(40)
            heard.clear()
            Thread.sleep(80)
            assertEquals(0, ms())
        }
        assertTrue(device.closed)
    }
}
