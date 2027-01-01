package dev.airhand.phone

import android.text.InputType
import java.util.Base64
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** No Android capture or network. The same sentinel stands in for a full frame and a native crop. */
class PictureGuardTest {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val pixels = ByteArray(240) { (it * 17).toByte() }
    private val encoded = Base64.getEncoder().encodeToString(pixels)
    private val box = listOf(0, 0, 1000, 1000)
    private val normal = RawNode("EditText", hint = "Quantity", text = "42", editable = true, bounds = box)
    private val secret = RawNode("EditText", password = true, text = "synthetic-value", editable = true, bounds = box)
    private val area = Act.LookCloser(0, 0, 200, 200)
    private val wait = Decision(Act.Wait, "Wait")
    private fun window(root: RawNode?, id: Int = 1, kind: String = "app", bounds: List<Int> = box) =
        RawWindow(kind, "fixture", "", root, focused = id == 1, bounds = bounds, id = id)
    private val clear = listOf(window(normal))
    private val layout = TaskFrames.Layout(1000, 1000, listOf(1 to box))
    private fun summary(windows: List<RawWindow>) =
        ScreenReader.summarize(windows, 1000, 1000, { "Fixture" }).first!!
    private val unsafe = mapOf(
        "under dialog" to listOf(window(normal, 2, "dialog"), window(secret)),
        "past summary" to listOf(window(RawNode("List", children = List(130) {
            RawNode("Button", text = "Row $it", clickable = true, bounds = listOf(0, it * 7, 900, it * 7 + 6))
        } + secret))),
        "scrolled out in part" to listOf(window(RawNode("List", children = listOf(normal,
            RawNode("EditText", hint = "PIN", visible = false, bounds = listOf(0, 900, 900, 1100)))))),
        "split" to listOf(window(normal, bounds = listOf(0, 0, 490, 1000)),
            window(secret, 2, bounds = listOf(510, 0, 1000, 1000))),
        "second window" to clear + window(secret, 2),
        "missing child" to listOf(window(RawNode("List", children = listOf(normal, RawNode("View", unread = true))))),
        "unread window" to clear + window(null, 2),
        "unread focus" to clear + RawWindow("dialog", "fixture", "", normal, inputUnread = true),
        "keyboard" to clear + window(secret, 2, "keyboard"),
        "overlay" to clear + window(secret, 2, "overlay"),
        "unread for the most part" to clear + window(RawNode("List", bounds = box, children = listOf(RawNode("View", unread = true, bounds = listOf(0, 0, 1000, 900)))), 2),
        "unread and nowhere" to clear + window(RawNode("List", bounds = box, children = listOf(RawNode("View", unread = true, bounds = listOf(40, 900, 40, 900)))), 2),
        "blocked behind" to clear + window(RawNode("View", text = "Password Manager"), 2)
    )

    private inner class Screen {
        var windows = clear
        var reads = 0
        var clears = 0
        var captures = 0
        val guard = PictureGuard({ reads++; windows }, { clears++ })
        fun capture(during: () -> Unit = {}) = guard.capture(layout) {
            captures++
            during()
            TaskFrames.Picture(pixels, intArrayOf(1))
        }
        fun view(at: Long = 200): ScreenView {
            val picture = checkNotNull(capture())
            return summary(windows).view.copy(image = picture.bytes,
                frame = FrameStamp(at, picture.samples, 1000 to 1000, checkNotNull(picture.ticket)))
        }
    }

    @Test fun passwordInputTypesIncludeTheImeAndLeaveOrdinaryNumbersAlone() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            assertTrue(LiveScreen.passwordType(InputType.TYPE_CLASS_TEXT or variation))
        }
        assertTrue(LiveScreen.passwordType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(LiveScreen.passwordType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL))
        assertFalse(LiveScreen.passwordType(InputType.TYPE_CLASS_TEXT))
    }

    /** A shortcut that goes ahead of its picture is held to the same: where no picture would be given, the reading is not clear. */
    @Test fun whatVetoesAPictureAlsoVetoesTheReadingAlone() {
        assertTrue(PictureBlock.clear(clear))
        for ((name, windows) in unsafe) {
            assertNull(name, Screen().also { it.windows = windows }.capture())
            assertFalse(name, PictureBlock.clear(windows))
        }
    }

    @Test fun everyWindowVetoesBeforeCaptureAndBeforeTextClipping() {
        for ((name, windows) in unsafe) {
            val summary = summary(windows)
            assertTrue(name, ScreenReader.hidesImage(summary))
            val offered = summary.view.copy(image = pixels)
            assertNull(name, offered.picture)
            assertFalse(name, CloserLook.safe(windows))
            assertNotNull(name, CloserLook.refusal(offered, area))
            val context = asked("Describe", "now", offered, emptyList(), emptyList())
            assertTrue(name, "No picture available" in context && "Ask the owner" in context || "\"picture\":\"Not here yet." in context)
            assertFalse(name, "synthetic-value" in context)
            val screen = Screen().also { it.windows = windows }
            assertNull(name, screen.capture())
            assertEquals(name, 0, screen.captures)
            assertEquals(name, 1, screen.clears)
        }
        val field = summary(listOf(window(secret))).view
        assertTrue(field.items.single().secret)
        assertTrue(field.items.single().text.isEmpty())
        assertTrue(AgentGate.classify(field, emptyList(), Decision(Act.Type(1, "x"), "type")) is AgentGate.Check.HandOver)
        assertNull(PrivateScreens.notice(field)) // Other controls on the page stay available.
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(summary(clear).view, emptyList(),
            Decision(Act.Type(1, "12"), "type")))
    }

    @Test fun bothEventOrdersAndNoEventRequireALiveCheckEvenForACachedFrame() {
        val readAt = 100L
        for (event in listOf(0L, readAt - 1, readAt, readAt + 1)) for ((name, windows) in unsafe) {
            val screen = Screen()
            val held = screen.view()
            val frame = TaskFrames.Frame(held.frame!!, pixels)
            val case = "$name event=$event read=$readAt"
            assertSame(case, pixels, frame.deliver(event, readAt, false))
            val checks = screen.reads
            screen.windows = windows
            assertNull(case, frame.deliver(event, readAt, false))
            assertTrue(case, screen.reads > checks)
            assertEquals(case, 1, screen.clears)
            screen.windows = clear
            assertNull(case, frame.deliver(event, readAt, false))
            assertNull(case, held.picture)
            assertNull(case, screen.guard.adopt(held))
            assertSame(case, pixels, screen.view().picture)
        }
    }

    @Test fun theExistingIdentifierCheckDoesNotBecomeANewPageBlock() {
        val settings = RawWindow("app", "com.android.settings", "Status",
            RawNode("TextView", text = "Wi-Fi MAC address: AA:BB:CC:DD:EE:FF", bounds = box), true, box, id = 1)
        val screen = Screen().also { it.windows = listOf(settings) }
        val frame = TaskFrames.Frame(screen.view().frame!!, pixels)
        assertSame(pixels, frame.deliver(99, 100, false))
        assertNull(frame.deliver(100, 100, false))
        assertNull(frame.deliver(0, 100, false))
    }

    @Test fun aChangeDuringCaptureOrAnUnknownReadRetiresAllEarlierCopies() {
        for (windows in unsafe.values) {
            val screen = Screen()
            val old = screen.view()
            assertNull(screen.capture { screen.windows = windows })
            screen.windows = clear
            assertNull(old.picture)
        }
        for (windows in listOf(emptyList(), clear + window(null, 2, "system"), clear + window(normal, 2))) {
            val screen = Screen().also { it.windows = windows }
            assertNull(screen.capture())
            assertEquals(0, screen.captures)
        }
        val broken = PictureGuard({ error("unreadable") }, {})
        assertNull(broken.capture(layout) { error("unreachable") })
        val screen = Screen()
        val cached = screen.view()
        assertNull(screen.guard.capture(layout) { null })
        assertNull(cached.picture)
        val next = screen.view()
        val protected = TaskFrames.Picture(byteArrayOf(), intArrayOf())
        assertSame(protected, screen.guard.capture(layout) { protected })
        assertNull(next.picture)
        assertNull(TaskFrames.Frame(screen.view().frame!!, pixels).deliver(200, 100, false))
        assertNull(TaskFrames.Frame(screen.view().frame!!, pixels).deliver(0, 100, true))
    }

    /** Android refuses a second picture of a window within a third of a second. That is no sign about the page. */
    @Test fun aPictureTakenTooSoonLeavesTheEarlierOneOfTheSamePage() {
        val screen = Screen()
        val earlier = screen.view()
        assertThrows(TaskFrames.NotNow::class.java) { screen.guard.capture(layout) { throw TaskFrames.NotNow() } }
        assertSame(pixels, earlier.picture)
        assertEquals(0, screen.clears)
    }

    /** "Too soon" hides whatever else Android would have said, so the screen itself decides. */
    @Test fun tooSoonNeverShieldsAPageThatTurnedPrivate() {
        for ((name, windows) in unsafe) {
            val screen = Screen()
            val earlier = screen.view()
            assertThrows(name, TaskFrames.NotNow::class.java) { screen.guard.capture(layout) { screen.windows = windows; throw TaskFrames.NotNow() } }
            assertEquals(name, 1, screen.clears)
            screen.windows = clear
            assertNull(name, earlier.picture)
        }
    }

    @Test fun protectedAndFailedPicturesStillWithdrawEveryEarlierOne() {
        for (outcome in listOf(TaskFrames.Picture(byteArrayOf(), intArrayOf()), null)) {
            val screen = Screen()
            val earlier = listOf(screen.view(), screen.view(300))
            screen.guard.capture(layout) { outcome }
            assertTrue(earlier.all { it.picture == null })
        }
        val screen = Screen()
        val earlier = screen.view()
        assertNull(screen.guard.capture(layout) { error("broken") })
        assertNull(earlier.picture)
    }

    /** An event arrived during every read of the screen, and nothing private was seen: not verified, so not given, and not withdrawn. */
    @Test fun aRestlessScreenGivesNoPictureNowAndKeepsTheEarlierOne() {
        var restless = false
        var windows = clear
        var clears = 0
        val guard = PictureGuard({ if (restless) null else windows }, { clears++ })
        val taken = checkNotNull(guard.capture(layout) { TaskFrames.Picture(pixels, intArrayOf(1)) })
        val view = summary(clear).view.copy(image = taken.bytes, frame = FrameStamp(200, taken.samples, 1000 to 1000, taken.ticket))
        restless = true
        assertNull(view.picture)
        assertNull(TaskFrames.Frame(view.frame!!, pixels).deliver(0, 100, false))
        var asked = false
        assertThrows(TaskFrames.NotNow::class.java) { guard.capture(layout) { asked = true; TaskFrames.Picture(pixels, intArrayOf(1)) } }
        assertFalse(asked)
        assertEquals(0, clears)
        restless = false
        assertSame(pixels, view.picture)
        windows = clear + window(secret, 2)
        assertNull(view.picture)
        windows = clear
        assertNull(view.picture)
        assertEquals(1, clears)
    }

    /** Something moved after the picture: it goes out only marked for a second reading of the controls, and every veto stands. */
    @Test fun aPictureFromBeforeAnEventIsGivenOnlyAsUnconfirmed() {
        val screen = Screen()
        val frame = TaskFrames.Frame(screen.view().frame!!, pixels)
        assertNull(frame.deliver(300, 100, false))
        assertSame(pixels, frame.unconfirmed(false))
        assertNull(frame.unconfirmed(true))
        assertNull(TaskFrames.Frame(screen.view().frame!!, byteArrayOf()).unconfirmed(false))
        for ((name, windows) in unsafe) {
            screen.windows = clear
            val held = TaskFrames.Frame(screen.view().frame!!, pixels)
            screen.windows = windows
            assertNull(name, held.unconfirmed(false))
            screen.windows = clear
            assertNull(name, held.unconfirmed(false))
        }
        val shown = TaskFrames.Frame(screen.view().frame!!, pixels)
        screen.windows = listOf(RawWindow("app", "com.android.settings", "Status",
            RawNode("TextView", text = "Wi-Fi MAC address: AA:BB:CC:DD:EE:FF", bounds = box), true, box, id = 1))
        assertNull("Device identifiers", shown.unconfirmed(false))
    }

    @Test fun anInterveningPasswordEventRevokesEvenAnInFlightCaptureOfTheSameLayout() {
        val screen = Screen()
        val before = screen.view()
        assertNull(screen.capture { screen.guard.reject(PictureBlock.PRIVATE) })
        assertNull(before.picture)
        assertSame(pixels, screen.view().picture)
    }

    @Test fun primedOverviewAndCropAreRevokedTogether() {
        val screen = Screen()
        val original = Screen().view()
        val prior = checkNotNull(screen.guard.adopt(original))
        val current = screen.view(300)
        val crop = CloserLook(current, area, pixels)
        fun parts() = crop.parts(pixels, null, ServiceTier.DEFAULT, "android_step", "image/jpeg")
        assertTrue(encoded in parts().toString())
        screen.windows = clear + window(secret, 2)
        assertFalse(crop.matches(current))
        assertNull(crop.bytes)
        assertThrows(IllegalArgumentException::class.java) { parts() }
        assertNull(prior.picture)
        assertNull(current.picture)
    }

    @Test fun lateVetoRemovesEncodedPixelsAtTransportAndOnRetry() {
        val screen = Screen()
        val view = screen.view()
        val ticket = view.frame!!.ticket!!
        val payload = encoded.toByteArray()
        assertSame(payload, ticket.payload(payload) { error("unexpected fallback") })
        screen.windows = listOf(window(secret))
        assertNull(view.picture)
        val refused = ticket.payload(payload) { it.toByteArray() }
        assertFalse(encoded in String(refused))
        screen.windows = clear
        val retry = ticket.payload(payload) { it.toByteArray() }
        assertEquals(payload.size, retry.size)
        assertTrue(String(retry).trim() == PictureBlock.PRIVATE.note)
    }

    @Test fun queuedPicturesAndJsonNeedTheOriginalChoiceAndAnActiveRecording() {
        val seal = object : RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }
        for (change in listOf("off", "disabled", "renewed", "expiry", "delete", "after_json", "staged_picture", "none")) {
            val files = mutableListOf<String>()
            val jobs = mutableListOf<() -> Unit>()
            var now = 1_700_000_000_000L
            val r = SessionRecorder(folder.newFolder(), seal, { true }, "test", { now }, background = { jobs += it })
            if (change != "off") r.copies.enable(1)
            val screen = Screen()
            var staged = false
            r.mirror = object : ExportShelf {
                override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String? {
                    if (change == "staged_picture" && name.endsWith(".jpg.bin")) {
                        staged = true
                        screen.guard.reject(PictureBlock.PRIVATE)
                    }
                    if (!permitted()) return null
                    // The times of the record go first, in a file of their own.
                    if (name.endsWith(SessionRecorder.TIMES_TEXT)) return name
                    files += name
                    if (change == "after_json") r.copies.disable()
                    return name
                }
                override fun mine() = emptyList<Shelved>()
                override fun delete(item: Shelved) = error("unexpected")
            }
            val rec = r.begin(emptyMap())!!
            val view = screen.view()
            val reads = screen.reads
            rec.step(wait, view, 1)
            rec.prepareMirror { true }
            if (change == "off") assertEquals(reads, screen.reads)
            r.close(rec, "FINISH", "Done")
            when (change) {
                "disabled" -> r.stopCapture()
                "renewed" -> { r.copies.disable(); r.copies.enable(1) }
                "expiry" -> now += DiagnosticCopies.DAY
                "delete" -> r.deleteAll()
            }
            jobs.forEach { it() }
            assertEquals(change == "staged_picture", staged)
            val base = SessionRecorder.MIRROR_PREFIX + rec.id
            val expected = when (change) {
                "after_json", "staged_picture" -> listOf("$base.json")
                "none" -> listOf("$base.json", "$base-step1.jpg.bin")
                else -> emptyList()
            }
            assertEquals(change, expected, files)
        }
    }

    /** On a page that never rests something changes during every read. Two whole reads of the same windows are enough there, and nothing less. */
    @Test fun aPageThatNeverRestsNeedsTwoWholeReadsOfTheSameWindows() {
        val later = listOf(window(RawNode("EditText", hint = "Quantity", text = "43", editable = true, bounds = box)))
        assertNull(PictureGuard.restless(listOf(clear)))
        assertSame(later, PictureGuard.restless(listOf(clear, later)))
        // Another window, or the same one elsewhere, is another page: it takes two reads of that.
        for (other in listOf(clear + window(normal, 2), listOf(window(normal, 3)), listOf(window(normal, bounds = listOf(0, 0, 490, 1000))))) {
            assertNull(PictureGuard.restless(listOf(clear, other)))
            assertSame(other, PictureGuard.restless(listOf(clear, other, other)))
        }
        // What has to be painted black must lie still, whichever read saw it.
        val field = RawNode("EditText", password = true, editable = true, bounds = listOf(0, 400, 1000, 440))
        val line = RawNode("TextView", text = "Sign in", bounds = listOf(0, 0, 1000, 60))
        val form = listOf(window(RawNode("List", bounds = box, children = listOf(line, field))))
        val part = listOf(window(RawNode("List", bounds = box, children = listOf(line, RawNode("View", unread = true, bounds = listOf(0, 800, 1000, 900))))))
        // Both may have a picture once they rest.
        for (held in listOf(form, part)) assertNull(PictureBlock.from(held))
        for (held in listOf(form, part)) for (reads in listOf(listOf(held, held), listOf(clear, held), listOf(held, clear)))
            assertNull(PictureGuard.restless(reads))
        // A number of the device in the first read is not outvoted by the second.
        val number = listOf(RawWindow("app", "com.android.settings", "Settings", RawNode("TextView", text = "IMEI", bounds = box), focused = true, bounds = box, id = 1))
        assertTrue(number.any(DeviceIdentifiers::visible))
        assertNull(PictureGuard.restless(listOf(number, clear)))
    }

    /** Whether one capture gives a picture. Each read of the screen comes with whether nothing changed during it; the last of a list goes on. */
    private fun given(before: List<Pair<List<RawWindow>, Boolean>>, after: List<Pair<List<RawWindow>, Boolean>>): Boolean {
        val phases = listOf(before, after).iterator()
        val guard = PictureGuard({
            val reads = phases.next()
            var i = 0
            PictureGuard.reading({ 0L }) { reads[minOf(i++, reads.lastIndex)] }
        }, {}, clock = { 1_000L })
        return try { guard.capture(layout) { TaskFrames.Picture(pixels, intArrayOf(1)) } != null } catch (_: TaskFrames.NotNow) { false }
    }

    /** A code that fills itself in for a moment can be in the pixels, though the reads around it are clear. */
    @Test fun somethingPrivateSeenInOneReadEndsThePicture() {
        fun page(child: RawNode, app: String = "fixture") = listOf(RawWindow("app", app, "",
            RawNode("FrameLayout", bounds = box, children = listOf(child)), true, box, id = 1))
        val line = page(RawNode("TextView", text = "Map", bounds = listOf(0, 50, 600, 180)))
        val code = page(RawNode("EditText", hint = "Verification code", editable = true, bounds = listOf(150, 410, 650, 465)))
        val unread = page(RawNode("View", unread = true, bounds = listOf(0, 800, 1000, 900)))
        val number = page(RawNode("TextView", text = "IMEI", bounds = listOf(0, 50, 600, 180)), "com.android.settings")
        assertTrue(code.single().root!!.holdsSecret && number.any(DeviceIdentifiers::visible))
        for (held in listOf(code, unread, number)) assertNull(PictureBlock.from(held))
        val rests = listOf(line to true)
        val moves = listOf(line to false)
        for (before in listOf(rests, moves)) for (after in listOf(rests, moves)) assertTrue(given(before, after))
        for (held in listOf(code, unread, number, page(secret), listOf(window(null)))) for (seen in listOf(
            listOf(held to false, line to false, line to false), listOf(held to false, line to true),
            listOf(line to false, held to false, line to true), listOf(held to false), listOf(held to true))) {
            assertFalse(given(seen, rests))
            assertFalse(given(rests, seen))
        }
        // At rest the same places are painted black in the picture itself. A page of such numbers, as About phone, may be seen at rest.
        for (held in listOf(code, unread)) {
            assertTrue(given(listOf(held to true), listOf(held to true)))
            assertTrue(given(listOf(held to true), listOf(held to false, held to true)))
        }
        assertTrue(given(listOf(number to true), listOf(number to true)))
        assertFalse(given(listOf(number to true), listOf(line to true)))
        assertFalse(given(listOf(number to false, number to false), listOf(number to true)))
        // Also when a window came or went while the number was read.
        var event = 0L
        assertNull(PictureGuard.reading({ event }) { event++; (if (event == 1L) number else line) to false })
    }

    @Test fun recorderChecksStepAndFinalReleaseAndCancelsChangedQueuedWrites() {
        val seal = object : RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }
        for (whenPrivate in listOf("step", "release", "queued", "revoked", "unverified", "never")) {
            val files = mutableMapOf<String, ByteArray>()
            val shelf = object : ExportShelf {
                override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String { check(permitted()); files[name] = bytes; return name }
                override fun mine() = emptyList<Shelved>()
                override fun delete(item: Shelved) = error("unreachable")
            }
            val jobs = mutableListOf<() -> Unit>()
            val recorder = SessionRecorder(folder.newFolder(), seal, { true }, "test", background = { jobs += it })
            recorder.copies.enable(1)
            recorder.mirror = shelf
            val rec = recorder.begin(emptyMap())!!
            val screen = Screen()
            val view = screen.view()
            if (whenPrivate == "step") screen.windows = listOf(window(secret))
            rec.step(wait, if (whenPrivate == "unverified") view.copy(frame = null) else view, 1)
            if (whenPrivate == "step") {
                assertEquals(PictureBlock.PRIVATE, view.pictureBlock)
                screen.windows = clear
            }
            if (whenPrivate == "release") screen.windows = listOf(window(secret))
            var changed = false
            rec.prepareMirror { !changed }
            recorder.close(rec, "FINISH", "Done")
            changed = whenPrivate == "queued"
            if (whenPrivate == "revoked") screen.guard.reject(PictureBlock.PRIVATE)
            val reads = screen.reads
            jobs.forEach { it() }
            assertEquals("No idle read", reads, screen.reads)
            assertTrue(files.any { it.key.endsWith(".json") && encoded !in String(it.value) })
            val jpg = files.filterKeys { it.endsWith(".jpg.bin") }.values
            if (whenPrivate == "never") assertSame(pixels, jpg.single()) else assertTrue(whenPrivate, jpg.isEmpty())
        }
    }
}
