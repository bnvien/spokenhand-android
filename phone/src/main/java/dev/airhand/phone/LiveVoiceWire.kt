package dev.airhand.phone

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.UUID

/** The primary Live WebSocket contract. No turn commits or Responses tool calls. */
internal class LiveVoiceWire(deviceRate: Int, private val model: String = VoiceAgents.LIVE_2) {
    private val rate = if (deviceRate == 16_000) deviceRate else 24_000
    private val capture = PcmRate(deviceRate, rate)
    private val playback = PcmRate(rate, deviceRate)

    fun start(voice: String = VoiceAgents.DEFAULT_VOICE, memory: String = "", eagerness: String = "low") = EngineJson.write(mapOf(
        "type" to "session.start",
        "session" to mapOf(
            "model" to model, "store" to false,
            // Bake-off, Dec 18, 2026: "low" passed as many requests as the default and handed off faster
            // (median 1.40 s against 1.56 s).
            // The owner picks it in Setup › AI Models.
            "speech_eagerness" to eagerness,
            "instructions" to OwnName.introduced(Languages.now.told(Instructions.start(Instruction.Reader.VOICE))) + memory,
            "audio" to mapOf("format" to mapOf("type" to "audio/pcm", "rate" to rate),
                "output" to mapOf("voice" to voice)),
            "delegation" to mapOf("type" to "client")
        )
    ))

    fun audio(samples: ShortArray): String? {
        val pcm = capture.convert(samples)
        if (pcm.isEmpty()) return null
        val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(pcm)
        val data = Base64.getEncoder().encodeToString(bytes.array())
        return """{"type":"session.input_audio.append","audio":"$data"}"""
    }

    /** [id]: the hand-off it belongs to, or null for facts that belong to none. [event] names it in Live's answer. The caller sees to
     *  its size ([fits]); nothing is cut off here. */
    fun update(id: String?, text: String, spoken: Boolean, event: String = UUID.randomUUID().toString()): String {
        val content = text.ifBlank { if (spoken) "Check the phone for the full result before trying again." else "Still working." }
        return EngineJson.write(mapOf(
            "type" to if (spoken) "session.commentary.append" else "session.thinking.append",
            "event_id" to event, "delegation_id" to id, "content" to content
        ))
    }

    /** An instruction for the whole session. The documented way to redirect Live; it can still answer before it has used it. */
    fun instruct(content: String) = EngineJson.write(mapOf("type" to "session.instructions.append",
        "event_id" to UUID.randomUUID().toString(), "delegation_id" to null, "content" to content))

    /** The camera went on or off inside the call. OpenAI's own wording, so the model says nothing about it. */
    fun camera(on: Boolean) = instruct(
        if (on) "The owner's camera is on. Use new frames to describe the current view. Don't announce this change."
            else "The camera is off. Treat earlier images as history. If asked what's visible now, say you have no live view. " +
                "Don't announce this change.")

    /** The phone went dark or was locked inside the call, or can be used again. */
    fun screen(on: Boolean) = instruct(if (on) CallScreen.VOICE_ON else CallScreen.VOICE_OFF)

    sealed interface Event
    data object Ready : Event
    class Sound(val samples: ShortArray) : Event
    class Words(val owner: Boolean, val delta: String, val start: Int, val end: Int) : Event
    class Delegate(val id: String, val offset: Int) : Event
    class Usage(val seconds: Double, val closed: Boolean, val reason: String?) : Event
    data object Rejected : Event
    /** Live did not take the words of one message, [event]. The call goes on. */
    class Refused(val event: String) : Event

    fun read(text: String): Event? {
        val message = requireNotNull(EngineJson.read(text))
        return when (val type = message["type"] as String) {
            "session.started" -> {
                val session = message["session"] as Map<*, *>
                require(session["model"] == model)
                val format = (session["audio"] as? Map<*, *>)?.get("format") as? Map<*, *>
                if (format != null) require(format["type"] == "audio/pcm" && format["rate"] == rate)
                Ready
            }
            "session.output_audio.delta" -> {
                val bytes = Base64.getDecoder().decode(message["delta"] as String)
                require(bytes.size % 2 == 0)
                val pcm = ShortArray(bytes.size / 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                Sound(playback.convert(pcm))
            }
            "session.input_transcript.delta", "session.output_transcript.delta" -> {
                val start = message["start_ms"] as Int
                val end = message["end_ms"] as Int
                require(start in 0..end)
                Words(type == "session.input_transcript.delta", message["delta"] as String, start, end)
            }
            "session.delegation.created" -> {
                val item = message["delegation"] as Map<*, *>
                if (item["target"] != "client") return null
                val id = item["id"] as String
                val offset = message["offset_ms"] as Int
                require(id.isNotBlank() && offset >= 0)
                Delegate(id, offset)
            }
            "session.usage.updated", "session.closed" -> {
                val usage = message["usage"] as Map<*, *>
                val seconds = ((usage["active_seconds"] ?: usage["seconds"]) as Number).toDouble()
                require(seconds.isFinite() && seconds >= 0)
                Usage(seconds, type == "session.closed", message["reason"] as? String)
            }
            "error", "session.error" -> (message["error"] as? Map<*, *>)?.let { error ->
                (error["client_event_id"] as? String)?.takeIf { error["param"] == "content" }?.let(::Refused)
            } ?: Rejected
            else -> null // Context acknowledgments and future events.
        }
    }

    companion object {
        /** One message to Live holds 500 tokens, whatever it is for. */
        fun fits(text: String) = LiveTokens.fits(text)

        /** The model's fixed sign-off; hearing it in the model's own words ends the session. */
        val SIGN_OFF get() = Languages.now.signOffWords

        // Live sometimes captions only the last words. The entire caption must
        // be a whole-word suffix, never a sentence containing the phrase.
        fun isSignOff(text: String): Boolean {
            val words = Route.words(text)
            return words.isNotEmpty() && " $SIGN_OFF".endsWith(" $words")
        }

        private val LAST = Regex("""[.!?…。！？।؟]["'”’»)\]]*\s+(bye,? for now)[\s.!]*$""", RegexOption.IGNORE_CASE)
        /** Where in a longer reply the whole sign-off begins that ends it, behind a finished sentence. Null: there is none, or it stands in a quote. */
        fun signOffBehind(text: String): Int? = (if (Languages.now.isEnglish) LAST else Languages.now.signOffBehind).find(text)?.groups?.get(1)?.range?.first
        const val CLOSE = """{"type":"session.close"}"""
    }
}

/** Linear interpolation with fractional phase and the last sample carried across arbitrary mic chunks. */
private class PcmRate(private val from: Int, private val to: Int) {
    private var previous = 0
    private var phase = 0
    private var first = true

    fun convert(samples: ShortArray): ShortArray {
        if (from == to || samples.isEmpty()) return samples
        val converted = ShortArray(((samples.size.toLong() * to + from - 1) / from).toInt())
        var n = 0
        for (sample in samples) {
            val current = sample.toInt()
            if (first) {
                previous = current
                first = false
            }
            phase += to
            while (phase >= from) {
                phase -= from
                converted[n++] = (current + (previous - current).toLong() * phase / to).toShort()
            }
            previous = current
        }
        return if (n == converted.size) converted else converted.copyOf(n)
    }
}
