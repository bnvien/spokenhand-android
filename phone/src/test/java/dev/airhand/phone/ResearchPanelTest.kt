package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ResearchPanelTest {
    private val page = listOf(0, 0, 1000, 1000)
    private val outer = ScreenItem(1, "list", scrollable = true, area = page)
    private val inner = outer.copy(ref = 7, area = listOf(0, 370, 450, 982))
    private fun screen(vararg items: ScreenItem) = ScreenView("example.directory", "Directory", items.toList())

    @Test fun noParentActionAndNoSwipeOutsideSelectedPanel() {
        for (width in listOf(125, 250, 450, 500)) for (left in listOf(0, 1000 - width))
            for (top in listOf(125, 370, 600)) for (direction in listOf(Direction.UP, Direction.DOWN)) {
                val area = listOf(left, top, left + width, 982)
                val child = RawNode("ViewGroup", bounds = area, scrollable = true, scrollActions = emptySet())
                val parent = RawNode("ScrollView", scrollable = true, bounds = page, children = listOf(child),
                    scrollActions = setOf("up", "down"))
                assertTrue(Scrolling.plan(parent, child, direction) is Scrolling.Plan.Action)
                val plan = Scrolling.plan(parent, child, direction, confined = true)
                assertEquals(Scrolling.Plan.Swipe(area), plan)
                val path = checkNotNull(Scrolling.stroke((plan as Scrolling.Plan.Swipe).bounds,
                    page, direction, 30, slop = 10, safe = listOf(40, 60, 960, 920), confined = true))
                for ((x, y) in path.chunked(2)) {
                    assertTrue(x in left until left + width)
                    assertTrue(y in top until 920)
                }
                assertEquals(direction == Direction.DOWN, path[1] > path[3])
            }
        assertNull(Scrolling.stroke(listOf(0, 500, 250, 516), page, Direction.UP, 30, confined = true))
    }

    @Test fun requireAnActualListWhenSeveralCanMove() {
        val two = screen(outer, inner)
        val amount = Act.ScrollBy(Direction.DOWN, 40)
        assertFalse(Scrolling.needsPanel(screen(outer), amount))
        assertFalse(Scrolling.needsPanel(screen(outer, inner.copy(axis = "horizontal")), amount))
        assertTrue(Scrolling.needsPanel(two, amount))
        assertTrue(Scrolling.needsPanel(two, Act.Scroll(null, Direction.DOWN)))
        assertTrue(Scrolling.needsPanel(two, Act.Scroll(4, Direction.DOWN)))
        val scroll = Act.Scroll(7, Direction.DOWN)
        assertFalse(Scrolling.needsPanel(two, scroll))
        assertTrue(Scrolling.needsPanel(screen(outer), scroll))
        assertTrue(Scrolling.needsPanel(screen(outer), amount, retarget = true))
        assertTrue(Scrolling.needsPanel(screen(outer, inner.copy(enabled = false)), scroll))
        assertTrue(Scrolling.needsPanel(screen(outer, inner.copy(area = emptyList())), scroll))
        assertTrue(Scrolling.needsPanel(screen(outer, inner.copy(ref = 8)), scroll))
    }

}
