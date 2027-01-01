package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class StrictRowsTest {
    private val owner = "Open this page"
    private val tap = Decision(Act.Tap(1), "Opening")
    private fun row(label: String, id: String = "", hint: String = "") =
        ScreenItem(1, "row", label, hint, tappable = true, id = id, area = listOf(30, 220, 900, 330))
    private fun screen(item: ScreenItem) = ScreenView("app", "Example", listOf(item,
        ScreenItem(2, "heading", "Sam", area = listOf(30, 30, 850, 110)),
        ScreenItem(3, "field", "Hi", "Message", editable = true, area = listOf(40, 710, 800, 800))))

    private fun popup(item: ScreenItem) = item.copy(rowInfo = RowInfo(item.text, item.hint, item.id, true))

    private fun locations(item: ScreenItem) = listOf(screen(item),
        screen(item).copy(dialog = true), screen(popup(item)))

    private fun settings(title: String, item: ScreenItem) = ScreenView("com.android.settings", "Settings",
        listOf(item, ScreenItem(2, "heading", title, area = listOf(30, 30, 850, 110))))

    @Test fun oneUiDestinationsNeedNoNoticeOrEarlyTap() {
        for (page in listOf(
            settings("Settings", row("General management · Language and keyboard · Date and time · Reset")),
            settings("Settings", row("General management · Reset")),
            settings("Settings", row("Safety & emergency · Medical info, Emergency contacts")),
            settings("General management", row("Reset")),
            settings("Safety & emergency", row("Emergency SOS")),
            settings("Safety and emergency", row("Emergency SOS", "title")))) {
            assertEquals(page.items.first().text, AgentGate.Check.Allow, AgentGate.classify(page, emptyList(), tap))
            assertFalse(AgentGate.early(page, emptyList(), tap))
        }
    }

    @Test fun aPreviewOrSubtitleCanMentionAnActionWithoutBecomingOne() {
        for (label in listOf("Mom · Can you call me later?", "Sam Reed · Please send the file",
            "Sam Reed · OK", "Jo · Save the date", "Pat · I will pay you tomorrow",
            "General management · Language and keyboard, Date and time, Reset",
            "Safety and emergency", "Post office · 0.3 mi", "Order #7241 · Delivered Monday")) {
            val plain = row(label)
            val merged = plain.copy(rowInfo = RowInfo(label, "", "", false))
            for (item in listOf(plain, merged)) for (where in locations(item)) {
                assertEquals(label, AgentGate.Check.Allow, AgentGate.classify(where, emptyList(), tap))
            }
        }
    }
}
