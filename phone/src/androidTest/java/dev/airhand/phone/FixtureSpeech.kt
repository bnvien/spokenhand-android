package dev.airhand.phone

import android.app.Instrumentation
import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.system.Os
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A single local, synthetic microphone turn. No microphone samples or raw transcript leave the test. */
internal class FixtureSpeech(private val host: Instrumentation) {
    companion object {
        const val REQUEST = "Find the Space Needle in Seattle and draft a message with its address."
    }

    internal fun render(command: String, pad: Boolean = true, maxSeconds: Int = 16): ByteArray {
        require(maxSeconds in 1..240)
        val ready = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var engine: TextToSpeech? = null
        host.runOnMainSync {
            engine = TextToSpeech(host.targetContext) { if (it == TextToSpeech.SUCCESS) ready.countDown() }
        }
        try {
            check(ready.await(8, TimeUnit.SECONDS))
            val speech = checkNotNull(engine)
            check(speech.setLanguage(Locale.US) >= 0)
            check(!speech.voice.isNetworkConnectionRequired)
            speech.setSpeechRate(.88f)
            speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Unit
                override fun onDone(id: String) { finished.countDown() }
                @Deprecated("Required by TTS")
                override fun onError(id: String) = Unit
            })
            // Android TTS seeks back to write the WAV header, so a pipe won't work.
            val fd = Os.memfd_create("fixture", 0)
            val wav = try {
                ParcelFileDescriptor.dup(fd).use {
                    check(speech.synthesizeToFile(command, android.os.Bundle(), it, "phrase") == TextToSpeech.SUCCESS)
                    check(finished.await(if (maxSeconds > 16) 40 else 12, TimeUnit.SECONDS))
                }
                val size = Os.fstat(fd).st_size
                check(size in 44L..(44L + 48000 * maxSeconds * 2) && size % 2 == 0L)
                val bytes = ByteArray(size.toInt())
                check(Os.pread(fd, bytes, 0, bytes.size, 0L) == bytes.size)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            } finally {
                Os.close(fd)
            }
            check(wav.getShort(20).toInt() == 1 && wav.getInt(40) == wav.limit() - 44)
            check(wav.getShort(22).toInt() == 1 && wav.getShort(34).toInt() == 16)
            val rate = wav.getInt(24)
            val length = (wav.limit() - 44) / 2
            check(rate in 8000..48000 && length in rate/2..rate*maxSeconds)
            val n = (length * 16000L / rate).toInt()
            val pcm = ByteBuffer.allocate((n + if (pad) 16000 else 0) * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(n) { i ->
                val pos = i * rate.toDouble() / 16000
                val lower = pos.toInt()
                val a = wav.getShort(44 + 2 * lower)
                val b = wav.getShort(44 + 2 * minOf(length - 1, lower + 1))
                pcm.putShort((a + (pos - lower) * (b - a)).toInt().toShort())
            }
            return pcm.array()
        } finally {
            engine?.shutdown()
        }
    }
}
