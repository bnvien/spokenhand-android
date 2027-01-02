package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Lab 5586: a Stop recognised while a microphone frame arrived froze the probe. The recogniser reports a
 *  Stop while holding its listener and then takes the ticket; the microphone must never hold the ticket while it
 *  waits for that listener. */
class StopLockOrderTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    /** Like AndroidStopListener: audio() and the recogniser's callbacks share the listener's lock. */
    private class LockingListener : StopListener {
        override val available = true
        @Synchronized override fun audio(samples: ShortArray, rate: Int) = Unit
        override fun unavailable(cause: String) = Unit
        override fun close() = Unit
    }

    @Test fun aStopReportedWhileAFrameArrivesNeitherFreezesNorIsLost() {
        val window = ReadbackWindow()
        val ticket = checkNotNull(window.begin())
        val listener = LockingListener()
        ticket.listener = listener
        val holding = CountDownLatch(1)
        val recogniser = Thread {
            synchronized(listener) {
                holding.countDown()
                // The microphone thread delivers a frame meanwhile.
                Thread.sleep(200)
                window.recognized(ticket, "recognizer")
            }
        }
        val microphone = Thread {
            holding.await()
            window.microphone(ShortArray(480), 24_000)
        }
        recogniser.isDaemon = true
        microphone.isDaemon = true
        recogniser.start()
        microphone.start()
        recogniser.join(3_000)
        microphone.join(3_000)
        assertFalse("recogniser thread froze", recogniser.isAlive)
        assertFalse("microphone thread froze", microphone.isAlive)
        assertTrue(ticket.recognized)
        assertTrue(ticket.interrupted)
    }

    @Test fun framesAfterReclaimFollowTheReplayedBacklog() {
        val window = ReadbackWindow()
        val ticket = checkNotNull(window.begin())
        val order = mutableListOf<String>()
        window.listen = { object : StopListener {
            override val available = true
            override fun audio(samples: ShortArray, rate: Int) { synchronized(order) { order += "live" } }
            override fun unavailable(cause: String) = Unit
            override fun replay(frames: List<ShortArray>, rate: Int) { synchronized(order) { order += "replay" + frames.size } }
            override fun close() = Unit
        } }
        window.lend(ticket)
        repeat(3) { window.microphone(ShortArray(480), 24_000) }
        window.reclaim(ticket)
        window.microphone(ShortArray(480), 24_000)
        assertEquals(listOf("replay3", "live"), order)
    }
}
