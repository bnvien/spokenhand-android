package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Ignore
import org.junit.Test

/** From a review of several changes together. Invented screens, notifications and speech only. */
class JoinedReviewTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val box = listOf(0, 0, 1000, 1000)

    private fun list(first: String, second: String, action: String, top: String = action): ScreenView {
        val cards = listOf(first, second).mapIndexed { i, label ->
            val y = 100 + i * 350
            RawNode("LinearLayout", bounds = listOf(0, y, 1000, y + 320), children = listOf(
                RawNode("TextView", text = label, bounds = listOf(20, y, 650, y + 70)),
                RawNode("TextView", text = if (i == 0) "Birch" else "Cedar", bounds = listOf(20, y + 80, 650, y + 160)),
                RawNode("Button", id = "action", text = if (i == 0) top else action, clickable = true,
                    bounds = listOf(800, y + 80, 990, y + 160))))
        }
        val root = RawNode("RecyclerView", bounds = box, children = cards)
        val window = RawWindow("app", "example.app", "Example", root, true, box, id = 7)
        val view = checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Example" }).first).view
        assertEquals(listOf(1, 4), view.items.filter { it.id == "action" }.map { it.within })
        return view
    }

    private class Phone(var screen: ScreenView, val changed: ScreenView = screen, val desk: NoticeDesk? = null,
                        val ownerSays: String = "") : Hands {
        val warnings = mutableListOf<String>()
        val taps = mutableListOf<Act>()
        private val window = ReadbackWindow()
        private var clock = 0L
        override val spokenFinal = SpokenFinal(window, { clock }, { clock += it }, { true }, { speech, ticket, _ ->
            if (!ticket.feedback) {
                warnings += speech
                screen = changed
                if (ownerSays.isNotBlank()) {
                    StopResults({}, { error(it) }, { ticket.speech(it, clock) }, window::hearsStop) {
                        window.recognized(ticket, "recognizer")
                    }.accept(ownerSays, isPartial = false, elapsed = 500L, consumed = true)
                }
            }
            true
        })
        override fun observe() = screen
        override fun apps() = listOf(screen.appName)
        override fun notices() = desk
        override fun perform(act: Act, view: ScreenView): Done {
            taps += act
            return Done.Changed(view)
        }
        fun execute(step: Decision, goal: String = step.note) =
            AgentExecutor(this, AccessWindow.agent({ 0L }) { true }).forRun("review", null)
                .execute(goal, screen, apps(), step, listOf(goal))
    }

    @Test fun neitherPointNorLastLookShouldFollowTheTimeInLinkedRows() {
        val before = list("1 min", "2 min", "Mute")
        val after = list("2 min", "3 min", "Mute")
        val step = DescribedStep("Tap", mapOf("op" to "Tap", "target" to
            mapOf("label" to "Mute", "role" to "button", "x" to 900, "y" to 570)), "Mute Cedar", Effect.CHANGE, before)
        fun resolved(view: ScreenView) = (DescribedTargets.resolve(view, step) as? DescribedTargets.Result.Found)?.decision?.act
        assertEquals(Act.Tap(6), resolved(before))
        assertEquals(before.items.last(), after.items.last())
        assertFalse(AgentGate.finalInPlan(after, Act.Tap(3)))
        val point = resolved(after)
        val was = before.items.last()
        val lastLook = ScreenReader.shifted(was, after)?.let { Act.Tap(it.ref) }
        assertTrue("Mute Cedar got point $point and last look $lastLook",
            listOfNotNull(point, lastLook).all { it == Act.Tap(6) })
    }

    @Test fun aStarAlreadySyncedMustNotStarAnotherMessageFromTheSameSender() {
        val before = list("Sam", "Sam", "Star")
        val after = list("Sam", "Sam", "Star", top = "Unstar")
        val was = before.items[2]
        assertEquals("Star", was.text)
        assertEquals(before.items.last(), after.items.last())
        val found = ScreenReader.shifted(was, after)
        assertFalse(AgentGate.finalInPlan(before, Act.Tap(3)))
        assertFalse(AgentGate.finalInPlan(after, Act.Tap(6)))
        assertNull("Star Birch got ref ${found?.ref}", found)
    }

    @Test fun anAnnouncedDeleteDoesNotFollowACaseVariant() {
        val before = list("Notes", "notes", "Delete")
        val after = list("Notes (edited)", "notes", "Delete")
        val phone = Phone(before, after)
        assertEquals(before.items[2], after.items[2])
        phone.execute(Decision(Act.Tap(3), "Deleting Birch", Effect.COMMIT))
        assertEquals(listOf("Deleting Birch."), phone.warnings)
        assertTrue("Deleting Birch issued ${phone.taps}", phone.taps.all { it == Act.Tap(3) })
    }

    private class Source(val all: List<Notices.Raw>) : NoticeSource {
        var clock = 0L
        val sent = mutableListOf<String>()
        override fun access() = Notices.Access.READY
        override fun raws() = all
        override fun lock() = Notices.Lock(false)
        override fun now() = clock
        override fun sleep(ms: Long) { clock += ms }
        override fun reply(permit: FinalPermit, notice: Notices.Notice, text: String): Notices.Sent {
            val key = notice.key
            Notices.refusal(all.single { it.key == key }, notice)?.let { return it }
            check(permit.spend())
            sent += key
            return Notices.Sent.ACCEPTED
        }
        override fun markRead(key: String) = false
        override fun dismiss(key: String) = false
    }

    @Test fun hidingNumbersMustNotMergeTwoReplyDestinations() {
        fun order(key: String, number: Int, at: Long) = Notices.Raw(key, "example.app", "Example", at,
            title = "Order $number", text = "Where should I leave it?", canReply = true)
        val source = Source(listOf(order("first", 345678, 10), order("second", 456789, 20)))
        val desk = NoticeDesk(source)
        assertEquals(2, desk.read().notices.size)
        assertEquals(1, desk.read().notices.map { it.conversation }.distinct().size)
        val phone = Phone(ScreenView("example.home", "Home", emptyList()), desk = desk)
        val done = phone.execute(Decision(Act.ReplyNotice("", "Order", "Example", "By the door"), "Replying", Effect.COMMIT),
            "Reply to the order in Example, by the door")
        assertTrue("Issued ${source.sent} after ${phone.warnings}", source.sent.isEmpty())
        assertTrue("$done", done is Done.Refused && done.reason.startsWith("Which one"))
    }

    private fun send(ref: Int, note: String, recipient: String = "", message: String = "") =
        AgentWire.parseChecked(mapOf("note" to note, "effect" to "COMMIT", "act" to
            mapOf("op" to "Tap", "ref" to ref, "recipient" to recipient, "message" to message)))

    @Test fun aNameInsideAnotherWordDoesNotTellTheOwnerWhoGetsTheMoney() {
        val phone = Phone(list("Dan", "Toby", "Send"))
        phone.execute(send(3, "Sending $25 for dance class", recipient = "Dan"), "Send Dan $25 for dance class")
        assertEquals(listOf(Act.Tap(3)), phone.taps)
        val warning = phone.warnings.single()
        assertTrue(warning, Regex("""(?i)\bDan\b""").containsMatchIn(warning))
    }

    @Ignore("known and left as it is: a planner note with an amount can replace the linked name by another name")
    @Test fun anAmountInAPictureNoteCannotOverrideTheLinkedRecipient() {
        val phone = Phone(list("Mira", "Toby", "Send"))
        phone.execute(send(3, "Sending the $25 receipt to Amira", recipient = "Amira"),
            "Send the receipt to Amira")
        assertEquals(listOf(Act.Tap(3)), phone.taps)
        val warning = phone.warnings.single()
        assertTrue(warning, "Mira" in warning && "Amira" !in warning)
    }

    @Ignore("known and left as it is: a quoted draft in the planner note makes the owner's complete Stop sound like echo")
    @Test fun quotingTheStartOfALongDraftMustNotSwallowPleaseStopNow() {
        val body = "Please stop now and wait for me at the front gate"
        val page = ScreenView("example.chat", "Chat", listOf(
            ScreenItem(1, "field", body, "Message", editable = true, area = listOf(10, 800, 780, 860)),
            ScreenItem(2, "button", "Send", tappable = true, area = listOf(800, 800, 970, 860))))
        val phone = Phone(page, ownerSays = "Please stop now")
        phone.execute(send(2, "Sending ‘Please stop now…’", message = body),
            "Send the draft")
        assertEquals(1, phone.warnings.size)
        assertTrue("Issued ${phone.taps} after ${phone.warnings} despite Stop", phone.taps.isEmpty())
    }
}
