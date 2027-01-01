package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** What may not be in a picture is painted black, and the rest of the page goes as usual. */
class BlackoutTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val whole = listOf(0, 0, 1000, 2000)
    private val layout = TaskFrames.Layout(1000, 2000, listOf(1 to whole))
    private val pixels = byteArrayOf(1, 2, 3)
    private fun node(role: String = "View", box: List<Int> = whole, vararg kids: RawNode, unread: Boolean = false, text: String = "", visible: Boolean = true) =
        RawNode(role, text = text, bounds = box, children = kids.toList(), unread = unread, visible = visible)
    private fun window(root: RawNode?, kind: String = "app", id: Int = 1, box: List<Int> = whole, lost: Boolean = false) =
        RawWindow(kind, "shop", "", root, focused = id == 1, bounds = box, id = id, inputUnread = lost)
    private val page = window(node(kids = arrayOf(node("TextView", listOf(40, 100, 900, 160), text = "Teapot"))))
    private fun corner(box: List<Int> = listOf(700, 1700, 1000, 2000)) = window(node(kids = arrayOf(node("TextView", listOf(40, 100, 900, 160), text = "Teapot"), node(box = box, unread = true))))

    private class Phone(var windows: List<RawWindow>) {
        var event = 0L
        var now = 10_000L
        val painted = mutableListOf<Blackout>()
        val guard = PictureGuard({ windows }, {}, changedAt = { event }, clock = { now })
    }
    private fun Phone.capture(during: () -> Unit = {}) = guard.capture(layout) { painted += it; during(); TaskFrames.Picture(pixels, intArrayOf()) }

    // ---- 23: a part that was not read

    @Test fun whatIsInNoPictureNoLongerCostsOne() {
        for (kind in listOf("system", "keyboard", "overlay")) with(Phone(listOf(window(RawNode("window", unread = true), kind, 2, listOf(0, 0, 1000, 80)), page))) {
            assertNull(kind, PictureBlock.from(windows))
            assertTrue(kind, CloserLook.safe(windows))
            assertSame(kind, pixels, checkNotNull(capture()).bytes)
            assertTrue(kind, painted.single().empty)
        }
    }

    @Test fun anUnreadPartOfThePageIsPaintedBlack() = with(Phone(listOf(corner()))) {
        val summary = checkNotNull(ScreenReader.summarize(windows, 1000, 2000, { "Shop" }).first)
        assertFalse(ScreenReader.hidesImage(summary))
        assertTrue(summary.view.partial)
        val picture = checkNotNull(capture())
        assertEquals(mapOf(1 to listOf(listOf(700, 1700, 1000, 2000))), painted.single().boxes)
        // A touch into the black cannot be decided by the picture.
        assertEquals(listOf(listOf(700, 850, 1000, 1000)), picture.black)
        val stamp = FrameStamp(1, intArrayOf(), 1000 to 2000, picture.ticket, black = picture.black)
        for (same in listOf(stamp, stamp.late(), stamp.withTicket(checkNotNull(picture.ticket)))) {
            assertTrue(same.hides(800, 900)); assertTrue(same.hides(690, 840)); assertFalse(same.hides(300, 300))
        }
    }

    @Test fun eachWindowHasItsOwnBlackParts() {
        val dialog = window(node(box = listOf(100, 600, 900, 1200)), "dialog", 2, listOf(100, 600, 900, 1200))
        val behind = corner()
        assertNull(PictureBlock.from(listOf(dialog, behind)))
        val black = Blackout.of(listOf(dialog, behind))
        assertEquals(setOf(1), black.boxes.keys)
        assertTrue(black.within(TaskFrames.Layout(1000, 2000, listOf(2 to dialog.bounds))).empty)
    }

    @Test fun withoutAPlaceOrWithTheFocusInItThereIsNoPicture() {
        val nowhere = listOf(listOf(0, 0, 0, 0), listOf(40, 500, 900, 500), emptyList())
        for (box in nowhere) assertEquals("$box", PictureBlock.UNKNOWN, PictureBlock.from(listOf(corner(box))))
        assertEquals(PictureBlock.UNKNOWN, PictureBlock.from(listOf(corner(listOf(0, 100, 1000, 1900)))))
        assertEquals(PictureBlock.UNKNOWN, PictureBlock.from(listOf(window(null))))
        assertEquals(PictureBlock.UNKNOWN, PictureBlock.from(listOf(window(corner().root, lost = true))))
        // Past the edge of the window it is in no picture.
        assertNull(PictureBlock.from(listOf(corner(listOf(1000, 0, 2000, 2000)))))
        // A web page can put the missing part anywhere on itself.
        val web = window(node(kids = arrayOf(node("WebView", listOf(0, 200, 1000, 2000), node(box = listOf(10, 210, 60, 260), unread = true)))))
        assertEquals(PictureBlock.UNKNOWN, PictureBlock.from(listOf(web)))
        val small = window(node(kids = arrayOf(node("WebView", listOf(0, 200, 1000, 900), node(box = listOf(10, 210, 60, 260), unread = true)))))
        assertEquals(listOf(listOf(0, 200, 1000, 900)), Blackout.unread(small))
    }

    @Test fun aBlackPartThatMovedOrMayHaveMovedDropsThePicture() {
        // Elsewhere after the picture than before it.
        with(Phone(listOf(corner()))) {
            assertThrows(TaskFrames.NotNow::class.java) { capture { windows = listOf(corner(listOf(700, 1600, 1000, 1900))) } }
        }
        // Something changed while it was taken, or only just before.
        with(Phone(listOf(corner()))) { assertThrows(TaskFrames.NotNow::class.java) { capture { event = now } } }
        with(Phone(listOf(corner()))) {
            event = now - PictureGuard.QUIET + 1
            assertThrows(TaskFrames.NotNow::class.java) { capture() }
            assertTrue("nothing was taken", painted.isEmpty())
            now += 1
            assertNotNull(capture())
        }
        // It appeared, or went.
        with(Phone(listOf(page))) { assertThrows(TaskFrames.NotNow::class.java) { capture { windows = listOf(corner()) } } }
        with(Phone(listOf(corner()))) { assertThrows(TaskFrames.NotNow::class.java) { capture { windows = listOf(page) } } }
        // With nothing to paint, an event alone drops nothing, as before.
        with(Phone(listOf(page))) { assertNotNull(capture { event = now }) }
    }

    // ---- 31: a private field

    private fun field(box: List<Int>, focused: Boolean = false, visible: Boolean = true) =
        RawNode("EditText", bounds = box, editable = true, password = true, focused = focused, visible = visible)
    private val place = listOf(100, 1000, 700, 1100)
    private fun form(vararg kids: RawNode) = window(node(kids = arrayOf(node("TextView", listOf(40, 100, 900, 160), text = "Teapot"), *kids)))

    @Test fun aPrivateFieldAndItsLineAreBlackAndTheRestIsNot() {
        val beside = node("TextView", listOf(720, 1010, 980, 1200), text = "shown beside it")
        val below = node("TextView", listOf(100, 1140, 700, 1260), text = "repeated below it")
        val far = node("TextView", listOf(100, 1400, 700, 1460), text = "Cup")
        val page = form(field(place), beside, below, far)
        assertNull(PictureBlock.from(listOf(page)))
        val black = Blackout.of(listOf(page))
        assertTrue(black.secret)
        assertEquals(listOf(listOf(0, 950, 1000, 1150), beside.bounds, below.bounds), black.boxes.getValue(1))
        // In use, Android magnifies its text above it.
        assertEquals(listOf(0, 700, 1000, 1150), Blackout.of(listOf(form(field(place, focused = true)))).boxes.getValue(1).first())
        // Hidden or empty makes no difference.
        assertEquals(listOf(listOf(0, 950, 1000, 1150)), Blackout.of(listOf(form(field(place, visible = false)))).boxes.getValue(1))
        // What is around a field and has words of its own was not read, because it could repeat the field.
        val around = RawNode("Box", bounds = listOf(50, 900, 950, 1300), children = listOf(field(place)), muted = true)
        assertTrue(around.bounds in Blackout.of(listOf(form(around))).boxes.getValue(1))
    }

    @Test fun aPrivateFieldWithoutACertainPlaceCostsThePictureAsBefore() {
        val uncertain = mapOf(
            "no place" to form(field(listOf(0, 0, 0, 0))), "flat" to form(field(listOf(100, 1000, 700, 1000))),
            "past the edge" to form(field(listOf(100, 1950, 700, 2050))), "past the side" to form(field(listOf(-20, 1000, 700, 1100))),
            "on a web page" to form(node("WebView", listOf(0, 200, 1000, 2000), field(place))),
            "nearly everything" to form(field(listOf(0, 300, 1000, 1700))),
            "one certain, one not" to form(field(place), field(listOf(0, 0, 0, 0))),
            "around it without a place" to form(RawNode("Box", bounds = listOf(0, 0, 0, 0), children = listOf(field(place)), muted = true)),
            "in a keyboard" to window(node(kids = arrayOf(field(place))), "keyboard", 2), "in an overlay" to window(node(kids = arrayOf(field(place))), "overlay", 2))
        for ((name, window) in uncertain) {
            val windows = if (window.kind == "app") listOf(window) else listOf(window, page)
            assertEquals(name, PictureBlock.PRIVATE, PictureBlock.from(windows))
            with(Phone(windows)) { assertNull(name, capture()); assertTrue(name, painted.isEmpty()) }
        }
        // Out of sight it is in no picture.
        with(Phone(listOf(form(field(listOf(100, 2400, 700, 2500)))))) { assertNotNull(capture()); assertTrue(painted.single().empty) }
    }

    @Test fun aFieldThatMovesOrIsTypedIntoGivesNoPicture() {
        val there = listOf(form(field(place)))
        with(Phone(there)) { assertEquals(listOf(listOf(0, 475, 1000, 575)), checkNotNull(capture()).black) }
        with(Phone(there)) { assertThrows(TaskFrames.NotNow::class.java) { capture { windows = listOf(form(field(place.mapIndexed { i, n -> if (i % 2 == 1) n - 40 else n }))) } } }
        with(Phone(there)) { assertThrows(TaskFrames.NotNow::class.java) { capture { event = now } } }
        with(Phone(there)) { event = now - 10; assertThrows(TaskFrames.NotNow::class.java) { capture() }; assertTrue(painted.isEmpty()) }
        with(Phone(there)) { assertNull(capture { windows = listOf(form(field(listOf(0, 0, 0, 0)))) }) }
        // While the keyboard belongs to a password field, nothing is read for a picture, so none is taken (PicturesTest).
        assertTrue(AppSource.body(AppSource.text(Allowed.PICTURES), "pictureRead").contains("if (privateInput()) return none"))
    }

    @Test fun aPictureTakenBeforeTheFieldCameIsNotGivenWithIt() {
        val view = checkNotNull(ScreenReader.summarize(listOf(form(field(place))), 1000, 2000, { "Shop" }).first).view
        fun given(black: List<List<Int>>) = view.copy(image = pixels, frame = FrameStamp(1, intArrayOf(), 1000 to 2000, black = black))
        assertNull(given(emptyList()).picture)
        assertEquals(PictureBlock.PRIVATE, given(emptyList()).pictureBlock)
        assertNull("the field has moved since", given(listOf(listOf(0, 300, 1000, 400))).picture)
        assertSame(pixels, given(listOf(listOf(0, 475, 1000, 575))).picture)
        // Its text stays unread, and the voice is told nothing of the page.
        assertTrue(view.items.single { it.secret }.let { it.text.isEmpty() && it.hint.isEmpty() })
        assertEquals(PhoneNow.HIDDEN, PhoneNow.of(given(listOf(listOf(0, 475, 1000, 575)))).brief)
    }

    /** The display shows more than the windows, such as the letter over a pressed key. */
    @Test fun withAPrivateFieldNoPixelsComeFromTheDisplay() {
        val body = AppSource.body(AppSource.text(Allowed.PICTURES), "captureWindows")
        assertTrue(body.indexOf("if (black.secret) { canvasBitmap.recycle(); return null }") in 0 until body.indexOf("displayShot("))
    }

    /** The pixels are Android's, so the lab looks at them. Here: every way out of the capture is painted first. */
    @Test fun thePixelsArePaintedBeforeAnythingElseSeesThem() {
        val shots = AppSource.text(Allowed.PICTURES)
        val body = AppSource.body(shots, "captureWindows")
        assertTrue(body.indexOf("blacken(android.graphics.Canvas(bitmap)") in 0 until body.indexOf("native?.invoke(bitmap)"))
        assertEquals(3, Regex("""\bblacken\(""").findAll(body).count())
        assertTrue(body.lastIndexOf("blacken(") < body.indexOf("native?.invoke(canvasBitmap)"))
        assertTrue(shots.contains("pictures.capture(layout) { black -> captureWindows(layout, black, native) }"))
    }
}
