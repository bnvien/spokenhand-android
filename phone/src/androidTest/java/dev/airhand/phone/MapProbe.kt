package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** Lab only, free, touches nothing: what Android tells about the controls of apps that are opened, and how much of it the apps' own texts explain. */
internal class MapProbe(private val host: Instrumentation, private val ui: UiAutomation, private val report: Bundle) {
    private fun say(line: String) { android.util.Log.i("AirhandMapProbe", line) }

    fun doors(apps: List<String>) {
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        val context = host.targetContext
        for (app in apps) {
            val began = SystemClock.uptimeMillis()
            val texts = AppOwnWords.texts(context, app)
            say("== $app texts=${texts.size} ms=${SystemClock.uptimeMillis() - began} hosts=${AppOwnWords.hosts(context, app).size} ${AppOwnWords.hosts(context, app).take(4)}")
            val open = context.packageManager.getLaunchIntentForPackage(app) ?: continue
            context.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            var root: AccessibilityNodeInfo? = null
            for (n in 1..12) {
                SystemClock.sleep(1_000)
                root = ui.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.firstNotNullOfOrNull { w -> w.root?.takeIf { it.packageName == app } }
                if (n >= 6 && root != null) break
            }
            if (root == null) { say("not in front: " + ui.windows.map { it.root?.packageName }); continue }
            var labels = 0; var own = 0
            fun walk(n: AccessibilityNodeInfo, listed: Boolean) {
                val said = listOfNotNull(n.text, n.contentDescription, n.hintText).map(AppOwnWords::plain).filter { it.isNotEmpty() }.distinct()
                val touch = n.isClickable || n.isLongClickable || n.isSelected || n.isCheckable || n.isEditable
                if (n.isVisibleToUser && (said.isNotEmpty() || touch)) {
                    val known = said.isNotEmpty() && said.all { it in texts }
                    if (said.isNotEmpty()) { labels++; if (known) own++ }
                    val box = android.graphics.Rect().also(n::getBoundsInScreen)
                    val item = n.collectionItemInfo
                    say(listOf(if (known) "OWN" else if (said.isEmpty()) "   " else "---", n.className?.toString()?.substringAfterLast('.'),
                        (if (n.isClickable) "c" else "-") + (if (n.isSelected) "s" else "-") + (if (n.isCheckable) "k" else "-") + (if (n.canOpenPopup()) "p" else "-") + if (listed) "l" else "-",
                        "role=" + n.extras.getCharSequence("AccessibilityNodeInfo.roleDescription"), "web=" + n.extras.getCharSequence(LiveScreen.WEB_ROLE),
                        "url=" + n.extras.containsKey("AccessibilityNodeInfo.targetUrl"), "cell=" + item?.let { "${it.rowIndex},${it.columnIndex}" },
                        n.viewIdResourceName?.substringAfterLast('/'), said.joinToString(" | ").take(70), box.toShortString()).joinToString(" "))
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, listed || n.isScrollable) }
            }
            walk(root, false)
            say("== $app labels=$labels own=$own")
        }
        report.putString("doors", "${apps.size} apps")
    }
}
