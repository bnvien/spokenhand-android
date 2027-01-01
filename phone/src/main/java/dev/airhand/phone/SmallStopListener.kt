package dev.airhand.phone

import java.util.concurrent.LinkedBlockingQueue

/**
 * The second listener for a spoken stop, behind the phone's own recogniser and never instead of it: what either hears stops.
 * It needs no service that starts, ends or is lent to the warning. It gets every microphone frame from the first word of the warning
 * to the end of the window, live, with nothing replayed. If it cannot run, everything goes on as without it.
 */
internal class SmallStopListener(private val window: ReadbackWindow, private val ticket: ReadbackWindow.Ticket,
                                 private val now: () -> Long, ears: () -> List<StopEar>) : StopListener {
    /** Sound the ear needs after a word before it can know it, and a look more where it waits for what follows ([StopEar]). */
    private val need = LOOK_MS + if (SpokenStop.within(ticket.said)) StopEar.STEP * 10L else 0L
    private class Sound(val samples: FloatArray, val at: Long)
    private val queue = LinkedBlockingQueue<Sound>()
    private val pcm = StopPcm()
    @Volatile override var available = true
        private set
    // Times on the action worker's clock. A voice counts from its first loud frame until all of it is checked.
    @Volatile private var voiceFrom = -1L
    @Volatile private var voiceTo = -1L
    @Volatile private var checked = -1L
    private var floor = QUIET
    private val began = now()
    private var ready = -1L
    private var worstLag = 0L
    private var lastLag = 0L

    init {
        Thread({ work(ears) }, "Airhand stop ear").apply { isDaemon = true; start() }
    }

    /** Somebody is speaking who began before the window's end, or has just spoken and is not checked yet. */
    override val pending: Boolean get() = available && voiceFrom >= 0 && voiceFrom <= ticket.stopWindow.last && !checked(voiceTo)
    private fun checked(at: Long) = checked >= at + need

    override fun audio(samples: ShortArray, rate: Int) {
        if (!available) return
        if (rate != VoiceSound.RATE) return unavailable("sample_rate")
        val at = now()
        level(samples, at)
        val bytes = pcm.convert(samples)
        queue.add(Sound(FloatArray(bytes.size / 2) { ((bytes[2 * it].toInt() and 0xff) or (bytes[2 * it + 1].toInt() shl 8)) / 32768f }, at))
    }

    private fun level(samples: ShortArray, at: Long) {
        if (samples.isEmpty()) return
        var sum = 0.0
        for (one in samples) sum += one.toDouble() * one
        val loud = Math.sqrt(sum / samples.size)
        if (loud > maxOf(QUIET, floor * LOUDER)) {
            // A second sound never hides a first one that is still to be checked.
            if (voiceFrom < 0 || at - voiceTo > PAUSE_MS && checked(voiceTo)) voiceFrom = at
            voiceTo = at
        }
        // The room's own noise: down at once, up slowly.
        floor = if (loud < floor) loud else floor + (loud - floor) * 0.005
    }

    private fun work(ears: () -> List<StopEar>) {
        var open = emptyList<StopEar>()
        try {
            open = ears()
            if (open.isEmpty()) return unavailable("absent")
            ready = now() - began
            ticket.timing("small_ear_ready")
            while (available) {
                val sound = queue.take()
                if (!available) return
                for (ear in open) if (ear.hear(sound.samples) != null) {
                    if (available) window.recognized(ticket, "small_ear")
                    lag(sound)
                    return
                }
                checked = sound.at
                lag(sound)
            }
        } catch (_: Throwable) {
            unavailable("failed")
        } finally {
            if (open.isNotEmpty()) runCatching { ticket.timing(cost(open.map { it.looks })) }
            open.forEach { runCatching { it.close() } }
            available = false
        }
    }

    private fun lag(sound: Sound) { lastLag = now() - sound.at; worstLag = maxOf(worstLag, lastLag) }
    /**
     * Once per warning, numbers only: what a look at 320 ms of sound costs for all streams together, in milliseconds, and how far the
     * check was behind the microphone. It keeps up while look_ms stays far below 320 and lag_end_ms near 0. The worst lag is
     * mostly the start, when the model may still be loading (ready_ms).
     */
    private fun cost(streams: List<List<Long>>): String {
        val each = (0 until (streams.maxOfOrNull { it.size } ?: 0)).map { i -> streams.sumOf { it.getOrNull(i) ?: 0L } }.sorted()
        fun ms(at: Double) = if (each.isEmpty()) "-1" else (each[(at * (each.size - 1)).toInt()] / 100 / 10.0).toString()
        return "small_ear_cost looks=${each.size} streams=${streams.size} look_ms=${ms(0.5)} p90_ms=${ms(0.9)} max_ms=${ms(1.0)} ready_ms=$ready lag_max_ms=$worstLag lag_end_ms=$lastLag"
    }

    override fun unavailable(cause: String) {
        if (!available) return
        ticket.timing("small_ear_unavailable cause=$cause")
        close()
    }

    override fun close() {
        available = false
        queue.add(Sound(FloatArray(0), 0))
    }

    companion object {
        /** Two streams, half a look apart: a word that lies badly for one lies well for the other, and is known earlier. */
        fun ears(model: StopModel?, ticket: ReadbackWindow.Ticket, window: ReadbackWindow): List<StopEar> {
            val open = ArrayList<StopEar>()
            try {
                for (ahead in listOf(0, StopEar.STEP / 2 * SoundBands.HOP))
                    model?.stream()?.let { open += StopEar(it, window::hearsBegun, wait = SpokenStop.within(ticket.said), ahead = ahead) }
            } catch (e: Throwable) {
                open.forEach { runCatching { it.close() } }
                throw e
            }
            return open
        }
        private const val LOOK_MS = 460L
        private const val PAUSE_MS = 300L
        private const val QUIET = 90.0
        private const val LOUDER = 3.0
    }
}
