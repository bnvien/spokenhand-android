package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A name-only thread with another author's avatar or one-word sender label. */
class PersonalMemoryRosterTest {
    private val lan = SavedContact("lookup-lan", "Lan Nguyen", "+12025550132")
    private val messages = "com.google.android.apps.messaging"

    private fun line(text: String, y: Int, x: Int = 70) = RawNode("TextView", text = text, bounds = listOf(x, y, 800, y + 36))
    private fun avatar(desc: String, y: Int, clickable: Boolean = false) = RawNode("ImageView", desc = desc, clickable = clickable, bounds = listOf(10, y, 60, y + 50))

    private fun chat(vararg extra: RawNode): ScreenView {
        val box = listOf(0, 0, 1000, 1000)
        val root = RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("TextView", text = lan.name, heading = true, bounds = listOf(70, 45, 800, 90)), *extra,
            RawNode("ImageButton", desc = "Send SMS", clickable = true, bounds = listOf(820, 840, 980, 880)),
            RawNode("ImageButton", desc = "Video Call", clickable = true, bounds = listOf(820, 100, 900, 140)),
            RawNode("EditText", text = "", hint = "Text message", editable = true, bounds = listOf(70, 900, 800, 950)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(820, 910, 980, 955))))
        return checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", messages, "Messages", root, true, box, id = 21)),
            1000, 1000, { "Messages" }).first).view
    }
    private fun binds(v: ScreenView) = PersonalChat.opened(lan, messages, setOf("$messages#1"), v, v) != null

    @Test fun anotherPersonsAvatarOrOneWordSenderLabelRefusesTheThread() {
        val refused = linkedMapOf(
            "avatar named Mai Tran" to chat(avatar("Mai Tran", 380), line("running late", 390)),
            "tappable avatar named Mai Tran" to chat(avatar("Mai Tran", 380, clickable = true), line("running late", 390)),
            "avatar only" to chat(avatar("Mai Tran", 380)),
            "one-word sender above a bubble" to chat(line("Mai", 380), line("running late", 400)),
            "one-word sender with a gap" to chat(line("Mai", 380), line("running late", 425)),
            "accented sender" to chat(line("Đức", 380), line("đang đến", 418)))
        val bound = refused.filterValues(::binds).keys
        assertEquals(emptySet<String>(), bound)
    }

    @Test fun ordinaryOneToOneChatsStillBind() {
        val ordinary = linkedMapOf(
            "empty" to chat(),
            "bubbles and status" to chat(line("Today", 300), line("See you at six", 340), line("Delivered", 380)),
            "one-word bubbles" to chat(line("Thanks", 300), line("OK", 340), line("Yesterday", 400), line("Sure", 440), line("Hi", 480)),
            "her own avatar and first name" to chat(avatar("Lan Nguyen", 380), line("Lan", 380), line("running late", 400)),
            "her first name alone" to chat(line("Lan", 380), line("running late", 400)),
            "a lone capitalised word with nothing below" to chat(line("Paris", 600)),
            "avatar described as a picture" to chat(avatar("Profile picture", 380), line("running late", 390)),
            "times" to chat(line("10:42 AM", 300), line("Running late", 340)))
        val refused = ordinary.filterValues { !binds(it) }.keys
        assertEquals(emptySet<String>(), refused)
    }
}
