package dev.airhand.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EngineCatalogTest {

    @Test fun settingsUseOnlySelectedProviders() {
        assertEquals(listOf(KeySlot.OPENAI), EngineCopy.slots(null))
        for (id in listOf("combined-sol", "combined-astra")) {
            val choice = Engines.choice(id)
            assertEquals(listOf(KeySlot.OPENAI), EngineCopy.slots(choice))
            assertEquals("OpenAI", EngineCopy.recipient(choice))
        }
        // An older version's id is translated before it gets here (StoredChoiceTest).
        assertEquals(Engines.choice(Engines.FIRST_TRY), Engines.choice(Engines.FIRST_TRY, "anthropic-opus-low"))
    }

    @Test fun thePlannerIsChosenOnItsOwn() {
        assertEquals(listOf("openai-sol-low-ultrafast", "openai-sol-low-fast", "openai-sol-low", "openai-astra-low-fast", "openai-astra-low",
            "claude-opus-low", "claude-sonnet-low"), Engines.planners().map { it.id })
        assertEquals(setOf("OpenAI", "Anthropic"), Engines.planners().map { it.provider }.toSet())
        val first = Engines.choice(Engines.FIRST_TRY)
        for (planner in Engines.planners()) assertEquals(first.copy(brain = planner.id), Engines.choice(first.id, planner.id))
        // Nothing saved or an unknown planner keeps the choice's own planner.
        for (planner in listOf(null, "unknown", "openai-realtime", "anthropic-haiku-thinking"))
            assertEquals(Engines.choice(Engines.FIRST_TRY), Engines.choice(Engines.FIRST_TRY, planner))
    }

    @Test fun theModelAndItsSpeedAreTwoLists() {
        assertEquals(listOf("GPT-6.2 Sol", "GPT-6.3 Astra", "Claude Opus 5.6", "Claude Sonnet 5.6"), Engines.plannerModels().map { it.title })
        fun speeds(model: String) = Engines.speeds(model).map { it.speed to it.id }
        assertEquals(listOf(ServiceTier.DEFAULT to "openai-sol-low", ServiceTier.FAST to "openai-sol-low-fast",
            ServiceTier.ULTRAFAST to "openai-sol-low-ultrafast"), speeds(Sol.MODEL))
        // The provider refuses ultrafast for Astra.
        assertEquals(listOf(ServiceTier.DEFAULT to "openai-astra-low", ServiceTier.FAST to "openai-astra-low-fast"), speeds(AgentBudget.ASTRA))
        // Another model keeps the speed, or takes the next slower one. It never becomes dearer by itself.
        assertEquals("openai-astra-low-fast", Engines.atSpeed(AgentBudget.ASTRA, ServiceTier.ULTRAFAST).id)
        assertEquals("openai-astra-low", Engines.atSpeed(AgentBudget.ASTRA, ServiceTier.DEFAULT).id)
        for (speed in ServiceTier.entries) assertEquals(speed, Engines.atSpeed(Sol.MODEL, speed).speed)
        assertTrue(Engines.sameModel("openai-sol-low", "openai-sol-low-ultrafast"))
        assertFalse(Engines.sameModel("openai-sol-low", "openai-astra-low"))
        assertFalse(Engines.sameModel("scripted", "scripted"))
        // Claude has one speed, whatever the speed was before.
        for (model in listOf("claude-opus-5-6", "claude-sonnet-5-6")) for (speed in ServiceTier.entries)
            assertEquals(ServiceTier.DEFAULT, Engines.atSpeed(model, speed).speed)
    }

    @Test fun claudeNeedsBothKeysAndNamesWhoSeesTheScreen() {
        val choice = Engines.choice(Engines.FIRST_TRY, "claude-opus-low")
        assertEquals("claude-opus-low", choice.brain)
        assertEquals(listOf(KeySlot.OPENAI, KeySlot.ANTHROPIC), EngineCopy.slots(choice))
        assertEquals("Anthropic", EngineCopy.recipient(choice))
        assertEquals("$4 in · $0.20 cached · $20 out", EngineCopy.speed(ClaudeProfile.OPUS).lines()[1])
        assertEquals("$2 in · $0.10 cached · $10 out", EngineCopy.speed(ClaudeProfile.SONNET).lines()[1])
        assertEquals("About $0.07 for a short task", EngineCopy.speed(ClaudeProfile.OPUS).lines().last())
        assertEquals("About $0.04 for a short task", EngineCopy.speed(ClaudeProfile.SONNET).lines().last())
        assertEquals("Prices per million tokens. This model has one speed.", EngineCopy.speedNote("claude-opus-5-6"))
    }

    @Test fun everySpeedShowsItsOwnPrices() {
        val before = java.time.LocalDate.of(2026, 12, 22)
        val after = java.time.LocalDate.of(2027, 3, 1)
        fun shown(id: String, day: java.time.LocalDate) = EngineCopy.speed(checkNotNull(OpenAiProfile.find(id)), day).lines().take(2)
        assertEquals(listOf("Regular", "$2 in · $0.10 cached · $10 out"), shown("openai-sol-low", before))
        assertEquals(listOf("Fast", "$4 in · $0.20 cached · $20 out"), shown("openai-sol-low-fast", before))
        assertEquals(listOf("Ultrafast", "$6 in · $0.30 cached · $30 out"), shown("openai-sol-low-ultrafast", before))
        assertEquals(listOf("Ultrafast", "$12 in · $0.60 cached · $60 out"), shown("openai-sol-low-ultrafast", after))
        assertEquals(listOf("Regular", "$8 in · $0.40 cached · $40 out"), shown("openai-astra-low", before))
        assertEquals(listOf("Fast", "$16 in · $0.80 cached · $80 out"), shown("openai-astra-low-fast", before))
        // What a short task cost follows the speed's price, also when that rises.
        fun task(id: String, day: java.time.LocalDate) = EngineCopy.speed(checkNotNull(OpenAiProfile.find(id)), day).lines().last()
        assertEquals("About $0.05 for a short task", task("openai-sol-low", before))
        assertEquals("About $0.09 for a short task", task("openai-sol-low-fast", before))
        assertEquals("About $0.14 for a short task", task("openai-sol-low-ultrafast", before))
        assertEquals("About $0.27 for a short task", task("openai-sol-low-ultrafast", after))
        assertEquals("About $0.14 for a short task", task("openai-astra-low", before))
        assertEquals("About $0.28 for a short task", task("openai-astra-low-fast", before))
        // The coming price rise is said while it is coming, and only for a model that has that speed.
        assertTrue("twice as much after February 28, 2027" in EngineCopy.speedNote(Sol.MODEL, before))
        assertFalse("February" in EngineCopy.speedNote(Sol.MODEL, after))
        assertFalse("February" in EngineCopy.speedNote(AgentBudget.ASTRA, before))
    }

    /** Whoever adds a model or a speed to Setup adds its price to [Prices], and for a researcher what a deep question takes. */
    @Test fun everyModelAndSpeedInSetupHasItsPrice() {
        val price = Regex("""\$[\d.]+ in · \$[\d.]+ cached · \$[\d.]+ out""")
        fun complete(who: String, lines: List<String>, estimate: String?) {
            assertEquals(who, if (estimate == null) 2 else 3, lines.size)
            assertTrue("$who: $lines", price.matches(lines[1]))
            if (estimate != null) assertTrue("$who: $lines", Regex("""About \$[\d.]+ for a $estimate""").matches(lines[2]))
        }
        for (day in listOf(Prices.OFFER_ENDS, Prices.OFFER_ENDS.plusDays(1))) {
            for (planner in Engines.planners()) complete(planner.id, EngineCopy.speed(checkNotNull(LineProfile.find(planner.id)), day).lines(), "short task")
            for (job in Job.entries) for (model in job.models) for (speed in model.speeds)
                complete("$job ${model.id} $speed", EngineCopy.speed(job, model, speed, day).lines(), "deep question".takeIf { job == Job.RESEARCHER })
        }
    }

    @Test fun allModelsRegistered() {
        for (planner in Engines.planners()) assertEquals(planner, Engines.info(Part.BRAIN, planner.id))
        assertEquals(listOf(Part.EARS, Part.VOICE, Part.CONVERSATION, Part.BRAIN), Part.entries)
    }

    @Test fun registryUsesTheSharedFactoriesAndDoesNotAdvertiseMissingEngines() {
        assertEquals(OpenAiProfile.info("openai-astra-low"), Engines.info(Part.BRAIN, "openai-astra-low"))
        assertThrows(IllegalArgumentException::class.java) { Engines.choice("unknown") }
        Engines.choices().forEach { assertEquals(it, Engines.choice(it.id)) }
    }
    private val live = EngineChoice("live", "realtime", null, null, "remote")
    private val local = EngineChoice("local", "combined", "listen", "speak", "local")

    private fun describe(part: Part, id: String) = if (id == "remote")
        EngineInfo(part, id, "Remote", Runs.CLOUD, "Example", setOf(Sends.SCREEN), true)
    else EngineInfo(part, id, "Local", Runs.PHONE)

    @Test fun validatesBothPathsAndResolvesRepeatedIdsByRole() {
        val registry = EngineCatalog(listOf(live, local), ::describe)
        assertEquals(listOf(live, local), registry.choices())
        assertEquals(Part.BRAIN, registry.info(Part.BRAIN, "remote").part)
        assertThrows(IllegalArgumentException::class.java) { registry.choice("other") }
    }

    @Test fun missingOrMismatchedFactoryFailsBeforeUse() {
        val catalog = EngineCatalog(listOf(live)) { part, id ->
            describe(if (part == Part.BRAIN) Part.VOICE else part, id)
        }
        assertThrows(IllegalArgumentException::class.java) { catalog.choice(live.id) }
        assertThrows(IllegalArgumentException::class.java) {
            EngineCatalog(listOf(local, local), ::describe)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EngineCatalog(listOf(live.copy(voice = "extra")), ::describe).choices()
        }
    }

    @Test fun theFirstTryIsTheRecommendedLiveSetup() {
        val first = Engines.choice(Engines.FIRST_TRY)
        assertEquals(first, Engines.choices().first())
        assertEquals(EngineChoice.COMBINED, first.conversation)
    }

    @Test fun claudePlannersAreUsable() {
        for ((id, brain) in mapOf("combined-opus" to "claude-opus-low", "combined-sonnet" to "claude-sonnet-low")) {
            val choice = Engines.choice(id)
            assertEquals(brain, choice.brain)
            assertTrue(Engines.usable(choice))
        }
    }
}
