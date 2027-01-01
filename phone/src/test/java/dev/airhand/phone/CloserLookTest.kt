package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class CloserLookTest {
    private val area = Act.LookCloser(125, 250, 875, 750)
    private val step = Decision(area, "Checking the detail")
    private val finish = Decision(Act.Finish("Done", "Visible"), "Done")
    private val ordinary = byteArrayOf(1, 2)
    private val page = ScreenView("lab", "Viewer", listOf(ScreenItem(1, "view")), window = "lab#1",
        image = ordinary, frame = FrameStamp(1, intArrayOf(), 2256 to 2504))
    private val detail = CloserLook(page, area, byteArrayOf(3, 4))

    private inline fun pictures(run: () -> Unit) {
        val was = Pictures.allowed
        Pictures.allowed = true
        try { run() } finally { Pictures.allowed = was }
    }

    @Test fun strictWireOneRectangleAloneWithNoEffect() {
        val data = mapOf("op" to "LookCloser", "left" to 125, "top" to 250, "right" to 875, "bottom" to 750)
        val fields = mapOf("act" to data, "effect" to "NONE", "note" to step.note)
        assertEquals(step, AgentWire.batch(listOf(fields)))
        for (bad in listOf("left" to -1, "top" to 750, "right" to 124, "bottom" to 1001,
            "left" to 0.5, "extra" to 1)) assertThrows(IllegalArgumentException::class.java) {
            AgentWire.parse(fields + ("act" to (data + bad)))
        }
        for (effect in listOf("CHANGE", "COMMIT")) assertThrows(IllegalArgumentException::class.java) {
            AgentWire.parse(fields + ("effect" to effect))
        }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(fields, fields)) }
        assertFalse(AgentGate.early(page, emptyList(), step))
        assertTrue("LookCloser" in LineWire.schema.toString())
        assertTrue("Never guess unreadable text" in LineWire.instructions)
    }

    @Test fun roundsOutwardAndNeverEnlargesEitherFoldScreen() {
        assertEquals(CloserLook.Crop(282, 626, 1692, 1252), CloserLook.crop(area, 2256, 2504))
        assertEquals(CloserLook.Crop(113, 579, 678, 1158), CloserLook.crop(area, 904, 2316))
        val edge = Act.LookCloser(999, 999, 1000, 1000)
        assertEquals(CloserLook.Crop(903, 2313, 1, 3), CloserLook.crop(edge, 904, 2316))
        assertEquals(CloserLook.Crop(2253, 2501, 3, 3), CloserLook.crop(edge, 2256, 2504))
        for ((w, h) in listOf(2256 to 2504, 904 to 2316, 1 to 2)) {
            assertEquals(w to h, CloserLook.size(w, h))
            assertEquals(CloserLook.Crop(0, 0, w, h), CloserLook.crop(Act.LookCloser(0, 0, 1000, 1000), w, h))
        }
        assertEquals(5536 to 5536, CloserLook.size(6000, 6000))
        assertEquals(65535 to 1, CloserLook.size(70000, 2))
    }

    @Test fun secretOrHiddenPixelsAreNeverEligibleEvenOutsideTheSummary() = pictures {
        val hidden = page.copy(items = listOf(ScreenItem(1, "field", area = listOf(874, 749, 900, 800), secret = true)))
        assertTrue("private field" in checkNotNull(CloserLook.refusal(hidden, area)))
        for (unsafe in listOf(hidden, page.copy(secret = true), page.copy(identifiers = true),
            page.copy(unreadable = true), page.copy(app = BlockedScreens.apps.first()), PrivateScreens.view("lab", "Viewer"))) {
            assertNotNull(CloserLook.refusal(unsafe, area))
            assertFalse(detail.matches(unsafe))
        }
        fun window(root: RawNode?) = RawWindow("app", "lab", "", root)
        val safe = window(RawNode("view"))
        assertTrue(CloserLook.safe(listOf(safe)))
        for (other in listOf(window(null), window(RawNode("view", unread = true)),
            window(RawNode("view", children = listOf(RawNode("field", password = true)))),
            window(RawNode("view", text = "Password Manager")))) assertFalse(CloserLook.safe(listOf(safe, other)))
        assertFalse(detail.matches(page.copy(window = "lab#2")))
        assertFalse(detail.matches(page.copy(image = ordinary.clone())))
        Pictures.allowed = false
        assertFalse(detail.matches(page))
        assertNotNull(CloserLook.refusal(page, area))
    }

    /** With the field black in the picture the rest of the page can be looked at closely. */
    @Test fun aPageWhoseFieldIsBlackMayBeEnlarged() = pictures {
        val items = listOf(ScreenItem(1, "field", area = listOf(100, 300, 900, 360), secret = true))
        fun shown(vararg black: List<Int>) = page.copy(items = items, frame = FrameStamp(1, intArrayOf(), 2256 to 2504, black = black.toList()))
        val band = listOf(0, 280, 1000, 380)
        assertNull(CloserLook.refusal(shown(band), area))
        assertTrue(CloserLook(shown(band), area, byteArrayOf(3, 4)).let { it.matches(it.view) })
        // Not black over all of it, or an area that is mostly the field.
        for (black in listOf(emptyArray(), arrayOf(listOf(0, 280, 1000, 359)), arrayOf(listOf(0, 280, 500, 380), listOf(500, 280, 1000, 380))))
            assertTrue("private field" in checkNotNull(CloserLook.refusal(shown(*black), area)))
        assertTrue("private field" in checkNotNull(CloserLook.refusal(shown(band), Act.LookCloser(100, 290, 900, 400))))
        // A reading before the picture is taken cannot know what will be black. The page around it is checked as ever.
        val before = page.copy(items = items, image = null, frame = null)
        assertNull(CloserLook.refusal(before, area, taken = false))
        assertNotNull(CloserLook.refusal(before.copy(imageBlock = PictureBlock.PRIVATE), area, taken = false))
        assertNotNull(CloserLook.refusal(before, area))
    }

    @Test fun aPageThatPlaysStaysTheSamePlace() {
        val later = page.copy(items = listOf(ScreenItem(1, "view", "Hour 7")), image = null, frame = null)
        assertFalse(CloserLook.samePage(page, later))
        assertTrue(CloserLook.samePlace(page, later))
        for (other in listOf(later.copy(window = "lab#2"), later.copy(window = ""), later.copy(app = "other"), later.copy(dialog = true), later.copy(keyboard = true),
            later.copy(unreadable = true))) assertFalse(CloserLook.samePlace(page, other))
        assertFalse(CloserLook.samePlace(page.copy(window = ""), later.copy(window = "")))
    }

    @Test fun wireCarriesOneLabelAndOriginalOnlyWithTheSamePlannerOverview() = pictures {
        fun parts(image: ByteArray? = ordinary, prior: ByteArray? = null, tier: ServiceTier? = ServiceTier.ULTRAFAST,
                  schema: String = "android_step", mime: String = "image/jpeg") =
            detail.parts(image, prior, tier, schema, mime)
        assertEquals(listOf(mapOf("type" to "input_text", "text" to detail.label),
            mapOf("type" to "input_image", "detail" to "original", "image_url" to "data:image/jpeg;base64,AwQ=")), parts())
        assertThrows(IllegalArgumentException::class.java) { parts(image = null) }
        assertThrows(IllegalArgumentException::class.java) { parts(image = ordinary.clone()) }
        assertThrows(IllegalArgumentException::class.java) { parts(prior = ordinary) }
        assertThrows(IllegalArgumentException::class.java) { parts(tier = null) }
        assertThrows(IllegalArgumentException::class.java) { parts(schema = "task_complete") }
        assertThrows(IllegalArgumentException::class.java) { parts(mime = "text/plain") }
        Pictures.allowed = false
        assertThrows(IllegalArgumentException::class.java) { parts() }
    }

    @Test fun originalDetailCountsItsActualPatches() {
        assertEquals(6731, detail.inputTokens(2256, 2504))
        assertEquals(2541, detail.inputTokens(904, 2316))
        assertThrows(IllegalArgumentException::class.java) { detail.inputTokens(6000, 6000) }
    }

    private inner class Script(val steps: List<Decision>, val initial: ScreenView = page) : Brain, Hands {
        override val info = OpenAiProfile.info("openai-sol-low")
        val sent = mutableListOf<CloserLook?>()
        val turns = mutableListOf<String>()
        var captures = 0
        var speech = 0L
        var interrupt = false
        override fun apps() = emptyList<String>()
        override fun observe() = initial
        override fun closerLook(view: ScreenView, area: Act.LookCloser): CloserLook {
            captures++
            if (interrupt) speech++
            return detail
        }
        override fun perform(act: Act, view: ScreenView): Done = error("Unexpected gesture")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision = error("Unexpected speculative call")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            if (initial.items.any { it.secret }) assertNull(view.picture)
            else assertSame(ordinary, view.picture)
            sent += progress.closer
            turns += history.lastOrNull()?.result.orEmpty()
            return steps[sent.lastIndex]
        }
        fun run() {
            AgentLoop(this, this, AccessWindow.agent({ 1L }) { true },
                speechStarts = { speech }).start("Read the fine print", "fixture")
        }
    }

    @Test fun ordinaryStepsKeepOneImageAndOnlyTheNextDecisionGetsTheCrop() = pictures {
        val normal = Script(listOf(finish)).apply { run() }
        assertEquals(0, normal.captures)
        assertEquals(listOf(null), normal.sent)
        val run = Script(listOf(step, step, step, finish)).apply { run() }
        assertEquals(AgentBudget.CLOSER_LIMIT, run.captures)
        assertEquals(listOf(null, detail, detail, null), run.sent)
        assertTrue(CloserLook.LIMIT in run.turns[2])
        assertTrue(CloserLook.LIMIT in run.turns[3])
        assertEquals("Closer look at [125,250,875,750] in screen thousandths. Use the full screen for coordinates.", detail.label)
    }

    @Test fun overlapRefusesBeforeCaptureAndNewSpeechDropsTheResult() = pictures {
        val secret = ScreenItem(2, "field", secret = true, area = listOf(100, 200, 200, 300))
        val denied = Script(listOf(step, finish), page.copy(items = page.items + secret)).apply { run() }
        assertEquals(0, denied.captures)
        assertTrue("private field" in denied.turns.last())
        assertEquals(listOf(null, null), denied.sent)
        val interrupted = Script(listOf(step, finish)).apply { interrupt = true; run() }
        assertEquals(1, interrupted.captures)
        assertEquals(listOf(null, null), interrupted.sent)
    }
}
