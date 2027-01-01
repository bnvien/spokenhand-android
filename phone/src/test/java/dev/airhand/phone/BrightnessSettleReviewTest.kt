package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The brightness shortcut must not settle on a moving or different screen. */
class BrightnessSettleReviewTest {
    private val display = listOf(0, 0, 2208, 1840)
    private val box = listOf(0, 74, 2208, 327)
    private val thumb = listOf(42, 131, 2166, 269)
    private fun look(nodes: List<RawNode>, bounds: List<Int> = box, root: List<Int> = bounds,
                     app: String = "com.android.systemui", id: Int = 17, focus: Boolean = true,
                     kind: String = "app"): PhoneHands.Look? {
        val window = RawWindow(kind, app, "", RawNode("FrameLayout", bounds = root, children = nodes),
            focused = focus, bounds = bounds, id = id)
        val windows = listOf(window)
        val summary = ScreenReader.summarize(windows, 2208, 1840, { "System UI" }).first ?: return null
        return PhoneHands.Look(summary, emptyMap(), windows)
    }
    private fun slider(label: String = "Display brightness", bounds: List<Int> = thumb, clickable: Boolean = false,
                       text: String = "") = RawNode("android.widget.SeekBar", desc = label, text = text, bounds = bounds,
        clickable = clickable)
    private fun ready(a: PhoneHands.Look?, b: PhoneHands.Look?, quiet: Long = 700) = a != null && b != null &&
        ScreenReader.signature(a.summary.view) == ScreenReader.signature(b.summary.view) &&
            PhoneHands.brightnessReady(a, b, display, quiet)

    @Test fun theRealPopupStillTakesTheShortcut() {
        assertTrue(ready(look(listOf(slider())), look(listOf(slider()))))
    }

    @Test fun otherSystemUiPanelsNeverTakeIt() {
        val panels = mapOf(
            "volume slider" to listOf(slider("Media volume")),
            "ring volume" to listOf(slider("Ring volume")),
            "volume panel with brightness" to listOf(slider(), slider("Media volume", listOf(42, 280, 2166, 320))),
            "brightness plus a button" to listOf(slider(), RawNode("android.widget.Button", text = "Done", clickable = true,
                bounds = listOf(1800, 280, 2100, 320))),
            "brightness plus a tile" to listOf(slider(), RawNode("android.widget.LinearLayout", desc = "Internet",
                clickable = true, bounds = listOf(42, 280, 600, 320))),
            "tappable slider" to listOf(slider(clickable = true)),
            "localized label" to listOf(slider("Helligkeit")),
            "label with extra words" to listOf(slider("Display brightness, 83 percent")),
        )
        val passed = panels.filter { (_, nodes) -> ready(look(nodes), look(nodes)) }.keys
        assertEquals(emptySet<String>(), passed)
    }

    @Test fun theShadeQuickSettingsAndLookalikesNeverTakeIt() {
        val full = listOf(0, 0, 2208, 1840)
        val cases = mapOf(
            "expanded shade with only the slider" to look(listOf(slider()), bounds = full),
            "quick settings window" to look(listOf(slider(), RawNode("android.widget.LinearLayout", desc = "Wi-Fi",
                clickable = true, bounds = listOf(42, 400, 600, 600))), bounds = full),
            "lookalike package" to look(listOf(slider()), app = "com.android.systemui.brightness"),
            "third-party overlay" to look(listOf(slider()), app = "com.example.dimmer"),
            "not focused" to look(listOf(slider()), focus = false),
            "system-kind window" to look(listOf(slider()), kind = "system"),
        )
        val passed = cases.filter { (_, l) -> ready(l, l) }.keys
        assertEquals(emptySet<String>(), passed)
    }

    @Test fun aPanelStillExpandingOrASliderStillMovingWaits() {
        val final = look(listOf(slider()))
        val frames = mapOf(
            "window taller then final" to look(listOf(slider()), bounds = listOf(0, 74, 2208, 200)),
            "root smaller than window" to look(listOf(slider()), root = listOf(0, 74, 2208, 250)),
            "slider still sliding in" to look(listOf(slider(bounds = listOf(42, 100, 2166, 238)))),
            "slider growing" to look(listOf(slider(bounds = listOf(500, 131, 1700, 269)))),
            "new window id" to look(listOf(slider()), id = 18),
        )
        val passed = frames.filter { (_, f) -> ready(f, final) || ready(final, f) }.keys
        assertEquals(emptySet<String>(), passed)
        assertFalse(ready(final, look(listOf(slider())), 599))
    }

    // The slider value is not read at all, so a value change cannot be seen, and no step can cite one from this view.
    @Test fun aChangingValueIsNotPartOfTheView() {
        val a = look(listOf(slider(text = "83")))!!
        val b = look(listOf(slider(text = "40")))!!
        println("brightness value in view: " + a.summary.view.items.map { it.text + "|" + it.hint } + " vs " +
            b.summary.view.items.map { it.text + "|" + it.hint } + " shortcut=" + ready(a, b))
        assertFalse(a.summary.view.items.any { "83" in it.text || "83" in it.hint } && ready(a, b))
    }
}
