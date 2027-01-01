package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The swipe, the menus and the buttons of the chat page, without a device. */
class ChatTouchTest {
    @Test fun aDraftThatWaitsForTheEndOfACallLosesWhatIsSentMeanwhile() {
        val quote = ChatItem.Quote("You", "A lamp")
        val draft = ChatActivity.Draft().also { it.words = "Hello there and the bulb?"; it.quote = quote; it.cut = true }
        draft.sent("Hello there", quote, "No room")
        assertEquals("not stored: all of it stays, and why is still to be said", listOf("Hello there and the bulb?", quote, listOf("No room"), false), listOf(draft.words, draft.quote, draft.refused, draft.said))
        draft.sent("Hello there", quote, null)
        assertEquals(listOf("and the bulb?", null, false), listOf(draft.words, draft.quote, draft.cut))
    }

    @Test fun aBubbleFollowsTheFingerAndGetsHeavierPastTheEdge() {
        assertEquals(0f, ChatTouch.way(-20f))
        assertEquals(30f, ChatTouch.way(30f))
        assertEquals(ChatTouch.EDGE, ChatTouch.way(ChatTouch.EDGE))
        assertEquals(ChatTouch.EDGE + 25, ChatTouch.way(ChatTouch.EDGE + 100))
        assertEquals(0f, ChatTouch.grown(-5f))
        assertEquals(.5f, ChatTouch.grown(ChatTouch.EDGE / 2))
        assertEquals(1f, ChatTouch.grown(400f))
    }

    @Test fun whatWasTypedWhileAMessageWasStoredStays() {
        assertEquals("", ChatTouch.left("Which lamp? ", "Which lamp?"))
        assertEquals("And the bulb?", ChatTouch.left(" Which lamp?\nAnd the bulb?", "Which lamp?"))
        assertEquals("only a photo went", "And the bulb?", ChatTouch.left("And the bulb?", ""))
        assertEquals("", ChatTouch.left("", "Which lamp?"))
        assertEquals("written anew", "How tall?", ChatTouch.left("How tall?", "Which lamp?"))
    }

    @Test fun lettingGoRepliesFromTheEdgeOnAndGoingBackUndoesIt() {
        assertFalse(ChatTouch.ready(false, ChatTouch.EDGE - 1))
        assertTrue(ChatTouch.ready(false, ChatTouch.EDGE))
        assertTrue("a finger that trembles", ChatTouch.ready(true, ChatTouch.EDGE - 2))
        assertFalse(ChatTouch.ready(true, ChatTouch.EDGE - 10))
    }

    private val chat = 100..900
    private val page = 20..1000
    private fun top(above: Int, below: Int, height: Int = 80) = ChatTouch.top(above, below, height, 8, chat, page)

    @Test fun aMenuStandsAboveElseBelowAndNeverLeavesThePage() {
        assertEquals("above", 412, top(500, 560))
        assertEquals("the first bubble: below", 168, top(110, 160))
        assertEquals("the last bubble: above", 762, top(850, 895))
        assertEquals("no room in the chat: over the title", 22, top(110, 890))
        for (above in -500..1500 step 50) for (size in listOf(40, 300, 2000)) for (height in listOf(80, 400, 980)) {
            val at = top(above, above + size, height)
            assertTrue("$above $size $height", at >= page.first && at + height <= page.last)
        }
        // A bubble that fills more than the page is covered.
        assertTrue(top(-300, 1400) in page)
    }

    @Test fun aMenuLinesUpWithItsSideOfThePage() {
        assertEquals(40, ChatTouch.left(40, 300, 200, false, 8..392))
        assertEquals(180, ChatTouch.left(100, 380, 200, true, 8..392))
        assertEquals("a short bubble on the left", 8, ChatTouch.left(0, 60, 200, true, 8..392))
        assertEquals("a wide menu", 8, ChatTouch.left(300, 380, 384, false, 8..392))
    }

    @Test fun largeLettersWrapIntoEvenRowsAndNoWordIsCut() {
        val words = listOf(70, 65, 75, 130, 80)
        assertEquals(words, ChatTouch.columns(words, 420))
        // Three and two, each column as wide as its widest word.
        assertEquals(listOf(130, 80, 75), ChatTouch.columns(words, 419))
        assertEquals(listOf(80, 130), ChatTouch.columns(words, 284))
        assertEquals(listOf(130), ChatTouch.columns(words, 200))
    }

    @Test fun onlyWordsOrAPhotoCanBeSent() {
        assertFalse(ChatTouch.sendable("", photo = false, storing = false))
        assertFalse(ChatTouch.sendable(" \n\t ", photo = false, storing = false))
        assertTrue(ChatTouch.sendable(" a", photo = false, storing = false))
        assertTrue(ChatTouch.sendable("", photo = true, storing = false))
        assertFalse(ChatTouch.sendable("a", photo = true, storing = true))
    }

    @Test fun aPressedButtonStaysUnderAFingerAtItsEnd() {
        assertEquals(.93f, Press.size(48, 48, 8f))
        for (width in listOf(48, 120, 300, 900)) {
            val size = Press.size(width, 52, 8f)
            // Where a touch on the very end lands once the button is smaller. Android allows 8 dp.
            assertTrue("$width", width / 2f / size - width / 2f < 5)
        }
        assertEquals(1f, Press.size(0, 0, 8f))
    }

    private fun light(color: Int) = listOf(16 to .2126, 8 to .7152, 0 to .0722).sumOf { (shift, share) ->
        val c = (color shr shift and 0xFF) / 255.0
        share * if (c <= .04045) c / 12.92 else Math.pow((c + .055) / 1.055, 2.4)
    }
    private fun contrast(a: Int, b: Int) = listOf(light(a), light(b)).sorted().let { (low, high) -> (high + .05) / (low + .05) }

    @Test fun aPressCanBeSeen() {
        val sea = ScreenTone.SEA
        val red = 0xFF97312E.toInt()
        for (night in listOf(false, true)) {
            val plain = ScreenTone.raised(night)
            val down = ScreenTone.pressed(plain, night, false)
            assertTrue(contrast(plain, down) > 1.3)
            assertEquals("lighter on the dark page, darker on the light one", night, light(down) > light(plain))
            for (fill in listOf(sea, red)) {
                val pressed = ScreenTone.pressed(fill, night, true)
                assertTrue(light(pressed) < light(fill) && contrast(fill, pressed) > 1.3)
            }
        }
        // A button without a surface shows only the tone over the page.
        assertEquals(38, ScreenTone.pressed(0, false, false) ushr 24)
    }
}
