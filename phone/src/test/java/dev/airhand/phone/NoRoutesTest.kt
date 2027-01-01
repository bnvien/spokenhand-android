package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Remembered shortcuts are gone: the same request plans every step again, and old stored routes are wiped. */
class NoRoutesTest {
    @get:Rule val temp = TemporaryFolder()
    private val home = ScreenView("launcher", "Home", listOf(ScreenItem(1, "text", "Home")))
    private val settings = "com.android.settings"
    private val battery = ScreenView(settings, "Settings", listOf(ScreenItem(1, "heading", "Battery")))
    private val clock = ScreenView("clock", "Clock", listOf(ScreenItem(1, "tab", "Alarm", tappable = true, selected = true),
        ScreenItem(2, "tab", "Timer", tappable = true)))
    private val timer = ScreenView("clock", "Clock", listOf(ScreenItem(1, "tab", "Alarm", tappable = true),
        ScreenItem(2, "tab", "Timer", tappable = true, selected = true), ScreenItem(3, "heading", "Timer ready")))

    private class Planner(val decide: (ScreenView) -> Decision) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
        var calls = 0
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision { calls++; return decide(view) }
    }

    /** Runs [goal] twice from Home in fresh loops, as two requests a day apart. Returns the planner calls and taps of each. */
    private fun twice(goal: String, pages: (Act, ScreenView) -> ScreenView?, decide: (ScreenView) -> Decision): List<Pair<Int, List<Act>>> =
        List(2) {
            val done = mutableListOf<Act>()
            val phone = object : Hands {
                var screen = home
                override fun apps() = listOf("Settings", "Clock")
                override fun observe() = screen
                override fun perform(act: Act, view: ScreenView): Done {
                    done += act
                    screen = pages(act, view) ?: return Done.Unchanged(screen)
                    return Done.Changed(screen)
                }
            }
            val brain = Planner(decide)
            val result = AgentLoop(brain, phone, AccessWindow.agent({ 1L }) { true }).start(goal, "run")
            assertEquals(result.toString(), AgentState.FINISH, result.state)
            brain.calls to done.toList()
        }

    @Test fun aSettingsPathIsPlannedAgainEveryTime() {
        val open = Act.OpenSettings(SettingsPage.BATTERY)
        val runs = twice("Show me the battery page", { act, _ -> if (act == open) battery else null }) { view -> when {
            view.app == "launcher" -> Decision(open, "Opening the battery page")
            else -> Decision(Act.Finish("Battery is open.", "Battery"), "Checking")
        } }
        assertEquals(runs[0], runs[1])
        assertEquals(2, runs[1].first)
        assertEquals(listOf<Act>(open), runs[1].second)
    }

    @Test fun anAppTabPathIsPlannedAgainEveryTime() {
        val runs = twice("Get me to the timer, but don't start it.", { act, _ -> when {
            act is Act.OpenApp -> clock
            act == Act.Tap(2) -> timer
            else -> null
        } }) { view -> when {
            view.app == "launcher" -> Decision(Act.OpenApp("Clock"), "Opening Clock")
            view.items.any { it.text == "Timer" && it.selected } -> Decision(Act.Finish("The timer is ready.", "Timer ready"), "Checking")
            else -> Decision(Act.Tap(2), "Timer")
        } }
        assertEquals(runs[0], runs[1])
        assertEquals(3, runs[1].first)
    }

    @Test fun oldStoredRoutesAreWiped() {
        val dir = temp.root
        File(dir, OldRoutes.FILE).writeBytes(byteArrayOf(1, 2, 3))
        File(dir, OldRoutes.FILE + ".new").writeBytes(byteArrayOf(4))
        val other = File(dir, "other.bin").apply { writeBytes(byteArrayOf(5)) }
        assertTrue(OldRoutes.wipeFiles(dir))
        assertFalse(File(dir, OldRoutes.FILE).exists())
        assertFalse(File(dir, OldRoutes.FILE + ".new").exists())
        assertTrue("Only the route files go", other.exists())
        // Nothing left: still done, and repeatable on every start.
        assertTrue(OldRoutes.wipeFiles(dir))
    }

    @Test fun theOldSwitchIsDropped() {
        val stored = mutableMapOf<String, Any?>(OldRoutes.PREFERENCE to true, "local_model" to true, "share_screen" to true)
        OldRoutes.wipeSwitch(FakePreferences(stored))
        assertEquals(mapOf<String, Any?>("share_screen" to true), stored)
    }

    @Test fun explicitShortcutsDoNotRestoreLearnedRoutes() {
        val main = File("src/main/java/dev/airhand/phone")
        assertTrue(File(main, "Shortcuts.kt").exists())
        assertFalse(File(main, "ShortcutKey.kt").exists())
        assertEquals(listOf("OldRoutes"), AppSource.where(Regex("remember_shortcuts|RouteStep")))
    }
}

/** Just enough of SharedPreferences for the wipe: contains, remove and apply. */
private class FakePreferences(val stored: MutableMap<String, Any?>) : android.content.SharedPreferences {
    override fun contains(key: String) = key in stored
    override fun getAll(): MutableMap<String, *> = stored
    override fun getString(key: String, defValue: String?) = stored[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String, defValue: Int) = defValue
    override fun getLong(key: String, defValue: Long) = defValue
    override fun getFloat(key: String, defValue: Float) = defValue
    override fun getBoolean(key: String, defValue: Boolean) = stored[key] as? Boolean ?: defValue
    override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
        val removed = mutableSetOf<String>()
        override fun remove(key: String) = apply { removed += key }
        override fun apply() { removed.forEach { stored.remove(it) } }
        override fun commit() = true.also { apply() }
        override fun putString(key: String, value: String?) = this
        override fun putStringSet(key: String, values: MutableSet<String>?) = this
        override fun putInt(key: String, value: Int) = this
        override fun putLong(key: String, value: Long) = this
        override fun putFloat(key: String, value: Float) = this
        override fun putBoolean(key: String, value: Boolean) = this
        override fun clear() = this
    }
}
