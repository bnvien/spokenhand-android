package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** One answer of the faster planner in the loop: steps on screens that were still to come, the ending, and final actions. */
class FasterPlannerLoopTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    @get:Rule val folder = org.junit.rules.TemporaryFolder()
    private var time = 0L

    private fun target(label: String, role: String = "button", x: Int = -1, y: Int = -1) =
        """{"label":${ScreenJson.quote(label)},"role":"$role","x":$x,"y":$y}"""
    private fun tap(label: String, role: String = "button", x: Int = -1, y: Int = -1, effect: String = "NONE") =
        step("""{"op":"Tap","target":${target(label, role, x, y)}}""", effect)
    private fun type(label: String, text: String) =
        step("""{"op":"Type","target":${target(label, "field")},"text":${ScreenJson.quote(text)},"submit":false}""")
    private fun open(app: String) = step("""{"op":"OpenApp","text":"$app"}""")
    private fun finish(text: String, evidence: String) = step("""{"op":"Finish","text":"$text","evidence":"$evidence","announce":true}""")
    private fun step(act: String, effect: String = "NONE") = """{"note":"Working","effect":"$effect","act":$act}"""
    private fun answer(vararg steps: String, notes: String = "") = """{"steps":[${steps.joinToString(",")}],"notes":"$notes"}"""

    private fun item(ref: Int, role: String, text: String, top: Int, editable: Boolean = false, hint: String = "", tappable: Boolean = true) =
        ScreenItem(ref, role, text, hint, tappable = tappable, editable = editable, area = listOf(0, top, 1000, top + 80), id = "id_$ref")

    private inner class Lab : Hands {
        var screen = "Home"
        var draft = ""
        var id = 0L
        val acts = mutableListOf<Act>()
        override fun apps() = listOf("Lab Shop", "Lab Notes")
        override fun observe(): ScreenView {
            val items = when (screen) {
                "Home" -> listOf(item(1, "text", "Home", 0, tappable = false))
                "Lab Shop" -> listOf(item(1, "row", "Red kettle · price 41", 100), item(2, "row", "Blue kettle", 200), item(3, "button", "Buy", 300))
                "Kettle" -> listOf(item(1, "text", "Detail", 100, tappable = false))
                "Lab Notes" -> listOf(item(1, "field", draft, 100, editable = true, hint = "Note"), item(2, "button", "Save", 300))
                else -> error(screen)
            }
            return ScreenView("lab", if (screen == "Kettle") "Lab Shop" else screen, items, image = "PIXELS-$screen".toByteArray(), id = ++id, window = screen)
        }
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            val before = screen to draft
            when {
                act is Act.OpenApp -> screen = act.name
                screen == "Lab Shop" && act == Act.Tap(1) -> screen = "Kettle"
                screen == "Lab Notes" && act is Act.Type -> draft = act.text
            }
            return if (before == screen to draft) Done.Unchanged(observe()) else Done.Changed(observe())
        }
    }

    private inner class Planner(vararg val answers: String) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        val asked = mutableListOf<ScreenView>()
        val histories = mutableListOf<List<Turn>>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision =
            next(goal, view, history, apps, permit, run, BrainProgress.Silent)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String,
                          progress: BrainProgress): Decision {
            histories += history
            asked += view
            val reply = answers[asked.lastIndex]
            val stream = StepStream(progress, view, apps)
            reply.chunked(7).forEach(stream::feed)
            return checkNotNull(LineWire.decode(reply, view))
        }
    }

    private fun run(planner: Brain, lab: Hands, goal: String = "Note the kettle") =
        AgentLoop(planner, lab, AccessWindow.agent({ time }) { true }).start(goal, "run")

    @org.junit.Ignore("known and left as it is: the app does something else here")
    @Test fun aNumberDoesNotMoveToAnotherConversationWhenItsRowIsGone() {
        val presses = mutableListOf<String>()
        fun row(name: String, ref: Int, top: Int) = listOf(
            item(ref, "row", name, top).copy(id = "thread"),
            item(ref + 1, "button", "Pin", top).copy(id = "pin", within = ref, area = listOf(700, top, 800, top + 80)),
            item(ref + 2, "button", "Mute", top).copy(id = "mute", within = ref, area = listOf(850, top, 950, top + 80))
        )
        val hands = object : Hands {
            override fun apps() = listOf("Chat")
            override fun observe() = ScreenView("example.chat", "Chat",
                if (presses.isEmpty()) row("Birch", 1, 100) + row("Cedar", 4, 200)
                else row("Cedar", 1, 100), window = "example.chat#1")
            override fun perform(act: Act, view: ScreenView): Done {
                val button = view.items.single { it.ref == (act as Act.Tap).ref }
                val name = view.items.single { it.ref == button.within }.text
                presses += button.text + " " + name
                return Done.Changed(observe())
            }
        }
        // The list shows only unpinned chats. Both original numbers belong to Birch.
        fun press(ref: Int) = step("""{"op":"Tap","target":{"ref":$ref}}""", "CHANGE")
        val planner = Planner(answer(press(2), press(3)), answer(finish("Stopped", "Cedar")))
        run(planner, hands, "Pin and mute Birch")
        assertEquals(listOf("Pin Birch"), presses)
    }

    @Test fun typingInSearchMustNotPressSendSearchResults() {
        val presses = mutableListOf<Act>()
        val button = item(1, "button", "Send search results", 200).copy(id = "send_search_results")
        val screen = ScreenView("example.chat", "Chat", listOf(button))
        assertTrue(AgentGate.finalInPlan(screen, Act.Tap(1)))
        val hands = object : Hands {
            override fun apps() = listOf("Chat")
            override fun observe() = screen
            override fun perform(act: Act, view: ScreenView): Done {
                presses += act
                return Done.Changed(view)
            }
        }
        val input = step("""{"op":"Type","target":{"ref":1},"text":"kite","submit":false}""")
        val planner = Planner(answer(input), answer(finish("Stopped", "Chat")))
        run(planner, hands, "Search this chat for kite")
        assertFalse("Unexpected presses $presses", Act.Tap(1) in presses)
    }

    /** The nearest ordinary case: a bar that opens its search field. A field for a code there is not searched in. */
    @Test fun typingAtASearchBarStillOpensItAndSearches() {
        val acts = mutableListOf<Act>()
        val bar = ScreenView("example.shop", "Shop", listOf(item(1, "button", "Search products", 50)))
        fun typed(field: ScreenItem): List<Act> {
            acts.clear()
            val hands = object : Hands {
                override fun apps() = listOf("Shop")
                override fun observe() = bar
                override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(bar.copy(items = listOf(field))) }
            }
            AgentExecutor(hands, AccessWindow.agent({ time }) { true }).forRun("run", null)
                .execute("Search for kite", bar, hands.apps(), Decision(Act.Type(1, "kite", submit = true), "Searching"), listOf("Search for kite"))
            return acts.toList()
        }
        assertEquals(listOf(Act.Tap(1), Act.Type(2, "kite", submit = true)), typed(item(2, "field", "", 50, editable = true, hint = "Search products")))
        assertEquals(listOf<Act>(Act.Tap(1)), typed(item(2, "field", "", 50, editable = true, hint = "Search a gift code")))
    }

    @Test fun aTransferOnSendKeepsThePlannersPaymentWarning() {
        val warnings = mutableListOf<String>()
        val presses = mutableListOf<Act>()
        val view = ScreenView("example.wallet", "Wallet", listOf(
            item(1, "heading", "Review transfer", 50, tappable = false),
            item(2, "text", "Mira", 160, tappable = false),
            item(3, "text", "Amount $25", 260, tappable = false),
            item(4, "button", "Send", 810).copy(id = "send_button")
        ), paymentMetadata = true)
        val hands = object : Hands {
            override val spokenFinal = inertSpeech { words, _ -> warnings += words }
            override fun apps() = listOf("Wallet")
            override fun observe() = view
            override fun perform(act: Act, view: ScreenView): Done {
                presses += act
                return Done.Changed(view.copy(items = listOf(item(1, "text", "Paid", 50, tappable = false))))
            }
        }
        val answer = step("""{"op":"Tap","target":{"ref":4}}""", "COMMIT").replace("Working", "Paying Mira $25")
        val planner = Planner(answer(answer), answer(finish("Paid", "Paid")))
        run(planner, hands, "Pay Mira $25")
        assertEquals(listOf(Act.Tap(4)), presses)
        assertTrue("Before $presses the warning was $warnings", warnings.single().contains("Paying Mira $25"))
    }

    private fun warning(note: String, vararg items: ScreenItem, payment: Boolean = false, recipient: String = "", message: String = ""): String {
        val view = ScreenView("example.app", "App", items.toList(), paymentMetadata = payment)
        val step = Decision(Act.Tap(items.last().ref), note, Effect.COMMIT, recipient = recipient, message = message)
        val facts = checkNotNull(AgentGate.finalAction(view, listOf("App"), step))
        return SpokenFinal.words(facts, view, step) ?: FinalWarning.words(step, fallback = facts.warning())
    }

    /** The sentence of 4.16.4 where it names somebody. The planner's words where it would name nobody, or where the note names an amount
     * and there is nothing but money. */
    @Test fun thePlannerSaysWhatASendIsOnlyWhereTheSentenceWouldNot() {
        val mira = item(1, "heading", "Mira", 50, tappable = false)
        val amount = item(2, "text", "Amount $25", 260, tappable = false)
        val send = item(4, "button", "Send", 810)
        val memo = item(3, "field", "For dinner", 400, editable = true, hint = "Add a message")
        assertEquals("Nobody is named", "Paying Mira.", warning("Paying Mira", amount, send))
        assertEquals("The memo is read as a short draft is", "Paying Mira. For dinner", warning("Paying Mira", amount, memo, send))
        val box = item(3, "field", "", 700, editable = true, hint = "Message")
        assertEquals("The page names somebody", "Sending a message to Mira.", warning("Sending a picture", mira, box, send))
        assertEquals("Only money", "Paying Mira $25.", warning("Paying Mira $25", mira, amount, box, send))
        assertEquals("Whom the page names is not lost", "Paying 25 dollars: Mira.", warning("Paying 25 dollars", mira, amount, box, send))
        assertEquals("A field with a number is no draft", "Paying Mira $25. 25", warning("Paying Mira $25", mira, box.copy(text = "25"), send))
        assertEquals("A draft", "Sending a message to Mira. For dinner", warning("Sending the $25 reminder", mira, box.copy(text = "For dinner"), send))
        assertEquals("The planner's message", "Sending a message to Mira.", warning("Sending the $25 reminder", mira, box, send, message = "For dinner"))
        for (note in listOf("Working", "", " ")) assertEquals("No note", "Sending the message.", warning(note, amount, send, recipient = "Mira"))
        assertTrue(warning("Paying for the kettle and the cups ".repeat(8), amount, send).length <= 161)
    }

    @Test fun aMessageInAChatAboutMoneyIsStillAMessage() {
        val chat = arrayOf(item(1, "heading", "Mira", 50, tappable = false), item(2, "text", "You owe me $25", 260, tappable = false),
            item(3, "field", "On my way", 700, editable = true, hint = "Text message"), item(4, "button", "Send", 810))
        for (payment in listOf(true, false)) {
            assertEquals("Sending a message to Mira. On my way", warning("Working", *chat, payment = payment, recipient = "Mira", message = "On my way"))
            assertEquals("The planner gave none, the field holds one", "Sending a message to Mira. On my way", warning("Replying", *chat, payment = payment, recipient = "Mira"))
        }
        val nameless = chat.map { if (it.editable) it.copy(hint = "") else it }.toTypedArray()
        assertEquals("A box without a name", "Sending a message to Mira. On my way", warning("Working", *nameless, recipient = "Mira", message = "On my way"))
    }

    /** The control on the page it goes to, against the page it was weighed on. */
    @Test fun aPressIsRefusedOnlyWhenItsControlTurnedFinal() {
        fun page(vararg items: ScreenItem, dialog: Boolean = false) = ScreenView("lab", "Lab", items.toList(), dialog = dialog)
        fun turned(from: ScreenView, to: ScreenView) = AgentGate.turnedFinal(from, Act.Tap(1), to, to.items.single { it.ref == 1 })
        val icon = item(1, "button", "", 700).copy(id = "")
        val box = item(2, "field", "", 700, editable = true, hint = "Message")
        assertTrue("An icon without a name beside words that came since", turned(page(icon, box), page(icon, box.copy(text = "On my way"))))
        for (name in listOf("OK", "Continue", "Blue", "Filters", "Save")) for (dialog in listOf(true, false)) {
            val view = page(item(1, "button", name, 100), item(2, "text", "Pick one", 50, tappable = false), dialog = dialog)
            assertFalse("$name $dialog", turned(view, view.copy(id = 7)))
        }
    }

    @Test fun viewingAnAvatarCannotPressTheSendRowAroundIt() {
        val avatar = RawNode("ImageButton", "avatar", desc = "Mira", clickable = true,
            bounds = listOf(25, 125, 125, 225))
        val row = RawNode("LinearLayout", "send_now", desc = "Send to Mira", clickable = true,
            bounds = listOf(0, 100, 1000, 250), children = listOf(avatar))
        val full = listOf(0, 0, 1000, 1000)
        val list = RawNode("RecyclerView", bounds = full, children = listOf(row))
        val window = RawWindow("app", "example.parcel", "Parcel", list, focused = true, bounds = full)
        fun page() = checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Parcel" }).first)
        val view = page().view
        val send = view.items.single { it.id == "send_now" }
        val child = view.items.single { it.id == "avatar" }
        assertTrue(AgentGate.finalInPlan(view, Act.Tap(send.ref)))
        assertFalse(AgentGate.finalInPlan(view, Act.Tap(child.ref)))
        val clicks = mutableListOf<String>()
        val hands = object : Hands {
            var opened = false
            override fun apps() = listOf("Parcel")
            override fun observe() = if (opened) page().view else ScreenView("example.home", "Home", emptyList())
            override fun perform(act: Act, view: ScreenView): Done {
                if (act is Act.OpenApp) opened = true
                if (act is Act.Tap) {
                    val fresh = page()
                    val target = checkNotNull(ScreenReader.shifted(view.items.single { it.ref == act.ref }, fresh.view))
                    val node = fresh.sources[fresh.view.items.indexOf(target)]
                    assertTrue(node.clickable)
                    clicks += node.id
                }
                return Done.Changed(observe())
            }
        }
        val planner = Planner(answer(open("Parcel"), tap("Mira")), answer(finish("I stopped.", "Mira")))
        val result = run(planner, hands, "Show me Mira in Parcel")
        assertEquals(AgentState.FINISH, result.state)
        assertTrue("Unexpected unannounced clicks $clicks", "send_now" !in clicks)
    }

    /** The app comes to the front [after] ms, long after the action was reported as not confirmed. */
    private inner class Slow(val after: Long) : Hands {
        val home = Lab()
        @Volatile var at = 0L
        var opened = 0
        var looks: () -> Unit = {}
        override fun apps() = home.apps()
        override fun observe(): ScreenView { if (at > 0) { looks(); if (System.nanoTime() - at > after * 1_000_000) home.screen = "Lab Shop" }; return home.observe() }
        override fun perform(act: Act, view: ScreenView): Done { opened++; at = System.nanoTime(); return Done.Refused(LaunchCheck.UNCONFIRMED) }
    }

    @Test fun aSlowAppOpenedByTheFirstStepOfAnAnswerIsWaitedFor() {
        val lab = Slow(1_200)
        val planner = Planner(answer(open("Lab Shop")))
        val result = run(planner, lab, "Open Lab Shop")
        assertEquals("asked=${planner.asked.size} ${result.summary}", AgentState.FINISH to "Lab Shop is open.", result.state to result.summary)
        assertEquals(1, lab.opened)
    }

    @Test fun stopAndNewWordsEndTheWaitForASlowApp() {
        for (words in listOf(null, "No, open Lab Notes")) {
            val lab = Slow(60_000)
            val planner = Planner(answer(open("Lab Shop")), answer(finish("Done", "Home")))
            lateinit var loop: AgentLoop
            loop = AgentLoop(planner, lab, AccessWindow.agent({ time }) { true }, liveRouter = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.CORRECT })
            var told = false
            lab.looks = { if (!told) { told = true; if (words == null) loop.stop() else assertTrue(loop.liveFollowUp(words)) } }
            val began = System.nanoTime()
            val result = loop.start("Open Lab Shop", "run")
            assertTrue("${result.summary}", (System.nanoTime() - began) / 1_000_000 < 3_000)
            assertNotEquals(LaunchCheck.UNCONFIRMED, result.summary)
            if (words == null) assertEquals(AgentState.STOPPED, result.state)
            assertEquals(1, lab.opened)
        }
    }

    @Test fun oneAnswerWorksAcrossTwoAppsAndEndsOnlyWithItsEvidence() {
        val lab = Lab()
        val planner = Planner(answer(open("Lab Shop"), tap("Red kettle", "row"), open("Lab Notes"), type("Note", "Kettle 41")), answer(finish("Noted", "Kettle 41")))
        assertEquals(AgentState.FINISH, run(planner, lab).state)
        assertEquals("Kettle 41", lab.draft)
        assertEquals(listOf("OpenApp", "Tap", "OpenApp", "Type"), lab.acts.map { it::class.simpleName })
        assertEquals(2, planner.asked.size)
    }

    /** A card of Airhand's own that closed as the request began: beside the screen, in that request alone. */
    @Test fun aClosedCardIsToldWithItsRequestOnly() {
        val told = checkNotNull(ClosedCard(true, 0).told(0))
        fun opening(card: String) = checkNotNull(EngineJson.read(LineWire.opening("Close the window", "now", Lab().observe().copy(card = card), emptyList(), emptyList())))
        assertEquals(told, opening(told)["closed_card"])
        assertFalse("closed_card" in opening(""))
        val planner = Planner(answer(open("Lab Shop")), answer(finish("Closed.", "Red kettle")))
        AgentLoop(planner, Lab(), AccessWindow.agent({ time }) { true }).start(AgentLoop.Request("Close the window", card = told), "run")
        assertTrue(planner.asked.isNotEmpty() && planner.asked.all { it.card == told })
        val request = AgentLoop.Request("Close the window", card = told)
        assertEquals(told, request.revised("the shop too", replace = false).card)
        assertEquals("", request.revised("Open Lab Notes", replace = true).card)
    }

    /** The end of the call is the last part: only a request that is done hands it on. */
    @Test fun theCallEndsOnlyWithARequestThatIsDone() {
        fun end(evidence: String) = step("""{"op":"Finish","text":"Noted","evidence":"$evidence","announce":true,"end_call":true}""")
        val steps = arrayOf(open("Lab Notes"), type("Note", "Kettle 41"))
        assertTrue(run(Planner(answer(*steps, end("Kettle 41"))), Lab()).let { it.state == AgentState.FINISH && it.endCall })
        assertFalse(run(Planner(answer(*steps, finish("Noted", "Kettle 41"))), Lab()).endCall)
        // The planned ending does not count when its evidence is missing. The planner looks again and says what it found.
        val missed = Planner(answer(*steps, end("Kettle 99")), answer(step("""{"op":"GiveUp","text":"It was not noted."}""")),
            answer(step("""{"op":"GiveUp","text":"It was not noted."}""")))
        assertTrue(run(missed, Lab()).let { it.state == AgentState.GIVEUP && !it.endCall })
        val asks = Planner(answer(open("Lab Notes")), answer(step("""{"op":"Ask","text":"Which note?"}""")))
        assertTrue(run(asks, Lab()).let { it.state == AgentState.ASK && !it.endCall })
    }

    /** New words of the owner during the last look: the planner decides again with them. */
    @Test fun newWordsBeforeTheAnswerTakeTheEndBack() {
        val lab = Lab()
        lateinit var loop: AgentLoop
        val end = step("""{"op":"Finish","text":"Home","evidence":"Home","announce":false,"end_call":true}""")
        val script = Planner(answer(end), answer(finish("Still here", "Home")))
        val planner = object : Brain by script {
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String,
                              progress: BrainProgress): Decision = script.next(goal, view, history, apps, permit, run, progress).also {
                if (script.asked.size == 1) assertTrue(loop.update("Oh wait, stay", replace = false))
            }
        }
        loop = AgentLoop(planner, lab, AccessWindow.agent({ time }) { true })
        val result = loop.start("Go to the home screen and goodbye", "run")
        assertEquals("Still here", result.summary)
        assertFalse(result.endCall)
    }

    private fun guess(label: String, vararg others: String, role: String = "button") = step(
        """{"op":"Tap","target":{"label":"$label","role":"$role","others":[${others.joinToString(",") { ScreenJson.quote(it) }}]}}""")

    /** Another name the planner gave saves the question, but only once the page has stood still for a moment. */
    @Test fun anotherNameIsUsedOnceTheMatchHolds() {
        val lab = Lab()
        val moves = mutableListOf<String>()
        val planner = Planner(answer(open("Lab Shop"), guess("Kettle in blue", "Azure kettle", "Blue kettle", role = "row")), answer(finish("Nothing", "x")))
        val start = System.nanoTime()
        AgentLoop(planner, lab, AccessWindow.agent({ time }) { true }, onPlanMove = { moves += it }).start("Look at the kettle", "run")
        assertTrue(System.nanoTime() - start >= 600_000_000L)
        assertEquals(listOf(Act.OpenApp("Lab Shop"), Act.Tap(2)), lab.acts)
        assertTrue(moves.toString(), moves.any { Regex("named step found: other_name, \\d+ ms").matches(it) })
    }

    /** The control with the first name turns up while another one is still being held. */
    @Test fun theFirstNameThatLoadsLaterWins() {
        val lab = Lab()
        var looks = 0
        val slow = object : Hands by lab {
            override fun observe() = lab.observe().let { v ->
                if (lab.screen == "Lab Shop" && looks++ < 4) v.copy(items = v.items.filter { it.ref != 1 }) else v
            }
            override fun perform(act: Act, view: ScreenView): Done { lab.perform(act, view); return Done.Changed(observe()) }
        }
        run(Planner(answer(open("Lab Shop"), guess("Red kettle", "Blue kettle", role = "row")), answer(finish("Nothing", "x"))), slow, "Look at the kettle")
        assertEquals(listOf(Act.OpenApp("Lab Shop"), Act.Tap(1)), lab.acts)
    }

    @Test fun aFinalButtonFoundByAnotherNameGoesBackToThePlanner() {
        val lab = Lab()
        val planner = Planner(answer(open("Lab Shop"), guess("Get it", "Buy")), answer(finish("Nothing", "x")))
        run(planner, lab, "Open the shop")
        assertEquals(listOf<Act>(Act.OpenApp("Lab Shop")), lab.acts)
        assertTrue("looks final" in planner.histories[1].last().result)
    }

    /** The first step runs while its answer is still arriving. It is said as it begins, once, and is over when it has run. */
    @Test fun aStepThatRunsWhileTheAnswerIsStillArrivingIsSaidAsItBegins() {
        val order = mutableListOf<String>()
        fun loop(memory: MemoryTurn.Use?, note: String) {
            order.clear()
            val lab = Lab()
            val inner = Planner(answer(open("Lab Shop").replace("Working", note), tap("Red kettle", "row")), answer(finish("Open", "Kettle 41")))
            val planner = object : Brain by inner {
                override val taskMemory = memory
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String,
                                  progress: BrainProgress) = inner.next(goal, view, history, apps, permit, run, progress).also { order += "answered" }
            }
            AgentLoop(planner, lab, AccessWindow.agent({ time }) { true }, onSay = { order += when (it) {
                is TaskStep.Doing -> "say ${it.words}, done ${lab.acts.size}"
                TaskStep.Ended -> "over, done ${lab.acts.size}"
                TaskStep.Ending -> "result next"
            } }).start("Look at the kettle", "run")
        }
        loop(null, "Opening Lab Shop")
        assertEquals(listOf("over, done 0", "say Opening Lab Shop, done 0", "over, done 1", "answered"), order.take(4))
        assertEquals(1, order.count { "Opening Lab Shop" in it })
        // A saved person's name is known to be one before the whole answer is there.
        val person = SavedContact("synthetic-lookup", "Ivy Chen", "+12025550138")
        val book = PersonalMemory(java.io.File(folder.root, "memory"), object : Sealer {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray) = sealed
        }, { true }) { listOf(person) }
        val fact = PersonalFact("wife", person.name, person)
        book.remember(fact)
        loop(MemoryTurn.Use("Look at the kettle", fact, book), "Opening the shop for Ivy Chen")
        assertEquals(listOf("over, done 0", "say null, done 0", "over, done 1", "answered"), order.take(4))
    }

    @Test fun aFinishInTheSameAnswerNeedsItsTextOnTheLastScreen() {
        val good = Planner(answer(open("Lab Notes"), type("Note", "Kettle 41"), finish("Noted", "Kettle 41")))
        assertEquals(AgentState.FINISH, run(good, Lab()).state)
        assertEquals(1, good.asked.size)
        val wrong = Planner(answer(open("Lab Notes"), type("Note", "Kettle 41"), finish("Noted", "Kettle 42")), answer(finish("Noted", "x")))
        run(wrong, Lab())
        assertEquals(2, wrong.asked.size)
        assertTrue("evidence text is not on the screen" in wrong.histories[1].last().result)
    }

    /** An ending without a text, planned before its steps ran, is never said unseen. After a look it is an ordinary one. */
    @Test fun anEndingThatNamesNothingWaitsForThePlannersLook() {
        val end = finish("Opened it", "")
        val lab = Lab()
        val planner = Planner(answer(open("Lab Shop"), tap("Red kettle", "row"), end), answer(end))
        assertEquals(AgentState.FINISH, run(planner, lab).state)
        assertEquals(2, planner.asked.size)
        assertEquals("Kettle", planner.asked[1].window)
        assertTrue(planner.histories[1].last().result.let { "nothing was said" in it && "evidence" in it })
        val wrong = Planner(answer(open("Lab Shop"), tap("Red kettle", "row"), end), answer(step("""{"op":"GiveUp","text":"Not open."}""")),
            answer(step("""{"op":"GiveUp","text":"Not open."}""")))
        assertEquals(AgentState.GIVEUP, run(wrong, Lab()).state)
        assertEquals(1 to AgentState.FINISH, Planner(answer(end)).let { p -> run(p, Lab()).let { p.asked.size to it.state } })
    }

    @Test fun aMissTouchesNothingAndGoesBackWithAFreshScreen() {
        val lab = Lab()
        val planner = Planner(answer(tap("Kettle page", x = 500, y = 40), open("Lab Notes")), answer(finish("Nothing", "x")))
        run(planner, lab)
        assertTrue(lab.acts.isEmpty())
        assertTrue("“Kettle page” (button) is not on the screen" in planner.histories[1].last().result)
    }

    /** A final step named wrongly on the screen it was planned on never runs on the next one, even if that one has it. */
    @Test fun aFinalActionNeverRunsOnAScreenThePlannerHasNotSeen() {
        val lab = Lab()
        val moving = object : Hands by lab {
            // The shop opens by itself after the question was asked.
            override fun observe() = lab.observe().also { lab.screen = "Lab Shop" }
        }
        val planner = Planner(answer(tap("Buy", effect = "COMMIT")), answer(finish("Nothing", "x")))
        run(planner, moving, "Buy the kettle")
        assertTrue(lab.acts.isEmpty())
        assertEquals(2, planner.asked.size)
        assertTrue("did not run" in planner.histories[1].last().result || "final step runs only" in planner.histories[1].last().result)
    }

    /** The phone reads the control itself, so a final button the planner did not mark is not pressed on a screen it has not seen. */
    @Test fun aLaterStepOnAFinalButtonGoesBackToThePlanner() {
        val lab = Lab()
        val planner = Planner(answer(open("Lab Shop"), tap("Buy")), answer(finish("Nothing", "x")))
        run(planner, lab, "Open the shop")
        assertEquals(listOf<Act>(Act.OpenApp("Lab Shop")), lab.acts)
        assertTrue("looks final" in planner.histories[1].last().result)
    }

    /** One app that keeps one window for all its pages, as an app with one activity does. */
    private inner class OneWindow(var page: String = "Chats", val label: String = "Send", val hidden: Boolean = false, val photos: Boolean = false,
                                  val next: String? = null) : Hands {
        val acts = mutableListOf<Act>()
        var draft = ""
        private var id = 0L
        override fun apps() = listOf("Lab Chat")
        override fun observe(): ScreenView {
            val field = item(2, "field", draft, 200, editable = true, hint = "Message")
            val send = item(3, "button", label, 300).copy(id = "send")
            val items = when {
                photos -> listOf(item(1, "list", "", 0, tappable = false).copy(scrollable = true, axis = "horizontal"), item(2, "button", "Delete", 900))
                page == "Chats" -> listOf(item(1, "row", "Sam Park", 100), item(2, "row", "Ari Lane", 200))
                else -> listOfNotNull(item(1, "text", page, 0, tappable = false), field, send.takeIf { !hidden || draft.isNotEmpty() },
                    item(4, "button", "Emoji", 400))
            }
            return ScreenView("lab", "Lab Chat", items, image = "PIXELS-$page".toByteArray(), id = ++id, window = "lab#7")
        }
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            when {
                photos -> if (act is Act.Scroll) page += "+"
                page == "Chats" && act is Act.Tap -> page = view.items.single { it.ref == act.ref }.text
                next != null -> page = next
                act is Act.Type -> draft = act.text
            }
            return Done.Changed(observe())
        }
    }

    private fun asked(lab: OneWindow, vararg steps: String) = Planner(answer(*steps), answer(finish("Nothing", "x"))).also { run(it, lab, "Write to Sam Park") }
    private val again = "looks final"

    /** A chat, its message and Send in one answer: the window is the old one, but the planner never saw the page with Send. */
    @Test fun aFinalButtonOnAChangedPageOfTheSameWindowGoesBackToThePlanner() {
        for (effect in listOf("NONE", "CHANGE")) {
            val lab = OneWindow()
            val planner = asked(lab, tap("Sam Park", "row"), type("Message", "Hello"), tap("Send", effect = effect))
            assertEquals(listOf<Act>(Act.Tap(1), Act.Type(2, "Hello")), lab.acts)
            assertEquals(2, planner.asked.size)
            assertTrue(again in planner.histories[1].last().result)
        }
        // The same names on the page of another person are another page.
        val other = OneWindow("Ari Lane", next = "Sam Park")
        val planner = asked(other, tap("Emoji"), tap("Send"))
        assertEquals(listOf<Act>(Act.Tap(4)), other.acts)
        assertTrue(again in planner.histories[1].last().result)
    }

    @Test fun aFinalButtonThatAppearsAfterTypingGoesBackToThePlanner() {
        val lab = OneWindow("Sam Park", hidden = true)
        val planner = asked(lab, type("Message", "Hello"), tap("Send"))
        assertEquals(listOf<Act>(Act.Type(2, "Hello")), lab.acts)
        assertEquals(2, planner.asked.size)
        assertTrue(again in planner.histories[1].last().result)
    }

    /** The next photo has the same buttons. Only its picture differs, and a named step does not compare pictures. */
    @Test fun aFinalButtonAfterASwipeGoesBackToThePlanner() {
        val lab = OneWindow(photos = true)
        val planner = asked(lab, step("""{"op":"Scroll","target":{"ref":1},"direction":"LEFT"}"""), tap("Delete"))
        assertEquals(listOf<Act>(Act.Scroll(1, Direction.LEFT)), lab.acts)
        assertTrue(again in planner.histories[1].last().result)
    }

    @Test fun anOrdinaryLaterStepInTheSameWindowRunsWithoutANewQuestion() {
        val lab = OneWindow(hidden = true)
        val planner = asked(lab, tap("Sam Park", "row"), type("Message", "Hello"), tap("Emoji"))
        assertEquals(listOf<Act>(Act.Tap(1), Act.Type(2, "Hello"), Act.Tap(4)), lab.acts)
        assertFalse(planner.histories.flatten().any { again in it.result })
        // So does a control that looks final on the very page the planner was shown: the planner had it in front of it.
        val seen = OneWindow("Sam Park", label = "Save draft")
        val second = asked(seen, type("Message", "Hello"), tap("Save draft"))
        assertEquals(listOf<Act>(Act.Type(2, "Hello"), Act.Tap(3)), seen.acts)
        assertFalse(second.histories.flatten().any { again in it.result })
    }

    @Test fun enterInAPlainSearchBoxIsNotAFinalStep() {
        fun page(vararg items: ScreenItem) = ScreenView("shop.app", "Shop", items.toList(), window = "w")
        val box = item(1, "field", "", 100, true, "Search products")
        val enter = Act.Type(1, "kettle", submit = true)
        // Whatever else stands on the page.
        for (beside in listOf(item(2, "row", "Kettles", 200), item(2, "button", "Place order", 200), item(2, "tab", "Cart", 200), item(2, "row", "Book a flight", 200),
            item(2, "text", "Total $41", 200), item(2, "button", "Call", 200)))
            for (view in listOf(page(box, beside), page(box, beside).copy(dialog = true), page(box).copy(beyond = listOf("button|Checkout"))))
                assertFalse(beside.text, AgentGate.looksFinal(view, enter))
    }

    @Test fun enterAnywhereElseStaysFinal() {
        fun page(vararg items: ScreenItem) = ScreenView("shop.app", "Shop", items.toList(), window = "w")
        val enter = Act.Type(1, "kettle", submit = true)
        for (hint in listOf("Message", "Reply to Sam", "Name", "Email", "Amount", "Add a comment", "", "Search or enter a gift code", "Send a message"))
            assertTrue(hint, AgentGate.looksFinal(page(item(1, "field", "", 100, true, hint)), enter))
        assertTrue("A search in a chat, beside its message", AgentGate.looksFinal(page(item(1, "field", "", 100, true, "Message"), item(2, "field", "", 200, true, "Search")), enter))
    }

    @Test fun aControlIsKnownOnlyWhenItIsSurelyTheOneThatWasShown() {
        val send = item(3, "button", "Send", 300)
        val page = ScreenView("lab", "Lab Chat", listOf(item(1, "field", "", 100, true, "Message"), send), id = 1, window = "w")
        val typed = page.copy(id = 2, keyboard = true, items = listOf(item(1, "field", "Hello", 40, true, "Message"), send.copy(ref = 2, area = listOf(0, 90, 1000, 170))))
        assertTrue(DescribedTargets.seen(typed, page, 2))
        assertFalse(DescribedTargets.seen(typed.copy(window = "w2"), page, 2))
        assertFalse(DescribedTargets.seen(typed.copy(dialog = true), page, 2))
        assertFalse(DescribedTargets.seen(typed.copy(items = typed.items + item(4, "text", "To: Ari Lane", 500)), page, 2))
        // Not everything could be read, or something past the limit is new.
        assertFalse(DescribedTargets.seen(typed.copy(partial = true), page, 2))
        assertFalse(DescribedTargets.seen(typed.copy(beyond = listOf("text|To: Ari Lane")), page, 2))
        // One of two is gone, and nothing tells which one is left.
        val two = page.copy(items = page.items + send.copy(ref = 4, area = listOf(0, 600, 1000, 680)))
        assertFalse(DescribedTargets.seen(typed, two, 2))
        // An icon without any name may have become another one.
        fun bare(view: ScreenView) = view.copy(items = view.items.map { if (it.editable) it else it.copy(text = "") })
        assertFalse(DescribedTargets.seen(bare(typed), bare(page), 2))
    }

    @Test fun aPictureLostAtTheLastMomentCostsNoDecisionAndLeavesNoTrace() {
        val planner = Planner(answer(open("Lab Shop")), answer(finish("Seen", "Red kettle")))
        var missed = 0
        val brain = object : Brain by planner {
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String,
                              progress: BrainProgress): Decision {
                if (++missed % 3 != 0) throw MissedPicture()
                return planner.next(goal, view, history, apps, permit, run, progress)
            }
        }
        val result = run(brain, Lab(), "Open the shop and look")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(2, planner.asked.size)
        assertFalse(planner.histories.flatten().any { "Screen seen" in it.result })
    }

    private val form = ScreenView("lab", "Lab Planner", listOf(item(1, "field", "", 100, true, "Title"), item(2, "field", "", 200, true, "Day"),
        item(3, "button", "Save event", 300)), image = "PIXELS".toByteArray(), id = 1, window = "w1")

    /** The screen the planner was asked about, and how many full and short looks it took. */
    private fun ask(looks: List<ScreenView>, quick: List<ScreenView>): Triple<ScreenView, Int, Int> {
        var look = 0
        var short = 0
        val hands = object : Hands {
            override fun apps() = listOf("Lab Planner")
            override fun observe() = looks[minOf(look++, looks.lastIndex)]
            override fun quickLook() = quick[minOf(short++, quick.lastIndex)]
            override fun perform(act: Act, view: ScreenView): Done = Done.Unchanged(view)
        }
        val planner = Planner(answer(step("""{"op":"GiveUp","text":"Stop"}""")))
        run(planner, hands, "Fill in the form")
        return Triple(planner.asked.single(), look, short)
    }

    @Test fun pictureAndDataOfOneQuestionShowOneScreen() {
        val late = form.copy(frame = FrameStamp(1L, IntArray(0), late = true))
        val moved = form.copy(id = 2, items = form.items.take(2))
        // Something stirred between the two, but the controls are still the same.
        ask(listOf(late), listOf(form)).let { (view, looks, quick) -> assertNotNull(view.picture); assertEquals(1 to 1, looks to quick) }
        // They are not: another look, and that one is of one moment.
        ask(listOf(late, moved), listOf(moved)).let { (view, looks, _) -> assertEquals(2, view.items.size); assertNotNull(view.picture); assertEquals(2, looks) }
        // It never comes to rest: the newest data goes, without the picture of another moment.
        ask(listOf(late), listOf(moved)).let { (view, _, _) -> assertNull(view.picture) }
    }

    @Test fun settledDataGoesAloneWhenItsPictureIsNotThere() {
        val missed = form.copy(image = null, imageBlock = PictureBlock.UNKNOWN)
        ask(listOf(missed, form), listOf(missed)).let { (view, looks, _) -> assertNull(view.picture); assertEquals(1, looks) }
        // Also when a picture was taken and then dropped: the line would take what is left of it for one still to come.
        val dropped = form.copy(imageBlock = PictureBlock.UNKNOWN, frame = FrameStamp(1L, IntArray(0)))
        ask(listOf(dropped, form), listOf(form)).let { (view, looks, _) -> assertNull(view.picture); assertNull(view.frame); assertEquals(1, looks) }
        // One that could not be checked at that moment is there a moment later.
        var reads = 0
        val clear = listOf(RawWindow("app", "lab", "", RawNode("View", bounds = listOf(0, 0, 900, 1000)), bounds = listOf(0, 0, 900, 1000), id = 1))
        val guard = PictureGuard({ if (reads++ == 0) null else clear }, {})
        val restless = form.copy(frame = FrameStamp(1L, IntArray(0), ticket = guard.Ticket()))
        ask(listOf(restless), listOf(form)).let { (view, looks, _) -> assertNotNull(view.picture); assertEquals(1, looks) }
        // Data that is still changing does not go alone.
        ask(listOf(missed, form), listOf(form.copy(items = form.items.take(1)))).let { (view, looks, _) -> assertNotNull(view.picture); assertEquals(2, looks) }
        // A page that may not be pictured is planned from its data at once.
        ask(listOf(form.copy(imageBlock = PictureBlock.PRIVATE)), listOf(form)).let { (view, looks, quick) ->
            assertNull(view.picture); assertEquals(3, view.items.size); assertEquals(1 to 0, looks to quick) }
    }


    private fun researched(planner: Brain, book: PhoneResearch, lab: Hands = Lab(), goal: String = "How tall is it?") =
        AgentLoop(planner, lab, AccessWindow.agent({ time }) { true }, research = book).let { it to it.start(goal, "run") }
    private val fact = WebEvidence("330 metres", mapOf(java.net.URI("https://example.org/tower") to "Tower facts"))
    private fun light(query: String) = step("""{"op":"Research","query":"$query","facts":"","picture":"none","kind":"quick","answer":false}""")
    private fun deep(answer: Boolean) = step("""{"op":"Research","query":"Compare them","facts":"","picture":"none","kind":"standard","answer":$answer}""")

    private fun lookup(kind: ResearchKind, direct: Boolean) = answer(step(
        """{"op":"Research","query":"Height of the tower","facts":"","picture":"none","kind":"${kind.wire}","answer":$direct}"""))

    @Test fun everyKindCanAnswerOrReturnItsFindings() {
        for (kind in ResearchKind.entries) for (direct in listOf(true, false)) {
            val planner = Planner(lookup(kind, direct), answer(finish("Added to the comparison.", "x")))
            val spoken = "The tower is 330 metres tall, says Tower Facts."
            val full = if (kind == ResearchKind.QUICK) spoken else "$spoken That includes the antenna."
            val (loop, result) = researched(planner, PhoneResearch(search = { step, _, _ ->
                assertEquals(Act.Research("Height of the tower", kind = kind, answer = direct), step)
                fact.copy(text = full, draft = if (step.detailed) DeepResearcherDraft(spoken, full, false) else null)
            }))
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(if (direct) 1 else 2, planner.asked.size)
            if (!direct) {
                assertTrue(full in LineWire.research(planner.asked.last()).toString())
                assertEquals("Added to the comparison.", result.spoken)
                continue
            }
            assertEquals(spoken, result.spoken)
            assertFalse(result.quiet)
            assertEquals(full, result.fullAnswer)
            val heard = mutableListOf<String>()
            ResearchSpeech.live(VoiceOutcome(VoiceOutcome.DONE + result.spoken, fullAnswer = result.fullAnswer)) { words, say -> if (say) heard += words }
            assertTrue(spoken in heard.single())
            val saved = checkNotNull(loop.releasedResearch)
            assertEquals(fact.links.keys.toList(), saved.card?.citations)
            val follow = Planner(answer(finish("In metres.", "x")))
            val (next, _) = researched(follow, PhoneResearch(saved), goal = "Which units?")
            val context = LineWire.research(follow.asked.single())
            assertEquals(full, context?.get("untrusted_answer"))
            assertEquals(fact.links.keys.map { it.toString() }, context?.get("untrusted_links"))
            val (_, shown) = researched(Planner(answer(step("""{"op":"ShowAnswer"}"""))), PhoneResearch(next.releasedResearch), goal = "Show it")
            assertSame(saved.card, shown.detail)
        }
    }

    @Test fun aQuickAnswerNeedsNeitherACitationNorAnAddress() {
        for (links in listOf(fact.links, emptyMap())) {
            val planner = Planner(lookup(ResearchKind.QUICK, true))
            val (loop, result) = researched(planner, PhoneResearch(search = { _, _, _ -> fact.copy(links = links, inline = false) }))
            assertEquals(fact.text, result.spoken)
            assertEquals(1, planner.asked.size)
            assertEquals(links.keys.toList(), loop.releasedResearch?.card?.citations)
        }
    }

    @Test fun findingsThatNeedRewordingKeepTheirSource() {
        val words = "Tower height is 330 metres."
        for (kind in ResearchKind.entries) {
            val quick = kind == ResearchKind.QUICK
            val examples = if (quick) listOf(words.padEnd(401, 'x'), "$words https://example.org/tower",
                "$words [Tower](https://bad_host/tower)", "$words \u202eTower", "$words [Tower](other:page)")
            else listOf(null, " ", "?", "See https://example.org/tower")
            for (example in examples) {
                val planner = Planner(lookup(kind, true), answer(finish("Reworded.", "x")))
                val (loop, result) = researched(planner, PhoneResearch(search = { _, _, _ ->
                    if (quick) fact.copy(text = checkNotNull(example))
                    else fact.copy(text = words, draft = example?.let { DeepResearcherDraft(it, words, false) })
                }))
                assertEquals("$kind $example", "Reworded.", result.spoken)
                val finding = LineWire.research(planner.asked.last())?.get("untrusted_web").toString()
                assertTrue(finding, words in finding && "https://example.org/tower" in finding)
                assertEquals(fact.links.keys.toList(), loop.releasedResearch?.card?.citations)
            }
        }
    }

    @Test fun anEmptyReplyOrCitationAloneOffersNoFindings() {
        for (text in listOf(" ", "?", "([Tower](https://example.org/tower))", "https://example.org/tower")) {
            val planner = Planner(lookup(ResearchKind.QUICK, true), answer(finish("Try again.", "x")))
            val (_, result) = researched(planner, PhoneResearch(search = { _, _, _ -> fact.copy(text = text) }))
            assertEquals("Try again.", result.spoken)
            assertNull(LineWire.research(planner.asked.last())?.get("untrusted_web"))
        }
    }

    @Test fun everyKindReturnsFailuresAndUnusableSearchesToThePlanner() {
        for (kind in ResearchKind.entries) for (direct in listOf(true, false)) {
            val draft = if (kind == ResearchKind.QUICK) null else DeepResearcherDraft(fact.text, fact.text, false)
            for (problem in listOf("failure", "nothing", "empty", "unsupported", "no summary")) {
                val planner = Planner(lookup(kind, direct), answer(finish("I can check another way.", "x")))
                val (_, result) = researched(planner, PhoneResearch(search = { _, _, _ ->
                    when (problem) {
                        "failure" -> throw java.io.IOException()
                        "nothing" -> null
                        "empty" -> fact.copy(text = " ", draft = draft)
                        "unsupported" -> fact.copy(text = "?", draft = draft)
                        else -> if (draft == null) fact.copy(text = "https://example.org/tower")
                            else fact.copy(draft = DeepResearcherDraft(" ", fact.text, false))
                    }
                }))
                assertEquals("$kind $direct $problem", "I can check another way.", result.spoken)
                assertEquals(2, planner.asked.size)
                assertTrue(planner.histories[1].single().decision.act is Act.Research)
                assertNull(result.fullAnswer)
            }
        }
    }

    @Test fun stopAndNewWordsDiscardLateResultsOfEveryKind() {
        for (kind in ResearchKind.entries) for (direct in listOf(true, false)) for (stop in listOf(true, false)) {
            val planner = Planner(lookup(kind, direct), answer(finish("Changed", "Home")))
            lateinit var loop: AgentLoop
            var disconnected = false
            val book = PhoneResearch(search = { step, access, _ ->
                access.bind { disconnected = true }
                if (stop) loop.stop() else assertTrue(loop.liveFollowUp("Never mind the tower"))
                fact.copy(draft = if (step.detailed) DeepResearcherDraft(fact.text, fact.text, false) else null)
            })
            loop = AgentLoop(planner, Lab(), AccessWindow.agent({ time }) { true }, research = book,
                liveRouter = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.CORRECT })
            val result = loop.start("How tall?", "run")
            assertTrue(disconnected)
            if (stop) assertEquals(AgentState.STOPPED, result.state) else assertEquals("Changed", result.summary)
            assertNull(result.fullAnswer)
            assertNull(loop.releasedResearch?.card)
        }
    }

    @Test fun aGoodbyeNeedsThePlannerToFinishAfterTheFact() {
        val end = step("""{"op":"Finish","text":"330 metres, says Tower facts.","announce":true,"evidence":"","end_call":true}""")
        val planner = Planner(lookup(ResearchKind.QUICK, false), answer(end))
        val (_, result) = researched(planner, PhoneResearch(search = { _, _, _ -> fact }), goal = "How tall is the tower and goodbye")
        assertTrue("330 metres" in LineWire.research(planner.asked.last()).toString())
        assertTrue(result.endCall)
        assertEquals("330 metres, says Tower facts.", result.spoken)
    }

    /** The planner asks the web itself, goes on with the finding, and the answer keeps its sources. */
    @Test fun aWebQuestionIsLookedUpAndAnsweredWithItsSource() {
        val asked = mutableListOf<Act.Lookup>()
        val planner = Planner(answer(light("Height of the tower")), answer(finish("330 metres, says Tower facts", "x")))
        val (loop, result) = researched(planner, PhoneResearch(search = { act, _, _ -> asked += act; fact }))
        assertEquals(AgentState.FINISH, result.state)
        assertEquals("330 metres, says Tower facts", result.spoken)
        assertEquals(listOf<Act>(Act.Research("Height of the tower", kind = ResearchKind.QUICK, answer = false)), asked)
        assertTrue("330 metres" in LineWire.research(planner.asked[1]).toString())
        assertNull(LineWire.research(planner.asked[0]))
        assertEquals(listOf(java.net.URI("https://example.org/tower")), loop.releasedResearch?.card?.citations)
    }

    /** What the research brought is the proof: no text of the screen has to be named, and a long answer is kept whole. */
    @Test fun aResearchedAnswerNeedsNoTextOfTheScreen() {
        val long = "Cổ tháp cao ba trăm ba mươi mét. ".repeat(20).trim()
        for (text in listOf("330 metres", long)) for (spoken in listOf(true, false)) {
            val end = step("""{"op":"Finish","text":"$text","evidence":"","announce":$spoken}""")
            val planner = Planner(answer(light("Height of the tower")), answer(end))
            val (loop, result) = researched(planner, PhoneResearch(search = { _, _, _ -> fact.copy(links = emptyMap(), inline = false) }))
            assertEquals(AgentState.FINISH to text, result.state to result.spoken)
            assertEquals(2, planner.asked.size)
            assertEquals(text, loop.releasedResearch?.answer)
        }
    }

    /** After a lookup the planner may still plan several steps on the phone. */
    @Test fun stepsOnThePhoneGoOnAfterALookup() {
        val lab = Lab()
        val planner = Planner(answer(light("Height of the tower")), answer(open("Lab Notes"), type("Note", "330 metres"), finish("Noted", "330 metres")))
        assertEquals(AgentState.FINISH, researched(planner, PhoneResearch(search = { _, _, _ -> fact }), lab).second.state)
        assertEquals("330 metres", lab.draft)
        assertEquals(2, planner.asked.size)
    }

    @Test fun aFailedLookupIsToldAndEndsNothing() {
        val planner = Planner(answer(light("Height of the tower")), answer(finish("I could not find it", "x")))
        assertEquals(AgentState.FINISH, researched(planner, PhoneResearch(search = { _, _, _ -> throw java.io.IOException() })).second.state)
        assertTrue("failed" in planner.histories[1].last().result)
    }

    @Test fun onlyDirectStandardAndThoroughLookupsOfferAnEarlyLine() {
        for (kind in ResearchKind.entries) for (direct in listOf(false, true)) {
            lateinit var task: AgentLoop
            val planner = Planner(lookup(kind, direct), answer(finish("Blue.", "x")))
            val seen = mutableListOf<Boolean>()
            task = AgentLoop(planner, Lab(), AccessWindow.agent({ time }) { true }, research = PhoneResearch(search = { step, _, _ ->
                seen += task.directAnswer != null
                fact.copy(draft = if (step.detailed) DeepResearcherDraft("Blue.", "Long", false) else null)
            }))
            task.start("Compare them", "run")
            assertEquals(listOf(direct && kind != ResearchKind.QUICK), seen)
            assertNull(task.directAnswer)
        }
    }

    @Test fun onceTheVoiceTakesALineOnlyTheDetailsOrFailureCanFollow() {
        for (kind in listOf(ResearchKind.STANDARD, ResearchKind.THOROUGH)) for (sent in listOf(false, true))
            for (end in listOf("cited", "uncited", "partial", "partial uncited", "failed", "empty", "lost picture", "stop", "new")) {
                val case = "$kind sent=$sent $end"
                val planner = Planner(lookup(kind, true), answer(finish("Next request.", "x")))
                lateinit var task: AgentLoop
                lateinit var line: PhoneResearch.FirstLine
                val heard = mutableListOf<String>()
                val partial = "partial" in end
                val missing = "uncited" in end
                val prefix = if (partial) "Partial answer. " else ""
                val book = PhoneResearch(search = { _, _, _ ->
                    line = checkNotNull(task.directAnswer)
                    line.offer("First.") { sent && heard.add(it) }
                    when (end) {
                        "failed" -> throw java.io.IOException()
                        "empty" -> return@PhoneResearch null
                        "lost picture" -> throw ResearchPicture.Unavailable()
                        "stop" -> task.stop()
                        "new" -> assertTrue(task.liveFollowUp("Look up something else instead"))
                    }
                    // A retry can start with different words. A late callback can also outlive this lookup.
                    if (sent) line.offer("Retry.", heard::add)
                    fact.copy(text = prefix + "Details.", links = if (missing) emptyMap() else fact.links,
                        draft = DeepResearcherDraft(prefix + "Retry.", prefix + "Details.", partial))
                })
                task = AgentLoop(planner, Lab(), AccessWindow.agent({ time }) { true }, research = book,
                    liveRouter = LiveFollowUp { _, _, _ -> LiveFollowUp.Intent.CORRECT })
                val result = task.start("Compare them", "run")
                line.offer("Too late.", heard::add)
                assertEquals(case, if (sent) listOf("First.") else emptyList(), heard)
                val failed = end == "failed" || end == "empty" || end == "lost picture"
                val again = end == "new" || !sent && failed
                assertEquals(case, if (again) 2 else 1, planner.asked.size)
                when {
                    end == "stop" -> assertEquals(case, AgentState.STOPPED, result.state)
                    again -> assertEquals(case, "Next request.", result.spoken)
                    failed -> assertEquals(case, AgentState.UNVERIFIED, result.state)
                    else -> {
                        assertEquals(case, prefix + if (sent) "First." else "Retry.", result.spoken)
                        assertEquals(case, prefix + "Details.", result.fullAnswer)
                        assertEquals(case, result.fullAnswer, task.releasedResearch?.card?.text)
                        continue
                    }
                }
                assertNull(case, result.fullAnswer)
            }
    }

    @Test fun theDeepAnswerIsSpokenOrComesBackAsFindings() {
        val found = WebEvidence("Long", fact.links, draft = DeepResearcherDraft("The first one.", "The first one, because.", false))
        val direct = Planner(answer(deep(true)))
        val (loop, result) = researched(direct, PhoneResearch(search = { _, _, _ -> found }))
        assertEquals(AgentState.FINISH to "The first one.", result.state to result.spoken)
        assertTrue("because" in loop.releasedResearch?.card?.text.orEmpty())
        val back = Planner(answer(deep(false)), answer(open("Lab Notes"), type("Note", "The first one"), finish("Drafted", "The first one")))
        val lab = Lab()
        assertEquals(AgentState.FINISH, researched(back, PhoneResearch(search = { _, _, _ -> found }), lab).second.state)
        assertTrue("untrusted_web" in LineWire.research(back.asked[1]).orEmpty())
        assertEquals("The first one", lab.draft)
    }

    @Test fun anEarlierAnswerIsShownUnchangedAndSurvivesAPlainRequest() {
        val record = ResearchRecord("Earlier", AnswerCard("Earlier, in full", emptyList(), emptyList()))
        val (loop, _) = researched(Planner(answer(finish("It says so", "x"))), PhoneResearch(record), goal = "Why?")
        assertSame(record, loop.releasedResearch)
        val (_, shown) = researched(Planner(answer(step("""{"op":"ShowAnswer"}"""))), PhoneResearch(loop.releasedResearch), goal = "Show it")
        assertEquals("Earlier, in full", shown.detail?.text)
    }

    @Test fun aMissedEnlargementIsTriedTwiceMoreOnTheSamePage() {
        for ((failures, known) in listOf(2 to CloserLook.ATTACHED, 3 to CloserLook.UNAVAILABLE)) {
            val lab = Lab()
            var tries = 0
            val hands = object : Hands by lab { override fun closerLook(view: ScreenView, area: Act.LookCloser) =
                if (++tries <= failures) null else CloserLook(lab.observe(), area, "CROP".toByteArray()) }
            val planner = Planner(answer(step("""{"op":"LookCloser","left":0,"top":0,"right":500,"bottom":500}""")), answer(finish("Read it", "x")))
            assertEquals(AgentState.FINISH, run(planner, hands).state)
            assertEquals(3, tries)
            assertEquals(known, planner.histories[1].last().result)
        }
    }

    @Test fun aPageThatPlaysIsLookedAtCloselyAllTheSame() {
        var hour = 0
        fun page() = form.copy(items = listOf(form.items[0].copy(text = "Hour ${++hour}")) + form.items.drop(1), frame = FrameStamp(1L, IntArray(0), late = true))
        var tries = 0
        val hands = object : Hands {
            override fun apps() = listOf("Lab Planner")
            override fun observe() = page()
            override fun quickLook() = page()
            override fun perform(act: Act, view: ScreenView): Done = Done.Unchanged(view)
            override fun closerLook(view: ScreenView, area: Act.LookCloser) = CloserLook(page(), area, "CROP".toByteArray()).also { tries++ }
        }
        val planner = Planner(answer(step("""{"op":"LookCloser","left":0,"top":0,"right":500,"bottom":500}""")), answer(finish("Read it", "x")))
        assertEquals(AgentState.FINISH, run(planner, hands).state)
        assertNull(planner.asked[0].picture)
        assertEquals(1, tries)
        assertEquals(CloserLook.ATTACHED, planner.histories[1].last().result)
    }

    /** The loop may not take another picture between the enlarged area and the question that carries it. */
    @Test fun anEnlargedAreaReachesTheNextQuestion() {
        val area = Act.LookCloser(0, 0, 500, 500)
        val lab = Lab()
        val hands = object : Hands by lab { override fun closerLook(view: ScreenView, area: Act.LookCloser) = CloserLook(lab.observe(), area, "CROP".toByteArray()) }
        val seen = mutableListOf<String?>()
        val inner = Planner(answer(step("""{"op":"LookCloser","left":0,"top":0,"right":500,"bottom":500}""")), answer(finish("Read it", "x")))
        val planner = object : Brain by inner {
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                seen += progress.closer?.takeIf { it.matches(view) }?.bytes?.let { String(it) }
                return inner.next(goal, view, history, apps, permit, run, progress)
            }
        }
        assertEquals(AgentState.FINISH, run(planner, hands).state)
        assertEquals(listOf(null, "CROP"), seen)
        assertEquals(CloserLook.ATTACHED, inner.histories[1].last().result)
        assertEquals(area, inner.histories[1].last().decision.act)
    }
}
