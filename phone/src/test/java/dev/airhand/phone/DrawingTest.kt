package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** What SpokenHand may draw over a page, where, and when it goes. */
class DrawingTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val w = 1000
    private val h = 2000
    private fun read(text: String, stands: Drawing? = null) = Drawing.read(text, stands, w, h)
    private fun drawing(text: String, stands: Drawing? = null) = checkNotNull(read(text, stands).drawing)
    private fun why(text: String, stands: Drawing? = null) = assertThrows(text, Drawing.Refused::class.java) { read(text, stands) }.message!!
    private val circles = (1..8).joinToString("\n") { "circle ${it * 100} 400 45 red" }

    @Test fun everyShapeIsReadAndToldAgainAsItWasWritten() {
        val all = "circle 470 152 45 red w4\noval 500 500 80 40 blue/white\nline 10 20 30 40 50 60 green w6\narea 10 10 90 10 50 80 none/yellow\n" +
            "path M100 100 C 120 80 180 80 200 100 L200 200 Q150 250 100 200 Z #112233/pink w2\ntext 520 120 45 blue 3"
        val read = drawing(all)
        assertEquals(6, read.shapes.size)
        assertEquals("1 circle 470 152 45 red w4", read.told().lines().first())
        assertEquals(all.lines(), read.told().lines().map { it.substringAfter(' ') })
        assertEquals(listOf('M', 'C', 'L', 'Q', 'Z'), read.shapes[4].steps.map { it.first })
        assertEquals("3", read.shapes[5].words)
        assertEquals(null, read.shapes[3].ink)
        assertEquals(0xFF1B6FE0.toInt(), read.shapes[5].ink)
        // As it is told, with its numbers, it is read as well.
        assertEquals(read.told(), drawing(read.told()).told())
        // Shapes on one line, and numbers behind a letter that repeat it, as a path of the web has them.
        assertEquals(2, drawing("circle 1 2 3 red; circle 4 5 6").shapes.size)
        assertEquals(listOf('M', 'L', 'L'), drawing("path M1 2 3 4 5 6 red").shapes[0].steps.map { it.first })
    }

    @Test fun aCircleIsRoundAndASquareKeepsItsShapeOnEveryScreen() {
        assertEquals(listOf(420f, 760f, 520f, 860f), drawing("circle 470 405 50 red").shapes[0].box(w, h))
        val face = drawing("square 200 300 500\ncircle 500 500 500 black").shapes[0]
        for ((wide, high) in listOf(1000 to 2000, 2000 to 1800)) face.box(wide, high).let { (l, t, r, b) -> assertEquals(r - l, b - t, .01f); assertEquals(.2f * wide, l, .01f); assertEquals(.3f * high, t, .01f) }
        // The square is told with its shapes, and ends where it ended.
        val mixed = "square 200 300 500\n1 circle 500 500 500 black\nscreen\n2 circle 1 1 9 red"
        assertEquals(mixed, drawing(mixed).told())
    }

    @Test fun whatDoesNotFitIsRefusedWithAReason() {
        assertTrue("At most 40 shapes, not 41." == why((1..41).joinToString("\n") { "circle $it 1 5 red" }))
        assertTrue("points" in why("line " + "1 2 ".repeat(61) + "red"))
        assertTrue("outside 0 to 1000" in why("circle 1500 20 5 red"))
        assertTrue("is no shape" in why("image https://example.org/a.png"))
        assertTrue("is no shape" in why("<svg><script>x</script></svg>"))
        assertTrue("no colour" in why("circle 1 2 3 url(x)") || "after the numbers" in why("circle 1 2 3 url(x)"))
        assertTrue("no colour" in why("circle 1 2 3 mauve"))
        assertTrue("needs x, y and r" in why("circle 1 2 red"))
        assertTrue("width is 1 to 12" in why("line 1 2 3 4 red w40"))
        assertTrue("A path begins with M" in why("path L1 2 red"))
        assertTrue("L takes 2" in why("path M1 2 C 3 4 5 red"))
        assertTrue("1 to 24 plain characters" in why("text 1 2 40 red ${"x".repeat(25)}"))
        assertTrue("1 to 24 plain characters" in why("text 1 2 40 red a\u202Eb"))
        assertTrue("Words belong to text" in why("circle 1 2 3 red w4 Pay now"))
        assertTrue("no shape" in why("  \n "))
        // What nobody would see is left out and costs no second question.
        assertEquals(1, drawing("circle 1 2 3 red\ntext 500 0 1 none").shapes.size)
        assertTrue("no shape" in why("circle 1 2 3 none"))
    }

    /** Words in a box would pass for a button or a message of the app. */
    @Test fun wordsNeverStandOnWhatLooksLikeAButton() {
        for (box in listOf("area 100 100 500 100 500 160 100 160 blue/blue", "area 100 100 500 100 500 160 100 160 blue", "oval 300 130 200 30 white/white",
            "area 0 0 1000 0 1000 1000 0 1000 none/white")) assertTrue(box, "look like a button" in why("$box\ntext 300 130 50 black Pay now"))
        // A number in its mark, words beside it, and a name in a large outline are none.
        assertEquals(2, drawing("circle 300 130 60 red/white\ntext 300 130 50 black 12").shapes.size)
        assertEquals(2, drawing("circle 300 130 60 red\ntext 300 300 50 black Gate house").shapes.size)
        assertEquals(2, drawing("area 100 100 900 100 900 800 100 800 red\ntext 500 400 50 red the park").shapes.size)
    }

    @Test fun itGoesOnWithWhatStands() {
        val now = drawing(circles)
        val more = drawing("keep\nline 100 400 200 400 blue\ntext 130 380 45 blue 1", now)
        assertEquals(10, more.shapes.size)
        assertEquals(now.told().lines().first(), more.told().lines().first())
        assertEquals(8, drawing("keep but 3 10", more).shapes.size)
        assertFalse("circle 300" in drawing("keep but 3", more).told())
        assertEquals(1, drawing("circle 1 1 9 red", now).shapes.size)
        for (gone in listOf("clear", "keep but 1 2 3 4 5 6 7 8")) read(gone, now).let { assertNull(it.drawing); assertFalse(it.save) }
        read("save", now).let { assertTrue(it.save); assertEquals(now.told(), it.drawing!!.told()) }
        read("$circles\nsave").let { assertTrue(it.save); assertEquals(8, it.drawing!!.shapes.size) }
        assertTrue("Give every shape" in why("keep\ncircle 1 1 9 red"))
        assertTrue("nothing to save" in why("save"))
        assertTrue("no number 9, only 1 to 8" in why("keep but 9", now))
    }

    // ---- Where, and until when

    private fun row(n: Int, y: Int, text: String = "Row $n") = ScreenItem(n, "text", text, area = listOf(0, y, 1000, y + 60))
    private val page = ScreenView("dev.airhand.lab", "Lab", (1..6).map { row(it, it * 100) }, image = "p".toByteArray(), window = "lab:1", front = listOf(0, 0, 1000, 2000))

    @Test fun nothingIsDrawnWhereItMayNotBe() {
        assertNull(Drawing.refusal(page))
        for (closed in listOf(page.copy(secret = true), page.copy(unreadable = true), page.copy(items = page.items + ScreenItem(9, "field", secret = true)), page.copy(paymentMetadata = true),
            page.copy(app = "com.paypal.android.p2pmobile"), page.copy(app = "com.x8bit.bitwarden"), page.copy(imageBlock = PictureBlock.PRIVATE), page.copy(imageBlock = PictureBlock.REFUSED), page.copy(dark = true), page.copy(chat = true)))
            assertEquals(Drawing.PRIVATE, Drawing.refusal(closed))
        assertEquals(Drawing.COVERED, Drawing.refusal(page.copy(foreign = true)))
        // A handle at the edge that is always there does not count. It is left out of the drawing.
        assertNull(Drawing.refusal(page.copy(foreign = true, onlyPanels = true)))
    }

    @Test fun thePageHasToStandAsItWas() {
        assertTrue(Drawing.stands(page, page.copy(id = 9)))
        assertTrue("a window that still slides in", Drawing.stands(page.copy(dialog = true), page))
        // A clock that counts and a row that loads later change nothing.
        assertTrue(Drawing.stands(page, page.copy(items = page.items.drop(1) + row(1, 100, "12:01") + row(7, 700))))
        for ((what, other) in mapOf("scrolled" to page.copy(items = page.items.map { it.copy(area = listOf(0, it.area[1] - 40, 1000, it.area[3] - 40)) }), "other rows" to page.copy(items = (1..6).map { row(it, it * 100, "New $it") }),
            "another window" to page.copy(window = "lab:2"), "another app" to page.copy(app = "x"), "keyboard" to page.copy(keyboard = true), "a dialog" to page.copy(dialog = true, window = "lab:3"), "split" to page.copy(front = listOf(0, 0, 1000, 900))))
            assertFalse(what, Drawing.stands(page, other))
    }

    private inner class Glass {
        val shown = mutableListOf<LiveEvent.Drawn>()
        var ended: String? = null
        val waiting = ArrayDeque<() -> Unit>()
        var now: ScreenView? = page
        var looks = 0
        val keeper = DrawingKeeper(drawing(circles), page, { answer -> looks++; answer(now) }, { _, step -> waiting += step }, { shown += it }) { ended = it }
        fun changed(view: ScreenView?): Glass { now = view; keeper.changed(); while (waiting.isNotEmpty()) waiting.removeFirst()(); return this }
    }

    @Test fun itStaysOnItsPageAndGoesWithIt() {
        Glass().changed(page.copy(id = 2)).let { assertTrue(it.keeper.active); assertEquals(1, it.shown.size); assertNull(it.ended) }
        for ((view, why) in listOf(page.copy(window = "lab:2") to "page_changed", page.copy(foreign = true) to "page_closed", page.copy(secret = true, unreadable = true) to "page_closed", null to "no_look")) Glass().changed(view).let {
            assertEquals(why, it.ended)
            assertNull(it.shown.last().drawing)
            assertFalse(it.keeper.active)
        }
        // Looked at once more before it goes when the page was empty for a moment.
        Glass().let { g -> g.now = null; g.keeper.changed(); assertTrue(g.keeper.active); g.changed(page); assertTrue(g.keeper.active) }
        // A small panel of the system comes: the drawing makes room for it.
        Glass().changed(page.copy(panels = listOf(listOf(900, 200, 1000, 400)))).let { assertEquals(listOf(listOf(900, 200, 1000, 400)), it.shown.last().holes); assertTrue(it.keeper.active) }
        // Another window can lie under the glass, so it is out of sight until that was looked at.
        Glass().let { g -> g.keeper.changed(window = true); assertEquals(listOf(true, false, true), g.shown.map { it.drawing != null }); assertTrue(g.keeper.active) }
        Glass().let { it.keeper.clear("touch"); it.keeper.clear("stop"); assertEquals("touch", it.ended); assertEquals(2, it.shown.size); it.changed(page); assertEquals(0, it.looks) }
    }

    /** A map tells Android nothing of its places. So they count only when their picture is younger than the last touch, scroll or work on the page, at the moment the drawing goes up. */
    @Test fun placesFromAPictureBeforeTheLastMoveDoNotCount() {
        val stood = drawing(circles)
        fun may(text: String, picture: Long?, moved: Long, stands: Drawing? = null, base: Drawing? = stands) = Drawing.holds(read(text, base), base, stands, picture, moved)
        assertTrue("moved before the picture", may(circles, 1_000, 900))
        assertFalse("moved between the picture and the drawing", may(circles, 1_000, 1_001))
        assertFalse("at the same moment", may(circles, 1_000, 1_000))
        assertFalse("no picture at all", may(circles, null, 0))
        // What needs no new places needs no new picture, but what it changes must still stand.
        for (text in listOf("keep but 3", "save")) { assertTrue(text, may(text, 1_000, 2_000, stood)); assertFalse("$text, gone", may(text, 3_000, 2_000, null, stood)) }
        assertFalse("another one stands now", may("keep but 3", 3_000, 2_000, drawing("circle 1 1 9 red"), stood))
        assertFalse("new places beside it need both", may("keep\ncircle 1 1 9 red", 1_000, 2_000, stood))
        assertTrue(may("keep\ncircle 1 1 9 red", 3_000, 2_000, stood))
        // Told why, and that nothing is left to change.
        assertTrue("Give every shape" in why("keep but 3"))
    }

    private fun asked(refusals: Int): Pair<AgentResult, List<String>> {
        val told = mutableListOf<String>()
        var left = refusals
        val hands = object : Hands { override fun apps() = listOf("Lab"); override fun observe() = page; override fun perform(act: Act, view: ScreenView): Done = error("Nothing is touched") }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                history.lastOrNull()?.let { told += it.result }
                return Decision(Act.Draw(circles), "Drawing", following = listOf(Decision(Act.Finish("Eight are circled.", ""), "Done")))
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true }, draw = { _, _, wanted -> assertTrue(wanted()); if (left-- > 0) false to Drawing.MOVED else true to "Drawn." }).start("Circle them", "run")
        return result to told
    }

    @Test fun aMapThatKeepsMovingIsNotAskedAboutForEver() {
        asked(0).let { (result, told) -> assertEquals("Eight are circled.", result.summary); assertEquals(emptyList<String>(), told) }
        asked(1).let { (result, told) -> assertEquals(AgentState.FINISH, result.state); assertEquals(listOf(Drawing.MOVED), told) }
        asked(9).let { (result, told) -> assertEquals(AgentState.FAILED to Drawing.MOVING, result.state to result.summary); assertEquals(1, told.size) }
    }

    // ---- The step on the line

    private fun step(text: String, effect: String = "NONE") = """{"note":"Drawing","effect":"$effect","act":{"op":"Draw","text":${ScreenJson.quote(text)}}}"""
    private val told = """{"note":"Done","effect":"NONE","act":{"op":"Finish","text":"Eight gates are circled.","evidence":"","announce":true,"photo":""}}"""
    private fun answer(vararg steps: String) = """{"skills":[],"steps":[${steps.joinToString(",")}],"notes":""}"""

    @Test fun theStepStandsAloneButForItsEnding() {
        val read = LineWire.decode(answer(step(circles), told), page)
        assertEquals(Act.Draw(circles), read.act)
        assertTrue(read.following.single().act is Act.Finish)
        assertFalse("circle" in read.act.toString())
        assertTrue(LineWire.decode(answer(step(circles)), page).following.isEmpty())
        // Behind another step, or before one that acts, it does not go along.
        for (more in listOf(answer(step(circles), """{"note":"x","effect":"NONE","act":{"op":"Home"}}"""), answer(step(circles), step(circles)))) assertTrue(LineWire.decode(more, page).following.isEmpty())
        for (bad in listOf(answer(step(circles, "COMMIT")), answer(step("x".repeat(Drawing.LENGTH + 1))), answer(step(" ")))) assertThrows(bad.take(60), LineWire.Unusable::class.java) { LineWire.decode(bad, page) }
        // Places need the picture they were taken from. Taking the drawing away does not.
        assertEquals(LineWire.Reason.SPOT, assertThrows(LineWire.Unusable::class.java) { LineWire.decode(answer(step(circles)), page, pictured = false) }.reason)
        assertEquals(Act.Draw("clear"), LineWire.decode(answer(step("clear")), page, pictured = false).act)
    }

    /** No other request gets longer: neither the menu nor the names say a word of it, and what stands is told only while it stands. */
    @Test fun noOtherRequestHearsOfIt() {
        val skill = checkNotNull(Skills.named("drawing"))
        for (way in Skills.Way.entries) { val before = Skills.way; try { Skills.way = way; assertEquals(way.name, way == Skills.Way.AHEAD, skill.needed in Skills.now().menu) } finally { Skills.way = before } }
        fun opening(view: ScreenView) = LineWire.opening("Go on", "now", view, emptyList(), emptyList())
        assertFalse("your_drawing" in opening(page))
        assertTrue("your_drawing" in opening(page.copy(drawing = drawing(circles).told())))
        // The planner may take the step without the rules. Then they are opened, and it is asked once more.
        val closed = LineWire.answer(answer(step(circles)), page, true, false, emptySet(), 4, SkillSet.NONE)
        assertNull(closed.decision)
        assertEquals(skill, closed.lacks)
    }
}
