package dev.airhand.phone

import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What it costs to keep the lines about times with a call: one line on a thread of the audio's priority, to Android's log
 * alone and with a call open, in turns, and what a call of a quarter of an hour takes to pack, seal and write. Invented numbers only.
 */
internal class TimingLogProbe(private val instrumentation: Instrumentation, private val report: Bundle) {
    fun run() {
        val phone = instrumentation.targetContext.applicationContext as PhoneApp
        val dir = File(phone.cacheDir, "timing-probe")
        dir.deleteRecursively()
        val recorder = SessionRecorder(dir, KeystoreRecordSeal(), { true }, "probe").also {
            it.mirror = phone.exports
            it.copies.enable(1)
        }
        val alone = LongArray(LINES)
        val kept = LongArray(LINES)
        val lines = List(LINES, ::line)
        val call = checkNotNull(recorder.beginVoice("voice", "planner"))
        val audio = Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            // Line by line in turns, each first as often as the other, so that whatever else the machine does meets both.
            for ((i, line) in lines.withIndex()) {
                if (i % 2 == 0) alone[i] = took { Log.i("AirhandVoice", line) }
                kept[i] = took { TimingLog.i("AirhandVoice", line) }
                if (i % 2 == 1) alone[i] = took { Log.i("AirhandVoice", line) }
            }
        }
        audio.start()
        audio.join()
        val closing = took { recorder.close(call, "ENDED", "") }
        val sealed = File(dir, call.id + SessionRecorder.TIMES)
        val began = SystemClock.elapsedRealtime()
        val name = SessionRecorder.MIRROR_PREFIX + call.id
        fun copies() = phone.exports.mine().filter { it.name.startsWith(name) }
        while (copies().size < 2 && SystemClock.elapsedRealtime() - began < 20_000) SystemClock.sleep(20)
        val written = SystemClock.elapsedRealtime() - began
        val text = checkNotNull(recorder.readTimes(call.id))
        report.putString("line_us", "log_alone=${of(alone)} kept_in_a_call=${of(kept)}")
        report.putString("close_us", (closing / 1_000).toString())
        report.putString("written_ms", written.toString())
        report.putString("size", "lines=${text.lines().size - 2} readable=${text.toByteArray().size} sealed=${sealed.length()}")
        report.putString("copies", copies().map { it.name.removePrefix(name) }.sorted().toString())
        val gone = CountDownLatch(1)
        recorder.deleteAll(phone.exports, failed = { report.putString("deleted", "failed") }) { report.putString("deleted", "all"); gone.countDown() }
        gone.await(10, TimeUnit.SECONDS)
        report.putString("left", "${copies().size} ${dir.list().orEmpty().size}")
        dir.deleteRecursively()
    }

    private inline fun took(block: () -> Unit): Long { val at = System.nanoTime(); block(); return System.nanoTime() - at }

    private fun of(all: LongArray) = all.sortedArray().let { s -> "median:%.1f p99:%.1f mean:%.1f".format(s[s.size / 2] / 1e3, s[s.size * 99 / 100] / 1e3, s.average() / 1e3) }

    private val some = java.util.Random(7)
    private fun n(most: Int) = some.nextInt(most)
    private fun line(i: Int): String {
        val at = i * 150
        return if (i % 3 == 0) "Live caption start_ms=${at - n(900)} end_ms=$at mic_ms=${at + n(400)} state=open"
        else "Live audio submit reason=speech ms=${20 * n(40)} count=${n(40)} samples=${480 * n(40)} at_ms=$at last_ms=${at + n(800)} " +
            "first_mic_ms=${at - n(900)} mic_ms=$at pending_before=${n(48_000)}"
    }

    /** As many as a real call writes in 15 minutes. */
    private companion object { const val LINES = 5_900 }
}
