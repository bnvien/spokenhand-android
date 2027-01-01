package dev.airhand.phone

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** Includes samples waiting for AudioTrack as well as those written but not yet played. */
internal interface PlaybackPosition {
    val pendingSamples: Int
    /** Samples actually played so far in this session, across interruptions. */
    val playedSamples: Long
    /** Every sample accepted for playback this session, in order. Never reset by a flush. */
    val acceptedSamples: Long get() = 0L
    /** When accepted sample [index] played, on SystemClock.elapsedRealtime: null until it has,
     *  -1 when a flush dropped it before it could play. */
    fun playedAt(index: Long): Long? = null
    /** Playback runs at zero volume (Spoken answers are off in Setup › Calls). */
    val zeroVolume: Boolean get() = false
    /** How often the voice went over to a new track. What the old one had taken may not have been heard to its end. */
    val moves: Int get() = 0
    /** Whether anything that is still to be played can be heard: GPT Live's silence keeps [pendingSamples] above 0 long after its last word. */
    val sounding: Boolean get() = !zeroVolume && pendingSamples > 0
}

/** Tells the silence behind the last sound apart from what is still to be heard. */
internal class QuietTail {
    private var samples = 0
    fun accepted(piece: ShortArray) { samples = if (VoiceSound.audible(piece)) 0 else samples + piece.size }
    fun flushed() { samples = 0 }
    /** [pending]: all that is still to be played. */
    fun sounding(pending: Int) = pending > samples
}

/** What the voice has still to play, so that a new track can go on from there. */
internal class Unplayed {
    private val pieces = ArrayDeque<ShortArray>()
    private var size = 0
    /** [pending]: all that is still to be played, this piece included. */
    fun accepted(piece: ShortArray, pending: Int) {
        pieces.addLast(piece)
        size += piece.size
        while (pieces.size > 1 && size - pieces.first().size >= pending) size -= pieces.removeFirst().size
    }
    fun last(pending: Int): ShortArray {
        val all = ShortArray(size)
        var at = 0
        for (piece in pieces) { piece.copyInto(all, at); at += piece.size }
        return all.copyOfRange((size - pending).coerceIn(0, size), size)
    }
    fun flushed() { pieces.clear(); size = 0 }
}

/** Full duplex. No network read waits on AudioTrack, so a barge-in can always flush the tail. */
internal class AndroidVoiceAudio(private val failed: (String) -> Unit,
    /** The microphone's loudness, 0 to 1, every 40 ms, for the icon's wave. */
    private val level: (Float) -> Unit = {},
    /** Where the voice should play: the loudspeaker unless a headset is connected. Null leaves it to Android. */
    private val output: () -> android.media.AudioDeviceInfo? = { null },
    private val readback: ReadbackWindow? = null,
    /** Setup › Calls can turn spoken answers off. Playback runs at zero volume, so every timing stays. */
    private val muted: () -> Boolean = { false },
    /** Null: the voice always plays as the sound of a call. */
    private val volume: VoiceVolume? = null) : VoiceAudio, PlaybackPosition {
    override val rateHz = VoiceSound.RATE
    private val frame = rateHz / 50
    @Volatile private var closed = false
    @Volatile private var capture = 0L
    private var frames = 0L
    private var mic: AudioRecord? = null
    private var speaker: AudioTrack? = null
    private var silenced = false
    private class Chunk(val epoch: Long, val pcm: ShortArray)
    private val queue = LinkedBlockingQueue<Chunk>()
    private var epoch = 0L
    private var pause: Any? = null
    private var queued = 0
    private var written = 0
    private var drained = 0
    private var underruns = 0
    private val quiet = QuietTail()
    private val unplayed = Unplayed()
    /** The track plays at the media volume, as Bluetooth earbuds do. */
    private var asMedia = false
    @Volatile override var moves = 0
        private set
    private var writer: Thread? = null

    private fun format(mask: Int) = AudioFormat.Builder().setSampleRate(rateHz)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build()

    @Synchronized override fun startMic(samples: (ShortArray) -> Unit) {
        check(!closed)
        stopMic()
        val generation = capture
        thread(name = "Airhand capture", isDaemon = true) {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                record(generation, samples)
            } catch (_: Exception) {
                if (generation == capture) {
                    readback?.interrupt()
                    failed("Microphone unavailable. Check $APP_NAME’s microphone permission.")
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun record(generation: Long, samples: (ShortArray) -> Unit) {
        val min = AudioRecord.getMinBufferSize(rateHz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(min > 0)
        val input = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setPrivacySensitive(true).setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
            .setBufferSizeInBytes(maxOf(min, frame * 10)).build()
        val echo = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(input.audioSessionId) else null }.getOrNull()
        val noise = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(input.audioSessionId) else null }.getOrNull()
        try {
            runCatching { echo?.enabled = true }
            runCatching { noise?.enabled = true }
            synchronized(this) {
                if (generation != capture) return
                mic = input
                input.startRecording()
                check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            }
            while (generation == capture) {
                val data = ShortArray(frame)
                val n = input.read(data, 0, frame, AudioRecord.READ_BLOCKING)
                if (generation != capture) return
                check(n > 0)
                testSound?.invoke(n)?.copyInto(data)
                if (readback?.active == true && input.activeRecordingConfiguration?.isClientSilenced != false)
                    readback.captureUnavailable()
                if (++frames % 2 == 0L) {
                    var sum = 0.0
                    for (i in 0 until n) sum += data[i].toDouble() * data[i]
                    level((Math.sqrt(sum / n) / 2500.0).toFloat().coerceIn(0f, 1f))
                }
                samples(if (n == frame) data else data.copyOf(n))
            }
        } finally {
            synchronized(this) { if (mic === input) mic = null }
            echo?.release()
            noise?.release()
            input.release()
        }
    }

    @Synchronized override fun stopMic() {
        capture++
        runCatching { mic?.stop() }
        mic = null
    }

    private fun newSpeaker(media: Boolean): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(min > 0)
        return AudioTrack.Builder().setAudioAttributes(if (media) VoiceVolume.MEDIA else AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(format(AudioFormat.CHANNEL_OUT_MONO)).setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, frame * 8)).build()
            // Call-type audio follows the phone's call route, which can be the earpiece
            // (the voice went quiet). Pin it to the loudspeaker unless a headset is in use.
            .also { track -> output()?.let { runCatching { track.setPreferredDevice(it) } } }
            .also { if (media) VoiceVolume.track = it }
    }

    /** A headset came or went during the call: the voice moves with it, in the middle of a sentence too. */
    @Synchronized fun follow() {
        val old = speaker?.takeIf { !closed } ?: return
        val media = volume?.media() == true
        // A track keeps its usage for life. The new one is ready before the old one pauses, and goes on at the same sample.
        val next = if (media == asMedia) null else runCatching { newSpeaker(media) }.getOrNull()
        if (next == null) { old.setPreferredDevice(output()); return }
        moves++
        old.pause()
        val left = unplayed.last(pendingSamples)
        val given = queued
        val before = flushedPlayed
        val held = pause
        flushPlayback()
        pause = held
        // The old track can take one more piece after its pause.
        val rest = left.copyOfRange((left.size - (given - (flushedPlayed - before)).toInt()).coerceIn(0, left.size), left.size)
        old.release()
        // However little is left, it is played.
        next.setStartThresholdInFrames(1)
        speaker = next
        asMedia = media
        silenced = false
        underruns = 0
        epochFirst = accepted - rest.size
        epochFrame = 0
        if (rest.isNotEmpty()) enqueue(rest)
        playback("move", if (media) "media_volume" else "call_volume", rest.size)
    }

    private fun enqueue(samples: ShortArray) {
        queued += samples.size
        quiet.accepted(samples)
        unplayed.accepted(samples, pendingSamples)
        queue.add(Chunk(epoch, samples))
    }

    override val pendingSamples: Int
        @Synchronized get() {
            val pending = (queued - (speaker?.playbackHeadPosition ?: 0)).coerceAtLeast(0)
            if (pending == 0 && drained < queued) {
                playback("drain", "head_reached_queue", queued - drained)
                drained = queued
            }
            return pending
        }

    private var flushedPlayed = 0L
    // Accepted index of this epoch's first sample, and the track frame it lands on.
    private var accepted = 0L
    private var epochFirst = 0L
    private var epochFrame = 0L
    // Earlier epochs: [first accepted, first never played, flush time].
    private val flushed = ArrayDeque<LongArray>()
    private val stamp = android.media.AudioTimestamp()
    // Without a presentation timestamp: when the head first passed a frame we were asked about.
    private val headPassed = HashMap<Long, Long>()

    override val acceptedSamples: Long @Synchronized get() = accepted
    override val zeroVolume: Boolean @Synchronized get() = muted() || volume?.silent(asMedia) == true
    override val sounding: Boolean @Synchronized get() = !muted() && quiet.sounding(pendingSamples)

    @Synchronized override fun playedAt(index: Long): Long? {
        if (index < 0 || index >= accepted) return null
        if (index < epochFirst) {
            val epoch = flushed.lastOrNull { it[0] <= index } ?: return -1
            // Played before the flush: the flush time is a safe, late bound.
            return if (index < epoch[1]) epoch[2] else -1
        }
        val track = speaker ?: return null
        val frame = epochFrame + (index - epochFirst)
        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
        if (head <= frame) return null
        val now = android.os.SystemClock.elapsedRealtime()
        // The head counts frames handed to the mixer, ahead of the speaker by the output latency.
        // The presentation timestamp (a played frame and its monotonic time) says when it was heard.
        if (!runCatching { track.getTimestamp(stamp) }.getOrDefault(false)) {
            headPassed.getOrPut(frame) { now }
            return headPassed.getValue(frame).takeIf { now - it >= UNSTAMPED_LATENCY_MS }?.let { it + UNSTAMPED_LATENCY_MS }
        }
        if (stamp.framePosition < frame) return null
        val at = stamp.nanoTime - (stamp.framePosition - frame) * 1_000_000_000L / rateHz
        return now - (System.nanoTime() - at) / 1_000_000
    }
    /** Samples of the model's voice actually played so far in this session, across interruptions. */
    override val playedSamples: Long
        @Synchronized get() = flushedPlayed + (speaker?.playbackHeadPosition ?: 0)

    // Epoch-relative sample positions distinguish accepted PCM from writes and
    // the playback head. A flush resets all three. No device or content data.
    private fun playback(action: String, reason: String, samples: Int) {
        runCatching {
            val head = speaker?.playbackHeadPosition ?: 0
            TimingLog.i("AirhandVoice", "Track $action reason=$reason ms=${1000L * samples / rateHz} " +
                "at_ms=${System.nanoTime() / 1_000_000} epoch=$epoch queued=$queued written=$written played=$head " +
                "played_ms=${1000L * head / rateHz} muted=$silenced underruns=$underruns")
        }
    }

    private fun checkUnderruns() {
        val count = runCatching { speaker?.underrunCount }.getOrNull() ?: return
        if (count == underruns) return
        underruns = count
        playback("gap", "underrun", pendingSamples)
    }

    @Synchronized override fun play(samples: ShortArray) {
        if (samples.isEmpty()) return
        // Only the local speech path's warning holds the model's audio (as in 1.6.0). A pending
        // Stop ticket is otherwise no reason to drop ordinary conversation.
        if (closed || readback?.holdsModelAudio == true)
            return playback("drop", if (closed) "closed" else "readback", samples.size)
        checkUnderruns()
        check(pendingSamples + samples.size <= 60 * rateHz)
        // The warning's recogniser hears exactly what is accepted here, with its playback index.
        readback?.output(samples, accepted)
        accepted += samples.size
        enqueue(samples)
        if (writer == null) writer = thread(name = "Airhand playback", isDaemon = true) {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                while (!closed) write(queue.take())
            } catch (_: Exception) {
                if (!closed) failed("Couldn’t play the voice reply. Check the audio output.")
            }
        }
    }

    private fun write(chunk: Chunk) {
        var offset = 0
        while (offset < chunk.pcm.size) {
            // A flush and a write cannot cross. Never hold the lock waiting for buffer space.
            val n = synchronized(this) {
                if (closed || epoch != chunk.epoch) return
                if (readback?.holdsModelAudio == true) { flushPlayback(); return }
                if (pause != null) return@synchronized 0
                val track = speaker ?: newSpeaker(volume?.media() == true).also {
                    speaker = it; silenced = false; asMedia = it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
                }
                val silent = muted()
                if (silent != silenced) {
                    track.setVolume(if (silent) 0f else 1f)
                    silenced = silent
                    playback("volume", "preference", pendingSamples)
                }
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                track.write(chunk.pcm, offset, chunk.pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                    .also { if (it > 0) written += it }
            }
            check(n >= 0)
            if (n == 0) Thread.sleep(5) else offset += n
        }
    }

    /** Tentative research interruption. Keep every buffered sample until
     * confirmed. A flush invalidates even a delayed resume on the same track. */
    @Synchronized fun pauseForSpeech(): (() -> Unit)? {
        val track = speaker ?: return null
        if (closed || pause != null || pendingSamples == 0 ||
            track.playState != AudioTrack.PLAYSTATE_PLAYING) return null
        val token = Any()
        track.pause()
        pause = token
        playback("hold", "research_onset", pendingSamples)
        return {
            synchronized(this) {
                if (!closed && pause === token) {
                    pause = null
                    speaker?.play()
                    playback("release", "research_resume", pendingSamples)
                }
            }
        }
    }

    @Synchronized override fun flushPlayback() {
        speaker?.pause()
        checkUnderruns()
        playback("flush", when {
            closed -> "close"
            readback?.active == true -> "readback"
            else -> "agent"
        }, pendingSamples)
        pause = null
        epoch++
        // Samples accepted in this epoch that had not played are dropped.
        val head = speaker?.playbackHeadPosition?.toLong()?.and(0xffffffffL) ?: epochFrame
        flushed.addLast(longArrayOf(epochFirst, minOf(accepted, epochFirst + maxOf(0L, head - epochFrame)),
            android.os.SystemClock.elapsedRealtime()))
        while (flushed.size > 8) flushed.removeFirst()
        queue.clear()
        queued = 0
        quiet.flushed()
        unplayed.flushed()
        written = 0
        drained = 0
        speaker?.let { flushedPlayed += it.playbackHeadPosition; it.flush() }
        epochFirst = accepted
        epochFrame = speaker?.playbackHeadPosition?.toLong()?.and(0xffffffffL) ?: 0L
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        stopMic()
        writer?.interrupt()
        runCatching { flushPlayback() }
        // Session total includes normal pauses between replies. Correlate with
        // playback interruptions before attributing any gap to the audio route.
        speaker?.let { track ->
            runCatching { TimingLog.i("AirhandVoice", "Playback session underruns=${track.underrunCount}") }
        }
        speaker?.release()
        speaker = null
    }

    companion object {
        /** Lab tests only: what the microphone hears instead of the silence of an emulator, for so many samples. */
        @Volatile internal var testSound: ((Int) -> ShortArray)? = null
            get() = if (BuildConfig.DEBUG) field else null
        /** A deliberately late bound used only when Android gives no presentation timestamp. */
        const val UNSTAMPED_LATENCY_MS = 300L
    }
}

/**
 * Opens the microphone the moment a session starts, before the voice model has connected
 * (the icon's wave must move with the owner's voice at once). Sound heard while connecting is kept, up to
 * [KEEP_SECONDS], and handed to the model first when it starts listening, so early words are not lost.
 */
internal class EarlyMic(private val inner: VoiceAudio) : VoiceAudio, PlaybackPosition {
    override val rateHz get() = inner.rateHz
    override val pendingSamples get() = (inner as? PlaybackPosition)?.pendingSamples ?: 0
    override val playedSamples get() = (inner as? PlaybackPosition)?.playedSamples ?: 0L
    override val acceptedSamples get() = (inner as? PlaybackPosition)?.acceptedSamples ?: 0L
    override fun playedAt(index: Long) = (inner as? PlaybackPosition)?.playedAt(index)
    override val zeroVolume get() = (inner as? PlaybackPosition)?.zeroVolume ?: false
    override val sounding get() = (inner as? PlaybackPosition)?.sounding ?: false
    private val early = ArrayDeque<ShortArray>()
    private var kept = 0
    private var listener: ((ShortArray) -> Unit)? = null
    /** Listens from the moment that nothing kept is left to give it. */
    private var next: ((ShortArray) -> Unit)? = null

    @Volatile private var muted = false
    @Volatile var generation = 0L
        private set

    // Keep the agent's listener and speaker alive. Restarting capture also discards the
    // device buffer, so nothing said while muted is replayed on unmute.
    // Mute only stops listening; everything else goes on. The model and the Stop listener keep
    // time by the microphone, so they get silence instead of nothing.
    @Synchronized fun mute(on: Boolean) {
        if (muted == on) return
        muted = on
        generation++
        early.clear()
        kept = 0
        if (on) { inner.stopMic(); silence() } else open()
    }

    private fun silence() {
        val opened = generation
        thread(name = "Airhand muted", isDaemon = true) {
            val began = System.nanoTime()
            var sent = 0L
            while (true) {
                sent += SILENCE_MS
                Thread.sleep((sent - (System.nanoTime() - began) / 1_000_000).coerceAtLeast(0))
                if (opened != generation) return@thread
                forward(opened, ShortArray((SILENCE_MS * rateHz / 1_000).toInt()))
            }
        }
    }

    fun open() {
        val opened = generation
        inner.startMic { samples -> forward(opened, samples) }
    }

    private fun forward(opened: Long, samples: ShortArray) {
        val target = synchronized(this) {
            if (opened != generation) return
            listener ?: run {
                early.addLast(samples)
                kept += samples.size
                while (kept > KEEP_SECONDS * rateHz) kept -= early.removeFirst().size
                null
            }
        }
        if (opened == generation) target?.invoke(samples)
    }

    override fun startMic(samples: (ShortArray) -> Unit) {
        synchronized(this) { next = samples }
        while (true) samples(synchronized(this) {
            if (next !== samples) return
            // Muted meanwhile: only silence was kept.
            if (muted) { early.clear(); kept = 0 }
            // Sound that comes in while this one is being given waits behind it.
            if (early.isEmpty()) { listener = samples; next = null; return }
            piece()
        })
    }

    /** What was kept, at most a second at a time, so a long connect does not flood the sender with small frames. */
    private fun piece(): ShortArray {
        val frames = mutableListOf(early.removeFirst())
        while (early.isNotEmpty() && frames.sumOf { it.size } + early.first().size <= rateHz) frames += early.removeFirst()
        val all = ShortArray(frames.sumOf { it.size })
        var at = 0
        for (frame in frames) { frame.copyInto(all, at); at += frame.size }
        kept -= all.size
        return all
    }

    override fun stopMic() {
        synchronized(this) { generation++; listener = null; next = null; early.clear(); kept = 0 }
        inner.stopMic()
    }
    override fun play(samples: ShortArray) = inner.play(samples)
    override fun flushPlayback() = inner.flushPlayback()
    override fun close() {
        synchronized(this) { generation++; next = null }
        inner.close()
    }

    companion object {
        const val KEEP_SECONDS = 10
        private const val SILENCE_MS = 20L
    }
}
