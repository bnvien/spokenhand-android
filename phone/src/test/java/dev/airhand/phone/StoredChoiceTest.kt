package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What an older version stored keeps its planner. A phone never ends up without one, or on another model than it names. */
class StoredChoiceTest {
    private fun brain(stored: String, planner: String? = null) =
        Engines.choice(Engines.stored(stored), Engines.storedPlanner(planner)).brain

    @Test fun claudeOpusStaysOnClaudeOpus() = assertEquals("claude-opus-low", brain("combined-opus"))
    @Test fun claudeSonnetStaysOnClaudeSonnet() = assertEquals("claude-sonnet-low", brain("combined-sonnet"))
    @Test fun theOldLiveSonnetStaysOnClaudeSonnet() = assertEquals("claude-sonnet-low", brain("live-sonnet"))
    @Test fun theOldLiveHaikuGoesToTheNearestClaude() = assertEquals("claude-sonnet-low", brain("live-haiku"))
    @Test fun solKeepsItsSpeed() = assertEquals("openai-sol-low-ultrafast", brain("combined-sol"))
    @Test fun solOnTheRegularTierStaysThere() = assertEquals("openai-sol-low", brain("combined-sol-default"))
    @Test fun astraStaysOnAstra() = assertEquals("openai-astra-low", brain("combined-astra"))
    @Test fun theOldRealtimeChoiceKeepsItsPlannerAndItsSpeed() = assertEquals("openai-sol-low", brain("live-realtime"))
    @Test fun theLabsScriptedChoiceStartsWithTheFirstTry() = assertEquals("openai-sol-low-ultrafast", brain("scripted"))
    @Test fun anUnknownChoiceStartsWithTheFirstTry() = assertEquals("openai-sol-low-ultrafast", brain("no-such-choice"))

    @Test fun aStoredPlannerIdKeepsItsModel() {
        for ((old, now) in mapOf("anthropic-opus-low" to "claude-opus-low", "anthropic-opus-medium" to "claude-opus-low",
                "anthropic-sonnet-low" to "claude-sonnet-low", "anthropic-haiku" to "claude-sonnet-low",
                "anthropic-haiku-thinking" to "claude-sonnet-low", "openai-sol-medium" to "openai-sol-low",
                "openai-astra-medium" to "openai-astra-low"))
            assertEquals(old, now, brain("combined-sol", old))
    }

    @Test fun todaysPlannersAreLeftAlone() {
        for (planner in Engines.planners()) assertEquals(planner.id, brain("combined-opus", planner.id))
    }

    @Test fun anUnknownPlannerLeavesTheChoicesOwn() {
        assertNull(Engines.storedPlanner("no-such-planner"))
        assertNull(Engines.storedPlanner(null))
        assertEquals("claude-opus-low", brain("combined-opus", "no-such-planner"))
    }

    @Test fun theAppReadsBothThroughTheTranslation() {
        val app = java.io.File("src/main/java/dev/airhand/phone/PhoneApp.kt").readText()
        assertTrue("id?.let(Engines::stored)" in app)
        assertTrue("Engines.storedPlanner(preferences.getString(\"engine_planner\", null))" in app)
    }
}
