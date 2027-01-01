package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The lines about times are kept with the call they belong to, and go when it goes. */
class TimingLogTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_700_000_000_000L
    private var tick = 0L
    private var on = true
    private val jobs = mutableListOf<() -> Unit>()
    private var sealed = 0
    private val seal = object : RecordSeal {
        override fun seal(plain: ByteArray) = plain.reversedArray().also { sealed++ }
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private val files = linkedMapOf<String, Pair<String, Long>>()
    private val shelf = object : ExportShelf {
        override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String? {
            if (!permitted()) return null
            files[name] = String(bytes) to now
            return name
        }
        override fun mine() = files.entries.mapIndexed { i, (name, value) -> Shelved(i.toLong(), name, value.second) }
        override fun delete(item: Shelved) { files.remove(item.name) }
    }
    private val dir get() = File(folder.root, "recordings")
    private fun recorder(keep: Int = 50, limit: Long = SessionRecorder.LIMIT) = SessionRecorder(dir, seal, { on }, "test", { now }, { tick },
        { jobs += it }, keep, limit).also { it.mirror = shelf }
    private fun drain() { while (jobs.isNotEmpty()) jobs.removeAt(0)() }
    /** Android's own log is not there in these tests. */
    private fun line(text: String, tag: String = "AirhandTiming") { runCatching { TimingLog.i(tag, text) } }
    private fun timings() = dir.list().orEmpty().filter { it.endsWith(".timing") }.map { it.removeSuffix(".timing") }.sorted()
    private fun body(text: String?) = checkNotNull(text).lines().drop(1).filter(String::isNotEmpty)

    private fun call(r: SessionRecorder, vararg lines: String): String {
        now++
        val rec = r.beginVoice("voice", "planner")!!
        lines.forEach(::line)
        r.close(rec, "ENDED", "")
        return rec.id
    }

    @Test fun aCallKeepsItsLinesWithTheirTimes() {
        val r = recorder()
        line("before the call")
        tick = 1_000
        val call = r.beginVoice("voice", "planner")!!
        line("Live audio submit reason=speech ms=20", "AirhandVoice")
        tick = 1_250
        runCatching { TimingLog.w("AirhandHands", "Tap -> Changed") }
        now++
        val run = r.begin(emptyMap(), "Ordinary request")!!
        line("look +12 reads=1")
        r.close(run, "FINISH", "Ordinary result")
        r.close(call, "ENDED", "")
        line("after the call")
        assertEquals("nothing is packed, sealed or written before the call is over, and then not on its thread", 0, sealed)
        assertFalse(dir.exists())
        drain()
        assertEquals("a run inside a call has no lines of its own", listOf(call.id), timings())
        assertEquals(listOf(run.id, call.id).sorted(), r.ids())
        val text = r.readTimes(call.id)!!
        assertEquals("airhand-timing/1 id=${call.id} app=test started_at=1700000000000 clock_ms=1000 end=closed lines=5 dropped=0", text.lines().first())
        assertEquals(listOf("0 Voice Live audio submit reason=speech ms=20", "250 Hands Tap -> Changed", "250 Timing look +12 reads=1",
            "250 Run end ${run.id} state=FINISH", "250 Run end ${call.id} state=ENDED"), body(text).filterNot { "result " in it })
        assertFalse("Ordinary" in text)
        assertTrue("copies are off", files.isEmpty())
    }

    @Test fun aTypedRequestAndAChatAnswerKeepTheirsToo() {
        val r = recorder()
        val run = r.begin(emptyMap(), "Ordinary request")!!
        line("look +12")
        r.close(run, "FINISH", "Done")
        now++
        val chat = r.beginTimes()!!
        line("Planner line answer ms=900")
        r.closeTimes(chat)
        r.closeTimes(chat)
        drain()
        assertEquals(listOf(run.id, chat.id), timings())
        assertEquals(listOf("0 Timing Planner line answer ms=900"), body(r.readTimes(chat.id)))
        assertEquals("a chat answer still has no record", listOf(run.id), r.ids())
        val call = r.beginVoice("voice", "planner")!!
        assertNull("a call's lines have the chat's as well", r.beginTimes())
        r.close(call, "ENDED", "")
        on = false
        assertNull(r.beginTimes())
    }

    /** The kinds, lengths and rate of real calls: 5,900 lines in a quarter of an hour. */
    @Test fun aLongCallStaysWithinAFixedSize() {
        val some = java.util.Random(7)
        fun n(most: Int) = some.nextInt(most)
        fun Times.minutes(count: Int) = repeat(count * 393) { i ->
            tick += 150
            add("AirhandVoice", when (i % 10) {
                0, 1, 2, 3, 4 -> "Live audio submit reason=speech ms=${20 * n(40)} count=${n(40)} samples=${480 * n(40)} at_ms=$tick last_ms=${tick + n(800)} first_mic_ms=${tick - n(900)} mic_ms=$tick pending_before=${n(48_000)}"
                5, 6 -> "Live caption start_ms=${tick - n(900)} end_ms=$tick mic_ms=${tick + n(400)} state=open"
                7 -> "Live onset mic_ms=$tick research=false state=LISTENING"
                8 -> "Live audio hold reason=caption ms=${n(900)} count=${n(40)} samples=${n(48_000)} at_ms=$tick last_ms=${tick + n(800)} first_mic_ms=${tick - n(900)} mic_ms=$tick caption_end_ms=${tick - n(900)} after_ms=${tick - n(900)} discarded_ms=-1 held_ms=${n(900)}"
                else -> "look +${n(9_000)} reads=${n(4)} shot=${n(200)} total=${n(400)} picture_age_ms=${n(300)} bytes=${n(200_000)} block=none"
            })
        }
        fun times() = Times("id", 0, { tick }, { false })
        val quarter = times().apply { minutes(15) }.text("test", "closed")!!
        assertTrue(quarter.lines().first(), quarter.lines().first().endsWith("lines=5895 dropped=0"))
        val packed = Times.pack(quarter).size
        assertTrue("$packed", packed in 20_000..200_000)
        assertEquals(quarter, Times.unpack(Times.pack(quarter)))

        val day = times().apply { minutes(180) }.text("test", "closed")!!
        assertTrue("${day.length}", day.length <= Times.MOST + 200)
        val (kept, dropped) = Regex("lines=(\\d+) dropped=(\\d+)").find(day)!!.destructured
        assertTrue(dropped.toInt() > 0)
        assertEquals(180 * 393, kept.toInt() + dropped.toInt())
        assertTrue("the latest stay", day.trimEnd().lines().last().startsWith("${180L * 393 * 150} "))
    }

    @Test fun theyGoWithTheOldestRecordAndNeverPushOneOut() {
        val r = recorder(keep = 3)
        val chat = r.beginTimes()!!
        line("Planner line answer ms=1")
        r.closeTimes(chat)
        val calls = List(3) { call(r, "look +$it") }
        drain()
        assertEquals(calls, r.ids())
        assertEquals("older than every record", calls, timings())
        val next = call(r, "look +4")
        drain()
        assertEquals(calls.drop(1) + next, r.ids())
        assertEquals(calls.drop(1) + next, timings())

        // Their own limit: a folder full of lines costs lines, not records.
        val some = java.util.Random(3)
        val small = recorder(limit = 6_000)
        val more = List(4) { call(small, *Array(300) { "look +${some.nextInt()} shot=${some.nextInt()}" }) }
        drain()
        assertEquals(more, small.ids().takeLast(4))
        assertTrue(timings().toString(), timings().isNotEmpty() && timings().size < 4)
        assertEquals("the oldest went first", more.takeLast(timings().size), timings())
        assertTrue(dir.listFiles()!!.filter { it.name.endsWith(".timing") }.sumOf { it.length() } <= 6_000)
    }

    @Test fun deletingTurningOffAndAPrivateRequestLeaveNothing() {
        val r = recorder()
        r.copies.enable(7)
        call(r, "look +1")
        drain()
        assertEquals(1, timings().size)
        assertEquals(1, files.keys.count { it.endsWith(".timing.txt") })
        val open = r.beginVoice("voice", "planner")!!
        line("look +2")
        call(recorder(), "look +3")
        r.export(shelf)
        assertEquals(2, files.keys.count { it.endsWith(".timing.txt") })
        var done = false
        r.deleteAll(shelf) { done = true }
        r.close(open, "ENDED", "")
        drain()
        assertTrue(done)
        assertTrue(files.keys.toString(), files.isEmpty())
        // What another recorder had queued behind the deletion is its own.
        assertEquals(emptyList<String>(), timings().filter { it == open.id })

        val stopped = r.beginVoice("voice", "planner")!!
        line("look +4")
        r.stopCapture()
        r.close(stopped, "ENDED", "")
        val private = r.begin(emptyMap(), "Ordinary request")!!
        line("look +5")
        r.discard(private)
        drain()
        assertNull(r.readTimes(stopped.id))
        assertNull(r.readTimes(private.id))
    }

    @Test fun theReadableCopyStandsBesideTheCallsAndEndsWithItsPeriod() {
        val r = recorder()
        r.copies.enable(1)
        val id = call(r, "look +1")
        drain()
        val name = SessionRecorder.MIRROR_PREFIX + id
        assertEquals(setOf("$name.json", "$name.timing.txt"), files.keys)
        assertEquals(r.readTimes(id), files["$name.timing.txt"]!!.first)
        files["$name.timing (1).txt"] = "Android's name for a second one" to now
        files["$name.txt"] = "the owner's" to now
        r.sweep(shelf)
        assertEquals(4, files.size)
        now += DiagnosticCopies.DAY
        r.sweep(shelf)
        assertEquals(setOf("$name.txt"), files.keys)
        // Queued under a choice that is over: none.
        r.copies.enable(1)
        call(r, "look +2")
        r.copies.disable()
        drain()
        assertEquals(1, files.size)
    }

    @Test fun anExportHasTheLinesOfTheLatestCallsFirst() {
        val r = recorder()
        val ids = List(2) { call(r, "look +$it") }
        drain()
        r.copies.enable(1)
        val where = r.export(shelf)!!
        assertTrue(where.endsWith(".json"))
        val text = files.getValue(where.removeSuffix(".json") + ".timing.txt").first
        assertEquals(ids.reversed(), Regex("id=(\\S+)").findAll(text).map { it.groupValues[1] }.toList())
        now += SessionRecorder.EXPORT_DAY_MS
        r.sweep(shelf)
        assertTrue(files.isEmpty())
    }

    @Test fun aCrashInACallKeepsWhatItHad() {
        val r = recorder()
        r.copies.enable(1)
        val rec = r.beginVoice("voice", "planner")!!
        line("look +1")
        // The thread that fails may hold the recorder.
        synchronized(r) { r.crashed() }
        assertEquals(listOf(rec.id), timings())
        assertTrue(" end=crash " in r.readTimes(rec.id)!!)
        assertEquals(listOf("0 Timing look +1"), body(r.readTimes(rec.id)))
        assertEquals(setOf(SessionRecorder.MIRROR_PREFIX + rec.id + ".timing.txt"), files.keys)
        val after = recorder()
        assertEquals("the next start still has it", listOf("0 Timing look +1"), body(after.readTimes(rec.id)))
        after.crashed()
        assertEquals("nothing is open there", 1, timings().size)
    }
}
