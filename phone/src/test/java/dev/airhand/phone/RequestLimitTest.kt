package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** No request grows past [RequestLimit], and tidying up loses nothing and does nothing twice. The token counts are made up. */
class RequestLimitTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val companies = listOf<LineProfile>(OpenAiProfile.SOL_LOW_ULTRAFAST, ClaudeProfile.SONNET)

    /** [counts]: what the provider reports as input for the n-th answer of a conversation, or null when it reports nothing. [says]: the answer to a packet. */
    private inner class Link(val counts: (Int) -> Int? = { 9 }, val says: (String) -> String = { wait }) : ModelLink {
        override val lastReceived = 0L
        val packets = mutableListOf<String>()
        /** For each packet the most tokens its conversation can have with it, reckoned from the bytes alone. */
        val bounds = mutableListOf<Int>()
        /** The packets that began a conversation. */
        val begins = mutableListOf<Int>()
        private val waiting = ArrayDeque<String>()
        private var n = 0
        private var kept = 0
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() = Unit
        override fun receive() = waiting.removeFirstOrNull() ?: throw java.io.EOFException()
        override fun send(text: String) {
            val packet = checkNotNull(EngineJson.read(text, strict = true))
            packets += text
            val openAi = "input" in packet
            val previous = if (openAi) packet["previous_response_id"] else (packet["thread"] as Map<*, *>)["previous_message_id"]
            if (previous == null) { n = 0; kept = 0; begins += packets.size }
            kept += Regex("[A-Za-z0-9+/=]{40,}").replace(text, "").toByteArray().size + 2_800
            bounds += kept
            val count = counts(++n)
            val said = ScreenJson.quote(says(text))
            val id = "a${packets.size}"
            if (openAi) waiting += """{"type":"response.completed","response":{"id":"$id","status":"completed","service_tier":"ultrafast",
                ${count?.let { """"usage":{"input_tokens":$it,"output_tokens":20,"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":0}},""" }.orEmpty()}
                "output":[{"type":"message","content":[{"type":"output_text","text":$said}]}]}}"""
            else {
                waiting += """{"type":"message_start","message":{"id":"$id","usage":{${count?.let { """"input_tokens":$it,"output_tokens":1""" }.orEmpty()}}}}"""
                waiting += """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":$said}}"""
                waiting += """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{${if (count == null) "" else "\"output_tokens\":20"}}}"""
                waiting += """{"type":"message_stop"}"""
            }
        }
    }
    private fun line(profile: LineProfile, link: Link) = PlannerLine(profile, { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { link }
    private fun step(act: String, effect: String = "NONE") = """{"note":"Working","effect":"$effect","act":$act}"""
    private fun answer(step: String, skills: String = "") = """{"skills":[$skills],"steps":[$step],"notes":""}"""
    private val wait = answer(step("""{"op":"Wait"}"""))

    private class Watch(override val sight: FileSight? = null) : BrainProgress {
        val tidied = mutableListOf<Tidied>()
        override fun note(note: String) = Unit
        override fun first(step: Decision) = Unit
        override fun tidied(counts: Tidied) { tidied += counts }
    }
    private fun view(n: Int = 1) = ScreenView("app", "Home", listOf(ScreenItem(1, "text", "Page $n")), image = "picture $n".toByteArray(), id = n.toLong(), thread = ThreadText(emptyList(), 0))
    private val done = listOf(Turn(Decision(Act.OpenApp("Lab Shop"), "Opening Lab Shop"), "Screen changed. Check the result."))
    private fun Brain.ask(n: Int = 1, history: List<Turn> = emptyList(), watch: Watch = Watch(), goal: String = "Find the kettle") =
        next(goal, view(n), history, listOf("Lab Shop"), permit, "run", watch)

    @Test fun oneTokenDecidesWhetherTheLineBeginsAnew() {
        for (profile in companies) {
            // What the second question can add at the most: found by making the line begin anew for certain.
            fun second(reported: Int): Pair<Link, Watch> {
                val link = Link({ reported }, { answer(step("""{"op":"Home"}"""), "\"copying\"") })
                val watch = Watch()
                line(profile, link).Request().apply { ask(); ask(2, done, watch) }
                return link to watch
            }
            val next = second(RequestLimit.TIDY).second.tidied.single().next
            assertEquals(emptyList<Tidied>(), second(RequestLimit.TIDY - 20 - next).second.tidied)
            val (link, watch) = second(RequestLimit.TIDY - 20 - next + 1)
            assertEquals(1, watch.tidied.single().steps)
            assertEquals(listOf(1, 2), link.begins)
            // The rules, the open skill, the request, what was done and the newest screen with its picture. The old ones stay behind.
            val packet = link.packets.last()
            fun picture(n: Int) = java.util.Base64.getEncoder().encodeToString("picture $n".toByteArray())
            for (part in listOf("Follow the current Android goal", "Skill copying", "Find the kettle", "Opening Lab Shop: Screen changed", "Page 2", picture(2))) assertTrue(part, part in packet)
            for (part in listOf("Page 1", picture(1))) assertFalse(part, part in packet)
        }
    }

    @Test fun oneLargeFileIsReckonedBeforeItIsSent() {
        for (profile in companies) {
            val link = Link({ 105_000 })
            val watch = Watch(FileSight("BEGIN " + "row of the file\n".repeat(2_900)))
            line(profile, link).Request().apply { ask(); ask(2, done, watch) }
            assertEquals(1, watch.tidied.size)
            assertTrue(watch.tidied.single().next > 45_000)
            assertTrue("BEGIN" in link.packets.last() && "Opening Lab Shop" in link.packets.last())
        }
    }

    @Test fun aProviderThatCountsNothingIsReckonedAtTheMost() {
        for (profile in companies) {
            val link = Link({ null })
            val watch = Watch()
            val brain = line(profile, link).Request()
            val history = mutableListOf<Turn>()
            for (n in 1..40) { brain.ask(n, history.takeLast(6), watch); history += Turn(Decision(Act.OpenApp("Lab $n"), "Opening $n"), "Screen changed. Check the result.") }
            assertEquals(40, link.packets.size)
            assertTrue("${watch.tidied.size}", watch.tidied.isNotEmpty())
            assertTrue("${link.bounds.max()}", link.bounds.max() <= RequestLimit.TIDY)
        }
    }

    @Test fun nothingGoesOutAboveTheHardLine() {
        for (profile in companies) {
            val link = Link()
            val problem = runCatching { line(profile, link).Request().ask(goal = "word ".repeat(RequestLimit.NEVER / 5)) }.exceptionOrNull() as Blocked
            assertEquals(RequestLimit.EXPLANATION, problem.explanation)
            assertFalse(problem.retryable)
            assertEquals(emptyList<String>(), link.packets)
        }
        assertTrue(RequestLimit.TIDY < RequestLimit.NEVER && RequestLimit.NEVER < 272_000)
    }

    /** Sixty pages with pictures, then a final button with its warning. The provider reports [counts]. */
    private inner class Pages : Hands {
        var at = 1
        val taps = mutableListOf<Int>()
        val warnings = mutableListOf<String>()
        var sent = 0
        private var id = 0L
        override val spokenFinal = inertSpeech { words, _ -> warnings += words }
        override fun apps() = listOf("Lab Pages")
        override fun observe() = ScreenView("lab", "Lab Pages", if (sent > 0) listOf(ScreenItem(1, "text", "Your order was sent")) else
            listOf(ScreenItem(1, "text", "Sheet $at of $LAST"), ScreenItem(2, "button", if (at == LAST) "Place order" else "Next", tappable = true, area = listOf(0, 800, 1000, 900))),
            image = "picture $at".toByteArray(), id = ++id, window = "w")
        override fun perform(act: Act, view: ScreenView): Done {
            if (at == LAST) sent++ else { taps += at; at++ }
            return Done.Changed(observe())
        }
    }

    private fun task(profile: LineProfile, counts: (Int) -> Int?): Triple<Pages, Link, AgentResult> {
        val pages = Pages()
        val link = Link(counts) { packet ->
            val sheet = Regex("Sheet (\\d+) of").findAll(packet).lastOrNull()?.groupValues?.get(1)?.toInt()
            answer(when {
                "Your order was sent" in packet -> step("""{"op":"Finish","text":"The order is sent.","evidence":"Your order was sent","announce":true,"photo":""}""")
                sheet == LAST -> """{"note":"Placing the order","effect":"COMMIT","act":{"op":"Tap","target":{"ref":2},"recipient":"Order","message":""}}"""
                else -> step("""{"op":"Tap","target":{"ref":2}}""")
            })
        }
        val approval = LiveApproval().apply { input("Go through all sheets and place the order", false, false) }
        val result = AgentLoop(line(profile, link).Request(), pages, AccessWindow.agent({ 0L }) { true }, approval).start("Go through all sheets and place the order", "run")
        return Triple(pages, link, result)
    }

    @Test fun aTaskOfSixtyStepsIsTidiedOnItsWayAndDoesEachStepOnce() {
        for (profile in companies) for (counts in listOf<(Int) -> Int?>({ 15_000 + 6_000 * it }, { null })) {
            val (pages, link, result) = task(profile, counts)
            assertEquals(result.summary, AgentState.FINISH, result.state)
            assertEquals((1 until LAST).toList(), pages.taps)
            assertEquals(1 to 1, pages.sent to pages.warnings.size)
            assertEquals(LAST + 1, link.packets.size)
            // Without counts every packet is reckoned at its bytes, the answer form each time again, so it happens more often than it must.
            assertTrue("${link.begins}", link.begins.size in 2..(if (counts(1) == null) 15 else 4))
            // The provider's own count is what it holds against the line.
            assertTrue(link.packets.indices.all { i -> val n = i + 2 - link.begins.last { it <= i + 1 }; (counts(n) ?: 0) <= RequestLimit.TIDY })
        }
    }

    @Test fun tidyingRightBeforeTheWarningNeitherLosesNorRepeatsTheFinalStep() {
        for (profile in companies) for (at in listOf(LAST - 1, LAST)) {
            val (pages, link, result) = task(profile) { if (it == at) RequestLimit.TIDY else 15_000 }
            assertEquals(listOf(1, at + 1), link.begins)
            assertEquals(result.summary, AgentState.FINISH, result.state)
            assertEquals(1 to 1, pages.sent to pages.warnings.size)
            assertEquals(LAST - 1, pages.taps.size)
            // The new conversation knows that the order is out.
            if (at == LAST) assertTrue("Placing the order" in link.packets.last() && "Never repeat one" in link.packets.last())
        }
    }

    /** The planner writes a fact down once and is told that the phone keeps it. */
    @Test fun whatWasWrittenDownSurvivesANewConversationAfterAnyStep() {
        val read = """{"op":"ReadText","target":null,"reach":"here","part":1}"""
        val near = """{"op":"LookCloser","left":0,"top":0,"right":500,"bottom":500}"""
        val web = """{"op":"Research","query":"kettle test","facts":"","picture":"none","kind":"quick","answer":false}"""
        val tap = """{"op":"Tap","target":{"ref":2}}"""
        for (profile in companies) for (second in listOf(tap, read, near, web)) {
            val pages = object : Hands by Pages() {
                override fun readText(act: Act.ReadText, view: ScreenView) = FileSight("Offers", status = "Its text is attached.")
            }
            var n = 0
            val link = Link({ if (it == 2) RequestLimit.TIDY else 15_000 }) {
                when (++n) {
                    1 -> """{"skills":[],"steps":[${step(tap)}],"notes":"Kettle Alba: 20 dollars, arrives Monday"}"""
                    2 -> """{"skills":[],"steps":[${step(second)}],"notes":"Kettle Bora: 31 dollars"}"""
                    else -> answer(step("""{"op":"Finish","text":"Alba is cheaper.","evidence":"Sheet","announce":true,"photo":""}"""))
                }
            }
            AgentLoop(line(profile, link).Request(), pages, AccessWindow.agent({ 0L }) { true },
                research = PhoneResearch(search = { _, _, _ -> WebEvidence("Kettles boil.", mapOf(java.net.URI("https://example.org/kettles") to "Kettle guide")) })).start("Compare the kettles", "run")
            assertEquals(second, listOf(1, 3), link.begins.take(2))
            for (fact in listOf("Kettle Alba: 20 dollars, arrives Monday", "Kettle Bora: 31 dollars")) assertTrue("$second $fact", fact in link.packets[2])
        }
    }

    /** The other requests of the app: what each can carry at the most is far below the line. */
    @Test fun theOtherRequestsCannotReachTheLineEither() {
        // The researchers: the longest question, facts and conversation, and an area of the screen in full detail.
        val deep = HostedSearch.request(Act.Research("q".repeat(ResearchSettings.deepResearcher.queryLimit), "f".repeat(1_600)), conversation = "c".repeat(AgentBudget.CONVERSATION_BYTES))
        val own = deep.toByteArray().size + CloserLook.tokens(AgentBudget.CLOSER_PATCHES)
        assertTrue("$own", own < 100_000)
        // One question and its pages. The most seen until December 24, 2026 was 59,723.
        assertTrue(HostedSearch.request(Act.Research("q".repeat(400), kind = ResearchKind.QUICK, answer = false)).toByteArray().size < 10_000)
        // The summary takes entries that pile up while it fails, so it is checked before it goes out.
        RequestLimit.check(RequestLimit.NEVER)
        assertThrows(Blocked::class.java) { RequestLimit.check(RequestLimit.NEVER + 1) }
    }

    @Test fun theRecordHoldsCountsOnly() {
        assertEquals("held_tokens=140000 next_tokens=20000 steps=31", Tidied(140_000, 20_000, 31).toString())
    }

    private companion object { const val LAST = 60 }
}
