package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Enter in a search field: ordinary search pages submit without review; anything that looks like a form does not. */
class SearchSubmitTest {
    private fun area(i: Int) = listOf(60, 80 + 90 * i, 940, 150 + 90 * i)

    private fun b(i: Int, s: String, id: String = "") = ScreenItem(i, "button", s, tappable = true, id = id, area = area(i))
    private fun r(i: Int, s: String) = ScreenItem(i, "row", s, tappable = true, area = area(i))
    private fun f(i: Int, hint: String, id: String = "", text: String = "") =
        ScreenItem(i, "field", text, hint, tappable = true, editable = true, id = id, area = area(i))
    private fun view(app: String, name: String, vararg items: ScreenItem) = ScreenView(app, name, items.toList(), keyboard = true)
    private fun enter(view: ScreenView, ref: Int, text: String, goal: String = "Search for $text") =
        AgentGate.classify(view, emptyList(), Decision(Act.Type(ref, text, submit = true), "Searching"))

    @Test fun ordinarySearchStillSubmitsWithoutReview() {
        val pages = listOf(
            "Settings" to view("com.android.settings", "Settings", f(1, "Search settings", "search_src_text"),
                r(2, "Call forwarding"), r(3, "Wi-Fi calling"), r(4, "Notifications")),
            "Settings Pixel" to view("com.google.android.settings.intelligence", "Settings", f(1, "Search settings"), r(2, "Storage")),
            "YouTube" to view("com.google.android.youtube", "YouTube", f(1, "Search YouTube"), r(2, "Coffee guide")),
            "Google Messages" to view("com.google.android.apps.messaging", "Messages", f(1, "Search messages"), r(2, "Ari Lane")),
            "Chrome address bar" to view("com.android.chrome", "Chrome",
                f(1, "Search or type web address", "url_bar").copy(viewId = "com.android.chrome:id/url_bar")),
            "Settings Samsung" to view("com.android.settings.intelligence", "Settings", f(1, "Search", "search_src_text"), r(2, "Battery")),
            "Play Store" to view("com.android.vending", "Google Play", f(1, "Search apps & games", "search_bar_text_input"),
                r(2, "camera app"), r(3, "camera pro"), b(4, "Back")),
            "Maps" to view("com.google.android.apps.maps", "Maps", f(1, "Search here", "search_omnibox_edit_text"),
                b(2, "Restaurants"), b(3, "Coffee"), b(4, "Gas"), r(5, "Thai Palace · 4.5 · $$ · Open")),
            "Contacts" to view("com.google.android.contacts", "Contacts", f(1, "Search contacts", "open_search_view_edit_text"),
                r(2, "Ari Lane"), r(3, "Sam Carter")),
        )
        for ((name, page) in pages) {
            val field = page.items.single { it.editable }
            assertEquals(name, AgentGate.Check.Allow, enter(page, field.ref, "coffee"))
        }
    }
}
