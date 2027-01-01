package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The list on Setup › Shortcuts and the moves that the decision model can choose are one and the same. */
class OwnWordsTest {
    @Test fun everyMoveItCanChooseStandsOnThePageOnceAndNoOther() {
        val told = OwnWords.ROWS.flatMap { it.moves.keys }
        assertEquals(told.size, told.toSet().size)
        assertEquals((QuickChoice.moveNames - "none" + QuickChoice.OPEN).toSet(), told.toSet())
    }

    /** The owner's own words. */
    @Test fun theRowsReadAsAgreed() {
        assertEquals("""
            Open an app: By its name
            Get around: Home, back, recent apps, notifications
            Scroll: Up, down, left, right
            What's open: Next, previous, close, repeat the last move
            Music and video: Play, pause, next song, previous song
            Volume: Up, down, maximum, mute
            Brightness: Up, down
            Flashlight: On, off
            Zoom: In, out
            Phone: Take a screenshot, lock the phone
            Pages of Android's settings: About phone, Accessibility, Airplane mode, Alarms, Apps, Battery, Date and time, Display, Language, Location, Network, NFC, Sound, Storage, Timers, Wi-Fi
        """.trimIndent(), OwnWords.ROWS.joinToString("\n") { "${it.title}: ${it.words}" })
        assertEquals("In your own words", OwnWords.TITLE)
        assertEquals("Say these any way you like. The decision model recognizes them, and your phone does them right away. If it isn't sure, the planner takes over.", OwnWords.ABOUT)
    }
}
