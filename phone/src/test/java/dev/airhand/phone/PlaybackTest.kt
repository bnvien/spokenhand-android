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
