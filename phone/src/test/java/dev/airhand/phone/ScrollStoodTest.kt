package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Rows that a page loads by itself are no sign that a finger moved it. A real scroll is never taken for one that did not happen. */
class ScrollStoodTest {
    private val down = Act.Scroll(null, Direction.DOWN)
    private val list = ScreenItem(1, "list", scrollable = true, area = listOf(0, 100, 1000, 900))
    private val bars = listOf(ScreenItem(50, "text", "Lab Shop", area = listOf(0, 30, 1000, 90)), ScreenItem(51, "tab", "Home", tappable = true, area = listOf(0, 920, 300, 990)))
    private fun row(n: Int, top: Int, high: Int = 80, role: String = "button", text: String = "Lamp $n") = ScreenItem(n + 1, role, text, area = listOf(20, maxOf(top, 100), 980, minOf(top + high, 900)))
    private fun page(vararg rows: ScreenItem, holds: List<ScreenItem> = listOf(list)) = ScreenView("fixture.shop", "Lab", bars + holds + rows, window = "w1")
    private fun stood(before: ScreenView, after: ScreenView, act: Act.Scroll = down) = Scrolling.stood(act, before, after)

    @Test fun rowsThatComeByThemselvesAreNoScroll() {
        val few = arrayOf(row(1, 110), row(2, 200), row(3, 290))
        assertTrue(stood(page(*few), page(*few, row(4, 380), row(5, 470))))
        // Too short to have a list, and one that has become long enough meanwhile.
        val low = arrayOf(row(1, 160), row(2, 250), row(3, 340))
        assertTrue(stood(page(*low, holds = emptyList()), page(*low, row(4, 430), holds = emptyList())))
        assertTrue(stood(page(*low, holds = emptyList()), page(*low, row(4, 430), row(5, 520), row(6, 610), row(7, 700), row(8, 790))))
        assertTrue("The bars may change", stood(page(*few), page(*few, row(4, 380)).let { p -> p.copy(items = p.items.map { if (it.text == "Lab Shop") it.copy(text = "Lab Shop (4)") else it }) }))
    }

    @Test fun aRealScrollIsNone() {
        // Short: a hundredth of the screen. At the end of the list: what is left. With rows that come at the same time.
        for (by in listOf(3, 10, 60, 400)) assertFalse("$by", stood(page(row(1, 110), row(2, 400), row(3, 690)), page(row(1, 110 - by), row(2, 400 - by), row(3, 690 - by), row(4, 880))))
        // Few tall entries, one of them before and after.
        assertFalse(stood(page(row(1, 110, 700, "text"), row(2, 810, 90, "text")), page(row(1, 100, 400, "text"), row(2, 500, 400, "text"))))
        // The heading stays, the rows go.
        val heading = row(9, 100, 60, "heading", "All lamps")
        assertFalse(stood(page(heading, row(1, 170), row(2, 260)), page(heading, row(2, 170), row(3, 260))))
        // The next page of a viewer: the same buttons, other words.
        val like = row(7, 600, 60, text = "Like")
        assertFalse(stood(page(like, row(1, 750, 60, "text", "A pond")), page(like, row(1, 750, 60, "text", "A hill"))))
    }

    /** The end of SpokenHand's own chat, December 27, 2026: the row behind the status bar was there before the swipe and not after it. */
    @Test fun aRowBehindTheStatusBarTellsNothing() {
        val whole = ScreenItem(1, "list", scrollable = true, area = listOf(0, 0, 1000, 1000))
        val status = listOf(listOf(0, 0, 1000, 40))
        fun at(n: Int, top: Int, bottom: Int) = ScreenItem(n + 1, "row", "Question $n", area = listOf(35, top, 668, bottom))
        fun chat(vararg rows: ScreenItem) = ScreenView("fixture.chat", "Lab", listOf(whole) + rows, window = "w1")
        fun stood(before: ScreenView, after: ScreenView, over: List<List<Int>> = status) = Scrolling.stood(down, before, after, over = over)
        val rest = arrayOf(at(2, 78, 139), at(3, 186, 217))
        for (hidden in listOf(at(1, 0, 31), at(1, 6, 40))) {
            assertTrue(stood(chat(hidden, *rest), chat(*rest)))
            assertTrue(stood(chat(*rest), chat(hidden, *rest)))
            assertFalse("Nothing is over it", stood(chat(hidden, *rest), chat(*rest), emptyList()))
        }
        assertFalse("It looks out below the bar", stood(chat(at(1, 0, 48), *rest), chat(*rest)))
        assertFalse("A row in sight is gone", stood(chat(at(1, 0, 31), *rest), chat(at(3, 186, 217))))
        for (by in listOf(3, 10, 60)) assertFalse("The page moved by $by", stood(chat(at(1, 0, 31), *rest), chat(at(2, 78 - by, 139 - by), at(3, 186 - by, 217 - by))))
        assertFalse("Nothing else to compare", stood(chat(at(1, 0, 31)), chat()))
        assertTrue("A clear window over all of it", stood(chat(*rest), chat(*rest, at(4, 264, 325)), listOf(listOf(0, 0, 1000, 1000))))
    }

    @Test fun whatCannotBeComparedIsJudgedAsBefore() {
        val more = row(5, 700)
        assertFalse("Only bars", stood(page(), page(more)))
        for (heading in listOf(row(9, 100, 60, "heading", "All lamps"), row(9, 300, 60, "heading", "All lamps"), row(9, 100, 60, "text", "All lamps"))) assertFalse("A heading alone", stood(page(heading), page(heading, more)))
        val film = ScreenItem(8, "image", area = listOf(0, 100, 1000, 900))
        assertFalse("A film with its buttons", stood(page(film, row(7, 600, text = "Like")), page(film, row(7, 600, text = "Like"), more)))
        val picture = ScreenItem(8, "image", area = listOf(0, 200, 1000, 400))
        assertFalse("A picture without a word has moved", stood(page(picture, row(1, 500)), page(picture.copy(area = listOf(0, 100, 1000, 300)), row(1, 500))))
        val few = arrayOf(row(1, 110), row(2, 200))
        for (other in listOf(page(*few, more).copy(window = "w2"), page(*few, more).copy(dialog = true), page(*few, more).copy(keyboard = true), page(*few, more).copy(unreadable = true)))
            assertFalse(stood(page(*few), other))
        assertFalse("Sideways without a list", stood(page(*few), page(*few, more), Act.Scroll(null, Direction.RIGHT)))
    }

    /** The one place where it is asked, so that both ways hear of it: the short way and the planner's. An app that says it scrolled is believed. */
    @Test fun theHandsAskOnceForBothWays() {
        val hands = java.io.File("src/main/java/dev/airhand/phone/PhoneHands.kt").readText()
        assertEquals(1, Regex("Scrolling\\.stood\\(").findAll(hands).count())
        assertTrue("It knows the windows over the page", "at.second, over)" in hands)
        assertTrue("return stands && !told" in hands && "if (stood) Done.Unchanged(after" in hands)
    }
}
