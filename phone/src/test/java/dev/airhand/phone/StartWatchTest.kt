package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What is heard and seen while a call does not connect. */
class StartWatchTest {
    private var now = 1_000L
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private val calls = mutableListOf<String>()
    private fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            val next = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
            due -= next
            now = next.first
            next.second()
        }
        now = end
    }

    private val host = object : SessionHost {
        override fun show(event: LiveEvent) {
            if (event is LiveEvent.Voice) calls += event.state.name
            if (event is LiveEvent.Said) calls += "shows ${event.text}"
        }
        override fun begin(words: String) = true
        override fun answer(words: String) = true
        override fun stopTask() = Unit
        override fun ready() = Unit
        override val approval = LiveApproval()
        override fun ended() { calls += "ended" }
        override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) = error("No task")
        override fun look(callback: (ScreenView?) -> Unit) = error("No look")
    }
    private lateinit var agent: VoiceAgentHost
    private fun session(): VoiceSession {
        val recorder = SessionRecorder(java.io.File("."), object : RecordSeal {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }, { false }, "test", background = {})
        val voice = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) { agent = host; host.state(VoiceAgentState.CONNECTING) }
            override fun close() = Unit
        }
        return VoiceSession(voice, host, recorder, "planner", { true }, { true }, { calls += "says $it" }, {}, tone = { calls += if (it) "ready tone" else "hang-up" },
            pace = null, uptime = { now }, opening = StartWatch({ ms, job -> due += now + ms to job }, { now }), waitingSign = { calls += "waiting sound" }).also { it.start(); calls.clear() }
    }

    @Test fun aQuickStartSoundsAsBefore() {
        val call = session()
        pass(2_999)
        agent.state(VoiceAgentState.LISTENING)
        pass(20_000)
        assertEquals(listOf("ready tone", "LISTENING"), calls)
        call.stop()
        assertEquals(listOf("hang-up", "ended"), calls.drop(2))
    }

    @Test fun afterThreeSecondsItIsHeardAndSeenUntilConnected() {
        session()
        pass(3_000)
        assertEquals(listOf("waiting sound", "shows Still connecting"), calls)
        calls.clear()
        pass(2_000)
        agent.state(VoiceAgentState.LISTENING)
        assertEquals(listOf("shows ", "ready tone", "LISTENING"), calls)
        pass(20_000)
        assertEquals(3, calls.size)
    }

    @Test fun afterTenSecondsTheStartHasFailed() {
        session()
        pass(9_999)
        calls.clear()
        pass(1)
        assertEquals(listOf("hang-up", "ended", "says No connection"), calls)
        pass(20_000)
        assertEquals(3, calls.size)
    }

    @Test fun anEarlierFailureHangsUpOnceAndAStopIsSilent() {
        session().failed("Lost")
        pass(20_000)
        assertEquals(listOf("hang-up", "ended", "says Lost"), calls)
        calls.clear()
        session().stop()
        pass(20_000)
        assertEquals("The owner ended it before it began", listOf("ended"), calls)
    }

    @Test fun onlyABrokenWayIsCalledNoConnection() {
        assertEquals(StartWatch.FAILED, StartWatch.words("Check your key", network = true))
        assertEquals("Check your key", StartWatch.words("Check your key", network = false))
        fun asked(answer: String) = checkNotNull(runCatching { LiveCallRequest.answer(answer.byteInputStream()) }.exceptionOrNull())
        assertTrue(LiveCallRequest.broken(asked("")))
        assertTrue(LiveCallRequest.broken(asked("HTTP/1.1 201 Created\r\nContent-Length: 9\r\n\r\nv=0")))
        assertFalse(LiveCallRequest.broken(asked("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n")))
        assertTrue(LiveCallRequest.broken(java.util.concurrent.TimeoutException()))
        assertTrue(LiveCallRequest.broken(java.util.concurrent.ExecutionException(java.net.UnknownHostException())))
        assertFalse(LiveCallRequest.broken(java.util.concurrent.ExecutionException(IllegalStateException())))
    }
}
