package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class PlaybackTest {
    private val play = ScreenItem(1, "button", "Play", tappable = true, id = "play_pause_button",
        area = listOf(380, 300, 600, 500))
    private val pause = play.copy(text = "Pause")
    private val screen = ScreenView("video", "Video", listOf(play), window = "video#1")
    private val playing = screen.copy(items = listOf(pause))

    @Test fun onlyAPlayerChangingItsOwnButtonConfirmsPlayback() {
        for ((page, after, words) in listOf(Triple(screen, playing, "Okay, could you play the video"),
            Triple(playing, screen, "Pause the video"))) {
            val wanted = Reflexes.settledMediaPause(words)!!
            val step = Playback.step(words, page, wanted)!!
            assertEquals(Act.Tap(1, playbackPause = wanted), step.act)
            assertTrue(Playback.stillOffered(page, page, page.items.single(), wanted))
            assertTrue(Playback.outcome(page, Done.Changed(after), wanted).startsWith(VoiceOutcome.DONE))
            for (failure in listOf(Done.Refused("busy"), Done.Unchanged(page),
                Done.Changed(after.copy(window = "another")), Done.Changed(page.copy(items = emptyList()))))
                assertFalse(Playback.outcome(page, failure, wanted).startsWith(VoiceOutcome.DONE))
        }
    }

    @Test fun noGlobalKeyOrGuessWhenControlsDisappearOrMove() {
        for (page in listOf(screen.copy(items = emptyList()), screen.copy(secret = true), screen.copy(dialog = true), screen.copy(partial = true),
            screen.copy(foreign = true), screen.copy(items = listOf(play, pause.copy(ref = 2))), playing,
            screen.copy(items = listOf(play.copy(id = "game"))), screen.copy(items = listOf(play.copy(overlay = true))),
            screen.copy(items = listOf(play.copy(text = "Play ad"))), screen.copy(items = listOf(play.copy(enabled = false)))))
            assertNull(Playback.step("Play the video", page, false))
        assertFalse(Playback.stillOffered(screen, screen.copy(window = "other"), play, false))
        assertFalse(Playback.stillOffered(screen, playing, pause, false))
    }

    private val hidden = screen.copy(items = emptyList())

    private class Player(override val app: String = "video", override val token: Any = Any(),
                         var paused: Boolean = false, val supported: Boolean = true,
                         val local: Boolean = true, val responds: Boolean = true) : ForegroundPlayer.Session {
        val sent = mutableListOf<Boolean>()
        override fun state() = if (local) ForegroundPlayer.State(paused, supported) else null
        override fun send(pause: Boolean) {
            sent += pause
            if (responds) paused = pause
        }
    }

    private fun run(player: Player, pause: Boolean = true, fresh: ScreenView = hidden,
                    sessions: () -> List<Player> = { listOf(player) },
                    dispatch: (() -> Boolean) -> Boolean = { it() }, wait: (Long) -> Unit = {}) =
        ForegroundPlayer.run(hidden, pause, { fresh }, sessions, dispatch, { true }, wait)

    @Test fun hiddenPlayerIsTargetedByAppAndSessionAndNeverToggled() {
        val other = Player("other")
        val video = Player()
        val sessions = { listOf(other, video) }
        assertEquals(VoiceOutcome.DONE + "Paused.", run(video, sessions = sessions))
        assertEquals(VoiceOutcome.DONE + "Paused.", run(video, sessions = sessions))
        assertEquals(VoiceOutcome.DONE + "Playing.", run(video, false, sessions = sessions))
        assertEquals(listOf(true, false), video.sent)
        assertTrue(other.sent.isEmpty())
    }

    @Test fun ambiguousRemoteUnsupportedOrStalePlayersReceiveNothing() {
        val a = Player()
        val b = Player()
        val other = Player("other")
        val remote = Player(local = false)
        val unsupported = Player(supported = false)
        for (list in listOf(listOf(other), listOf(a, b), listOf(remote), listOf(unsupported), emptyList()))
            assertNull(run(a, sessions = { list }))
        var first = true
        assertNull(run(a, sessions = { if (first) listOf(a).also { first = false } else listOf(b) }))
        assertNull(run(a, sessions = { throw SecurityException() }))
        assertNull(run(a, dispatch = { false }))
        for (view in listOf(screen, playing, hidden.copy(secret = true), hidden.copy(partial = true),
            hidden.copy(dialog = true), hidden.copy(keyboard = true), hidden.copy(foreign = true),
            hidden.copy(window = "new"), hidden.copy(app = "other"), hidden.copy(identifiers = true)))
            assertNull(run(a, fresh = view))
        for (p in listOf(a, b, other, remote, unsupported)) assertTrue(p.sent.isEmpty())
    }

    @Test fun aDelayedOrMissingStateChangeNeverCausesASecondCommand() {
        val delayed = Player(responds = false)
        var waits = 0
        assertEquals(VoiceOutcome.DONE + "Paused.", run(delayed, wait = { if (++waits == 2) delayed.paused = true }))
        assertEquals(listOf(true), delayed.sent)
        val missing = Player(responds = false)
        assertFalse(run(missing)!!.startsWith(VoiceOutcome.DONE))
        assertEquals(listOf(true), missing.sent)
    }

    /** A player whose session tells of the change only [late] ms after it was asked. */
    private class Slow(paused: Boolean, private val late: Int, private val gone: Boolean = false) : ForegroundPlayer.Session {
        override val app = "video"
        override val token = Any()
        private var stands = paused
        private var asked: Boolean? = null
        var waited = 0L
        var sent = 0
        override fun state(): ForegroundPlayer.State {
            if (asked != null && gone) throw IllegalStateException("gone")
            if (asked != null && waited >= late) stands = asked!!
            return ForegroundPlayer.State(stands, true)
        }
        override fun send(pause: Boolean) { sent++; asked = pause }
    }

    private fun direct(player: Slow, pause: Boolean) =
        ForegroundPlayer.run(hidden, pause, { hidden }, { listOf(player) }, { it() }, { true }, { player.waited += it })
    private fun step(value: String, vararg players: ForegroundPlayer.Session, app: String = "video", dispatch: (() -> Boolean) -> Boolean = { it() }) =
        ForegroundPlayer.step(Act.Control(SystemControl.MEDIA, value), app, { players.toList() }, dispatch, { true }, { ms -> players.forEach { (it as? Slow)?.run { waited += ms } } })

    @Test fun aSessionThatAnswersLateConfirmsTheChange() {
        for (late in listOf(0, 450, 1_300)) for (pause in listOf(true, false)) {
            val first = Slow(!pause, late)
            assertEquals("$late", VoiceOutcome.DONE + if (pause) "Paused." else "Playing.", direct(first, pause))
            val second = Slow(!pause, late)
            assertEquals("$late", if (pause) ForegroundPlayer.PAUSED else ForegroundPlayer.PLAYING, step(if (pause) "pause" else "play", second))
            for (player in listOf(first, second)) {
                assertEquals(1, player.sent)
                assertTrue("Done as soon as it is there: ${player.waited}", player.waited < late + 80)
            }
        }
    }

    @Test fun onlyAMissingConfirmationTakesTheWholeWait() {
        for ((late, waited) in listOf(0 to 0L, 50 to 80L, 200 to 240L)) {
            assertEquals("$late", waited, Slow(false, late).also { direct(it, true) }.waited)
            assertEquals("$late", waited, Slow(false, late).also { step("pause", it) }.waited)
        }
        var waits = 0
        assertNull(ForegroundPlayer.run(hidden, true, { hidden }, { emptyList() }, { it() }, { true }, { waits++ }))
        assertNull(ForegroundPlayer.step(Act.Control(SystemControl.MEDIA, "pause"), "video", { emptyList() }, { it() }, { true }, { waits++ }))
        assertEquals("Without a session it goes on at once", 0, waits)
    }

    @Test fun aSessionThatNeverAnswersOrIsGoneConfirmsNothing() {
        for (gone in listOf(true, false)) {
            val first = Slow(false, 60_000, gone)
            assertEquals("I couldn’t confirm the playback change.", direct(first, true))
            val second = Slow(false, 60_000, gone)
            assertEquals(ForegroundPlayer.UNSURE, step("pause", second))
            for (player in listOf(first, second)) {
                assertEquals(1, player.sent)
                assertTrue("${player.waited}", player.waited <= 1_600)
            }
        }
    }

    @Test fun thePlannersStepLeavesTheKeyWhatNoSinglePlayerInFrontTakes() {
        val a = Player()
        val b = Player()
        assertNull("Two", step("pause", a, b))
        assertNull("Another app in front", step("pause", a, app = "other"))
        assertNull("None", step("pause"))
        assertNull("Held back", step("pause", a, dispatch = { false }))
        assertNull(step("next", a))
        assertNull(step("pause", Player(supported = false)))
        val paused = Player(paused = true)
        assertNull("Another one sounds", step("pause", paused))
        assertEquals("It plays already", ForegroundPlayer.PLAYING, step("play", a))
        for (player in listOf(a, b, paused)) assertTrue(player.sent.isEmpty())
    }

    @Test fun onlyAConfirmedPlayerEndsAMoveWithoutThePlanner() {
        fun ended(value: String, report: String) = LocalMoves.ended(Act.Control(SystemControl.MEDIA, value), hidden, Done.Unchanged(hidden, report))?.first
        assertEquals("Paused.", ended("pause", ForegroundPlayer.PAUSED))
        assertEquals(ForegroundPlayer.PLAYING, ended("play", ForegroundPlayer.PLAYING))
        for (value in listOf("pause", "play")) assertNull(ended(value, ForegroundPlayer.UNSURE))
    }

    @Test fun mediaAccessExcludesNotificationContent() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".PlaybackAccess\"").substringBefore("</service>")
        assertTrue("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" in service)
        assertTrue("default_filter_types\" android:value=\"\"" in service)
        assertTrue("conversations|alerting|ongoing|silent" in service)
        val source = java.io.File("src/main/java/dev/airhand/phone/PlaybackAccess.kt").readText()
        for (api in listOf("onNotification", "getActiveNotifications", "activeNotifications", "getMetadata", "dispatchMediaKey"))
            assertFalse(api, api in source)
    }
}
