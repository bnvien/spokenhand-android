package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class SearchLauncherTest {
    private val maps = "com.google.android.apps.maps"
    private val box = ScreenItem(2, "row", "Search here", tappable = true, id = "search_omnibox_text_box")
    private fun page(app: String, item: ScreenItem) = ScreenView(app, "App", listOf(item))

    private fun opens(view: ScreenView, ref: Int = 2) {
        val tap = Act.Tap(ref)
        for (effect in listOf(Effect.NONE, Effect.CHANGE))
            assertEquals(view.app, AgentGate.Check.Allow, AgentGate.classify(view, emptyList(), Decision(tap, "Search", effect)))
    }

    @Test fun emptyAndPrefilledSearchLaunchersOpenDirectly() {
        fun recorded(name: String) = ScreenJson.readView(checkNotNull(
            javaClass.getResourceAsStream("/screens/$name.view.json")).bufferedReader().use { it.readText() })
        opens(page(maps, box))
        opens(recorded("maps-home"), 3) // Same box, still showing an earlier place.
        opens(recorded("settings-main"), 1)
        for (label in listOf("Search in mail", "Search in emails"))
            opens(page("com.google.android.gm", box.copy(text = label, id = "open_search")))
        opens(page("com.android.vending", box.copy(text = "Search apps & games", id = "search_box_idle_text")))
    }
}
