package dev.airhand.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** The browser Android opens web links in. */
internal object DefaultBrowser {
    /** Its launcher name, or empty when none is set. Off the main thread, once a request. */
    fun name(context: Context): String = runCatching {
        val pm = context.packageManager
        // A reserved address that no app claims for itself.
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        val able = pm.queryIntentActivities(link, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }
        val app = pick(pm.resolveActivity(link, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName, able)
        app?.let(pm::getLaunchIntentForPackage)?.let { pm.resolveActivity(it, 0) }?.loadLabel(pm)?.toString()?.trim()
    }.getOrNull().orEmpty()

    /** Without a default Android answers with its own chooser, which opens no page itself. */
    fun pick(chosen: String?, able: List<String>): String? = chosen?.takeIf { it in able && !BlockedScreens.app(it) }
}
