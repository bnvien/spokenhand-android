package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class LiveVoiceOnsetTest {
    private val frame = ShortArray(480) { 1000 }
    private val silence = ShortArray(480)
    private val detector = LiveVoiceOnset(24000)

    @Test fun ordinaryLostCaptionHintStillFiresAt100Milliseconds() {
        repeat(4) { assertFalse(detector.detect(frame)) }
        assertTrue(detector.detect(frame))
        assertFalse(detector.detect(frame))
    }
}
