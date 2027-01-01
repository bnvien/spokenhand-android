package dev.airhand.phone

import dev.airhand.phone.CaptionWindow.Change
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionWindowTest {
    private fun window(width: Int, scale: Float = 1f) =
        CaptionWindow(width, CaptionWindow.linesAt(scale)) { it.length.toFloat() }

    @Test fun wordsAppendAtTheMeasuredWidthAndOnlyTheThirdLineRolls() {
        val caption = window(8)
        assertEquals(Change.RESET, caption.update("one"))
        assertEquals(Change.APPEND, caption.update("one two"))
        assertEquals(listOf("one two"), caption.lines)
        assertEquals(Change.APPEND, caption.update("one two three"))
        caption.update("one two three go")
        assertEquals(listOf("one two", "three go"), caption.lines)
        assertEquals(Change.ROLL, caption.update("one two three go four"))
        assertEquals(listOf("three go", "four"), caption.lines)
        assertEquals(Change.APPEND, caption.update("one two three go four"))
        assertEquals(Change.APPEND, caption.update("one two three go four six"))
        assertEquals(listOf("three go", "four six"), caption.lines)
    }

    @Test fun theWholeTranscriptIsNeverRebalancedOrCutAtACharacterLimit() {
        val measured = mutableListOf<String>()
        val caption = CaptionWindow(9, 2) { measured.add(it); it.length.toFloat() }
        val prefix = "sun moon ".repeat(50)
        caption.update(prefix + "red green")
        measured.clear()
        caption.update(prefix + "red green blue")
        assertEquals(listOf("red green", "blue"), caption.lines)
        assertTrue(measured.none { "sun" in it || "moon" in it })
        caption.update(prefix + "red green blue sky tonight")
        assertEquals(listOf("blue sky", "tonight"), caption.lines)
    }

    @Test fun newReplyCorrectionAndExplicitDismissalDiscardTheOldLines() {
        val caption = window(7)
        caption.update("a long answer in progress")
        assertEquals(Change.RESET, caption.update("Another reply"))
        assertEquals(listOf("Another", "reply"), caption.lines)
        assertEquals(Change.RESET, caption.update("Another"))
        assertEquals(listOf("Another"), caption.lines)
        assertEquals(Change.RESET, caption.update(""))
        assertTrue(caption.lines.isEmpty())
        assertEquals(Change.RESET, caption.update("Another day"))
        assertEquals(listOf("Another", "day"), caption.lines)
    }

    private data class Row(val text: String, val y: Int, val clipTop: Int? = null)

    private fun CaptionWindow.drawAt(progress: Float) = buildList {
        frame(progress, top = 12, step = 100) { text, y, clipTop -> add(Row(text, y, clipTop)) }
    }

    @Test fun everyWordIsDrawnFromFrameZeroAndOnlyTheDepartingLineIsClipped() {
        val caption = window(6)
        caption.update("first second")
        val height = caption.measuredLines * 100
        assertEquals(Change.ROLL, caption.update("first second last"))
        // The renderer gets text, position and clip only. There is no per-frame opacity.
        for (i in 0 until 100) {
            val frame = caption.drawAt(i / 100f)
            assertEquals(listOf(Row("first", 12 - i, 12), Row("second", 112 - i), Row("last", 212 - i)), frame)
            assertTrue(frame.last().y + 100 <= 12 + height)
        }
        assertEquals(listOf(Row("second", 12), Row("last", 112)), caption.drawAt(1f))
        assertEquals(height, caption.measuredLines * 100)
    }

    @Test fun theNextRollStartsFromThePreviousEndEvenIfItWasStillMoving() {
        val caption = window(6)
        caption.update("first second")
        caption.update("first second one")
        assertEquals(Change.APPEND, caption.update("first second one go"))
        assertEquals(listOf(Row("first", -38, 12), Row("second", 62), Row("one go", 162)), caption.drawAt(.5f))
        assertEquals(Change.ROLL, caption.update("first second one go next"))
        assertEquals(listOf(Row("second", 12, 12), Row("one go", 112), Row("next", 212)), caption.drawAt(0f))
        assertEquals(listOf(Row("one go", 12), Row("next", 112)), caption.drawAt(1f))
    }

    @Test fun severalWrapsInOneUpdateRollOnlyTheLastLine() {
        val caption = window(5)
        caption.update("one two")
        assertEquals(Change.ROLL, caption.update("one two three four five"))
        assertEquals(listOf(Row("three", 12, 12), Row("four", 112), Row("five", 212)), caption.drawAt(0f))
    }

    @Test fun onlyAFullWindowNeedsRoomForAnIncomingLine() {
        val caption = window(5, scale = 1.3f)
        caption.update("one")
        assertEquals(1, caption.measuredLines)
        caption.update("one two")
        assertEquals(2, caption.measuredLines)
        caption.update("one two three")
        assertEquals(4, caption.measuredLines)
        caption.update("one two three four")
        assertEquals(4, caption.measuredLines)
        assertEquals(Row("four", 312), caption.drawAt(0f).last())
        assertEquals(listOf(Row("two", 12), Row("three", 112), Row("four", 212)), caption.drawAt(1f))
    }

    @Test fun motionOffShowsTheSameNewWindowImmediately() {
        val caption = window(6)
        caption.update("first second")
        assertEquals(Change.RESET, caption.update("first second last", animate = false))
        assertEquals(listOf("second", "last"), caption.lines)
        assertEquals(listOf(Row("second", 12), Row("last", 112)), caption.drawAt(1f))
    }

    @Test fun largeTextAllowsOneExtraLineAndWidthChangesStartWithAFreshLayout() {
        val reply = "one two six ten"
        for (scale in listOf(.85f, 1f, 1.29f, 1.3f, 2f)) {
            val caption = window(5, scale)
            caption.update(reply)
            assertEquals(if (scale < 1.3f) listOf("six", "ten") else listOf("two", "six", "ten"), caption.lines)
        }
        val wider = window(8)
        assertEquals(Change.RESET, wider.update(reply))
        assertEquals(listOf("one two", "six ten"), wider.lines)
    }

    @Test fun aPartialWordNeverMovesAndAnOversizedWordBreaksBetweenCharacters() {
        val caption = window(5)
        caption.update("go ho")
        caption.update("go home")
        assertEquals(listOf("go ho", "me"), caption.lines)
        caption.update("go home\n1234\uD83D\uDE00a")
        assertEquals(listOf("1234", "\uD83D\uDE00a"), caption.lines)
    }

    @Test fun glyphWidthsAndExplicitLineBreaksMatter() {
        val caption = CaptionWindow(6, 2) { word -> word.sumOf { if (it == 'W') 3.0 else 1.0 }.toFloat() }
        caption.update("WW iii")
        assertEquals(listOf("WW", "iii"), caption.lines)
        caption.update("WW iii\ni")
        assertEquals(listOf("iii", "i"), caption.lines)
    }
}
