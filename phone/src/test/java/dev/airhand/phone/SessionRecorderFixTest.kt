package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionRecorderFixTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = File(temp.root, "sessions")
    private val seal = object : RecordSeal {
        override fun seal(plain: ByteArray) = ByteArray(28) + plain
        override fun open(sealed: ByteArray) = sealed.copyOfRange(28, sealed.size)
    }
    private fun recorder(queue: (() -> Unit) -> Unit = { it() }) =
        SessionRecorder(dir, seal, { true }, "test", background = queue)

    @Test fun privacyWarningAlreadyInFailureAppearsOnceAndClearsProgress() {
        val warning = PrivateScreens.TOLD
        val first = LiveView().on(LiveEvent.Working("Reading"), 0)
            .on(LiveEvent.Warning(warning), 10).on(LiveEvent.Thinking, 20)
        for (reply in listOf("Cannot find the requested heading $warning", "$warning\nStopped.", warning)) {
            val done = first.on(LiveEvent.Result(reply, false), 100)
            assertEquals(1, done.caption.split(warning).size - 1)
            assertTrue(done.caption.startsWith(warning))
            assertEquals(LiveView.Caption.PROBLEM, done.kind)
            assertFalse(done.keepsScreenOn)
            assertEquals("", done.note)
        }
        val ok = first.on(LiveEvent.Result("Ready"), 100)
        assertEquals(LiveView.Caption.DONE, ok.kind)
        assertFalse(ok.keepsScreenOn)
        assertTrue(ok.on(LiveEvent.Thinking, 101).keepsScreenOn)
    }

    @Test fun freeTextKeepsDigitsVerbatim() {
        val r = recorder()
        val code = "٣٢١ ٤٥٦"
        val rec = checkNotNull(r.begin(emptyMap(), code))
        rec.event("answer", code)
        rec.step(Decision(Act.Ask(code), code), ScreenView("test", code, emptyList()), 1)
        rec.result(code)
        r.close(rec, "FINISH", code)
        r.flag(rec.id, code)
        val text = r.read(rec.id).toString()
        assertTrue(code in text)
    }

    @Test fun privateRequestsAndUnrelatedLocalRepliesNeverAttachToTheNextRequest() {
        val r = recorder()
        r.heard("Previous", true)
        assertNull(r.begin(emptyMap(), "Private", privateRequest = true))
        val next = checkNotNull(r.begin(emptyMap(), "Current"))
        r.close(next, "FINISH", "Done")
        r.observe(LiveEvent.Result("Done", recordingId = next.id))
        assertEquals(next.id, r.last)
        r.observe(LiveEvent.Result("Local"))
        assertNull(r.last)
        val text = r.read(next.id).toString()
        assertTrue("Current" in text)
        assertFalse("Previous" in text || "Private" in text || "Local" in text)
    }

    @Test fun aQueuedWriteCannotRestoreTheDeletedFile() {
        val jobs = mutableListOf<() -> Unit>()
        val r = recorder { jobs += it }
        val rec = checkNotNull(r.begin(emptyMap()))
        r.close(rec, "FINISH", "Before")
        r.flag()
        r.deleteAll()
        jobs.reversed().forEach { it() }
        assertTrue(r.ids().isEmpty())
    }

    @Test fun sealedLimitAlsoAppliesToLargePlannerScreensAndNoteRewrite() {
        val r = recorder()
        val rec = checkNotNull(r.begin(emptyMap()))
        val rows = (1..120).map { ScreenItem(it, "text", "文".repeat(140)) }
        val v = ScreenView("app", "App", rows)
        repeat(12) { rec.step(Decision(Act.Wait, "Wait"), v, 10, rows) }
        r.close(rec, "FINISH", "Done")
        r.flag(rec.id, "語".repeat(600))
        val bytes = File(dir, rec.id + ".rec").length()
        assertTrue(bytes in 1L..SessionRecorder.ONE.toLong())
        assertEquals("語".repeat(600), r.read(rec.id)?.get("note"))
    }

    @Test fun savedCallbackRequiresAReadableNoteOnTheIntendedRecording() {
        val r = recorder()
        val rec = checkNotNull(r.begin(emptyMap()))
        r.close(rec, "FINISH", "Done")
        val results = mutableListOf<Boolean>()
        r.flag(rec.id, "note") { results += it }
        assertEquals("note", r.read(rec.id)?.get("note"))
        r.deleteAll()
        r.flag(rec.id, "retry") { results += it }
        assertEquals(listOf(true, false), results)
    }
}
