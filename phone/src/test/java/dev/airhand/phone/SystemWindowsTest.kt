package dev.airhand.phone

import android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
import android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
import android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
import android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
import dev.airhand.phone.LiveScreen.Companion.Shape
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which windows the planner is given, for the window lists recorded on the lab emulator (2208 x 1840) and for
 * phone shapes. Windows are listed front to back, as Android gives them. No app or package name decides anything.
 */
class SystemWindowsTest {
    private val w = 2208
    private val h = 1840
    private val own = "dev.airhand.phone"
    private val status = Shape(TYPE_SYSTEM, listOf(0, 0, w, 74), true, "com.android.systemui", false)
    private val home = Shape(TYPE_APPLICATION, listOf(0, 0, w, h), true, "launcher", true)

    private fun kinds(vararg shapes: Shape, width: Int = w, height: Int = h) =
        LiveScreen.classify(shapes.toList(), width, height, own).map { (kind, focused) -> if (focused) "$kind*" else kind }

    @Test fun homeScreenIsTheAppAndTheStatusBarIsNotRead() =
        assertEquals(listOf("system", "app*"), kinds(status, home))

    @Test fun volumePanelIsReadInFrontOfTheApp() {
        val volume = Shape(TYPE_SYSTEM, listOf(2029, 434, 2187, 1517), true, "systemui", false)
        assertEquals(listOf("dialog", "system", "app*"), kinds(volume, status, home))
    }

    @Test fun volumePanelAgainstThePhoneEdgeIsRead() {
        val volume = Shape(TYPE_SYSTEM, listOf(900, 700, 1080, 1500), true, "systemui", false)
        val app = Shape(TYPE_APPLICATION, listOf(0, 0, 1080, 2400), true, "chat", true)
        assertEquals(listOf("dialog", "app*"), kinds(volume, app, width = 1080, height = 2400))
    }

    @Test fun powerMenuIsThePageInFront() {
        val power = Shape(TYPE_SYSTEM, listOf(0, 0, w, 1756), true, "systemui", true)
        assertEquals(listOf("app*"), kinds(power))
        assertEquals(listOf("app*", "dialog"), kinds(power, home))
    }

    @Test fun shadeAndQuickSettingsAreThePageAndTheAppBehindLosesFocus() {
        val shade = Shape(TYPE_SYSTEM, listOf(0, 0, w, h), true, "systemui", true)
        assertEquals(listOf("app*", "dialog"), kinds(shade, home))
    }

    @Test fun screenshotToolbarIsThePageOverTheStatusBar() {
        val shot = Shape(TYPE_SYSTEM, listOf(0, 0, w, h), true, "systemui", true)
        assertEquals(listOf("app*", "system", "dialog"), kinds(shot, status, home.copy(focused = false)))
    }

    @Test fun systemDialogOverQuickSettingsIsThePage() {
        // The quick settings Bluetooth and Internet dialogs are drawn in a full-screen system window with a dimmed back.
        val dialog = Shape(TYPE_SYSTEM, listOf(0, 0, w, h), true, "systemui", true)
        assertEquals(listOf("app*"), kinds(dialog))
    }

    @Test fun floatingTaskbarInRecentsIsRead() {
        val taskbar = Shape(TYPE_SYSTEM, listOf(352, 1576, 1856, 1777), true, "launcher", false)
        val recents = Shape(TYPE_APPLICATION, listOf(0, 0, w, h), true, "launcher", true)
        assertEquals(listOf("dialog", "system", "app*"), kinds(taskbar, status, recents))
    }

    @Test fun barsAlongAnEdgeAreNotRead() {
        val taskbar = Shape(TYPE_SYSTEM, listOf(0, 1700, w, h), true, "launcher", false)
        val nav = Shape(TYPE_SYSTEM, listOf(0, 2274, 1080, 2400), true, "systemui", false)
        val handle = Shape(TYPE_SYSTEM, listOf(1050, 500, 1080, 900), true, "edge", false)
        val app = Shape(TYPE_APPLICATION, listOf(0, 0, 1080, 2400), true, "chat", true)
        assertEquals(listOf("system", "app*"), kinds(taskbar, home))
        assertEquals(listOf("system", "system", "app*"), kinds(nav, handle, app, width = 1080, height = 2400))
    }

    @Test fun headsUpBelowTheStatusBarIsRead() {
        val headsUp = Shape(TYPE_SYSTEM, listOf(40, 110, 1040, 400), true, "systemui", false)
        val app = Shape(TYPE_APPLICATION, listOf(0, 0, 1080, 2400), true, "chat", true)
        assertEquals(listOf("dialog", "app*"), kinds(headsUp, app, width = 1080, height = 2400))
    }

    @Test fun permissionAndConfirmDialogsStayApplicationDialogs() {
        val app = Shape(TYPE_APPLICATION, listOf(0, 0, w, h), true, "chat", false)
        val permission = Shape(TYPE_APPLICATION, listOf(343, 429, 1865, 1401), true, "permissions", true)
        assertEquals(listOf("system", "dialog*", "app"), kinds(status, permission, app))
        // A dialog that is the only application window is the app, as before.
        assertEquals(listOf("system", "app*"), kinds(status, permission))
    }

    @Test fun windowsWithoutContentOrBehindTheAppAreNotRead() {
        val empty = Shape(TYPE_SYSTEM, listOf(500, 500, 1500, 1200), false, "", false)
        val behind = Shape(TYPE_SYSTEM, listOf(500, 500, 1500, 1200), true, "systemui", false)
        assertEquals(listOf("system", "app*", "system"), kinds(empty, home, behind))
    }

    @Test fun airhandsOwnWindowsAndTheKeyboardAreNeverContent() {
        val overlay = Shape(TYPE_SYSTEM, listOf(1800, 800, 2100, 1100), true, own, false)
        val a11y = Shape(TYPE_ACCESSIBILITY_OVERLAY, listOf(1800, 800, 2100, 1100), true, "other", false)
        val keyboard = Shape(TYPE_INPUT_METHOD, listOf(0, 1200, w, h), true, "keyboard", false)
        assertEquals(listOf("overlay", "overlay", "keyboard", "app*"), kinds(overlay, a11y, keyboard, home))
    }

    @Test fun largeOwnOverlayIsNotThePage() {
        val overlay = Shape(TYPE_SYSTEM, listOf(0, 0, w, h), true, own, false)
        assertEquals(listOf("overlay", "app*"), kinds(overlay, home))
    }

    @Test fun splitScreenIsUnchanged() {
        val left = Shape(TYPE_APPLICATION, listOf(0, 74, 1100, h), true, "a", true)
        val right = Shape(TYPE_APPLICATION, listOf(1108, 74, w, h), true, "b", false)
        assertEquals(listOf("system", "app*", "app"), kinds(status, left, right))
    }
}
