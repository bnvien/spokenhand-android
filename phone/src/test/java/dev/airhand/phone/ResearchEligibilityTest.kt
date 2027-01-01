package dev.airhand.phone

import java.io.File
import java.net.URI
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** PhoneService's request wiring, with a cloud profile and offline transports. Never set PhoneService.testBrain,
 * which intentionally disables research. Only synthetic data crosses the planner and search boundaries. */
class ResearchEligibilityTest {
    @get:Rule val folder = TemporaryFolder()
    private val contact = SavedContact("synthetic-lookup", "Iris Vale", "+12025550132")
    private var matches: List<SavedContact>? = listOf(contact)
    private val seal = object : Sealer, RecordSeal {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private val book by lazy { PersonalMemory(File(folder.root, "facts"), seal, { true }) { matches } }
    private val recorder by lazy {
        SessionRecorder(folder.newFolder(), seal, { true }, "test", background = { it() })
    }
    private val question = "How long is a day on Mars?"
    private val query = "Mars solar day duration"
    private val collect = PhoneResearch.Selection("collect", "", emptyList())
    private val result = "A sol lasts about 24 hours and 40 minutes."
    private val screen = ScreenView("lab.reader", "Reader", listOf(ScreenItem(1, "text", "Private screen marker")))
    private fun save() = book.remember(PersonalFact("mom", contact.name, contact))

    private fun lookup(deep: Boolean, words: String = query, facts: String = ""): Decision {
        val act = if (deep) mapOf("op" to "AskDeepResearcher", "query" to words, "facts" to facts)
            else mapOf("op" to "AskLightResearcher", "query" to words)
        return AgentWire.batch(listOf(mapOf("note" to "Checking", "effect" to "NONE", "act" to act)), research = collect)
    }

    private inner class Trial(val memory: SessionMemory = SessionMemory()) : Hands {
        val inputs = mutableListOf<Map<String, Any?>>()
        val searches = mutableListOf<Map<String, Any?>>()
        val approval = LiveApproval()
        lateinit var context: AgentContext
        var view = screen
        var opens = 0
        val reviews = mutableListOf<List<String>>()
        override fun apps() = listOf("Reader")
        override fun observe() = view
        override fun perform(act: Act, view: ScreenView): Done = throw AssertionError("Unexpected action")
        override fun openPersonalChat(contact: SavedContact, current: () -> Boolean): PersonalChat? {
            assertTrue(current())
            assertEquals(this@ResearchEligibilityTest.contact, contact)
            opens++
            return null // No device. Even a failed launch must leave no session record.
        }

        fun start(words: String, scripted: Boolean = false, supplied: MemoryTurn.Use? = null,
                  decide: (Int) -> Decision): AgentResult {
            val cloud = object : Brain {
                override val info = OpenAiProfile.SOL_LOW.describe(Part.BRAIN)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision {
                    inputs += checkNotNull(EngineJson.read(asked(goal, "now", view, history, apps)))
                    return decide(inputs.size)
                }
            }
            approval.input(words, false, false)
            approval.personal = supplied
            context = AgentContext(words, cloud, approval, book, supplied, memory.thread, scripted)
            assertTrue(context.bind(null))
            val capture = checkNotNull(recorder.begin(emptyMap(), words, context.privateRequest))
            val planner = RecordingBrain(context.planner(memory.actions, recorder, capture), capture)
            val research = context.research { step, scope, picture ->
                assertTrue(scope.active())
                assertNull(picture)
                searches += checkNotNull(EngineJson.read(HostedSearch.request(step)))
                if (step is Act.AskDeepResearcher) WebEvidence(result, emptyMap(), false,
                    DeepResearcherDraft(result, result, false))
                else WebEvidence(result, mapOf(URI("https://example.org/mars") to "Observatory"))
            }
            val loop = AgentLoop(planner, this, AccessWindow.agent({ 0L }) { true }, approval, actions = memory.actions, research = research, thread = context::text, onAct = memory.thread::step)
            memory.thread.begin(listOf(words))
            val answer = loop.start(words, "run")
            recorder.close(capture, answer.state.name, answer.summary)
            context.finish(memory, answer, view, loop.releasedResearch)
            return answer
        }

        fun publicQuestion(deep: Boolean, words: String = question, supplied: MemoryTurn.Use? = null) {
            val answer = start(words, supplied = supplied) {
                if (it == 1) lookup(deep) else Decision(Act.Finish(result, "Observatory"), "Answering", research = collect)
            }
            assertEquals(AgentState.FINISH, answer.state)
            assertEquals(result, answer.summary)
            assertFalse(context.privateRequest)
            assertTrue(reviews.isEmpty())
            assertEquals(if (deep) 1 else 2, inputs.size)
            // What was found goes back to the planner; a deep answer ends the request itself.
            if (!deep) assertNotNull(inputs.last()["research"])
            assertTrue(memory.thread.text()!!.levels.first().contains(words))
            assertNotNull(memory.thread.research)
            val sent = searches.single()
            val common = setOf("model", "service_tier", "store", "reasoning", "max_output_tokens", "tools",
                "max_tool_calls", "include", "instructions", "input")
            assertEquals(common + (if (deep) "stream" else "tool_choice"), sent.keys)
            if (deep) {
                val input = checkNotNull(EngineJson.read(sent["input"] as String))
                java.time.OffsetDateTime.parse(input["now"] as String)
                assertEquals(mapOf("question" to query, "untrusted_facts" to ""), input - "now")
            } else assertEquals(query, sent["input"])
            for (value in listOf(contact.name, contact.lookup, contact.number, "Private screen marker", "Prior marker", "Hidden note"))
                assertFalse(value in sent.toString())
        }
    }

    private fun prior() = SessionMemory().apply {
        thread.begin(listOf("Prior marker"))
        thread.finished("Earlier result", emptyList(), null, ResearchRecord("Earlier report"))
    }

    @Test fun bothResearchersGetTheSamePublicInputsWithZeroAndOneVerifiedPerson() {
        val instructions = LineWire.instructions
        assertTrue("query is only the public question" in instructions)
        assertTrue("No private facts unless the request needs them, never credentials." in instructions)
        val schema = LineWire.schema.toString()
        assertTrue("AskLightResearcher" in schema && "AskDeepResearcher" in schema)
        book.remember(PersonalFact("instruction", "Hidden note"))
        for (saved in listOf(false, true)) {
            if (saved) save()
            for (deep in listOf(false, true)) {
                val trial = Trial(prior())
                trial.publicQuestion(deep)
                val first = trial.inputs.first()
                val goal = first["goal"] as String
                assertEquals(saved, "f1: mom = Iris Vale (contact)" in goal)
                assertEquals(saved, trial.approval.personal != null)
                assertTrue("Hidden note" in goal)
                assertFalse(contact.number in goal || contact.lookup in goal)
                assertTrue("Prior marker" in first["untrusted_thread"].toString())
                assertEquals("Earlier report", (first["research"] as Map<*, *>)["untrusted_answer"])
            }
        }
        assertEquals(4, recorder.ids().size)
    }

    @Test fun citationIsPrivateEvenOnFailureAndAnUnrelatedNextQuestionStillWorks() {
        save()
        val trial = Trial(prior())
        trial.view = ScreenView(UiFrame.MESSAGES, "Messages",
            listOf(ScreenItem(1, "row", contact.name, tappable = true)))
        val personal = "Text my mom about tomorrow"
        trial.start(personal) {
            if (it == 1) Decision(Act.Tap(1), "Opening chat", cite = Cite("f1", true))
            else Decision(Act.GiveUp("Chat unavailable"), "Stopping")
        }
        assertEquals(1, trial.opens)
        assertEquals(contact, trial.approval.personal?.cited?.person)
        assertTrue(trial.context.privateRequest)
        assertTrue(trial.searches.isEmpty())
        assertTrue(recorder.ids().isEmpty())
        assertNull(recorder.current)
        assertNull(trial.memory.thread.research)
        val next = Trial(trial.memory)
        next.publicQuestion(true)
        assertFalse(personal in next.inputs.first().toString())
        assertEquals(1, recorder.ids().size)
    }

    @Test fun privateVoiceTurnAndLateReplyLeaveOnlyTimingAndTheNextPublicRun() {
        save()
        val mirror = mutableMapOf<String, String>()
        recorder.mirror = object : ExportShelf {
            override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String {
                check(permitted())
                mirror[name] = String(bytes)
                return name
            }
            override fun mine() = emptyList<Shelved>()
            override fun delete(item: Shelved) = error("unexpected")
        }
        recorder.copies.enable(1)
        // PhoneApp's wiring: saved people's names are masked in the voice timeline's words.
        recorder.savedNames = { book.people().flatMap { listOfNotNull(it.value, it.person?.name, it.person?.number) } }
        val personal = "Text my mom ${contact.name} about tomorrow"
        val reply = "I couldn't reach ${contact.name}"
        val agent = object : VoiceAgent {
            override val id = VoiceAgents.LIVE_2
            override fun start(host: VoiceAgentHost) = Unit
            override fun close() = Unit
        }
        val trial = Trial()
        lateinit var session: VoiceSession
        val host = object : SessionHost {
            override val approval = LiveApproval()
            var turn = ""
            override fun advance(turn: Long, run: String) { this.turn = run }
            override fun begin(words: String): Boolean {
                session.privateRun(turn, "isolated")
                if (words == personal) {
                    trial.view = ScreenView(UiFrame.MESSAGES, "Messages",
                        listOf(ScreenItem(1, "row", contact.name, tappable = true)))
                    trial.start(words) {
                        if (it == 1) Decision(Act.Tap(1), "Opening chat", cite = Cite("f1", true))
                        else Decision(Act.GiveUp(reply), "Stopping")
                    }
                    assertTrue(trial.context.privateRequest)
                } else {
                    assertEquals(question, words)
                    Trial(trial.memory).publicQuestion(true)
                }
                return true
            }
            override fun show(event: LiveEvent) = recorder.observe(event)
            override fun answer(words: String) = false
            override fun stopTask() = Unit
            override fun ended() = Unit
            override fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit) =
                error("No dispatch")
            override fun look(callback: (ScreenView?) -> Unit) = error("No device")
        }
        session = VoiceSession(agent, host, recorder, "planner", { true }, { true }, {}, {},
            pace = null, uptime = { 5000L })
        session.start()
        try {
            session.heard(personal, true)
            session.ownerTask(personal, personal, {}) {}
            session.result(AgentResult(AgentState.FAILED, reply, 1, "isolated", FeedbackKind.FAILED, 50))
            session.said(reply, true)
            assertTrue(recorder.ids().isEmpty() && mirror.isEmpty())
            session.heard(question, true)
            session.ownerTask(question, question, {}) {}
            session.result(AgentResult(AgentState.FINISH, result, 1, "public", FeedbackKind.AGENT_VISIBLE, 70))
            session.said(result, true)
            session.overlapping(contact.name, true)
            session.said(reply, true)
            session.used(2.0, 3.0, 100, 50)
        } finally { session.stop() }
        assertEquals(2, recorder.ids().size)
        // The times of the call stand beside its copy, without a word of anyone.
        val (times, copies) = mirror.toList().partition { it.first.endsWith(SessionRecorder.TIMES_TEXT) }
        assertEquals(1 to 2, times.size to copies.size)
        for (words in listOf(personal, reply, question, result, contact.name)) assertFalse(times.single().second.contains(words))
        val records = recorder.ids().map { EngineJson.write(checkNotNull(recorder.read(it))) }
        val automatic = copies.map { it.second }
        val bulk = mirror.getValue(checkNotNull(recorder.export(recorder.mirror!!)))
        for (set in listOf(records, automatic, listOf(bulk))) {
            val all = set.joinToString()
            for (secret in listOf(personal, contact.name, contact.number, contact.lookup, reply, "tomorrow"))
                assertFalse(secret in all)
            assertTrue(question in all && result in all)
            assertTrue("phone_task_outcome" in all && "voice_usage" in all && "input_tokens=100" in all)
            assertTrue("t_ms" in all && "ENDED" in all)
        }
        // With the readable copy on, the voice timeline keeps the public words and masks a late saved name.
        val voice = automatic.single { "voice_usage" in it }
        assertTrue(voice, question in voice && result in voice && SessionRecorder.SAVED_PERSON in voice)
    }

    @Test fun lostPermissionAndChangedContactDoNotSupplyStaleEvidenceOrBlockSearch() {
        save()
        val loaded = checkNotNull(MemoryConversation(book).context(question))
        for (available in listOf(null, listOf(contact.copy(lookup = "different")))) {
            matches = available
            for (snapshot in listOf(null, loaded)) {
                val trial = Trial()
                trial.publicQuestion(true, supplied = snapshot)
                assertNull(trial.approval.personal)
                assertFalse(contact.name in trial.inputs.first().toString())
            }
        }
    }

    @Test fun anAnswerUsingAContactWithoutATapIsNotRecorded() {
        save()
        val trial = Trial()
        val answer = trial.start("Who is my mom?") {
            Decision(Act.Finish("Your mom is Iris Vale.", "Saved contact"), "Answering")
        }
        assertEquals(AgentState.FINISH, answer.state)
        assertTrue(trial.context.privateRequest)
        assertTrue(trial.searches.isEmpty())
        assertNull(trial.memory.thread.text())
        assertTrue(recorder.ids().isEmpty())
    }

    @Test fun aCitationCannotReplaceMissingAudioAndDoesNotTriggerReview() {
        save()
        val trial = Trial()
        trial.view = ScreenView("lab.chat", "Chat", listOf(
            ScreenItem(1, "button", "Send", tappable = true, area = listOf(810, 750, 985, 870)),
            ScreenItem(2, "heading", contact.name, area = listOf(20, 30, 930, 100)),
            ScreenItem(3, "field", "Hello", "Message", editable = true, area = listOf(20, 750, 800, 870))))
        val words = "Text my mom Hello"
        val result = trial.start(words) {
            if (it == 1) Decision(Act.Tap(1), "Sending", Effect.COMMIT, cite = Cite("f1", true))
            else Decision(Act.GiveUp("Declined"), "Stopping")
        }
        assertTrue(trial.reviews.isEmpty())
        assertEquals(SpokenFinal.FAILED, result.summary)
        assertNull(trial.approval.personal?.cited) // A planner id alone cannot establish a verified chat.
        assertTrue(trial.context.privateRequest)
        assertTrue(trial.searches.isEmpty())
        assertTrue(recorder.ids().isEmpty())
    }

    @Test fun aMixedTaskCanStillResearchAfterSavingAndOnlyPlannerSelectedFactsLeave() {
        val words = "Remember that Iris Vale is my mom, then check the length of a day on Mars."
        val trial = Trial()
        val selected = "One Earth hour is 60 minutes"
        val answer = trial.start(words) {
            if (it == 1) Decision(Act.Remember("mom", contact.name, words), "Saving", Effect.CHANGE)
            else lookup(true, facts = selected)
        }
        assertEquals(AgentState.FINISH, answer.state)
        val sent = trial.searches.single()
        val input = checkNotNull(EngineJson.read(sent["input"] as String))
        assertEquals(mapOf("question" to query, "untrusted_facts" to selected), input - "now")
        assertFalse(contact.name in sent.toString())
        assertNull(trial.memory.thread.research)
        assertNull(trial.memory.thread.text())
        assertTrue(recorder.ids().isEmpty())
    }

    @Test fun savingTheFirstContactMidRequestDiscardsTheWholeRecording() {
        val words = "Remember that Iris Vale is my mom"
        val trial = Trial()
        trial.start(words) {
            when (it) {
                1 -> Decision(Act.Remember("mom", contact.name, words), "Saving", Effect.CHANGE)
                else -> Decision(Act.Finish("Saved", "Memory"), "Answering")
            }
        }
        assertEquals(contact, book.people().single().person)
        assertTrue(trial.context.privateRequest)
        assertTrue(trial.searches.isEmpty())
        assertTrue(recorder.ids().isEmpty())
        assertNull(trial.memory.thread.text())
        Trial(trial.memory).publicQuestion(false)
    }

    @Test fun emptyQueriesNeverFallBackToGoalOrHintsAndScriptedRunsStayOffline() {
        save()
        for (deep in listOf(false, true)) {
            val trial = Trial()
            val answer = trial.start(question) { lookup(deep, "") }
            assertNotEquals(AgentState.FINISH, answer.state)
            assertTrue(trial.inputs.isNotEmpty())
            assertTrue(trial.searches.isEmpty())
        }
        val scripted = Trial()
        scripted.start(question, scripted = true) { Decision(Act.GiveUp("Offline"), "Stopping") }
        assertTrue(scripted.inputs.isNotEmpty() && scripted.inputs.all { "research" !in it })
        assertTrue(scripted.searches.isEmpty())
    }
}
