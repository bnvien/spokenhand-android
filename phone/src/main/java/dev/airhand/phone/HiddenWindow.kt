package dev.airhand.phone

/** A focused window whose content Android does not give Airhand. */
internal object HiddenWindow {
    /** Apps whose hidden windows are questions for the person, such as permission requests. */
    val promptApps = setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "android", "com.android.systemui")

    /**
     * True when the person must answer it: a dialog, a window of the permission controller or the system, or a
     * window whose app is not yet known. A full page of an ordinary app is only unreadable.
     */
    fun question(kind: String, frontApp: String?) = kind == "dialog" || frontApp == null || frontApp in promptApps

    data class Page(val app: String, val title: String = "", val window: String = "",
                    /** A password store, an authenticator or the password-manager page: told as a private page, without its title. */
                    val closed: Boolean = false)

    /** Android gave nothing of a closed page. It can still be left. */
    fun closed(window: RawWindow, frontApp: String?): Page? = if (frontApp != null && window.kind == "app" && window.focused &&
        window.root == null && (window.app.isBlank() || window.app == frontApp) &&
        (BlockedScreens.app(frontApp) || BlockedScreens.screen(window.title))) Page(frontApp, closed = true) else null

    /** A missing root also means a missing package name. Require the foreground activity
     * and a focused application window. Keep blocked titles out of even the planner notice. */
    fun ordinary(window: RawWindow, frontApp: String?): Page? {
        if (frontApp.isNullOrBlank() || question(window.kind, frontApp) || window.kind != "app" ||
            !window.focused || window.root != null || window.app.isNotBlank() && window.app != frontApp ||
            window.title.isBlank() || BlockedScreens.app(frontApp) || BlockedScreens.screen(window.title) ||
            PrivateScreens.named(window.title) ||
            DeviceIdentifiers.settings(frontApp) && DeviceIdentifiers.sensitiveTitle(window.title)) return null
        return Page(frontApp, window.title, "$frontApp#${window.id}")
    }
}
