package dev.airhand.phone

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock

/**
 * Clock's Alarms and Timers pages opened in one step, as a step does it, on the signed-out lab. No provider.
 * Reports which system app answered, whether the right tab is selected, and how long the step took.
 * Never screen text beyond the tab check.
 */
internal class ClockTabsProbe(private val host: Instrumentation, private val automation: UiAutomation,
                              private val shell: (String) -> String, private val report: Bundle) {
    private val lines = mutableListOf<String>()
    private fun note(text: String) { android.util.Log.i("AirhandClockTabs", text); lines += text }

    fun run() {
        try {
            DriverProbe(host, automation, shell, report).enableService()
            val service = checkNotNull(PhoneService.active) { "Airhand controls are off" }
            // A fresh Clock, so a dialog another case left open, such as a new alarm's time picker, cannot decide the tab.
            val clock = service.packageManager.resolveActivity(android.content.Intent(SettingsPage.ALARMS.action),
                android.content.pm.PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo?.packageName
            if (clock != null && clock != "android") {
                // Started once again, so the measured step opens a running Clock as before, on its own first page.
                shell("am force-stop $clock")
                shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $clock")
                SystemClock.sleep(1_000)
            }
            for ((page, tab) in listOf(SettingsPage.ALARMS to "alarm", SettingsPage.TIMERS to "timer")) {
                shell("input keyevent KEYCODE_HOME")
                SystemClock.sleep(1_500)
                val hands = PhoneHands(service, { true })
                val before = hands.observe() ?: run { note("${page.wire}: FAULT no screen"); continue }
                val goal = "Show me my ${page.wire}"
                val permit = AccessWindow.agent(SystemClock::uptimeMillis) { true }
                val started = SystemClock.uptimeMillis()
                val done = AgentExecutor(hands, permit).execute(goal, before, hands.apps(),
                    Decision(Act.OpenSettings(page), "Open ${page.wire}"), listOf(goal))
                val after = hands.observe()
                val ms = SystemClock.uptimeMillis() - started
                val selected = after?.items?.any { it.selected && it.text.contains(tab, true) } == true
                val outcome = when (done) {
                    is Done.Changed -> "changed"
                    is Done.Unchanged -> "unchanged"
                    is Done.Refused -> if (done.reason == page.missing) "no system app, fell back" else "refused"
                }
                note("${page.wire}: $outcome, app ${after?.app}, $tab tab selected $selected, step and settle $ms ms")
                if (done !is Done.Changed || !selected) note("FAULT: ${page.wire} did not open on its tab")
            }
        } catch (e: Throwable) {
            note("FAULT: ${e.javaClass.simpleName} ${e.stackTrace.take(2).joinToString { "${it.fileName}:${it.lineNumber}" }}")
        } finally {
            shell("input keyevent KEYCODE_HOME")
            report.putString("clocktabs", lines.joinToString("\n"))
        }
    }
}
