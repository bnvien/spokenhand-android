package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class PreciseScrollTest {
    private val amount = Act.ScrollBy(Direction.DOWN, 10)
    private fun screen(vararg shifts: Int, repeated: Boolean = false) = ScreenView("reader", "Reader",
        shifts.mapIndexed { i, dy ->
            val y = 250 + i * 110 - dy
            ScreenItem(i + 1, "row", if (repeated) "More" else "Item $i", id = "entry_$i",
                area = listOf(20, y, 980, y + 50))
        }, window = "reader#1")

    private fun report(vararg shifts: Int, repeated: Boolean = false) = PreciseScroll.report(amount,
        screen(*IntArray(shifts.size), repeated = repeated), screen(*shifts, repeated = repeated))

    @Test fun opposingSmallShiftsDoNotConfirmAScroll() {
        val result = report(5, -5)
        assertTrue(result, "Distance unverified" in result)
    }

    @Test fun identicalLabelsDoNotProvideIndependentEvidence() {
        val result = report(100, 100, repeated = true)
        assertTrue(result, "Distance unverified" in result)
    }

    @Test fun aMiddleRowCannotBridgeTwoConflictingGroups() {
        val result = report(90, 90, 100, 110, 110)
        assertTrue(result, "Distance unverified" in result)
    }

    @Test fun independentOverlappingLabelsGiveDirectionAndDistanceDespiteFixedRowsAndOutliers() {
        assertTrue("Estimated DOWN 10%" in report(0, 95, 105, -80))
        assertTrue("Estimated UP 10%" in report(-100, -100, 0))
        assertTrue("Distance unverified" in report(100, 0))
    }
}
