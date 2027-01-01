package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class SettingsToggleTest {
    private val packages = listOf("com.android.settings", "com.samsung.android.settings", "com.sec.android.app.settings")
    private val titles = listOf("Wi-Fi", "WiFi", "Dark mode", "Dark theme", "Location", "Airplane mode",
        "Flight mode", "Auto-rotate", "Auto-rotate screen", "Do not disturb", "Night light", "Eye comfort",
        "Eye comfort shield", "Always on display", "Bluetooth", "Battery percentage", "Show battery percentage",
        "Use 24-hour format", "24-hour format", "Automatic date and time", "Automatic time zone", "Set time automatically",
        "Set time zone automatically")
    private val hotspots = listOf("Hotspot", "Mobile Hotspot", "Wi-Fi hotspot")
    private val tap = Decision(Act.Tap(1), "Toggle", Effect.CHANGE)

    private fun controls(title: String, on: Boolean) = listOf(
        ScreenItem(1, "switch", title, tappable = true, checked = on),
        ScreenItem(1, "row", title + if (on) " · On" else " · Off", tappable = true, checked = on))

    private fun page(item: ScreenItem, pkg: String = packages.first()) = ScreenView(pkg, "Settings", listOf(item))

    @Test fun aStationarySwitchThatChangedStateWhilePointingIsNoLongerTheSameTarget() {
        val on = controls("Mobile Hotspot", true).first().copy(area = listOf(800, 300, 950, 380))
        val changed = page(on.copy(checked = false))
        assertNull(ScreenReader.shifted(on, changed))
        assertFalse(ScreenReader.sameUnder(page(on), changed, 850, 310))
    }
}
