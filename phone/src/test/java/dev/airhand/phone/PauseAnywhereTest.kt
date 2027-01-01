package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** "Pause the music" and "Play ..." when the player is not in front. */
class PauseAnywhereTest {
    private val home = ScreenView("fixture.launcher", "Home", listOf(ScreenItem(1, "button", "Clock", tappable = true, area = listOf(100, 300, 300, 400))),
        window = "home#1", frame = FrameStamp(1, intArrayOf(1))).pictured()
    private val player = home.copy(items = listOf(ScreenItem(1, "button", "Pause", tappable = true, id = "player_pause", area = listOf(400, 300, 600, 500))))

    // In the call: what no player in front takes goes on as a request, and nobody is asked to show controls.
    private inner class Room(val view: ScreenView?, val hidden: String? = null, val done: Done = Done.Refused("Moved", untouched = true)) : SessionHost {
        val began = mutableListOf<String>()
        val shown = mutableListOf<LiveEvent>()
        val told = mutableListOf<VoiceOutcome>()
        val pressed = mutableListOf<Act>()
        var players = 0
        override val approval = LiveApproval()
        val transcript = SessionTranscript()
        lateinit var live: VoiceSession
        var silent = false
        override fun show(event: LiveEvent) { shown += event }
        override fun begin(words: String): Boolean { began += words; return true }
        override fun answer(words: String) = error("No question")
        override fun stopTask() = Unit
        override fun ended() = Unit
        override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) { pressed += decision.act; if (!silent) callback(done) }
        override fun look(callback: (ScreenView?) -> Unit) = callback(view)
        override fun hiddenPlayback(turn: Long, pause: Boolean, callback: (String?) -> Unit) { players++; callback(hidden) }

        fun ask(words: String) = apply {
            val agent = object : VoiceAgent {
                override val id = VoiceAgents.LIVE_2
                override fun start(host: VoiceAgentHost) = host.state(VoiceAgentState.LISTENING)
                override fun close() = Unit
            }
            val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
                override fun seal(plain: ByteArray) = plain
                override fun open(sealed: ByteArray) = sealed
            }, { false }, "test", background = {})
            live = VoiceSession(agent, this, recorder, "planner", { true }, { true }, {}, {}, pace = null, uptime = { 10_000L }, transcript = { transcript })
            live.start()
            live.phoneTask(words, {}) { told += it }
        }
    }

    @Test fun whatNoPlayerInFrontTakesGoesOnAsARequest() {
        for (words in listOf("Pause the music", "Play the music", "Play it")) for (view in listOf(home, home.copy(dialog = true), null)) {
            val room = Room(view).ask(words)
            assertEquals(words, listOf(words), room.began)
            assertTrue(words, room.told.isEmpty() && room.pressed.isEmpty())
        }
        val moved = Room(player).ask("Pause the video")
        assertEquals(listOf<Act>(Act.Tap(1, playbackPause = true)), moved.pressed)
        assertEquals("Nothing was pressed", listOf("Pause the video"), moved.began)
    }

    @Test fun whatAPlayerInFrontTookIsNotAskedForAgain() {
        val hidden = Room(home, hidden = VoiceOutcome.DONE + "Paused.").ask("Pause the video")
        assertEquals(1, hidden.players)
        assertTrue(hidden.began.isEmpty())
        assertEquals(VoiceOutcome.Kind.SUCCESS, hidden.told.single().kind)
        // Sent, but not confirmed: never a second time.
        for (room in listOf(Room(home, hidden = "I couldn’t confirm the playback change."), Room(player, done = Done.Unchanged(player)), Room(player, done = Done.Refused("Half done"))))
            assertTrue(room.ask("Pause the video").let { it.began.isEmpty() && it.told.single().kind == VoiceOutcome.Kind.UNCERTAIN })
    }

    /** No run keeps it, so the planner reads it in the conversation. */
    @Test fun thePlannerLearnsWhatCameOfAPressedButton() {
        fun Room.results() = transcript.all().filter { it.kind == SessionTranscript.Kind.RESULT }.map { it.text }
        val unsure = "I pressed Pause but couldn’t confirm playback changed."
        assertEquals(listOf(unsure), Room(player, done = Done.Unchanged(player)).ask("Pause the video").results())
        assertEquals(listOf("Paused."), Room(home, hidden = VoiceOutcome.DONE + "Paused.").ask("Pause the video").results())
        // The next request can come before the phone has looked.
        val open = Room(player).apply { silent = true }.ask("Pause the video")
        open.live.cancelPhoneTask()
        open.live.cancelPhoneTask()
        assertEquals(listOf(unsure), open.results())
        assertEquals("Nothing was pressed", emptyList<String>(), Room(home).ask("Pause the video").results())
    }

    // In the loop.
    private inner class Run(val sounds: Boolean, val after: String = LocalMoves.NOTHING_PLAYS, val screen: ScreenView = home) : Hands, Brain {
        val acts = mutableListOf<Act>()
        val asked = mutableListOf<String>()
        val pasts = mutableListOf<String>()
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        override val soundPlays get() = sounds
        override fun apps() = listOf("Clock", "Tunes")
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Unchanged(view, "Sent pause to the media player. $after") }
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            asked += goal
            pasts += history.map { it.result }
            return Decision(Act.Ask("Which one?"), "Asking")
        }
        fun start(words: String) = AgentLoop(this, this, AccessWindow.agent({ 1L }) { true }, quick = quickAnswer("pause")).start(words, "one")
    }
    private val key = Act.Control(SystemControl.MEDIA, "pause")

    @Test fun aPauseReachesThePlayerThatSounds() {
        for (words in listOf("Pause the music", "Could you pause the podcast please?")) {
            val run = Run(sounds = true)
            val result = run.start(words)
            assertEquals(words, AgentState.FINISH, result.state)
            assertEquals("Paused.", result.summary)
            assertEquals(words, listOf<Act>(key), run.acts)
            assertTrue("No planner", run.asked.isEmpty())
        }
    }

    @Test fun aPauseThatChangedNothingIsThePlanners() {
        val run = Run(sounds = true, after = LocalMoves.PLAYS)
        assertEquals(AgentState.ASK, run.start("Pause the music").state)
        assertEquals("Once", listOf<Act>(key), run.acts)
        assertTrue(run.pasts.single(), LocalMoves.PLAYS in run.pasts.single())
    }

    @Test fun noKeyWithoutSoundAndNoneForPlay() {
        // Such as a running stopwatch. "Paused." would be untrue.
        for (words in listOf("Pause it", "Pause the music")) Run(sounds = false).let { run ->
            assertEquals(words, AgentState.ASK, run.start(words).state)
            assertTrue(words, run.acts.isEmpty() && run.asked == listOf(words))
        }
        for (words in listOf("Play the music", "Play it")) for (sounds in listOf(true, false)) Run(sounds).let { run ->
            assertEquals(words, AgentState.ASK, run.start(words).state)
            assertTrue(words, run.acts.isEmpty() && run.asked == listOf(words))
        }
    }

    @Test fun aSwitchedOffShortcutStaysOff() {
        val prior = Shortcuts.off
        try {
            Shortcuts.set(Shortcuts.Kind.MEDIA, false)
            assertTrue(Run(sounds = true).let { it.start("Pause the music"); it.acts.isEmpty() && it.asked.size == 1 })
        } finally { Shortcuts.Kind.entries.forEach { Shortcuts.set(it, it !in prior) } }
    }
}
