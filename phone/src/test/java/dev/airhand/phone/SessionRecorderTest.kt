package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The session recorder: what it keeps, what it never keeps, where it goes, and that a run is the same without it. */
class SessionRecorderTest {
    @get:Rule val folder = TemporaryFolder()
    private val seal = object : RecordSeal {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }
    private var on = true
    private var now = 1_700_000_000_000L
    private var tick = 0L
    private val dir get() = File(folder.root, "recordings")
    private fun recorder(keep: Int = SessionRecorder.KEEP, limit: Long = SessionRecorder.LIMIT, sealer: RecordSeal = seal) =
        SessionRecorder(dir, sealer, { on }, "0.6.0", { now }, { tick += 7; tick }, { it() }, keep, limit)

    private val inbox = ScreenView("com.example.mail", "Mail", listOf(
        ScreenItem(1, "heading", "Inbox"),
        ScreenItem(2, "field", hint = "Password", editable = true, secret = true, text = "hunter2"),
        ScreenItem(3, "text", "Your verification code is 482913"),
        ScreenItem(4, "field", hint = "Enter code", editable = true),
        ScreenItem(5, "button", "Sign in", tappable = true)))

    private class Shelf(var clock: () -> Long) : ExportShelf {
        val files = mutableMapOf<String, Pair<ByteArray, Long>>()
        override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String { check(permitted()); files[name] = bytes to clock(); return DownloadShelf.FOLDER + name }
        override fun mine() = files.entries.mapIndexed { i, (name, value) -> Shelved(i.toLong(), name, value.second) }
        override fun delete(item: Shelved) { files.remove(item.name) }
    }

    private fun session(r: SessionRecorder, words: String = "Sign in to mail", flag: Boolean = false): String {
        r.observe(LiveEvent.Heard(words.take(4), final = false))
        r.observe(LiveEvent.Heard(words))
        val rec = checkNotNull(r.begin(mapOf("brain" to "fake Test")))
        rec.step(Decision(Act.Type(4, "482913"), "Typing the code"), inbox, 120)
        rec.step(Decision(Act.Tap(5), "Signing in", Effect.COMMIT), inbox, 80)
        rec.result("Changed")
        r.close(rec, "FINISH", "Signed in.")
        if (flag) r.flag(rec.id)
        return rec.id
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun recordsWordsStepsQuestionsNoticeAndOutcomeWithoutSecrets() {
        val r = recorder()
        r.observe(LiveEvent.Heard("Sign", final = false))
        r.observe(LiveEvent.Heard("Sign in to mail"))
        val rec = checkNotNull(r.begin(mapOf("brain" to "openai gpt")))
        val brain = RecordingBrain(object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
                if (history.isEmpty()) Decision(Act.Type(4, "482913"), "Typing the code") else Decision(Act.Tap(5), "Signing in", Effect.COMMIT, kind = AgentGate.Kind.SEND)
        }, rec)
        val permit = AccessWindow.agent({ 1L }) { true }
        val first = brain.next("Sign in", inbox, emptyList(), listOf("Mail"), permit, "run")
        r.observe(LiveEvent.Said("Which account?", question = true))
        r.observe(LiveEvent.Heard("The work one"))
        brain.next("Sign in", inbox, listOf(Turn(first, "Typed")), listOf("Mail"), permit, "run")
        rec.event("stop", "Stop")
        r.observe(LiveEvent.Result("Signed in."))
        r.close(rec, "FINISH", "Signed in.")
        assertEquals(rec.id, r.last)

        val raw = String(File(dir, rec.id + ".rec").readBytes())
        assertFalse("stored sealed", "Inbox" in raw)
        val body = checkNotNull(r.read(rec.id))
        val text = EngineJson.write(body)
        assertFalse(text, "hunter2" in text)
        assertTrue(text, "482913" in text)
        assertTrue("the kind of the final step: $text", "COMMIT_SEND" in text)
        assertEquals(listOf("Sign in to mail", "The work one"), (body["heard"] as List<Map<String, Any?>>).map { it["text"] })
        val steps = body["steps"] as List<Map<String, Any?>>
        assertEquals(listOf("Type", "Tap"), steps.map { it["operation"] })
        assertEquals("Typed", steps[0]["result"])
        assertEquals("Signed in.", steps[1]["result"])
        assertTrue(steps.all { it["decide_ms"] != null && it["start_ms"] != null && it["end_ms"] != null && it["screen"] is List<*> })
        assertEquals("#5 Sign in", steps[1]["target"])
        val kinds = (body["events"] as List<Map<String, Any?>>).map { it["kind"] }
        assertTrue(kinds.toString(), kinds.containsAll(listOf("question", "stop", "result")))
        assertEquals("FINISH", (body["outcome"] as Map<String, Any?>)["state"])
        assertEquals("0.6.0", body["app_version"])
        assertEquals("openai gpt", (body["engines"] as Map<String, Any?>)["brain"])
        assertEquals(false, body["flagged"])
    }

    @Test fun oldResearchOperationsInSavedStepsStayReadable() {
        val id = session(recorder())
        val file = File(dir, "$id.rec")
        val text = seal.open(file.readBytes()).decodeToString().replace("\"Type\"", "\"AskLightResearcher\"")
            .replace("\"Tap\"", "\"AskDeepResearcher\"")
        file.writeBytes(seal.seal(text.toByteArray()))
        val steps = recorder().read(id)!!["steps"] as List<*>
        assertEquals(listOf("AskLightResearcher", "AskDeepResearcher"), steps.map { (it as Map<*, *>)["operation"] })
    }

    @Test fun keepsTheLastFiftyAndStaysUnderItsSize() {
        val r = recorder()
        val ids = (1..55).map { now += 1000; session(r) }
        assertEquals(ids.takeLast(50), r.ids())
        val small = recorder(limit = 3_000)
        small.deleteAll()
        repeat(10) { now += 1000; session(small) }
        assertTrue(dir.listFiles { f -> f.name.endsWith(".rec") }!!.sumOf { it.length() } <= 3_000)
        assertTrue(small.ids().isNotEmpty())
        // One huge recording is cut to fit.
        val rec = checkNotNull(small.begin(emptyMap()))
        val big = inbox.copy(items = (1..400).map { ScreenItem(it, "text", "row $it " + "x".repeat(190)) })
        repeat(20) { rec.step(Decision(Act.Tap(1), "Next"), big, 1) }
        small.close(rec, "FINISH", "")
        assertTrue(File(dir, rec.id + ".rec").length() <= SessionRecorder.ONE + 1_000)
    }

    @Test fun thumbsDownFlagsAndKeepsAShortNote() {
        val r = recorder()
        val first = session(r)
        now += 1000
        val second = session(r)
        r.flag()
        assertEquals(true, r.read(second)!!["flagged"])
        assertEquals(false, r.read(first)!!["flagged"])
        r.flag(second, "It texted the wrong Lan")
        assertEquals("It texted the wrong Lan", r.read(second)!!["note"])
    }

    @Test fun deleteAllErasesEveryRecording() {
        val r = recorder()
        repeat(3) { now += 1000; session(r) }
        var done = false
        r.deleteAll { done = true }
        assertTrue(done)
        assertTrue(r.ids().isEmpty())
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun exportWritesAllSessionsToDownloadAirhandAndDropsOldExports() {
        assertEquals("Download/Airhand/", DownloadShelf.FOLDER)
        val r = recorder()
        val shelf = Shelf { now }
        r.copies.enable(1)
        assertNull(r.export(shelf))
        val a = session(r, flag = true); now += 1000
        val b = session(r); now += 1000
        val c = session(r, "Text Ana", flag = true)
        shelf.files["airhand-recordings-old.json"] = ByteArray(1) to now - 25 * 3600_000L
        shelf.files["airhand-recordings-new.json"] = ByteArray(1) to now - 3600_000L
        shelf.files["someone-else.json"] = ByteArray(1) to now - 99 * 3600_000L
        val where = checkNotNull(r.export(shelf))
        assertTrue(where, where.startsWith("Download/Airhand/airhand-recordings-") && where.endsWith(".json"))
        assertFalse("airhand-recordings-old.json" in shelf.files)
        assertTrue("airhand-recordings-new.json" in shelf.files && "someone-else.json" in shelf.files)
        val body = checkNotNull(EngineJson.read(String(shelf.files.getValue(where.removePrefix(DownloadShelf.FOLDER)).first)))
        assertEquals("airhand-sessions/1", body["format"])
        assertEquals(listOf(a, b, c), (body["sessions"] as List<Map<String, Any?>>).map { it["id"] })
        // A day later the app deletes it.
        now += SessionRecorder.EXPORT_DAY_MS + 1
        r.sweep(shelf)
        assertTrue(shelf.files.keys.none { it.startsWith("airhand-recordings-") })
    }

    @Test fun offRecordsNothing() {
        on = false
        val r = recorder()
        r.observe(LiveEvent.Heard("Text Ana"))
        assertNull(r.begin(emptyMap()))
        assertTrue(r.ids().isEmpty())
    }

    /** A run that maps an app: its fixed lines and the model's words for what a press did, held to the same switches, and counted by itself. */
    @Suppress("UNCHECKED_CAST")
    @Test fun aRunThatMapsAnAppHasARecordAndPushesOutNone() {
        fun map(r: SessionRecorder): String {
            val rec = r.beginMap("claude-sonnet")!!
            rec.times!!.add("AirhandTiming", "Map press kind=button page=same")
            rec.event("map_press", "changed: Follow: the button says Following")
            r.close(rec, "ENDED", "surprise")
            return rec.id
        }
        val r = recorder(keep = 5)
        val calls = (1..5).map { now += 1000; session(r) }
        val maps = (1..14).map { now += 1000; map(r) }
        assertEquals("no request is lost, and of the maps the last ten stay", (calls + maps.takeLast(10)).toSet(), r.ids().toSet())
        assertEquals("a thumbs-down still means the request", calls.last(), r.last)
        val body = r.read(maps.last())!!
        assertEquals("changed: Follow: the button says Following", (body["events"] as List<Map<String, Any?>>).single()["text"])
        assertEquals("surprise", (body["outcome"] as Map<String, Any?>)["summary"])
        assertTrue("Map press kind=button" in r.readTimes(maps.last())!!)
        assertNull("its lines go with it", r.readTimes(maps.first()))
        repeat(5) { now += 1000; session(r) }
        assertEquals("nor do requests push out the maps", maps.takeLast(10), r.ids().filter { it in maps })
        assertNotNull(r.readTimes(maps.last()))
        val open = r.beginMap("x")!!
        r.deleteAll()
        r.close(open, "ENDED", "done")
        assertTrue("deleted while it runs, nothing of it is kept", r.ids().isEmpty())
        on = false
        assertNull(r.beginMap("x"))
    }

    @Test fun recordingsAreOutsideBackup() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("android:allowBackup=\"false\"" in manifest)
        assertTrue("android:dataExtractionRules=\"@xml/no_backup\"" in manifest)
        val rules = File("src/main/res/xml/no_backup.xml").readText()
        assertEquals(2, Regex("""<exclude domain="file" path="\."/>""").findAll(rules).count())
        assertEquals(2, Regex("""<exclude domain="root" path="\."/>""").findAll(rules).count())
        assertTrue(Regex("""File\(noBackupFilesDir, "recordings"\)""").containsMatchIn(
            File("src/main/java/dev/airhand/phone/PhoneApp.kt").readText()))
    }

    // The same scripted run, with recording on and off, takes the same steps to the same result.
    @Test fun decisionsAreIdenticalWithRecordingOnAndOff() {
        fun run(record: Boolean): Pair<List<String>, String> {
            val mail = ScreenView("m", "Mail", listOf(ScreenItem(1, "text", "Inbox", tappable = true), ScreenItem(2, "button", "Compose", tappable = true)))
            val done = mutableListOf<String>()
            val hands = object : Hands {
                override fun apps() = listOf("Mail")
                override fun observe() = mail
                override fun perform(act: Act, view: ScreenView): Done { done += act.toString(); return Done.Changed(mail) }
            }
            var calls = 0
            val plain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                    calls++
                    done += "plan " + history.map { it.result }
                    return when (calls) {
                        1 -> Decision(Act.Tap(1), "Opening the inbox")
                        2 -> Decision(Act.Scroll(null, Direction.DOWN), "Looking further")
                        else -> Decision(Act.Finish("The inbox is open.", "Inbox"), "Done")
                    }
                }
            }
            val r = recorder()
            val rec = if (record) r.begin(emptyMap()) else null
            val brain: Brain = rec?.let { RecordingBrain(plain, it) } ?: plain
            val result = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true }) { }.start("Open my inbox", "run")
            rec?.let { r.close(it, result.state.name, result.summary) }
            if (record) assertEquals(1, r.ids().size) else assertTrue(r.ids().isEmpty())
            return done to (result.state.name + " " + result.summary)
        }
        val plain = run(false)
        assertTrue(plain.toString(), plain.first.any { "Tap" in it } && plain.first.any { "Scroll" in it })
        assertEquals(plain, run(true))
    }
}
