package dev.airhand.phone

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Test

class ResearchStressRoomTest {
    // 500 ms at +/-1024. Alternating polarity keeps DC and mean at zero.
    private val pcm = Base64.getEncoder().encodeToString(ByteArray(24000) {
        when (it % 4) { 1 -> 4; 3 -> -4; else -> 0 }.toByte()
    })

    private fun playback(attenuation: Int): List<Pair<String, Long>> {
        val events = listOf(
            listOf(0, "room", mapOf("Question" to pcm), emptyList<Any>(), 40, attenuation),
            listOf(900, "words", 100, 700, "Question"), listOf(1000, "delegate", 800)
        ) + (1000..11000 step 20).map { listOf(it, "tick") }
        val log = ResearchStressHost.Run(2000).replay(events)["log"] as List<*>
        return log.filterIsInstance<Map<*, *>>().filter { it["text"] == "Question" && "ms" in it }
            .map { it["kind"] as String to it["ms"] as Long }
    }

    @Test fun weakEchoDoesNotPauseOrExtendTheClip() {
        assertEquals(listOf("play" to 3000L, "end" to 3500L), playback(24))
    }

    @Test fun onlyPlayedFramesReturnToTheMicrophone() {
        // Each restart needs the full 40 ms path plus 180 ms onset. After two pauses
        // only 60 ms remain, too little to cause another hint.
        assertEquals(listOf("play" to 3000L, "pause" to 3220L, "resume" to 6720L,
            "pause" to 6940L, "resume" to 10440L, "end" to 10500L), playback(6))
    }
}
