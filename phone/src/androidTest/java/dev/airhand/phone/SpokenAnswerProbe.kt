package dev.airhand.phone

import android.app.Instrumentation
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Lab only, free: one confirmed answer said by the phone's own speech engine, as a live session says it. Reports
 * whether real audio played and how long it took, and that zero media volume, Do Not Disturb and a stop say nothing
 * more. No provider, no microphone. Reports flags and times only.
 */
internal class SpokenAnswerProbe(private val host: Instrumentation, private val shell: (String) -> String,
                                 private val report: Bundle) {
    fun run() {
        val app = host.targetContext.applicationContext
        val audio = app.getSystemService(AudioManager::class.java)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val words = checkNotNull(SpokenAnswer.words("It is -4°C. Snow from 8:30 AM. Clear later."))
        report.putString("words", words)
        shell("input keyevent KEYCODE_WAKEUP")
        shell("cmd notification set_dnd off")
        var speech: OutcomeSpeech? = null
        host.runOnMainSync { speech = OutcomeSpeech(app) }
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, maxOf(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2), 0)
            val (played, ms) = say(speech!!, words, 20_000)
            report.putString("answer_played", played)
            report.putString("answer_ms", ms.toString())
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            report.putString("volume_zero", say(speech!!, words, 3_000).first)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, maxOf(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2), 0)
            shell("cmd notification set_dnd priority")
            SystemClock.sleep(500)
            report.putString("do_not_disturb", say(speech!!, words, 3_000).first)
            shell("cmd notification set_dnd off")
            SystemClock.sleep(500)
            report.putString("stopped", say(speech!!, words, 5_000, stopAfter = 600).first)
            report.putString("pass", (report.getString("answer_played") == "played" &&
                report.getString("volume_zero") == "aborted" && report.getString("do_not_disturb") == "aborted" &&
                report.getString("stopped") == "aborted").toString())
        } finally {
            shell("cmd notification set_dnd off")
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
            host.runOnMainSync { speech?.close() }
        }
    }

    /** "played" with real audio, "silent" if it finished without audio, "aborted", or "timeout". */
    private fun say(speech: OutcomeSpeech, words: String, waitMs: Long, stopAfter: Long = 0): Pair<String, Long> {
        val done = CountDownLatch(1)
        var outcome = "timeout"
        val started = SystemClock.uptimeMillis()
        host.runOnMainSync {
            speech.onCompleted = { _, signal -> outcome = if (signal) "played" else "silent"; done.countDown() }
            speech.onAborted = { outcome = "aborted"; done.countDown() }
            speech.speakAnswer(words)
        }
        if (stopAfter > 0) {
            SystemClock.sleep(stopAfter)
            host.runOnMainSync { speech.stop() }
        }
        done.await(waitMs, TimeUnit.MILLISECONDS)
        return outcome to (SystemClock.uptimeMillis() - started)
    }
}
