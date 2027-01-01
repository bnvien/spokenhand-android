package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class SessionMemoryTest {
    private val send = ScreenView("Messages", "Messages", listOf(
        ScreenItem(1, "button", "Send", tappable = true),
        ScreenItem(2, "heading", "Sam", area = listOf(70, 40, 450, 100)),
        ScreenItem(3, "field", "Going home", "Message", editable = true, area = listOf(30, 780, 900, 860))))
    private val tap = Decision(Act.Tap(1), "Sending")
    private val goal = "Text Sam Going home"
    private val permit = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }

    /** Sends leave no receipt, so every dispatched send is uncertain. */
    private class Hands(var screen: ScreenView) : dev.airhand.phone.Hands {
        var sends = 0
        override fun quickLook() = screen.copy(image = null)
        override fun apps() = listOf("Messages")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { sends++; return Done.Unchanged(view) }
    }

    @Test fun theWaitingRequestIsTakenOnceAndStopClearsIt() {
        val memory = SessionMemory()
        assertNull(memory.take())
        memory.hold("Text Sam hi")
        assertEquals(AgentLoop.Request("Text Sam hi"), memory.take())
        assertNull(memory.take())
        memory.hold("Text Sam hi")
        memory.stop()
        assertNull(memory.take())
        memory.hold("Text Sam hi")
        memory.end()
        assertNull(memory.waiting)
    }
}
