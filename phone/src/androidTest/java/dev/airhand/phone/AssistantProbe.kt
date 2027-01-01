package dev.airhand.phone

import android.app.Instrumentation
import android.app.KeyguardManager
import android.app.UiAutomation
import android.graphics.Bitmap
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import dev.airhand.screenAvailable

/**
 * PhoneProbe's signed-out emulator only. Start with a fresh testbed, mic granted, assistant selected,
 * long press set to assistant and both Android assist switches ON. The host owns those settings.
 * No key, real speech, provider, argument inspection or screen data in the report.
 */
internal class AssistantProbe(private val host: Instrumentation, private val ui: UiAutomation,
    private val shell: (String) -> String, private val report: Bundle) {
    private val driver = DriverProbe(host, ui, shell, report)
    private val phone = host.targetContext.applicationContext as PhoneApp
    private val live get() = driver.onUi { PhoneService.active?.inSession == true }
    @Volatile private var shows = 0
    @Volatile private var payloads = 0
    @Volatile private var callbacks = 0
    @Volatile private var showTime = 0L
    @Volatile private var listening = 0L
    @Volatile private var sourceOpened = 0L

    /** Stands in for a call: it opens and listens, and does nothing else. */
    private inner class Stand(private val to: SessionHost) : RunningSession {
        private var over = false
        override fun start() {
            sourceOpened = SystemClock.elapsedRealtime()
            to.show(LiveEvent.Listening)
        }
        override fun stop() { if (!over) { over = true; to.ended() } }
        override fun mute(on: Boolean) = Unit
        override fun typed(words: String) = Unit
        override fun question(text: String) = Unit
        override fun result(result: AgentResult, recordingId: String?) = Unit
        override fun screenSwitched() = Unit
    }

    private fun hold() { shell("input keyevent --duration 1000 KEYCODE_POWER") }

    private fun focusedApp() = ui.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
        it.isFocused }?.root?.packageName?.toString()

    private fun hasStop() = ui.windows.any { window ->
        window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && window.root?.let { root ->
            root.packageName == phone.packageName && root.findAccessibilityNodeInfosByText(phone.getString(R.string.stop))
                .any { it.isVisibleToUser && it.isClickable && it.isEnabled }
        } == true
    }

    private fun orb() = ui.windows.firstNotNullOfOrNull { window ->
        window.takeIf { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }?.root?.takeIf {
            it.packageName == phone.packageName && it.contentDescription == phone.getString(R.string.orb) &&
                it.isVisibleToUser
        }
    }

    private fun lockedHold() {
        check(shell("locksettings get-disabled") == "true")
        try {
            shell("locksettings set-disabled false")
            shell("input keyevent KEYCODE_SLEEP")
            val power = phone.getSystemService(PowerManager::class.java)!!
            val guard = phone.getSystemService(KeyguardManager::class.java)!!
            driver.poll(4000) { true.takeIf { !power.isInteractive && guard.isKeyguardLocked } }
            shell("input keyevent KEYCODE_WAKEUP")
            driver.poll(4000) { true.takeIf { power.isInteractive && guard.isKeyguardLocked } }
            hold()
            Thread.sleep(400)
            check(guard.isKeyguardLocked && !live && !phone.setupShowing && sourceOpened == 0L && listening == 0L)
            report.putBoolean("locked", true)
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            shell("locksettings set-disabled true")
        }
    }

    fun run() {
        check(AssistantService.selected(phone) && !phone.vault.configured)
        check(phone.engineChoice == Engines.FIRST_TRY && !phone.shareScreen)
        check(shell("settings get global power_button_long_press") == "5")
        check(shell("settings get secure assist_structure_enabled") == "1")
        check(shell("settings get secure assist_screenshot_enabled") == "1")
        val old = shell("settings get secure enabled_accessibility_services")
        try {
            driver.enableService()
            phone.shareScreen = true
            PhoneService.testBrain = { error("No request expected") }
            PhoneService.testEvents = { if (it == LiveEvent.Listening) listening = SystemClock.elapsedRealtime() }
            PhoneService.testCall = { _, _, to -> Stand(to) }
            AssistantSessions.testSession = { context ->
                // Only the scripted engine is configured. Android may deliver empty callbacks.
                object : AssistantSession(context, { it == KeySlot.OPENAI && PhoneService.testBrain != null }) {
                    override fun onShow(args: Bundle?, showFlags: Int) {
                        showTime = SystemClock.elapsedRealtime()
                        shows++
                        super.onShow(args, showFlags)
                    }
                    override fun onHandleAssist(state: AssistState) {
                        callbacks++
                        if (state.assistData != null || state.assistContent != null || state.assistStructure != null) payloads++
                        super.onHandleAssist(state)
                    }
                    override fun onHandleScreenshot(screenshot: Bitmap?) {
                        callbacks++
                        if (screenshot != null) payloads++
                        super.onHandleScreenshot(screenshot)
                    }
                }
            }
            lockedHold()
            driver.poll(5000) { true.takeIf { phone.screenAvailable() } }
            shell("am start -W -a android.settings.SETTINGS")
            driver.poll(5000) { true.takeIf { focusedApp() == "com.android.settings" } }
            val before = shows
            hold()
            driver.poll(5000) { true.takeIf { live && hasStop() && sourceOpened > 0 && listening > 0 } }
            check(shows == before + 1 && focusedApp() == "com.android.settings")
            report.putLong("showToListeningMs", listening - showTime)
            report.putLong("showToInputMs", sourceOpened - showTime)
            val lastInput = sourceOpened
            hold()
            driver.poll(4000) { true.takeIf { !live && !hasStop() } }
            Thread.sleep(500)
            check(shows == before + 2 && sourceOpened == lastInput && focusedApp() == "com.android.settings")
            // The same hold must stop an orb session and leave the original shortcut usable.
            driver.onUi { check(PhoneService.active?.floating?.start() == true) }
            driver.touch(driver.poll(4000) { orb() })
            driver.poll(4000) { true.takeIf { live && hasStop() && sourceOpened > lastInput } }
            hold()
            driver.poll(4000) { true.takeIf { !live && !hasStop() && orb() != null } }
            check(shows == before + 3 && focusedApp() == "com.android.settings")
            check(!phone.setupShowing && payloads == 0)
            report.putBoolean("orbRestored", true)
        } finally {
            report.putInt("shows", shows)
            report.putInt("assistCallbacks", callbacks)
            report.putInt("assistPayloads", payloads)
            driver.onUi {
                PhoneService.active?.floating?.stop()
                PhoneService.testCall = null
                PhoneService.testBrain = null
                PhoneService.testEvents = null
                AssistantSessions.testSession = null
            }
            phone.shareScreen = false
            runCatching { phone.flushOptions() }.onFailure { report.putString("options_flush", "failed") }
            shell("settings put secure enabled_accessibility_services $old")
        }
    }
}
