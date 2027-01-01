package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A contact or conversation named like an action ("Probe Delete") is read as a name, the way "Ari Lane" is. Real Delete and
 * Remove controls stay irreversible. Synthetic names. */
class ContactNamedActionTest {
    private val contacts = "com.google.android.contacts"
    private val messages = "com.google.android.apps.messaging"
    private val names = listOf("Probe Delete", "Sam Call", "Ivy Post", "Remy Send", "Ari Share", "Lee Pay", "Kim Remove", "Jo Erase", "Max Block")

    // Through the actual reader, as the Contacts app's main list arrives.
    private fun list(label: String, id: String = "contact_name", app: String = contacts, title: String = "Contacts"): ScreenView {
        val bounds = listOf(0, 0, 1000, 1000)
        val root = RawNode("FrameLayout", bounds = bounds, children = listOf(
            RawNode("LinearLayout", text = "All contacts", clickable = true, bounds = listOf(0, 120, 460, 190)),
            RawNode("LinearLayout", text = label, id = id, clickable = true, bounds = listOf(0, 210, 460, 290)),
            RawNode("LinearLayout", text = "Sam Carter", clickable = true, bounds = listOf(0, 310, 460, 390))))
        val w = RawWindow("app", app, title, root, focused = true, bounds = bounds)
        return checkNotNull(ScreenReader.summarize(listOf(w), 1000, 1000, { title }).first).view
    }
    private fun area(i: Int) = listOf(0, 100 + 100 * i, 1000, 190 + 100 * i)
    private fun chats(label: String, app: String = messages) = ScreenView(app, "Messages", listOf(
        ScreenItem(1, "heading", "Messages", area = area(0)),
        ScreenItem(2, "row", "Sam Carter · Lunch tomorrow?", tappable = true, id = "swipeableContainer", area = area(1)),
        ScreenItem(3, "row", label, tappable = true, id = "swipeableContainer", area = area(2)),
        ScreenItem(4, "button", "Start chat", tappable = true, area = area(5))))

    private fun result(view: ScreenView, label: String, effect: Effect = Effect.NONE): AgentGate.Check =
        AgentGate.classify(view, emptyList(), Decision(Act.Tap(view.items.single { it.text == label }.ref), "Open", effect))
    /** The outcome without the control's own name and the page's other rows: its class and its kind. */
    private fun shape(check: AgentGate.Check) = when (check) {
        is AgentGate.Check.Review -> "Review " + check.action.kind + " navigation=" + (check.navigation != null)
        else -> check::class.simpleName + " " + check.toString().substringAfter("reason=").substringBefore(")")
    }
    private fun kind(check: AgentGate.Check) = (check as? AgentGate.Check.Review)?.action?.kind

    @Test fun contactRowsNamedLikeAnActionOpenLikeAnyContact() {
        for (app in listOf(contacts, "com.samsung.android.app.contacts")) for (effect in listOf(Effect.NONE, Effect.COMMIT)) {
            val plain = list("Ari Lane", app = app)
            val expected = shape(result(plain, "Ari Lane", effect))
            for (name in names) {
                val view = list(name, app = app)
                assertEquals("$app $name $effect", expected, shape(result(view, name, effect)))
                // A neighbour's name does not make the page risky for another contact.
                assertEquals("$app beside $name", shape(result(list("Sam Carter", app = app), "All contacts", effect)),
                    shape(result(view, "All contacts", effect)))
            }
        }
    }

    @Test fun chatRowsNamedLikeAnActionOpenLikeAnyChat() {
        for (app in listOf(messages, "com.samsung.android.messaging")) for (effect in listOf(Effect.NONE, Effect.COMMIT)) {
            val expected = shape(result(chats("Ari Lane · See you at noon", app), "Ari Lane · See you at noon", effect))
            for (name in names) {
                val label = "$name · See you at noon"
                assertEquals("$app $name $effect", expected, shape(result(chats(label, app), label, effect)))
            }
        }
    }


    // A dialer row still calls: a name never hides a number, and dialer apps are not name lists.
    @Test fun dialerAndNumberRowsUnchanged() {
        val number = "Probe Delete · Mobile · 555 0142 3310"
        assertNotEquals(AgentGate.Kind.CONFIRM, kind(result(list(number), number, Effect.COMMIT)))
        val dialer = chats("Sam Call").copy(app = "com.google.android.dialer", appName = "Phone")
        assertNotEquals("Review CONFIRM navigation=false", shape(result(dialer, "Sam Call", Effect.COMMIT)))
    }

    // Real names in other forms are names too: accents, Vietnamese, particles, hyphens, apostrophes and caseless scripts.
    private val realNames = listOf("Nguyễn Văn An", "Đặng Thị Hà", "Ana de Lima", "Ludwig van Beethoven", "Le Thi Bao",
        "Mary-Jane O'Neil", "José María Pérez", "Zoë Brontë", "Renée D’Souza", "Ali bin Hassan",
        "王小明", "山田\u3000太郎", "ジョン・スミス", "김민준", "สมชาย ใจดี", "محمد علي")
    // The same names carrying an action word: English after the first word stays a name, as "Probe Delete" does.
    private val namesWithEnglishAction = listOf("Nguyễn Văn Delete", "Ana de Call", "Mary-Jane Send", "Đặng Pay")

    @Test fun realNameFormsOpenLikeAnyContactOrChat() {
        for (effect in listOf(Effect.NONE, Effect.COMMIT)) {
            val contact = shape(result(list("Ari Lane"), "Ari Lane", effect))
            val chat = shape(result(chats("Ari Lane · See you at noon"), "Ari Lane · See you at noon", effect))
            for (name in realNames + namesWithEnglishAction) {
                assertEquals("contact $name $effect", contact, shape(result(list(name), name, effect)))
                val label = "$name · See you at noon"
                assertEquals("chat $name $effect", chat, shape(result(chats(label), label, effect)))
            }
        }
    }
}
