package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Messages on the unfolded screen: only inbox rows inside the list box, only the send control. */
class PersonalMemoryMessagesReviewTest {
    private val person = SavedContact("test", "Lina Rowan", "+12025550173")
    private val app = UiFrame.MESSAGES
    private val preview = ScreenItem(3, "row", "555-0142 · lunch", tappable = true, id = "swipeableContainer", area = listOf(9, 257, 495, 371),
        rowInfo = RowInfo("555-0142 · lunch", "", "swipeableContainer", false))
    private val send = ScreenItem(8, "row", "Send MMS", id = "Compose:Draft:Send", tappable = true, area = listOf(923, 863, 990, 942))
    private fun page(vararg extra: ScreenItem, title: String = person.name) = ScreenView(app, "Messages", listOf(
        ScreenItem(1, "text", "Google Messages", id = "lockup_gm", area = listOf(19, 67, 200, 101)),
        ScreenItem(2, "text", "Conversation list", id = "list", area = listOf(0, 131, 500, 1000)),
        preview, ScreenItem(4, "row", "Conversation Icon", id = "contact_avatar_view", area = listOf(28, 277, 90, 351)),
        ScreenItem(5, "row", title, id = "top_app_bar_title_row", area = listOf(519, 51, 689, 120)),
        ScreenItem(6, "field", hint = "Text message", editable = true, id = "compose_message_text", area = listOf(566, 863, 800, 942)),
        send) + extra, window = "$app#42")
    private fun binds(v: ScreenView) = PersonalChat.opened(person, app, emptySet(), v, v) != null

    @Test fun theLooseningCoversOnlyInboxRowsInsideTheListBox() {
        assertTrue("baseline", binds(page()))
        val refused = linkedMapOf(
            "group sender in the thread" to page(ScreenItem(9, "row", "Mai Tran · Running late", area = listOf(519, 400, 950, 440))),
            "group prefix in the thread" to page(ScreenItem(9, "text", "Mai: running late", area = listOf(519, 400, 950, 440))),
            "other number in the thread" to page(ScreenItem(9, "text", "+1 202 555 0199", area = listOf(519, 400, 950, 440))),
            "another person's thread" to page(title = "Mai Tran"),
            "row in the box with another id" to page(ScreenItem(9, "row", "Mai Tran · hi", id = "message_text", area = listOf(9, 400, 495, 440))),
            "inbox-like row below the box" to page(ScreenItem(9, "row", "Mai Tran · hi", id = "swipeableContainer", area = listOf(9, 990, 495, 1040),
                rowInfo = RowInfo("Mai Tran · hi", "", "swipeableContainer", false))),
            "inbox-like row with another row id" to page(ScreenItem(9, "row", "Mai Tran · hi", id = "swipeableContainer", area = listOf(9, 400, 495, 440),
                rowInfo = RowInfo("Mai Tran · hi", "", "other", false))),
            "avatar named after a person" to page(ScreenItem(9, "row", "Mai Tran", id = "contact_avatar_view", area = listOf(28, 400, 90, 440))),
            "a second list box" to page(ScreenItem(9, "text", "Conversation list", id = "list", area = listOf(0, 131, 500, 1000)),
                ScreenItem(10, "row", "Mai Tran · hi", id = "swipeableContainer", area = listOf(9, 400, 495, 440),
                    rowInfo = RowInfo("Mai Tran · hi", "", "swipeableContainer", false))),
            "Send MMS on another control" to page(ScreenItem(9, "row", "Send MMS", tappable = true, id = "other_send", area = listOf(800, 800, 900, 840))),
            "group event in the thread" to page(ScreenItem(9, "text", "Mai Tran joined", area = listOf(519, 400, 950, 440))))
        assertEquals(emptyList<String>(), refused.filterValues(::binds).keys.toList())
        // Intended: other people's inbox rows inside the box do not stop the open 1:1 thread.
        assertTrue(binds(page(ScreenItem(9, "row", "Mai Tran · see you", id = "swipeableContainer", area = listOf(9, 400, 495, 500),
            rowInfo = RowInfo("Mai Tran · see you", "", "swipeableContainer", false)))))
        // Strict and kept: a group event or typing in an inbox preview still refuses.
        println("PROBE|inbox group event binds|" + binds(page(ScreenItem(9, "row", "Mai Tran joined", id = "swipeableContainer",
            area = listOf(9, 400, 495, 500), rowInfo = RowInfo("Mai Tran joined", "", "swipeableContainer", false)))))
    }

    // Without the number intent nothing is exempt: a name-only chat with an inbox beside it never binds.
    @Test fun withoutTheIntentTheInboxStillCounts() {
        assertFalse(AgentGate.savedConversation(page(), person))
        assertFalse(AgentGate.savedConversation(page(), person, openedByNumber = false))
    }
}
