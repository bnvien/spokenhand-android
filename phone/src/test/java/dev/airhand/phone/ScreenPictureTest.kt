package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ScreenPictureTest {
    // Checks the picture code kept for later, behind the switch.
    @get:org.junit.Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val image = byteArrayOf(7, 8)
    @Test fun aSettingsPageWithDeviceIdentifiersStillHasAPicture() {
        // Only password fields and protected windows keep the picture back.
        val node = RawNode("TextView", text = "Wi-Fi MAC address: AA:BB:CC:DD:EE:FF", bounds = listOf(10,10,900,200))
        val window = RawWindow("app", "com.android.settings", "Status", node, true, listOf(0,0,1000,1000))
        val summary = ScreenReader.summarize(listOf(window), 1000, 1000, { "Settings" }).first!!
        assertTrue(summary.view.identifiers)
        assertFalse(ScreenReader.hidesImage(summary))
        assertSame(image, summary.view.copy(image = image).picture)
    }
}
