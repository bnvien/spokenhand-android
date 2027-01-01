package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What the recorder keeps and leaves out. Synthetic data only, reversible test seal. */
class SessionRecorderRecheckTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = File(temp.root, "records")
    private var now = 1_700_000_000_000L
    private var enabled = true
    private val seal = object : RecordSeal {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private fun recorder(keep: Int = SessionRecorder.KEEP, limit: Long = SessionRecorder.LIMIT) =
        SessionRecorder(dir, seal, { enabled }, "test", { now++ }, background = { it() }, keep = keep, limit = limit)
    private val recorder by lazy { recorder() }
    private val files = mutableMapOf<String, String>()
    private val shelf = object : ExportShelf {
        override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String { check(permitted()); files[name] = String(bytes); return name }
        override fun mine() = files.keys.mapIndexed { i, name -> Shelved(i.toLong(), name, now) }
        override fun delete(item: Shelved) { files.remove(item.name) }
    }
    private fun exported(): String { files.clear(); recorder.copies.enable(1); val name = checkNotNull(recorder.export(shelf)); return files.getValue(name) }

    @Test fun exportAfterDeleteAllHoldsBothLaterRequests() {
        val a = checkNotNull(recorder.begin(emptyMap(), "Alpha request"))
        recorder.close(a, "FINISH", "Alpha done")
        recorder.flag(a.id, "Alpha note")
        recorder.deleteAll()
        val b = checkNotNull(recorder.begin(emptyMap(), "Bravo request"))
        recorder.close(b, "FINISH", "Bravo done")
        val c = checkNotNull(recorder.begin(emptyMap(), "Charlie request"))
        recorder.close(c, "FINISH", "Charlie done")
        recorder.flag()
        val json = exported()
        assertTrue("Charlie request" in json && "Charlie done" in json)
        assertFalse("Alpha" in json)
        assertTrue("Bravo" in json)
    }

    @Test fun retentionKeepsTheNewestByCountAndBytes() {
        val counted = recorder(keep = 3)
        val ids = (1..5).map { i ->
            val rec = checkNotNull(counted.begin(emptyMap(), "Request"))
            counted.close(rec, "FINISH", "Done")
            rec.id
        }
        assertEquals(ids.takeLast(3), counted.ids())
        File(temp.root, "records").deleteRecursively()
        val small = recorder(limit = 4_000)
        repeat(8) {
            val rec = checkNotNull(small.begin(emptyMap(), "Request " + "x".repeat(800)))
            small.close(rec, "FINISH", "Done")
        }
        val total = dir.listFiles { f -> f.name.endsWith(".rec") }!!.sumOf { it.length() }
        assertTrue("Folder holds $total bytes", total <= 4_000)
        assertTrue(small.ids().isNotEmpty())
    }

    @Test fun recordingOffOrSwitchedOffMidRunKeepsNothing() {
        enabled = false
        recorder.heard("Pending words before on", true)
        assertNull(recorder.begin(emptyMap()))
        enabled = true
        val rec = checkNotNull(recorder.begin(emptyMap()))
        assertFalse("Pending" in rec.json().toString())
        enabled = false
        recorder.close(rec, "FINISH", "Done")
        assertTrue(recorder.ids().isEmpty())
    }

    @Test fun recordingKeepsOrdinaryDigits() {
        val rec = checkNotNull(recorder.begin(emptyMap()))
        val view = ScreenView("app", "Mail", listOf(
            ScreenItem(1, "field", "", hint = "Enter code", editable = true),
            ScreenItem(2, "field", "", hint = "Message", editable = true),
            ScreenItem(3, "text", "Ref 4 8 2 9 1 3")))
        rec.step(Decision(Act.Type(1, "482913"), "Typing 482913"), view, 1, view.items)
        rec.step(Decision(Act.Type(2, "Meet at 4829 Main"), "Typing"), view, 1, view.items)
        recorder.close(rec, "FINISH", "Done")
        recorder.flag(rec.id)
        val json = exported()
        assertTrue("4829" in json && "4 8 2 9" in json)
    }

    private class Remote(private val decision: Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "remote", "Remote", Runs.CLOUD, provider = "Remote")
        val requests = mutableListOf<String>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            requests += asked(goal, "now", view, history, apps)
            return decision
        }
    }

    @Test fun remotePlannerSeesTheSameRequestAndDecisionWithRecordingOnOrOff() {
        // More than the 32 KB planner text holds, so the middle rows are cut.
        val view = ScreenView("app", "Mail", (1..500).map { ScreenItem(it, "text", "row-$it " + "a".repeat(90)) })
        val decision = Decision(Act.Tap(1), "Open")
        val permit = AccessWindow.agent({ 1L }) { true }
        val plain = Remote(decision)
        val off = plain.next("Open Mail", view, emptyList(), emptyList(), permit, "run")
        val rec = checkNotNull(recorder.begin(emptyMap()))
        val wrapped = Remote(decision)
        val on = RecordingBrain(wrapped, rec).next("Open Mail", view, emptyList(), emptyList(), permit, "run")
        assertSame(decision, off)
        assertSame(decision, on)
        assertEquals(plain.requests, wrapped.requests)
        recorder.close(rec, "FINISH", "Done")
        recorder.flag(rec.id)
        exported()
        @Suppress("UNCHECKED_CAST")
        val screen = ((recorder.read(rec.id)!!["steps"] as List<Map<String, Any?>>).single()["screen"] as List<String>)
        // The sanitized record keeps the full view, not only the rows the planner was sent.
        val sentRefs = Regex("""row-(\d+) """).findAll(wrapped.requests.single()).map { it.groupValues[1].toInt() }.toList()
        val keptRefs = screen.map { it.substringBefore(" |").toInt() }
        val step = (recorder.read(rec.id)!!["steps"] as List<*>).single() as Map<*, *>
        assertNull(step["planner_fitted_refs"])
        assertTrue(sentRefs.size in 1 until 500 && 250 !in sentRefs)
        assertEquals((1..500).toList(), keptRefs)
        assertEquals(SessionRecorder.screen(view), screen)
    }

    @Test fun aNoteOnlyTouchesItsOwnRecording() {
        val a = checkNotNull(recorder.begin(emptyMap(), "First"))
        recorder.close(a, "FINISH", "Done")
        val b = checkNotNull(recorder.begin(emptyMap(), "Second"))
        recorder.close(b, "FINISH", "Done")
        recorder.flag(a.id, "Wrong place")
        assertEquals("Wrong place", recorder.read(a.id)?.get("note"))
        assertEquals(false, recorder.read(b.id)?.get("flagged"))
        assertNull(recorder.read(b.id)?.get("note"))
    }
}
