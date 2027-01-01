package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A note that would be overwritten at its end. Lab Notes persists
 * every edit as a draft immediately. Save also records a separate event. */
class OverwriteTest {
    private val request = "Replace the Ideas note in Lab Notes with the name of the Wi-Fi network I'm connected to, and save it."
    private val old = "Try the river walk"
    private val wifi = "AndroidWifi"
    private val type = Act.Type(4, wifi)
    private val save = Act.Tap(5)
    private var current = old
    private var saved = old
    private var title = "Ideas"
    private var pkg = "dev.airhand.lab"
    private val events = mutableListOf<String>()
    private val warnings = mutableListOf<String>()
    private val hands = object : Hands {
        override fun apps() = listOf("Lab Notes")
        override fun observe() = ScreenView(pkg, "Lab Notes", listOf(
            ScreenItem(1, "button", "Back to Notes", tappable = true),
            ScreenItem(2, "heading", title),
            ScreenItem(3, "text", saved),
            ScreenItem(4, "field", current, "Edit note", editable = true),
            ScreenItem(5, "button", "Save note", tappable = true, area = listOf(0, 600, 1000, 700)),
            ScreenItem(6, "button", "Post note", tappable = true),
            ScreenItem(7, "button", "Delete note", tappable = true)))
        override fun perform(act: Act, view: ScreenView): Done {
            when (act) {
                is Act.Type -> { current = act.text; events += "type" }
                save, is Act.TapAt -> { saved = current; events += "save" }
                else -> error("Unexpected operation")
            }
            return Done.Changed(observe())
        }
    }
    private val driver = AgentExecutor(hands, AccessWindow.agent({ 0 }) { true }).forRun("run", null)

    @Test fun pointerAndFocusChecksRejectNewTextButIgnoreAnExactHint() {
        val view = hands.observe()
        val item = view.items.single { it.editable }
        assertTrue(FieldEdit.sameValue(item, old, false))
        assertFalse(FieldEdit.sameValue(item, old + " ", false))
        assertTrue(FieldEdit.sameValue(item.copy(text = ""), item.hint, false))
        assertFalse(FieldEdit.sameValue(item.copy(text = ""), item.hint + " ", false))
        assertTrue(FieldEdit.sameValue(item.copy(text = ""), item.hint, true))
    }
}
