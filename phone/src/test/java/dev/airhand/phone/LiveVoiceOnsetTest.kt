package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class LiveVoiceOnsetTest {
    private val frame = ShortArray(480) { 1000 }
    private val silence = ShortArray(480)
    private val detector = LiveVoiceOnset(24000)

    @Test fun transientIsIgnoredAndDoesNotPrimeTheNextBurst() {
        repeat(6) { assertFalse(detector.detect(frame, true)) }
        assertFalse(detector.detect(silence, true))
        repeat(8) { assertFalse(detector.detect(frame, true)) }
        assertTrue(detector.detect(frame, true))
        repeat(25) { assertFalse(detector.detect(frame, true)) }
    }

    @Test fun ordinaryLostCaptionHintStillFiresAt100Milliseconds() {
        repeat(4) { assertFalse(detector.detect(frame, false)) }
        assertTrue(detector.detect(frame, false))
        assertFalse(detector.detect(frame, false))
    }
}
