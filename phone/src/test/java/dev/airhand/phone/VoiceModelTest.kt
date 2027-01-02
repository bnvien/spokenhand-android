package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** GPT Live 1.2 is the only voice model. Whatever a phone has stored, a call starts with it and with a voice it has. */
class VoiceModelTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    @Test fun everyStoredModelAndNoneStartsWithLive() {
        for (stored in listOf("gpt-realtime-2.1", null, "", "android", "gpt-live-1.1", "gpt-live-1.2", "unknown")) {
            val model = VoiceAgents.stored(stored)
            assertEquals("$stored", "gpt-live-1.2", model)
            for (voice in listOf(null, "marin", "cedar", "gone")) {
                val used = VoiceAgents.storedVoice(model, voice)
                assertTrue("$stored $voice", used in VoiceAgents.voices(model))
                assertEquals(if (voice == "cedar") "cedar" else "marin", used)
            }
        }
    }

    // Change this only together with a change of what Live is told.
    @Test fun aCallStartsWithTheSameBytesAsBefore() {
        fun hash(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("7195069e0384a95ebff3cb9a01e23ca1f07f71fe19612d5ad5265881dbcc1605", hash(LiveVoiceWire(24_000).start()))
        assertEquals("c3331b1900c3e9dbec7d74aa7ddefeb9bcd41e474eebec661c60b7b39435deac", hash(LiveVoiceWire(16_000).start("cedar", "\nThe owner likes tea.", "high")))
    }

    @Test fun theAppReadsWhatIsStoredThroughThem() {
        val app = AppSource.text("PhoneApp")
        assertTrue("VoiceAgents.stored(preferences.getString(\"voice_model\", null))" in app)
        assertTrue("VoiceAgents.storedVoice(model, preferences.getString(\"voice_\$model\", null))" in app)
    }

    @Test fun everyVoiceHasItsOwnSampleAndNoSampleIsLeftOver() {
        val folders = File("src/main/assets/voices").listFiles()!!.filter { it.isDirectory }
        assertEquals(VoiceAgents.ids, folders.map { it.name })
        for (model in VoiceAgents.ids) {
            val voices = VoiceAgents.voices(model)
            assertEquals(voices.sorted().distinct(), voices)
            assertEquals(voices, File("src/main/assets/voices/$model").list()!!.map { it.removeSuffix(".m4a") }.sorted())
        }
    }
}
