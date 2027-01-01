package dev.airhand.phone

import dev.airhand.phone.LiveEvent.*
import dev.airhand.phone.LiveView.Caption
import dev.airhand.phone.LiveView.Mode
import org.junit.Assert.*
import org.junit.Test

class LiveViewTest {
    @Test fun scrollIndicatorUsesActualDispatchClockWithNoApproachOrPressDelay() {
        val swipe = ScrollMotion(200, 900, 200, 100, duration = 400, started = 10_000)
        assertEquals(200f to 900f, swipe.position(10_000))
        assertEquals(200f to 860f, swipe.position(10_020))
        assertEquals(200f to 500f, swipe.position(10_200))
        assertEquals(200f to 100f, swipe.position(10_400))
        assertEquals(200f to 100f, swipe.position(11_000))
        val list = listOf(100, 100, 300, 900)
        assertEquals(200f to 450f, ScrollMotion.action(list, Direction.DOWN, 50, 100)!!.position(100))
        assertEquals(200f to 550f, ScrollMotion.action(list, Direction.UP, 50, 100)!!.position(100))
        assertNull(ScrollMotion.action(list, Direction.LEFT, 50, 100))
    }

    private fun LiveView.then(now: Long, vararg events: LiveEvent) = events.fold(this) { view, event -> view.on(event, now) }

    @Test fun aRequestStaysVisibleUntilItsAnswer() {
        val heard = LiveView().then(0, Heard("Open", final = false), Heard("Open the clock"), Thinking)
        assertEquals("Open the clock", heard.tick(600_000).caption)
        val working = heard.then(1_000, Working(" Opening Clock "))
        assertEquals(Mode.WORKING to "Opening Clock", working.mode to working.note)
        assertEquals("Open the clock", working.tick(600_000).caption)
        val answered = working.then(2_000, Said("The clock is open."), Listening)
        assertEquals(Caption.SAID, answered.kind)
        assertEquals("Open the clock", answered.asked)
        assertEquals(Caption.SAID, answered.tick(5_900).kind)
        assertEquals(Caption.NONE, answered.tick(10_000).kind)
    }

    @Test fun wordsThatLeadNowhereFade() {
        val view = LiveView().then(0, Heard("Hmm"))
        assertEquals("Hmm", view.tick(3_999).caption)
        assertEquals("", view.tick(4_000).caption)
        val back = LiveView().then(0, Heard("Stop that"), Thinking).then(100, Listening)
        assertEquals("", back.tick(5_000).caption)
    }

    @Test fun aResultIsReadableBeforeAnythingReplacesIt() {
        val done = LiveView().then(0, Result("Alarm set for 7:00."))
        val busy = done.then(50, Said("Anything else?"), Heard("uh", final = false), Listening)
        assertEquals("Alarm set for 7:00.", busy.caption)
        val later = busy.tick(4_000)
        assertEquals("Anything else?", later.caption)
        assertEquals(Caption.SAID, later.kind)
        assertEquals("Anything else?", later.tick(7_900).caption)
        // A finished new request is the person's choice to move on.
        assertEquals(Caption.HEARD, done.then(50, Heard("Make it seven thirty")).kind)
        assertEquals(Caption.PROBLEM, done.then(50, Result("I couldn’t save it.", verified = false)).kind)
    }

    @Test fun longAnswersGetACardThatTheReaderCanKeepOrDismiss() {
        val long = "word ".repeat(60)
        val view = LiveView().then(0, Said(long))
        assertTrue(view.card)
        assertTrue(view.until >= 20_000)
        val pinned = view.pin()
        assertTrue(pinned.tick(3_600_000).card)
        assertEquals(Caption.NONE, pinned.dismiss().kind)
        assertEquals("Next", pinned.then(9, Said("Next")).caption)
        assertFalse(LiveView().then(0, Said("Android 17.")).card)
        assertFalse(LiveView().then(0, Heard(long)).card)
    }

    @Test fun onlyWorkKeepsTheScreenOn() {
        val idle = LiveView()
        assertFalse(idle.keepsScreenOn)
        assertFalse(idle.then(0, Heard("Open Maps")).keepsScreenOn)
        assertTrue(idle.then(0, Thinking).keepsScreenOn)
        val working = idle.then(0, Working("Opening Maps"))
        assertTrue(working.keepsScreenOn)
        assertFalse(working.then(1, Paused()).keepsScreenOn)
        assertFalse(working.then(1, Said("Which one?"), Listening).keepsScreenOn)
        assertFalse(working.then(1, Result("Maps is open."), Listening).keepsScreenOn)
    }

    @Test fun theNextRequestLearnsOfTheCardItsWordsClosed() {
        val photo = AnswerCard("Level C, spot 214.", emptyList(), photo = MemoryPhoto(byteArrayOf(1), 0))
        val written = AnswerCard("A long report", emptyList())
        for ((card, kind) in listOf(photo to "a saved photo", written to "a written answer")) {
            val shown = LiveView().then(0, Result("Answer", detail = card), Listening)
            assertNull(shown.closed)
            for (first in listOf(Heard("Close", final = false), Thinking)) {
                val closed = shown.then(5_000, first)
                assertNull(closed.detail)
                val told = closed.then(6_000, Heard("Close the window"), Thinking).closed!!.told(6_000)!!
                assertTrue(told, kind in told && "closed" in told)
                assertFalse(told, "214" in told || "report" in told)
                assertNull("too long ago", closed.closed!!.told(5_001 + ClosedCard.KEPT_MS))
                // Another request ran in between, or another card came.
                assertNull(closed.then(6_000, Thinking, Listening).closed)
                assertNull(closed.then(6_000, Result("Next", detail = written)).closed)
            }
            // The owner's own button: nothing is said about it.
            assertNull(shown.dismissCard().then(5_000, Heard("Close the window"), Thinking).closed)
        }
        assertNull(LiveView().then(0, Said("Hello"), Heard("Close the window"), Thinking).closed)
    }

    @Test fun pauseAndMuteKeepTheWords() {
        val view = LiveView().then(0, Heard("Open Maps"), Working("Opening Maps"), Paused(), Muted(true))
        assertEquals(Mode.PAUSED, view.mode)
        // An answer with marks is over but stays, and does not keep the screen on.
        val shown = LiveView().on(LiveEvent.Working("Checking"), 0).on(LiveEvent.Result("Tap this switch."), 10).on(LiveEvent.Showing, 20)
        assertEquals(Mode.SHOWING to "Tap this switch.", shown.mode to shown.tick(600_000).caption)
        assertFalse(shown.keepsScreenOn)
        assertTrue(view.muted)
        assertEquals("Open Maps", view.then(60_000, Working("Opening Maps")).caption)
        for (event in listOf(Heard(" "), Said(""), Result(" "))) assertEquals(view, view.on(event, 1))
    }

    @Test fun aQuestionOrResultUpToTheCardsLengthIsNeverCutAtLargeText() {
        // Live words stay short, with more lines at large text.
        assertEquals(3, LiveView.captionLines(LiveView.Caption.HEARD, 1.0f))
        assertEquals(6, LiveView.captionLines(LiveView.Caption.HEARD, 1.3f))
        assertEquals(6, LiveView.captionLines(LiveView.Caption.HEARD, 2.0f))
        // The full-name question is 82 characters: under the card's length, so it stays in the pill. At font scale 2.0
        // on the cover display about 10 characters fit a line, so it needs up to 9 lines and gets them.
        val question = "Type the recipient’s full name or number as shown in the conversation to confirm."
        val asked = LiveView().on(LiveEvent.Said(question), 0)
        assertFalse(asked.card)
        for (scale in listOf(1.0f, 1.3f, 2.0f))
            for (kind in LiveView.Caption.entries.filter { it != LiveView.Caption.HEARD })
                assertTrue(LiveView.captionLines(kind, scale) * 10 >= 90)
    }

    // With silent replies an answer that came on a locked phone was gone before anyone could see it.
    @Test fun theReadingTimeOfAnAnswerDoesNotRunWhileThePhoneIsLocked() {
        var uptime = 1_000L
        val clock = ReadingClock { uptime }
        clock.hidden()
        uptime += 5_000
        val view = LiveView().on(Result("Paris.", localReply = true), clock.now())
        uptime += 600_000
        clock.hidden()
        assertEquals("Paris.", view.tick(clock.now()).caption)
        clock.seen()
        clock.seen()
        assertEquals("Paris.", view.tick(clock.now()).caption)
        uptime += LiveView.readingTime("Paris.") - 1
        assertEquals("Paris.", view.tick(clock.now()).caption)
        uptime += 1
        assertEquals("", view.tick(clock.now()).caption)
    }
}
