package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Undoing a drag is not a phone feature. The planner reads the earlier steps and
 * chooses an ordinary drag back. */
class DragByContextTest {
    private val icon = ScreenItem(2, "row", "Photo", tappable = true, area = listOf(760, 300, 920, 400))
    private val folder = icon.copy(ref = 3, text = "Album", area = listOf(760, 510, 920, 610))
    private val grid = ScreenView("viewer", "Viewer", listOf(icon, folder), window = "viewer#1")
    private fun wire(op: String, vararg args: Pair<String, Any>) = mapOf(
        "note" to "Move", "effect" to "COMMIT", "act" to mapOf("op" to op, *args))

    @Test fun thereIsNoUndoOperationAndAnOrdinaryDragStillParses() {
        assertThrows(Exception::class.java) { AgentWire.parse(wire("UndoDrag", "ref" to 2)) }
        assertEquals(Act.DragDrop(2, spot = DropSpot(840, 350)),
            AgentWire.batch(listOf(wire("DragTo", "from" to 2, "x" to 840, "y" to 350))).act)
        assertTrue("DragTo" in liveTemplate())
        assertFalse("UndoDrag" in liveTemplate())
    }

    @Test fun theRecordOfADragTellsThePlannerWhereTheItemStarted() {
        val note = SessionThread.step(Act.DragDrop(2, 3), grid)
        assertNotNull(note)
        assertTrue(note!!, "Photo" in note && "from 840,350" in note && "Album" in note)
        val toSpot = SessionThread.step(Act.DragDrop(2, spot = DropSpot(200, 700)), grid)
        assertTrue(toSpot!!, "from 840,350" in toSpot && "200,700" in toSpot)
    }

    @Test fun aDragBackIsPlannedLikeAnyOtherDrag() {
        val back = DragDrop.plan(grid, Act.DragDrop(2, spot = DropSpot(840, 350).let { DropSpot(300, 300) }))
        assertNotNull(back)
        assertEquals(300, back!!.to.x)
    }
}
