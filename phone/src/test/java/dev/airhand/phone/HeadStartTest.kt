package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What is asked and opened while the owner is still speaking. The recognizer, the decision model and the phone are not real. */
class HeadStartTest {
    private class Phone : HeadStart.Stage {
        var time = 10_000L
        private val jobs = mutableListOf<Pair<Long, () -> Unit>>()
        val log = mutableListOf<String>()
        val asked = mutableListOf<String>()
        val opened = mutableListOf<String>()
        var beforeDispatch: () -> Unit = {}
        val handed = mutableListOf<Boolean>()
        var free = true
        var closed = 0
        var opens = true
        /** What the model says to words, after [thinks]. */
        var certain: (String) -> String? = { null }
        var thinks = 180L
        /** What SpokenHand is saying at this moment. */
        var saying = ""
        val start = HeadStart(this, { time }, { ms, job -> jobs += time + ms to job }, { log += it }, { saying })
        override fun free() = free
        override fun ask(words: String, answered: (String?) -> Unit): AutoCloseable {
            asked += words
            val app = certain(words)
            if (thinks >= 0) jobs += time + thinks to { answered(app) }
            return AutoCloseable { closed++ }
        }
        override fun open(app: String, words: String, current: () -> Boolean, done: (Boolean) -> Unit) {
            assertTrue(current())
            beforeDispatch()
            if (!current()) return done(false)
            opened += app
            done(opens)
        }
        override fun handedOver(mine: Boolean) { handed += mine }
        fun pass(ms: Long) {
            val until = time + ms
            while (true) {
                val next = jobs.filter { it.first <= until }.minByOrNull { it.first } ?: break
                jobs.remove(next)
                time = maxOf(time, next.first)
                next.second()
            }
            time = until
        }
        /** Each word after [gap] ms, as the recognizer writes them: always all of the part. */
        fun says(words: String, gap: Long, ends: Boolean = true) {
            val all = words.split(' ')
            for (n in 1..all.size) { start.heard(all.take(n).joinToString(" "), false); pass(gap) }
            if (ends) start.heard(words, true)
        }
    }
    private val folira: (String) -> String? = { if ("folira" in it.lowercase()) "Folira" else null }

    @Test fun thirdReviewLaunchStillComingAtTheTimeoutIsNotSentTwice() {
        val browser = ScreenView("lab.browser", "Lab Browser", listOf(ScreenItem(1, "text", "Hello")),
            window = "w0", frame = FrameStamp(1, intArrayOf(1)))
        val acts = mutableListOf<Act>()
        val hands = object : Hands, Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun apps() = listOf("Lab Notes", "Lab Browser")
            override fun observe() = browser
            override fun perform(act: Act, view: ScreenView): Done {
                acts += act
                return Done.Changed(browser.copy(app = "lab.notes", appName = "Lab Notes", window = "w1"))
            }
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = error("Direct launch")
        }
        val request = AgentLoop.Request("open lab notes", early = HeadStart.Opened("Lab Notes", "Lab Browser", coming = true))
        AgentLoop(hands, hands, AccessWindow.agent({ 1L }) { true }).start(request, "run")
        assertEquals(emptyList<Act>(), acts)
    }

    /** The app never came to the front. The phone opens nothing again by itself, and the planner knows what is not known. */
    @Test fun anAppThatDidNotComeIsThePlannersToDecide() {
        val browser = ScreenView("lab.browser", "Lab Browser", listOf(ScreenItem(1, "text", "Hello")), window = "w0", frame = FrameStamp(1, intArrayOf(1)))
        for ((goal, own) in listOf("open lab notes" to false, "add oat milk to my list" to true)) {
            val acts = mutableListOf<Act>()
            val told = mutableListOf<String>()
            val hands = object : Hands, Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun apps() = listOf("Lab Notes", "Lab Browser")
                override fun observe() = browser
                override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(browser.copy(app = "lab.notes", appName = "Lab Notes", window = "w1")) }
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                    told += view.early
                    return if (own && told.size == 1) Decision(Act.OpenApp("Lab Notes"), "Opening") else Decision(Act.Ask("Shall I try again?"), "Asking")
                }
            }
            val early = HeadStart.Opened("Lab Notes", "Lab Browser").apply { missing = true }
            AgentLoop(hands, hands, AccessWindow.agent({ 1L }) { true }).start(AgentLoop.Request(goal, early = early), "run")
            assertTrue(told.first(), "could not confirm that Lab Notes came to the front" in told.first() && "do not open it again" !in told.first())
            assertEquals(if (own) listOf<Act>(Act.OpenApp("Lab Notes")) else emptyList(), acts)
        }
    }

    @Test fun secondReviewColdLaunchHasNotTakenFocusAtFirstLook() {
        val notes = ScreenView("lab.notes", "Lab Notes", listOf(ScreenItem(1, "text", "Hello")),
            window = "w1", frame = FrameStamp(1, intArrayOf(1)))
        val browser = notes.copy(app = "lab.browser", appName = "Lab Browser", window = "w0")
        val acts = mutableListOf<Act>()
        var looks = 0
        val hands = object : Hands, Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun apps() = listOf("Lab Notes", "Lab Browser")
            override fun observe() = if (++looks <= 2 && acts.isEmpty()) browser else notes
            override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(notes) }
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = error("Direct launch")
        }
        assertTrue(LaunchCheck.cutShort(Done.Refused(LaunchCheck.UNCONFIRMED), false))
        val request = AgentLoop.Request("open lab notes", early = HeadStart.Opened("Lab Notes", "Lab Browser", coming = true))
        val result = AgentLoop(hands, hands, AccessWindow.agent({ 1L }) { true }).start(request, "run")
        assertEquals(emptyList<Act>(), acts)
        assertEquals(AgentState.FINISH, result.state)
    }

    /** The wait ends with a Stop, and an app that is there already costs none. */
    @Test fun theWaitForALaunchEndsWithAStopAndWithTheApp() {
        val notes = ScreenView("lab.notes", "Lab Notes", listOf(ScreenItem(1, "text", "Hello")), window = "w1", frame = FrameStamp(1, intArrayOf(1)))
        for (there in listOf(true, false)) {
            var looks = 0
            val permit = AccessWindow.agent({ 1L }) { true }
            val hands = object : Hands, Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun apps() = listOf("Lab Notes", "Lab Browser")
                override fun observe() = notes
                override fun quickLook(): ScreenView { if (++looks == 3) permit.close(); return if (there) notes else notes.copy(app = "lab.browser", appName = "Lab Browser") }
                override fun perform(act: Act, view: ScreenView) = error("Nothing is opened")
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = error("Direct launch")
            }
            val began = System.nanoTime()
            val result = AgentLoop(hands, hands, permit).start(AgentLoop.Request("open lab notes", early = HeadStart.Opened("Lab Notes", "", coming = true)), "run")
            assertEquals(if (there) AgentState.FINISH else AgentState.STOPPED, result.state)
            assertTrue((System.nanoTime() - began) / 1_000_000 < 2_000)
        }
    }

    @Test fun reviewCorrectionWhileWaitingForTheAnswer() {
        val phone = Phone().apply { certain = { if (it == "Open Fir") "Fir" else null } }
        phone.start.heard("Open Fir", false)
        phone.pass(240)
        assertEquals(listOf("Open Fir"), phone.asked)
        phone.start.heard("Open Fir actually cancel that", true)
        phone.pass(500)
        assertEquals(emptyList<String>(), phone.opened)
    }

    @Test fun reviewCorrectionWhileTheRunReadsTheScreen() {
        val phone = Phone().apply { certain = { if (it == "Open Fir") "Fir" else null } }
        // The recognizer corrects its partial after the answer but before the final dispatch check.
        phone.beforeDispatch = { phone.start.heard("Do not open Fir", true) }
        phone.start.heard("Open Fir", false)
        phone.pass(500)
        assertEquals(listOf("Open Fir"), phone.asked)
        assertEquals(emptyList<String>(), phone.opened)
    }

    @Test fun reviewOwnCaptionArrivesBetweenQuestionAndAnswer() {
        val phone = Phone().apply { certain = { "Fir" } }
        phone.start.heard("Open Fir", false)
        phone.pass(230)
        assertEquals(listOf("Open Fir"), phone.asked)
        phone.saying = "Open Fir now"
        phone.start.heard("Open Fir", true)
        phone.pass(500)
        assertEquals(emptyList<String>(), phone.opened)
    }

    @Test fun reviewStreamedFirstStepDoesNotReopenTheAppInFront() {
        val notes = ScreenView("lab.notes", "Lab Notes", listOf(ScreenItem(1, "text", "Hello")),
            window = "w1", frame = FrameStamp(1, intArrayOf(1)))
        val acts = mutableListOf<Act>()
        val hands = object : Hands, Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun apps() = listOf("Lab Notes", "Lab Browser")
            override fun observe() = notes
            override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(notes) }
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = error("Expected streaming")
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                if (history.isNotEmpty()) return Decision(Act.Finish("It is there.", ""), "Done")
                assertTrue("Lab Notes" in view.early)
                StepStream(progress, view, apps).feed("""{"skills":[],"steps":[{"note":"Opening","effect":"NONE","act":{"op":"OpenApp","text":"Lab Notes"}}""")
                return Decision(Act.OpenApp("Lab Notes"), "Opening")
            }
        }
        val request = AgentLoop.Request("Find my list in Lab Notes", early = HeadStart.Opened("Lab Notes", "Lab Browser"))
        AgentLoop(hands, hands, AccessWindow.agent({ 1L }) { true }).start(request, "run")
        assertEquals(emptyList<Act>(), acts)
    }

    @Test fun theAppIsOpenedOnceWhileTheyStillSpeakAndTheRequestKnowsIt() {
        val phone = Phone().apply { certain = folira }
        phone.says("Open folira and write down that the plumber comes", 300)
        assertEquals(listOf("Folira"), phone.opened)
        // "Open" alone names nothing. They went on during the answer, so all the words are asked about once more. After the opening nobody is asked.
        assertEquals(listOf("Open folira", "Open folira and"), phone.asked)
        phone.pass(1_800)
        phone.start.request()
        assertEquals(listOf(true), phone.handed)
        assertTrue(phone.log.toString(), phone.log.any { it.startsWith("request opened=true since_word=") })
        // The next request has nothing of it.
        phone.start.request()
        assertEquals(listOf(true, false), phone.handed)
    }

    @Test fun wordsThatStillChangeAreNotAskedAbout() {
        val phone = Phone().apply { certain = folira }
        phone.says("Open folira and write down", 150, ends = false)
        assertEquals(emptyList<String>(), phone.asked)
        phone.pass(100)
        assertEquals(listOf("Open folira and write down"), phone.asked)
        // Capitals and marks are no new words.
        phone.start.heard("open Folira, and write down.", true)
        phone.pass(1_000)
        assertEquals(1, phone.asked.size)
    }

    @Test fun oneQuestionAtATimeAndTheNewestWordsNext() {
        val phone = Phone().apply { thinks = 700 }
        phone.says("What do you think of folira for long lists", 250)
        for ((a, b) in phone.asked.zipWithNext()) assertTrue("$a / $b", b.startsWith(a) && b.split(' ').size >= a.split(' ').size + 2)
        assertTrue(phone.opened.isEmpty())
        phone.pass(20_000)
        assertTrue(phone.log.toString(), phone.log.last().startsWith("answer") || phone.log.last().startsWith("no_request"))
    }

    /** The model answered about words that the recognizer has taken back since. */
    @Test fun anAnswerAboutOtherWordsOpensNothing() {
        val phone = Phone().apply { certain = { if (it.endsWith("map")) "Maps" else null }; thinks = 300 }
        phone.start.heard("Show the map", false)
        phone.pass(250)
        phone.start.heard("Show the mapping", false)
        phone.pass(2_000)
        assertEquals(listOf("Show the map", "Show the mapping"), phone.asked)
        assertTrue(phone.opened.isEmpty())
        // Words that only go on are fine.
        val other = Phone().apply { certain = folira; thinks = 300 }
        other.start.heard("Open folira", false)
        other.pass(250)
        other.start.heard("Open folira and", false)
        other.pass(600)
        assertEquals(listOf("Folira"), other.opened)
    }

    /** The second answer is all that it costs, however long they go on speaking. */
    @Test fun aSentenceThatGoesOnWaitsForOneMoreAnswerOnly() {
        val phone = Phone().apply { certain = { if ("Fir" in it) "Fir" else null }; thinks = 280 }
        phone.start.heard("Open Fir", false)
        phone.pass(210)
        val more = "and set a timer for ten minutes".split(' ')
        for (n in 1..more.size) { phone.start.heard("Open Fir " + more.take(n).joinToString(" "), false); phone.pass(90) }
        assertEquals(listOf("Fir"), phone.opened)
        assertEquals(2, phone.asked.size)
        assertTrue(phone.log.toString(), phone.log.any { it.startsWith("open done=true") && "since_name=${200 + 2 * 280} " in it })
        // Who has finished by then waits for nothing.
        val done = Phone().apply { certain = { "Fir" }; thinks = 280 }
        done.start.heard("Open Fir", true)
        done.pass(480)
        assertEquals(listOf("Fir"), done.opened)
    }

    @Test fun wordsThatChangeTheAppOpenTheOtherOne() {
        val phone = Phone().apply { certain = { if ("Elm" in it) "Elm" else "Fir" } }
        phone.start.heard("Open Fir", false)
        phone.pass(210)
        phone.start.heard("Open Fir no open Elm", true)
        phone.pass(1_000)
        assertEquals(listOf("Elm"), phone.opened)
        // The launch was on its way when other words took the place of the first.
        val late = Phone().apply { certain = { if ("Elm" in it) "Elm" else "Fir" } }
        late.beforeDispatch = { late.beforeDispatch = {}; late.start.heard("Do not open Fir open Elm", true) }
        late.start.heard("Open Fir", false)
        late.pass(1_000)
        assertEquals(listOf("Elm"), late.opened)
    }

    @Test fun aStopEndsTheQuestionAndTheLaunchAndTheSameWordsStartNothingAgain() {
        val asking = Phone().apply { certain = { "Fir" } }
        asking.start.heard("Open Fir", false)
        asking.pass(210)
        asking.start.stop()
        assertEquals(1, asking.closed)
        val opening = Phone().apply { certain = { "Fir" } }
        opening.beforeDispatch = { opening.start.stop() }
        opening.start.heard("Open Fir", false)
        opening.pass(500)
        for (phone in listOf(asking, opening)) {
            phone.start.heard("Open Fir", false)
            phone.start.heard("Open Fir stop", true)
            phone.pass(1_000)
            assertEquals(emptyList<String>(), phone.opened)
            assertEquals(1, phone.asked.size)
            phone.start.request()
            assertEquals(listOf(false), phone.handed)
        }
    }

    /** Recognition lags behind GPT Live, which heard the Stop first. A new sentence counts again. */
    @Test fun wordsWrittenDownOnlyAfterTheStopOpenNothing() {
        val phone = Phone().apply { certain = { "Fir" } }
        phone.start.stop()
        phone.pass(150)
        phone.start.heard("Open Fir", false)
        phone.pass(900)
        phone.start.heard("Open Fir stop", true)
        phone.pass(HeadStart.OVER_MS)
        assertEquals(emptyList<String>(), phone.asked + phone.opened)
        phone.start.heard("Open Fir please", true)
        phone.pass(1_000)
        assertEquals(listOf("Fir"), phone.opened)
    }

    /** What was opened before the Stop is not told to the request after it. */
    @Test fun aRequestAfterAStopKnowsNothingOfTheAppBeforeIt() {
        val phone = Phone().apply { certain = { "Fir" } }
        phone.says("Open Fir", 400)
        assertEquals(listOf("Fir"), phone.opened)
        phone.start.stop()
        phone.pass(500)
        phone.start.request()
        assertEquals(listOf(false), phone.handed)
    }

    @Test fun airHandsWordsThatComeDuringTheLaunchEndIt() {
        val phone = Phone().apply { certain = { "Fir" } }
        phone.beforeDispatch = { phone.saying = "Open Fir now"; phone.start.said() }
        phone.start.heard("Open Fir", false)
        phone.pass(1_000)
        assertEquals(emptyList<String>(), phone.opened)
    }

    @Test fun nothingIsAskedOrOpenedWhileSomethingElseGoesOn() {
        val busy = Phone().apply { certain = folira; free = false }
        busy.says("Open folira and write", 300)
        assertTrue(busy.asked.isEmpty())
        // It began while the question was on its way.
        val late = Phone().apply { certain = folira }
        late.start.heard("Open folira", false)
        late.pass(210)
        late.free = false
        late.pass(1_000)
        assertEquals(1, late.asked.size)
        assertTrue(late.opened.isEmpty())
    }

    @Test fun aRequestOrSilenceGivesTheQuestionUp() {
        for (end in listOf<(HeadStart) -> Unit>({ it.request() }, { it.quiet() })) {
            val phone = Phone().apply { certain = folira }
            phone.start.heard("Open folira", false)
            phone.pass(210)
            end(phone.start)
            assertEquals(1, phone.closed)
            phone.pass(3_000)
            assertTrue(phone.opened.isEmpty())
        }
    }

    /** SpokenHand often says a word before it hands the request over. The app was opened for that request all the same. */
    @Test fun aRequestAfterSpokenHandHasSpokenStillKnowsIt() {
        val phone = Phone().apply { certain = folira }
        phone.says("Open folira", 400)
        phone.start.quiet()
        phone.pass(1_000)
        phone.start.request()
        assertEquals(listOf(true), phone.handed)
    }

    @Test fun anAppThatNobodyAskedForStaysAndIsCounted() {
        val phone = Phone().apply { certain = folira }
        phone.says("Open folira and write down that the plumber comes on Thursday", 500)
        phone.pass(HeadStart.KEPT_MS)
        assertEquals("no_request opened=true questions=1", phone.log.last())
        phone.start.request()
        assertEquals(listOf(false), phone.handed)
    }

    @Test fun aNewSentenceBeginsAfterALongSilenceAndAPauseDoesNotEndOne() {
        val phone = Phone()
        phone.says("Do not", 300)
        phone.pass(900)
        phone.says("open folira", 300)
        assertEquals("Do not open folira", phone.asked.last())
        phone.pass(HeadStart.OVER_MS + 100)
        phone.says("Go on", 300)
        assertEquals("Go on", phone.asked.last())
    }

    @Test fun aLateAnswerAndALongSpeechHaveAnEnd() {
        val slow = Phone().apply { certain = folira; thinks = HeadStart.LATE_MS + 200 }
        slow.start.heard("Open folira", false)
        slow.pass(5_000)
        assertTrue(slow.opened.isEmpty())
        val long = Phone()
        long.says((1..80).joinToString(" ") { "word$it" }, 400)
        assertEquals(HeadStart.MOST, long.asked.size)
    }

    /** Nothing that was said may reach the log, whatever comes of it. */
    @Test fun theLogHasNoWord() {
        val phone = Phone().apply { certain = folira }
        phone.says("Open folira and tell Mirabel", 300)
        phone.start.request()
        assertTrue(phone.log.size >= 4)
        assertTrue(phone.log.toString(), phone.log.none { line -> listOf("folira", "mirabel", "tell").any { it in line.lowercase() } })
    }

    @Test fun aFailedOpeningIsNotToldAndLeavesTheRestAlone() {
        val phone = Phone().apply { certain = folira; opens = false }
        phone.says("Open folira", 400)
        assertEquals(listOf("Folira"), phone.opened)
        phone.start.request()
        assertEquals(listOf(false), phone.handed)
    }

    // ---- SpokenHand's own voice

    /** The owner speaks over SpokenHand: that sentence counts like every other. */
    @Test fun aSentenceOverSpokenHandVoiceOpensItsApp() {
        val phone = Phone().apply { certain = folira; saying = "The timer for ten minutes is running" }
        phone.says("Open folira and write down that the plumber comes", 300)
        assertEquals(listOf("Folira"), phone.opened)
        phone.start.request()
        assertEquals(listOf(true), phone.handed)
        assertEquals(listOf(1, 1, 0), listOf(phone.start.overVoice, phone.start.openedOver, phone.start.ownWords))
        assertTrue(phone.log.toString(), phone.log.any { it.startsWith("open done=true") && it.endsWith("over_voice=true") })
    }

    /** What the recognizer of a phone without a good echo filter wrote in the lab while nobody spoke, 37 dB softer than the owner and as loud. */
    @Test fun airHandsOwnWordsOpenNothing() {
        for (own in listOf("Opening Folira now.", "I can open Folira and show you the list", "Okay, I'm opening Folira for you")) {
            val phone = Phone().apply { certain = folira; saying = own }
            phone.says(plainly(own), 300)
            phone.saying = ""
            phone.pass(HeadStart.LATE_MS)
            assertEquals(own, emptyList<String>(), phone.asked + phone.opened)
            assertEquals(1, phone.start.ownWords)
            // What the owner says after a pause counts again.
            phone.says("open folira please", 300)
            assertEquals(own, listOf("Folira"), phone.opened)
            assertEquals(listOf(1, 0, 1), listOf(phone.start.overVoice, phone.start.openedOver, phone.start.ownWords))
        }
    }
    private fun plainly(own: String) = own.lowercase().filter { it !in ".," }

    /** Both at once on such a phone: the beginning of the owner's sentence may be lost, also if the rest of it is a part of its own. */
    @Test fun aSentenceMixedWithSpokenHandWordsOpensNothingUntilAPause() {
        val phone = Phone().apply { certain = folira; saying = "The timer for ten minutes is running" }
        phone.says("the timer do not", 300)
        phone.saying = ""
        phone.pass(700)
        phone.says("open folira", 300)
        phone.pass(500)
        phone.says("before supper open folira", 300)
        assertEquals(emptyList<String>(), phone.opened)
        phone.pass(HeadStart.AFTER_OWN_MS + 1)
        phone.says("open folira", 400)
        assertEquals(listOf("Folira"), phone.opened)
    }

    /** The recognizer may go on in the same part, which still has SpokenHand's words at its beginning. */
    @Test fun aPartWithSpokenHandWordsNeverCountsAgain() {
        val phone = Phone().apply { certain = folira; saying = "I can open Folira for you" }
        phone.says("i can open folira", 300, ends = false)
        phone.saying = ""
        phone.pass(HeadStart.OVER_MS * 3)
        phone.start.heard("i can open folira thank you", false)
        phone.pass(1_000)
        assertEquals(emptyList<String>(), phone.asked + phone.opened)
    }

    /** The caption came after the words were heard, or SpokenHand's words came behind the owner's while a question was open. */
    @Test fun airHandsWordsGiveAnOpenQuestionUp() {
        val phone = Phone().apply { certain = folira; thinks = 600 }
        phone.start.heard("thanks opening folira", false)
        phone.pass(250)
        assertEquals(1, phone.asked.size)
        phone.saying = "Opening Folira now"
        phone.start.heard("thanks opening folira now", false)
        phone.pass(3_000)
        assertEquals(1, phone.closed)
        assertEquals(emptyList<String>(), phone.opened)
        val late = Phone().apply { certain = folira }
        late.start.heard("opening folira", false)
        late.saying = "Opening Folira now"
        late.pass(3_000)
        assertEquals(emptyList<String>(), late.asked)
    }

    /** One word in common, or words that SpokenHand said earlier and that can no longer be heard, take nothing away. */
    @Test fun theOwnersOwnWordsStayTheirs() {
        val phone = Phone().apply { certain = folira; saying = "Shall I look for the list in Folira" }
        phone.says("Open folira", 400)
        assertEquals(listOf("Folira"), phone.opened)
        val answer = Phone().apply { certain = folira; saying = "Shall I open Folira" }
        answer.pass(500)
        answer.saying = ""
        answer.says("Yes open folira", 400)
        assertEquals(listOf("Folira"), answer.opened)
    }

    /** GPT Live goes on sending silence after its words, and the player is never empty then. That is not its voice. */
    @Test fun theSilenceBehindItsWordsIsNotItsVoice() {
        val quiet = QuietTail()
        val ahead = 9 * 480
        repeat(15) { quiet.accepted(ShortArray(480) { 3_000 }) }
        assertTrue(quiet.sounding(ahead))
        repeat(8) { quiet.accepted(ShortArray(480) { 3 }) }
        assertTrue("its last word is still to be played", quiet.sounding(ahead))
        repeat(200) { quiet.accepted(ShortArray(480) { 3 }); assertFalse(quiet.sounding(ahead)) }
    }

    // ---- The question

    @Test fun theQuestionHasTheWordsTheFrontAndTheNamesOnly() {
        for (model in QuickModel.entries) {
            val body = EarlyApp.body("copy this into", "Lab Browser", listOf("Lab Notes", "Lab Shop"), model)
            val said = EngineJson.write(checkNotNull(body["input"]))
            assertTrue(said, "copy this into" in said && "Lab Browser" in said && "Lab Notes" !in said)
            val question = EngineJson.write(checkNotNull(body["questions"]))
            assertTrue(question, "open Lab Notes" in question && "open Lab Shop" in question && "none" in question)
            assertFalse("a place was left open", "{" + "app}" in question)
        }
    }

    @Test fun onlyAnAppOfThePhoneThatIsSureEnoughIsOpened() {
        val apps = listOf("Lab Notes")
        for (model in QuickModel.entries) {
            fun reply(choice: String, sure: Any?) = mapOf("answers" to mapOf("type" to "choice", "choice" to choice, "confidence" to sure).let {
                if (model == QuickModel.LUNA) listOf(it + ("name" to "app")) else mapOf("app" to it) })
            fun certain(choice: String, sure: Any? = 0.95) = EarlyApp.read(reply(choice, sure), apps, model).certain(model)
            assertEquals("Lab Notes", certain("open Lab Notes"))
            assertNull(certain("open Lab Notes", EarlyApp.limit(model) - 0.01))
            assertNull(certain("open Lab Bank"))
            assertNull(certain("none"))
            assertNull(certain("Lab Notes"))
            assertNull(certain("open Lab Notes", "1"))
            assertNull(certain("open Lab Notes", 7))
        }
    }

    @Test fun thePlannerIsToldWithTheFirstMessageAndTheAppIsNotOpenedAgain() {
        val opened = HeadStart.Opened("Lab Notes", "Lab Browser")
        assertTrue(opened.told, "Lab Notes" in opened.told && "Lab Browser" in opened.told)
        assertTrue(HeadStart.Opened("Lab Notes", "").told.contains("Another page was in front"))
        val notes = ScreenView("lab.notes", "Lab Notes", listOf(ScreenItem(1, "text", "Hello")), window = "w1", frame = FrameStamp(1, intArrayOf(1)))
        fun run(goal: String, early: HeadStart.Opened?, first: Act): Triple<AgentResult, List<Act>, List<String>> {
            val acts = mutableListOf<Act>()
            val told = mutableListOf<String>()
            val hands = object : Hands, Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun apps() = listOf("Lab Notes", "Lab Browser")
                override fun observe() = notes
                override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(notes) }
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                    told += view.early
                    return if (told.size == 1) Decision(first, "Opening") else Decision(Act.Finish("It is there.", ""), "Done")
                }
            }
            val loop = AgentLoop(hands, hands, AccessWindow.agent({ 1L }) { true })
            return Triple(loop.start(AgentLoop.Request(goal, early = early), "run"), acts, told)
        }
        // A short request: done at once, without a second opening.
        run("open lab notes", opened, Act.OpenApp("Lab Notes")).let { (result, acts, told) ->
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(emptyList<Act>(), acts)
            assertEquals(emptyList<String>(), told)
        }
        run("open lab notes", null, Act.OpenApp("Lab Notes")).let { (_, acts, _) -> assertEquals(listOf<Act>(Act.OpenApp("Lab Notes")), acts) }
        // The planner opens it although it was told: it stays as it is.
        run("add oat milk to my list", opened, Act.OpenApp("Lab Notes")).let { (result, acts, told) ->
            assertEquals(AgentState.FINISH, result.state)
            assertEquals(emptyList<Act>(), acts)
            assertEquals(opened.told, told.first())
        }
        // Another app is the planner's own choice.
        run("add oat milk to my list", opened, Act.OpenApp("Lab Browser")).let { (_, acts, _) -> assertEquals(listOf<Act>(Act.OpenApp("Lab Browser")), acts) }
        fun opening(early: String) = checkNotNull(EngineJson.read(LineWire.opening("Add milk", "now", notes.copy(early = early), emptyList(), emptyList())))
        assertEquals("x", opening("x")["done_while_they_spoke"])
        assertFalse("done_while_they_spoke" in opening(""))
    }

    /** The sound of the call as Android's recognizer takes it, also when it comes in short pieces. */
    @Test fun partialFramesPreserveRateSignAndByteOrderWithoutChangingCapture() {
        val input = ShortArray(480) { (it * 100 - 24000).toShort() }
        val pcm = StopPcm()
        val whole = pcm.convert(input)
        assertEquals(640, whole.size)
        val split = StopPcm()
        assertArrayEquals(whole, split.convert(input.copyOfRange(0, 7)) + split.convert(input.copyOfRange(7, 480)))
        assertArrayEquals(byteArrayOf(0xff.toByte(), 0x7f, 0xff.toByte(), 0x7f),
            pcm.convert(ShortArray(3) { Short.MAX_VALUE }))
        assertArrayEquals(byteArrayOf(0, 0x80.toByte(), 0, 0x80.toByte()),
            pcm.convert(ShortArray(3) { Short.MIN_VALUE }))
    }
}
