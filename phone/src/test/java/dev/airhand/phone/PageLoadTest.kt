package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** A page that has opened with nothing on it yet. Invented apps and words. */
class PageLoadTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private fun item(ref: Int, role: String, text: String, vararg area: Int, scrollable: Boolean = false, editable: Boolean = false) =
        ScreenItem(ref, role, text, scrollable = scrollable, editable = editable, tappable = role == "button", area = area.toList())
    private val bar = listOf(item(1, "button", "Back", 0, 40, 100, 100), item(2, "button", "Search · fir lamp", 100, 40, 900, 100), item(3, "row", "Voice Search", 900, 40, 1000, 100))
    private val tabs = List(5) { item(10 + it, "tab", "Tab ${it + 1} of 5", it * 200, 930, it * 200 + 200, 1000) }
    private fun view(vararg more: ScreenItem) = ScreenView("lab.fir", "Fir", bar + tabs + more)
    private val white = IntArray(48 * 48) { -1 }
    private val photo = IntArray(48 * 48) { (it * 7919) or (0xFF shl 24) }

    @Test fun aBarAndTabsWithNothingBetweenAreAnEmptyPage() {
        assertTrue(PageLoad.empty(view(), false, white))
        assertTrue("a list without entries", PageLoad.empty(view(item(20, "list", "", 0, 100, 1000, 930, scrollable = true)), false, white))
        assertTrue("a small wheel on it", PageLoad.empty(view(), true, white.clone().also { for (y in 22..25) for (x in 22..25) it[y * 48 + x] = 0xFF2060C0.toInt() }))
        assertTrue("grey placeholders", PageLoad.empty(view(), false, IntArray(48 * 48) { if (it / 48 % 6 in 1..3) 0xFFE6E6E6.toInt() else -1 }))
    }

    @Test fun aPageWithSomethingOnItIsReady() {
        assertFalse(PageLoad.empty(view(*Array(8) { item(20 + it, "row", "Lamp $it", 0, 110 + it * 100, 1000, 200 + it * 100) }), false, white))
        assertFalse("a short page", PageLoad.empty(view(item(20, "row", "Lamp", 0, 110, 1000, 300)), false, white))
        assertFalse("one narrow column", PageLoad.empty(view(*Array(8) { item(20 + it, "button", "Lamp $it", 0, 110 + it * 100, 200, 200 + it * 100) }), false, white))
        assertFalse("a word in the middle", PageLoad.empty(view(item(20, "text", "Nothing found", 300, 480, 700, 520)), false, white))
        assertFalse("a note", PageLoad.empty(view(item(20, "field", "", 0, 110, 1000, 920, editable = true)), false, white))
        assertFalse("a photo, a map or a film", PageLoad.empty(view(), false, photo))
    }

    @Test fun whatThePhoneMayNotSeeIsNeverWaitedFor() {
        assertFalse(PageLoad.empty(view().copy(dialog = true), true, white))
        assertFalse(PageLoad.empty(view().copy(keyboard = true), true, white))
        assertFalse(PageLoad.empty(view().copy(unreadable = true), true, white))
        assertFalse(PageLoad.empty(view().copy(imageBlock = PictureBlock.PRIVATE), true, null))
        assertFalse("no picture and no sign", PageLoad.empty(view(), false, null))
        assertTrue("but within the wait", PageLoad.empty(view(), false, null, again = true))
    }

    @Test fun aSheetThatSaysItIsLoading() {
        val sheet = arrayOf(item(20, "button", "Layers", 850, 120, 980, 180), item(21, "row", "Header", 0, 480, 800, 520), item(22, "button", "Close", 880, 480, 1000, 520))
        assertFalse(PageLoad.empty(view(*sheet), false, white))
        assertTrue(PageLoad.empty(view(*sheet), true, white))
    }

    @Test fun signsOfLoading() {
        fun app(vararg n: RawNode) = listOf(RawWindow("app", "lab.fir", "", RawNode("FrameLayout", children = n.toList())))
        assertTrue(PageLoad.says(app(RawNode("ProgressBar"))))
        assertFalse("how full something is", PageLoad.says(app(RawNode("ProgressBar", value = "52%"))))
        assertFalse(PageLoad.says(app(RawNode("ProgressBar", visible = false))))
        assertTrue(PageLoad.says(app(RawNode("WebView", text = "Fir", children = listOf(RawNode("View"))))))
        assertFalse(PageLoad.says(app(RawNode("WebView", children = listOf(RawNode("View", children = listOf(RawNode("TextView", text = "Lamp"))))))))
        assertFalse(PageLoad.says(app(RawNode("TextView", text = "Lamp"))))
    }

    /** Opens on the first step. Its page is empty for [reads] looks. */
    private inner class Phone(val reads: Int) : Hands {
        var open = false
        var looks = 0
        var id = 0L
        override fun apps() = listOf("Fir")
        override fun observe(): ScreenView {
            if (open) looks++
            val items = if (!open) listOf(item(1, "button", "Open", 0, 100, 1000, 200)) else if (looks <= reads) bar + tabs else bar + tabs + item(20, "row", "Lamp", 0, 110, 1000, 300)
            return ScreenView("lab.fir", "Fir", items, image = byteArrayOf(1), id = ++id, window = "w")
        }
        override fun empty(view: ScreenView, again: Boolean) = open && view.items.none { it.text == "Lamp" }
        override fun perform(act: Act, view: ScreenView): Done { if (act is Act.Tap) open = true; return Done.Changed(observe()) }
    }

    private class Planner(vararg val acts: Act) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        val asked = mutableListOf<ScreenView>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            asked += view
            return Decision(acts[minOf(asked.lastIndex, acts.lastIndex)], "Working")
        }
    }

    private fun run(phone: Phone, planner: Planner, notes: MutableList<String>) =
        AgentLoop(planner, phone, AccessWindow.agent({ 0L }) { true }, onResearch = { notes += it }).start("Read the page", "run")

    @Test fun thePlannerIsAskedOnceThePageHasSomething() {
        val planner = Planner(Act.Tap(1), Act.GiveUp("Enough"))
        val notes = mutableListOf<String>()
        run(Phone(5), planner, notes)
        assertTrue(planner.asked[1].items.any { it.text == "Lamp" })
        assertTrue(notes.toString(), notes.any { it.startsWith("page_load") && it.endsWith("filled=true") })
    }

    /** Its last step reads the page the first one opened. */
    @Test fun aPageThatIsReadAtTheEndOfAnAnswerIsWaitedForAndItsTextComesWithTheNextQuestion() {
        var read: ScreenView? = null
        val phone = Phone(5)
        val hands = object : Hands by phone {
            override fun observe() = phone.observe()
            override fun quickLook() = phone.quickLook()
            override fun empty(view: ScreenView, again: Boolean) = phone.empty(view, again)
            override fun perform(act: Act, view: ScreenView, more: Boolean) = phone.perform(act, view)
            override fun perform(act: Act, view: ScreenView) = phone.perform(act, view)
            override fun readText(act: Act.ReadText, view: ScreenView): FileSight { read = view; return FileSight("THE PAGE", status = "Its text is attached.") }
        }
        val sights = mutableListOf<String?>()
        val done = mutableListOf<List<String>>()
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("Not used")
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                sights += progress.sight?.text
                done += history.map { it.result }
                return if (sights.size > 1) Decision(Act.GiveUp("Enough"), "Working") else checkNotNull(LineWire.decode(
                    """{"steps":[{"note":"Opening","effect":"NONE","act":{"op":"Tap","target":{"ref":1}}},{"note":"Reading","effect":"NONE","act":{"op":"ReadText","target":null,"reach":"here","part":1}}],"notes":""}""", view))
            }
        }
        AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true }).start("Read the page", "run")
        assertTrue(checkNotNull(read).items.any { it.text == "Lamp" })
        assertEquals(listOf(null, "THE PAGE"), sights.take(2))
        assertEquals(listOf("Screen changed. Check the result.", "Its text is attached."), done[1])
    }

    @Test fun aReadyPageIsNotLookedAtAgain() {
        val phone = Phone(0)
        val notes = mutableListOf<String>()
        run(phone, Planner(Act.Tap(1), Act.GiveUp("Enough")), notes)
        assertTrue(notes.none { it.startsWith("page_load") })
    }

    @Test fun aPageThatStaysEmptyEndsTheWaitAndIsNotWaitedForAgain() {
        val planner = Planner(Act.Tap(1), Act.Tap(1), Act.Back, Act.GiveUp("Enough"))
        val notes = mutableListOf<String>()
        val began = System.nanoTime()
        run(Phone(Int.MAX_VALUE), planner, notes)
        assertEquals(notes.toString(), 1, notes.count { it.startsWith("page_load") })
        assertTrue((System.nanoTime() - began) / 1_000_000 < PageLoad.LIMIT_MS + 2_500)
    }
}
