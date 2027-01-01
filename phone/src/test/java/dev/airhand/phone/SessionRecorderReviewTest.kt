package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Offline privacy boundaries for 75416507. No Android storage, network, keys or real speech. */
class SessionRecorderReviewTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = File(temp.root, "records")
    private var now = 1_700_000_000_000L
    private var enabled = true
    private val seal = object : RecordSeal {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private val recorder by lazy { SessionRecorder(dir, seal, { enabled }, "test", { now }, background = { it() }) }
    private val files = mutableMapOf<String, Pair<Long, String>>()
    private val shelf = object : ExportShelf {
        override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String {
            check(permitted())
            files[name] = now to String(bytes)
            return DownloadShelf.FOLDER + name
        }
        override fun mine() = files.entries.mapIndexed { i, entry -> Shelved(i.toLong(), entry.key, entry.value.first) }
        override fun delete(item: Shelved) { files.remove(item.name) }
    }
    private fun begin() = checkNotNull(recorder.begin(emptyMap()))
    private fun export(rec: Recording): String {
        recorder.close(rec, "FINISH", "Done")
        recorder.flag(rec.id)
        recorder.copies.enable(1)
        checkNotNull(recorder.export(shelf))
        return files.entries.last { it.key.endsWith(".json") }.value.second
    }

    private fun chat(vararg messages: String): ScreenView {
        val box = listOf(0, 0, 1000, 2000)
        val rows = messages.mapIndexed { i, text ->
            RawNode("TextView", text = text, bounds = listOf(20, 200 + i * 100, 930, 280 + i * 100))
        } + RawNode("EditText", editable = true, hint = "Message", bounds = listOf(20, 1700, 920, 1830))
        val root = RawNode("FrameLayout", bounds = box, children = rows)
        val window = RawWindow("app", "com.google.android.apps.messaging", "Messages", root, true, box, id = 1)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 2000, { "Messages" }).first).view
    }

    @Test fun secretFieldsStayHiddenAndAllRecordsReachTheShelf() {
        val other = begin()
        other.heard("Unflagged", true)
        recorder.close(other, "FINISH", "Other result")
        val rec = begin()
        val view = chat("Your verification code is 123456")
        val field = ScreenItem(7, "field", text = "old-secret", secret = true, editable = true)
        rec.step(Decision(Act.Type(7, "new-secret"), "Typing"), view.copy(items = view.items + field), 10)
        val json = export(rec)
        assertTrue("123456" in json && "Unflagged" in json)
        assertFalse("old-secret" in json || "new-secret" in json)
        assertFalse(File(dir, rec.id + ".rec").readText().contains("Typing"))
        now += SessionRecorder.EXPORT_DAY_MS + 1
        recorder.sweep(shelf)
        assertTrue(files.isEmpty())
        recorder.deleteAll()
        assertTrue(recorder.ids().isEmpty())
    }

    @Test fun rowsCutFromThePlannerRequestAreNotArchived() {
        // More than the 32 KB planner text holds, so the middle rows are cut.
        val view = ScreenView("app", "Mail", (1..500).map {
            ScreenItem(it, "text", "row-$it " + "a".repeat(90))
        })
        val request = asked("Open Mail", "now", view, emptyList(), emptyList())
        assertFalse("row-250 " in request)
        val rec = begin()
        rec.step(Decision(Act.Tap(1), "Open"), view, 10)
        assertFalse("Middle row persisted despite trimming", "row-250 " in export(rec))
    }

    @Test fun deletingDuringARunCannotRestoreWhatWasAlreadyRecorded() {
        val rec = begin()
        rec.heard("Before deletion", true)
        var done = false
        recorder.deleteAll { done = true }
        assertTrue(done)
        recorder.close(rec, "FINISH", "Done")
        assertFalse(recorder.read(rec.id).toString().contains("Before deletion"))
    }

    @Test fun deletionMustNotReportSuccessWhileARecordingRemains() {
        // A listing failure is also possible on the real device. Fail delete() deterministically here.
        val stuck = File(dir, "stuck.rec")
        assertTrue(stuck.mkdirs())
        File(stuck, "inside").writeText("test")
        var done = false
        recorder.deleteAll { done = true }
        assertFalse(done && recorder.ids().contains("stuck"))
    }

    @Test fun oneFailedRemovalDoesNotKeepOtherExpiredExports() {
        files[SessionRecorder.EXPORT_PREFIX + "a.json"] = now to "a"
        files[SessionRecorder.EXPORT_PREFIX + "b.json"] = now to "b"
        now += SessionRecorder.EXPORT_DAY_MS + 1
        recorder.sweep(object : ExportShelf by shelf {
            override fun delete(item: Shelved) {
                if (item.id == 0L) throw SecurityException()
                shelf.delete(item)
            }
        })
        assertEquals(1, files.size)
    }

    @Test fun slowDownloadWriteDoesNotHoldTheLiveInputLock() {
        val r = recorder
        val rec = begin()
        r.close(rec, "FINISH", "Done")
        r.flag()
        var held: Boolean? = null
        r.copies.enable(1)
        r.export(object : ExportShelf by shelf {
            override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String {
                // heard(), begin() and close() all synchronise on r.
                held = Thread.holdsLock(r)
                return shelf.write(name, bytes, permitted)
            }
        })
        assertEquals(false, held)
    }

    @Test fun oneRecordLimitIsInBytesForNonLatinScreens() {
        val rec = begin()
        val view = ScreenView("app", "Mail", (1..120).map { ScreenItem(it, "text", "$it " + "文".repeat(90)) })
        repeat(10) { rec.step(Decision(Act.Scroll(1, Direction.DOWN), "Read"), view, 10) }
        recorder.close(rec, "FINISH", "Done")
        val length = File(dir, rec.id + ".rec").length()
        assertTrue("Stored $length bytes", length <= SessionRecorder.ONE)
    }

    private var view = LiveView()
    private lateinit var heard: (Hearing) -> Unit
}
