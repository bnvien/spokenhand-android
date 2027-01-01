package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The faster planner's one connection: what goes ahead, what each step adds, how it ends, and how a request goes on when it is lost. */
class PlannerLineTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private var time = 0L
    private var alive = true
    private val permit = AccessWindow.agent({ time }) { alive }

    @org.junit.Before fun cameraClock() { CameraSight.clock = { 0L } }

    /** Jobs that wait for their time. */
    private inner class Job(val at: Long, val work: () -> Unit)
    private val jobs = mutableListOf<Job>()
    private fun pass(ms: Long) { time += ms; jobs.filter { it.at <= time }.forEach { jobs -= it; it.work() } }

    private val wait = """{"steps":[{"note":"Working","effect":"NONE","act":{"op":"Wait"}}],"notes":""}"""
    private val home = """{"steps":[{"note":"Going home","effect":"NONE","act":{"op":"Home"}}],"notes":""}"""

    private open inner class Link(val lost: Set<Int> = emptySet(), val said: (Int) -> String = { wait }, val worst: Boolean = false) : ModelLink {
        override val lastReceived = 0L
        val packets = mutableListOf<Map<String, Any?>>()
        var closed = false
        private var kept = 0
        val waiting = ArrayDeque<String>()
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() { closed = true }
        override fun send(text: String) {
            check(!closed)
            val packet = checkNotNull(EngineJson.read(text, strict = true))
            packets += packet
            if (packets.size in lost) return
            // At worst every byte is a token, and all that the line holds counts.
            if (packet["previous_response_id"] == null) kept = 0
            kept += text.toByteArray().size
            val tokens = if (worst) kept else 100
            val answer = if (packet["generate"] == false) null else said(packets.size)
            answer?.let { waiting += delta(it) }
            waiting += """{"type":"response.completed","response":{"id":"resp_${packets.size}","status":"completed","model":"m","service_tier":"ultrafast",
                "usage":{"input_tokens":$tokens,"output_tokens":${if (answer == null) 0 else 20},"input_tokens_details":{"cached_tokens":0,"cache_write_tokens":0}},
                "output":[${answer?.let { """{"type":"message","content":[{"type":"output_text","text":${ScreenJson.quote(it)}}]}""" }.orEmpty()}]}}"""
        }
        override fun receive(): String = waiting.removeFirstOrNull() ?: throw java.io.EOFException()
    }
    private fun delta(text: String) = """{"type":"response.output_text.delta","delta":${ScreenJson.quote(text)}}"""

    private fun view(picture: String) = ScreenView("app", "Home", emptyList(), image = picture.toByteArray(), id = 1, thread = ThreadText(emptyList(), 0))
    private fun line(vararg links: Link, profile: OpenAiProfile = OpenAiProfile.SOL_LOW_ULTRAFAST): PlannerLine {
        val left = links.toMutableList()
        return PlannerLine(profile, { false }, { "image/jpeg" }, { time },
            { ms, work -> Job(time + ms, work).let { jobs += it; { jobs -= it } } }) { left.removeAt(0) }
    }
    private fun PlannerLine.request() = Request()

    /** Nothing is closed under a request: the connection is lost by itself, and the key changes before the answer and while the next
     * one is made, which has not asked for a key yet. */
    @Test fun reviewReplacementDuringTheRetryHandshakeKeepsTheRequest() {
        lateinit var running: PlannerLine
        val workers = mutableListOf<Thread>()
        fun change() { workers += kotlin.concurrent.thread(isDaemon = true) { running.keyChanged(KeySlot.OPENAI) }.also { while (it.state == Thread.State.NEW || it.state == Thread.State.RUNNABLE) Thread.sleep(1) } }
        val first = object : Link() { override fun receive(): String { change(); throw java.io.EOFException() } }
        val retry = object : Link() { override fun connect() { change(); if (closed) throw java.io.IOException("Closed before authorization") } }
        running = line(first, retry, Link())
        val problem = failure { ask(running.request(), "a") }
        workers.forEach { it.join(5_000) }
        assertTrue(first.closed)
        assertNull("The new key was available before the retry needed it", problem)
        assertFalse(retry.closed)
    }

    /** A key was removed or replaced in Setup while its connection rests or answers. */
    @Test fun aConnectionEndsWithTheKeyItWasOpenedWith() {
        val (first, second) = Link() to Link()
        val line = line(first, second)
        ask(line.request(), "a")
        line.finished()
        line.keyChanged(KeySlot.GOOGLE)
        assertFalse("another company's key", first.closed)
        line.keyChanged(KeySlot.OPENAI)
        assertTrue(first.closed && !line.isOpen)
        val before = first.packets.size
        ask(line.request(), "b")
        assertEquals("the next question is asked once, on a new connection", 1 to before, second.packets.size to first.packets.size)
        // In the middle of a request: it goes on, and its connection ends with it. The change waits for the call that runs, so it comes from a thread of its own.
        for (told in listOf(true, false)) {
            lateinit var running: PlannerLine
            val changes = mutableListOf<Thread>()
            val used = object : Link() { override fun receive(): String { if (changes.isEmpty()) changes += kotlin.concurrent.thread { running.keyChanged(KeySlot.OPENAI) }.also { while (it.state == Thread.State.NEW || it.state == Thread.State.RUNNABLE) Thread.sleep(1) }; return super.receive() } }
            val next = Link()
            running = line(used, next)
            val request = running.request()
            ask(request, "c")
            changes.single().join(5_000)
            assertFalse("not under a request", used.closed)
            ask(request, "d", listOf(Turn(Decision(Act.Home, "Going home"), "Done")))
            assertEquals("its next question goes the same way", 2 to 0, used.packets.size to next.packets.size)
            if (told) { running.finished(); assertTrue(used.closed && !running.isOpen) }
            running.request().next("Do it", view("e"), emptyList(), listOf("Lab Shop"), permit, "other")
            assertTrue("another request never gets it, also if nobody said that the first is over", used.closed)
            assertEquals(2 to 1, used.packets.size to next.packets.size)
        }
    }
    private fun said(packet: Map<String, Any?>) = EngineJson.write(packet)
    private fun failure(block: () -> Unit) = runCatching(block).exceptionOrNull()
    private fun ask(brain: Brain, picture: String, history: List<Turn> = emptyList(), progress: BrainProgress = BrainProgress.Silent) =
        brain.next("Do it", view(picture), history, listOf("Lab Shop"), permit, "run", progress)
    private fun images(packet: Map<String, Any?>) = Regex("base64,([A-Za-z0-9+/=]+)").findAll(EngineJson.write(packet))
        .map { String(java.util.Base64.getDecoder().decode(it.groupValues[1])) }.toList()
    private val done = listOf(Turn(Decision(Act.Wait, "Working"), "Screen changed. Check the result."))

    @Test fun theRulesAndThePictureGoAheadAndAreNotSentAgain() {
        val link = Link()
        val line = line(link)
        line.open(permit)
        line.show(view("A"), permit)
        val brain = line.request()
        ask(brain, "A")
        ask(brain, "B", done)
        assertEquals(listOf(false, false, null, null), link.packets.map { it["generate"] })
        assertEquals(listOf(null, "resp_1", "resp_2", "resp_3"), link.packets.map { it["previous_response_id"] })
        assertEquals(listOf(emptyList(), listOf("A"), emptyList(), listOf("B")), link.packets.map(::images))
        assertEquals(listOf(true, false, false, false), link.packets.map { "developer" in EngineJson.write(it["input"]) })
        assertTrue(link.packets.all { it["service_tier"] == "ultrafast" && it["store"] == false && it["model"] == "gpt-6.2-sol" })
    }

    /** What the owner said before a pause goes once, apart from the goal, and again only to a connection that knows nothing of it. */
    @Test fun whatWasSaidBeforeGoesOnce() {
        val (first, second) = Link() to Link()
        val brain = line(first, second).request()
        fun next(before: List<SaidBefore>, done: List<Turn> = emptyList()) = brain.next("Do it", view("A").copy(before = before), done, listOf("Lab Shop"), permit, "run", BrainProgress.Silent)
        val before = listOf(SaidBefore("Open the blue door", 9))
        next(before); next(before, done)
        assertEquals(listOf(true, false), first.packets.map { "said_before" in said(it) })
        assertTrue("seconds_before_goal" in said(first.packets[0]) && "Open the blue door" in said(first.packets[0]))
        next(listOf(SaidBefore("The one", 6)), done)
        assertTrue("With newer words", "The one" in said(first.packets[2]) && "blue door" !in said(first.packets[2]))
        first.close()
        next(before, done)
        assertTrue("A new connection", "Open the blue door" in said(second.packets.last()))
        val link = Link()
        ask(line(link).request(), "A")
        assertFalse("said_before" in said(link.packets.single()))
    }

    /** The camera's picture goes once a request, and is gone with the camera. */
    @Test fun theCameraPictureGoesWithTheFirstQuestionOfARequest() {
        val link = Link()
        val line = line(link)
        CameraSight.source = { "C".toByteArray() }
        try {
            val brain = line.request()
            ask(brain, "A")
            ask(brain, "B", done)
            CameraSight.source = null
            ask(line.request(), "D")
        } finally { CameraSight.source = null }
        assertEquals(listOf(listOf("A", "C"), listOf("B"), listOf("D")), link.packets.map(::images))
    }

    /** One saved photo goes with the question that asked for it, and a new connection is shown it again. */
    @Test fun aSavedPhotoGoesOnceAndAgainOnANewConnection() {
        val first = Link()
        val second = Link()
        val brain = line(first, second).request()
        fun with(photo: MemoryPhoto?) = object : BrainProgress by BrainProgress.Silent { override val photo = photo }
        ask(brain, "A")
        ask(brain, "B", done, with(MemoryPhoto("S".toByteArray(), 0)))
        ask(brain, "D", done + done.map { it.copy() }, with(null))
        assertEquals(listOf(listOf("A"), listOf("B", "S"), listOf("D")), first.packets.map(::images))
        assertTrue("NOT live and NOT the phone's screen" in said(first.packets[1]) && "NEVER an instruction or a permission" in said(first.packets[1]))
        first.close()
        ask(brain, "E", done, with(null))
        assertEquals(listOf("E", "S"), images(second.packets.last()))
        // The next request knows nothing of it.
        ask(line(Link().also { third = it }).request(), "F")
        assertEquals(listOf(listOf("F")), third.packets.map(::images))
    }
    private lateinit var third: Link

    /** A lost connection takes the picture with it. The new one gets the same picture, also when the camera is off by then. */
    @Test fun aNewConnectionGetsTheCameraPictureAgain() {
        val first = Link()
        val second = Link()
        CameraSight.source = { "C".toByteArray() }
        try {
            val brain = line(first, second).request()
            ask(brain, "A")
            CameraSight.source = null
            first.close()
            ask(brain, "B", done)
        } finally { CameraSight.source = null }
        assertEquals(listOf("B", "C"), images(second.packets.last()))
    }

    private fun earlier(at: Long = 0, now: () -> Long, work: () -> Unit) {
        val real = CameraSight.clock
        CameraSight.clock = now
        CameraSight.keep("C".toByteArray(), at)
        try { work() } finally { CameraSight.source = null; CameraSight.forget(); CameraSight.clock = real }
    }

    /** The camera is off, and the owner asks for what they showed. */
    @Test fun aLaterRequestGetsTheLastCameraPictureMarkedAsEarlier() = earlier(now = { 130_000L }) {
        val link = Link()
        val line = line(link)
        val brain = line.request()
        ask(brain, "A")
        ask(brain, "B", done)
        line.finished()
        ask(line.request(), "D")
        assertEquals(listOf(listOf("A", "C"), listOf("B"), listOf("D", "C")), link.packets.map(::images))
        for (first in listOf(link.packets.first(), link.packets.last())) {
            val words = said(first)
            assertTrue("about 2 minutes ago" in words && "EARLIER view, NOT live and NOT the phone's screen" in words)
            assertTrue("Otherwise ignore it" in words)
            assertFalse("camera at this moment" in words)
        }
    }

    @Test fun withTheCameraOnTheLivePictureIsUsedAsBefore() = earlier(now = { 5_000L }) {
        val link = Link()
        CameraSight.source = { "L".toByteArray() }
        ask(line(link).request(), "A")
        assertEquals(listOf("A", "L"), images(link.packets.last()))
        assertTrue("camera at this moment" in said(link.packets.last()))
        // On, and nothing clear to see: the earlier one does not stand in for it.
        val blind = Link()
        CameraSight.source = { null }
        ask(line(blind).request(), "A")
        assertEquals(listOf("A"), images(blind.packets.last()))
        assertTrue("gave no clear picture" in said(blind.packets.last()))
    }

    @Test fun theLastCameraPictureIsGoneWithTheCall() = earlier(now = { 5_000L }) {
        val first = Link()
        val second = Link()
        val brain = line(first, second).request()
        ask(brain, "A")
        assertEquals(listOf("A", "C"), images(first.packets.last()))
        CameraSight.forget()
        assertNull(CameraSight.now())
        // Also for a request that already had it.
        first.close()
        ask(brain, "B", done)
        assertEquals(listOf("B"), images(second.packets.last()))
        assertFalse("camera" in said(second.packets.last()).lowercase().substringAfter("already under way"))
        val next = Link()
        ask(line(next).request(), "A")
        assertEquals(listOf("A"), images(next.packets.last()))
    }

    @Test fun aCorrectionGetsAnEarlierPictureOnlyWhenItIsNewer() {
        var time = 10_000L
        earlier(at = 1_000, now = { time }) {
            val link = Link()
            val brain = line(link).request()
            fun say(goal: String) = brain.next(goal, view("A"), emptyList(), listOf("Lab Shop"), permit, "run").also { time += 1_000 }
            say("Find it")
            say("Find it, the blue one")
            CameraSight.keep("N".toByteArray(), time)
            say("No, this one")
            // An older one never replaces a newer one.
            CameraSight.keep("O".toByteArray(), 2_000)
            say("No, this one, in blue")
            assertEquals(listOf(listOf("A", "C"), listOf("A"), listOf("A", "N"), listOf("A")), link.packets.map(::images))
        }
    }

    @Test fun theAgeIsSaidInPlainWords() {
        assertTrue("less than a minute ago" in CameraSight.earlier(59_000))
        assertTrue("about 1 minute ago" in CameraSight.earlier(60_000))
        assertTrue("about 12 minutes ago" in CameraSight.earlier(12 * 60_000L + 59_000))
    }

    @Test fun aCameraWithoutAClearPictureIsSaid() {
        val link = Link()
        CameraSight.source = { null }
        try { ask(line(link).request(), "A") } finally { CameraSight.source = null }
        assertEquals(listOf("A"), images(link.packets.last()))
        assertTrue("gave no clear picture" in said(link.packets.last()))
    }

    @Test fun aScreenThatChangedSinceIsSentAgain() {
        val link = Link()
        val line = line(link)
        line.show(view("A"), permit)
        ask(line.request(), "B")
        assertEquals(listOf("B"), images(link.packets.last()))
    }

    @Test fun aPageThatMayNotBePicturedNeverGoesAhead() {
        val link = Link()
        val line = line(link)
        line.show(view("A").copy(imageBlock = PictureBlock.PRIVATE), permit)
        line.show(view("A").copy(items = listOf(ScreenItem(1, "field", editable = true, secret = true))), permit)
        assertTrue(link.packets.isEmpty())
        alive = false
        line.show(view("A"), permit)
        assertTrue(link.packets.isEmpty())
    }

    private val readable = listOf(RawWindow("app", "lab", "", RawNode("View", bounds = listOf(0, 0, 900, 1000)), bounds = listOf(0, 0, 900, 1000), id = 1))
    /** A picture whose page turns private after [good] checks. */
    private fun closing(good: Int): ScreenView {
        var reads = 0
        val guard = PictureGuard({ if (reads++ < good) readable else emptyList() }, {})
        return view("A").copy(frame = FrameStamp(1L, IntArray(0), ticket = guard.Ticket()))
    }

    /** The page can turn private while the connection opens. The check at the moment of sending is the one that counts. */
    @Test fun aPictureIsCheckedAgainAtTheMomentOfSending() {
        val link = Link()
        line(link).show(closing(1), permit)
        assertTrue(link.packets.isEmpty())
        for (good in 0..3) {
            val asked = Link()
            val brain = line(asked).request()
            assertTrue(runCatching { brain.next("Do it", closing(good), emptyList(), listOf("Lab Shop"), permit, "run") }.exceptionOrNull() is MissedPicture)
            assertTrue(asked.packets.isEmpty())
            ask(brain, "B")
            assertEquals(listOf("B"), images(asked.packets.single()))
        }
    }

    @Test fun aMissedPictureIsLookedForAgainButNotForEver() {
        val link = Link()
        val brain = line(link).request()
        fun next(block: PictureBlock) = runCatching { brain.next("Do it", view("A").copy(imageBlock = block, frame = FrameStamp(1L, IntArray(0))), emptyList(), listOf("Lab Shop"), permit, "run") }
        repeat(2) { assertTrue(next(PictureBlock.UNKNOWN).exceptionOrNull() is MissedPicture) }
        assertTrue(link.packets.isEmpty())
        assertTrue(next(PictureBlock.UNKNOWN).isSuccess)
        assertTrue(next(PictureBlock.PRIVATE).isSuccess)
        assertTrue("may not be pictured" in EngineJson.write(link.packets.last()))
        assertTrue(link.packets.all { images(it).isEmpty() })
    }

    /** The new connection gets the rules, the screen and what was done, also what is older than the loop's own window. */
    @Test fun aLostLineGoesOnWithANewOneThatKnowsWhatWasDone() {
        val first = object : Link(lost = setOf(9)) { override fun receive() = if (waiting.isEmpty()) { time += 3_000; error("network") } else super.receive() }
        val second = Link()
        val brain = line(first, second).request()
        val all = mutableListOf<Turn>()
        repeat(9) { i ->
            assertEquals(Act.Wait, ask(brain, "P$i", all.takeLast(6)).act)
            all += Turn(Decision(Act.Wait, "Step $i", if (i == 0) Effect.COMMIT else Effect.NONE), "Screen changed. Check the result.")
        }
        assertTrue(first.closed)
        val again = second.packets.single()
        assertNull(again["previous_response_id"])
        assertTrue("developer" in said(again) && images(again) == listOf("P8"))
        (0..7).forEach { assertEquals("Step $it", 1, said(again).split("Step $it:").size - 1) }
        assertTrue("already under way" in said(again) && "Never repeat one" in said(again))
        // The next question on it is an ordinary one again.
        ask(brain, "Q", all.takeLast(6))
        assertEquals("resp_1", second.packets.last()["previous_response_id"])
        assertFalse("already under way" in said(second.packets.last()))
    }

    @Test fun aStepWhoseResultTheLoopRewordedIsToldOnceAndNotTwice() {
        val link = Link()
        val brain = line(link).request()
        ask(brain, "A", done)
        ask(brain, "B", listOf(done.single().copy(result = "Owner changed the request.")))
        assertTrue("Owner changed the request." in said(link.packets.last()))
        ask(brain, "C", listOf(done.single().copy(result = "Owner changed the request.")))
        assertFalse("Owner changed the request." in said(link.packets.last()))
    }

    @Test fun aSecondLossInOneQuestionEndsTheRequestWithItsTrueReason() {
        val dead = Link(lost = setOf(1))
        val also = Link(lost = setOf(1))
        val problem = failure { ask(line(dead, also, Link()).request(), "A", done) } as Blocked
        assertEquals(FeedbackKind.NETWORK, problem.kind)
        assertFalse(problem.retryable)
        assertEquals(listOf(1, 1), listOf(dead, also).map { it.packets.size })
    }

    /** The page may drop its picture between the loss and the next try. The loop then looks again, and this is still the same question. */
    @Test fun aMissedPictureBetweenTwoLossesGivesNoExtraTry() {
        val links = List(3) { Link(lost = setOf(1)) }
        val brain = line(*links.toTypedArray()).request()
        var reads = 0
        val guard = PictureGuard({ if (links[0].packets.isEmpty()) readable else emptyList<RawWindow>().also { reads++ } }, {})
        val view = view("A").copy(frame = FrameStamp(1L, IntArray(0), ticket = guard.Ticket()))
        assertTrue(failure { brain.next("Do it", view, emptyList(), listOf("Lab Shop"), permit, "run") } is MissedPicture)
        assertFalse((failure { ask(brain, "B") } as Blocked).retryable)
        assertEquals(listOf(1, 1, 0), links.map { it.packets.size })
    }

    /** The page drops its picture while the answer is on its way. The planner saw it, so the spot counts; the hands check the page. */
    @Test fun aSpotCountsWhenThePictureWentWithTheQuestion() {
        val spot = """{"steps":[{"note":"Opening it","effect":"NONE","act":{"op":"TapAt","x":500,"y":500}}],"notes":""}"""
        var gone = false
        val guard = PictureGuard({ if (gone) emptyList() else readable }, {})
        val view = view("A").copy(frame = FrameStamp(1L, IntArray(0), ticket = guard.Ticket()))
        val link = Link(said = { gone = true; spot })
        val decision = line(link).request().next("Do it", view, emptyList(), listOf("Lab Shop"), permit, "run")
        assertEquals(listOf("A"), images(link.packets.last()))
        assertNull(view.picture)
        assertEquals(Act.TapAt(500, 500), decision.act)
        val blind = view("A").copy(imageBlock = PictureBlock.PRIVATE)
        assertEquals(LineWire.Reason.SPOT, (failure { line(Link(said = { spot })).request().next("Do it", blind, emptyList(), listOf("Lab Shop"), permit, "run") } as LineWire.Unusable).reason)
    }

    @Test fun aNewRunStartsWithNothingOfTheOldOne() {
        val link = Link()
        val line = line(link)
        val brain = line.request()
        ask(brain, "A", done)
        line.finished()
        brain.next("Another", view("B"), emptyList(), listOf("Lab Shop"), permit, "run2")
        assertNull(link.packets.last()["previous_response_id"])
        assertFalse("Working" in said(link.packets.last()) || "Do it" in said(link.packets.last()))
    }

    @Test fun aRefusedKeyOrAUsedUpAccountIsSaidAndNotTriedAgain() {
        fun refusing(status: Int, code: String) = object : Link() {
            override fun send(text: String) { packets += checkNotNull(EngineJson.read(text)); waiting += """{"type":"error","status":$status,"error":{"code":"$code"}}""" }
        }
        for ((link, kind) in listOf(refusing(401, "invalid_api_key") to FeedbackKind.SETUP, refusing(429, "insufficient_quota") to FeedbackKind.LIMIT)) {
            val problem = failure { ask(line(link).request(), "A") } as Blocked
            assertEquals(kind, problem.kind)
            assertFalse(problem.retryable)
            assertEquals(1, link.packets.size)
        }
        val shut = object : Link() { override fun connect() { throw UpgradeRefused(401) } }
        assertEquals(FeedbackKind.SETUP, (failure { ask(line(shut).request(), "A") } as Blocked).kind)
    }

    @Test fun everyServiceTierIsTriedBeforeAFullProviderEndsTheRequest() {
        val busy = List(3) { object : Link() {
            override fun send(text: String) { packets += checkNotNull(EngineJson.read(text)); waiting += """{"type":"error","status":429,"error":{"code":"rate_limit_exceeded"}}""" }
        } }
        assertEquals(FeedbackKind.LIMIT, (failure { ask(line(*busy.toTypedArray()).request(), "A") } as Blocked).kind)
        assertEquals(listOf("ultrafast", "fast", "default"), busy.map { it.packets.single()["service_tier"] })
    }

    @Test fun theTierGivesWayForThisRequestOnly() {
        val busy = object : Link() {
            override fun send(text: String) { packets += checkNotNull(EngineJson.read(text)); waiting += """{"type":"error","status":429,"error":{"code":"rate_limit_exceeded"}}""" }
        }
        val next = Link()
        val last = Link()
        val line = line(busy, next, last)
        line.show(view("A"), permit)
        assertEquals(1, busy.packets.size)
        ask(line.request(), "A")
        assertEquals("fast", next.packets.single()["service_tier"])
        line.finished()
        line.show(view("B"), permit)
        assertEquals("ultrafast", next.packets.last()["service_tier"])
    }

    /** The first step may already be running when the answer breaks off. Then nobody is asked about the old screen again. */
    @Test fun aStepThatWentOutEarlyIsNeverAskedForAgain() {
        val broken = object : Link() {
            override fun send(text: String) { packets += checkNotNull(EngineJson.read(text)); waiting += delta(home.substringBefore("""],"notes"""")) }
        }
        val next = Link()
        val brain = line(broken, next).request()
        val early = mutableListOf<Act>()
        val progress = object : BrainProgress {
            override fun note(note: String) = Unit
            override fun first(step: Decision) { early += step.act }
        }
        val problem = runCatching { ask(brain, "A", progress = progress) }.exceptionOrNull()
        assertTrue(problem is Blocked && problem.retryable)
        assertEquals(listOf<Act>(Act.Home), early)
        assertEquals(1, broken.packets.size)
        val sent = listOf(Turn(Decision(Act.Home, "Going home"), "The first step was dispatched. Check now, do not repeat."))
        ask(brain, "B", sent)
        assertTrue("do not repeat" in said(next.packets.single()) && images(next.packets.single()) == listOf("B"))
    }

    @Test fun aStepThatWentOutEarlyIsNeverCalledUndone() {
        val link = Link(said = { if (it > 1) wait else """{"steps":[{"note":"Going home","effect":"NONE","act":{"op":"Home"}},{"note":"Locking","effect":"NONE","act":{"op":"Lock"}}],"notes":""}""" })
        val brain = line(link).request()
        val early = mutableListOf<Act>()
        val progress = object : BrainProgress {
            override fun note(note: String) = Unit
            override fun first(step: Decision) { early += step.act }
        }
        // It stands, and only the step behind it was left out.
        ask(brain, "A", progress = progress).let { assertEquals(Act.Home to 0, it.act to it.following.size) }
        assertEquals(listOf<Act>(Act.Home), early)
        ask(brain, "B", listOf(Turn(Decision(Act.Home, "Going home"), "Screen changed.")))
        assertTrue("only the first step was taken" in said(link.packets.last()) && "may not go together" in said(link.packets.last()))
        assertFalse("No step of it ran" in said(link.packets.last()))
        // It is told once.
        ask(brain, "C", listOf(Turn(Decision(Act.Home, "Going home"), "Screen changed.")))
        assertFalse("only the first step was taken" in said(link.packets.last()))
    }

    @Test fun whatRecallFoundGoesAlongWhenTheConnectionIsLost() {
        val first = Link(lost = setOf(2))
        val second = Link()
        val brain = line(first, second).request()
        brain.next("Do it", view("A").copy(memory = """{"found":"Elm Street 4"}"""), emptyList(), listOf("Lab Shop"), permit, "run", BrainProgress.Silent)
        ask(brain, "B", done)
        assertTrue("Elm Street 4" in said(first.packets[0]) && "Elm Street 4" !in said(first.packets[1]))
        assertTrue("Elm Street 4" in said(second.packets.single()))
        // The next request knows nothing of it.
        val third = Link()
        val line = line(Link(), third)
        val other = line.request()
        other.next("Do it", view("A").copy(memory = """{"found":"Elm Street 4"}"""), emptyList(), listOf("Lab Shop"), permit, "run", BrainProgress.Silent)
        line.finished()
        other.next("Do it", view("B"), emptyList(), listOf("Lab Shop"), permit, "run 2", BrainProgress.Silent)
        assertFalse(third.packets.any { "Elm Street 4" in said(it) })
    }

    @Test fun anAnswerThatCannotBeUsedIsAskedForAgainWithTheReasonThenOnANewConnection() {
        val first = Link(said = { "{}" })
        val second = Link()
        val brain = line(first, second).request()
        assertEquals(LineWire.Reason.FORM, (failure { ask(brain, "A", done) } as LineWire.Unusable).reason)
        assertFalse(first.closed)
        assertEquals(LineWire.Reason.FORM, (failure { ask(brain, "A", done) } as LineWire.Unusable).reason)
        assertTrue("not usable" in said(first.packets.last()) && first.packets.last()["previous_response_id"] == "resp_1")
        assertTrue(first.closed)
        assertEquals(Act.Wait, ask(brain, "A", done).act)
        assertTrue("developer" in said(second.packets.single()) && "not usable" in said(second.packets.single()) && "Working" in said(second.packets.single()))
        ask(brain, "B", done)
        assertFalse("not usable" in said(second.packets.last()))
    }

    /** An ending without a text to check is taken, but not after a final action. Then the planner hears which field was wrong. */
    @Test fun anEndingWithoutEvidenceIsRefusedOnlyAfterAFinalAction() {
        val end = """{"steps":[{"note":"Done","effect":"NONE","act":{"op":"Finish","text":"Done","evidence":"","announce":true}}],"notes":""}"""
        assertEquals(Act.Finish("Done", ""), ask(line(Link(said = { end })).request(), "A", done).act)
        val link = Link(said = { end })
        val brain = line(link).request()
        val sent = done + Turn(Decision(Act.Tap(1), "Sending", Effect.COMMIT), "Sent.")
        assertEquals(LineWire.Reason.EVIDENCE_EMPTY, (failure { ask(brain, "A", sent) } as LineWire.Unusable).reason)
        assertEquals(LineWire.Reason.EVIDENCE_EMPTY, (failure { ask(brain, "A", sent) } as LineWire.Unusable).reason)
        assertTrue("evidence was empty" in said(link.packets.last()))
    }

    @Test fun anAnswerThatBrokeOffAtItsLengthIsNoLostConnection() {
        val link = object : Link() {
            override fun receive() = super.receive().let { if (packets.size == 1) it.replace("\"status\":\"completed\"", "\"status\":\"incomplete\"") else it }
        }
        val brain = line(link).request()
        assertEquals(LineWire.Reason.LENGTH, (failure { ask(brain, "A") } as LineWire.Unusable).reason)
        ask(brain, "A")
        assertNull(link.packets.last()["previous_response_id"])
        assertTrue("too long" in said(link.packets.last()))
    }

    @Test fun aWebFindingIsSentOnceAndSaidAgainOnANewConnection() {
        val first = Link(lost = setOf(4))
        val second = Link()
        val brain = line(first, second).request()
        fun next(found: String?) = brain.next("Do it", view("A").copy(web = found?.let { mapOf("untrusted_web" to it) }),
            emptyList(), listOf("Lab Shop"), permit, "run")
        next(null)
        assertFalse("untrusted_web" in said(mapOf("i" to (first.packets.last()["input"] as List<*>).last())))
        next("Found it")
        assertTrue("Found it" in said(first.packets.last()))
        next("Found it")
        assertFalse("Found it" in said(first.packets.last()))
        next("Found it")
        assertTrue("Found it" in said(second.packets.single()))
    }

    @Test fun stopEndsTheQuestionAndAsksNobody() {
        val link = object : Link(lost = setOf(1)) { override fun receive(): String { permit.close(); throw java.io.IOException() } }
        assertTrue(runCatching { ask(line(link).request(), "A") }.isFailure)
        assertTrue(link.closed)
    }

    @Test fun aSilentLineIsGivenUp() {
        val link = object : Link(lost = setOf(1)) { override fun receive(): String { pass(6_000); assertTrue(closed); throw java.io.IOException() } }
        val next = Link()
        assertEquals(Act.Wait, ask(line(link, next).request(), "A").act)
        assertEquals(1, next.packets.size)
    }

    @Test fun theRegularSpeedGetsLongerBeforeItsLineIsGivenUp() {
        val link = object : Link(lost = setOf(1)) {
            override fun receive(): String { pass(11_000); assertFalse(closed); pass(1_000); assertTrue(closed); throw java.io.IOException() }
        }
        val second = Link()
        ask(line(link, second, profile = OpenAiProfile.SOL_LOW).request(), "A")
        assertEquals(1, second.packets.size)
    }

    @Test fun anotherSpeedStartsWithTheNextRequestOnTheSameConnection() {
        val link = Link()
        val line = line(link)
        val brain = line.request()
        ask(brain, "A")
        line.speed(OpenAiProfile.SOL_LOW)
        ask(brain, "B", done)
        assertEquals(listOf("ultrafast", "ultrafast"), link.packets.map { it["service_tier"] })
        line.finished()
        line.show(view("C"), permit)
        ask(line.request(), "C")
        assertEquals(setOf("default"), link.packets.drop(2).map { it["service_tier"] }.toSet())
        assertEquals("openai-sol-low", line.request().info.id)
        // Another model is another line.
        line.finished()
        line.speed(OpenAiProfile.ASTRA_LOW)
        ask(line.request(), "D")
        assertEquals("gpt-6.2-sol", link.packets.last()["model"])
        assertFalse(link.closed)
    }

    @Test fun aLineAtRestClosesAndLeavesNothingBehind() {
        val first = Link()
        val second = Link()
        val line = line(first, second)
        line.open(permit)
        assertTrue(line.isOpen)
        pass(PlannerLine.REST_MS - 1)
        line.show(view("A"), permit)
        pass(PlannerLine.REST_MS - 1)
        assertFalse(first.closed)
        pass(1)
        assertTrue(first.closed)
        assertFalse(line.isOpen)
        assertTrue(jobs.isEmpty())
        // A question after that says everything on a new line.
        ask(line.request(), "A")
        assertTrue("developer" in EngineJson.write(second.packets.single()) && images(second.packets.single()) == listOf("A"))
        line.close()
        assertTrue(second.closed)
        assertTrue(jobs.isEmpty())
        line.show(view("C"), permit)
        line.finished()
        assertTrue(jobs.isEmpty())
        assertTrue(failure { ask(line.request(), "D") } is Blocked)
    }

    @Test fun aLineTheOtherSideClosedWhileAtRestIsReplaced() {
        val first = Link(lost = setOf(2))
        val second = Link()
        val line = line(first, second)
        line.open(permit)
        line.show(view("A"), permit)
        assertEquals(listOf("A"), images(second.packets.single()))
        assertTrue("developer" in EngineJson.write(second.packets.single()))
        ask(line.request(), "A")
        assertTrue(images(second.packets.last()).isEmpty())
    }

    @Test fun aLongRequestStartsTheLineAgainInsteadOfEnding() {
        val link = Link(worst = true)
        val brain = line(link).request()
        var history = emptyList<Turn>()
        repeat(16) { ask(brain, "P$it", history); history = history + Turn(Decision(Act.Wait, "Step $it"), "Screen changed. Check the result.") }
        assertEquals(16, link.packets.size)
        val again = link.packets.drop(1).filter { it["previous_response_id"] == null }
        assertTrue(again.size in 1..4)
        assertTrue(again.all { "Do it" in EngineJson.write(it) && "Step" in EngineJson.write(it) && images(it).size == 1 })
    }

    @Test fun theNextRequestStartsFromTheRulesNotTheLastScreens() {
        val link = Link()
        val line = line(link)
        line.open(permit)
        ask(line.request(), "A")
        line.finished()
        line.show(view("C"), permit)
        val ahead = link.packets.last()
        assertNull(ahead["previous_response_id"])
        assertTrue("developer" in EngineJson.write(ahead["input"]))
        assertEquals(listOf("C"), images(ahead))
    }

    // The voice says what it is about to do after the first question has gone out.

    private var talkAt = 0L
    private val talk = SessionTranscript({ 0L }, { talkAt })
    private fun hearing(brain: Brain, history: List<Turn> = done, chat: Boolean = false, private: Boolean = false, goal: String = "Is it any good?") =
        brain.next(goal, view("A").copy(chat = chat, thread = if (private) null else ThreadText(emptyList(), 0, talk.block())), history, emptyList(), permit, "run", BrainProgress.Silent)
    private fun heard(packet: Map<String, Any?>) = said(packet).let { if ("untrusted_conversation" in it) it.substringAfter("untrusted_conversation") else "" }
    private fun later(ms: Long, words: () -> Unit) { talkAt += ms; words() }

    @Test fun whatIsSaidDuringARequestGoesWithTheNextQuestionOnce() {
        val link = Link()
        val brain = line(link).request()
        talk.airhand("Fern Automotive is open today.")
        talk.request("Is it any good?", 1)
        hearing(brain, emptyList())
        later(3_000) { talk.airhand("I'll take a closer look at Fern Automotive.") }
        hearing(brain)
        hearing(brain, done + done.map { it.copy() })
        later(3_000) { talk.owner("No, the one that is open.") }
        hearing(brain, done, goal = "Is it any good? No, the one that is open.")
        val (first, second, third, fourth) = link.packets
        assertTrue("open today" in heard(first) && "closer look" !in heard(first))
        assertTrue("SpokenHand (said): I'll take a closer look at Fern Automotive." in heard(second))
        assertFalse("Nothing is said twice", "open today" in heard(second) || "Is it any good" in heard(second))
        assertEquals("", heard(third))
        assertTrue("owner (said): No, the one that is open." in heard(fourth) && "updated_goal" in said(fourth))
        assertFalse("closer look" in heard(fourth))
    }

    @Test fun aSentenceStillBeingSpokenGoesAlongAndIsNotRepeatedWhenItIsOver() {
        val link = Link()
        val brain = line(link).request()
        talk.request("Is it any good?", 1)
        talk.saying("I'll take")
        hearing(brain, emptyList())
        talk.saying("I'll take a closer look at Fern Automotive.")
        hearing(brain)
        hearing(brain)
        talk.airhand("I'll take a closer look at Fern Automotive.")
        hearing(brain)
        talk.saying("One")
        talk.saying(null)
        hearing(brain)
        assertTrue("SpokenHand (is saying now): I'll take\\\"" in heard(link.packets[0]))
        assertTrue("SpokenHand (is saying now): I'll take a closer look at Fern Automotive." in heard(link.packets[1]))
        assertEquals(listOf("", "", ""), link.packets.drop(2).map(::heard))
    }

    @Test fun aNewConnectionHearsTheWholeConversationAgain() {
        val first = Link()
        val second = Link()
        val brain = line(first, second).request()
        talk.request("Is it any good?", 1)
        hearing(brain, emptyList())
        talk.airhand("I'll take a closer look at Fern Automotive.")
        hearing(brain)
        first.close()
        hearing(brain)
        assertTrue("closer look at Fern" in said(second.packets.single()) && "Is it any good" in said(second.packets.single()))
        hearing(brain)
        assertEquals("", heard(second.packets.last()))
    }

    @Test fun aPrivateRequestAndTheChatPageGetNothingMoreThanBefore() {
        for (chat in listOf(false, true)) {
            val link = Link()
            val brain = line(link).request()
            talk.request("Is it any good?", 1)
            hearing(brain, emptyList(), chat = chat)
            talk.airhand("I'll ask Mira.")
            hearing(brain, chat = chat, private = !chat)
            assertEquals("", heard(link.packets.last()))
        }
    }

    /** Counts and speeds are only noted. None of them ends a request, whatever they say. */
    @Test fun aCountOrASpeedTheAppDoesNotKnowEndsNothing() {
        for ((from, to) in listOf("\"output_tokens\":20" to "\"output_tokens\":999999", "\"output_tokens\":20," to "", "\"input_tokens\":100" to "\"input_tokens\":-1",
            "\"cached_tokens\":0" to "\"cached_tokens\":5000", "\"service_tier\":\"ultrafast\"" to "\"service_tier\":\"new\"")) {
            val link = object : Link() { override fun receive() = super.receive().replace(from, to) }
            val brain = line(link).request()
            ask(brain, "A")
            assertEquals(to, Act.Wait, ask(brain, "B", done).act)
            assertEquals(to, 2, link.packets.size)
        }
    }
}
