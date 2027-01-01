package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The real About page, read by ScreenReader: Uptime is a long-clickable row whose details repeat its ticking value. */
class TickingRowReadTest {
    private fun row(title: String, value: String, top: Int, click: Boolean) = RawNode("LinearLayout",
        bounds = listOf(0, top, 1000, top + 100), clickable = click, longClickable = !click, children = listOf(
            RawNode("TextView", id = "android:id/title", text = title, bounds = listOf(40, top + 10, 900, top + 50)),
            RawNode("TextView", id = "android:id/summary", text = value, bounds = listOf(40, top + 55, 900, top + 90))))

    private fun about(seconds: Int): ScreenView {
        val list = RawNode("RecyclerView", id = "com.android.settings:id/recycler_view", scrollable = true,
            bounds = listOf(0, 200, 1000, 1000), children = listOf(
                row("Android version", "17", 300, click = true),
                row("Uptime", "10:24:%02d".format(seconds), 500, click = false)))
        val root = RawNode("FrameLayout", bounds = listOf(0, 0, 1000, 1000), children = listOf(
            RawNode("TextView", text = "About emulated device", heading = true, bounds = listOf(100, 40, 800, 120)), list))
        val window = RawWindow("app", "com.android.settings", "About emulated device", root, true, listOf(0, 0, 1000, 1000))
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Settings" }).first).view
    }

    @Test fun theReadRowKeepsItsValueInItsDetails() {
        val up = about(29).items.single { it.text.startsWith("Uptime") }
        assertEquals("Uptime · 10:24:29", up.text)
        assertEquals("Uptime · 10:24:29", up.rowInfo?.text)
    }

    @Test fun theLoopFinishesWithTheRealRow() {
        var seconds = 28
        val hands = object : Hands {
            override fun apps() = listOf("Settings")
            override fun observe() = about(++seconds)
            override fun perform(act: Act, view: ScreenView): Done = error("nothing to tap")
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) =
                Decision(Act.Finish("Settings → About emulated device shows “Android version · 17”.", "About row"), "Reading")
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true })
            .start("What version of Android is this?", "run")
        assertEquals(result.summary, AgentState.FINISH, result.state)
    }

    /** As the emulator's About page reads after a scroll: Uptime is not a control, so its title and value are two texts. */
    private fun scrolled(seconds: Int): ScreenView {
        fun text(id: String, value: String, top: Int) =
            RawNode("TextView", id = "android:id/$id", text = value, bounds = listOf(40, top, 400, top + 40))
        val list = RawNode("RecyclerView", id = "com.android.settings:id/recycler_view", scrollable = true,
            bounds = listOf(0, 200, 1000, 1000), children = listOf(
                row("Android version", "17", 300, click = true),
                RawNode("LinearLayout", bounds = listOf(0, 500, 1000, 600), children = listOf(
                    text("title", "Uptime", 510), text("summary", "10:24:%02d".format(seconds), 550)))))
        val root = RawNode("FrameLayout", bounds = listOf(0, 0, 1000, 1000), children = listOf(
            RawNode("TextView", text = "About emulated device", heading = true, bounds = listOf(100, 40, 800, 120)), list))
        val window = RawWindow("app", "com.android.settings", "About emulated device", root, true, listOf(0, 0, 1000, 1000))
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Settings" }).first).view
    }

    @Test fun theLoopFinishesWhenTheAnswerSaysRunning() {
        var seconds = 28
        val hands = object : Hands {
            override fun apps() = listOf("Settings")
            override fun observe() = scrolled(++seconds)
            override fun perform(act: Act, view: ScreenView): Done = error("nothing to tap")
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) =
                Decision(Act.Finish("This device is running Android 17.",
                    "Settings → About emulated device shows “Android version · 17”."), "Reading")
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true })
            .start("What version of Android is this?", "run")
        assertEquals(result.summary, AgentState.FINISH, result.state)
    }
}
