package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A call of its own inside a task, such as a search, never outlives the task's permission. */
class SpeculationTest {
    @Test fun childCannotOutliveOrReviveParent() {
        var now = 0L
        val parent = AccessWindow.agent({ now }) { true }
        repeat(4) { now += 70_000L; assertTrue(parent.renewAgent()) }
        val child = parent.child()
        assertEquals(280_000L, child.elapsedMs)
        val short = parent.child(maxMs = 5_000L)
        now += 20_000L
        assertFalse(short.active())
        assertTrue(child.active())
        now += 100_000L
        assertFalse(child.active())
        assertFalse(parent.active())
    }
}
