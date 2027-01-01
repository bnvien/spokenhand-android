package dev.airhand.phone

/**
 * Public Android Settings pages a step can open directly instead of searching Settings. Each one only shows
 * something when it opens. Pages that change something by being open are left out: Bluetooth makes the phone
 * visible to nearby devices while its page is open, and request pages ask the person to grant something.
 * One UI and other versions can lack a page; the step is then refused and the model goes the usual way.
 * Clock's Alarms and Timers pages open the same way, through the public AlarmClock actions, which only show them.
 */
internal enum class SettingsPage(val wire: String, val action: String, val app: String = "Settings") {
    WIFI("wifi", "android.settings.WIFI_SETTINGS"),
    NETWORK("network", "android.settings.WIRELESS_SETTINGS"),
    AIRPLANE("airplane", "android.settings.AIRPLANE_MODE_SETTINGS"),
    NFC("nfc", "android.settings.NFC_SETTINGS"),
    DISPLAY("display", "android.settings.DISPLAY_SETTINGS"),
    SOUND("sound", "android.settings.SOUND_SETTINGS"),
    BATTERY("battery", "android.intent.action.POWER_USAGE_SUMMARY"),
    STORAGE("storage", "android.settings.INTERNAL_STORAGE_SETTINGS"),
    APPS("apps", "android.settings.MANAGE_APPLICATIONS_SETTINGS"),
    LOCATION("location", "android.settings.LOCATION_SOURCE_SETTINGS"),
    DATE("date", "android.settings.DATE_SETTINGS"),
    LANGUAGE("language", "android.settings.LOCALE_SETTINGS"),
    ACCESSIBILITY("accessibility", "android.settings.ACCESSIBILITY_SETTINGS"),
    ABOUT("about", "android.settings.DEVICE_INFO_SETTINGS"),
    ALARMS("alarms", "android.intent.action.SHOW_ALARMS", "Clock"),
    TIMERS("timers", "android.intent.action.SHOW_TIMERS", "Clock");

    /** Told to the model when no system app answers, so it opens the app itself. */
    val missing get() = if (app == "Settings") MISSING else "This phone has no such $app page. Open $app and find it instead."

    companion object {
        fun find(wire: String) = entries.singleOrNull { it.wire == wire }
        /** Told to the model when this phone has no such page, so it opens Settings itself. */
        const val MISSING = "This phone has no such Settings page. Open Settings and find it instead."
    }
}
