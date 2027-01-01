package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Pictures of the screen are on from 0.7.0: every planner step gets a small,
 * picture of the app in use at a readable detail with the screen text. These checks keep the limits that come with
 * it: one guarded capture, timed diagnostic copies, none of a protected window and none sent with a password field on screen. With the switch off, nothing may capture, keep, reuse or send a picture.
 */
class PicturesTest {
    private val shots = AppSource.text(Allowed.PICTURES)
    /** As if a picture had reached a view. */
    private val captured = byteArrayOf(-1, -40, -1, 1, 2, 3)
    private val sparse = ScreenView("com.example.maps", "Maps", listOf(ScreenItem(1, "button", tappable = true,
        area = listOf(900, 900, 990, 990))), image = captured)
    /** A busy text screen and an ordinary goal: no reason under the old "useful" rule to send a picture. */
    private val busy = ScreenView("com.example.notes", "Notes",
        (1..8).map { ScreenItem(it, "row", "Note $it", tappable = true, area = listOf(0, it * 100, 1000, it * 100 + 90)) },
        image = captured)
    private fun <T> off(block: () -> T): T {
        val was = Pictures.allowed
        Pictures.allowed = false
        try { return block() } finally { Pictures.allowed = was }
    }

    @Test fun theSwitchIsOnInThisBuild() {
        assertTrue(BuildConfig.SCREEN_PICTURES)
        assertTrue(Pictures.allowed)
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("val screenPictures = true"))
        assertEquals(2, Regex("""SCREEN_PICTURES|screen_pictures""").findAll(gradle).count())
        // The accessibility service may take a screenshot only while the same switch is on.
        val service = File("src/main/res/xml/phone_control.xml").readText()
        assertTrue(service.contains("""android:canTakeScreenshot="@bool/screen_pictures""""))
    }

    @Test fun onlyOneGuardedPlaceCanCaptureAndNothingTurnsTheSwitchOn() {
        // A window's own AttachedSurfaceControl only sets which touches the window takes (LivePill); it cannot capture.
        val capture = Regex("""takeScreenshot|MediaProjection|PixelCopy|drawToBitmap|ImageReader|getDrawingCache|""" +
            """ScreenshotResult|captureScreen|(?<!Attached|root)SurfaceControl""")
        assertEquals(listOf(Allowed.PICTURES), AppSource.where(capture))
        // One question to Android for the display and one for a window. Both start with the switch and the lock.
        assertEquals(listOf("displayShot", "shot"), AppSource.callers(shots, Regex("""\btakeScreenshot\w*\(""")))
        for (ask in listOf("displayShot", "shot")) assertTrue("$ask starts with the switch",
            AppSource.body(shots, ask).startsWith("if (!Pictures.allowed || !available()) return null"))
        // Nobody reaches them except through the guard, which checks the windows before and after (PictureGuardTest).
        assertEquals(setOf("captureWindows"), AppSource.callers(shots, Regex("""(?<!fun )\b(?:shot|displayShot)\(""")).toSet())
        assertEquals(listOf("screenshot"), AppSource.callers(shots, Regex("""(?<!fun )\bcaptureWindows\(""")))
        assertTrue(shots.contains("pictures.capture(layout) { black -> captureWindows(layout, black, native) }"))
        // Nothing is taken or reused while off, or of a page that may not be pictured.
        AppSource.once("val target = if (Pictures.allowed && !ScreenReader.hidesImage(now.summary))")
        assertEquals(emptyList<String>(), AppSource.where(Regex("""Pictures\.allowed\s*=[^=]""")))
    }

    /** The read needs Android's service, so its steps are checked here in order. What its windows lead to is PictureGuardTest's. */
    @Test fun theWindowReadBehindEveryPictureStopsAtALockAndAPassword() {
        assertEquals(listOf("val none = emptyList<RawWindow>() to true",
            "if (!available() || service.isCacheEnabled && !service.clearCache()) return none",
            "if (privateInput()) return none",
            // Patient or not, it is the same check: only a run that maps an app waits longer for all of a large page.
            "val windows = LiveScreen(service.packageName, long = patient, patient = patient).read(service.windows, w, h)",
            "if (!available() || privateInput() || size() != (w to h)) return none",
            "return windows to (lastEvent == event)"),
            AppSource.body(shots, "pictureRead").lines().map { it.trim() }.filter { "none" in it || "windows" in it })
        // What a disturbed read saw counts against a picture, and the guard asks this read and no other.
        assertTrue(shots.contains("private fun pictureWindows() = PictureGuard.reading(windowAt, ::pictureRead) ?: null.also { pictureNote(\"unsteady\") }"))
        val reading = AppSource.body(AppSource.text("PictureGuard"), "reading")
        assertTrue(reading.contains("if (PictureBlock.from(windows) != null || windows.any { it.root == null }) return windows"))
        // On a page that never rests: only what [PictureGuard.restless] lets through, and no window may have come or gone.
        assertTrue(reading.contains("restless(seen, steady)?.takeIf { steady || windowAt() == window }?.let { return it }"))
        assertTrue(shots.contains("PictureGuard(::pictureWindows, frames::clear, ::pictureNote, changedAt, SystemClock::uptimeMillis)"))
        // The producer stops with the switch and the lock.
        assertTrue(shots.contains("TaskFrames(continuousFrames, { Pictures.allowed && available() }, "))
    }

    @Test fun noPictureIsStoredOnThePhone() {
        // The JPEG is written to a byte array in memory, and the bitmaps are recycled at once.
        val shot = AppSource.body(shots, "jpeg")
        assertEquals(70, AgentBudget.IMAGE_QUALITY)
        assertEquals(1000, AgentBudget.CAPTURE_EDGE)
        assertEquals("JPEG", AgentBudget.IMAGE_FORMAT)
        assertTrue(shot.contains("val format = Bitmap.CompressFormat.valueOf(AgentBudget.IMAGE_FORMAT)"))
        assertTrue(shot.contains("ByteArrayOutputStream().also { small.compress(format, AgentBudget.IMAGE_QUALITY, it) }"))
        assertTrue(shots.contains("output.compress(format, AgentBudget.CLOSER_QUALITY, bytes)"))
        assertTrue(shot.contains("bitmap.recycle()"))
        val disk = Regex("""FileOutputStream|openFileOutput|writeBytes|MediaStore|ContentValues|cacheDir|filesDir|externalCacheDir""")
        val holders = AppSource.where(Regex("TaskFrames|takeScreenshot"))
        assertTrue(holders.containsAll(listOf(Allowed.PICTURES, "TaskFrames", "PictureGuard")))
        for (name in holders) assertNull(name, disk.find(AppSource.text(name))?.value)
        // Only the last picture is kept, in memory, and replaced on every look.
        assertEquals(1, AppSource.files.sumOf { Regex("""(?<!class )\bTaskFrames\(""").findAll(it.readText()).count() })
        // A picture never goes into the screen text, the history or a log.
        assertFalse(ScreenJson.view(busy).contains("image"))
        assertFalse(ScreenJson.view(busy).contains("base64"))
        AppSource.once("picture=\${image?.size ?: 0}")
    }

    @Test fun thePlannerGetsThePictureOnEveryStep() {
        assertSame(captured, busy.picture)
        assertSame(captured, sparse.picture)
        assertNull(busy.copy(image = null).picture)
        assertTrue(AppSource.text("PlannerLine").contains("var picture = view.picture"))
    }

    @Test fun passwordsAndProtectedWindowsStayOutAndNothingElse() {
        assertNull(busy.copy(secret = true).picture)
        assertNull(busy.copy(secret = true).picture)
        // No other privacy carve-out, so a device identifier is sent.
        assertSame(captured, busy.copy(identifiers = true).picture)
        assertSame(captured, busy.copy(identifiers = true).picture)
        // A protected (FLAG_SECURE) window has no picture, and a hidden screen takes none.
        // Any protected window in the picture, on either side of a split screen, leaves the whole look without one.
        assertEquals(ShotRefusal.PROTECTED, ShotRefusal.of(android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW))
        assertTrue(shots.contains("refusal = refused(id, error)"))
        assertTrue(shots.contains("ShotRefusal.PROTECTED -> { proof.refused(id); PROTECTED_BITMAP }"))
        // A protected window, of the system or of an app, leaves its items without a picture (PictureBlock.REFUSED).
        assertTrue(shots.contains("fun refused(): TaskFrames.Picture? { refusedWindow = true; return null }"))
        assertTrue(shots.contains("if (bitmap === PROTECTED_BITMAP) { canvasBitmap.recycle(); return refused() }"))
        assertTrue(shots.contains("if (bitmap === PROTECTED_BITMAP) return refused()"))
        AppSource.once("frame?.deliver(lastEvent, lastRead, light)")
        assertEquals(emptyList<String>(), AppSource.where("lastEvent in 1 until lastRead"))
        assertTrue(AppSource.text("SessionRecorder").contains("view.picture"))
        assertFalse(AppSource.text("SessionRecorder").contains("view.image"))
        val step = AppSource.text("OpenAI").substringAfter("fun small(").substringBefore("fun search(")
        // The one other question to OpenAI is text only.
        assertFalse(step.contains("input_image"))
    }

    @Test fun littleTextIsReportedAsTextOnlyOnlyWhileOff() {
        assertFalse(ScreenJson.view(sparse).contains(Pictures.TEXT_ONLY))
        off {
            assertTrue(ScreenJson.view(sparse).contains(Pictures.TEXT_ONLY))
            assertFalse(ScreenJson.view(busy).contains(Pictures.TEXT_ONLY))
        }
    }

    @Test fun everyOfferedEngineWorksFromTextWhilePicturesAreOff() {
        // An engine that needs a picture, such as a screen model on a Mac, would say so and be unusable while off.
        for (choice in Engines.choices()) {
            assertFalse(choice.id, Engines.needsPicture(choice))
            off { assertTrue(choice.id, Engines.usable(choice)) }
        }
    }

    @Test fun setupAndAccessibilityTextExplainPicturesAndTimedCopies() {
        val strings = File("src/main/res/values/strings.xml").readText()
        fun string(name: String) = Regex("""name="$name">([^<]*)<""").find(strings)!!.groupValues[1]
        val detail = string("share_screen_detail_pictures")
        assertTrue(detail.contains("text, screenshots and app names"))
        val service = string("service_description")
        assertTrue(service.contains("takes a small picture of the app in use"))
        assertTrue(service.contains("With readable copies on, session text and step pictures can be saved in Download/Airhand."))
        assertTrue(service.contains("A password field it recognizes is painted black in it, and where that is not certain it takes none."))
        assertFalse(service.contains("never saved"))
        val setup = AppSource.text("SettingsActivity")
        assertTrue(setup.contains("\"Readable copies\""))
        assertTrue(setup.contains("DiagnosticCopies.periods"))
        assertTrue(setup.contains("\"On until \$time.\""))
        assertTrue(setup.contains("\$APP_NAME deletes these copies when the time you choose is over"))
        assertFalse(service.contains("takes no pictures"))
        assertTrue(setup.contains("if (Pictures.allowed) R.string.share_screen_detail_pictures"))
        // The text-only copy stays for a build with the switch off.
        off {
            assertTrue(string("share_screen_detail").contains("%1\$s %2\$s screen text and app names"))
        }
    }
}
