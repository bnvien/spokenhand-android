package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class HostedSearchTest {
    @Test fun onlyTheQueryAndTimeGoToOneHostedTool() {
        val request = checkNotNull(EngineJson.read(HostedSearch.request(Act.Research("What is the weight?", kind = ResearchKind.QUICK, answer = false))))
        assertEquals(mapOf("question" to "What is the weight?"), EngineJson.read(request["input"] as String)!! - "now")
        assertEquals(listOf(mapOf("type" to "web_search", "search_context_size" to "low")), request["tools"])
        assertEquals("required", request["tool_choice"])
        assertEquals(listOf("web_search_call.action.sources"), request["include"])
        assertEquals(1, request["max_tool_calls"])
        assertEquals(Sol.MODEL, request["model"])
        // The researcher's speed, also for a quick question.
        assertEquals("ultrafast", request["service_tier"])
        assertEquals(false, request["store"])
        assertEquals(Sol.MAX_OUTPUT, request["max_output_tokens"])
        assertEquals("light_researcher duration_ms=84 result_bytes=321 input_tokens=40 output_tokens=12 " +
            "reasoning_tokens=unknown searches=1 code_runs=0 result=cited tools=ok asked=default",
            HostedSearch.timing(Act.Research("private", kind = ResearchKind.QUICK, answer = false), 84, 321, mapOf("input_tokens" to 40, "output_tokens" to 12,
                "other" to 10), HostedSearch.Result.CITED, 1, 0, "ok"))
        assertTrue(HostedSearch.timing(Act.Research("private", kind = ResearchKind.QUICK, answer = false), 1, 0, emptyMap(), HostedSearch.Result.FAILED,
            0, 0, "ok").contains("input_tokens=unknown"))
    }

    @Test fun requiresACompletedSearchAndTextButNoLinks() {
        val snippet = """{"status":"completed","output":[{"type":"reasoning"},
            {"type":"web_search_call","status":"completed"},
            {"type":"message","content":[{"type":"output_text","text":"Eight hours.",
            "annotations":[{"type":"url_citation","title":"Test","url":"https://example.org/spec"}]}]}]}"""
        fun read(raw: String) = LightResearcher.evidence(checkNotNull(EngineJson.read(raw)))
        assertEquals(WebEvidence("Eight hours.", mapOf(java.net.URI("https://example.org/spec") to "Test")), read(snippet))
        for ((old, replacement) in listOf("completed" to "incomplete", "web_search_call" to "other",
                "Eight hours." to " ")) assertNull(read(snippet.replace(old, replacement)))
        assertNull("A search that never completed", read(snippet.replace("\"web_search_call\",\"status\":\"completed\"", "\"web_search_call\",\"status\":\"failed\"")))
        // No link, or none that can be shown: the answer stays and says that it has no source.
        for ((old, replacement) in listOf("url_citation" to "other", "https://" to "file://", "https://" to "https://user@")) {
            val status = mutableListOf<HostedSearch.Result>()
            val answer = checkNotNull(LightResearcher.evidence(checkNotNull(EngineJson.read(snippet.replace(old, replacement)))) { status += it })
            assertEquals("Eight hours." to emptyMap<java.net.URI, String>(), answer.text to answer.links)
            assertEquals("Research | Eight hours. | No source given.", answer.quote)
            assertEquals(listOf(HostedSearch.Result.NO_LINKS), status)
        }
    }

    @Test fun oneCompletedCallAndAnotherSearchingStillYieldTwoCitations() {
        val data = checkNotNull(EngineJson.read("""{"status":"completed","output":[
            {"type":"web_search_call","status":"completed"},
            {"type":"web_search_call","status":"searching"},
            {"type":"message","content":[{"type":"output_text","text":"Two tests.",
            "annotations":[{"type":"url_citation","url":"https://one.example/"},
                           {"type":"url_citation","url":"https://two.example/"}]}]}]}"""))
        assertEquals(2, LightResearcher.evidence(data)?.links?.size)
    }

    @Test fun quickAnswerKeepsSourcesFromEveryCompletedSearch() {
        val data = checkNotNull(EngineJson.read("""{"status":"completed","output":[
            {"type":"web_search_call","status":"completed","action":{"sources":[
                {"url":"https://one.example/"},{"url":"https://two.example/"}]}},
            {"type":"web_search_call","status":"searching","action":{"sources":[{"url":"https://unused.example/"}]}},
            {"type":"web_search_call","status":"completed","action":{"sources":[{"url":"https://three.example/"}]}},
            {"type":"message","content":[{"type":"output_text","text":"Eight hours."}]}]}"""))
        val answer = checkNotNull(LightResearcher.evidence(data))
        assertEquals("Eight hours.", answer.text)
        assertFalse(answer.inline)
        assertEquals(listOf("one.example", "two.example", "three.example"), answer.links.keys.map { it.host })
        val long = EngineJson.write(data).replace("one.example/", "one.example/" + "a".repeat(1600))
        val shorter = checkNotNull(LightResearcher.evidence(checkNotNull(EngineJson.read(long))))
        assertEquals(listOf("two.example", "three.example"), shorter.links.keys.map { it.host })
    }

    private fun response(parts: String, status: String = "completed") = checkNotNull(EngineJson.read("""
        {"status":"completed","output":[
        {"type":"web_search_call","status":"$status","action":{"sources":[
        {"url":"file:///private"},{"url":"https://user@example.org"},{"url":"https://consulted.example/spec"}]}},
        {"type":"web_search_call","status":"searching"},
        {"type":"message","phase":"commentary","content":[{"type":"output_text","text":"Checking."}]},
        {"type":"message","content":[$parts]}]}
    """))

    @Test fun completedSearchSurvivesAnotherSearchingItemAndMixedAnnotations() {
        val data = response("""{"type":"output_text","text":"Tested."},
            {"type":"output_text","text":"Not ranked.","annotations":[
            {"type":"url_citation","url":"https://bad host"},
            {"type":"url_citation","url":"https://user@example.com/"},
            {"type":"url_citation","url":"https://cited.example/spec"}]}""")
        val status = mutableListOf<HostedSearch.Result>()
        val answer = checkNotNull(LightResearcher.evidence(data) { status += it })
        assertEquals("Tested. Not ranked.", answer.text)
        assertEquals(listOf("cited.example"), answer.links.keys.map { it.host })
        assertEquals(listOf(HostedSearch.Result.CITED), status)
    }

    @Test fun missingAnnotationsKeepOnlyValidConsultedLinksAndNeverImplyAttribution() {
        val part = """{"type":"output_text","text":"Unknown. https://fake.example"}"""
        val answer = checkNotNull(LightResearcher.evidence(response(part)))
        assertFalse(answer.inline)
        assertTrue("no inline attribution" in answer.quote)
        assertEquals(listOf("consulted.example"), answer.links.keys.map { it.host })
        assertNull(LightResearcher.evidence(response(part, "searching")))
        assertNull(LightResearcher.evidence(response(part.replace("Unknown.", "x".repeat(1600)))))
        assertNull(LightResearcher.evidence(response(part) + ("status" to "incomplete")))
    }
}
