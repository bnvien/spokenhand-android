package dev.airhand.phone

import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.system.Os
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Per utterance, never reused. Synthesis completion alone is not playback completion. */
internal class ReadbackPcm(private val id: String) {
    private val bytes = ByteArrayOutputStream()
    private var rate = 0
    @Volatile var done = false
        private set
    @Volatile var empty = false
        private set
    @Volatile var failed = false
        private set

    @Synchronized fun format(key: String, hz: Int, mono16: Boolean) {
        if (key != id) return
        if (done || rate != 0 || !mono16 || hz !in 8000..48000) failed = true else rate = hz
    }
    @Synchronized fun append(key: String, pcm: ByteArray) {
        if (key != id || failed) return
        if (done || rate == 0 || bytes.size() + pcm.size > rate * 2 * 25) failed = true else bytes.write(pcm)
    }
    @Synchronized fun finish(key: String, success: Boolean) {
        if (key != id) return
        empty = success && bytes.size() == 0
        if (done || !success || bytes.size() == 0 || bytes.size() % 2 != 0) failed = true
        done = true
    }
    @Synchronized fun result(): Pair<Int, ByteArray>? {
        if (!done || failed) return null
        val data = bytes.toByteArray()
        empty = data.all { it == 0.toByte() }
        return if (empty) null else rate to data
    }
}

/** No network voice, file on disk, focus request, volume change or global audio route change.
 * The worker owns the track. Only PCM callbacks and init run on other threads. */
internal class AndroidReadback(private val app: PhoneApp, private val voice: Boolean,
                              private val prepared: AtomicReference<Connection?>) {
    /** The overlay can bind while the planner works. No words, listener or
     * samples cross tickets. The first player takes sole ownership. */
    class Connection(app: PhoneApp) : AutoCloseable {
        val init = AtomicReference<Int?>()
        val engine = TextToSpeech(app) { init.set(it) }
        override fun close() = engine.shutdown()
    }

    private val manager = app.getSystemService(AudioManager::class.java)!!
    private val volume = VoiceVolume(app)
    /** The volume that counts, and whether the warning plays as the sound of a call: the same choice as for the voice. */
    private var stream = AudioManager.STREAM_MUSIC
    private var call = false
    private fun choose() {
        call = voice && !volume.media()
        stream = if (call && !volume.earbuds()) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
    }

    private fun outputFailure() = outputFailure(
        app.muteVoice || voice && manager.isMicrophoneMute, manager.isStreamMute(stream), manager.getStreamVolume(stream),
        SessionAudio.inCall(manager.mode) || manager.mode == AudioManager.MODE_RINGTONE,
        !call && volume.filtered())

    fun play(text: String, ticket: ReadbackWindow.Ticket, current: () -> Boolean): Boolean {
        val id = UUID.randomUUID().toString()
        val pcm = ReadbackPcm(id)
        val deadline = SystemClock.elapsedRealtime() + if (ticket.feedback) 6_000 else 25_000
        fun valid(): Boolean {
            if (pcm.failed || SystemClock.elapsedRealtime() >= deadline || !current()) return false
            val failure = outputFailure() ?: return true
            ticket.failure = failure
            return false
        }
        choose()
        if (!valid() || text.length > TextToSpeech.getMaxSpeechInputLength()) return false
        val started = SystemClock.elapsedRealtime()
        val warm = prepared.getAndSet(null)
        val connection = warm ?: Connection(app)
        val engine = connection.engine
        val data = try {
            while (connection.init.get() == null && valid()) Thread.sleep(20)
            if (connection.init.get() != TextToSpeech.SUCCESS || !valid()) return false
            val ready = SystemClock.elapsedRealtime()
            if (!ticket.feedback) ticket.timing("engine_ready prepared=${warm != null} init_ms=${ready - started}")
            val local = engine.voices.orEmpty().filter {
                it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
            }.maxWithOrNull(compareBy<Voice> { it.locale == Locale.US }.thenBy { it.quality }.thenBy { it.name })
                ?: return false
            if (engine.setVoice(local) != TextToSpeech.SUCCESS || engine.voice != local ||
                engine.setOnUtteranceProgressListener(listener(pcm)) != TextToSpeech.SUCCESS || !valid()) return false
            // Android's synthesis API requires a seekable descriptor. Use anonymous RAM;
            // the actual samples come only from callbacks for this specific utterance.
            val fd = Os.memfd_create("speech", 0)
            try {
                ParcelFileDescriptor.dup(fd).use {
                    if (engine.synthesizeToFile(text, Bundle(), it, id) != TextToSpeech.SUCCESS) return false
                }
            } finally { Os.close(fd) }
            while (!pcm.done && valid()) Thread.sleep(20)
            if (!ticket.feedback && pcm.done) ticket.timing("synthesis_end synthesis_ms=${SystemClock.elapsedRealtime() - ready}")
            pcm.result() ?: run {
                if (pcm.empty) ticket.failure = "empty_audio"
                return false
            }
        } finally {
            if (!pcm.done) runCatching { engine.stop() }
            connection.close()
        }
        // Earbuds can have come or gone while the words were made.
        choose()
        if (!valid()) return false
        ticket.failure = "playback"
        val (rate, samples) = data
        val format = AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        // Outside a call as media too: an assistant's sound can have a volume of its own, which nobody checks here.
        val attributes = if (!call) VoiceVolume.MEDIA else AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build()
        val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return false
        val track = AudioTrack.Builder().setAudioFormat(format).setAudioAttributes(attributes)
            .setBufferSizeInBytes(maxOf(minimum, rate / 5)).setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            if (track.state != AudioTrack.STATE_INITIALIZED) return false
            ticket.failure = "route"
            val speaker = VoiceRoute.speaker(manager)
            if (speaker != null && !track.setPreferredDevice(speaker)) return false
            if (!valid()) return false
            ticket.failure = "playback"
            ticket.playing = true
            track.play()
            var sent = 0
            var route: Int? = null
            while (valid() && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                ticket.failure = "route"
                val device = track.routedDevice
                if (device != null) {
                    if (route != null && device.id != route || speaker != null && device.id != speaker.id ||
                        speaker == null && !VoiceRoute.personal(device)) return false
                    route = device.id
                } else if (route != null) return false
                ticket.failure = "playback"
                if (sent < samples.size) {
                    val n = track.write(samples, sent, samples.size - sent, AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) return false
                    sent += n
                }
                val played = track.playbackHeadPosition
                val complete = drained(samples.size, sent, played, route)
                if (route != null) ticket.played(SystemClock.elapsedRealtime(), played, complete)
                if (complete) return valid()
                // Audio accepted without any known output is never evidence of a complete announcement.
                if (route == null && played > 0) { ticket.failure = "route"; return false }
                Thread.sleep(10)
            }
            return false
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    companion object {
        fun outputFailure(muted: Boolean, streamMuted: Boolean, volume: Int, busy: Boolean, filtered: Boolean) = when {
            muted || streamMuted -> "mute"
            volume <= 0 -> "volume"
            busy -> "focus"
            filtered -> "interruption_filter"
            else -> null
        }

        /**
         * Whether Do Not Disturb takes the sound away although the track seems to play. Android leaves the sound of a call alone. Any
         * other it takes away in "Total silence", and in the ordinary mode when the owner does not let the sound of apps through ([media]).
         * What cannot be told counts as silent: a warning nobody heard allows nothing. The volume, a mute and the frames that were really
         * played are checked as always.
         */
        fun silenced(filter: Int, call: Boolean, media: () -> Boolean) = !call && when (filter) {
            NotificationManager.INTERRUPTION_FILTER_NONE -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> !runCatching(media).getOrDefault(false)
            else -> false
        }

        /** Android reports frames played, whereas write returns bytes accepted. This track is mono PCM16. */
        fun drained(bytes: Int, written: Int, playedFrames: Int, route: Int?) =
            route != null && bytes > 0 && bytes % 2 == 0 && written == bytes && playedFrames >= bytes / 2
    }

    private fun listener(pcm: ReadbackPcm) = object : UtteranceProgressListener() {
        override fun onStart(id: String) = Unit
        override fun onBeginSynthesis(id: String, rate: Int, format: Int, channels: Int) =
            pcm.format(id, rate, channels == 1 && format == AudioFormat.ENCODING_PCM_16BIT)
        override fun onAudioAvailable(id: String, audio: ByteArray) = pcm.append(id, audio)
        override fun onDone(id: String) = pcm.finish(id, true)
        override fun onStop(id: String, interrupted: Boolean) = pcm.finish(id, false)
        @Deprecated("Required by UtteranceProgressListener")
        override fun onError(id: String) = pcm.finish(id, false)
    }
}
