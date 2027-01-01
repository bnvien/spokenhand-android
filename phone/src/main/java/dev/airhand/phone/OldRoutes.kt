package dev.airhand.phone

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.security.KeyStore

/**
 * Remembered shortcuts were removed: apps, Android and One UI change too often for a remembered path to stay safe.
 * Whatever an earlier version kept (the sealed route file, its switch and its Keystore key) goes when the app starts.
 */
internal object OldRoutes {
    const val FILE = "shortcuts.bin"
    const val PREFERENCE = "remember_shortcuts"
    const val KEY_ALIAS = "airhand.shortcuts.v1"

    /** Deletes the sealed route file and an unfinished copy of it in [dir]. True when neither is left. */
    fun wipeFiles(dir: File): Boolean = listOf(File(dir, FILE), File(dir, "$FILE.new")).all { !it.exists() || it.delete() }

    /** Drops old switches, whatever they were set to. The other is that of the local model, which ended on December 25, 2026. */
    fun wipeSwitch(preferences: SharedPreferences) {
        for (name in listOf(PREFERENCE, "local_model")) if (preferences.contains(name)) preferences.edit().remove(name).apply()
    }

    fun wipe(context: Context, preferences: SharedPreferences) {
        runCatching { wipeFiles(context.noBackupFilesDir) }
        wipeSwitch(preferences)
        runCatching {
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keys.containsAlias(KEY_ALIAS)) keys.deleteEntry(KEY_ALIAS)
        }
    }
}
