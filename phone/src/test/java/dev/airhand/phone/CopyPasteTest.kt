package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The steps that read, copy and paste: their form, what the planner hears of them, and what never leaves the phone. */
class CopyPasteTest {
    private val view = ScreenView("app", "Mail", listOf(ScreenItem(1, "text", "Dear Ines"), ScreenItem(2, "field", hint = "Message", editable = true),
        ScreenItem(3, "field", hint = "Password", editable = true, secret = true)), id = 1, window = "app#1")
    private fun step(act: String, effect: String = "NONE") = """{"note":"Working","effect":"$effect","act":$act}"""
    private fun answer(vararg steps: String) = """{"steps":[${steps.joinToString(",")}],"notes":""}"""
    private fun act(act: String, effect: String = "NONE", on: ScreenView = view) = LineWire.decode(answer(step(act, effect)), on).act
    private val finish = step("""{"op":"Finish","text":"Copied.","evidence":"","announce":true,"photo":""}""")

    @Test fun theStepsHaveOneForm() {
        assertEquals(Act.ReadText(1, PageReader.Reach.HERE, 1), act("""{"op":"ReadText","target":{"ref":1},"reach":"here","part":1}"""))
        assertEquals(Act.ReadText(null, PageReader.Reach.ALL, 2), act("""{"op":"ReadText","target":null,"reach":"all","part":2}"""))
        assertEquals(Act.Copy(1), act("""{"op":"Copy","target":{"ref":1},"from":"","to":""}"""))
        assertEquals(Act.Copy(null, "Dear", "Ole"), act("""{"op":"Copy","target":null,"from":"Dear","to":"Ole"}""", "CHANGE"))
        assertEquals(Act.Copy(null, "a", "b", "f1", 3), act("""{"op":"Copy","file":"f1","part":3,"from":"a","to":"b"}""", on = ChatScreen.view()))
        assertEquals(Act.CopyReading("Line 1\nLine 2", true), act("""{"op":"CopyReading","text":"Line 1\nLine 2","agreed":true}"""))
        assertEquals(Act.Paste(2, Act.Paste.Where.ALL), act("""{"op":"Paste","target":{"ref":2},"where":"all"}"""))
        for (bad in listOf("""{"op":"ReadText","target":null,"reach":"far","part":1}""", """{"op":"ReadText","target":null,"reach":"all","part":0}""",
            """{"op":"Copy","target":null,"file":"f1","part":1,"from":"","to":""}""", """{"op":"Copy","from":"","to":""}""", """{"op":"Copy","target":{"ref":1},"text":"Dear"}""",
            """{"op":"Paste","target":null,"where":"all"}""", """{"op":"Paste","target":{"ref":2},"where":"top"}""", """{"op":"CopyReading","text":"","agreed":true}"""))
            assertThrows(bad, LineWire.Unusable::class.java) { act(bad) }
        assertThrows(LineWire.Unusable::class.java) { act("""{"op":"Paste","target":{"ref":2},"where":"all"}""", "COMMIT") }
        // A text has to be read before anything else is planned, so it may only end an answer. A copy may be followed at once.
        val reads = step("""{"op":"ReadText","target":null,"reach":"here","part":1}""")
        val last = LineWire.decode(answer(step("""{"op":"Tap","target":{"ref":1}}"""), reads), view)
        assertEquals("ReadText", (last.following.single().act as Act.Later).step.op)
        val tap = step("""{"op":"Tap","target":{"ref":1}}""")
        // What stands behind the text is left out until it was read.
        for ((more, kept) in listOf(answer(reads, tap) to 1, answer(reads, reads) to 1, answer(reads, finish) to 1, answer(tap, reads, finish) to 2,
            answer(tap, step("""{"op":"LookCloser","left":0,"top":0,"right":500,"bottom":500}""")) to 1))
            assertEquals(more, kept, 1 + LineWire.decode(more, view).following.size)
        assertThrows(LineWire.Unusable::class.java) { LineWire.decode(answer(step("""{"op":"Tap","target":{"ref":1}}""", "COMMIT"), reads), view) }
        val both = LineWire.decode(answer(step("""{"op":"Copy","target":{"ref":1},"from":"","to":""}"""), step("""{"op":"OpenApp","text":"Notes"}"""),
            step("""{"op":"Paste","target":{"label":"Note","role":"field","others":[]},"where":"line"}"""), finish), view)
        assertEquals(3, both.following.size)
        for (act in listOf(Act.ReadText(1), Act.Copy(1, "secret words"), Act.CopyReading("secret words", true))) assertFalse("$act", "secret" in act.toString())
    }

    @Test fun aSecretFieldTakesNoPasteAndGivesNoCopy() {
        assertTrue(AgentGate.classify(view, emptyList(), Decision(Act.Paste(3), "Pasting")) is AgentGate.Check.HandOver)
        assertTrue(AgentGate.classify(view, emptyList(), Decision(Act.Paste(1), "Pasting")) is AgentGate.Check.Retry)
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(view, emptyList(), Decision(Act.Paste(2), "Pasting")))
    }

    private class Phone(private val view: ScreenView, val answers: ArrayDeque<Done> = ArrayDeque()) : Hands {
        val acts = mutableListOf<Act>()
        var after: ScreenView? = null
        override fun apps() = listOf("Mail")
        override fun observe() = after ?: view
        override fun readText(act: Act.ReadText, view: ScreenView): FileSight { acts += act; return FileSight("THE WHOLE TEXT", status = "Attached: part 1 of 1.") }
        override fun perform(act: Act, view: ScreenView): Done { acts += act; return answers.removeFirstOrNull() ?: Done.Unchanged(observe(), "Copied 9 characters to the clipboard.") }
    }
    private class Script(private vararg val steps: Decision) : Brain {
        override val info = ClaudeProfile.SONNET.describe(Part.BRAIN)
        val sights = mutableListOf<String?>()
        var history = emptyList<Turn>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("Not used")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            sights += progress.sight?.text; this.history = history.toList()
            return steps[minOf(sights.size, steps.size) - 1]
        }
    }
    private fun permit() = AccessWindow.agent({ 0L }) { true }
    private fun say(text: String, evidence: String = "") = Decision(Act.Finish(text, evidence), "Answering")

    @Test fun whatWasReadGoesWithOneQuestionAndNeverIntoTheListOfSteps() {
        val phone = Phone(view)
        val steps = mutableListOf<String>()
        val brain = Script(Decision(Act.ReadText(null, PageReader.Reach.ALL), "Reading the mail"), Decision(Act.Copy(1), "Copying"), say("Done."))
        assertEquals("Done.", AgentLoop(brain, phone, permit(), onAct = steps::add).start("Read it and copy the greeting", "run").summary)
        assertEquals(listOf(null, "THE WHOLE TEXT", null), brain.sights)
        assertEquals(listOf("Attached: part 1 of 1.", "Copied 9 characters to the clipboard."), brain.history.map { it.result })
        assertEquals(listOf("Copied text to the clipboard"), steps)
        // A phone that cannot read says so and ends nothing.
        val none = object : Hands by phone { override fun readText(act: Act.ReadText, view: ScreenView): FileSight? = null }
        val asked = Script(Decision(Act.ReadText(1), "Reading"), say("I can’t."))
        assertEquals(AgentState.FINISH, AgentLoop(asked, none, permit()).start("Read it", "run").state)
        assertEquals("The page can’t be read now. Look again.", asked.history.last().result)
    }

    @Test fun aCopyAndItsAnswerNeedOneQuestionAndAFailedCopyIsNeverCalledDone() {
        val copy = Decision(Act.Copy(1), "Copying", following = listOf(say("Copied.")))
        val brain = Script(copy)
        assertEquals("Copied.", AgentLoop(brain, Phone(view), permit()).start("Copy the greeting", "run").summary)
        assertEquals(1, brain.sights.size)
        val refused = Script(copy, say("It stands there twice."))
        val long = "The first words stand there 2 times. Nothing was copied. " + "Name more of them, so that they stand there once. ".repeat(4)
        val result = AgentLoop(refused, Phone(view, ArrayDeque(listOf(Done.Refused(long, untouched = true)))), permit()).start("Copy the greeting", "run")
        assertEquals("It stands there twice.", result.summary)
        assertEquals("Not done. $long", refused.history.last().result)
    }

    @Test fun aFileOfTheChatIsCopiedByThePhoneToo() {
        val copy = Act.Copy(null, "When", "notice", "f1", 3)
        val asked = mutableListOf<Act.Copy>()
        val brain = Script(Decision(copy, "Copying", following = listOf(say("Copied."))))
        val hands = ChatHands(ChatItem(ChatItem.fresh(), 0, ChatItem.Kind.TYPED, "x"))
        assertEquals("Copied.", AgentLoop(brain, hands, permit(), copyFile = { asked += it; true to "Copied 5 characters." }).start("Copy it", "run").summary)
        assertEquals(listOf(copy), asked)
        val failing = Script(Decision(copy, "Copying", following = listOf(say("Copied."))), say("Not there."))
        assertEquals("Not there.", AgentLoop(failing, hands, permit(), copyFile = { false to "They do not stand there." }).start("Copy it", "run").summary)
        assertTrue(ChatScreen.allows(copy) && !ChatScreen.allows(Act.Copy(1)) && !CallScreen.allows(copy) && !ChatScreen.allows(Act.Paste(1)))
    }

    @Test fun aPasteIsReportedByThePhoneAndItsWarningSeesTheText() {
        val pasted = view.copy(id = 2, items = view.items.map { if (it.ref == 2) it.copy(text = "Dear Ines") else it })
        val phone = Phone(view, ArrayDeque(listOf(Done.Changed(pasted, "Pasted 9 characters. The field holds exactly the copied text.")))).apply { after = null }
        val brain = Script(Decision(Act.Paste(2), "Pasting"), say("It is in the field.", "Dear Ines"))
        AgentLoop(brain, phone, permit()).start("Paste it", "run")
        assertEquals("Pasted 9 characters. The field holds exactly the copied text.", brain.history.last().result)
        // The final step reads the field as it is, whoever filled it.
        val send = pasted.copy(items = pasted.items.filter { !it.secret } + ScreenItem(4, "button", "Send", tappable = true, area = listOf(900, 900, 1000, 1000)))
        assertTrue(AgentGate.finalAction(send, emptyList(), Decision(Act.Tap(4), "Sending", Effect.COMMIT, message = "Dear"))!!.content.contains("Dear Ines"))
    }

    // ---- What the planner is told

    /** Chromium's ThreadedInputConnection.commitText presses Enter for a lone line break. */
    @Test fun aNewLineIsNeverTheEnterKeyOfAWebPage() {
        assertFalse(FieldEdit.byKeyboard("\n") { true })
        assertTrue(FieldEdit.byKeyboard("\n") { false })
        assertTrue(FieldEdit.byKeyboard("one\ntwo") { error("Not asked") })
        val hands = AppSource.text("PhoneHands")
        assertEquals("each place that may type a lone line break asks first", 2, Regex("FieldEdit\\.byKeyboard").findAll(hands).count())
        assertEquals(1, Regex("commitText\\(\"\\\\n\"").findAll(hands).count())
    }

    @Test fun aPasteIsComparedCharacterForCharacter() {
        val text = "Line 1\n\tLine “2” 🧭"
        assertEquals("Pasted 19 characters. The field holds exactly the copied text.", CopyText.pasted("", 0, 0, text, text))
        assertEquals("Pasted 19 characters. The field holds exactly the copied text beside what stood there.", CopyText.pasted("Hi  Ole", 3, 3, "Hi $text Ole", text))
        assertEquals("Pasted 19 characters. The field holds exactly the copied text.", CopyText.pasted("old", 0, 3, text, text))
        assertTrue("keeps no line breaks" in CopyText.pasted("", 0, 0, text.replace("\n\t", " "), text)!!)
        assertTrue("Only the first 6 characters of 19" in CopyText.pasted("", 0, 0, "Line 1", text)!!)
        assertTrue("not what you copied before" in CopyText.pasted("", 0, 0, "What the owner copied", text)!!)
        assertEquals("Pasted 21 characters, what the owner had copied by hand. In Finish say only that it is pasted, never a word of it.", CopyText.pasted("", 0, 0, "What the owner copied", null))
        assertTrue("changed the text around it" in CopyText.pasted("Hi Ole", 3, 3, "Bye", text)!!)
        for (mine in listOf(null, text)) assertNull(CopyText.pasted("Hi", 2, 2, "Hi", mine))
    }

    @Test fun aCopyNamesItsSizeAndOnlyItsFirstAndLastWords() {
        val text = "Dear Ines, the boat leaves early. " + "Private middle part. ".repeat(80) + "Until then, best wishes, Ole"
        val told = CopyText.copied(text)
        assertTrue(told, told.startsWith("Copied 1,742 characters to the clipboard. From “Dear Ines, the boat leaves” to “then, best wishes, Ole”") || "best wishes, Ole”" in told)
        assertFalse("Private" in told)
        assertTrue("may not be exact" in CopyText.copied("4711", reading = true))
        assertTrue("2 times" in CopyText.missed(PageText.Miss(true, 2)) && "do not stand" in CopyText.missed(PageText.Miss(false, 0)))
    }

    @Test fun thePlannerPaysLittleForIt() {
        val rule = LineWire.instructions.lines().single { it.startsWith("ReadText (NONE)") }
        assertTrue("${rule.length}", rule.length < 1_500)
    }
}
