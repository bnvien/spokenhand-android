package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ScrollSourceTest {
    private val chosen = ScreenItem(1, "list", id = "chosen", scrollable = true, area = listOf(0, 0, 400, 1000))
    private val other = chosen.copy(ref = 2, id = "other", area = listOf(400, 0, 1000, 1000))
    private val planned = ScreenView("reader", "Reader", listOf(chosen, other), window = "reader#1")

    private fun source(direction: Direction, ref: Int?, vararg items: ScreenItem): String? {
        val fresh = planned.copy(items = items.toList())
        val nodes = fresh.items.map {
            RawNode("RecyclerView", id = it.id, scrollable = it.scrollable, enabled = it.enabled,
                bounds = it.area, scrollActions = setOf(direction.name.lowercase()))
        }
        val match = planned.items.singleOrNull { it.ref == ref }?.let { ScreenReader.shifted(it, fresh) }
            ?.takeIf { it.scrollable && it.enabled }
        return Scrolling.source(Act.Scroll(ref, direction), planned, Summary(fresh, nodes), match)?.id
    }

    @Test fun aMissingOrDisabledNamedListCannotRedirectToAnotherList() {
        for (direction in Direction.entries) {
            assertNull(source(direction, 1, other.copy(ref = 1)))
            assertNull(source(direction, 1, chosen.copy(enabled = false), other))
            assertNull(source(direction, 1, chosen.copy(scrollable = false), other))
        }
    }

    @Test fun aMatchedListSurvivesRenumberingAndUnnamedRequestsKeepTheirFallback() {
        for (direction in Direction.entries) {
            assertEquals("chosen", source(direction, 1, other.copy(ref = 1), chosen.copy(ref = 2)))
            assertEquals("other", source(direction, null, chosen, other))
        }
    }
}
