package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Unfolded Google Messages, including the controls that are exposed as rows. */
class PersonalMemoryMessagesTest {
    private val person = SavedContact("test", "Lina Rowan", "+12025550173")
    private val app = UiFrame.MESSAGES
    private val preview = ScreenItem(3, "row", "555-0142 · lunch", tappable = true,
        id = "swipeableContainer", area = listOf(9, 257, 495, 371),
        rowInfo = RowInfo("555-0142 · lunch", "", "swipeableContainer", false))
    private val icon = ScreenItem(4, "row", "Conversation Icon", id = "contact_avatar_view",
        area = listOf(28, 277, 90, 351))
    private val send = ScreenItem(8, "row", "Show record a voice message screen",
        id = "Compose:Draft:Send", tappable = true, area = listOf(923, 863, 990, 942))
    private val page = ScreenView(app, "Messages", listOf(
        ScreenItem(1, "text", "Google Messages", id = "lockup_gm", area = listOf(19, 67, 200, 101)),
        ScreenItem(2, "text", "Conversation list", id = "list", area = listOf(0, 131, 500, 1000)),
        preview, icon,
        ScreenItem(5, "row", person.name, id = "top_app_bar_title_row", area = listOf(519, 51, 689, 120)),
        ScreenItem(6, "field", hint = "Text message", editable = true, id = "compose_message_text",
            area = listOf(566, 863, 800, 942)),
        ScreenItem(7, "row", "Show attach media screen", tappable = true, id = "ComposeRowIcon:Gallery"),
        send
    ), window = "$app#42")

    private fun bind(v: ScreenView = page) = PersonalChat.opened(person, app, emptySet(), v, v)

    @Test fun keyboardAndComposerSwitchToSendSmsKeepTheDirectBinding() {
        assertFalse(AgentGate.savedConversation(page, person))
        val chat = checkNotNull(bind())
        val typed = page.copy(keyboard = true, items = page.items.filterNot { it.ref == 7 }.map {
            when {
                it.editable -> it.copy(text = "I'm on my way", area = listOf(566, 863, 857, 942))
                it == send -> it.copy(text = "Send SMS")
                else -> it
            }
        })
        assertTrue(chat.matches(typed))
        assertFalse(chat.matches(typed.copy(items = typed.items + ScreenItem(9, "text", "Mai Tran"))))
    }

    @Test fun overlappingOrUnprovenInboxCannotHideAConflictingNumber() {
        assertNull(bind(page.copy(items = page.items - preview + preview.copy(area = listOf(519, 257, 950, 371)))))
        assertNull(bind(page.copy(items = page.items.filterNot { it.id == "list" })))
        assertNull(bind(page.copy(items = page.items + ScreenItem(9, "text", "555-0142"))))
    }

    @Test fun sendLabelDoesNotExemptOtherRowsOrFoldedAuthors() {
        assertNull(bind(page.copy(items = page.items + ScreenItem(9, "row", "Send SMS"))))
        assertNull(bind(page.copy(items = page.items - send + send.copy(text = "Send SMS",
            rowInfo = RowInfo("Mai Tran · Hello", "", send.id, false)))))
    }

    @Test fun ambiguousSenderLikeTextStillAsksButAnOrdinaryMessagePasses() {
        fun received(body: String) = page.copy(items = page.items + ScreenItem(9, "row", body,
            rowInfo = RowInfo("$body · Lina Rowan said $body 3:16 PM .", "", "", false)))
        assertNull(bind(received("Synthetic-lab-arrival")))
        assertNotNull(bind(received("meet at the cafe after work")))
    }

    @Test fun onlyTheProvenInboxMayContainOtherNamesAndStackedBranding() {
        val brand = ScreenItem(10, "text", "Messages", id = "product_name", area = listOf(100, 67, 200, 100))
        val name = preview.copy(text = "Mai Tran", rowInfo = RowInfo("Mai Tran · hello", "", preview.id, false))
        val unfolded = page.copy(items = page.items - preview + name + brand)
        assertNotNull(bind(unfolded))
        val avatar = ScreenItem(11, "button", "Mai Tran", area = listOf(510, 300, 700, 341))
        assertNull(bind(unfolded.copy(items = unfolded.items + avatar)))
        val author = avatar.copy(role = "text", text = "Mai")
        val bubble = ScreenItem(12, "text", "hello", area = listOf(510, 345, 780, 389))
        assertNull(bind(unfolded.copy(items = unfolded.items + author + bubble)))
    }
}
