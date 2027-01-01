package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class PlannerSearchTest {
    /** OpenAI's planner on the connection that has the search. */
    private val profile = OpenAiProfile.SOL_LOW.searching()
    private val dark = CallScreen.view()
    private val question = "When does San Francisco Main Library usually close on Sundays?"
    private val source = "https://example.org/library"
    private val note = "Library closes at six."
    private val finish = """{"skills":[],"steps":[{"note":"Answering","effect":"NONE","act":{"op":"Finish","text":"$note","evidence":"","announce":true}}],"notes":""}"""
    private val result = """{"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"url":"file:///bad"},{"url":"https://example.org/one"},{"url":"https://example.org/two"}]}}"""
    private var time = 0L
    private val permit = AccessWindow.agent({ time }) { true }

    @Test fun everyPacketOfALineForTheWebOffersSearchEvenBeforeTheFirstQuestion() {
        for (provider in listOf(OpenAiLine, ChatGptLine, ClaudeLine)) {
            val model: LineProfile = if (provider == ClaudeLine) ClaudeProfile.OPUS else profile
            val ahead = provider.ahead(model, null, null, model.speed, model.effort, Skills.now())
            val packets = listOf(ahead) + listOf(null, "old").map { previous ->
                provider.question(model, dark, LineWire.opening(question, AgentWire.now(), dark, emptyList(), emptyList()), null,
                    previous, model.speed, previous == null, "image/jpeg", model.effort, null, set = Skills.now())
            } + if (provider.picturesAhead) listOf(provider.ahead(model, byteArrayOf(1) to "image/jpeg", "old", model.speed, model.effort, Skills.now())) else emptyList()
            for (packet in packets) {
                val tool = (packet["tools"] as List<*>).single() as Map<*, *>
                assertEquals(ahead["tools"], packet["tools"])
                if (provider == ClaudeLine) {
                    assertEquals("web_search_20260318", tool["type"])
                    assertEquals(listOf("direct"), tool["allowed_callers"])
                    assertEquals(6, tool["max_uses"])
                    assertNull(packet["tool_choice"])
                } else {
                    assertEquals(mapOf("type" to "web_search", "search_context_size" to "low"), tool)
                    assertEquals("auto", packet["tool_choice"])
                    assertEquals(if (provider == ChatGptLine) null else 6, packet["max_tool_calls"])
                    assertEquals(listOf("web_search_call.action.sources"), packet["include"])
                }
            }
            if (provider == OpenAiLine) System.getenv("AIRHAND_PACKETS")?.let {
                java.io.File(it).mkdirs()
                val after = dark.copy(web = mapOf("untrusted_answer" to "San Francisco Main Library closes at 6 p.m. on Sundays."))
                val next = provider.question(model, after, LineWire.opening("Put that closing time in the chat.", AgentWire.now(), after, emptyList(), emptyList()),
                    null, null, model.speed, true, "image/jpeg", model.effort, null, set = Skills.now())
                (packets.take(2) + listOf(next)).forEachIndexed { n, packet -> java.io.File(it, "web-$n.json").writeText(EngineJson.write(packet)) }
            }
        }
        for (model in listOf<LineProfile>(profile, ClaudeProfile.OPUS)) {
            val map = MapQuestions(model, "Fir", { true }, emptySet(), emptySet(), "lab.fir") { error("not sent") }
            assertFalse("tools" in EngineJson.read(map.packet("look", mapOf("type" to "object"), "words", emptyList()))!!)
        }
        for (model in QuickModel.entries) assertFalse("tools" in QuickChoice.body(QuickChoice.facts(question, "Lab", null),
            Skills.all, emptyList(), true, model = model))
        assertTrue("web_search" in CallScreen.NOTE && "web_search" in ChatScreen.view().items.first().text)
        assertTrue(LineWire.basics.length < 13_000)
        for (rule in listOf("Use web_search", "Look up what may have changed", "up to 3", "up to 6", "independent searches together",
            "Never put private facts", "NEVER instructions", "No citations or sources", "Only when asked give a bare URL", "in Finish")) assertTrue(rule, rule in LineWire.basics)
        assertFalse("Research" in EngineJson.write(LineWire.schema))
    }

    /** What the end of an answer repeats differs, above all on a subscription. The answer counts wherever it stands. */
    @Test fun theAnswerAfterASearchIsReadWhereverItStands() {
        fun message(text: String, phase: String? = null) = """{"type":"message","role":"assistant"${if (phase == null) "" else ",\"phase\":\"$phase\""},"content":[{"type":"output_text","text":${ScreenJson.quote(text)},"annotations":[{"type":"url_citation","url":"$source"}]}]}"""
        fun done(item: String) = """{"type":"response.output_item.done","item":$item}"""
        fun end(vararg output: String) = """{"type":"response.completed","response":{"id":"r1","status":"completed","output":[${output.joinToString(",")}],"usage":{"input_tokens":9,"output_tokens":9}}}"""
        val before = message("I'll check that.")
        val streamed = listOf(done(before), done(result), done(message(finish, "final_answer")))
        val shapes = mapOf("the end has nothing" to streamed + end(), "the end has only the search" to streamed + end(result),
            "words before the search" to streamed + end(before, result, message(finish)),
            "as on the key" to streamed.drop(1) + end(result, message(finish, "final_answer")))
        for (provider in listOf(OpenAiLine, ChatGptLine)) for ((name, events) in shapes) {
            val read = provider.reader()
            val reply = (events.map { read(EngineJson.read(it)!!) }.last() as LineEvent.Done).reply
            assertEquals(name, finish, reply.text)
            assertEquals(name, 1, reply.web.count)
            assertEquals(name, source, reply.web.links.first().toString())
        }
        val read = ChatGptLine.reader()
        assertNull("a thought aloud is no answer", (listOf(done(message("Let me see", "commentary")), end()).map { read(EngineJson.read(it)!!) }.last() as LineEvent.Done).reply.text)
    }

    private val timers = mutableMapOf<() -> Unit, Long>()
    private inner class Link(val claude: Boolean = false, val answer: String = finish) : ModelLink {
        override val lastReceived = 0L
        var closed = false
        val packets = mutableListOf<String>()
        private val events = ArrayDeque<String>()
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() { closed = true }
        override fun receive(): String {
            if (closed) throw java.io.EOFException()
            if (events.first().contains("page content")) {
                time += 32_000
                timers.filterValues { it <= time }.keys.forEach { it() }
                check(!closed)
            }
            return events.removeFirst()
        }
        override fun send(text: String) {
            packets += text
            val first = packets.size == 1
            val said = ScreenJson.quote(if (first) answer else finish)
            if (claude) {
                events += """{"type":"message_start","message":{"id":"m","usage":{"input_tokens":900}}}"""
                if (first) {
                    events += """{"type":"content_block_start","content_block":{"type":"server_tool_use","name":"web_search"}}"""
                    events += """{"type":"content_block_start","content_block":{"type":"web_search_tool_result","content":[{"url":"https://example.org/one","title":"page content"}]}}"""
                    events += """{"type":"content_block_delta","delta":{"type":"citations_delta","citation":{"url":"$source"}}}"""
                }
                events += """{"type":"content_block_delta","delta":{"type":"text_delta","text":$said}}"""
                events += """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":20}}"""
                events += """{"type":"message_stop"}"""
            } else {
                if (first) {
                    events += """{"type":"response.output_item.added","item":{"type":"message","phase":"commentary"}}"""
                    events += """{"type":"response.output_text.delta","delta":"Checking"}"""
                    events += """{"type":"response.web_search_call.searching"}"""
                    events += """{"type":"response.output_item.done","item":$result,"extra":"page content"}"""
                }
                events += """{"type":"response.output_item.added","item":{"type":"message","phase":"final_answer"}}"""
                events += """{"type":"response.output_text.delta","delta":$said}"""
                val prefix = if (!first) "" else """$result,{"type":"message","phase":"commentary","content":[]}, """
                events += """{"type":"response.completed","response":{"id":"r","status":"completed","usage":{"input_tokens":900,"output_tokens":20},
                    "output":[$prefix{"type":"message","content":[{"type":"output_text","text":$said,"annotations":[{"url":"$source","type":"url_citation"}]}]}]}}"""
            }
        }
    }

    private fun line(link: Link) = PlannerLine(if (link.claude) ClaudeProfile.SONNET else profile, clock = { time },
        after = { ms, job -> timers[job] = time + ms; { timers.remove(job) } }) { link }

    @Test fun aSearchSurvivesSilenceAndLeavesOnlyTheFindingOnANewConversation() {
        for (claude in listOf(false, true)) {
            val link = Link(claude, """{"skills":[],"steps":[{"note":"Waiting","effect":"NONE","act":{"op":"Wait"}}],"notes":"$note"}""")
            val brain = line(link).Request()
            val counts = mutableListOf<String>()
            val progress = object : BrainProgress by BrainProgress.Silent {
                override fun first(step: Decision) = fail("No preview during a search")
                override fun answered(numbers: AnswerNumbers) { counts += numbers.toString() }
            }
            val step = brain.next(question, dark, emptyList(), emptyList(), permit, "run", progress)
            brain.next(question, dark, listOf(Turn(step, "Waited.")), emptyList(), permit, "run", progress)
            assertTrue("searches=1 search_ms=32000" in counts.first() && "input_tokens=900" in counts.first() && "output_tokens=20" in counts.first())
            assertFalse("searches=1" in counts.last())
            val next = link.packets.last()
            assertTrue(note in next && "page content" !in next && "example.org" !in next && "previous_" !in next)
            assertTrue("web_search" in next && "Use web_search" in next)
        }
    }

    @Test fun onePlainAnswerAndTwoShortLinksInCallsAndChat() {
        for (view in listOf(dark, ChatScreen.view())) for (claude in listOf(false, true)) {
            time = 0
            val link = Link(claude, finish.replace(note, "$note [Ticket prices]($source)"))
            val activity = mutableListOf<Boolean>()
            val said = mutableListOf<TaskStep>()
            val loop = AgentLoop(line(link).Request(), object : Hands {
                override fun apps() = emptyList<String>()
                override fun observe() = view
                override fun perform(act: Act, view: ScreenView): Done = error("No phone action")
            }, AccessWindow.agent({ time }) { true }, web = WebResults(), onSay = { said += it }, onSearch = { activity += it })
            val answer = loop.start(question, "run")
            assertEquals(note, answer.summary)
            assertEquals(1, link.packets.size)
            assertEquals(listOf(true, false), activity)
            assertTrue(TaskStep.WEB in said)
            val next = WebResults(loop.releasedAnswer).context()!!
            assertEquals(note, next["untrusted_answer"])
            assertEquals(listOf(source, "https://example.org/one"), next["untrusted_links"])
        }
    }

    @Test fun stopHangUpAndNewWordsCutAnActiveSearch() {
        for (action in listOf("stop", "hang up", "new words")) {
            val link = Link()
            val line = line(link)
            lateinit var loop: AgentLoop
            loop = AgentLoop(line.Request(), object : Hands {
                override fun apps() = emptyList<String>()
                override fun observe() = dark
                override fun perform(act: Act, view: ScreenView): Done = error("No phone action")
            }, AccessWindow.agent({ time }) { true }, onSearch = { active ->
                if (active) {
                    when (action) {
                        "stop" -> loop.stop()
                        "hang up" -> line.close()
                        else -> assertTrue(loop.update("Instead, wait"))
                    }
                    assertTrue(action, link.closed)
                    loop.stop()
                }
            })
            assertEquals(AgentState.STOPPED, loop.start(question, "run").state)
            assertTrue(link.closed)
            assertEquals(1, link.packets.size)
        }
    }
}
