package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class UltrafastTest {
    @Test fun eachSpeedGivesWayToTheNextSlowerOne() {
        assertEquals(listOf(ServiceTier.FAST, ServiceTier.DEFAULT, null), ServiceTier.entries.map { it.next })
        assertNull(ServiceTier.find("auto"))
        assertNull(ServiceTier.find("priority"))
    }

    @Test fun onlyRefusalsOverloadAndServerErrorsGiveWayToTheNextTier() {
        val overloaded = mapOf("code" to "server_is_overloaded")
        assertTrue(TierFallback.status(429, null))
        assertTrue(TierFallback.status(503, overloaded))
        assertTrue(TierFallback.status(500, null))
        assertTrue(TierFallback.status(400, mapOf("param" to "service_tier", "code" to "invalid_value")))
        assertTrue(TierFallback.status(403, mapOf("message" to "This project cannot use service_tier ultrafast.")))
        assertFalse(TierFallback.status(429, mapOf("code" to "insufficient_quota")))
        assertFalse(TierFallback.status(401, null))
        assertFalse(TierFallback.status(403, mapOf("code" to "invalid_api_key")))
        assertFalse(TierFallback.status(400, mapOf("param" to "input")))
        assertTrue(TierFallback.failed(overloaded, used = false))
        assertTrue(TierFallback.failed(mapOf("code" to "server_error"), used = false))
        // Words already used could have started a step. Never ask again then.
        assertFalse(TierFallback.failed(overloaded, used = true))
        assertFalse(TierFallback.failed(mapOf("code" to "invalid_prompt"), used = false))
        assertFalse(TierFallback.failed(null, used = false))
    }

    /** Exactly what OpenAI sent on December 16: HTTP 200, created, in progress, then an error event. */
    @Test fun anOverloadedStreamGivesWayToTheNextTierOnlyBeforeAnyWords() {
        fun stream(error: String, words: Boolean = false) = java.io.ByteArrayInputStream((
            "event: response.created\ndata: {\"type\":\"response.created\",\"sequence_number\":0}\n\n" +
            "event: response.in_progress\ndata: {\"type\":\"response.in_progress\",\"sequence_number\":1}\n\n" +
            (if (!words) "" else "data: {\"type\":\"response.output_text.delta\",\"output_index\":0,\"content_index\":0,\"delta\":\"{\\\"steps\"}\n\n") +
            "event: error\ndata: $error\n\n").toByteArray())
        val shapes = listOf(
            """{"type":"error","code":"server_is_overloaded","message":"Our servers are currently overloaded.","param":null,"sequence_number":2}""",
            """{"type":"error","error":{"type":"service_unavailable_error","code":"server_is_overloaded","message":"Overloaded"},"sequence_number":2}""")
        for (shape in shapes) {
            // Without a tier nothing changes: the error ends the decision.
            assertThrows(Blocked::class.java) { ResponseStream.read(stream(shape)) { } }
            val response = checkNotNull(EngineJson.read(ResponseStream.read(stream(shape), errors = true) { }))["response"] as Map<*, *>
            assertEquals("failed", response["status"])
            assertFalse("usage" in response)
            val error = response["error"] as Map<*, *>
            assertEquals("server_is_overloaded", error["code"])
            assertTrue(TierFallback.failed(error, used = false))
            var used = false
            ResponseStream.read(stream(shape, words = true), errors = true) { used = true }
            assertTrue(used)
            assertFalse(TierFallback.failed(error, used))
        }
    }

    @Test fun theFirstTryUsesUltrafastAndTheStandardTierStaysSelectable() {
        val first = Engines.choice(Engines.FIRST_TRY)
        assertEquals("openai-sol-low-ultrafast", first.brain)
        val standard = Engines.choice("combined-sol-default")
        assertEquals("openai-sol-low", standard.brain)
    }
}
