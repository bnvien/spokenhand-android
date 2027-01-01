package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Claude on the planner's line: message threads, their refusals and their prices. */
class ClaudeLineTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val wait = """{"steps":[{"note":"Working","effect":"NONE","act":{"op":"Wait"}}],"notes":""}"""
    private val done = listOf(Turn(Decision(Act.Wait, "Working"), "Screen changed. Check the result."))

    /** Answers each packet with these events. */
    private inner class Link(val answer: (Int) -> List<String> = { said(it) }) : ModelLink {
        override val lastReceived = 0L
        val packets = mutableListOf<Map<String, Any?>>()
        val waiting = ArrayDeque<String>()
        var pings = 0
        override fun connect() = Unit
        override fun ping() { pings++ }
        override fun close() = Unit
        override fun send(text: String) {
            packets += checkNotNull(EngineJson.read(text, strict = true))
            waiting += answer(packets.size)
        }
        override fun receive() = waiting.removeFirstOrNull() ?: throw java.io.EOFException()
    }
    private fun said(n: Int, text: String = wait, stop: String = "end_turn") = listOf(
        """{"type":"message_start","message":{"id":"msg_$n","usage":{"input_tokens":4,"cache_creation_input_tokens":1000,"cache_read_input_tokens":10000,"output_tokens":1}}}""",
        """{"type":"ping"}""",
        """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"x"}}""",
        """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":${ScreenJson.quote(text)}}}""",
        """{"type":"message_delta","delta":{"stop_reason":"$stop"},"usage":{"output_tokens":100}}""",
        """{"type":"message_stop"}""")
    private fun refused(status: Int, type: String = "x", code: String? = null) =
        listOf("""{"type":"error","status":$status,"error":{"type":"$type","details":${code?.let { """{"error_code":"$it"}""" } ?: "null"}}}""")

    private fun line(vararg links: Link, profile: ClaudeProfile = ClaudeProfile.OPUS, medium: Boolean = false): PlannerLine {
        val left = links.toMutableList()
        return PlannerLine(profile, { medium }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { left.removeAt(0) }
    }
    private fun view(picture: String) = ScreenView("app", "Home", emptyList(), image = picture.toByteArray(), id = 1, thread = ThreadText(emptyList(), 0))
    private fun ask(brain: Brain, picture: String, history: List<Turn> = emptyList()) =
        brain.next("Do it", view(picture), history, listOf("Lab Shop"), permit, "run", BrainProgress.Silent)
    private fun content(packet: Map<String, Any?>) = ((packet["messages"] as List<*>).single() as Map<*, *>)["content"] as List<*>
    private fun images(packet: Map<String, Any?>) = content(packet).map { it as Map<*, *> }.filter { it["type"] == "image" }
        .map { String(java.util.Base64.getDecoder().decode((it["source"] as Map<*, *>)["data"] as String)) }

    @Test fun aRequestIsOneThreadAndEachStepSendsOnlyWhatIsNew() {
        val link = Link()
        val brain = line(link).Request()
        ask(brain, "A")
        ask(brain, "B", done)
        val (first, second) = link.packets
        assertEquals(mapOf("type" to "create"), first["thread"])
        assertEquals(mapOf("type" to "continue", "previous_message_id" to "msg_1"), second["thread"])
        assertTrue("system" in first && "system" !in second)
        assertEquals(listOf(listOf("A"), listOf("B")), link.packets.map(::images))
        // What a thread may not change stays the same.
        for (key in listOf("model", "thinking", "output_config", "cache_control")) assertEquals(key, first[key], second[key])
        assertEquals("claude-opus-5-6", first["model"])
        // The provider refuses limits on length. The phone checks them itself.
        assertFalse(Regex("\"max(Items|Length)\"").containsMatchIn(EngineJson.write(first)))
        // Nothing meant for the other company is in the packet.
        for (key in listOf("store", "service_tier", "previous_response_id", "input")) assertFalse(key, key in first)
    }

    @Test fun aThreadThatIsGoneIsStartedAgainWithWhatWasDone() {
        val link = Link { if (it == 2) refused(404, code = "thread_not_found") else said(it) }
        val again = Link()
        val brain = line(link, again).Request()
        ask(brain, "A")
        ask(brain, "B", done)
        assertEquals(mapOf("type" to "create"), again.packets.single()["thread"])
        assertTrue("Screen changed" in EngineJson.write(again.packets.single()))
        assertEquals(listOf("B"), images(again.packets.single()))
    }

    @Test fun noScreenGoesAheadAndTheRulesOnlyWhenTheyAreNotKept() {
        val link = Link { said(it, "", "max_tokens") }
        // Another model keeps rules of its own.
        ClaudeLine.rulesKept(ClaudeProfile.OPUS, "low", Skills.now())
        val line = line(link, profile = ClaudeProfile.SONNET)
        line.open(permit)
        assertEquals(1, link.packets.size)
        assertEquals(1, link.packets.single()["max_tokens"])
        assertFalse("thread" in link.packets.single())
        line.show(view("A"), permit)
        line.open(permit)
        assertEquals(1, link.packets.size)
        assertEquals(1, link.pings)
    }

    @Test fun anAnswerThatIsNoAnswerIsSaidForWhatItIs() {
        fun problem(link: Link, vararg more: Link) = runCatching { ask(line(link, *more).Request(), "A") }.exceptionOrNull()
        assertEquals(LineWire.Reason.LENGTH, (problem(Link { said(it, "{", "max_tokens") }) as LineWire.Unusable).reason)
        assertEquals(LineWire.Reason.FORM, (problem(Link { said(it, "{", "schema_enforcement_failed") }) as LineWire.Unusable).reason)
        assertTrue("declined" in (problem(Link { said(it, "", "refusal") }) as Blocked).explanation)
        for ((status, words) in mapOf(401 to "declined this key", 403 to "declined this key", 402 to "credit", 429 to "limit")) {
            val said = problem(Link { refused(status) }) as Blocked
            assertTrue(said.explanation, words in said.explanation && "Anthropic" in said.explanation && !said.retryable)
        }
        assertTrue("credit" in (problem(Link { refused(400, "billing_error") }) as Blocked).explanation)
        assertTrue(ClaudeLine.broke(mapOf("type" to "invalid_request_error", "message" to "Your credit balance is too low to access the Anthropic API.")))
        assertFalse(ClaudeLine.broke(mapOf("type" to "invalid_request_error", "message" to "messages: at least one is required")))
        // A busy provider is asked once more.
        val busy = Link { refused(529, "overloaded_error") }
        val then = Link()
        assertNull(problem(busy, then))
        assertEquals(1, then.packets.size)
    }

    @Test fun aThreadKeepsItsEffortAlsoAfterAnAnswerThatCannotBeUsed() {
        val link = Link { said(it, if (it == 1) "nonsense" else wait) }
        val brain = line(link, medium = true).Request()
        assertTrue(runCatching { ask(brain, "A") }.exceptionOrNull() is LineWire.Unusable)
        ask(brain, "B")
        assertEquals(listOf("medium", "medium"), link.packets.map { (it["output_config"] as Map<*, *>)["effort"] })
    }

    /** After 2 min 26 s of conversation, every Claude request used to fail with a message to check the key. */
    @Test fun theKeyCanBeReadAsLongAsTheConversationLasts() {
        var now = 0L
        var unlocked = true
        val allowed = mutableListOf<Boolean>()
        // Without a key nothing is sent.
        val link = ClaudeLink({ window -> allowed += window.active(); null }) { AccessWindow.agent({ now }) { unlocked } }
        fun send() = assertThrows(Blocked::class.java) { link.send("{}") }
        send()
        now = AccessWindow.LIFETIME + 26_000
        send()
        now *= 10
        send()
        assertEquals(listOf(true, true, true), allowed)
        // A locked phone and a closed line still end it.
        unlocked = false
        send()
        assertFalse(allowed.last())
        unlocked = true
        link.close()
        assertThrows(java.io.IOException::class.java) { link.send("{}") }
        assertEquals(4, allowed.size)
    }
}
