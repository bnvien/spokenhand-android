package dev.airhand.phone

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.math.roundToInt

/** Synthetic input only. Drive the actual combined turn path on a simulated clock.
 * The fake planner echoes its input so loss of even part of a request is visible.
 * Latency is injected at delivery, after settlement and PCM rendering. */
internal object ResearchStressHost {
    @JvmStatic fun main(args: Array<String>) {
        generateSequence(::readLine).forEach { line ->
            val input = checkNotNull(EngineJson.read(line))
            println(EngineJson.write(Run(input["delay"] as Int).replay(input["events"] as List<*>)))
        }
    }

    internal class Run(private val delay: Int) : MilestoneLoop.Sources {
        override fun index() = error("No new search")
        override fun read(key: String) = error("No new source")
        private var time = 0L
        private val timers = mutableListOf<Pair<Long, () -> Unit>>()
        private val posted = LinkedBlockingQueue<() -> Unit>()
        private val log = mutableListOf<Map<String, Any?>>()
        private val permit = AccessWindow.agent({ time }) { true }
        private val onset = LiveVoiceOnset(24000)
        private var playing: String? = null
        private var room: Room? = null
        private var paused = false
        private var handoff = 0L
        private val conversation = ResearchConversation(permit) { body ->
            val data = checkNotNull(EngineJson.read(body))
            val question = data["question"] as String
            log.add(mapOf("kind" to "answer", "text" to question,
                "interrupted" to (data["interrupted_questions"] ?: emptyList<String>()),
                "history" to data["dialogue"]))
            EngineJson.write(mapOf("spoken" to question))
        }
        private val loop = MilestoneLoop(this, { error("Unexpected plan") },
            permit.child(), conversation = conversation)

        private fun mark(kind: String, text: String = "") {
            log.add(mapOf("kind" to kind, "text" to text, "ms" to time))
        }

        private fun pause(): (() -> Unit)? {
            if (paused || playing == null) return null
            paused = true
            mark("pause", playing!!)
            return {
                check(paused && playing != null)
                paused = false
                mark("resume", playing!!)
            }
        }

        private val voice = ResearchVoice(loop, {
            playing?.let { mark("flush", it) }
            playing = null
            paused = false
        }, { text ->
            check(room == null) { "Unexpected render fallback in simulated room" }
            playing = text
        }, ::pause, timing = ResearchVoice.Timing.HANDOFF,
            speech = ResearchVoice.Speech({ room?.render(it) ?: shortArrayOf(7) }, { text, pcm ->
                room?.start(text, pcm) ?: check(pcm.single() == 7.toShort())
                playing = text
                mark("play", text)
            })) { posted.add(it) }

        private fun later(delayMs: Long, action: () -> Unit) { timers.add(time + delayMs to action) }
        private fun advance(until: Long) {
            check(until >= time)
            while (true) {
                val event = timers.minByOrNull { it.first } ?: break
                if (event.first > until) break
                timers.remove(event)
                time = event.first
                event.second()
            }
            time = until
        }

        private val turns = LiveVoiceTurns(::later, voice::heard, voice::said, { _, text ->
            voice.correction(text)
            val deliver = checkNotNull(posted.poll(3, TimeUnit.SECONDS))
            later((handoff + delay - time).coerceAtLeast(0), deliver)
        }, voice::cancelPhoneTask, { mark("unmatched"); voice.cancelPhoneTask() },
            matching = voice::hearing, preview = voice::handoff, canExtend = voice::canExtend,
            holdForRepeat = { voice.possibleRepeat(it, ::later) }).apply { researchOnly = true }

        private fun hint(offset: Long) {
            turns.speechAt(offset)
            mark("hint")
            voice.onset(::later)
        }

        // All external packets and playback transitions in room mode are aligned to 20 ms.
        // The mic offset precedes the callback by the duration of one complete frame.
        private fun tick() {
            val sound = checkNotNull(room)
            val start = time
            val frame = sound.frame(start.toInt(), playing != null && !paused)
            if (sound.finished) later(20) {
                mark("end", checkNotNull(playing))
                playing = null
            }
            if (onset.detect(frame, research = true)) later(20) { hint(start) }
        }

        fun replay(events: List<*>): Map<String, Any> {
            conversation.retain("Synthetic comparison", emptyList(), emptyMap(),
                MilestoneLoop.State.COMPLETE, "Report", "Summary")
            voice.publish(MilestoneLoop.Result(MilestoneLoop.State.COMPLETE, "Report", 2, 0, 0))
            try {
                events.forEachIndexed { id, raw ->
                    val row = raw as List<*>
                    advance((row[0] as Int).toLong())
                    when (row[1]) {
                        "room" -> room = Room(row)
                        "tick" -> tick()
                        "audio" -> {
                            val amplitude = (row[2] as Int).toShort()
                            if (onset.detect(ShortArray(480) { amplitude }, research = true)) hint(time)
                        }
                        "words" -> turns.words(LiveVoiceWire.Words(true, row[4] as String,
                            row[2] as Int, row[3] as Int), busy = false)
                        "delegate" -> {
                            handoff = time
                            turns.created(LiveVoiceWire.Delegate(id.toString(), row[2] as Int))
                        }
                        "lock" -> permit.close()
                        "stop" -> voice.cancelPhoneTask()
                        else -> error("Unexpected test packet")
                    }
                }
                advance(time + delay + 5000L)
                room?.let { check(playing == null && !paused) { "Extend simulated playback" } }
                return mapOf("log" to log.toList(), "active" to permit.active())
            } finally {
                turns.close()
                voice.cancelPhoneTask()
            }
        }
    }

    /** Optional synthetic speaker and mic. Delayed residual plus one weaker reflection.
     * Only samples actually played reach the delay line, including across pause and flush. */
    private class Room(row: List<*>) {
        private fun decode(raw: Any?): ShortArray {
            val data = ByteBuffer.wrap(Base64.getDecoder().decode(raw as String))
                .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            require(data.remaining() > 0 && data.remaining() % 480 == 0)
            return ShortArray(data.remaining()).also { data.get(it) }
        }

        private val replies = (row[2] as Map<*, *>).mapValues { decode(it.value) }
        private val mic = (row[3] as List<*>).map {
            it as List<*>
            (it[0] as Int) to decode(it[1])
        }
        private val delay = (row[4] as Int) / 20
        private val gain = 10.0.pow(-(row[5] as Int) / 20.0)
        private val line = Array(delay + 3) { ShortArray(480) }
        private var output = ShortArray(0)
        private var cursor = 0
        var finished = false
            private set

        fun render(text: String) = checkNotNull(replies[text]).copyOf()

        fun start(text: String, pcm: ShortArray) {
            check(pcm.contentEquals(replies[text]))
            output = pcm
            cursor = 0
        }

        fun frame(ms: Int, playing: Boolean): ShortArray {
            val index = ms / 20
            val speaker = line[index % line.size]
            if (playing) {
                output.copyInto(speaker, 0, cursor, cursor + 480)
                cursor += 480
            } else speaker.fill(0)
            finished = playing && cursor == output.size
            val direct = line[Math.floorMod(index - delay, line.size)]
            val reflected = line[Math.floorMod(index - delay - 2, line.size)]
            val mixed = IntArray(480) { ((direct[it] + 0.3 * reflected[it]) * gain).roundToInt() }
            for ((start, samples) in mic) {
                val from = (ms - start) * 24
                if (from in samples.indices) for (i in mixed.indices) mixed[i] += samples[from + i]
            }
            return ShortArray(480) { mixed[it].coerceIn(-32768, 32767).toShort() }
        }
    }
}
