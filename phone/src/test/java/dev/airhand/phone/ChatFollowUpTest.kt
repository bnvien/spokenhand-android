package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The question about a message that comes while others wait, what is read of its answer, and what the planner gets of it. */
class ChatFollowUpTest {
    private fun item(text: String, photo: String = "", quote: ChatItem.Quote? = null) = ChatItem(ChatItem.fresh(), 0, ChatItem.Kind.TYPED, text, quote, photo)
    private fun read(raw: String, open: Int = 2) = ChatFollowUp.decode(raw, open)

    @Test fun onlyAnExactAnswerIsMoreThanANextQuestion() {
        assertEquals(ChatFollowUp.Verdict(ChatFollowUp.Kind.CHANGE, listOf(2)), read("""{"relation":"CHANGE","of":[2]}"""))
        assertEquals(ChatFollowUp.Verdict(ChatFollowUp.Kind.TAKE_BACK, listOf(1, 2)), read("""{"relation":"TAKE_BACK","of":[2,1,2]}"""))
        assertEquals(ChatFollowUp.Verdict(ChatFollowUp.Kind.TAKE_BACK_AND_ASK, listOf(1)), read("""{"relation":"TAKE_BACK_AND_ASK","of":[1]}"""))
        for (raw in listOf("""{"relation":"NEXT","of":[]}""", """{"relation":"UNSURE","of":[1]}""", """{"relation":"TAKE_BACK","of":[]}""", """{"relation":"TAKE_BACK","of":[3]}""",
            """{"relation":"TAKE_BACK","of":[0]}""", """{"relation":"TAKE_BACK","of":["1"]}""", """{"relation":"TAKE_BACK","of":[1.5]}""", """{"relation":"CHANGE","of":[1,2]}""",
            """{"relation":"STOP","of":[1]}""", """{"relation":"TAKE_BACK"}""", """{"relation":"TAKE_BACK","of":[1],"why":"x"}""", "", "never mind", "[]"))
            assertEquals(raw, ChatFollowUp.NEXT, read(raw))
    }

    @Test fun theModelReadsWordsQuotesAndThatThereIsAPhoto() {
        val a = item("How tall is this one?", quote = ChatItem.Quote("SpokenHand", "Meadow lantern"))
        val b = item("", photo = ChatItem.fresh())
        val c = item("Never mind this", quote = ChatItem.Quote("You", "How tall is this one?", a.key))
        val sent = EngineJson.read(ChatFollowUp.input(listOf(listOf(a), listOf(b)), c))!!
        assertEquals(mapOf("open_requests" to listOf(mapOf("number" to 1, "messages" to listOf(mapOf("text" to "How tall is this one?", "replies_to" to "Meadow lantern"))),
            mapOf("number" to 2, "messages" to listOf(mapOf("text" to "", "with_photo" to true)))),
            "new_message" to mapOf("text" to "Never mind this", "replies_to" to "How tall is this one?", "replies_to_request" to 1)).toString(), sent.toString())
        assertFalse("no photo's name", b.photo in ChatFollowUp.input(listOf(listOf(b)), c))
        assertTrue(ChatFollowUp.input(listOf(listOf(item("x".repeat(4_000)))), c).length < 2_000)
    }

    @Test fun theQuestionAllowsNoOtherWords() {
        val schema = EngineJson.read(ChatFollowUp.template)!!["schema"] as Map<*, *>
        assertEquals(false, schema["additionalProperties"])
        val fields = schema["properties"] as Map<*, *>
        assertEquals(setOf("relation", "of"), fields.keys)
        assertEquals(ChatFollowUp.Kind.entries.map { it.name }, (fields["relation"] as Map<*, *>)["enum"])
        assertEquals(mapOf("type" to "integer"), (fields["of"] as Map<*, *>)["items"])
    }

    @Test fun theNoteOfASearchIsAPlainSentence() {
        assertEquals("Comparing how easy the lamps are to clean.", ChatDesk.looking("Comparing how easy the lamps are to clean"))
        assertEquals("Comparing the lamps under $20.", ChatDesk.looking(" Comparing the lamps\nunder $20. "))
        for (note in listOf("", " ", "Asking the Deep Researcher", "AskLightResearcher for lamps", "Reading untrusted_web", "x".repeat(101))) assertEquals(note, ChatDesk.LOOKING, ChatDesk.looking(note))
    }

    /** Only for a script that is not in this repository: writes the questions the phone would ask, and reads the answers as the phone does. */
    @Test fun questionsAndAnswersOfTheTool() {
        val folder = System.getenv("AIRHAND_CHAT_WORDS")?.let(::File)
        assumeTrue(folder != null)
        for (file in folder!!.listFiles()!!.filter { it.name.endsWith(".pair.json") }) {
            val pair = EngineJson.read(file.readText())!!
            var n = 0
            val open = (pair["open"] as List<*>).map { turn -> (turn as List<*>).map { item(it as String).copy(key = "00000000-0000-4000-8000-%012d".format(++n)) } }
            val about = (pair["replies_to"] as? Number)?.let { open[it.toInt() - 1].last() }
            val asked = item(pair["new"] as String, quote = about?.let { ChatItem.Quote("You", it.text, it.key) })
            val name = file.name.removeSuffix(".pair.json")
            File(folder, "$name.ask.json").writeText("""{"rules":${ChatFollowUp.template},"input":${EngineJson.write(mapOf("text" to ChatFollowUp.input(open, asked)))}}""")
            val reply = File(folder, "$name.reply.txt").takeIf { it.isFile } ?: continue
            File(folder, "$name.read.txt").writeText(ChatFollowUp.decode(reply.readText(), open.size).let { "${it.kind} ${it.of.joinToString(",")}".trim() })
        }
    }

    // ---- What the planner gets of a request that was changed
    private class Script(private val steps: List<Decision>) : Brain {
        override val info = ClaudeProfile.SONNET.describe(Part.BRAIN)
        val goals = mutableListOf<String>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            goals += goal
            return steps[minOf(goals.size, steps.size) - 1]
        }
    }
    private fun permit() = AccessWindow.agent({ 0L }) { true }

    @Test fun bothMessagesReachThePlannerWithTheirQuotesAndPhotos() {
        val a = item("Which one is easier to clean?", photo = "p1", quote = ChatItem.Quote("SpokenHand", "Two lamps"))
        val b = item("Only the ones under $20", photo = "p2")
        val brain = Script(listOf(Decision(Act.Finish("The pebble lamp", ""), "Answering")))
        val said = listOf(a.text, b.text)
        AgentLoop(brain, ChatHands(b, earlier = listOf(a)), permit()).start(AgentLoop.Request(said.last(), said, relation = LiveFollowUp.Intent.CORRECT), "run")
        assertTrue(brain.goals.single().endsWith("Owner said: Which one is easier to clean?\nOwner said: Only the ones under $20"))
        val notes = ChatScreen.view(b, earlier = listOf(a)).items.map { it.text }
        assertTrue(notes[1].startsWith("The earlier message “Which one is easier to clean?” replies to") && notes[1].endsWith("Two lamps"))
        assertTrue("p1" in notes[2] && notes[2].endsWith("SeePhoto shows it."))
        assertEquals("The photo of this message has the id p2. It is attached.", notes[3])
        // The only photo is attached, whichever message it came with.
        assertTrue(ChatScreen.view(b.copy(photo = ""), earlier = listOf(a)).items.last().text.endsWith("It is attached."))
    }

    @Test fun aTypedFactHasItsLinkAndNeedsNoSecondQuestion() {
        val brain = Script(listOf(Decision(Act.Research("Height", kind = ResearchKind.QUICK), "Looking",
            research = PhoneResearch.Selection("collect", "", emptyList()))))
        val link = java.net.URI("https://example.org/tower")
        val research = PhoneResearch(search = { _, _, _ -> WebEvidence("330 metres, says [Tower Facts]($link).", mapOf(link to "Tower Facts")) })
        val result = AgentLoop(brain, ChatHands(item("How tall?")), permit(), research = research).start("How tall?", "run")
        assertEquals(1, brain.goals.size)
        assertEquals("330 metres, says Tower Facts.", result.fullAnswer)
        val card = checkNotNull(research.released?.card)
        assertEquals(listOf(link.toString()), ChatText.of(card.forChat()).links.map { it.second })
        assertEquals(1, ChatText.of(AnswerCard(card.forChat(), listOf(link)).forChat()).links.size)
    }

    @Test fun aSearchTellsItsNoteBeforeItBegins() {
        val told = mutableListOf<String>()
        val brain = Script(listOf(Decision(Act.Research("lamps", kind = ResearchKind.QUICK, answer = false), "Comparing the lamps", research = PhoneResearch.Selection("collect", "", emptyList())),
            Decision(Act.Finish("Two", ""), "Answering", research = PhoneResearch.Selection("collect", "", emptyList()))))
        val research = PhoneResearch(search = { _, _, _ -> told += "search"; WebEvidence("Two lamps.", mapOf(java.net.URI("https://example.org/lamps") to "Lamp guide")) })
        val result = AgentLoop(brain, ChatHands(item("Lamps?")), permit(), research = research, onLookup = { told += it }).start("Lamps?", "run")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf("Comparing the lamps", "search"), told)
    }
}
