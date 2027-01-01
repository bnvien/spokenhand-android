package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class SettingsPageTest {
    private fun fields(page: String) = mapOf("note" to "Open storage", "effect" to "NONE",
        "act" to mapOf("op" to "OpenSettings", "page" to page))

    @Test fun theModelChoosesOnlyAListedPage() {
        assertEquals(Act.OpenSettings(SettingsPage.BATTERY), AgentWire.parse(fields("battery")).act)
        for (page in listOf("bluetooth", "Storage", "", "android.settings.WIFI_SETTINGS"))
            assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(fields(page)) }
        // The schema offers exactly these pages, so the model never writes an Android action itself.
        val text = EngineJson.write(LineWire.schema)
        assertTrue(text.contains(SettingsPage.entries.joinToString(",") { "\"${it.wire}\"" }))
    }

    @Test fun noPageThatChangesSomethingByOpening() {
        val actions = SettingsPage.entries.map { it.action }
        assertTrue(actions.all { it.startsWith("android.settings.") || it in setOf("android.intent.action.POWER_USAGE_SUMMARY",
            // Show only. Setting an alarm or a timer needs other actions, which are never offered.
            "android.intent.action.SHOW_ALARMS", "android.intent.action.SHOW_TIMERS") })
        // Bluetooth's page makes the phone visible nearby while open; request pages ask to grant something.
        assertFalse(actions.any { "BLUETOOTH" in it || "REQUEST" in it || "MANAGE_UNKNOWN" in it || "PERMISSION" in it })
        assertEquals(SettingsPage.entries.size, SettingsPage.entries.map { it.wire }.toSet().size)
    }

    @Test fun openingAPageIsNavigationThatMayStartWhileTheAnswerStreams() {
        val view = ScreenView("com.android.launcher", "Home", listOf(ScreenItem(1, "button", "Settings", tappable = true)))
        val step = Decision(Act.OpenSettings(SettingsPage.STORAGE), "Open storage")
        assertTrue(AgentGate.early(view, listOf("Settings"), step))
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(view, listOf("Settings"), step))
        assertFalse(AgentGate.early(view, listOf("Settings"), step.copy(effect = Effect.CHANGE)))
        val firsts = mutableListOf<Decision>()
        val stream = StepStream(object : BrainProgress {
            override fun note(note: String) {}
            override fun first(step: Decision) { firsts += step }
        }, view, listOf("Settings"))
        stream.feed("""{"steps":[{"note":"Open storage","effect":"NONE","act":{"op":"OpenSettings","page":"storage"}}""")
        assertEquals(listOf(step), firsts)
    }

    @Test fun clockPagesOpenTheSameWayAndFallBackToClock() {
        assertEquals(Act.OpenSettings(SettingsPage.ALARMS), AgentWire.parse(fields("alarms")).act)
        assertEquals(Act.OpenSettings(SettingsPage.TIMERS), AgentWire.parse(fields("timers")).act)
        assertEquals(listOf(SettingsPage.ALARMS, SettingsPage.TIMERS), SettingsPage.entries.filter { it.app == "Clock" })
        // With no system app to answer, the model is told to open the app the page belongs to.
        assertEquals("This phone has no such Clock page. Open Clock and find it instead.", SettingsPage.TIMERS.missing)
        assertEquals(SettingsPage.MISSING, SettingsPage.STORAGE.missing)
        val view = ScreenView("com.android.launcher", "Home", listOf(ScreenItem(1, "button", "Clock", tappable = true)))
        val step = Decision(Act.OpenSettings(SettingsPage.ALARMS), "Open alarms")
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(view, listOf("Clock"), step))
    }
}
