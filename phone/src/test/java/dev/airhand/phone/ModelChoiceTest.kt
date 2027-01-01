package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** Setup names every model there is: the planner, the researcher and the helper. */
class ModelChoiceTest {
    private val before = LocalDate.of(2026, 12, 25)
    private val after = LocalDate.of(2027, 3, 1)
    private val opus = ModelChoice(SearchModel.OPUS, ServiceTier.DEFAULT)

    @After fun reset() = ResearchSettings.use(Job.RESEARCHER.preselected, Job.HELPER.preselected)

    @Test fun whoeverHasChosenNothingGetsSolUltrafastForResearchAndFastForSmallJobs() {
        assertEquals(ModelChoice(SearchModel.SOL, ServiceTier.ULTRAFAST), Job.RESEARCHER.preselected)
        assertEquals(ModelChoice(SearchModel.SOL, ServiceTier.FAST), Job.HELPER.preselected)
        assertEquals(listOf("GPT-6.2 Sol", "Claude Opus 5.6"), Job.RESEARCHER.models.map { it.title })
        assertEquals(listOf("GPT-6.2 Sol"), Job.HELPER.models.map { it.title })
        // A name nobody knows any more is as good as none.
        assertEquals(Job.RESEARCHER.preselected, Job.RESEARCHER.choice("gone") { "gone" })
    }

    @Test fun moreWorkGetsMoreTimeWithinTheVoiceAndAccessClocks() {
        for (choice in listOf(Job.RESEARCHER.preselected, ModelChoice(SearchModel.SOL, ServiceTier.FAST), opus)) {
            val budgets = ResearchSettings.efforts.map { effort ->
                ResearchSettings.use(choice, Job.HELPER.preselected, effort)
                val quick = Act.AskLightResearcher("When?").engine
                val everyday = Act.AskDeepResearcher("Why?").engine
                val thorough = Act.AskDeepResearcher("Why?", thorough = true).engine
                assertTrue(quick.timeoutMs in 25_000L until STUCK_MS)
                assertTrue(everyday.timeoutMs >= if (choice == opus) 90_000L else 60_000L)
                assertTrue(thorough.timeoutMs in (everyday.timeoutMs + 1) until AccessWindow.LIFETIME)
                assertEquals(25_000L to 18_000, ResearchSettings.pictures.timeoutMs to ResearchSettings.pictures.readMs)
                listOf(quick, everyday, thorough).map {
                    assertEquals(it.timeoutMs, it.readMs.toLong())
                    assertEquals(if (it == quick) 0L else it.timeoutMs, it.againMs)
                    it.timeoutMs
                }
            }
            for ((lower, higher) in budgets.zipWithNext()) assertTrue(lower.zip(higher).all { (a, b) -> a < b })
        }
    }

    @Test fun oneChoiceChangesTheNextPacketForEitherResearcherAndLeavesTheHelperAlone() {
        val quick = Act.AskLightResearcher("How tall?")
        val deep = Act.AskDeepResearcher("Compare the heights.")
        val output = java.io.ByteArrayOutputStream()
        val permit = AccessWindow.agent({ 0L }) { true }
        try {
            for (plan in listOf(false, true)) for (choice in listOf(Job.RESEARCHER.preselected, opus)) {
                ChatGpt.on = plan
                for (effort in ResearchSettings.efforts) {
                    ResearchSettings.use(ChatGpt.running(choice), ChatGpt.running(Job.HELPER.preselected), effort)
                    for (step in listOf(quick, deep, deep.copy(thorough = true), Act.FindPictures("Trees"))) {
                        output.reset()
                        HostedSearch.Upload(step, null) { fail("No picture expected") }.writeTo(output, permit)
                        val packet = checkNotNull(EngineJson.read(output.toString("UTF-8")))
                        val slot = if (choice == opus && step !is Act.FindPictures) KeySlot.ANTHROPIC
                            else if (plan) KeySlot.CHATGPT else KeySlot.OPENAI
                        assertEquals(slot, step.engine.model.slot)
                        if (slot == KeySlot.CHATGPT) assertFalse("max_tool_calls" in packet)
                        assertEquals(mapOf("effort" to if (step is Act.FindPictures) "low" else effort),
                            packet[if (step.engine.model.slot == KeySlot.ANTHROPIC) "output_config" else "reasoning"])
                    }
                    assertEquals("low", ConversationSettings.SUMMARISER.effort)
                }
            }
        } finally { ChatGpt.on = false }
    }

    @Test fun theSearchLimitSurvivesTheSubscriptionAndBothKindsOfKey() {
        try {
            for (plan in listOf(false, true)) for (choice in listOf(Job.RESEARCHER.preselected, opus)) {
                ChatGpt.on = plan
                ResearchSettings.use(ChatGpt.running(choice), ChatGpt.running(Job.HELPER.preselected))
                for ((step, limit) in listOf(Act.AskLightResearcher("When?") to 1, Act.AskDeepResearcher("Why?") to 3,
                        Act.AskDeepResearcher("Why?", thorough = true) to 6)) {
                    val sent = checkNotNull(EngineJson.read(HostedSearch.request(step)))
                    val rules = (sent["instructions"] ?: sent["system"]) as String
                    if (limit == 1) {
                        assertTrue("At most one search." in rules)
                        assertTrue("one call for all queries" in rules)
                        assertTrue("Do not open pages" in rules)
                    } else {
                        val count = if (limit == 3) "three" else "six"
                        assertTrue("At most $count searches, start them together where they don't depend on each other." in rules)
                        assertTrue("several queries as one call" in rules)
                        assertTrue("Opening a page takes time and uses one of these calls." in rules)
                        assertTrue("Open only pages that can decide the answer." in rules)
                    }
                    when (step.engine.model.slot) {
                        KeySlot.ANTHROPIC -> assertEquals(limit, ((sent["tools"] as List<*>).first() as Map<*, *>)["max_uses"])
                        KeySlot.CHATGPT -> assertFalse("max_tool_calls" in sent)
                        else -> assertEquals(limit, sent["max_tool_calls"])
                    }
                }
            }
        } finally { ChatGpt.on = false }
    }

    @Test fun eachModelKeepsItsOwnSpeed() {
        val stored = mapOf(SearchModel.SOL.id to "fast", SearchModel.OPUS.id to "ultrafast")
        assertEquals(ServiceTier.FAST, Job.RESEARCHER.choice(SearchModel.SOL.id) { stored[it.id] }.speed)
        // Opus has one speed, whatever is stored.
        assertEquals(opus, Job.RESEARCHER.choice(SearchModel.OPUS.id) { stored[it.id] })
        // Claude is no helper.
        assertEquals(SearchModel.SOL, Job.HELPER.choice(SearchModel.OPUS.id) { null }.model)
    }

    @Test fun theResearchersSpeedCountsForDeepAndQuickQuestionsAndTheHelpersForPictures() {
        ResearchSettings.use(ModelChoice(SearchModel.SOL, ServiceTier.FAST), ModelChoice(SearchModel.SOL, ServiceTier.DEFAULT))
        fun sent(step: Act.Lookup) = checkNotNull(EngineJson.read(HostedSearch.request(step))).let { it["model"] to it["service_tier"] }
        assertEquals("gpt-6.2-sol" to "fast", sent(Act.AskDeepResearcher("Why?")))
        assertEquals("gpt-6.2-sol" to "fast", sent(Act.AskLightResearcher("How heavy?")))
        assertEquals("gpt-6.2-sol" to "default", sent(Act.FindPictures("A red kite")))
        // With Claude as the researcher, pictures stay with the helper.
        ResearchSettings.use(opus, Job.HELPER.preselected)
        assertEquals("claude-opus-5-6" to null, sent(Act.AskDeepResearcher("Why?")))
        assertEquals("claude-opus-5-6" to null, sent(Act.AskLightResearcher("How heavy?")))
        assertEquals("gpt-6.2-sol" to "fast", sent(Act.FindPictures("A red kite")))
        assertEquals(ResearchSettings.DEFAULT_EFFORT to ResearchSettings.DEFAULT_EFFORT, ResearchSettings.deepResearcher.effort to ResearchSettings.lightResearcher.effort)
        assertEquals("low", ResearchSettings.pictures.effort)
    }

    @Test fun bothSortersAskTheHelperAtLowEffort() {
        val helper = Job.HELPER.preselected
        for (request in listOf(LiveFollowUp.request(helper, "{}"), ChatFollowUp.request(helper, emptyList(), ChatItem("k", 0, ChatItem.Kind.TYPED, "And blue ones")))) {
            assertEquals("gpt-6.2-sol", request["model"])
            assertEquals(mapOf("effort" to "low"), request["reasoning"])
            assertEquals(Sol.MAX_OUTPUT, request["max_output_tokens"])
            assertNotNull(EngineJson.read(EngineJson.write(request)))
        }
    }

    @Test fun theListSaysWhatEachSpeedCosts() {
        fun research(speed: ServiceTier, day: LocalDate = before) = EngineCopy.speed(Job.RESEARCHER, SearchModel.SOL, speed, day)
        assertEquals("Ultrafast\n$6 in · $0.30 cached · $30 out\nAbout $0.37 for a deep question", research(ServiceTier.ULTRAFAST))
        assertEquals("Fast\n$4 in · $0.20 cached · $20 out\nAbout $0.26 for a deep question", research(ServiceTier.FAST))
        assertEquals("Regular\n$2 in · $0.10 cached · $10 out\nAbout $0.16 for a deep question", research(ServiceTier.DEFAULT))
        assertEquals("Regular\n$4 in · $0.20 cached · $20 out\nAbout $0.42 for a deep question", EngineCopy.speed(Job.RESEARCHER, SearchModel.OPUS, ServiceTier.DEFAULT, before))
        // Only the tokens become dearer, not the searches.
        assertEquals("About $0.69 for a deep question", research(ServiceTier.ULTRAFAST, after).lines().last())
        assertEquals("Fast\n$4 in · $0.20 cached · $20 out", EngineCopy.speed(Job.HELPER, SearchModel.SOL, ServiceTier.FAST, before))
        assertEquals("Prices per million tokens. If a speed is busy, SpokenHand uses the next slower, cheaper one. Ultrafast costs twice as much after February 28, 2027.",
            EngineCopy.speedNote(SearchModel.SOL.speeds, before))
        assertEquals("Prices per million tokens. This model has one speed.", EngineCopy.speedNote(SearchModel.OPUS.speeds, before))
        // The same model has the same name whoever it works for.
        for (profile in listOf(OpenAiProfile.SOL_LOW, ClaudeProfile.OPUS)) {
            val model = if (profile is ClaudeProfile) SearchModel.OPUS else SearchModel.SOL
            assertEquals(profile.model to profile.title, model.id to model.title)
        }
    }

    /** The one that chooses beside the planner. Who chose nothing keeps GPT-6 Luna. */
    @Test fun theDecisionModelIsLunaOrGemini() {
        assertEquals(listOf("OpenAI Decisions API" to "OpenAI", "Gemini Decision 2" to "Google"), QuickModel.entries.map { it.title to it.slot.provider })
        assertEquals(listOf("gpt-6-luna", "gemini-decision-2"), QuickModel.entries.map { it.id })
        for (old in listOf(null, "", "gone")) assertEquals(QuickModel.LUNA, QuickModel.stored(old))
        for (model in QuickModel.entries) assertEquals(model, QuickModel.stored(model.id))
        assertEquals("A very small AI that answers through the Decisions API of OpenAI or Google. It reads each request, the name of the open app and the names of your apps. In a call it reads your words as you speak. It picks the skills the planner needs " +
            "and recognizes simple requests, which your phone then does right away.", QuickChoice.ABOUT)
        assertEquals("Google receives your requests, in a call your words as you speak, the name of the open app and the names of your apps.", QuickChoice.receives(QuickModel.GEMINI))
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

    @Test fun aBusySpeedGivesWayToTheNextSlowerOneAndNeverToAnotherModel() {
        val deep = ResearchSettings.deepResearcher
        assertEquals(listOf(ServiceTier.ULTRAFAST, ServiceTier.FAST, ServiceTier.DEFAULT), generateSequence(deep) { it.slower() }.map { it.tier }.toList())
        assertTrue(generateSequence(deep) { it.slower() }.all { it.model == SearchModel.SOL })
        ResearchSettings.use(opus, Job.HELPER.preselected)
        assertNull(ResearchSettings.deepResearcher.slower())
        assertNull(ResearchSettings.lightResearcher.slower())
    }

    @Test fun aClaudeResearcherNeedsItsKeyAndIsNamed() {
        val choice = Engines.choice(Engines.FIRST_TRY)
        assertEquals(listOf(KeySlot.OPENAI), EngineCopy.slots(choice, SearchModel.SOL))
        assertEquals(listOf(KeySlot.OPENAI, KeySlot.ANTHROPIC), EngineCopy.slots(choice, SearchModel.OPUS))
        assertEquals("OpenAI", EngineCopy.recipients(choice, SearchModel.SOL))
        assertEquals("OpenAI and Anthropic", EngineCopy.recipients(choice, SearchModel.OPUS))
        assertEquals("Anthropic", EngineCopy.recipients(Engines.choice(Engines.FIRST_TRY, "claude-opus-low"), SearchModel.OPUS))
        // A call does not start without it, and says which one is missing.
        ResearchSettings.use(opus, Job.HELPER.preselected)
        assertEquals("Save your Anthropic key in Setup › AI Models.",
            liveSetupIssue(controls = true, mic = true, mode = Engines.FIRST_TRY, share = true) { it == KeySlot.OPENAI })
        assertNull(liveSetupIssue(controls = true, mic = true, mode = Engines.FIRST_TRY, share = true) { true })
    }
}
