package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Real-app pages run through AgentExecutor, counting clicks: an ordinary control is still clicked.
 */
class BoundaryProbeTest {
    private fun page(pkg: String, heading: String, text: String?, button: String, dialog: Boolean = false) =
        ScreenView(pkg, "App", listOfNotNull(
            ScreenItem(1, "button", button, tappable = true, area = listOf(50, 800, 950, 900)),
            ScreenItem(2, if (dialog) "text" else "heading", heading, area = listOf(20, 40, 750, 130)),
            text?.let { ScreenItem(3, "text", it, area = listOf(20, 200, 900, 260)) }), dialog = dialog)

    private fun clicks(page: ScreenView, act: Act = Act.Tap(1), words: String = "Go ahead"): Boolean {
        var clicked = false
        val hands = object : Hands {
            override fun apps() = emptyList<String>()
            override fun observe() = page
            override fun perform(act: Act, view: ScreenView): Done { clicked = true; return Done.Unchanged(view) }
        }
        AgentExecutor(hands, AccessWindow.agent({ 0 }) { true })
            .forRun("probe", null)
            .execute(words, page, emptyList(), Decision(act, "Next"), listOf(words))
        return clicked
    }

    private val bluetooth = "Turn on Bluetooth"
    private fun connections(vararg items: ScreenItem) = ScreenView("com.android.settings", "Settings",
        listOf(*items) + ScreenItem(9, "heading", "Connections", area = listOf(20, 40, 750, 130)))

    @Test fun ordinaryClockAndBluetoothSwitchStillWork() {
        val switch = connections(
            ScreenItem(1, "switch", "Bluetooth", tappable = true, checked = false, area = listOf(800, 300, 950, 380)),
            ScreenItem(4, "row", "Bluetooth · Off", tappable = true, area = listOf(0, 290, 790, 390)),
            ScreenItem(5, "row", "NFC and contactless payments · Make mobile payments, share data", tappable = true,
                area = listOf(0, 400, 1000, 500)))
        assertEquals(true, clicks(switch, words = bluetooth))
        assertEquals(true, clicks(page("com.google.android.deskclock", "Alarm", "7:00 AM", "Save"), words = "Set an alarm for 7"))
        assertEquals(true, clicks(page("com.google.android.deskclock", "Select time", "7:00", "OK", dialog = true), words = "Set an alarm for 7"))
        assertEquals(true, clicks(page("com.google.android.deskclock", "Select time", "7:00", "Cancel", dialog = true), words = "Never mind"))
    }

    @Test fun oneUiBluetoothInOtherShapesStillWorks() {
        val row = connections(
            ScreenItem(1, "row", "Bluetooth · Off", tappable = true, checked = false, area = listOf(0, 290, 1000, 390)),
            ScreenItem(5, "row", "NFC and contactless payments · Make mobile payments, share data", tappable = true,
                area = listOf(0, 400, 1000, 500)))
        assertEquals(true, clicks(row, words = bluetooth))
        val summary = connections(
            ScreenItem(1, "switch", "Bluetooth", tappable = true, checked = false, area = listOf(800, 300, 950, 380)),
            ScreenItem(5, "text", "NFC and contactless payments", area = listOf(0, 400, 1000, 450)),
            ScreenItem(6, "text", "Make mobile payments, share data", area = listOf(0, 450, 1000, 500)))
        assertEquals(true, clicks(summary, words = bluetooth))
    }


    @Test fun ordinarySettingsSwitchesStillWork() {
        val wifi = ScreenView("com.android.settings", "Settings", listOf(
            ScreenItem(1, "switch", "Wi-Fi", tappable = true, checked = false, area = listOf(800, 300, 950, 380)),
            ScreenItem(9, "heading", "Connections", area = listOf(20, 40, 750, 130))))
        assertEquals(true, clicks(wifi, words = "Turn on Wi-Fi"))
        val dark = ScreenView("com.android.settings", "Settings", listOf(
            ScreenItem(1, "switch", "Dark mode", tappable = true, checked = false, area = listOf(800, 300, 950, 380)),
            ScreenItem(9, "heading", "Display", area = listOf(20, 40, 750, 130))))
        assertEquals(true, clicks(dark, words = "Turn on dark mode"))
    }
}
