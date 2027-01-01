package dev.airhand.phone

import android.speech.SpeechRecognizer
import org.junit.Assert.*
import org.junit.Test

class LocalSpeechTest {
    @Test fun transientFailuresAreBoundedAndAHealthyStartClearsBusyCount() {
        val retry = SpeechRetry()
        val busy = SpeechRecognizer.ERROR_RECOGNIZER_BUSY
        assertEquals(350L, retry.delay(busy))
        retry.ready()
        assertEquals(350L, retry.delay(busy))
        assertEquals(700L, retry.delay(busy))
        assertNull(retry.delay(busy))
        retry.delay(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(350L, retry.delay(busy))
        assertEquals(500L, retry.delay(SpeechRecognizer.ERROR_AUDIO))
        retry.ready()
        assertEquals(1000L, retry.delay(SpeechRecognizer.ERROR_SERVER_DISCONNECTED))
        assertNull(retry.delay(SpeechRecognizer.ERROR_CLIENT))
        retry.success()
        assertEquals(500L, retry.delay(SpeechRecognizer.ERROR_CLIENT))
        assertNull(retry.delay(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertNull(retry.delay(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
    }
}
