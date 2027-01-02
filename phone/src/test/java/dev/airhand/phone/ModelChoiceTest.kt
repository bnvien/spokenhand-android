package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** Setup names every model there is: the planner and the helper. */
class ModelChoiceTest {
    private val before = LocalDate.of(2026, 12, 25)
    @Test fun oldOptionsAreRemovedAndHelperSpeedSurvives() {
        val old = listOf("researcher_model", "researcher_effort", "researcher_speed_gpt-6.2-sol", "researcher_speed_claude-opus-5-6", "helper_model")
        assertTrue(old.all(Helper::obsolete))
        assertFalse(Helper.obsolete(Helper.SPEED_KEY))
        assertEquals("helper_speed_gpt-6.2-sol", Helper.SPEED_KEY)
        assertEquals(Helper(), Helper.chosen(null, false))
        assertEquals(Helper(), Helper.chosen("gone", false))
        assertEquals(Helper(ServiceTier.DEFAULT, KeySlot.CHATGPT), Helper.chosen("default", true))
    }

    @Test fun bothSortersAskTheHelperAtLowEffort() {
        val helper = Helper()
        for (request in listOf(LiveFollowUp.request(helper, "{}"), ChatFollowUp.request(helper, emptyList(), ChatItem("k", 0, ChatItem.Kind.TYPED, "And blue ones")))) {
            assertEquals("gpt-6.2-sol", request["model"])
            assertEquals(mapOf("effort" to "low"), request["reasoning"])
            assertEquals(Sol.MAX_OUTPUT, request["max_output_tokens"])
            assertNotNull(EngineJson.read(EngineJson.write(request)))
        }
    }

    @Test fun theListSaysWhatEachSpeedCosts() {
        assertEquals("Fast\n$4 in · $0.20 cached · $20 out", EngineCopy.helperSpeed(ServiceTier.FAST, before))
        assertEquals("Prices per million tokens. If a speed is busy, SpokenHand uses the next slower, cheaper one. Ultrafast costs twice as much after February 28, 2027.",
            EngineCopy.speedNote(ServiceTier.entries, before))
        assertEquals("Prices per million tokens. This model has one speed.", EngineCopy.speedNote(listOf(ServiceTier.DEFAULT), before))
    }

    /** The one that chooses beside the planner. Who chose nothing keeps GPT-6 Luna. */
    @Test fun theDecisionModelIsLunaOrGemini() {
        assertEquals(listOf("OpenAI Decisions API" to "OpenAI", "Gemini Decision 2" to "Google"), QuickModel.entries.map { it.title to it.slot.provider })
        assertEquals(listOf("gpt-6-luna", "gemini-decision-2"), QuickModel.entries.map { it.id })
        for (old in listOf(null, "", "gone")) assertEquals(QuickModel.LUNA, QuickModel.stored(old))
        for (model in QuickModel.entries) assertEquals(model, QuickModel.stored(model.id))
        assertEquals("A very small AI that answers through the Decisions API of OpenAI or Google. It reads each request, the name of the open app and the names of your apps. In a call it reads your words as you speak. It picks the skills the planner needs " +
            "and recognizes simple requests, which your phone then does right away. " +
            "In a language other than English it also reads whom a message, call or purchase is for, what the voice asks you about it, with the words of your message, and what you answer.", QuickChoice.ABOUT)
        assertEquals("Google receives your requests, in a call your words as you speak, the name of the open app and the names of your apps, and in a language other than English whom a final action is for and what you and the voice say about it, also the words of your message.", QuickChoice.receives(QuickModel.GEMINI))
    }

    @Test fun aKeyThatGoogleRefusesIsToldFromAQuestionItRefuses() {
        val none = mapOf("code" to 400, "status" to "INVALID_ARGUMENT", "details" to """[{"reason":"API_KEY_INVALID"}]""")
        for ((status, error) in listOf(400 to none, 401 to null, 403 to null)) {
            val refusal = OpenAI.googleRefusal(status, error)
            assertEquals("$status", "Google declined this key. Check it in Setup." to FeedbackKind.SETUP, refusal.explanation to refusal.kind)
        }
        for (status in listOf(400, 404, 500, 503)) assertNotEquals("$status", FeedbackKind.SETUP, OpenAI.googleRefusal(status, mapOf("details" to "[]")).kind)
        assertEquals(FeedbackKind.LIMIT, OpenAI.googleRefusal(429, null).kind)
    }

    @Test fun onlyThePlannerGetsTheScreen() {
        val choice = Engines.choice(Engines.FIRST_TRY)
        assertEquals(listOf(KeySlot.OPENAI), EngineCopy.slots(choice))
        assertEquals("OpenAI", EngineCopy.recipient(choice))
        val claude = Engines.choice(Engines.FIRST_TRY, "claude-opus-low")
        assertEquals(listOf(KeySlot.OPENAI, KeySlot.ANTHROPIC), EngineCopy.slots(claude))
        assertEquals("Anthropic", EngineCopy.recipient(claude))
    }
}
