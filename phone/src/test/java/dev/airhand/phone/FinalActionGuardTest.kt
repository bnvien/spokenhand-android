package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * No second model reviews an action. Every step the planner marks final gets the
 * same guard: a question, and nothing without the owner's yes or after a stop. Without a voice nothing happens.
 */
class FinalActionGuardTest {
    private val permit = AccessWindow.agent({ 0L }) { true }
    private fun button(ref: Int, text: String) = ScreenItem(ref, "button", text, tappable = true,
        area = listOf(600, ref * 100, 950, ref * 100 + 80))

    private class Phone(var screen: ScreenView, val stop: Boolean = false, speaks: Boolean = true) : Hands {
        val events = mutableListOf<String>()
        override val spokenFinal = if (!speaks) null else inertSpeech { if (stop) it.interrupted = true }
        override fun apps() = listOf(screen.appName)
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            events += when (act) {
                is Act.Type -> "type \"" + act.text + "\""
                else -> "tap"
            }
            if (act is Act.Type) screen = view.copy(items = view.items.map { if (it.ref == act.ref) it.copy(text = act.text) else it })
            return Done.Changed(screen)
        }
    }

    private fun run(phone: Phone, step: Decision, words: String): Done =
        AgentExecutor(phone, permit).inACall().withAYes(phone.screen, step, listOf(words), phone.apps(), between = { phone.events += it.question })

    // ---- Clearing an unsent draft.

    private val draft = ScreenView("dev.airhand.lab", "Lab Chat", listOf(
        button(1, "Back to Chat"), ScreenItem(2, "heading", "Ari Lane", area = listOf(20, 30, 900, 90)),
        ScreenItem(3, "field", "See you at six", "Message", editable = true, area = listOf(20, 750, 800, 860)),
        button(4, "Send")))

    @Test fun clearingAnUnsentDraftIsCarriedOut() {
        val words = "Please erase this draft"
        // As the planner is now told: editing or clearing unsent text is an ordinary step.
        with(Phone(draft)) {
            val done = run(this, Decision(Act.Type(3, ""), "Clearing the unsent message"), words)
            assertTrue("$done", done is Done.Changed)
            assertEquals(listOf("type \"\""), events)
        }
        // Marked final it is not typed: Enter could send there, so the planner is told to write it as an ordinary step.
        with(Phone(draft)) {
            assertEquals(Done.Refused(AgentExecutor.NO_ENTER, untouched = true), run(this, Decision(Act.Type(3, ""), "Clearing the unsent message", Effect.COMMIT), words))
            assertTrue(events.isEmpty())
        }
    }

    // ---- One guard for every kind of final action.

    private data class Case(val name: String, val screen: ScreenView, val step: Decision, val words: String, val question: String)

    private val cases = listOf(
        Case("send", draft, Decision(Act.Tap(4), "Sending", Effect.COMMIT, kind = AgentGate.Kind.SEND, recipient = "Ari Lane", message = "See you at six"),
            "Text Ari Lane see you at six", "Shall I send this to Ari Lane: “See you at six”?"),
        Case("call", ScreenView("example.dialer", "Phone", listOf(button(1, "Call"),
            ScreenItem(2, "heading", "Sam Lee", id = "contact_name"))),
            Decision(Act.Tap(1), "Calling", Effect.COMMIT, kind = AgentGate.Kind.CALL, recipient = "Sam Lee"), "Call Sam Lee", "Shall I call Sam Lee?"),
        Case("post", ScreenView("dev.airhand.lab", "Lab Chat", listOf(ScreenItem(2, "heading", "Ari Lane"),
            ScreenItem(3, "field", "Morning session", "Message", editable = true), button(7, "Post to feed"))),
            Decision(Act.Tap(7), "Posting to the feed", Effect.COMMIT, kind = AgentGate.Kind.POST, recipient = "Morning session"),
            "Post Morning session to the feed", "Posting to the feed: Morning session. Shall I do it?"),
        Case("delete", ScreenView("dev.airhand.lab", "Lab Mail", listOf(button(1, "Back to Mail"),
            ScreenItem(2, "heading", "Tess Park"), ScreenItem(3, "text", "Team lunch"), button(6, "Delete email"))),
            Decision(Act.Tap(6), "Deleting Tess Park's email", Effect.COMMIT, kind = AgentGate.Kind.DELETE), "Delete Tess Park's email",
            "Deleting Tess Park's email. Shall I do it?"),
        Case("order", ScreenView("dev.airhand.lab", "Lab Shop", listOf(ScreenItem(2, "heading", "Blue mug"),
            ScreenItem(3, "text", "12 credits"), button(5, "Place order"))),
            // A purchase is a final action like a send.
            Decision(Act.Tap(5), "Order Blue mug for 12 credits from Lab Shop", Effect.COMMIT, kind = AgentGate.Kind.BUY, recipient = "Blue mug"),
            "Order the blue mug", "Order Blue mug for 12 credits from Lab Shop. Shall I do it?"),
        Case("subscription", ScreenView("dev.airhand.lab", "Lab News", listOf(ScreenItem(2, "text", "Lab News Plus · 4 credits a month"),
            button(3, "Cancel"), button(4, "Subscribe")), dialog = true),
            Decision(Act.Tap(4), "Subscribe to Lab News Plus from Lab News for 4 credits a month", Effect.COMMIT, kind = AgentGate.Kind.BUY,
                recipient = "Lab News Plus"), "Subscribe to Lab News Plus",
            "Subscribe to Lab News Plus from Lab News for 4 credits a month. Shall I do it?"),
        Case("donation", ScreenView("dev.airhand.lab", "Lab Give", listOf(ScreenItem(2, "heading", "Lab Garden fund"),
            ScreenItem(3, "text", "Amount: 5 credits"), button(4, "Donate"))),
            Decision(Act.Tap(4), "Donate to Lab Garden fund: 5 credits; seller not shown", Effect.COMMIT, kind = AgentGate.Kind.BUY,
                recipient = "Lab Garden fund"), "Donate 5 credits to the Lab Garden fund",
            "Donate to Lab Garden fund: 5 credits; seller not shown. Shall I do it?"),
        Case("confirmation", ScreenView("example.settings", "Settings", listOf(ScreenItem(2, "text", "Reset all settings?"),
            button(3, "Cancel"), button(4, "Reset")), dialog = true),
            Decision(Act.Tap(4), "Resetting all settings", Effect.COMMIT), "Reset all my settings", "Resetting all settings. Shall I do it?"))

    @Test fun everyFinalActionIsAskedAboutAndHappensAfterAYes() {
        for (case in cases) with(Phone(case.screen)) {
            val done = run(this, case.step, case.words)
            assertTrue("${case.name} $done $events", done is Done.Changed)
            assertEquals(case.name, listOf(case.question, "tap"), events)
        }
    }

    @Test fun withoutAYesNoKindOfFinalActionHappens() {
        for (case in cases) with(Phone(case.screen)) {
            val executor = AgentExecutor(this, permit).inACall()
            repeat(3) { assertTrue(executor.execute(case.words, screen, apps(), case.step, listOf(case.words)).let { it is Done.Refused && it.untouched }) }
            assertEquals(case.name, case.question, executor.asks?.question)
            assertTrue(case.name, events.isEmpty())
        }
    }

    @Test fun aStopBehindTheYesCancelsEveryKindOfFinalAction() {
        for (case in cases) with(Phone(case.screen, stop = true)) {
            val done = run(this, case.step, case.words)
            assertTrue("${case.name} $done", done is Done.Refused && done.untouched)
            assertEquals(case.name, listOf(case.question), events)
        }
    }

    @Test fun withoutAVoiceNoFinalActionHappens() {
        for (case in cases) with(Phone(case.screen, speaks = false)) {
            val done = run(this, case.step, case.words)
            assertTrue("${case.name} $done", done is Done.Refused && done.untouched)
            assertTrue(case.name, events.isEmpty())
        }
    }

    @Test fun theQuestionUsesThePlannersWordsAndStaysShort() {
        fun words(note: String, recipient: String = "") =
            FinalWarning.words(Decision(Act.Tap(1), note, Effect.COMMIT, recipient = recipient))
        assertEquals("Deleting the note Packing.", words("Deleting the note Packing."))
        assertEquals("Posting: Morning session.", words("Posting", "Morning session"))
        assertEquals("Paying Lab Shop.", words("Paying Lab Shop", "Lab Shop"))
        assertEquals("Taking the final step.", words(""))
        assertTrue(words("x ".repeat(200)).length <= 162)
    }

    // ---- Nothing in the phone code refers to a second reviewing model.

    @Test fun noPhoneSourceRefersToAJudge() {
        val root = listOf(File("src"), File("phone/src")).first { it.isDirectory }
        val judge = Regex("""\bjudg(e|es|ed|ing|ment|ments)\b""", RegexOption.IGNORE_CASE)
        val found = (root.walkTopDown() + File(root, "../../shared").walkTopDown()).filter { it.isFile && it.extension in setOf("kt", "json", "xml") }
            .filter { it.name != "FinalActionGuardTest.kt" }
            .flatMap { file -> file.readLines().withIndex().filter { judge.containsMatchIn(it.value) }.map { "${file.path}:${it.index + 1}" } }
            .toList()
        assertEquals(emptyList<String>(), found)
    }
}
