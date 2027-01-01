package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class HiddenWindowTest {
    @Test fun onlyAnOrdinaryFocusedWindowWithKnownForegroundCanSupplyATitle() {
        val pkg = "com.android.settings"
        fun raw(title: String = "Internet", app: String = "", focused: Boolean = true, kind: String = "app") =
            RawWindow(kind, app, title, null, focused = focused, id = 23)
        assertEquals(HiddenWindow.Page(pkg, "Internet", "$pkg#23"), HiddenWindow.ordinary(raw(), pkg))
        for (window in listOf(raw(""), raw("Google Password Manager"), raw("Password Manager"),
            raw("Enter your password"), raw(app = "other"), raw(focused = false), raw(kind = "dialog"))) {
            assertNull(window.title, HiddenWindow.ordinary(window, pkg))
        }
        for (front in listOf(null, "", "com.android.systemui", "com.x8bit.bitwarden")) {
            assertNull(front, HiddenWindow.ordinary(raw(), front))
        }
    }

    @Test fun onlyDialogsAndSystemPromptsAreQuestions() {
        // Seen on Lab2: Settings' Internet page is a focused app window with no content.
        assertFalse(HiddenWindow.question("app", "com.android.settings"))
        assertTrue(HiddenWindow.question("app", "com.google.android.permissioncontroller"))
        assertTrue(HiddenWindow.question("dialog", "com.android.settings"))
        assertTrue(HiddenWindow.question("app", null))
    }
}
