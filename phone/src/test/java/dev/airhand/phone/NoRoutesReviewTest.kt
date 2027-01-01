package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The start-up wipe is safe, and nothing learns or replays a route. */
class NoRoutesReviewTest {
    @get:Rule val temp = TemporaryFolder()
    private val root = File("..").canonicalFile
    private fun source(path: String) = File(root, path).readText()

    @Test fun aMissingFolderIsAlreadyWiped() {
        assertTrue(OldRoutes.wipeFiles(File(temp.root, "never-made")))
        assertTrue(OldRoutes.wipeFiles(temp.root))
    }

    // A path that cannot be deleted reports false and does not throw; wipe() also runs it inside runCatching.
    @Test fun anUndeletableEntryDoesNotThrow() {
        File(temp.root, OldRoutes.FILE).apply { mkdirs(); File(this, "x").writeBytes(byteArrayOf(1)) }
        assertFalse(OldRoutes.wipeFiles(temp.root))
        val wipe = source("phone/src/main/java/dev/airhand/phone/OldRoutes.kt").substringAfter("fun wipe(")
        assertTrue(wipe.contains("runCatching { wipeFiles("))
        assertTrue(Regex("""runCatching \{\s+val keys = KeyStore""").containsMatchIn(wipe))
    }

    // Only the exact switch goes; similar names, other types and every other option stay.
    @Test fun onlyTheExactSwitchGoes() {
        val stored = mutableMapOf<String, Any?>(OldRoutes.PREFERENCE to "yes", "remember_shortcuts_seen" to true,
            "engine_choice" to "first", "share_screen" to false)
        OldRoutes.wipeSwitch(PreferenceMap(stored))
        assertEquals(setOf("remember_shortcuts_seen", "engine_choice", "share_screen"), stored.keys)
        val none = mutableMapOf<String, Any?>("engine_choice" to "first")
        val prefs = PreferenceMap(none)
        OldRoutes.wipeSwitch(prefs)
        assertEquals(0, prefs.edits)
    }

    // Only the old route key is deleted. The device key family (airhand.wrap*) is a different alias.
    @Test fun onlyTheRouteKeyIsDeleted() {
        assertEquals("airhand.shortcuts.v1", OldRoutes.KEY_ALIAS)
        val wipe = source("phone/src/main/java/dev/airhand/phone/OldRoutes.kt")
        assertEquals(1, Regex("deleteEntry\\(").findAll(wipe).count())
        assertTrue(wipe.contains("if (keys.containsAlias(KEY_ALIAS)) keys.deleteEntry(KEY_ALIAS)"))
        assertFalse(source("phone/src/main/java/dev/airhand/phone/DeviceKey.kt").contains("airhand.shortcuts"))
    }

    // Runs on every start, in the only process, before Direct Boot could make preferences unreadable.
    @Test fun theWipeRunsAtEveryStartOutsideDirectBoot() {
        val app = source("phone/src/main/java/dev/airhand/phone/PhoneApp.kt")
        assertTrue(app.substringAfter("override fun onCreate()").substringBefore("registerActivityLifecycleCallbacks")
            .contains("OldRoutes.wipe(this, preferences)"))
        val manifest = source("phone/src/main/AndroidManifest.xml")
        assertFalse(manifest.contains("directBootAware"))
        // One other process, which reads the chat's files. Android gives it no rights, so it cannot open what the app has stored.
        val apart = Regex("""<service [^>]*android:process=[^>]*>""").findAll(manifest).map { it.value }.toList()
        assertEquals(1, apart.size)
        assertEquals(1, Regex("android:process").findAll(manifest).count())
        assertTrue(apart.single().contains("\".FileReader\"") && apart.single().contains("android:isolatedProcess=\"true\""))
    }

    // Nothing in the app, its probes, the lab or the tools still learns, stores, replays or forgets a route.
    @Test fun noRouteCodeIsLeftAnywhere() {
        val dirs = listOf("phone/src/main", "phone/src/androidTest", "lab/src", "tools")
        val banned = Regex("""RouteStep|ShortcutStore|KeystoreSealer|AesSealer|rememberShortcuts|remember_shortcuts|""" +
            """shortcuts\.bin|airhand\.shortcuts|forgetLast|forgetAll|routes ?=|shortcut_gain|"shortcuts"|routes_off|learn\(""")
        val files = dirs.flatMap { d -> File(root, d).walkTopDown().filter { it.isFile && it.extension in setOf("kt", "py", "xml", "json") } }
        assertTrue("scanned " + files.size, files.size > 100 && files.any { it.name == "AgentLoop.kt" } && files.any { it.name == "evaluate_agent.py" })
        val hits = files.filter { it.name != "OldRoutes.kt" }
            .flatMap { f -> f.readLines().withIndex().filter { banned.containsMatchIn(it.value) }.map { f.relativeTo(root).path + ":" + (it.index + 1) + ": " + it.value.trim() } }
        assertEquals(emptyList<String>(), hits)
        val loop = source("phone/src/main/java/dev/airhand/phone/AgentLoop.kt")
        for (gone in listOf("learnable", "pathOpen", "fun follow(", "fun remember(", "fun record(")) assertFalse(gone, loop.contains(gone))
        // "Forget" words now reach only the Settings safety list and the planner, never a route store.
        val service = source("phone/src/main/java/dev/airhand/phone/PhoneService.kt")
        assertFalse(service.contains("forgetting(") || service.contains("forgetShortcut"))
    }
}

private class PreferenceMap(val stored: MutableMap<String, Any?>) : android.content.SharedPreferences {
    var edits = 0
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
        init { edits++ }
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
