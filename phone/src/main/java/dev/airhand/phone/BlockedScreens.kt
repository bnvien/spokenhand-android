package dev.airhand.phone

/**
 * Password stores, authenticators and the password-manager page only. Every other app and screen, banks, payment apps
 * and lock-code screens such as "Confirm your PIN" included, is read and operated like any app, and the models decide.
 * A password, code or card field is never read, pictured or typed into anywhere, by the field's own flags, ID and hint
 * ([LiveScreen.secret], [RawNode.secret]), not by a title here.
 */
internal object BlockedScreens {
    /** Password managers, authenticators and system credential screens. */
    val apps = setOf(
        // Password managers and credentials
        "com.x8bit.bitwarden", "com.agilebits.onepassword", "com.lastpass.lpandroid", "com.dashlane",
        "com.callpod.android_apps.keeper", "keepass2android.keepass2android", "com.kunzisoft.keepass.free",
        "com.nordpass.android.app.password.manager", "com.android.credentialmanager", "proton.android.pass",
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
    )

    /** Titles of the password-manager page, also inside Settings. */
    private val screens = Languages.all.flatMap { it.passwordManagers }

    fun app(packageName: String) = packageName in apps

    fun screen(text: String) = text.isNotBlank() && text.trim().let { title -> screens.any { title.equals(it, ignoreCase = true) } }
}
