package dev.airhand.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The one place for the lines about times: Android's log as before, which all apps share and which is overwritten within
 * the hour, and the [Times] of whatever is being recorded. LogPrivacyTest reviews every call to it as it does a call to Android's log.
 */
internal object TimingLog {
    /** A call, a typed request that was still running when it began, and room to spare. One that was never shut makes way. */
    private const val MOST_OPEN = 4
    @Volatile private var open = emptyArray<Times>()

    fun i(tag: String, line: String) {
        keep(tag, line)
        android.util.Log.i(tag, line)
    }

    fun w(tag: String, line: String) {
        keep(tag, line)
        android.util.Log.w(tag, line)
    }

    @Synchronized fun open(times: Times) { open = (open.toList() + times).takeLast(MOST_OPEN).toTypedArray() }
    @Synchronized fun shut(times: Times) { open = open.filter { it !== times }.toTypedArray() }

    // On the caller's thread, also the audio and the main one: into a list and nothing else.
    private fun keep(tag: String, line: String) { for (times in open) times.add(tag, line) }
}

/**
 * The lines of one call or request. At most [most] characters: beyond that the oldest go, and the first line says how many.
 * A call writes about 45,000 characters a minute.
 */
internal class Times(val id: String, private val startedAt: Long, private val elapsed: () -> Long, val canCopy: () -> Boolean,
                     private val most: Int = MOST) {
    private class Line(val at: Long, val tag: String, val text: String)
    private val began = elapsed()
    private var lines = ArrayDeque<Line>()
    private var size = 0
    private var dropped = 0

    @Synchronized fun add(tag: String, text: String) {
        lines.addLast(Line(elapsed() - began, tag, text))
        size += text.length + EACH
        while (size > most) {
            size -= lines.removeFirst().text.length + EACH
            dropped++
        }
    }

    /** All lines, once: a second call has none. [clock_ms] is what the lines' own at_ms counts from. Null without a line. */
    fun text(version: String, end: String): String? {
        val gone: Int
        val all = synchronized(this) { gone = dropped; lines.also { lines = ArrayDeque(); size = 0; dropped = 0 } }
        if (all.isEmpty()) return null
        return buildString {
            append("airhand-timing/1 id=$id app=$version started_at=$startedAt clock_ms=$began end=$end lines=${all.size} dropped=$gone\n")
            for (line in all) append(line.at).append(' ').append(line.tag.removePrefix("Airhand")).append(' ').append(line.text).append('\n')
        }
    }

    companion object {
        const val MOST = 2 * 1024 * 1024
        /** The time and the name before each line. */
        private const val EACH = 16

        fun pack(text: String): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
        fun unpack(packed: ByteArray) = String(GZIPInputStream(ByteArrayInputStream(packed)).use { it.readBytes() })
    }
}
