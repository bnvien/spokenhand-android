package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionThreadTest {
    private fun list(n: Int) = ScreenView("mail", "Lab Mail", listOf(ScreenItem(1, "heading", "Inbox", area = listOf(0, 0, 1000, 80))) +
        (2..n).map { ScreenItem(it, "row", "Sender $it · Subject line number $it with a little preview text", tappable = true,
            area = listOf(0, it * 10, 1000, it * 10 + 9)) })

    private fun turn(thread: SessionThread, words: String, result: String, view: ScreenView? = null) {
        thread.begin(listOf(words))
        thread.step(SessionThread.step(Act.Tap(2), list(3)))
        thread.finished(result, emptyList(), view)
    }

    private fun read(text: String) = checkNotNull(EngineJson.read("{\"t\":$text}"))["t"] as List<*>

    @Test fun runningRequestStaysOutAndEveryTurnStaysIn() {
        val thread = SessionThread()
        assertNull(thread.text())
        turn(thread, "Open Lab Mail", "Lab Mail is open.", list(4))
        thread.begin(listOf("The second one"))
        thread.owner("no, the other one")
        val shown = checkNotNull(thread.text())
        val first = read(shown.levels.first())
        assertEquals(1, first.size)
        val only = first.single() as Map<*, *>
        assertEquals(listOf("Open Lab Mail"), only["owner"])
        assertEquals("Lab Mail is open.", only["result"])
        assertEquals(listOf("Tapped “Sender 2 · Subject line number 2 with a little preview text”"), only["steps"])
        assertEquals("Inbox", (only["screen"] as Map<*, *>)["title"])
        thread.finished("Opened Sender 3.", emptyList(), null)
        val both = read(checkNotNull(thread.text()).levels.first())
        assertEquals(listOf("The second one", "no, the other one"), (both[1] as Map<*, *>)["owner"])
        thread.clear()
        assertNull(thread.text())
    }

    @Test fun oldestScreenNotesGoFirstAndOwnerWordsStay() {
        val thread = SessionThread()
        repeat(60) { turn(thread, "Request number $it", "Result $it", list(8)) }
        val shown = checkNotNull(thread.text())
        val rich = read(shown.levels.first()).map { it as Map<*, *> }
        assertEquals(60, rich.size)
        // A typical thread stays within 8 to 12 KB: the optional parts get 6 KB, newest first.
        assertTrue(shown.levels.first().length > 6_000)
        assertTrue(rich.last().containsKey("screen"))
        assertFalse(rich.first().containsKey("screen"))
        val noted = rich.indexOfFirst { it.containsKey("screen") }
        assertTrue(rich.drop(noted).all { it.containsKey("screen") })
        // Every level down to the core keeps every owner turn.
        for (level in shown.levels.take(shown.core + 1)) {
            val turns = read(level).map { (it as Map<*, *>)["owner"] }
            assertEquals((0 until 60).map { listOf("Request number $it") }, turns)
        }
        assertTrue(shown.levels.zipWithNext().all { (a, b) -> a.length >= b.length })
    }

    @Test fun aSessionStartedWithinHalfAnHourContinuesTheConversation() {
        val thread = SessionThread()
        turn(thread, "Open Lab Mail", "Lab Mail is open.")
        thread.pause(1_000)
        thread.resume(1_000 + SessionThread.CARRY_MS)
        turn(thread, "Reply to the second one", "Draft ready.")
        val both = read(checkNotNull(thread.text()).levels.first()).map { it as Map<*, *> }
        assertEquals(listOf(null, true), both.map { it["new_session"] })
        thread.pause(5_000_000)
        thread.resume(5_000_001 + SessionThread.CARRY_MS)
        assertNull(thread.text())
    }

    @Test fun privateRequestLeavesNoTrace() {
        val thread = SessionThread()
        thread.begin(listOf("Text my wife"))
        thread.drop()
        thread.finished("Sent.", listOf("send"), null)
        assertNull(thread.text())
    }

    @Test fun threadFitsBesideAFullEightKilobyteScreen() {
        val thread = SessionThread()
        repeat(12) { turn(thread, "Request number $it about the inbox", "Result $it", list(10)) }
        val view = list(80).copy(thread = thread.text())
        fun items(text: String) = ((checkNotNull(EngineJson.read(text))["screen"] as Map<*, *>)["items"] as List<*>).size
        val alone = asked("The second one", "now", view.copy(thread = null), emptyList(), listOf("Lab Mail"))
        // The thread's own room goes on top: the screen keeps every item it had without the thread.
        val text = asked("The second one", "now", view, emptyList(), listOf("Lab Mail"))
        val input = checkNotNull(EngineJson.read(text))
        val turns = input["untrusted_thread"] as List<*>
        assertEquals(12, turns.size)
        assertEquals(items(alone), items(text))
    }

    @Test fun stepsSayWhatHappened() {
        val view = ScreenView("m", "Messages", listOf(ScreenItem(1, "field", hint = "Message", editable = true, area = listOf(0, 0, 1, 1)),
            ScreenItem(2, "list", scrollable = true, area = listOf(0, 0, 1, 1))))
        assertEquals("Typed “hi” into “Message”", SessionThread.step(Act.Type(1, "hi"), view))
        assertEquals("Scrolled up", SessionThread.step(Act.Scroll(null, Direction.UP), view))
        assertEquals("Opened Settings: wifi", SessionThread.step(Act.OpenSettings(SettingsPage.WIFI), view))
        assertNull(SessionThread.step(Act.Finish("Done", "x"), view))
    }
}
