package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A small popup that closed by itself costs no new question to the planner. */
class PopupGoneTest {
    private val whole = listOf(0, 0, 1000, 2000)
    private fun window(kind: String, id: Int, box: List<Int>, label: String, app: String = "lab.shop") =
        RawWindow(kind, app, "", RawNode("FrameLayout", bounds = box, children = listOf(RawNode("Button", text = label, bounds = listOf(box[0] + 50, box[1] + 50, box[0] + 400, box[1] + 150), clickable = true))), kind == "app", box, id = id)
    private val page = window("app", 7, whole, "Account")
    private fun read(vararg windows: RawWindow) = checkNotNull(ScreenReader.summarize(windows.toList(), 1000, 2000, { it }).first).view
    private val hint = read(window("dialog", 9, listOf(100, 1300, 900, 1560), "Got it"), page)
    private val plain = read(page)
    private fun other(act: Act, from: ScreenView, to: ScreenView, strict: Boolean = false) = Hands.otherScreen(act, from, to, strict)

    @Test fun aStepOnThePageGoesOnWhenOnlyThePopupIsGone() {
        assertEquals("lab.shop#9" to "lab.shop#7", hint.window to hint.under)
        assertEquals("lab.shop#7" to "", plain.window to plain.under)
        assertFalse(other(Act.Tap(1), hint, plain))
        assertTrue("Back was meant for the popup", other(Act.Back, hint, plain))
        assertTrue("A final step needs the very same screen", other(Act.Tap(1), hint, plain, strict = true))
    }

    @Test fun anotherPageOrANewWindowInFrontStillStopsAStepOnThePage() {
        val next = read(window("app", 8, whole, "Account"))
        assertTrue(other(Act.Tap(1), hint, next))
        assertTrue(other(Act.Tap(1), plain, next))
        assertTrue("A popup that came may lie over the control", other(Act.Tap(1), plain, hint))
        assertTrue(other(Act.Tap(1), hint, plain.copy(dialog = true)))
    }

    @Test fun aStepThatNeedsNoPageIsNeverStoppedByOne() {
        val next = read(window("app", 8, whole, "Account"))
        for (act in listOf(Act.OpenApp("Shop"), Act.Home, Act.Wait)) {
            assertFalse(other(act, plain, next))
            assertTrue(other(act, plain, next, strict = true))
        }
    }
}
