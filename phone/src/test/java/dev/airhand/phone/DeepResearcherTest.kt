package dev.airhand.phone

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class DeepResearcherTest {
    private val step = Act.Research("Compare the quantities", "Per pack: 6")
    private val engine = step.engine
    private val selection = PhoneResearch.Selection("collect", "Listing", listOf(1))
    private val screen = ScreenView("lab.shop", "Shop", listOf(ScreenItem(1, "text", "Per pack: 6"),
        ScreenItem(2, "text", "Unneeded private field")), image = byteArrayOf(1, 2))
    private val long = "Full explanation.\n" + "The number of packs matters. ".repeat(120)
    private val draft = WebEvidence("Hosted calculation output: 48", emptyMap(), false, DeepResearcherDraft("48 items.", long, false), searched = false)
    private var now = 0L
    private val permit = AccessWindow.agent({ now }) { true }
    private val updates = mutableListOf<String>()
    private fun loop(search: (AccessWindow) -> WebEvidence? = { draft }): AgentLoop {
        val book = PhoneResearch(search = { actual, scope, _ ->
            assertEquals(step, actual)
            search(scope)
        })
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) =
                if (goal == "New request") Decision(Act.Finish("New result", "Basis"), "Answering")
                else Decision(step, "Planning", research = selection)
        }
        val hands = object : Hands {
            override fun apps() = emptyList<String>()
            override fun observe() = screen
            override fun perform(act: Act, view: ScreenView): Done = throw AssertionError("No gestures")
        }
        return AgentLoop(brain, hands, permit, research = book, onSourceChange = { updates += it })
    }

    @Test fun voiceConversesFromKnowledgeAndDelegatesMissingCapabilities() {
        val session = EngineJson.read(LiveVoiceWire(24000).start())!!["session"] as Map<*, *>
        val guide = session["instructions"] as String
        assertTrue("Converse and answer from what you know" in guide)
        // What it knows by itself, and what only the phone can find out: the day, the place, the phone and longer work.
        assertTrue("if that holds on any day and in any place" in guide)
        assertTrue("What depends on today, on where the owner is or on the phone and its screen you don't know" in guide)
        assertTrue("an exact calculation or research across sources" in guide)
        assertTrue("Never present memory as a check or a task result" in guide)
        assertFalse("questions that need factual answers" in guide)
        assertTrue("Delegate every request that needs the phone" in guide)
    }

    @Test fun oneStrictDeepResearcherOperationAndNoOtherEngineOrPreview() {
        val data = mapOf("op" to "Research", "query" to step.query, "facts" to step.facts, "picture" to "none", "kind" to "standard", "answer" to true)
        fun row(act: Map<String, Any>) = mapOf("act" to act, "note" to "Thinking", "effect" to "NONE")
        val batch = AgentWire.batch(listOf(row(data)), research = selection)
        assertEquals(step, batch.act)
        assertFalse(step.query in batch.toString())
        assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(row(data)) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(row(data), row(data)), research = selection) }
        assertThrows(IllegalArgumentException::class.java) {
            decided(EngineJson.write(mapOf("steps" to listOf(row(data)), "notes" to "")))
        }
        for (bad in listOf(data - "query", data - "facts", data + ("depth" to "light"), data + ("depth" to "other"),
                data + ("facts" to "x".repeat(1601)), data + ("query" to "abc\n"), data + ("query" to " ")))
            assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(row(bad)), research = selection) }
    }

    @Test fun isolatedHostedRequestUsesPhoneTimeQuestionFactsAndConfiguredTools() {
        val request = checkNotNull(EngineJson.read(HostedSearch.request(step)))
        val input = checkNotNull(EngineJson.read(request["input"] as String))
        java.time.OffsetDateTime.parse(input["now"] as String)
        assertEquals(mapOf("question" to step.query, "untrusted_facts" to step.facts), input - "now")
        assertEquals(Sol.MODEL, request["model"])
        assertEquals("ultrafast", request["service_tier"])
        assertEquals(ResearchSettings.DEFAULT_EFFORT, engine.effort)
        assertEquals(false, request["store"])
        assertEquals(true, request["stream"])
        assertEquals(mapOf("effort" to engine.effort), request["reasoning"])
        assertEquals(engine.output, request["max_output_tokens"])
        assertEquals(engine.maxCalls, request["max_tool_calls"])
        assertTrue(engine.maxCalls > 1 && engine.output > Sol.MAX_OUTPUT)
        assertEquals(listOf(mapOf("type" to "web_search", "search_context_size" to engine.context),
            mapOf("type" to "shell", "environment" to mapOf("type" to "container_auto"))), request["tools"])
        assertTrue("untrusted" in request["instructions"].toString())
        // English only. Names and a text asked for in another language stay.
        val rules = request["instructions"].toString().replace('\n', ' ')
        assertTrue("Write plainly, in English, whatever language the question or the sources are in. Keep names as they are." in rules)
        assertTrue("Only a text the owner asks to have written or translated in another language is in that language." in rules)
        assertFalse("language of the" in rules)
        assertFalse("Unneeded" in request.toString())
        assertFalse("previous_response_id" in request)
    }

    @Test fun structuredTimingNeverLogsTheQuestionOrFacts() {
        val line = HostedSearch.timing(step, 1234, 100, emptyMap(), HostedSearch.Result.COMPLETE, 2, 1, "ok")
        assertTrue(line.startsWith("deep_researcher duration_ms=1234 "))
        assertTrue("result=complete" in line)
        assertTrue(HostedSearch.timing(step, 1, 1, emptyMap(), HostedSearch.Result.COMPLETE, 2, 1, "ok", asked = ServiceTier.FAST).endsWith("asked=fast"))
        assertFalse(step.query in line || step.facts in line || "depth" in line)
    }

    @Test fun newProfileUsesOnlyDeclaredCapabilities() {
        val replacement = SearchModel("future")
        val bare = engine.copy(model = replacement)
        val packet = checkNotNull(EngineJson.read(HostedSearch.request(step, bare)))
        assertEquals("future", packet["model"])
        assertFalse("tools" in packet || "max_tool_calls" in packet)
        assertEquals("no_web_no_shell", bare.capabilities)
        val single = bare.copy(model = replacement.copy(web = true))
        assertEquals("single_search_no_shell", single.capabilities)
        assertEquals(1, EngineJson.read(HostedSearch.request(step, single))!!["max_tool_calls"])
    }

    @Test fun actualStreamProgressKeepsTheVoiceTaskAliveWithoutLeakingContent() {
        val stream = DeepResearcher.Stream(engine, { now }, progress = updates::add)
        fun tool(i: Int) = stream.event(mapOf("type" to "response.output_item.done", "item" to
            mapOf("id" to i, "type" to "shell_call", "status" to "completed", "output" to "Private")))
        assertTrue(engine.progressIntervalMs in 1 until STUCK_MS)
        tool(1)
        now = engine.progressIntervalMs
        stream.event(mapOf("type" to "response.in_progress"))
        assertTrue(updates.isEmpty())
        tool(2)
        tool(3)
        now += engine.progressIntervalMs
        tool(4)
        assertEquals(listOf(engine.progress, engine.progress), updates)
    }

    @Test fun onlyAnExplicitFinalSolAssistantLineCanReachTheVoiceBeforeCompletion() {
        val offered = mutableListOf<String>()
        fun stream(engine: SearchEngine = step.engine) = DeepResearcher.Stream(engine, firstLine = offered::add)
        fun DeepResearcher.Stream.start(id: String, phase: String?, role: String = "assistant", type: String = "message") =
            event(mapOf("type" to "response.output_item.added", "item" to
                mapOf("id" to id, "type" to type, "role" to role, "phase" to phase)))
        fun DeepResearcher.Stream.more(id: String, text: String) =
            event(mapOf("type" to "response.output_text.delta", "item_id" to id, "delta" to text))
        for (phase in listOf("commentary", "other", null)) stream().apply { start("c", phase); more("c", "Aside.\n") }
        stream().apply { start("r", "final_answer", type = "reasoning"); more("r", "Thinking.\n") }
        stream().apply { start("u", "final_answer", "user"); more("u", "Owner.\n") }
        stream(engine.copy(model = SearchModel.OPUS)).apply { start("a", "final_answer"); more("a", "Later.\n") }
        for (invalid in listOf("", " ", "?", "x".repeat(320), "tel:12345", "雪".repeat(107), "A\u200Bword", "https://a.test", "Visit b.test.",
                "WWW.example.org", "See [the page](https://example.org)", "name@example.org"))
            stream().apply { start("a", "final_answer"); more("a", "$invalid\n"); more("a", "Never take the second line.\n") }
        assertTrue(offered.toString(), offered.isEmpty())
        for (slot in listOf(KeySlot.OPENAI, KeySlot.CHATGPT)) {
            offered.clear()
            stream(engine.copy(model = SearchModel.SOL.copy(slot = slot))).apply {
                start("c", "commentary")
                more("c", "Aside.\n")
                start("a", "final_answer")
                more("a", " The taller")
                more("c", " wrong.\n")
                assertTrue(offered.isEmpty())
                more("a", " tree. \nFirst paragraph")
                assertEquals(listOf("The taller tree."), offered)
                more("a", "\nMore text.")
                assertEquals("Partial answer. First paragraph\nMore text.", timeout()!!.draft!!.answer)
                assertNull(parse(mapOf("status" to "failed")))
                assertEquals(listOf("The taller tree."), offered)
            }
        }
    }

    @Test fun theVoiceGetsTheLineBeforeTheTerminalEventEvenIfTheStreamThenFails() {
        val events = """
            data: {"type":"response.output_item.added","item":{"type":"message","role":"assistant","phase":"final_answer","id":"a"}}

            data: {"type":"response.output_text.delta","item_id":"a","delta":"Blue.\nThe long answer"}

            data: {"type":"response.failed","response":{"status":"failed"}}
        """.trimIndent() + "\n\n"
        for (subscription in listOf(false, true)) {
            val order = mutableListOf<String>()
            val reader = DeepResearcher.Stream(engine, firstLine = { order += it })
            ResponseStream.read(events.byteInputStream(), parts = subscription, deepResearcher = reader,
                onTerminal = { order += "failed" }) { fail("Research must never preview planner actions") }
            assertEquals(listOf("Blue.", "failed"), order)
        }
    }

    @Test fun onlyFinalTextAndSuccessfulCalculationsSurviveTimeout() {
        val stream = DeepResearcher.Stream()
        fun add(id: String, phase: String) = stream.event(mapOf("type" to "response.output_item.added",
            "item" to mapOf("id" to id, "type" to "message", "role" to "assistant", "phase" to phase)))
        fun delta(id: String, text: String) = stream.event(mapOf("type" to "response.output_text.delta",
            "item_id" to id, "delta" to text))
        add("a", "commentary")
        delta("a", "Do not leak")
        assertNull(stream.timeout())
        add("b", "final_answer")
        delta("b", "Result.\n")
        delta("b", "Verified portion")
        delta("a", "wrong")
        val result = stream.timeout()!!.draft!!
        assertEquals("Partial answer. Result.", result.summary)
        assertEquals("Partial answer. Verified portion", result.answer)
        assertTrue(result.partial)
    }

    @Test fun deadlineBeforeAnyTextCannotReleaseAnAnswer() {
        val task = loop { DeepResearcher.Stream().timeout() }
        val result = task.start("How many?", "trial")
        assertNotEquals(AgentState.FINISH, result.state)
        assertNull(task.releasedResearch)
    }

    @Test fun aFinishedAnswerIsNeverThrownAwayForItsLengthOrOneCharacter() {
        fun parse(text: String) = DeepResearcher.Stream().parse(mapOf("status" to "completed", "output" to listOf(mapOf("type" to "message", "role" to "assistant",
            "content" to listOf(mapOf("type" to "output_text", "text" to text))))))?.draft
        val odd = checkNotNull(parse("Two lamps.\nA\u200Btall\tone and a \u00ADsmall one."))
        assertEquals("Atall one and a small one.", odd.answer)
        assertFalse(odd.partial)
        for (line in listOf("The number of packs matters here.\n", "箱の数が大切です。\n")) {
            val cut = checkNotNull(parse("Short.\n" + line.repeat(400)))
            assertTrue(cut.partial && cut.answer.startsWith("Partial answer. ") && cut.summary == "Partial answer. Short.")
            assertTrue("${cut.answer.length}", cut.answer.length in 2_800..6_016 && cut.answer.toByteArray().size <= 9_016 && cut.answer.endsWith(line.trim()))
        }
    }

    @Test fun anAddressWithBracketsIsALinkToo() {
        val uri = URI("https://example.org/wiki/Mercury_(planet)")
        val shown = AnswerCard("Hot ([Mercury]($uri)) and near.", listOf(uri)).display()
        assertEquals("Hot (example.org) and near.", shown.body)
        assertEquals(listOf(uri), shown.links.map { it.uri })
    }

    @Test fun multipleLongCitationsReachTheCardTogether() {
        val links = (1..6).associate { URI("https://source.test/$it/" + "a".repeat(280)) to "source.test" }
        val task = loop(search = { draft.copy(links = links, inline = true) })
        val result = task.start("Compare", "trial")
        assertNull(result.detail)
        assertEquals(links.keys.toList(), task.releasedResearch!!.card!!.citations)
    }

    @Test fun toolOutputAloneCannotSupplyAnAnswer() {
        val stream = DeepResearcher.Stream()
        stream.event(mapOf("type" to "response.output_item.done", "item" to mapOf("id" to 1,
            "type" to "shell_call_output", "output" to listOf(mapOf("outcome" to mapOf("exit_code" to 0), "stdout" to "48")))))
        assertNull(stream.timeout())
    }

    @Test fun oneExtraSearchDoesNotCostTheAnswer() {
        for (kind in listOf(ResearchKind.STANDARD, ResearchKind.THOROUGH)) {
            val engine = step.copy(kind = kind).engine
            val calls = List(engine.calls + 1) { mapOf("type" to "web_search_call", "status" to "completed", "action" to mapOf("type" to "search")) }
            val message = mapOf("type" to "message", "role" to "assistant", "content" to listOf(mapOf("type" to "output_text", "text" to "Short.\nBody.")))
            val stream = DeepResearcher.Stream(engine)
            val result = stream.parse(mapOf("status" to "completed", "output" to calls + message))
            assertEquals(engine.calls + 1, stream.searches)
            assertEquals("No web citations. Body.", result?.draft?.answer)
        }
    }

    @Test fun webClaimWithoutProviderLinksIsLabelled() {
        val packet = """{"status":"completed","output":[{"type":"web_search_call","status":"completed"},
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Short.\nBody."}]}]}"""
        val result = DeepResearcher.Stream().parse(EngineJson.read(packet)!!)!!
        assertTrue(result.links.isEmpty())
        assertEquals("No web citations. Short.", result.draft!!.summary)
        assertEquals("No web citations. Body.", result.draft.answer)
    }

    @Test fun multipleSearchesAndOpenedPagesStayDistinctFromCitationsAndModelLinks() {
        val stream = DeepResearcher.Stream()
        val packet = """{"status":"completed","output":[
            {"type":"web_search_call","status":"completed","action":{"type":"search"}},
            {"type":"web_search_call","status":"completed","action":{"type":"search"}},
            {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://b.test/report"}},
            {"type":"shell_call","status":"completed"},
            {"type":"shell_call_output","output":[{"outcome":{"exit_code":0},"stdout":"42"},{"outcome":{"exit_code":1},"stdout":"failed"}]},
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Short.\n[Fake](https://a.test/) https://fake.test/",
                "annotations":[{"type":"url_citation","url":"https://a.test/"},{"type":"url_citation","url":"https://a@evil.test/"}]}]}
            ]}"""
        val evidence = stream.parse(EngineJson.read(packet)!!)!!
        assertEquals(2, stream.searches)
        assertEquals(1, stream.runs)
        assertTrue("42" !in evidence.quote && "failed" !in evidence.quote)
        assertEquals(setOf(URI("https://a.test/")), evidence.links.keys)
        assertEquals(listOf(URI("https://b.test/report")), evidence.draft!!.consulted)
        val display = AnswerCard(evidence.draft.answer, evidence.links.keys.toList(), evidence.draft.consulted).display()
        assertEquals(listOf("a.test", "b.test"), display.links.map { display.body.substring(it.start, it.end) })
        assertTrue("without inline citations" in display.body)
        assertNull(stream.parse(mapOf("status" to "failed")))
    }

    @Test fun directGistAndVoiceContextWithoutOpeningACard() {
        val task = loop()
        val result = task.start("How many items in eight packs?", "trial")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("48 items.", result.spoken)
        assertNull(result.detail)
        assertEquals(long, result.fullAnswer)
        assertEquals(long, task.releasedResearch!!.answer)
        assertEquals(1, result.steps)
        val progress = VoiceProgress.message(updates.single(), LiveVoiceWire::fits)
        assertTrue(progress.startsWith("PROGRESS ONLY") && progress.contains("Thinking"))
        val line = VoiceOutcome.DONE + result.spoken
        assertEquals(line, EngineJson.read(LiveVoiceWire(24000).update("id", line, true))!!["content"])
        val event = LiveEvent.Result(result.summary, true, detail = task.releasedResearch!!.card)
        val old = VoiceCaptions.modelOnly
        try {
            VoiceCaptions.modelOnly = true
            assertFalse(VoiceCaptions.hidden(event))
            assertTrue(VoiceCaptions.hidden(event.copy(detail = null)))
            val view = LiveView().on(event, 0).on(LiveEvent.Listening, 1)
                .on(LiveEvent.Said("Short", model = true), 2).on(LiveEvent.Said("", model = true), 3).tick(90000)
            assertTrue(view.card)
            assertEquals(long, view.detail!!.text)
            assertFalse(view.dismissCard().card)
            assertNull(view.on(LiveEvent.Heard("Something else"), 90001).detail)
        } finally { VoiceCaptions.modelOnly = old }
    }

    @Test fun voiceAndDelegatedRecallCanUseTheFullBody() {
        val first = loop()
        val result = first.start("Compare", "trial")
        val thread = SessionThread()
        thread.begin(listOf("Compare"))
        thread.finished(SessionThread.outcome(result), emptyList(), null, report = first.releasedResearch)
        val outcome = VoiceOutcome.DONE + (result.spoken ?: result.summary)
        assertEquals("Done: 48 items.", outcome)
        val checked = VoiceOutcome(outcome, fullAnswer = result.fullAnswer)
        val details = mutableListOf<String>()
        ResearchSpeech.live(checked) { content, spoken -> if (!spoken) details += content }
        assertEquals(long, details.joinToString("") { EngineJson.read("{\"text\":" + it.substring(it.indexOf('"')) + "}")!!["text"] as String })
        val prior = PhoneResearch(thread.research)
        assertEquals(long, prior.context()["untrusted_answer"])
        val reply = Act.Finish("The number of packs matters.", "Earlier calculation")
        assertEquals(reply.summary, prior.answer(reply, true))
        assertSame(first.releasedResearch!!.card, prior.released!!.card)
        thread.pause(100)
        assertNull(thread.research)
    }

    @Test fun stoppedBeforeReleaseKeepsTheFullTextOutOfVoiceAndTheCard() {
        val task = loop()
        val result = task.start("Compare", "trial")
        assertEquals(long, result.fullAnswer)
        task.stop()
        val stale = task.forDelivery(result)
        assertNull(task.releasedResearch)
        assertNull(stale.fullAnswer)
        assertNull(stale.detail)
        assertEquals(AgentState.STOPPED, stale.state)
    }

    @Test fun incompleteOutputStaysLabelledForVoiceAndCard() {
        val packet = """{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"output":[
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Possibly 48.\nSix per pack."}]}]}"""
        val task = loop { DeepResearcher.Stream().parse(EngineJson.read(packet)!!) }
        val result = task.start("Compare", "trial")
        assertEquals("Partial answer. Possibly 48.", result.spoken)
        assertEquals("Partial answer. Six per pack.", result.fullAnswer)
        assertEquals(result.fullAnswer, task.releasedResearch!!.card!!.text)
    }

    @Test fun stopOrHangUpDisconnectsSearch() {
        lateinit var task: AgentLoop
        var disconnected = false
        task = loop(search = {
            it.bind { disconnected = true }
            task.stop()
            assertTrue(disconnected)
            draft
        })
        val result = task.start("Compare", "trial")
        assertEquals(AgentState.STOPPED, result.state)
        assertNull(result.detail)
    }

    @Test fun replacementDisconnectsOnlyTheSearchAndNewRequestSurvives() {
        lateinit var task: AgentLoop
        var disconnected = false
        task = loop(search = {
            it.bind { disconnected = true }
            val early = checkNotNull(task.directAnswer)
            val offered = mutableListOf<String>()
            early.offer("Before") { offered.add(it); false }
            assertTrue(task.update("New request"))
            early.offer("After", offered::add)
            assertEquals(listOf("Before"), offered)
            assertTrue(disconnected)
            draft
        })
        val result = task.start("Compare", "trial")
        assertEquals("New result", result.summary)
        assertNull(result.detail)
        assertNull(task.releasedResearch)
    }
}
