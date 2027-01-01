package dev.airhand.phone

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.airhand.screenAvailable
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File

/** Shell-only testbed. No microphone, assistant session, cloud path or fallback.
 * Leaving this screen stops playback. Every arm reads the same 16 kHz synthetic PCM. */
class FoldListenActivity : Activity() {
    private val scope = MainScope()
    private lateinit var note: TextView
    private var started = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
        note = TextView(this).apply { textSize = 18f }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 160, 60, 60)
            addView(note)
            addView(Button(context).apply {
                text = "Stop comparison"
                setOnClickListener { finish() }
            })
        })
    }

    private fun safe() = packageName == "dev.airhand.phone.testbed" && screenAvailable() &&
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED &&
        PhoneService.active == null && AndroidEars.testSource == null

    override fun onResume() {
        super.onResume()
        val run = intent.getStringExtra("trial").orEmpty()
        if (started || !Regex("[a-f0-9]{32}").matches(run)) return finish()
        started = true
        val folder = File(cacheDir, "listen-$run")
        if (!folder.isDirectory) return finish()
        scope.launch {
            try {
                check(safe())
                val clips = withContext(Dispatchers.IO) {
                    DataInputStream(File(folder, "input").inputStream().buffered()).use { input ->
                        List(56) {
                            val n = input.readInt()
                            check(n in 2..960_000 && n % 2 == 0)
                            ByteArray(n).also { input.readFully(it) }
                        }.also { check(input.read() == -1) }
                    }
                }
                val results = JSONObject()
                // Android's own recognizer is the only arm. Another Ears adapter would add its own.
                run {
                    val arm = "ANDROID"
                    val rows = JSONArray()
                    val result = JSONObject().put("status", "available").put("rows", rows)
                    results.put(arm, result)
                    for ((index, pcm) in clips.withIndex()) {
                        check(safe())
                        note.text = "Hearing only · $arm · ${index + 1} of 56\nMicrophone off"
                        val row = listen(pcm)
                        if (row.has("failed")) {
                            result.put("status", "unavailable at clip ${index + 1}")
                            break
                        }
                        rows.put(row)
                    }
                }
                check(safe())
                File(folder, "results").writeText(results.toString())
                File(folder, "done").writeText("complete")
                finish()
            } catch (_: Exception) {
                File(folder, "done").writeText("interrupted")
                finish()
            }
        }
    }

    override fun onPause() {
        scope.cancel()
        super.onPause()
    }

    private suspend fun listen(pcm: ByteArray): JSONObject {
        val result = JSONObject()
        val events = JSONArray()
        result.put("events", events)
        var output: ParcelFileDescriptor.AutoCloseOutputStream? = null
        var read: ParcelFileDescriptor? = null
        val ears = AndroidEars(this) {
            output?.close()
            read?.close()
            val (r, w) = ParcelFileDescriptor.createPipe()
            read = r
            // A service that never reads the injected source must not hang Stop.
            Os.fcntlInt(w.fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            output = ParcelFileDescriptor.AutoCloseOutputStream(w)
            r
        }
        var ready = false
        var speech = false
        var base = SystemClock.elapsedRealtime()
        try {
            ears.start(16_000) { heard ->
                val event = JSONObject().put("ms", SystemClock.elapsedRealtime() - base)
                when (heard) {
                    Hearing.Ready -> ready = true
                    Hearing.SpeechStarted -> speech = true
                    is Hearing.Failed -> result.put("failed", true)
                    is Hearing.Partial -> event.put("kind", "partial")
                    is Hearing.Final -> {
                        speech = false
                        event.put("kind", "final").put("text", heard.words)
                    }
                    Hearing.Lost, Hearing.Rejected -> {
                        speech = false
                        event.put("kind", "lost")
                    }
                    else -> Unit
                }
                if (event.has("kind")) events.put(event)
            }
            while (!ready && !result.has("failed") && SystemClock.elapsedRealtime() - base < 5_000) delay(20)
            if (!ready) return result.put("failed", true)
            base = SystemClock.elapsedRealtime()
            for (pos in pcm.indices step 640) {
                delay((base + pos / 32 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                if (result.has("failed")) break
                check(safe())
                val bytes = pcm.copyOfRange(pos, minOf(pos + 640, pcm.size)).copyOf(640)
                try { output?.write(bytes) } catch (_: java.io.IOException) {
                    // On a segmented result AndroidEars reopens the stream for the next sentence.
                    if (ready && speech) return result.put("failed", true)
                }
            }
            val end = SystemClock.elapsedRealtime() + 3_000
            while (speech && !result.has("failed") && SystemClock.elapsedRealtime() < end) delay(20)
            if (speech) events.put(JSONObject().put("kind", "lost"))
        } finally {
            ears.close()
            output?.close()
            read?.close()
        }
        return result
    }
}
