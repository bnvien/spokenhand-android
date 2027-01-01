package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticCopiesTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_700_000_000_000L
    private var enabled = true
    private val jobs = mutableListOf<() -> Unit>()
    private val seal = object : RecordSeal {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private val files = linkedMapOf<String, String>()
    private var beforePublish = {}
    private val shelf = object : ExportShelf {
        override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String? {
            beforePublish()
            if (!permitted()) return null
            files[name] = String(bytes)
            return name
        }
        override fun mine() = files.keys.mapIndexed { i, name -> Shelved(i.toLong(), name, now + i) }
        override fun delete(item: Shelved) { files.remove(item.name) }
    }

    private fun recorder(keep: Int = 50) = SessionRecorder(folder.newFolder(), seal, { enabled }, "test", { now },
        background = { jobs += it }, keep = keep).also { it.mirror = shelf }
    /** Without the lines about times beside each record: TimingLogTest has those. */
    private val records get() = files.filterKeys { !it.endsWith(SessionRecorder.TIMES_TEXT) }
    private fun drain() { while (jobs.isNotEmpty()) jobs.removeAt(0)() }
    private fun run(r: SessionRecorder, request: String = "Ordinary request"): String {
        val rec = r.begin(emptyMap(), request)!!
        rec.step(Decision(Act.Tap(1), "Open"), ScreenView("app", "Reader", listOf(
            ScreenItem(1, "button", "Ordinary target"), ScreenItem(2, "field", "secret-value", secret = true))), 7)
        r.close(rec, "FINISH", "Ordinary result")
        return rec.id
    }

    /** At first a period could also begin by itself, with one update of December 2026. What still runs of it, and of any choice, ends when it was to end. */
    @Test fun aPeriodThatIsRunningKeepsItsEndAfterTheUpdate() {
        // As the version before left it: only the time counts, not how it came about.
        val end = now + 2 * DiagnosticCopies.DAY + 1
        var saved: Long? = end
        var kept: DiagnosticCopies.Keep? = DiagnosticCopies.Keep(now - DiagnosticCopies.DAY, end, now)
        val before = kept
        fun launch() = DiagnosticCopies({ now }, saved, kept, { kept = it }) { saved = it }
        assertEquals(end, launch().active()!!.until)
        assertEquals(end to before, saved to kept)
        now = end - 1
        assertEquals(end, launch().active()!!.until)
        now++
        assertNull(launch().active())
        assertEquals(0L, saved)
    }

    @Test fun nothingBeginsByItself() {
        var saved: Long? = null
        repeat(2) {
            assertNull(DiagnosticCopies({ now }, saved) { saved = it }.active())
            assertEquals(0L, saved)
        }
    }

    @Test fun everyChoiceExpiresExactlyOnceAndAnExplicitOffSurvivesRestart() {
        assertEquals(listOf(1, 7, 30), DiagnosticCopies.periods)
        for (days in DiagnosticCopies.periods) {
            var saved = 0L
            val copies = DiagnosticCopies({ now }) { saved = it }
            copies.enable(days)
            val until = now + days * DiagnosticCopies.DAY
            assertEquals(until, saved)
            now = until - 1
            val restarted = DiagnosticCopies({ now }, saved) { saved = it }
            assertEquals(until, restarted.active()!!.until)
            now++
            assertNull(restarted.active())
            assertEquals(0L, saved)
            restarted.enable(days)
            restarted.disable()
            assertNull(DiagnosticCopies({ now }, saved).active())
        }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticCopies({ now }).enable(2) }
    }

    @Test fun privateStoreIsIndependentAndNeitherAutomaticNorManualWritesBypassOff() {
        val r = recorder()
        val first = run(r, "Private only")
        r.copies.enable(1) // does not make a queued private record readable
        drain()
        assertTrue(files.isEmpty())
        assertTrue("Private only" in r.read(first).toString())
        val second = run(r)
        drain()
        assertEquals(listOf("${SessionRecorder.MIRROR_PREFIX}$second.json"), records.keys.toList())
        val json = records.values.single()
        assertTrue("Ordinary request" in json && "Ordinary target" in json && "Ordinary result" in json)
        assertFalse("Private only" in json || "secret-value" in json)
        val bulk = r.export(shelf)!!
        assertTrue("Private only" in files.getValue(bulk) && "Ordinary request" in files.getValue(bulk))
        val prior = files.toMap()
        r.copies.disable()
        assertNull(r.export(shelf))
        run(r)
        drain()
        assertEquals(prior, files)
        enabled = false
        r.copies.enable(1)
        assertNull(r.begin(emptyMap()))
        assertNull(r.beginVoice("speech", "planner"))
        assertNull(r.export(shelf))
        assertEquals(prior, files)
    }

    @Test fun queuedWritesCannotOutliveExpiryRevocationDeleteOrRecordingOff() {
        for (change in listOf("expiry", "off", "delete", "recording")) {
            val r = recorder()
            r.copies.enable(1)
            val id = run(r)
            when (change) {
                "expiry" -> now += DiagnosticCopies.DAY
                "off" -> { r.copies.disable(); r.copies.enable(1) }
                "delete" -> r.deleteAll()
                "recording" -> { enabled = false; r.stopCapture(); enabled = true; r.copies.enable(1) }
            }
            drain()
            assertTrue(change, files.isEmpty())
            assertEquals(change in setOf("expiry", "off"), id in r.ids())
        }
    }

    @Test fun permissionIsCheckedAgainAtPublicationForJsonAndBulkExport() {
        val r = recorder()
        r.copies.enable(1)
        beforePublish = { now += DiagnosticCopies.DAY }
        run(r)
        drain()
        assertTrue(files.isEmpty())
        r.copies.enable(1)
        assertNull(r.export(shelf))
        assertTrue(files.isEmpty())
        beforePublish = {}
        r.copies.enable(1)
        val pending = r.prepareExport(shelf)!!
        r.copies.disable()
        r.copies.enable(1)
        assertNull(pending())
        val queued = r.prepareExport(shelf)!!
        r.deleteAll()
        drain()
        run(r)
        drain()
        assertNull(queued())
        assertEquals(1, records.size)
        assertTrue(files.keys.all { it.startsWith(SessionRecorder.MIRROR_PREFIX) })
    }

    @Test fun newMirrorsRotateAndOlderEvidenceStays() {
        val legacy = mapOf("airhand-run-old.json" to "earlier", "airhand-run-old-step1.jpg" to "picture",
            "unrelated" to "untouched")
        files.putAll(legacy)
        val r = recorder(1)
        r.copies.enable(1)
        val ids = (1..14).map { now++; run(r).also { drain() } }
        assertEquals(ids.takeLast(12).map { "${SessionRecorder.MIRROR_PREFIX}$it.json" }, records.keys.drop(3))
        assertEquals("the lines go with their record", ids.takeLast(12).map { "${SessionRecorder.MIRROR_PREFIX}$it.timing.txt" }, (files - records.keys).keys.toList())
        r.deleteAll()
        drain()
        assertEquals("the plain delete keeps the copies", 15, records.size)
        now += DiagnosticCopies.DAY
        r.sweep(shelf)
        assertEquals(legacy, files)
    }

    private val added = linkedMapOf<String, Long>()
    private val dated = object : ExportShelf by shelf {
        override fun mine() = added.entries.mapIndexed { i, (name, at) -> Shelved(i.toLong(), name, at) }
        override fun delete(item: Shelved) { added.remove(item.name) }
    }
    private fun copy(n: Int, ending: String = ".json") = SessionRecorder.MIRROR_PREFIX + "%013d-0a1b2c%02x".format(now, n) + ending

    @Test fun copiesGoWhenTheirPeriodIsOverWithoutANewRecordingAndNotBefore() {
        for (days in DiagnosticCopies.periods) {
            val r = recorder()
            r.copies.enable(days)
            val mine = listOf(copy(1), copy(1, "-step1.jpg"), copy(1, "-step12 (1).jpg"), copy(1, "-step1.jpg.bin"), copy(1, "-step12.jpg (1).bin"))
            mine.forEach { added[it] = now }
            now += days * DiagnosticCopies.DAY - 1
            r.sweep(dated)
            assertEquals(mine, added.keys.toList())
            now++
            r.sweep(dated)
            assertTrue(added.isEmpty())
        }
    }

    @Test fun turningCopiesOffEarlyOrChoosingAgainKeepsEachPeriodsOwnEnd() {
        val r = recorder()
        r.copies.enable(7)
        val first = copy(1).also { added[it] = now }
        now += DiagnosticCopies.DAY
        r.copies.disable()
        r.sweep(dated)
        assertEquals(setOf(first), added.keys.toSet())
        r.copies.enable(30)
        val second = copy(2).also { added[it] = now }
        now += 6 * DiagnosticCopies.DAY
        r.sweep(dated)
        assertEquals("the first seven days are over", setOf(second), added.keys.toSet())
        now += 24 * DiagnosticCopies.DAY
        r.sweep(dated)
        assertTrue(added.isEmpty())
    }

    @Test fun theFirstRunAfterAnUpdateFollowsTheChoiceThatIsStillRunning() {
        fun files() { added.clear(); repeat(600) { added[copy(it % 256, "-step${it / 256}.jpg.bin")] = now - (it % 20) * DiagnosticCopies.DAY } }
        val until = now + 3 * DiagnosticCopies.DAY
        var kept: DiagnosticCopies.Keep? = null
        fun launch(saved: Long) = recorder().also { it.copies = DiagnosticCopies({ now }, saved, savedKeep = kept, saveKeep = { k -> kept = k }) }
        files()
        launch(until).sweep(dated)
        assertEquals("a period is running", 600, added.size)
        now = until
        launch(0L).sweep(dated)
        assertTrue(added.isEmpty())
        kept = null
        files()
        launch(0L).sweep(dated)
        assertTrue("no period is running", added.isEmpty())
    }

    @Test fun onlyAirhandsOwnFileNamesAreEverDeleted() {
        val others = listOf("airhand-run-diagnostic-notes.json", "airhand-run-diagnostic-1.json", "my airhand-run-diagnostic-1700000000000-0a1b2c3d.json",
            "airhand-run-diagnostic-1700000000000-0a1b2c3d.json.bak", "airhand-recordings-mine.txt", "holiday.jpg", "airhand-run-old.json")
        val old = "airhand-run-1700000000000-0a1b2c3d-step3.jpg"
        val export = SessionRecorder.EXPORT_PREFIX + "20261221-150000.json"
        (others + old + export + copy(3)).forEach { added[it] = now }
        val r = recorder()
        r.sweep(dated)
        assertEquals(others + old + export, added.keys.toList())
        added[copy(4)] = now
        var done = false
        r.deleteAll(dated, failed = { fail() }) { done = true }
        drain()
        assertTrue(done)
        assertEquals(others, added.keys.toList())
    }

    @Test fun afterTheUpdateOnlyAirhandsOwnShownPicturesGo() {
        val gone = listOf(copy(1, "-step1.jpg"), copy(1, "-step12 (1).jpg"), "airhand-run-1700000000000-0a1b2c3d-step3.jpg")
        val stay = listOf(copy(1), copy(1, "-step1.jpg.bin"), copy(1, "-step1.jpg (1).bin"), "airhand-run-1700000000000-0a1b2c3d.json", "holiday.jpg",
            "airhand-run-notes-step1.jpg", "my " + copy(1, "-step1.jpg"), copy(1, "-step1.jpg.png"), copy(1, "-step.jpg"), SessionRecorder.EXPORT_PREFIX + "20261221-150000.json")
        (gone + stay).forEach { added[it] = now }
        val r = recorder()
        r.copies.enable(7)
        val stuck = object : ExportShelf by dated {
            override fun delete(item: Shelved) = if (item.name == gone[0]) throw SecurityException() else dated.delete(item)
        }
        assertFalse("one is left: again at the next start", r.clearShownPictures(stuck))
        assertEquals(listOf(gone[0]) + stay, added.keys.toList())
        assertTrue(r.clearShownPictures(dated))
        assertEquals(stay, added.keys.toList())
        assertTrue(r.clearShownPictures(dated))
    }

    @Test fun aCopyThatCannotBeDeletedIsReported() {
        added[copy(1)] = now
        val r = recorder()
        var told = ""
        r.deleteAll(object : ExportShelf by dated { override fun delete(item: Shelved) = throw SecurityException() }, failed = { told = "failed" }) { told = "done" }
        drain()
        assertEquals("failed", told)
    }

    @org.junit.Ignore("known: a second choice within the same MediaStore second extends the first picture")
    @Test fun reviewANewPeriodInTheSameSecondDoesNotExtendAnOldPicture() {
        val r = recorder()
        r.copies.enable(1)
        now += 60_020
        val old = copy(1, "-step1.jpg.bin")
        // DownloadShelf.mine gets DATE_ADDED in whole seconds.
        added[old] = now / 1000 * 1000
        r.copies.disable()
        now += 900
        r.copies.enable(30)
        now += DiagnosticCopies.DAY
        r.sweep(dated)
        assertFalse("still visible after a day", old in added)
    }

    @Test fun aThirdChoiceDoesNotKeepAOneDayPictureForThirtyDays() {
        val r = recorder()
        r.copies.enable(30)
        val first = copy(1).also { added[it] = now }
        now += 60_000
        r.copies.disable()
        r.copies.enable(1)
        val picture = copy(2, "-step1.jpg.bin").also { added[it] = now }
        now += 60_000
        r.copies.disable()
        r.copies.enable(7)
        val last = copy(3).also { added[it] = now }
        now += DiagnosticCopies.DAY
        r.sweep(dated)
        assertEquals("Expired picture $picture", setOf(first, last), added.keys.toSet())
        // Each of the others goes at its own end, and not before.
        now += 6 * DiagnosticCopies.DAY - 1
        r.sweep(dated)
        assertEquals(setOf(first, last), added.keys.toSet())
        now++
        r.sweep(dated)
        assertEquals(setOf(first), added.keys.toSet())
        now += 23 * DiagnosticCopies.DAY
        r.sweep(dated)
        assertTrue(added.isEmpty())
    }

    @Test fun everyChoiceOutlivesARestartAndIsForgottenOnceAllBeforeItIsOver() {
        var saved: Long? = null
        var stored = ""
        var kept: DiagnosticCopies.Keep? = null
        fun launch() = DiagnosticCopies({ now }, saved, kept?.copy(past = DiagnosticCopies.read(stored)), { kept = it; stored = DiagnosticCopies.write(it.past) }) { saved = it }
        val times = mutableListOf<Pair<Long, Long>>()
        for (days in listOf(7, 1, 30, 1, 7)) { launch().enable(days); times += now to now + days * DiagnosticCopies.DAY; now += 60_000 }
        // The one-day ones are over and nothing was cleaned up before the next choice.
        now += 2 * DiagnosticCopies.DAY
        launch().enable(1)
        for ((made, end) in times) assertEquals("$made", now >= end, launch().expired(made + 1_000))
        now += 40 * DiagnosticCopies.DAY
        launch().enable(1)
        assertEquals("", stored)
        assertTrue(times.all { (made, _) -> launch().expired(made + 1_000) })
        assertFalse(launch().expired(now))
    }
}
