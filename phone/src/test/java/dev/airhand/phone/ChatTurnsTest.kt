package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** What becomes of a message that is typed while earlier ones have no answer yet. With real threads; the answers and the checks end when the test says so. */
class ChatTurnsTest {
    private class Phone : ChatTurns.Host {
        val chat = java.util.concurrent.CopyOnWriteArrayList<ChatItem>()
        val runs = LinkedBlockingQueue<Work>()
        val checks = LinkedBlockingQueue<Check>()
        val told = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var held = false
        @Volatile var shown: String? = null
        @Volatile var stores = true
        /** Right before something is stored. */
        @Volatile var storing: () -> Unit = {}
        /** Right after an answer is told, on the thread of the line. */
        @Volatile var afterwards: () -> Unit = {}
        @Volatile var began: (ChatTurns.Run) -> Unit = {}
        val twice = java.util.concurrent.atomic.AtomicInteger()
        override var unanswered = emptySet<String>()
        class Work(val run: ChatTurns.Run) {
            val done = CountDownLatch(1)
            @Volatile var outcome = ChatTurns.Outcome(ChatItem.Kind.ANSWER, "Answer")
            fun words() = run.messages.map { it.text }
        }
        class Check(val open: List<List<String>>, val item: ChatItem, val permit: AccessWindow) {
            val answer = LinkedBlockingQueue<() -> ChatFollowUp.Verdict>()
            fun say(kind: ChatFollowUp.Kind, vararg of: Int) { answer += { ChatFollowUp.Verdict(kind, of.toList()) } }
        }
        override fun begin() { if (held) twice.incrementAndGet(); check(!held); held = true }
        override fun rest() { held = false }
        override fun show(key: String?) { shown = key }
        override fun window() = AccessWindow.agent({ System.nanoTime() / 1_000_000 }) { held }
        override fun decide(open: List<List<ChatItem>>, incoming: ChatItem, permit: AccessWindow): ChatFollowUp.Verdict {
            val check = Check(open.map { turn -> turn.map { it.text } }, incoming, permit)
            permit.bind { check.answer += { error("closed") } }
            checks += check
            return check.answer.take()()
        }
        override fun answer(run: ChatTurns.Run): ChatTurns.Outcome {
            began(run)
            val work = Work(run)
            run.onEnd { work.done.countDown() }
            runs += work
            work.done.await()
            return work.outcome
        }
        override fun store(item: ChatItem): Boolean { storing(); return stores.also { if (it) chat += item } }
        override fun answered(reply: ChatItem, outcome: ChatTurns.Outcome) { told += "answered " + reply.kind; afterwards() }
        override fun takenBack(turn: List<ChatItem>, by: ChatItem, asks: Boolean) { told += "back " + turn.joinToString("+") { it.text } }
    }
    private val phone = Phone()
    private var turns = ChatTurns(phone, limitMs = 5_000)
    private var clock = 0L

    private fun type(text: String, photo: String = "", quote: ChatItem.Quote? = null) = ChatItem(ChatItem.fresh(), ++clock, ChatItem.Kind.TYPED, text, quote, photo)
        .also { phone.chat += it; turns.coming(listOf(it)); turns.ask(listOf(it)) }
    private fun run() = checkNotNull(phone.runs.poll(5, TimeUnit.SECONDS)) { "nothing is being answered" }
    private fun check() = checkNotNull(phone.checks.poll(5, TimeUnit.SECONDS)) { "nothing was checked" }
    private fun Phone.Work.answer(text: String = "Answer", kind: ChatItem.Kind = ChatItem.Kind.ANSWER) { outcome = ChatTurns.Outcome(kind, text); done.countDown() }
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!ok()) { assertTrue(what, System.nanoTime() < end); Thread.sleep(2) }
    }
    /** Nothing is open, held or left over. */
    private fun quiet() {
        until("the keys are let go") { !phone.held }
        assertNull(phone.shown)
        assertEquals("no orphan after a restart", emptySet<String>(), phone.unanswered)
        assertNull("nothing more is answered", phone.runs.poll(50, TimeUnit.MILLISECONDS))
        assertTrue(phone.chat.none { turns.busy(it.key) })
    }
    /** For each typed message what became of it. */
    private fun became(vararg items: ChatItem) = items.map { t -> synchronized(phone.chat) { phone.chat.filter { it.to == t.key }.map { it.kind.name + it.text.takeIf(String::isNotEmpty)?.let { " $it" }.orEmpty() } } }

    @Test fun oneMessageIsAnsweredWithoutACheck() {
        val a = type("Which lamps suit a small desk?")
        val work = run()
        assertTrue(phone.held && turns.busy(a.key) && phone.shown == a.key)
        work.answer()
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer")), became(a))
        assertTrue(phone.checks.isEmpty())
    }

    @Test fun anotherQuestionWaitsAndTheRunningOneGoesOn() {
        val a = type("Which one is easier to clean?")
        val first = run()
        val b = type("And how heavy is it?")
        val check = check()
        assertEquals(listOf(listOf("Which one is easier to clean?")), check.open)
        assertFalse(first.run.over)
        check.say(ChatFollowUp.Kind.NEXT)
        until("it waits") { phone.checks.isEmpty() && turns.busy(b.key) }
        assertEquals(a.key, phone.shown)
        first.answer("The pebble lamp")
        val second = run()
        assertEquals(listOf("And how heavy is it?"), second.words())
        second.answer("2 pounds")
        quiet()
        assertEquals(listOf(listOf("ANSWER The pebble lamp"), listOf("ANSWER 2 pounds")), became(a, b))
    }

    @Test fun aChangeStartsTheWorkOverWithBothAndGetsTheOnlyAnswer() {
        val a = type("Which one is easier to clean?", photo = "p1")
        val first = run()
        val b = type("Only the ones under $20")
        check().say(ChatFollowUp.Kind.CHANGE, 1)
        val second = run()
        assertTrue(first.run.over && !first.run.takenBack)
        assertEquals(listOf(a, b), second.run.messages)
        assertEquals(b.key, phone.shown)
        assertTrue(turns.busy(a.key) && turns.busy(b.key))
        assertEquals("one entry for both, so a closed app has one orphan", setOf(b.key + " " + a.key), phone.unanswered)
        second.answer("The pebble lamp, at $18.50")
        quiet()
        assertEquals(listOf(emptyList(), listOf("ANSWER The pebble lamp, at $18.50")), became(a, b))
        assertEquals(listOf(a.key), phone.chat.last().also)
        assertEquals(listOf("answered ANSWER"), phone.told)
    }

    @Test fun whatOnlyTakesBackEndsTheWorkAndGetsNoAnswer() {
        val a = type("Which one is easier to clean?")
        val first = run()
        val b = type("Laisse tomber")
        check().say(ChatFollowUp.Kind.TAKE_BACK, 1)
        until("ended") { first.run.over }
        assertTrue(first.run.takenBack)
        quiet()
        assertEquals(listOf(listOf("CANCELLED"), emptyList()), became(a, b))
        assertEquals("no notice", listOf("back Which one is easier to clean?"), phone.told)
        // The chat goes on as if nothing had been.
        val c = type("How tall is it?")
        run().answer()
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer")), became(c))
    }

    @Test fun whatTakesBackAndAsksIsAnswered() {
        val a = type("Which one is easier to clean?")
        run()
        val b = type("Never mind. How tall is it?")
        check().say(ChatFollowUp.Kind.TAKE_BACK_AND_ASK, 1)
        val second = run()
        assertEquals("written down before the next answer begins", listOf("back Which one is easier to clean?"), phone.told)
        assertEquals(listOf(b), second.run.messages)
        second.answer("8 to 12 inches")
        quiet()
        assertEquals(listOf(listOf("CANCELLED"), listOf("ANSWER 8 to 12 inches")), became(a, b))
    }

    @Test fun ofSeveralOnlyTheOneMeantIsTakenBack() {
        val a = type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        val c = type("Never mind")
        val check = check()
        assertEquals(listOf(listOf("One"), listOf("Two")), check.open)
        check.say(ChatFollowUp.Kind.TAKE_BACK, 2)
        until("marked") { became(b).single() == listOf("CANCELLED") }
        assertFalse("the running one goes on", first.run.over)
        first.answer()
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer"), listOf("CANCELLED"), emptyList()), became(a, b, c))
    }

    @Test fun allOfThemWithTheMessagesThatChangedThem() {
        val a = type("One"); run()
        val b = type("One, but blue"); check().say(ChatFollowUp.Kind.CHANGE, 1); val second = run()
        val c = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        val d = type("Forget all of it")
        val check = check()
        assertEquals(listOf(listOf("One", "One, but blue"), listOf("Two")), check.open)
        check.say(ChatFollowUp.Kind.TAKE_BACK, 1, 2)
        until("ended") { second.run.over }
        quiet()
        assertEquals(listOf(listOf("CANCELLED"), listOf("CANCELLED"), listOf("CANCELLED"), emptyList()), became(a, b, c, d))
    }

    @Test fun aChangeOfOneThatWaitsLeavesTheRunningOne() {
        val a = type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        val c = type("Two, in blue"); check().say(ChatFollowUp.Kind.CHANGE, 2)
        until("joined") { phone.unanswered == setOf(a.key, c.key + " " + b.key) }
        assertFalse(first.run.over)
        first.answer()
        val second = run()
        assertEquals(listOf("Two", "Two, in blue"), second.words())
        second.answer("Both")
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer"), emptyList(), listOf("ANSWER Both")), became(a, b, c))
    }

    @Test fun aMessageThatComesAsTheAnswerIsReadyIsAnOrdinaryNextQuestion() {
        for (kind in listOf(ChatFollowUp.Kind.CHANGE, ChatFollowUp.Kind.TAKE_BACK, ChatFollowUp.Kind.TAKE_BACK_AND_ASK)) {
            val a = type("One"); val first = run()
            val b = type("Only the blue ones"); val check = check()
            first.answer()
            // Its turn has come, so nobody waits for the check. Its word comes too late.
            val second = run()
            assertEquals(listOf("Only the blue ones"), second.words())
            assertFalse("the check is ended", check.permit.active())
            check.say(kind, 1)
            second.answer("Next")
            quiet()
            assertEquals(listOf(listOf("ANSWER Answer"), listOf("ANSWER Next")), became(a, b))
        }
    }

    @Test fun aCheckAboutOneAnsweredMeanwhileTouchesNoOther() {
        val a = type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        val c = type("Forget the first one"); val check = check()
        first.answer()
        val second = run()
        check.say(ChatFollowUp.Kind.TAKE_BACK, 1)
        until("in line") { turns.busy(c.key) && phone.checks.isEmpty() }
        assertFalse(second.run.over)
        second.answer("Second")
        run().answer("Third")
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer"), listOf("ANSWER Second"), listOf("ANSWER Third")), became(a, b, c))
    }

    @Test fun twoQuicklyAfterEachOtherAreSortedInTheirOrder() {
        val a = type("One"); run()
        val b = type("Only the blue ones"); val c = type("And under $20")
        val check = check()
        assertTrue("one check at a time", phone.checks.isEmpty())
        check.say(ChatFollowUp.Kind.CHANGE, 1)
        run()
        val next = check()
        assertEquals(listOf(listOf("One", "Only the blue ones")), next.open)
        next.say(ChatFollowUp.Kind.CHANGE, 1)
        val last = run()
        assertEquals(listOf(a, b, c), last.run.messages)
        assertEquals(setOf(listOf(c, b, a).joinToString(" ") { it.key }), phone.unanswered)
        last.answer("All three")
        quiet()
        assertEquals(listOf(emptyList(), emptyList(), listOf("ANSWER All three")), became(a, b, c))
    }

    @Test fun unsureTooSlowOrBrokenIsAnotherQuestion() {
        turns = ChatTurns(phone, limitMs = 60)
        for (reply in listOf<(Phone.Check) -> Unit>({ it.say(ChatFollowUp.Kind.UNSURE) }, { it.answer += { error("no network") } }, { it.say(ChatFollowUp.Kind.TAKE_BACK, 7) },
            { it.say(ChatFollowUp.Kind.TAKE_BACK) }, { })) {
            val a = type("One"); val first = run()
            val b = type("Never mind"); val check = check()
            reply(check)
            until("the check is over") { !check.permit.active() }
            assertFalse(first.run.over)
            first.answer()
            run().answer("Fine")
            quiet()
            assertEquals(listOf(listOf("ANSWER Answer"), listOf("ANSWER Fine")), became(a, b))
        }
    }

    @Test fun moreThanOneAnswerCanTakeInIsAnotherQuestion() {
        val all = mutableListOf(type("0")); run()
        repeat(ChatTurns.MOST - 1) { all += type("$it more"); check().say(ChatFollowUp.Kind.CHANGE, 1); assertEquals(all, run().also { w -> phone.runs.offer(w) }.run.messages); phone.runs.clear() }
        val last = type("one too many"); check().say(ChatFollowUp.Kind.CHANGE, 1)
        until("in line") { last.key in phone.unanswered }
        assertTrue(turns.busy(all[0].key))
    }

    @Test fun aFailedAnswerOfAChangedRequestCanBeTriedAgainWhole() {
        val a = type("One"); run()
        val b = type("Only the blue ones"); check().say(ChatFollowUp.Kind.CHANGE, 1)
        run().answer("The connection was lost.", ChatItem.Kind.FAILED)
        quiet()
        val failed = phone.chat.last()
        assertEquals(listOf(b.key, listOf(a.key)), listOf(failed.to, failed.also))
        assertTrue("the older one gets no error", became(a).single().isEmpty())
        turns.coming(listOf(a, b)); turns.ask(listOf(a, b), again = true)
        val again = run()
        assertEquals(listOf(a, b), again.run.messages)
        // Also while another one is being answered: its meaning is known.
        turns.coming(listOf(a)); turns.ask(listOf(a), again = true)
        assertTrue(phone.checks.isEmpty())
        again.answer(); run().answer()
        quiet()
    }

    @Test fun tryAgainPressedTwiceIsAnsweredOnce() {
        val a = type("One"); run().answer("The connection was lost.", ChatItem.Kind.FAILED)
        quiet()
        repeat(2) { if (turns.again(listOf(a))) turns.ask(listOf(a), again = true) }
        run().answer()
        quiet()
        assertEquals(listOf(listOf("FAILED The connection was lost.", "ANSWER Answer")), became(a))
    }

    @Test fun aClosedAppLeavesOneOrphanForAChangedRequestAndNoneForWhatWasTakenBack() {
        val a = type("One"); run()
        val b = type("Only the blue ones"); check().say(ChatFollowUp.Kind.CHANGE, 1); run()
        val c = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        val d = type("Never mind the second one"); check().say(ChatFollowUp.Kind.TAKE_BACK, 2)
        until("marked") { became(c).single().isNotEmpty() && !turns.busy(c.key) }
        // The app is closed here and opens again.
        val left = phone.unanswered
        assertEquals(setOf(b.key + " " + a.key), left)
        assertFalse("still at work", turns.lost(left.single()))
        val after = ChatTurns(phone)
        assertTrue(after.lost(left.single()))
        assertEquals(listOf(a.key, b.key), ChatTurns.keys(left.single()))
        after.told(left.single())
        assertFalse(after.lost(left.single()))
        assertFalse(turns.busy(d.key))
    }

    @Test fun aMessageRightAfterAnAnswerDoesNotBeginASecondTime() {
        type("One")
        val one = run()
        var next: ChatItem? = null
        // Nothing waits any more, and the line has not let go yet.
        phone.afterwards = { phone.afterwards = {}; next = runCatching { type("Two") }.getOrNull() }
        one.answer()
        until("told") { phone.told.isNotEmpty() && phone.afterwards.let { next != null || phone.twice.get() > 0 } }
        assertEquals(0, phone.twice.get())
        run().answer("Second")
        quiet()
        assertEquals(listOf(listOf("ANSWER Second")), became(next!!))
    }

    @Test fun aMessageRightAfterAllWasTakenBackDoesNotBeginASecondTime() {
        type("One"); val one = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        until("in line") { phone.checks.isEmpty() && turns.busy(b.key) }
        // The thread of the line is held up, so what notices that nothing is left can only wait.
        val go = CountDownLatch(1)
        val there = CountDownLatch(1)
        type("Never mind"); val check = check()
        phone.afterwards = { phone.afterwards = {}; there.countDown(); go.await() }
        one.answer()
        assertTrue(there.await(5, TimeUnit.SECONDS))
        check.say(ChatFollowUp.Kind.TAKE_BACK, 2)
        until("taken back") { phone.chat.any { it.kind == ChatItem.Kind.CANCELLED } && !turns.busy(b.key) }
        val d = runCatching { type("Three") }.getOrNull()
        assertEquals(0, phone.twice.get())
        go.countDown()
        run().answer("Third")
        quiet()
        assertEquals(listOf(listOf("CANCELLED"), listOf("ANSWER Third")), became(b, d!!))
    }

    @Test fun aMarkThatCannotBeStoredIsToldLater() {
        val a = type("One"); run()
        type("Never mind")
        phone.stores = false
        check().say(ChatFollowUp.Kind.TAKE_BACK, 1)
        until("let go") { !phone.held }
        assertEquals(setOf(a.key), phone.unanswered)
    }

    // ---- Deleted

    private fun delete(vararg items: ChatItem, anew: Boolean = false, erased: () -> Boolean = { true }): Boolean {
        val keys = items.map { it.key }.toSet()
        return turns.delete(keys, anew) { erased().also { if (it) phone.chat.removeAll { one -> one.key in keys } } }
    }

    @Test fun aDeletedMessageThatWaitsIsNeverAsked() {
        val a = type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        until("in line") { phone.checks.isEmpty() && turns.busy(b.key) }
        assertTrue(delete(b))
        assertFalse("the running one goes on", first.run.over)
        assertEquals(setOf(a.key), phone.unanswered)
        first.answer()
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer"), emptyList()), became(a, b))
    }

    @Test fun deletingTheOneBeingAnsweredEndsItsAnswerAndTheNextBegins() {
        val a = type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        until("in line") { phone.checks.isEmpty() }
        // Its answer is ready at this very moment.
        assertTrue(delete(a) { first.answer("Too late"); Thread.sleep(50); phone.runs.isEmpty() })
        assertTrue(first.run.over && !first.run.takenBack)
        val second = run()
        assertEquals(listOf("Two"), second.words())
        second.answer()
        quiet()
        assertEquals(listOf(emptyList(), listOf("ANSWER Answer")), became(a, b))
        assertEquals(listOf("answered ANSWER"), phone.told)
    }

    @Test fun theOnlyOneDeletedLeavesNothingBehind() {
        val a = type("One"); run()
        assertTrue(delete(a))
        quiet()
        assertTrue(phone.told.isEmpty())
        type("Two"); run().answer(); quiet()
    }

    @Test fun nothingBeginsBeforeItIsGoneFromTheChat() {
        val a = type("One"); run()
        type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        until("in line") { phone.checks.isEmpty() }
        delete(a) { assertNull(phone.runs.poll(100, TimeUnit.MILLISECONDS)); true }
        run().answer()
        quiet()
    }

    @Test fun deletedWhileItIsSortedItsCheckEnds() {
        val a = type("One"); val first = run()
        val b = type("Only the blue ones"); val check = check()
        assertTrue(delete(b))
        assertFalse(check.permit.active())
        assertFalse(first.run.over)
        first.answer()
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer"), emptyList()), became(a, b))
        assertTrue(phone.checks.isEmpty())
    }

    @Test fun aCheckThatReadsADeletedOneIsMadeAnewWithoutIt() {
        type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        until("in line") { phone.checks.isEmpty() && turns.busy(b.key) }
        type("In blue"); val check = check()
        assertEquals(listOf(listOf("One"), listOf("Two")), check.open)
        assertTrue(delete(b))
        assertFalse(check.permit.active())
        val next = check()
        assertEquals(listOf(listOf("One")), next.open)
        next.say(ChatFollowUp.Kind.CHANGE, 1)
        val both = run()
        assertTrue(first.run.over)
        assertEquals(listOf("One", "In blue"), both.words())
        both.answer()
        quiet()
    }

    @Test fun eitherPartOfAJoinedRequestCanBeDeleted() {
        for (which in 0..1) {
            val all = listOf(type("One")).also { run() } + type("Only the blue ones").also { check().say(ChatFollowUp.Kind.CHANGE, 1) }
            val both = run()
            assertTrue(delete(all[which]))
            assertTrue(both.run.over)
            val rest = run()
            assertEquals(listOf(all[1 - which]), rest.run.messages)
            assertEquals("for the case that the app is closed", setOf(all[1 - which].key), phone.unanswered)
            rest.answer()
            quiet()
            assertEquals(listOf(listOf("ANSWER Answer"), emptyList()), became(all[1 - which], all[which]))
            assertEquals(emptyList<String>(), phone.chat.last().also)
        }
    }

    @Test fun deletedBetweenTheStoreAndTheLine() {
        val a = ChatItem(ChatItem.fresh(), ++clock, ChatItem.Kind.TYPED, "One")
        phone.chat += a
        // Before the line has heard of it, and after.
        assertTrue(delete(a))
        turns.coming(listOf(a)); turns.ask(listOf(a))
        quiet()
        val b = ChatItem(ChatItem.fresh(), ++clock, ChatItem.Kind.TYPED, "Two")
        phone.chat += b
        turns.coming(listOf(b))
        assertTrue(delete(b))
        turns.ask(listOf(b))
        quiet()
        assertFalse("nor by Try again", turns.again(listOf(a)))
    }

    @Test fun askedAgainAndDeleted() {
        val a = type("One"); run()
        val b = type("Only the blue ones"); check().say(ChatFollowUp.Kind.CHANGE, 1)
        run().answer("The connection was lost.", ChatItem.Kind.FAILED)
        quiet()
        assertTrue(turns.again(listOf(a, b)))
        assertTrue(delete(a))
        turns.ask(listOf(a, b), again = true)
        val again = run()
        assertEquals(listOf(b), again.run.messages)
        assertTrue(delete(b))
        assertTrue(again.run.over)
        quiet()
    }

    @Test fun aReplyToADeletedOneBeginsAnew() {
        val a = type("One"); run().answer("The connection was lost.", ChatItem.Kind.FAILED); quiet()
        val b = type("And in blue?", quote = ChatItem.Quote("You", "One", a.key)); val first = run()
        assertTrue(turns.again(listOf(a))); turns.ask(listOf(a), again = true)
        assertTrue(delete(a))
        assertTrue("it was given the deleted words", first.run.over)
        assertTrue(turns.deleted(a.key))
        val second = run()
        assertEquals(listOf(b), second.run.messages)
        second.answer()
        quiet()
    }

    @Test fun whatTheConversationKnewOfItEndsTheRunningAnswerToo() {
        val a = type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        until("in line") { phone.checks.isEmpty() && turns.busy(b.key) }
        assertTrue(delete(b, anew = true))
        assertTrue(first.run.over)
        val second = run()
        assertEquals(listOf(a), second.run.messages)
        second.answer()
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer")), became(a))
    }

    @Test fun severalAtOnce() {
        val a = type("One"); val first = run()
        val b = type("Two"); check().say(ChatFollowUp.Kind.NEXT)
        val c = type("Three"); val check = check()
        assertTrue(delete(a, b, c))
        assertTrue(first.run.over && !check.permit.active())
        quiet()
        assertTrue(phone.chat.isEmpty() && phone.told.isEmpty())
    }

    @Test fun whatCannotBeDeletedIsAnswered() {
        val a = type("One"); run()
        val b = type("Only the blue ones"); check().say(ChatFollowUp.Kind.CHANGE, 1); run()
        // As when the phone locks in that moment.
        assertFalse(delete(b) { false })
        assertEquals(setOf(a.key, b.key), phone.unanswered)
        assertFalse(delete(a) { error("the store broke") })
        repeat(2) { run().also { if (it.run.over) run().answer() else it.answer() } }
        quiet()
        assertEquals(listOf(listOf("ANSWER Answer"), listOf("ANSWER Answer")), became(a, b))
    }

    @Test fun aDeletionWaitsUntilATakingBackIsWrittenDown() {
        val a = type("One"); run()
        val there = CountDownLatch(1)
        val go = CountDownLatch(1)
        phone.storing = { phone.storing = {}; there.countDown(); go.await() }
        type("Never mind"); check().say(ChatFollowUp.Kind.TAKE_BACK, 1)
        assertTrue(there.await(5, TimeUnit.SECONDS))
        var before: List<String>? = null
        val gone = Thread { delete(a) { before = phone.told.toList(); true } }.apply { start() }
        Thread.sleep(50)
        assertNull(before)
        go.countDown()
        gone.join(5_000)
        assertEquals("the conversation knows of it by then, and forgets it with the rest", listOf("back One"), before)
        quiet()
    }

    @Test fun deletedBeforeATakingBackIsWrittenDownItGetsNoMark() {
        val a = type("One"); val first = run()
        type("Never mind"); val check = check()
        assertTrue(delete(a) {
            check.say(ChatFollowUp.Kind.TAKE_BACK, 1)
            Thread.sleep(50)
            true
        })
        assertTrue(first.run.over)
        run().answer("Fine")
        quiet()
        assertTrue(phone.told.none { it.startsWith("back") } && became(a).single().isEmpty())
    }

    @Test fun afterARestartTheRestOfAJoinedRequestIsStillKnown() {
        val a = type("One"); run()
        val b = type("Only the blue ones"); check().say(ChatFollowUp.Kind.CHANGE, 1); run()
        turns = ChatTurns(phone)
        assertTrue(delete(b))
        assertEquals(setOf(a.key), phone.unanswered)
        assertTrue(turns.lost(a.key))
        assertTrue(delete(a))
        assertEquals(emptySet<String>(), phone.unanswered)
    }

    @Test fun deletingInAnyOrderSendsNothingThatIsGone() {
        val random = java.util.Random(434)
        val gone = java.util.Collections.synchronizedSet(HashSet<String>())
        val wrong = java.util.Collections.synchronizedList(ArrayList<String>())
        val pump = Thread { runCatching { while (true) { phone.runs.take().let { work -> if (random.nextInt(3) == 0) Thread.sleep(1); work.done.countDown() } } } }.apply { isDaemon = true; start() }
        val sort = Thread { runCatching { while (true) { val c = phone.checks.take()
            when (random.nextInt(4)) { 0 -> c.say(ChatFollowUp.Kind.CHANGE, c.open.size); 1 -> c.say(ChatFollowUp.Kind.TAKE_BACK, 1); 2 -> c.say(ChatFollowUp.Kind.TAKE_BACK_AND_ASK, c.open.size); else -> c.say(ChatFollowUp.Kind.NEXT) } } } }.apply { isDaemon = true; start() }
        phone.began = { run -> run.messages.filter { it.key in gone }.forEach { wrong += it.text } }
        val all = java.util.Collections.synchronizedList(ArrayList<ChatItem>())
        val eraser = Thread { repeat(200) { n -> Thread.sleep(1); synchronized(all) { all.getOrNull(n) }?.let { one -> if (n % 3 != 0) delete(one) { gone += one.key; true } } } }.apply { start() }
        repeat(200) { if (it % 5 == 0) Thread.sleep(2); all += type("m$it") }
        eraser.join(20_000)
        until("all done") { !phone.held && all.none { turns.busy(it.key) } }
        pump.interrupt(); sort.interrupt()
        assertEquals(emptyList<String>(), wrong)
        assertEquals(emptySet<String>(), phone.unanswered)
        assertEquals(0, phone.twice.get())
    }

    @Test fun manyMessagesInAnyOrderLoseNothing() {
        val random = java.util.Random(398)
        val pump = Thread { runCatching { while (true) { phone.runs.take().done.countDown() } } }.apply { isDaemon = true; start() }
        val sort = Thread { runCatching { while (true) { val c = phone.checks.take()
            when (random.nextInt(4)) { 0 -> c.say(ChatFollowUp.Kind.CHANGE, c.open.size); 1 -> c.say(ChatFollowUp.Kind.TAKE_BACK, 1); 2 -> c.say(ChatFollowUp.Kind.TAKE_BACK_AND_ASK, c.open.size); else -> c.say(ChatFollowUp.Kind.NEXT) } } } }.apply { isDaemon = true; start() }
        val all = List(300) { if (it % 7 == 0) Thread.sleep(1); type("m$it") }
        until("all done") { !phone.held && all.none { turns.busy(it.key) } }
        pump.interrupt(); sort.interrupt()
        assertEquals(emptySet<String>(), phone.unanswered)
        val replies = phone.chat.filter { it.to.isNotEmpty() }
        assertEquals("never two for one message", replies.size, replies.map { it.to }.toSet().size)
        val taken = replies.flatMap { it.also }.toSet()
        assertTrue("what an answer took in has none of its own", replies.none { it.to in taken })
    }
}
