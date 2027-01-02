package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The phone's own default browser is told to the planner, and its address bar is a plain search box. */
class DefaultBrowserTest {
    private val installed = listOf("Calendar", "Chrome", "Clock", "Edge", "Lab Notes", "Samsung Internet", "Settings")
    private val home = ScreenView("launcher", "Home", emptyList())
    private fun opening(goal: String, browser: String, apps: List<String> = installed, view: ScreenView = home) =
        checkNotNull(EngineJson.read(LineWire.opening(goal, "now", view.copy(browser = browser), emptyList(), apps)))
    private fun apps(opening: Map<*, *>) = opening["apps"] as List<*>

    @Test fun defaultEdgeTakesTheFixedPlace() {
        val told = opening("Open example.com", "Edge")
        assertEquals("Edge", told["default_browser"])
        assertEquals(listOf("Calendar", "Clock", "Edge", "Settings"), apps(told))
        val older = checkNotNull(EngineJson.read(
            asked("Open example.com", "now", home.copy(browser = "Edge"), emptyList(), installed)))
        assertEquals("Edge", older["default_browser"])
        assertEquals(apps(told), apps(older))
    }

    @Test fun defaultChromeIsListedAndMarked() {
        val told = opening("Open example.com", "Chrome")
        assertEquals("Chrome", told["default_browser"])
        assertEquals(listOf("Calendar", "Chrome", "Clock", "Settings"), apps(told))
    }

    @Test fun noDefaultKeepsTheListAsItWas() {
        for (told in listOf(opening("Open example.com", ""), opening("Open example.com", "Hidden"))) {
            assertFalse("default_browser" in told)
            assertEquals(listOf("Calendar", "Chrome", "Clock", "Settings"), apps(told))
        }
    }

    @Test fun aNamedBrowserIsListedBesideTheDefault() {
        val told = opening("Open example.com in Chrome", "Edge")
        assertEquals("Edge", told["default_browser"])
        assertEquals(listOf("Chrome", "Calendar", "Clock", "Edge", "Settings"), apps(told))
    }

    @Test fun twoIconsOfTheDefaultAreBothListed() {
        val two = listOf("Chrome", "Edge (Work)", "Edge (Home)")
        assertEquals(listOf("Edge (Work)", "Edge (Home)"), apps(opening("Open example.com", "Edge", two)))
    }

    @Test fun theLoopReadsItOnceARequestAndTellsThePlanner() {
        var reads = 0
        val seen = mutableListOf<String>()
        val hands = object : Hands {
            override fun apps() = installed
            override fun observe() = home
            override fun perform(act: Act, view: ScreenView): Done = Done.Unchanged(view)
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                seen += view.browser
                return if (seen.size == 1) Decision(Act.OpenApp("Edge"), "Opening") else Decision(Act.Finish("Done.", "Home"), "Done")
            }
        }
        AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true }, defaultBrowser = { reads++; "Edge" }).start("Open example.com", "test")
        assertTrue(seen.size > 1)
        assertEquals(setOf("Edge"), seen.toSet())
        assertEquals(1, reads)
    }

    @Test fun onlyARealBrowserCountsAsTheDefault() {
        val able = listOf("com.microsoft.emmx", "com.android.chrome")
        assertEquals("com.microsoft.emmx", DefaultBrowser.pick("com.microsoft.emmx", able))
        assertNull("Android's chooser", DefaultBrowser.pick("android", able))
        assertNull(DefaultBrowser.pick(null, able))
    }

    private fun field(viewId: String) = ScreenItem(1, "field", "", "Search or type web address", tappable = true, editable = true,
        id = viewId.substringAfterLast('/'), viewId = viewId, area = listOf(60, 80, 940, 150))

    @Test fun aPagesOwnFieldIsNotTheAddressBar() {
        for ((app, id) in listOf("com.microsoft.emmx" to "url_bar", "com.microsoft.emmx" to "com.android.chrome:id/url_bar",
            "com.android.chrome" to "com.microsoft.emmx:id/url_bar", "com.sec.android.app.sbrowser" to "location_bar_edit_text",
            "com.sec.android.app.sbrowser" to "com.sec.android.app.sbrowser:id/url_bar", "org.example.browser" to "org.example.browser:id/url_bar"))
            assertFalse("$app $id", AgentGate.addressBar(app, field(id)))
    }

    @Test fun eachKnownBrowsersOwnFieldIsTheAddressBar() {
        for ((app, id) in listOf("com.android.chrome" to "url_bar", "com.microsoft.emmx" to "url_bar",
            "com.sec.android.app.sbrowser" to "location_bar_edit_text")) {
            assertTrue(app, AgentGate.addressBar(app, field("$app:id/$id")))
            // With another default, Chrome in front searches as before.
            val view = ScreenView(app, "Browser", listOf(field("$app:id/$id")), keyboard = true, browser = "Edge")
            assertEquals(app, AgentGate.Check.Allow, AgentGate.classify(view, emptyList(), Decision(Act.Type(1, "coffee", submit = true), "")))
        }
    }
}
