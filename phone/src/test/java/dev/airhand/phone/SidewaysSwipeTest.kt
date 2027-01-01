package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "next photo" and "swipe left" were refused in a viewer that offers no list. */
class SidewaysSwipeTest {
    private fun item(ref: Int, role: String, area: List<Int>, text: String = "", list: Boolean = false, axis: String = "") =
        ScreenItem(ref, role, text, tappable = !list, scrollable = list, area = area, axis = axis)
    private fun view(vararg items: ScreenItem) = ScreenView("app.any", "Any", items.toList())
    private val all = listOf(0, 80, 1000, 950)
    private val rows = (0..7).map { item(it + 2, "row", listOf(0, 100 + it * 100, 1000, 195 + it * 100), "Mail $it") }

    @Test fun aPhotoViewerWithoutAListCanBeSwiped() {
        val viewer = view(item(1, "button", listOf(20, 60, 100, 100), "Navigate up"), item(2, "heading", listOf(400, 60, 600, 100), "Photos"),
            item(3, "text", listOf(460, 160, 540, 180), "1/2"), item(4, "row", listOf(980, 210, 1000, 300), "Edge panels"))
        assertFalse(Scrolling.onRow(viewer, 820, 500))
        // The whole viewer reported as one unnamed scroll area, and a photo with its own item.
        assertFalse(Scrolling.onRow(view(item(1, "list", all, list = true)), 820, 500))
        assertFalse(Scrolling.onRow(view(item(1, "list", all, list = true), item(2, "image", listOf(0, 200, 1000, 800))), 820, 500))
        // A map with a few buttons over it.
        assertFalse(Scrolling.onRow(view(item(1, "button", listOf(850, 700, 950, 760), "Location")), 820, 500))
    }

    @Test fun aSwipeNeverStartsOnARow() {
        val inbox = view(item(1, "list", all, list = true), *rows.toTypedArray())
        for (y in 100..900 step 10) assertTrue("$y", Scrolling.onRow(inbox, 820, y))
        // Above and below the list it is free.
        assertFalse(Scrolling.onRow(inbox, 820, 40))
        // An inbox with one mail, and rows that say nothing about being tappable.
        assertTrue(Scrolling.onRow(view(item(1, "list", all, list = true), rows[4]), 500, 550))
        assertTrue(Scrolling.onRow(view(item(1, "list", all, list = true), rows[4].copy(tappable = false)), 500, 550))
    }

    @Test fun aTallPostOrASidewaysStripIsNoRow() {
        val post = item(2, "image", listOf(0, 200, 1000, 700), "Photo by Lan")
        val label = item(3, "text", listOf(100, 400, 900, 430), "Caption")
        assertFalse(Scrolling.onRow(view(item(1, "list", all, list = true), post, label), 500, 410))
        val strip = item(1, "list", listOf(0, 300, 1000, 450), list = true, axis = "horizontal")
        assertFalse(Scrolling.onRow(view(strip, item(2, "image", listOf(0, 300, 400, 450))), 200, 400))
    }

    @Test fun thePlannerMayNameAPhotoOrARowSideways() {
        val inbox = view(rows[0], rows[1])
        val apps = listOf("Any")
        fun check(act: Act, effect: Effect = Effect.NONE) = AgentGate.classify(inbox, apps, Decision(act, "Swipe", effect))
        assertEquals(AgentGate.Check.Allow, check(Act.Scroll(2, Direction.RIGHT)))
        assertTrue(check(Act.Scroll(2, Direction.DOWN)) is AgentGate.Check.Retry)
        assertTrue(check(Act.Scroll(99, Direction.RIGHT)) is AgentGate.Check.Retry)
        // Final: it is announced for the named row. Without a row there is nothing to announce, so it is refused.
        assertNotNull(AgentGate.finalAction(inbox, apps, Decision(Act.Scroll(2, Direction.RIGHT), "Archive Mail 0", Effect.COMMIT)))
        assertNull(AgentGate.finalAction(inbox, apps, Decision(Act.Scroll(null, Direction.RIGHT), "Archive", Effect.COMMIT)))
    }

    @Test fun theReasonReachesThePlannerWhole() {
        // The loop passes on at most 160 characters of a refusal.
        assertTrue("${Scrolling.ON_ROW.length}", Scrolling.ON_ROW.length <= 160)
    }
}
