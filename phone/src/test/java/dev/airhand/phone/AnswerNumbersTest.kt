package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The call record keeps what each planner answer took, and what a dropped question cost: numbers only. */
class AnswerNumbersTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private var time = 0L
    private fun recording() = checkNotNull(SessionRecorder(File("."), object : RecordSeal {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }, { true }, "test", background = {}, diagnostic = {}).begin(emptyMap()))
    private fun events(rec: Recording, kind: String) = (rec.json()["events"] as List<*>).map { it as Map<*, *> }.filter { it["kind"] == kind }.map { it["text"] }
    private val secret = "Private words"
    private val answer = """{"steps":[{"note":"$secret","effect":"NONE","act":{"op":"Wait"}}],"notes":""}"""

    private fun ask(profile: LineProfile, events: List<Pair<Long, String>>, medium: Boolean = false): Recording {
        val left = ArrayDeque(events)
        val line = PlannerLine(profile, { medium }, { "image/jpeg" }, { time }, { _, _ -> {} }) {
            object : ModelLink {
                override val lastReceived = 0L
                override fun connect() = Unit
                override fun ping() = Unit
                override fun close() = Unit
                override fun send(text: String) = Unit
                override fun receive() = left.removeFirst().let { (ms, event) -> time += ms; event }
            }
        }
        val rec = recording()
        val view = ScreenView("app", "Home", emptyList(), image = byteArrayOf(1), id = 1, thread = ThreadText(emptyList(), 0))
        RecordingBrain(line.Request(), rec).next("Do it", view, emptyList(), emptyList(), AccessWindow.agent({ time }) { true }, "run")
        assertFalse(secret in EngineJson.write(rec.json()["events"]))
        return rec
    }
    private val quoted = ScreenJson.quote(answer)

    @Test fun theWebLeavesOnlyCountsInTheRecord() {
        val rec = ask(OpenAiProfile.SOL_LOW, listOf(100L to """{"type":"response.web_search_call.searching"}""",
            900L to """{"type":"response.output_item.done","item":{"type":"web_search_call","status":"completed","action":{"query":"$secret"}}}""",
            100L to """{"type":"response.completed","response":{"id":"r","status":"completed","usage":{"input_tokens":700,"output_tokens":32},
                "output":[{"type":"message","content":[{"type":"output_text","text":$quoted}]}]}}"""))
        assertEquals("first_ms=none whole_ms=1100 input_tokens=700 cached_tokens=0 output_tokens=32 thinking_tokens=unknown effort=low searches=1 search_ms=900",
            events(rec, "planner_answer").single())
    }

    @Test fun openingAPageIsNotASecondSearchAndTheEndMayComeWithTheAnswer() {
        val rec = ask(OpenAiProfile.SOL_LOW, listOf(100L to """{"type":"response.web_search_call.searching"}""",
            900L to """{"type":"response.completed","response":{"id":"r","status":"completed","output":[
                {"type":"web_search_call","status":"completed","action":{"type":"search","query":"$secret"}},
                {"type":"web_search_call","status":"completed","action":{"type":"open_page"}},
                {"type":"web_search_call","status":"completed","action":{"type":"find_in_page"}},
                {"type":"message","content":[{"type":"output_text","text":$quoted}]}]}}"""))
        assertTrue(events(rec, "planner_answer").single().toString().endsWith(" searches=1 search_ms=900"))
    }

    @Test fun bothProvidersNumbersReachTheRecord() {
        val open = ask(OpenAiProfile.SOL_LOW_ULTRAFAST, listOf(1_200L to """{"type":"response.output_text.delta","delta":$quoted}""",
            800L to """{"type":"response.completed","response":{"id":"r","status":"completed","service_tier":"ultrafast","usage":{"input_tokens":900,"output_tokens":70,
                "input_tokens_details":{"cached_tokens":600,"cache_write_tokens":0},"output_tokens_details":{"reasoning_tokens":40}},
                "output":[{"type":"message","content":[{"type":"output_text","text":$quoted}]}]}}"""), medium = true)
        assertEquals(listOf("first_ms=1200 whole_ms=2000 input_tokens=900 cached_tokens=600 output_tokens=70 thinking_tokens=40 effort=medium step_ms=1200"), events(open, "planner_answer"))
        fun claude(details: String) = ask(ClaudeProfile.OPUS, listOf(100L to """{"type":"message_start","message":{"id":"m","usage":{"input_tokens":100,"cache_read_input_tokens":800,"cache_creation_input_tokens":50,"output_tokens":1}}}""",
            3_000L to """{"type":"content_block_delta","delta":{"type":"text_delta","text":$quoted}}""",
            900L to """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":260$details}}""", 0L to """{"type":"message_stop"}"""))
        assertEquals(listOf("first_ms=3100 whole_ms=4000 input_tokens=950 cached_tokens=800 output_tokens=260 thinking_tokens=190 effort=low step_ms=3100"),
            events(claude(""","output_tokens_details":{"thinking_tokens":190}"""), "planner_answer"))
        assertTrue("thinking_tokens=unknown" in events(claude(""), "planner_answer").single().toString())
    }

    @Test fun wordsThatDropAQuestionLeaveTheTimeItHadRun() {
        val rec = recording()
        val permit = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { true }
        lateinit var loop: AgentLoop
        var asked = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                if (asked++ > 0) return Decision(Act.Ask("Which city?"), "Clarifying")
                val cut = CountDownLatch(1)
                permit.bind { cut.countDown() }
                Thread.sleep(120)
                assertTrue(loop.liveFollowUp("near the lake"))
                assertTrue(cut.await(5, TimeUnit.SECONDS))
                throw java.io.IOException("Closed")
            }
        }
        val hands = object : Hands {
            override fun apps() = emptyList<String>()
            override fun observe() = ScreenView("shop", "Shop", listOf(ScreenItem(1, "Button", "Next", tappable = true)))
            override fun perform(act: Act, view: ScreenView): Done = throw AssertionError("No touch")
        }
        loop = AgentLoop(brain, hands, permit, liveRouter = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.CONTINUE }, onDropped = rec::questionDropped)
        assertEquals(AgentState.ASK, loop.forDelivery(loop.start("Find a park", "run")).state)
        val lost = events(rec, "question_dropped").single().toString()
        assertTrue(lost, lost.removePrefix("lost_ms=").toLong() in 100..4_000)
    }
}
