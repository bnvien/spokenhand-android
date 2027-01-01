package dev.airhand.phone

import android.media.AudioFormat
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OutcomeSpeechTest {
    private val state = OutcomeSpeechState()

    @Test fun wordingUsesOnlyFixedOutcomes() {
        assertEquals(
            mapOf(
                FeedbackKind.SUCCESS to "Verified the unsent message draft.",
                FeedbackKind.ADDRESS to "I verified the street address. It's on your screen.",
                FeedbackKind.AGENT_VISIBLE to "The result is on screen.",
                FeedbackKind.AGENT_PAGE to "The page is open. SpokenHand cannot read it.",
                FeedbackKind.AGENT_POINT to "I marked it on the screen.",
                FeedbackKind.AGENT_ASK to "I need one detail. Check the screen.",
                FeedbackKind.AGENT_HANDOVER to "I stopped before the next action. Please check the screen.",
                FeedbackKind.AGENT_FAILED to "The task failed. Check the screen for details.",
                FeedbackKind.AGENT_UNVERIFIED to "I couldn’t finish that step. Check the screen.",
                FeedbackKind.SENT to "Sent.",
                FeedbackKind.SEND_STOPPED to "Not sent.",
                FeedbackKind.SEND_FAILED to "Not sent. Check the app before trying again.",
                FeedbackKind.SEND_PENDING to "Still sending. Check the app.",
                FeedbackKind.SEND_UNKNOWN to "I couldn’t confirm whether the message was sent. Check the app before trying again.",
                FeedbackKind.STOPPED to "Stopped.",
                FeedbackKind.UNCERTAIN to "The draft may already exist. Check Messages before trying again.",
                FeedbackKind.NETWORK to "Check your internet connection and try again.",
                FeedbackKind.LIMIT to "The request reached a usage limit.",
                FeedbackKind.CITY to "Which city? Add it to your request, then try again.",
                FeedbackKind.PLACE to "I couldn't confirm the place. Try the full name and city.",
                FeedbackKind.DETAILS to "I couldn't verify the street address. Check the place details in Maps.",
                FeedbackKind.CATEGORY to "I couldn't confirm a matching result. Try a specific place and city.",
                FeedbackKind.LOCATION to "Turn on location and allow Google Maps to use it, then try again.",
                FeedbackKind.RECIPIENT to "Choose a contact or enter one mobile number for the draft.",
                FeedbackKind.NUMBER to "I couldn't confirm the phone number in Messages. Check the conversation.",
                FeedbackKind.EXISTING to "There's already a draft. I left it untouched.",
                FeedbackKind.MESSAGES to "Check that Google Messages is ready and the conversation is empty.",
                FeedbackKind.PRIVATE to "Keep phone numbers, private addresses and secrets out of requests.",
                FeedbackKind.PRIVATE_PAGE to "This page asks for a password or code. SpokenHand stopped reading it.",
                FeedbackKind.UNPLACED_PAGE to "A field on this page holds text SpokenHand can't place, so it stopped reading it.",
                FeedbackKind.INTENT to "Do you want an address lookup or a draft text?",
                FeedbackKind.BODY to "What should the message say?",
                FeedbackKind.COMMAND to "I can look up a public address or prepare an unsent text. Ask without other actions.",
                FeedbackKind.SETUP to "Check your API key in SpokenHand setup.",
                FeedbackKind.FAILED to "I stopped. Check the instructions on your screen."
            ),
            FeedbackKind.entries.associateWith { it.words }
        )
    }

    @Test fun initializationTakesOnlyTheLatestReportOnce() {
        state.replace(FeedbackKind.FAILED, 100)
        val replaced = checkNotNull(state.current)
        state.replace(FeedbackKind.SUCCESS, 350)

        assertFalse(state.finish(replaced.id))
        val report = checkNotNull(state.take(500))
        assertEquals(FeedbackKind.SUCCESS, report.kind)
        assertNotEquals(replaced.id, report.id)
        assertNull(state.take(600))
    }

    @Test fun stopBeforeInitializationDiscardsPendingReport() {
        state.replace(FeedbackKind.SUCCESS, 100)
        state.clear()

        assertNull(state.take(500))
        assertNull(state.current)
    }

    @Test fun stopAfterQueueingRejectsCompletion() {
        state.replace(FeedbackKind.SUCCESS, 100)
        val report = checkNotNull(state.take(500))
        state.clear()

        assertFalse(state.finish(report.id))
        assertNull(state.take(800))
    }

    @Test fun staleOrDuplicateCallbackCannotFinishTheCurrentReport() {
        state.replace(FeedbackKind.SUCCESS, 100)
        val old = checkNotNull(state.take(300))
        state.replace(FeedbackKind.STOPPED, 500)
        val current = checkNotNull(state.take(600))

        assertFalse(state.finish(old.id))
        assertEquals(current, state.current)
        assertTrue(state.finish(current.id))
        assertFalse(state.finish(current.id))
        assertNull(state.current)
    }

    @Test fun initializationCannotQueueAnExpiredReport() {
        state.replace(FeedbackKind.SUCCESS, 100)
        val expires = checkNotNull(state.current).expires

        assertNull(state.take(expires))
        state.replace(FeedbackKind.FAILED, expires)
        assertEquals(FeedbackKind.FAILED, state.take(expires)?.kind)
    }

    @Test fun signedAndUnsignedPcmSilenceHaveDifferentRepresentations() {
        assertFalse(hasPcmSignal(AudioFormat.ENCODING_PCM_16BIT, byteArrayOf(0, 0)))
        assertTrue(hasPcmSignal(AudioFormat.ENCODING_PCM_16BIT, byteArrayOf(0, 1)))
        assertFalse(hasPcmSignal(AudioFormat.ENCODING_PCM_8BIT, byteArrayOf(-128, -128)))
        assertTrue(hasPcmSignal(AudioFormat.ENCODING_PCM_8BIT, byteArrayOf(-128, 0)))
        assertFalse(hasPcmSignal(AudioFormat.ENCODING_INVALID, byteArrayOf(0, 1)))
    }

    @Test fun floatingPointPcmDistinguishesSignedZeroFromSignal() {
        val samples = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())
        samples.putFloat(-0f).putFloat(0f)
        assertFalse(hasPcmSignal(AudioFormat.ENCODING_PCM_FLOAT, samples.array()))
        samples.putFloat(0, 0.25f)
        assertTrue(hasPcmSignal(AudioFormat.ENCODING_PCM_FLOAT, samples.array()))
    }
}
