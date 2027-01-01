package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class LivePlacementTest {
    private val cover = Box(8, 90, 1072, 2400)
    private val open = Box(8, 90, 2000, 2100)

    @Test fun pillStaysHomeUntilItsPlaceIsNeeded() {
        val home = LivePlacement.pill(700, 170, .5f, 0f, cover, emptyList(), 20)
        assertEquals(Box(190, 90, 890, 260), home)
        val moved = LivePlacement.pill(700, 170, .5f, 0f, cover, listOf(Box(0, 100, 1080, 300)), 20)
        assertEquals(Box(190, 320, 890, 490), moved)
        assertEquals(home, LivePlacement.pill(700, 170, .5f, 0f, cover, listOf(Box(0, 900, 1080, 1100)), 20))
    }

    @Test fun pillIsAlwaysOnScreenAndOffTheTargetWhenThereIsRoom() {
        val random = Random(7)
        for (free in listOf(cover, open)) repeat(3_000) {
            val w = 300 + random.nextInt(700)
            val h = 130 + random.nextInt(500)
            val targets = List(1 + random.nextInt(2)) {
                val x = random.nextInt(free.right); val y = random.nextInt(free.bottom)
                Box(x, y, x + 40 + random.nextInt(900), y + 40 + random.nextInt(260))
            }
            val spot = LivePlacement.pill(w, h, random.nextFloat(), random.nextFloat(), free, targets, 20)
            assertTrue(spot in free)
            assertTrue("$w x $h at $spot over $targets", targets.none { it.overlap(spot) > 0 })
        }
    }

    @Test fun aWholePageTargetKeepsItsTouchedPartClear() {
        for (touch in Aim.Touch.entries) {
            val part = LivePlacement.touched(Aim(cover, touch), cover, 80)
            val spot = LivePlacement.pill(900, 200, .5f, .5f, cover, listOf(part), 20)
            assertEquals(touch.name, 0L, spot.overlap(part))
        }
        val button = Box(100, 100, 400, 220)
        assertEquals(button, LivePlacement.touched(Aim(button), cover, 80))
        assertFalse(LivePlacement.touched(Aim(Box(500, 500, 500, 500)), cover, 80).empty)
    }

    @Test fun keyboardLeavesThePillAboveIt() {
        val above = cover.copy(bottom = 1500)
        val spot = LivePlacement.pill(900, 200, .5f, 1f, above, emptyList(), 20)
        assertEquals(1500, spot.bottom)
        // Too tall for the space: keep the top, where Stop is.
        assertEquals(90, LivePlacement.pill(900, 3000, .5f, 1f, above, emptyList(), 20).top)
    }

    @Test fun theIconStandsOnOneLineWithTheRoundButtonsOfTheChat() {
        // As the floating button, the call's icon and the chat count their pixels.
        for (density in listOf(1f, 1.5f, 2f, 2.25f, 2.625f, 2.8125f, 3f, 3.5f, 4f)) for (bars in listOf(0, 63, 132)) {
            fun dp(n: Int) = (n * density + .5f).toInt()
            val button = bars + dp(ChatActivity.TOP) + dp(ChatActivity.ROUND) / 2f
            val floating = (66 * density).toInt()
            val orbTop = dev.airhand.Guides.iconTop(bars, floating, density)
            assertEquals("floating at $density", button, orbTop + floating / 2f, 1f)
            val callTop = dev.airhand.Guides.iconTop(bars, dp(66), density)
            assertEquals("in a call at $density", button, callTop + dp(66) / 2f, 1f)
            // The call's icon takes the remembered place: it is inside the icon's room, but not in the room of everything else.
            val screen = Box(dp(8), bars + dp(8), dp(400), dp(800))
            val orb = Box(dp(150), orbTop, dp(150) + floating, orbTop + floating)
            val panel = LivePlacement.iconPanel(screen.copy(top = callTop), orb, dp(400), dp(360), dp(200), dp(147), 0)
            assertEquals(orb.left to orb.top, panel.left + dp(147) to panel.top)
            assertFalse(orb in screen)
            // Without one, as after a turn of the screen, it stands on the same line.
            assertEquals(callTop, LivePlacement.iconPanel(screen.copy(top = callTop), null, dp(400), dp(360), dp(200), dp(147), 0).top)
        }
    }

    // The camera's small picture, in dp: the cover, unfolded, and both on their side. The icon's row, then the picture, then words.
    private class Place(val free: Box, val atBottom: Boolean, tall: Boolean = true) {
        val w = if (tall) 120 else 160
        val h = if (tall) 160 else 120
        private val wide = minOf(400, free.width)
        private val left = free.centerX - wide / 2
        private val row = if (atBottom) Box(left, free.bottom - 66, left + wide, free.bottom) else Box(left, free.top, left + wide, free.top + 66)
        val usual = (free.centerX - w / 2).let { x ->
            if (atBottom) Box(x, row.top - 6 - h, x + w, row.top - 6) else Box(x, row.bottom + 6, x + w, row.bottom + 6 + h) }
        private fun under(edge: Int) = if (atBottom) Box(left, edge - 90, left + wide, edge) else Box(left, edge, left + wide, edge + 90)
        /** The words with the picture in its usual place, and the icon with its words when the picture stands elsewhere. */
        val beyond = under(if (atBottom) usual.top else usual.bottom)
        val words = under(if (atBottom) row.top else row.bottom).let { Box(left, minOf(it.top, row.top), left + wide, maxOf(it.bottom, row.bottom)) }
        fun hidden(target: Box) = LivePlacement.hides(usual, beyond, listOf(target))
        fun pick(target: Box, now: Box? = null) = LivePlacement.picture(usual, now, free, listOf(target), words, 8)
    }
    private val places = listOf(Box(8, 40, 384, 880), Box(8, 40, 860, 800), Box(40, 32, 880, 384), Box(8, 32, 800, 820))
        .flatMap { free -> listOf(false, true).map { Place(free, it, tall = free.height > 400) } }

    @Test fun thePictureStaysUnderTheIconWhileThatHidesNothing() {
        for (p in places) {
            val far = if (p.atBottom) Box(p.free.left, p.free.top, p.free.right, p.free.top + 30) else Box(p.free.left, p.free.bottom - 30, p.free.right, p.free.bottom)
            assertFalse("${p.free} ${p.atBottom}", p.hidden(far))
            assertTrue(p.hidden(p.usual))
            // Words over the button are as bad as the picture over it.
            assertTrue(p.hidden(p.beyond))
        }
    }

    @Test fun thePictureGoesToAFreeEdgeAndCoversNeitherTheTargetNorTheWords() {
        for (p in places) {
            // A button right across the picture's usual place: as wide as the page, small, and at each edge.
            val y = p.usual.centerY
            for (target in listOf(Box(p.free.left + 10, y - 24, p.free.right - 10, y + 24), Box(p.usual.centerX - 30, y - 24, p.usual.centerX + 30, y + 24),
                Box(p.free.left, y - 24, p.usual.left + 20, y + 24), Box(p.usual.right - 20, y - 24, p.free.right, y + 24))) {
                assertTrue(p.hidden(target))
                val spot = p.pick(target)
                assertEquals(p.usual.width to p.usual.height, spot.width to spot.height)
                assertTrue("$spot in ${p.free}", spot in p.free)
                // On its side the cover leaves no free place beside a button as wide as the page. The button wins there.
                assertEquals("$spot over $target", 0L, spot.overlap(target))
                if (p.free.height > 400) assertEquals("$spot over ${p.words}", 0L, spot.overlap(p.words))
                if (spot.overlap(p.words) == 0L) assertTrue("$spot at an edge", spot.left == p.free.left || spot.right == p.free.right)
            }
        }
        // Beside the words, at its usual height, on the side away from the target.
        val open = places[2]
        assertEquals(open.usual.top, open.pick(Box(300, 150, 500, 190)).top)
        assertEquals(open.free.right, open.pick(Box(300, 150, 440, 190)).right)
        assertEquals(open.free.left, open.pick(Box(420, 150, 560, 190)).left)
    }

    @Test fun thePictureStaysWhereItIsWhileThatIsFree() {
        for (p in places) {
            val first = p.pick(Box(p.usual.centerX - 30, p.usual.top + 10, p.usual.centerX + 30, p.usual.top + 50))
            if (first.overlap(p.words) > 0) continue
            // The next button is elsewhere, also where the picture first was: it does not hop.
            for (next in listOf(p.usual, Box(p.usual.centerX - 20, p.free.bottom - 40, p.usual.centerX + 20, p.free.bottom)))
                if (next.overlap(first) == 0L) assertEquals(first, p.pick(next, first))
            // The next button is under it: it moves, and stays put again.
            val moved = p.pick(first, first)
            assertEquals(0L, moved.overlap(first))
            assertEquals(moved, p.pick(first, moved))
        }
    }

    @Test fun thePictureNeverCoversAButtonThatLeavesRoomForIt() {
        val random = Random(11)
        for (p in places) repeat(2_000) {
            val w = 30 + random.nextInt(300); val h = 30 + random.nextInt(40)
            val x = p.free.left + random.nextInt(maxOf(1, p.free.width - w)); val y = p.free.top + random.nextInt(p.free.height - h)
            val target = Box(x, y, minOf(x + w, p.free.right), y + h)
            val spot = p.pick(target)
            assertTrue(spot in p.free)
            assertEquals("$spot over $target in ${p.free}", 0L, spot.overlap(target))
        }
    }

    // The place the owner drags the small picture to, in dp. The icon's row is as wide as its buttons.
    private fun row(p: Place) = Box(p.free.centerX - 82, p.free.top, p.free.centerX + 82, p.free.top + 66)

    @Test fun aDraggedPictureFollowsTheFingerWholeOnTheScreenAndOffTheIcon() {
        val random = Random(5)
        for (p in places) repeat(3_000) {
            val x = random.nextInt(1_400) - 300; val y = random.nextInt(1_400) - 300
            val asked = Box(x, y, x + p.w, y + p.h)
            val spot = LivePlacement.dragged(asked, p.free, row(p), 8)
            assertTrue("$spot in ${p.free}", spot in p.free)
            assertEquals("$spot on the icon", 0L, spot.overlap(row(p).grow(8)))
            // No snapping: a free place is taken as it is.
            if (asked in p.free && asked.overlap(row(p).grow(8)) == 0L) assertEquals(asked, spot)
        }
    }

    @Test fun thePlaceIsKeptToThePixelAndComesBackIntoViewOnAnotherShape() {
        val random = Random(6)
        for (p in places) repeat(1_000) {
            val x = p.free.left + random.nextInt(p.free.width - p.w + 1); val y = p.free.top + random.nextInt(p.free.height - p.h + 1)
            val spot = LivePlacement.dragged(Box(x, y, x + p.w, y + p.h), p.free, row(p), 8)
            val kept = LivePlacement.share(spot, p.free)
            assertEquals(spot, LivePlacement.own(kept, p.w, p.h, p.free, p.free, row(p), 8))
            for (other in places) {
                val there = LivePlacement.own(kept, other.w, other.h, other.free, other.free, row(other), 8)
                assertTrue(there in other.free)
                assertEquals(0L, there.overlap(row(other)))
            }
            // A keyboard lifts it only as far as needed.
            if (p.free.height > 400) {
                val above = p.free.copy(bottom = p.free.bottom - 250)
                val lifted = LivePlacement.own(kept, p.w, p.h, p.free, above, row(p), 8)
                assertTrue(lifted in above)
                if (spot in above) assertEquals(spot, lifted)
            }
        }
    }

    @Test fun itStepsAsideForAPressAndGoesBackAfterIt() {
        val random = Random(9)
        for (p in places.filter { it.free.height > 400 && !it.atBottom }) repeat(1_000) {
            val x = p.free.left + random.nextInt(p.free.width - p.w + 1); val y = p.free.top + random.nextInt(p.free.height - p.h + 1)
            val home = LivePlacement.dragged(Box(x, y, x + p.w, y + p.h), p.free, row(p), 8)
            fun aside(now: Box?, targets: List<Box>, words: Box? = null) = LivePlacement.aside(home, now, p.free, targets, words, p.words, 8)
            // Nothing to press: at the owner's place, also under growing words.
            assertNull(aside(null, emptyList()))
            val button = Box(home.centerX - 40, home.centerY - 20, home.centerX + 40, home.centerY + 20)
            val there = checkNotNull(aside(null, listOf(button)))
            assertTrue(there in p.free)
            assertEquals(0L, there.overlap(button))
            assertEquals(0L, there.overlap(p.words))
            // The next press elsewhere: no hop back and forth. After the last one it goes back.
            val far = Box(p.free.left, p.free.bottom - 4, p.free.left + 4, p.free.bottom)
            if (there.overlap(far) == 0L) assertEquals(there, aside(there, listOf(far)))
            assertNull(aside(there, emptyList()))
            // A warning's words count too, and only then.
            val warned = aside(null, emptyList(), p.words)
            if (home.overlap(p.words) == 0L) assertNull(warned) else assertEquals(0L, checkNotNull(warned).overlap(p.words))
        }
    }
}

class LiveLookTest {
    private fun light(color: Int): Double {
        fun part(shift: Int): Double {
            val c = (color shr shift and 0xFF) / 255.0
            return if (c <= .04045) c / 12.92 else Math.pow((c + .055) / 1.055, 2.4)
        }
        return .2126 * part(16) + .7152 * part(8) + .0722 * part(0)
    }
    private fun contrast(a: Int, b: Int): Double {
        val (high, low) = listOf(light(a), light(b)).sortedDescending()
        return (high + .05) / (low + .05)
    }

    @Test fun textAndControlsAreReadable() {
        with(LiveLook) {
            for (text in listOf(WHITE, SOFT, PEACH)) assertTrue(contrast(text, PINE) >= 7)
            for (button in listOf(PEACH, MINT, PAPER)) assertTrue(contrast(INK, button) >= 7)
            assertTrue(contrast(QUIET, PAPER) >= 4.5)
            for (shape in listOf(EDGE, ACCENT, PEACH)) assertTrue(contrast(shape, PINE) >= 3)
        }
    }

    @Test fun pillAndLinesShowOverAnyApp() {
        with(LiveLook) {
            for (gray in 0..255 step 5) {
                val app = 0xFF000000.toInt() or (gray shl 16) or (gray shl 8) or gray
                assertTrue("pill on $gray", maxOf(contrast(PINE, app), contrast(EDGE, app)) >= 3)
                assertTrue("line on $gray", maxOf(contrast(PINE, app), contrast(WHITE, app), contrast(ACCENT, app)) >= 3)
            }
            assertEquals(0x7F, alpha(WHITE, .5f) ushr 24)
        }
    }

    @Test fun thePillStaysAboveAKeyboardThatLeavesEnoughRoom() {
        val area = Box(8, 8, 442, 792)
        // A floating keyboard with 96 dp or less above it is ignored.
        assertEquals(area, LivePlacement.aboveKeys(area, Box(60, 95, 430, 600), 8, 96))
        assertEquals(Box(8, 8, 442, 492), LivePlacement.aboveKeys(area, Box(0, 500, 450, 800), 8, 96))
        assertEquals(area, LivePlacement.aboveKeys(area, null, 8, 96))
    }
}
