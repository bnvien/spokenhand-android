package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class ResponseStreamTest {
    private val begin = ": keep alive\r\n\r\nevent: response.created\r\ndata: {\"type\":\"response.created\"}\r\n\r\n"
    private fun delta(text: String, id: Int = 1) =
        "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\"," +
            "\"output_index\":$id,\"content_index\":0,\"delta\":" + ScreenJson.quote(text) + "}\n\n"
    private val end = """{"type":"response.completed","response":{"usage":{"input_tokens":900,"output_tokens":50}}}"""

    @Test fun fragmentedUtf8AndReasoningDoNotInterfereWithTheFirstStep() {
        val note = "Opening Café"
        val text = """{"steps":[{"note":"Opening Café","effect":"NONE","act":{"op":"Tap","target":{"ref":1}}}],"notes":""}"""
        val reasoning = "data: {\"type\":\"response.reasoning_text.delta\",\"delta\":\"ignore\"}\n\n"
        val raw = begin + reasoning + text.chunked(6).joinToString("") { delta(it) } + "data: $end\r\n\r\n"
        val controls = listOf("tab" to "Sent", "tab" to "Café", "row" to "Café")
        for ((role, label) in controls) for (size in listOf(1, 2, 7, 1024, 4096)) {
            val input = object : ByteArrayInputStream(raw.toByteArray()) {
                override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, size))
            }
            val notes = mutableListOf<String>()
            val actions = mutableListOf<Decision>()
            val preview = StepStream(object : BrainProgress {
                override fun note(note: String) { notes += note }
                override fun first(step: Decision) { actions += step }
            }, ScreenView("app", "App", listOf(ScreenItem(1, role, label, tappable = true))), emptyList())
            val chunks = StringBuilder()
            val terminal = ResponseStream.read(input) {
                chunks.append(it)
                preview.feed(it)
            }
            assertEquals(text, chunks.toString())
            assertEquals(listOf(note), notes)
            // Only a known navigation control may run during decoding.
            if (label == "Sent") assertEquals(listOf(Decision(Act.Tap(1), note)), actions)
            else assertTrue(actions.isEmpty())
            assertEquals(end, terminal)
        }
    }

    @Test fun overloadOnlyFromProviderCode() {
        fun error(fields: String) = assertThrows(Blocked::class.java) {
            val event = """{"type":"error",$fields}"""
            ResponseStream.read("data: $event\n\n".byteInputStream()) {}
        }
        val code = """"code":"server_is_overloaded""""
        for (fields in listOf(code, """"error":{$code}""")) {
            val blocked = error(fields)
            assertEquals(ResponseStream.OVERLOAD, blocked.explanation)
            assertTrue(blocked.retryable)
        }
        assertNotEquals(ResponseStream.OVERLOAD, error(""""message":"server_is_overloaded"""").explanation)
        assertNotEquals(ResponseStream.OVERLOAD, error(""""code":"rate_limit_exceeded"""").explanation)
    }

    @Test fun completeResponseDoesNotWaitForAnotherNetworkRead() {
        var terminals = 0
        val input = object : ByteArrayInputStream("data: $end\n\n".toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                check(available() > 0) { "Would have waited for a trailer" }
                return super.read(b, off, len)
            }
        }
        assertEquals(end, ResponseStream.read(input, onTerminal = { terminals++ }) { fail() })
        assertEquals(1, terminals)
    }

    @Test fun requireTerminalEventAndBoundEveryLine() {
        for (raw in listOf(begin, begin + delta("partial"), "data: [DONE]\n\n",
            "data: {\"type\":\"error\"}\n\n", "x".repeat(131073), ":comment\n".repeat(120000))) {
            assertThrows(Blocked::class.java) { ResponseStream.read(raw.byteInputStream()) {} }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ResponseStream.read((delta("one") + delta("two", 2)).byteInputStream()) {}
        }
        for (type in listOf("response.incomplete", "response.failed")) {
            val terminal = end.replace("response.completed", type)
            assertEquals(terminal, ResponseStream.read(("data: $terminal\n\n").byteInputStream()) {})
        }
    }
}
