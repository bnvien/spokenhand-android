package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A web question while a private or unreadable page is in front. */
class ResearchOverAPrivatePageTest {
    private val login = ScreenView("fixture.bank", "Lab Bank", listOf(ScreenItem(1, "heading", "Account of Mira Vale"), ScreenItem(2, "field", "", hint = "Password", editable = true, secret = true)), window = "w1")
    private val pages = mapOf("a login" to login, "a page for a code" to PrivateScreens.view("fixture.bank", "Lab Bank"),
        "an unreadable page" to ScreenView("fixture.game", "Lab Game", listOf(ScreenItem(1, "text", "Hidden")), partial = true, unreadable = true, window = "w2"))
    private val found = WebEvidence("It is 330 metres high.", mapOf(java.net.URI("https://example.org/tower") to "Lab atlas"))

    private inner class Run(val page: ScreenView, vararg val steps: Decision) : Hands, Brain {
        val asked = mutableListOf<Act.Lookup>()
        val sentAlong = mutableListOf<String>()
        val pictures = mutableListOf<Any?>()
        val views = mutableListOf<ScreenView>()
        val results = mutableListOf<String>()
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override fun apps() = listOf("Lab Bank")
        override fun observe() = page
        override fun researchScreen(view: ScreenView): ScreenView = error("No picture")
        override fun closerLook(view: ScreenView, area: Act.LookCloser): CloserLook = error("No picture")
        override fun perform(act: Act, view: ScreenView): Done = error("Nothing to press")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            views += view
            history.lastOrNull()?.let { results += it.result }
            return steps.getOrNull(views.size - 1) ?: Decision(Act.GiveUp("Enough"), "Done")
        }
        fun go() = AgentLoop(this, this, AccessWindow.agent({ 0L }) { true }, research = PhoneResearch(search = { act, _, picture ->
            asked += act; pictures += picture; sentAlong += act.toString() + HostedSearch.request(act); found })).start("How high is the tower?", "one")
    }
    private fun collect(vararg refs: Int) = PhoneResearch.Selection("collect", if (refs.isEmpty()) "" else "Lab Bank", refs.toList())
    private val light = Decision(Act.Research("height of the tower", kind = ResearchKind.QUICK, answer = false), "Looking it up", research = collect())
    private val end = Decision(Act.Finish("It is 330 metres high.", ""), "Done", research = collect())

    @Test fun itRunsAndIsAnswered() {
        for ((what, page) in pages) {
            val run = Run(page, light, end)
            val result = run.go()
            assertEquals(what, AgentState.FINISH, result.state)
            assertEquals("It is 330 metres high.", result.summary)
            assertEquals(what, 1, run.asked.size)
        }
    }

    @Test fun nothingOfThePageGoesAlong() {
        for ((what, page) in pages) {
            val run = Run(page, light, end)
            run.go()
            assertTrue(what, run.pictures.all { it == null })
            assertTrue(what, run.sentAlong.none { "Mira" in it || "Bank" in it || "Password" in it })
        }
    }

    @Test fun itsWordsAreStillNoEvidenceAndItGivesNoPicture() {
        val words = Run(login, light.copy(research = collect(1)))
        assertEquals(AgentState.UNVERIFIED, words.go().state)
        assertTrue(words.asked.isEmpty())
        for (page in pages.values) {
            val picture = Run(page, Decision(Act.Research("What is this?", "", ResearchPicture()), "Asking", research = collect()))
            picture.go()
            assertTrue(picture.asked.isEmpty())
            assertTrue(picture.results.toString(), "No search was sent." in picture.results.first())
        }
    }
}
