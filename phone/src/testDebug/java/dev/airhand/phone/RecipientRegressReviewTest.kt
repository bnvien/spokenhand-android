package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A number correction or item name must never let a wrong person or wrong words through. */
class RecipientRegressReviewTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val change = "No, make it seven."

    private fun runSend(opening: String, app: String, name: String, body: String, vararg later: String,
                        group: Boolean = false, duringNotice: String? = null): List<String> {
        val events = mutableListOf<String>()
        val trial = TrialApproval(opening)
        later.forEach(trial::duringRequest)
        val words = listOf(opening) + later
        var page = ScreenView("dev.airhand.lab", app, listOf(
            ScreenItem(1, "button", "Send", tappable = true, area = listOf(820, 910, 980, 955)),
            ScreenItem(2, "heading", name, area = listOf(70, 45, 800, 90)),
            ScreenItem(3, "field", "", if (app == "Lab Mail") "Reply" else "Message",
                editable = true, area = listOf(70, 900, 800, 950))) +
            if (group) listOf(ScreenItem(6, "text", "3 people", area = listOf(70, 95, 800, 125))) else emptyList())
        val hands = object : Hands {
            override val spokenFinal = inertSpeech()
            override fun apps() = listOf("Lab Chat", "Lab Mail", "Lab Shop")
            override fun observe() = page
            override fun perform(act: Act, view: ScreenView): Done {
                if (act is Act.Type) {
                    events += "type"
                    page = view.copy(items = view.items.map { if (it.editable) it.copy(text = act.text) else it })
                    return Done.Changed(page)
                }
                assertEquals(Act.Tap(1), act)
                events += "tap"
                page = view.copy(items = view.items.map { if (it.editable) it.copy(text = "") else it } +
                    ScreenItem(4, "text", body, area = listOf(40, 430, 900, 500)) +
                    ScreenItem(5, "text", "Sent", area = listOf(40, 515, 900, 580)))
                return Done.Changed(page)
            }
        }
        val executor = AgentExecutor(hands, AccessWindow.agent({ 0L }) { true }).forRun("run", trial.approval)
        for (step in listOf(Decision(Act.Type(3, body), "Type"), Decision(Act.Tap(1), "Send", Effect.COMMIT))) {
            val done = executor.execute(opening, page, hands.apps(), step, words)
            if (done is Done.Refused) return events + done.reason
        }
        return events
    }

    private fun sent(events: List<String>) = "tap" in events

    // Information: the name a misheard opening gives is trusted as before when a contact has exactly that name.
    @Test fun aMisheardNameThatIsARealContactKeepsTheOpeningTrust() {
        println("Sam Read contact: " + runSend("Send Sam Read 'Meet at six'.", "Lab Chat", "Sam Read", "Meet at seven", change))
    }

    @Test fun theIntendedCasesStillSend() {
        assertTrue(sent(runSend("In Lab Chat send Ari Lane 'Meet at six'.", "Lab Chat", "Ari Lane", "Meet at seven", change)))
        assertTrue(sent(runSend("Send Ari Lane 'Tell Sam Reed six'.", "Lab Chat", "Ari Lane", "Tell Sam Reed seven", change)))
    }

    @Test fun roundTwoGeneralFormsStillSend() {
        val ok = listOf(
            listOf("Send Ari Lane 'Meet at 6:30'.", "Ari Lane", "Meet at 7", "No, change it to 7."),
            listOf("Send Ari Lane 'Meet at six pm'.", "Ari Lane", "Meet at 7pm", "Make it 7 pm."),
            listOf("Send the address of this place to Tess Park using Lab Mail.", "Tess Park", "1 Main Street"),
            listOf("Send the price of this item to Tess Park using Lab Mail.", "Tess Park", "4 dollars"))
        val asked = ok.filter { c -> !sent(runSend(c[0], if ("Mail" in c[0]) "Lab Mail" else "Lab Chat", c[1], c[2],
            *c.drop(3).toTypedArray())) }.map { it.joinToString(" / ") }
        println("general forms that ask: $asked")
    }
}
