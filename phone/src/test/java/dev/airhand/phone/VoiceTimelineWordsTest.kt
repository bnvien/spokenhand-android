package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** The voice timeline keeps its words only while the owner's readable copy is on, never a private request's. */
class VoiceTimelineWordsTest {
    private val seal = object : RecordSeal {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private var tick = 0L
    private fun recorder(copies: Boolean) = SessionRecorder(File("build/voice-words-test"), seal, { true }, "test",
        elapsed = { tick += 10; tick }, background = {}, diagnostic = {}).also {
        if (copies) it.copies.enable(1)
        it.savedNames = { listOf("Rowan Pike") }
    }

    @Suppress("UNCHECKED_CAST")
    private fun texts(rec: Recording, key: String) = (rec.json()[key] as List<Map<String, Any?>>).map { it["text"] as String }

    @Test fun withoutTheReadableCopyOnlyTimingsAndKindsAreKept() {
        val r = recorder(copies = false)
        val voice = checkNotNull(r.beginVoice("gpt-live-1.2", "planner"))
        voice.heard("What is the weather like", true)
        voice.event("said", "Sunny and mild.")
        assertEquals(listOf(""), texts(voice, "heard"))
        assertEquals(listOf(""), texts(voice, "events"))
    }

    @Test fun withTheReadableCopyWordsAreKeptExceptAPrivateRequestsAndSavedNames() {
        val r = recorder(copies = true)
        val voice = checkNotNull(r.beginVoice("gpt-live-1.2", "planner"))
        voice.heard("Hello there", true)
        voice.event("said", "Hi, what can I do?")
        voice.heard("Plan an outing with Rowan Pike", true)
        voice.event("phone_task", "Plan an outing with Rowan Pike")
        // The planner used a saved person: its record is discarded and the voice span goes quiet.
        val run = checkNotNull(r.begin(emptyMap(), "Plan an outing with Rowan Pike"))
        voice.heard("this afternoon", true)
        r.discard(run)
        voice.event("phone_follow_up", "this afternoon")
        voice.event("phone_task_outcome", "Done: the park, with Rowan Pike")
        voice.event("said", "I suggest the park.")
        voice.heard("Great, send it", true)
        voice.event("said", "Rowan Pike will love it.")
        assertEquals(listOf("Hello there", "", "", "Great, send it"), texts(voice, "heard"))
        assertEquals(listOf("Hi, what can I do?", "", "", "", "", "${SessionRecorder.SAVED_PERSON} will love it."),
            texts(voice, "events"))
    }
}
