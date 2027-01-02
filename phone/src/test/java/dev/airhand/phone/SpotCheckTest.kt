package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotCheckTest {
    private val n = SpotCheck.GRID
    private val water = 0xff78b4d7.toInt()
    private val sand = 0xffe4d096.toInt()
    private fun square(color: (Int, Int) -> Int) = IntArray(n * n) { color(it % n, it / n) }
    private val sea = square { _, _ -> water }
    private fun island(dx: Int = 0, size: Int = 4) = square { x, y -> if (x - dx in n / 2 - size until n / 2 + size && y in n / 2 - size until n / 2 + size) sand else water }

    @Test fun anUnchangedSpotIsTouched() {
        assertFalse(SpotCheck().holds(500, 500, island(), island()))
        assertFalse(SpotCheck.changed(sea, sea))
    }

    @Test fun somethingThatLeftOrArrivedHoldsTheTouch() {
        assertTrue(SpotCheck.changed(island(), sea))
        assertTrue(SpotCheck.changed(sea, island()))
        assertTrue("a small thing under the finger", SpotCheck.changed(island(size = 2), sea))
        assertTrue("moved by its own width", SpotCheck.changed(island(), island(dx = 8)))
    }

    @Test fun compressionAFadeAndASmallShiftDoNot() {
        assertFalse(SpotCheck.changed(island(), island(dx = 1)))
        assertFalse(SpotCheck.changed(sea, square { x, y -> water + if ((x + y) % 2 == 0) 0x0a0a0a else 0 }))
        assertFalse("a blinking cursor", SpotCheck.changed(sea, square { x, _ -> if (x == n / 2) 0xff000000.toInt() else water }))
    }

    @Test fun aSpotThatNeverRestsIsHeldOnlyOnce() {
        val check = SpotCheck()
        assertTrue(check.holds(500, 500, sea, island()))
        assertFalse("chosen again after another look", check.holds(510, 490, sea, island()))
        assertTrue("later, another change counts again", check.holds(500, 500, sea, island()))
        assertTrue("another spot is a new choice", check.holds(100, 900, sea, island()))
    }

    @Test fun aSpotThatCouldNotBeCheckedIsHeldOnceAndNothingToCompareWithLeavesItToTheScreenData() {
        assertFalse(SpotCheck().holds(500, 500, null, sea))
        val check = SpotCheck()
        assertTrue(check.holds(500, 500, sea, null))
        assertFalse(check.holds(500, 500, sea, null))
        assertFalse(SpotCheck.changed(sea, IntArray(3)))
    }

    @Test fun theSquareStaysInsideThePicture() {
        assertEquals(Triple(470, 387, 60), SpotCheck.square(500, 500, 1000, 834))
        assertEquals(Triple(0, 0, 60), SpotCheck.square(0, 0, 1000, 834))
        assertEquals(Triple(940, 774, 60), SpotCheck.square(1000, 1000, 1000, 834))
        assertNull(SpotCheck.square(500, 500, 100, 80))
    }

    // A game board or a map lists nothing. With a picture of the spot, a clock elsewhere no longer matters.
    @Test fun whereNothingIsListedThePictureDecidesAndNotTheRestOfThePage() {
        fun page(clock: String, vararg more: ScreenItem) = ScreenView("game", "Game", listOf(ScreenItem(1, "text", clock, area = listOf(800, 20, 980, 60))) + more, window = "game#1")
        val button = ScreenItem(2, "button", "Pause", tappable = true, area = listOf(400, 400, 600, 600))
        val before = page("0:41")
        val after = page("0:42")
        assertTrue(ScreenReader.sameUnder(before, after, 500, 500, pictured = true))
        assertFalse("no picture to go by", ScreenReader.sameUnder(before, after, 500, 500))
        assertTrue(ScreenReader.sameUnder(before, before, 500, 500))
        // What is listed under the finger counts as ever, whatever the picture says.
        for (pictured in listOf(true, false)) {
            assertFalse("something came", ScreenReader.sameUnder(before, page("0:41", button), 500, 500, pictured))
            assertFalse("something left", ScreenReader.sameUnder(page("0:41", button), before, 500, 500, pictured))
            assertFalse("something else", ScreenReader.sameUnder(page("0:41", button), page("0:41", button.copy(text = "Buy")), 500, 500, pictured))
            assertFalse("the clock itself", ScreenReader.sameUnder(before, after, 900, 40, pictured))
            assertFalse("a panel came over it", ScreenReader.sameUnder(before, before.copy(panels = listOf(listOf(450, 450, 550, 550))), 500, 500, pictured))
        }
        // Without two pictures the hands ask for the whole page, and an announced final action always does.
        AppSource.once("pictured = finalAction == null)) return moved")
        AppSource.once("if (changed == null && !ScreenReader.sameUnder(view, fresh, act.x, act.y)) return moved")
    }

    @Test fun aFailedScreenshotKeepsTheChosenPictureForTheComparisonButAPrivatePageDoesNot() {
        val before = Pictures.allowed
        Pictures.allowed = true
        try {
            val bytes = byteArrayOf(1, 2, 3)
            fun view(block: PictureBlock?) = ScreenView("app", "App", emptyList(), image = bytes, imageBlock = block)
            assertTrue(view(null).comparable() === bytes)
            assertTrue(view(PictureBlock.UNKNOWN).comparable() === bytes)
            assertNull("never sent", view(PictureBlock.UNKNOWN).picture)
            assertNull(view(PictureBlock.PRIVATE).comparable())
            assertNull(view(PictureBlock.REFUSED).comparable())
        } finally { Pictures.allowed = before }
    }
}
