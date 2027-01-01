package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The chat page: what stands beside the words, the moving parts and the tones over the chat. */
class ChatPageTest {
    private var clock = 0L
    private fun item(key: String, kind: ChatItem.Kind, to: String = "", text: String = key) = ChatItem(key, ++clock, kind, text, to = to)
    private fun typed(key: String) = item(key, ChatItem.Kind.TYPED)
    private fun answer(key: String, to: String) = item(key, ChatItem.Kind.ANSWER, to)

    @Test fun anAnswerNamesItsQuestionOnlyWhenAnotherOneStandsBetween() {
        val marks = ChatMarks.of(listOf(typed("clean"), typed("heavy"), answer("cloth", "clean"), answer("pounds", "heavy")))
        assertEquals("clean", marks["cloth"]?.asked)
        // Between "heavy" and its answer stands an answer, not a question.
        assertNull(marks["pounds"])
        assertNull(marks["clean"])
        assertEquals(emptyMap<String, ChatMarks.Mark>(), ChatMarks.of(listOf(typed("a"), answer("b", "a"), typed("c"), answer("d", "c"))))
    }

    @Test fun anAnswerToAChangedQuestionNamesNothingUnlessAnotherOneStandsBetween() {
        val changed = ChatItem("both", 9, ChatItem.Kind.ANSWER, "both", to = "blue", also = listOf("lamps"))
        assertEquals(emptyMap<String, ChatMarks.Mark>(), ChatMarks.of(listOf(typed("lamps"), typed("blue"), changed)))
        assertEquals("blue", ChatMarks.of(listOf(typed("lamps"), typed("blue"), typed("heavy"), changed))["both"]?.asked)
        // The older part of the question can stand after what it is measured from.
        assertEquals(emptyMap<String, ChatMarks.Mark>(), ChatMarks.of(listOf(typed("blue"), typed("lamps"), changed)))
    }

    @Test fun aFailureNamesItsQuestionTooAndATextFromACallNever() {
        val marks = ChatMarks.of(listOf(typed("one"), typed("two"), item("lost", ChatItem.Kind.FAILED, "one"), item("names", ChatItem.Kind.FROM_CALL),
            answer("early", "not loaded")))
        assertEquals(setOf("lost"), marks.keys)
    }

    @Test fun aMessageTakenBackIsMarkedAndTheMarkItselfIsNoQuestion() {
        val marks = ChatMarks.of(listOf(typed("bulb"), item("gone", ChatItem.Kind.CANCELLED, "bulb"), typed("tall"), answer("inches", "tall")))
        assertEquals(mapOf("bulb" to ChatMarks.Mark(cancelled = true)), marks)
    }

    @Test fun wordsNeverReachALog() {
        assertFalse("private" in ChatMarks.Mark(asked = "private words").toString())
        assertFalse("private" in DictatedText("private words").toString())
    }

    @Test fun theDotsRiseOneAfterTheOtherAndRest() {
        assertEquals(1f, ChatDots.lift(360, 0), .001f)
        assertEquals(1f, ChatDots.lift(560, 1), .001f)
        assertEquals(1f, ChatDots.lift(760, 2), .001f)
        for (rest in listOf(720L, 900L, 1_199L)) assertEquals(0f, ChatDots.lift(rest, 0), .001f)
        for (now in 0L..2_400L step 10) for (n in 0..2) assertTrue(ChatDots.lift(now, n) in 0f..1f)
    }

    @Test fun theWaveStaysInTheBar() {
        val seen = (0L..3_200L step 10).map { ChatWave.high(it, 0) }
        assertEquals(9f, seen.min(), .01f)
        assertEquals(26f, seen.max(), .01f)
        assertTrue("the bars do not move as one", (0..3).map { ChatWave.high(0, it) }.toSet().size == 4)
    }

    private fun light(color: Int) = listOf(16 to .2126, 8 to .7152, 0 to .0722).sumOf { (shift, share) ->
        val c = (color shr shift and 0xFF) / 255.0
        share * if (c <= .04045) c / 12.92 else Math.pow((c + .055) / 1.055, 2.4)
    }
    private fun contrast(a: Int, b: Int) = listOf(light(a), light(b)).sorted().let { (low, high) -> (high + .05) / (low + .05) }

    @Test fun whatStandsOverTheChatIsSolidAndReadable() {
        val quiet = mapOf(true to 0xFFA6C2BB.toInt(), false to 0xFF41605B.toInt())
        val link = mapOf(true to 0xFF7CD8BD.toInt(), false to ScreenTone.SEA)
        for (night in listOf(false, true)) {
            val solid = ScreenTone.solid(night)
            assertEquals("words move below it", 0xFF, solid ushr 24)
            assertTrue(contrast(solid, quiet.getValue(night)) >= 4.5)
            assertTrue(contrast(solid, link.getValue(night)) >= 4.5)
            assertTrue("its edge", contrast(solid, ScreenTone.line(night)) >= 3.0)
        }
    }

    /** By the usual standard: 7 for white on the green, 4.5 for the words of a cancelled message. */
    @Test fun whiteOnTheGreenIsReadableAndACancelledMessageToo() {
        val white = 0xFFFFFFFF.toInt()
        assertTrue("${contrast(white, ScreenTone.SEA)}", contrast(white, ScreenTone.SEA) >= 7)
        for (night in listOf(false, true)) {
            // The bubble and its words fade together, over the page.
            fun faded(tone: Int) = listOf(16, 8, 0).fold(0xFF shl 24) { all, shift ->
                val page = ScreenTone.paper(night) shr shift and 0xFF
                all or (((tone shr shift and 0xFF) * ScreenTone.CANCELLED + page * (1 - ScreenTone.CANCELLED) + .5f).toInt() shl shift)
            }
            val seen = contrast(faded(white), faded(ScreenTone.SEA))
            assertTrue("night=$night $seen", seen >= 4.5 && seen < contrast(white, ScreenTone.SEA))
        }
        assertTrue("inside.alpha = ScreenTone.CANCELLED" in AppSource.text("ChatActivity"))
    }
}
