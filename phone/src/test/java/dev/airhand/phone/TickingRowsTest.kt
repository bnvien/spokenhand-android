package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A Settings row that changes by itself, such as Up time, must not make a read answer unstable, nor be answered stale. */
class TickingRowsTest {
    private fun about(seconds: Int, app: String = "com.android.settings", split: Boolean = false) = ScreenView(app, "Settings",
        listOf(ScreenItem(1, "heading", "About emulated device"), ScreenItem(2, "row", "Android version · 17", tappable = true)) +
            if (split) listOf(ScreenItem(3, "text", "Up time"), ScreenItem(4, "text", "0:00:%02d".format(seconds)))
            else listOf(ScreenItem(3, "row", "Up time · 0:00:%02d".format(seconds))))

    private fun run(answer: String, app: String = "com.android.settings", split: Boolean = false): AgentResult {
        var seconds = 0
        val hands = object : Hands {
            override fun apps() = listOf("Settings")
            // Every look is a second later, as on the real page.
            override fun observe() = about(++seconds, app, split)
            override fun perform(act: Act, view: ScreenView): Done = error("nothing to tap")
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = Decision(Act.Finish(answer, "About row"), "Reading")
        }
        return AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true })
            .start("What version of Android is this?", "run")
    }

    @Test fun upTimeTickingDoesNotUnsettleTheVersion() {
        for (split in listOf(false, true)) {
            val result = run("Android version · 17", split = split)
            assertEquals("split=$split", AgentState.FINISH, result.state)
        }
    }
}
