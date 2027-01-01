package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64

class LiveVoiceWireTest {
    @Test fun instructionsSeparateWorkInProgressFromBackendResults() {
        val session = EngineJson.read(LiveVoiceWire(24_000).start())!!["session"] as Map<*, *>
        val instructions = session["instructions"] as String
        assertTrue(instructions.contains("Do not answer a delegated request yourself"))
        assertTrue(instructions.contains("PROGRESS ONLY means work is still running"))
        assertTrue(instructions.contains("at most one short sentence"))
        assertTrue(instructions.contains("Never give findings or recommendations from progress"))
        assertTrue(instructions.contains("Report only results explicitly supplied by the backend"))
        assertTrue(instructions.contains("'Bye for now.' and nothing else, even during a task"))
    }

    /** English only. Names and what they ask to have written in another language stay. */
    @Test fun theVoiceHearsAndSpeaksEnglishAndLeansOnNoSample() {
        val session = EngineJson.read(LiveVoiceWire(24_000).start())!!["session"] as Map<*, *>
        val instructions = session["instructions"] as String
        assertTrue(instructions.contains("Everything you hear from them is English, whatever it sounds like. Understand it as English and speak English."))
        assertTrue(instructions.contains("have written, read out or translated in another language"))
        assertFalse("in any language, reply" in instructions || "latest full request" in instructions)
        // A quoted request, name or shop could be what it hears next.
        for (sample in listOf("Amazon", "your wife", "such as '")) assertFalse(sample, sample in instructions)
        assertTrue(instructions.contains("Only two things stay as written, never translated, shortened or skipped: " +
            "words the backend tells you to say exactly, and 'Bye for now.'"))
        assertTrue(instructions.contains("or similar, reply with exactly 'Bye for now.'"))
        // The warning is sent in the words that this exception names.
        assertTrue(ModelWarning.SAY_EXACTLY.contains("exact words"))
    }

    @Test fun upgradeUsesLivePathAndLeavesTheFirstFrameUnread() {
        val upgrade = LiveVoiceUpgrade()
        val output = ByteArrayOutputStream()
        upgrade.request(output, "fixture".toByteArray())
        val header = output.toString("US-ASCII")
        assertTrue(header.startsWith("GET /v1/live/sessions HTTP/1.1\r\nHost: api.openai.com\r\n"))
        assertTrue(header.endsWith("Authorization: Bearer fixture\r\n\r\n"))
        val nonce = header.substringAfter("Sec-WebSocket-Key: ").substringBefore("\r\n")
        val digest = MessageDigest.getInstance("SHA-1").digest((nonce + WebSocketFrames.GUID).toByteArray())
        val hash = Base64.getEncoder().encodeToString(digest)
        val reply = "HTTP/1.1 101 Switching Protocols\r\nConnection: keep-alive, Upgrade\r\n" +
            "Upgrade: websocket\r\nSec-WebSocket-Accept: $hash\r\n\r\n"
        val input = ByteArrayInputStream(reply.toByteArray() + byteArrayOf(-127, 2, 123, 125))
        upgrade.verify(input)
        assertEquals("{}", WebSocketFrames(input, output).receive())
        for (bad in listOf(reply.replace("101", "302"), reply.replace(hash, "bad"),
            reply.replace("Upgrade:", "Sec-WebSocket-Extensions: zip\r\nUpgrade:"))) {
            assertThrows(IllegalArgumentException::class.java) { upgrade.verify(bad.byteInputStream()) }
        }
    }

    @Test fun native16kAnd24kPcmIsLittleEndianAndLossless() {
        for (rate in listOf(16_000, 24_000)) {
            val wire = LiveVoiceWire(rate)
            val session = EngineJson.read(wire.start())!!["session"] as Map<*, *>
            val format = (session["audio"] as Map<*, *>)["format"] as Map<*, *>
            assertEquals(rate, format["rate"])
            val samples = shortArrayOf(1, 256, -1, -32768, 32767)
            val data = EngineJson.read(wire.audio(samples)!!)!!["audio"] as String
            assertArrayEquals(byteArrayOf(1, 0, 0, 1, -1, -1, 0, -128, -1, 127), Base64.getDecoder().decode(data))
            assertArrayEquals(samples, output(wire, data))
        }
    }

    private fun output(wire: LiveVoiceWire, data: String) =
        (wire.read("""{"type":"session.output_audio.delta","delta":"$data"}""") as LiveVoiceWire.Sound).samples

    @Test fun fractionalRateCarriesAcrossUnevenChunksInBothDirections() {
        fun roundTrip(chunk: Int): Pair<Int, List<Short>> {
            val wire = LiveVoiceWire(44_100)
            val played = mutableListOf<Short>()
            var sent = 0
            for (part in List(4410) { (it * 4).toShort() }.chunked(chunk)) {
                val packet = wire.audio(part.toShortArray()) ?: continue
                val data = EngineJson.read(packet)!!["audio"] as String
                sent += Base64.getDecoder().decode(data).size / 2
                played += output(wire, data).toList()
            }
            return sent to played
        }
        val full = roundTrip(4410)
        assertEquals(2400, full.first)
        assertEquals(4410, full.second.size)
        assertEquals(full, roundTrip(127))
        assertTrue(full.second.zipWithNext().all { (a, b) -> b - a in 0..6 })
    }

    @Test fun encodedBoundaryAndLongAnswersKeepOneSpokenRequestAndEveryCodePoint() {
        for ((size, letter) in listOf(500 to "x", 1_500 to "x ", 1_200 to "é ", 9_000 to "row 12, ", 6_000 to "雪")) {
            val tail = "🌲 雪 — still uncertain."
            val text = letter.repeat(size / letter.length) + tail
            val wire = LiveVoiceWire(24000)
            val messages = mutableListOf<Map<String, Any?>>()
            ResearchSpeech.live(VoiceOutcome(text, kind = VoiceOutcome.Kind.UNCERTAIN)) { content, spoken ->
                messages += checkNotNull(EngineJson.read(wire.update("job", content, spoken)))
            }
            assertTrue(messages.all { LiveVoiceWire.fits(it["content"] as String) })
            val gist = messages.single { it["type"] == "session.commentary.append" }["content"] as String
            if (LiveVoiceWire.fits(text)) assertEquals(text, gist)
            else {
                val joined = messages.dropLast(1).joinToString("") {
                    assertEquals("session.thinking.append", it["type"])
                    val data = it["content"] as String
                    EngineJson.read("{\"part\":" + data.substring(data.indexOf('"')) + "}")!!["part"] as String
                }
                assertEquals(text, joined)
                assertTrue("uncertainty" in gist && "caveat" in gist)
            }
        }
    }

    @Test fun refusesOddPcmAndNeverTruncatesAnOutcomeIntoASuccess() {
        val wire = LiveVoiceWire(24_000)
        assertThrows(IllegalArgumentException::class.java) { output(wire, "AQ==") }
        // The agent sees to the length. The wire never drops the end of a text.
        val long = "I sent " + "a".repeat(9_000) + " but it failed."
        assertEquals(long, EngineJson.read(wire.update("job", long, true))!!["content"])
        assertTrue((EngineJson.read(wire.update("job", " ", true))!!["content"] as String).startsWith("Check the phone"))
    }
}
