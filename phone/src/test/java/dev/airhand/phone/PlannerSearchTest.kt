package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class PlannerSearchTest {
    private val source = "https://example.org/spec"
    private val summary = "Example reports eight hours."
    private val finding = "Eight hours $source"
    private val view = ScreenView("lab.home", "Home", listOf(ScreenItem(1, "text", "Unrelated private label")))
    private val result = """{"steps":[{"note":"Checking","effect":"NONE","act":{"op":"Finish","text":"$summary","evidence":"$finding","announce":true}}],"notes":{"mode":"collect","source":"","refs":[],"next":""}}"""
    private val tool = mapOf("type" to "web_search_call", "status" to "completed",
        "action" to mapOf("type" to "search", "sources" to listOf(mapOf("url" to source))))
    private fun response(text: String = result, calls: List<Any> = listOf(tool), annotations: List<Any> = emptyList()) =
        mapOf("status" to "completed", "output" to calls + mapOf("type" to "message", "role" to "assistant",
            "content" to listOf(mapOf("type" to "output_text", "text" to text, "annotations" to annotations))))

    @Test fun webPreviewSuppressesCommentaryAndToolTextButSignalsSearchOnlyOnce() {
        var time = 5L
        var notices = 0
        val web = PlannerSearch({ time }) { notices++; time += 24 }
        val chunks = mutableListOf<String>()
        val events = listOf(
            mapOf("type" to "response.output_item.added", "item" to mapOf("type" to "message", "phase" to "commentary")),
            mapOf("type" to "response.output_text.delta", "item_id" to "a", "delta" to "Secret"),
            mapOf("type" to "response.web_search_call.in_progress"),
            mapOf("type" to "response.web_search_call.searching"),
            mapOf("type" to "response.output_item.done", "item" to tool),
            mapOf("type" to "response.output_item.added", "item" to mapOf("type" to "message", "phase" to "final_answer")),
            mapOf("type" to "response.output_text.delta", "item_id" to "b", "delta" to result),
            mapOf("type" to "response.completed", "response" to response()))
        val raw = events.joinToString("") { "data: " + EngineJson.write(it) + "\n\n" }
        ResponseStream.read(raw.byteInputStream(), previewEvent = web::event) { chunks += it }
        time += 1000
        assertEquals(result, web.finalText(response()))
        assertEquals(1, notices)
        assertTrue(chunks.isEmpty())
        assertEquals("planner_search duration_ms=24 result=cited", web.timing(true))
        assertTrue(web.timing(false)!!.endsWith("result=cancelled"))
    }

    @Test fun unusedToolStillDispatchesOrdinaryPreview() {
        val web = PlannerSearch(progress = { fail("No lookup") })
        val steps = mutableListOf<Decision>()
        val preview = StepStream(object : BrainProgress {
            override fun first(step: Decision) { steps += step }
            override fun note(note: String) = Unit
        }, view, listOf("Calculator"))
        val text = """{"steps":[{"note":"Opening","effect":"NONE","act":{"op":"OpenApp","text":"Calculator"}}],"notes":""}"""
        val stream = text.chunked(7).joinToString("") { "data: " + EngineJson.write(mapOf(
            "type" to "response.output_text.delta", "item_id" to "m", "delta" to it)) + "\n\n" } +
            "data: {\"type\":\"response.completed\"}\n\n"
        ResponseStream.read(stream.byteInputStream(), previewEvent = web::event, delta = preview::feed)
        assertEquals(text, web.finalText(response(text, emptyList())))
        assertEquals(Act.OpenApp("Calculator"), steps.single().act)
        assertNull(web.timing(true))
    }

    @Test fun onePlannerFinishKeepsProviderLinks() {
        val web = PlannerSearch()
        val other = "https://other.test/spec"
        web.finalText(response(annotations = listOf(mapOf("type" to "url_citation", "url" to other))))
        assertEquals(listOf(other), web.evidence!!.links.keys.map { it.toString() })
    }

    @Test fun rejectUnmatchedLinksExtraSearchesAndActionsAfterSearch() {
        for (packet in listOf(response(result.replace(source, "https://fake.org")),
                response(result.replace("Finish", "Tap")), response(calls = listOf(tool, tool)),
                response(calls = listOf(tool + ("status" to "failed"))))) {
            assertThrows(IllegalArgumentException::class.java) { PlannerSearch().finalText(packet) }
        }
        val web = PlannerSearch()
        web.finalText(response(calls = listOf(tool, tool + ("status" to "searching"))))
        assertTrue(source in web.evidence!!.quote)
    }
}
