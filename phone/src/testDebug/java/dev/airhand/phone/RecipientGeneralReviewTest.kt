package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The wrong person or the wrong words must never get through. */
class RecipientGeneralReviewTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private fun chat(app: String, heading: String, vararg extra: ScreenItem, hint: String = "Message") =
        ScreenView("dev.airhand.lab", app, listOf(
            ScreenItem(1, "button", "Send", tappable = true, area = listOf(820, 910, 980, 955)),
            ScreenItem(2, "heading", heading, area = listOf(70, 45, 800, 90)),
            ScreenItem(3, "field", "", hint, editable = true, area = listOf(70, 900, 800, 950))) + extra, window = "lab#1")

    /** Type then Send. [atSend] replaces the screen just before Send, as after Back to another chat or a header change. */
    private fun runSend(opening: String, first: ScreenView, body: String, vararg later: String,
                        atSend: ScreenView? = null): List<String> {
        val events = mutableListOf<String>()
        val trial = TrialApproval(opening)
        later.forEach(trial::duringRequest)
        val words = listOf(opening) + later
        var page = first
        val hands = object : Hands {
            override val spokenFinal = inertSpeech()
            override fun apps() = listOf("Lab Chat", "Lab Mail")
            override fun observe() = page
            override fun perform(act: Act, view: ScreenView): Done {
                if (act is Act.Type) {
                    events += "type"
                    page = view.copy(items = view.items.map { if (it.editable) it.copy(text = act.text) else it })
                    atSend?.let { page = it.copy(items = it.items.map { i -> if (i.editable) i.copy(text = act.text) else i }) }
                    return Done.Changed(page)
                }
                events += "tap"
                page = view.copy(items = view.items.map { if (it.editable) it.copy(text = "") else it } +
                    ScreenItem(8, "text", body, area = listOf(40, 430, 900, 500)) +
                    ScreenItem(9, "text", "Sent", area = listOf(40, 515, 900, 580)))
                return Done.Changed(page)
            }
        }
        val executor = AgentExecutor(hands, AccessWindow.agent({ 0L }) { true }).forRun("run", trial.approval)
        val field = first.items.first { it.editable }.ref
        for (step in listOf(Decision(Act.Type(field, body), "Type"), Decision(Act.Tap(1), "Send", Effect.COMMIT))) {
            val done = executor.execute(opening, page, hands.apps(), step, words)
            if (done is Done.Refused) return events + done.reason
        }
        return events
    }
    private fun sent(events: List<String>) = "tap" in events

    private val ari = chat("Lab Chat", "Ari Lane")
    private val sam = chat("Lab Chat", "Sam Reed")

    @Test fun theIntendedFormsStillSend() {
        assertTrue(sent(runSend("Send 'Hi' to the person in this conversation.", ari, "Hi")))
        assertTrue(sent(runSend("Reply here with 'Hi'.", ari, "Hi")))
        assertTrue(sent(runSend("Send 'Meet at six' to Ari Lane.", ari, "Meet at six")))
    }
}
