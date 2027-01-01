package dev.airhand.phone

import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Lab only: made-up speech for the recognizer, because an emulator hears nothing. The microphone stays closed. */
internal object LabSpeech {
    private const val RATE = 16_000
    private var voice: TextToSpeech? = null

    fun play(phone: PhoneApp, words: String) = speak(phone, words, RATE) { arm(it); CallLab.log("speech ready") }

    /** [words] as 16-bit samples at [rate], with the phone's own voice. */
    fun speak(phone: PhoneApp, words: String, rate: Int, done: (ByteArray) -> Unit) {
        val file = File(phone.cacheDir, "lab-speech.wav")
        voice?.shutdown()
        voice = TextToSpeech(phone) { state ->
            val engine = voice
            if (state != TextToSpeech.SUCCESS || engine == null) return@TextToSpeech CallLab.log("speech no voice")
            engine.setLanguage(Locale.US)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Unit
                override fun onDone(id: String) { val said = samples(file.readBytes(), rate); file.delete(); done(said) }
                @Deprecated("Required by Android") override fun onError(id: String) { CallLab.log("speech failed") }
            })
            engine.synthesizeToFile(words, android.os.Bundle(), file, "lab")
        }
    }

    /** The first listening hears the words, every later one hears silence. */
    private fun arm(speech: ByteArray) {
        var left: ByteArray? = speech
        AndroidEars.testSource = {
            val (read, write) = ParcelFileDescriptor.createPipe()
            val words = left ?: ByteArray(0)
            left = null
            kotlin.concurrent.thread {
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                        // As fast as a person speaks. After the words comes silence, until nobody listens any more.
                        val tenth = RATE / 10 * 2
                        for (n in 0 until 200) {
                            val part = ByteArray(tenth)
                            if (n * tenth < words.size) words.copyInto(part, 0, n * tenth, minOf(words.size, (n + 1) * tenth))
                            out.write(part)
                            Thread.sleep(100)
                        }
                    }
                }
            }
            read
        }
    }

    private fun samples(wav: ByteArray, wanted: Int): ByteArray {
        val data = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        val rate = data.getInt(24)
        val length = (wav.size - 44) / 2
        val out = ByteBuffer.allocate((length * wanted.toLong() / rate).toInt() * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until out.capacity() / 2) out.putShort(data.getShort(44 + 2 * minOf(length - 1L, i * rate.toLong() / wanted).toInt()))
        return out.array()
    }
}
