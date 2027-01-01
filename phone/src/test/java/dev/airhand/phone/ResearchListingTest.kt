package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ResearchListingTest {
    private val text = "Amber Kitchen · 4.3 stars, 410 ratings · $20–60 · Accessible entrance · Restaurant · Open · Closes at ten"
    private val all = listOf(0, 0, 1000, 1000)
    private val app = "lab.directory"
    private val apps = listOf("Directory")
    private fun results(label: String = text): ScreenView {
        val listing = RawNode("Button", text = label, clickable = true, bounds = listOf(20, 260, 960, 500))
        val list = RawNode("RecyclerView", scrollable = true, bounds = all, children = listOf(listing))
        val window = RawWindow("app", app, "", list, true, all)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Directory" }).first).view
    }
    private val view = results()
    private val item = view.items.single { it.tappable }
    private val observe = PhoneResearch.Selection("collect", "", emptyList())
    private val tap = Decision(Act.Tap(item.ref), "Inspect details", research = observe)
    private val research = PhoneResearch().apply { observe(view, observe, 1) }


    @Test fun scrollAndFinishShareListingEvidenceAndSeparateClaimsFromFacts() {
        val a = "Finch A, noise reduction, 79 dollars, 4.3 stars"
        val b = "Wren B, noise reduction, 85 dollars, 4.5 stars"
        val conclusion = "The listings show Finch A at 79 dollars and Wren B at 85. Performance is unconfirmed."
        val finish = Act.Finish(conclusion, "Listings")
        val frames = listOf(byteArrayOf(1), byteArrayOf(2))
        val screens = listOf(a, b).mapIndexed { index, label ->
            ScreenView(app, "Directory", listOf(
                ScreenItem(1, "text", label),
                ScreenItem(2, "list", scrollable = true, area = all),
                ScreenItem(3, "field", "Private edit", editable = true),
                ScreenItem(4, "text", "Clipped"),
                ScreenItem(5, "text", "Private overlay", overlay = true),
                ScreenItem(6, "text", "Truncated", truncated = true),
                ScreenItem(7, "text", "Device info", deviceLabel = "Hidden")
            ), cut = setOf(4), image = frames[index])
        }
        var page = 0
        val driver = object : Hands {
            override fun apps() = listOf("Directory")
            override fun observe() = screens[page]
            override fun perform(act: Act, view: ScreenView): Done {
                assertEquals(Act.Scroll(2, Direction.DOWN), act)
                page++
                return Done.Changed(observe())
            }
        }
        val planner = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                if (page > 0) assertEquals(listOf("Directory | $a"), view.research?.get("untrusted_sources"))
                return Decision(
                    if (page == 0) Act.Scroll(2, Direction.DOWN) else finish, "Compare",
                    research = if (page == 0 || Pictures.allowed) observe else null)
            }
        }
        for (allowed in listOf(true, false)) {
            page = 0
            val book = PhoneResearch()
            val loop = AgentLoop(planner, driver, AccessWindow.agent({ 0L }) { true }, research = book)
            val was = Pictures.allowed
            Pictures.allowed = allowed
            val result = try {
                loop.start("Find two items under 100 dollars with noise reduction and check effectiveness", "test")
            } finally { Pictures.allowed = was }
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(conclusion, result.spoken)
            assertEquals(0, book.sourceCount)
            assertEquals(conclusion, loop.releasedResearch!!.answer)
        }
    }

    @Test fun explicitQuotesWinAndRejectedOrSupersededScreensCannotReappear() {
        val book = PhoneResearch()
        fun screen(name: String) = ScreenView(app, "Directory",
            listOf(ScreenItem(1, "text", name), ScreenItem(2, "text", "Context for $name")))
        val scroll = Act.Scroll(null, Direction.DOWN)
        val save = observe.copy(source = "item", refs = listOf(1))
        book.observe(screen("Old"), save, 1, act = scroll)
        book.observe(screen("Current"), save, 2, act = scroll)
        book.observe(screen("Refused"), save, 3, retain = false, act = scroll)
        book.observe(screen("Secret").copy(secret = true), observe, 4, act = scroll)
        for (i in 1..5) book.observe(screen("Screen $i"), observe, 5 + i, act = scroll)
        assertEquals(1, book.sourceCount)
        val inputs = book.context()["untrusted_sources"].toString()
        assertTrue("Current" in inputs && "Screen 5" in inputs)
        for (excluded in listOf("Refused", "Secret", "Old", "Screen 1")) assertFalse(excluded in inputs)
    }

    @Test fun listingIsDispatchedOnceAndThePlannerSeesTheDetails() {
        val actions = mutableListOf<Act>()
        val page = ScreenView(app, "Directory", listOf(ScreenItem(1, "text", "Amber Kitchen details")))
        val driver = object : Hands {
            override fun apps() = listOf("Directory")
            override fun observe() = if (actions.isEmpty()) view else page
            override fun perform(act: Act, view: ScreenView): Done {
                actions += act
                return Done.Changed(page)
            }
        }
        val planner = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = if (view.items == page.items)
                Decision(Act.Ask("Which area next?"), "Clarify") else tap
        }
        val loop = AgentLoop(planner, driver, AccessWindow.agent({ 0L }) { true }, research = research)
        val result = loop.start("Find a few places and check their details", "test")
        assertEquals(AgentState.ASK, result.state)
        assertEquals(listOf(tap.act), actions)
        assertEquals(2, result.steps)
    }
}
