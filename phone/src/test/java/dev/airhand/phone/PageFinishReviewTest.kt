package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Stress the local boundary. No external action is allowed. */
class PageFinishReviewTest {
    private val page = ScreenView("com.android.settings", "Settings",
        listOf(ScreenItem(1, "heading", "Accessibility"), ScreenItem(2, "row", "TalkBack", tappable = true)),
        window = "com.android.settings#31")
    private val other = page.copy(items = listOf(ScreenItem(1, "heading", "Display")))
    private val home = ScreenView("launcher", "Home", listOf(ScreenItem(1, "text", "Home")))
    private val answer = "Accessibility settings are open."
    private var reported = ""
    private var calls = 0
    private val actions = mutableListOf<Act>()

    private fun run(shown: ScreenView = page, quick: ScreenView = shown,
                    summary: String = answer, refused: Boolean = false,
                    goal: String = "Open accessibility settings"): AgentState {
        val hands = object : Hands {
            override fun apps() = listOf("Settings")
            override fun observe() = if (actions.isEmpty()) home else shown
            override fun quickLook() = if (actions.isEmpty()) home else quick
            override fun perform(act: Act, view: ScreenView): Done {
                actions += act
                check(act is Act.OpenSettings)
                return if (refused) Done.Refused("No launch") else Done.Changed(shown)
            }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) =
                if (++calls == 1) Decision(Act.OpenSettings(SettingsPage.ACCESSIBILITY), "Open Accessibility",
                    following = listOf(Decision(Act.Finish(summary, "Accessibility"), "Page open")))
                else Decision(Act.GiveUp("No proof"), "Stop")
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true }).start(goal, "probe")
        assertEquals(listOf(Act.OpenSettings(SettingsPage.ACCESSIBILITY)), actions)
        reported = result.summary
        return result.state
    }

    @Test fun failedLaunchDropsAnswer() {
        assertNotEquals(AgentState.FINISH, run(refused = true))
    }

    @Test fun navigationDoesNotInvokeASecondReview() =
        assertEquals(AgentState.FINISH, run(quick = other))

    @Test fun cannotInsertCommitOrTapIntoPageBatch() {
        fun step(op: String, fields: Map<String, Any>, effect: String = "NONE") =
            mapOf("note" to "Step", "effect" to effect, "act" to mapOf("op" to op) + fields)
        val open = step("OpenSettings", mapOf("page" to "accessibility"))
        val finish = step("Finish", mapOf("text" to answer, "evidence" to "Accessibility"))
        for (effect in listOf("NONE", "COMMIT", "CHANGE")) {
            val tap = step("Tap", mapOf("ref" to 2), effect)
            assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(open, tap, finish)) }
            assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(open, finish, tap)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentWire.batch(listOf(open, finish + ("effect" to "COMMIT")))
        }
    }

    private fun fromWindow(title: String): ScreenView {
        val bounds = listOf(0, 0, 1080, 1920)
        val heading = RawNode("TextView", text = "Accessibility", heading = true, bounds = listOf(0, 50, 800, 200))
        val root = RawNode("FrameLayout", bounds = bounds, children = listOf(heading))
        val window = RawWindow("app", page.app, title, root, focused = true, bounds = bounds, id = 31)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1080, 1920, { "Settings" }).first).view
    }

    @Test fun actualSettingsWindowUsesOneCallAndPlannerAnswer() {
        assertEquals(AgentState.FINISH, run(fromWindow("Accessibility"), summary = "Accessibility is open."))
        assertEquals("Accessibility is open.", reported)
        assertEquals(1, calls)
    }
}
