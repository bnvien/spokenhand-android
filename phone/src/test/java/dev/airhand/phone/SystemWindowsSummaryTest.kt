package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** What the planner is given when the system draws a window in front, as LiveScreen now classifies it. Synthetic windows. */
class SystemWindowsSummaryTest {
    private val whole = listOf(0, 0, 2208, 1840)
    private val names = AppNames.names(listOf(AppNames.Entry("Home", "launcher", "launcher.Home"))) { it }
    private fun read(vararg windows: RawWindow) =
        ScreenReader.summarizeWindow(windows.toList(), 2208, 1840, names, { it })
    private fun button(label: String, box: List<Int>) = RawNode("Button", text = label, clickable = true, bounds = box)
    private val home = RawWindow("app", "launcher", "Home", RawNode("FrameLayout", bounds = whole, children = listOf(
        button("Gmail", listOf(100, 1500, 300, 1700)), button("Photos", listOf(400, 1500, 600, 1700)))), true, whole, id = 10)
    private val status = RawWindow("system", "systemui", "", RawNode("window"), false, listOf(0, 0, 2208, 74), id = 8)

    @After fun pictures() { Pictures.allowed = BuildConfig.SCREEN_PICTURES }

    @Test fun volumePanelControlsJoinTheAppPage() {
        val panel = listOf(2029, 434, 2187, 1517)
        val volume = RawWindow("dialog", "systemui", "Media volume controls", RawNode("FrameLayout", bounds = panel, children = listOf(
            button("Ring, tap to change ring mode", listOf(2040, 450, 2170, 560)),
            RawNode("SeekBar", desc = "Media", scrollable = false, bounds = listOf(2060, 600, 2150, 1400)))), false, panel, id = 48)
        val (summary, why) = read(volume, status, home)
        val view = checkNotNull(summary) { "No view: $why" }.view
        assertEquals("launcher", view.app)
        assertFalse(view.dialog)
        val labels = view.items.map { it.role + ":" + it.text }
        assertTrue(labels.toString(), "slider:Media" in labels && "button:Ring, tap to change ring mode" in labels && "button:Gmail" in labels)
        assertTrue(view.items.filter { it.text == "Media" || it.text.startsWith("Ring") }.all { it.overlay })
        assertNull(view.pictureBlock)
    }

    @Test fun powerMenuIsTheWholePageWithItsOwnPicture() {
        val box = listOf(0, 0, 2208, 1756)
        val power = RawWindow("app", "systemui", "Power menu", RawNode("FrameLayout", bounds = box, children = listOf(
            button("Power off", listOf(800, 700, 1000, 900)), button("Restart", listOf(1100, 700, 1300, 900)))), true, box, id = 5)
        val behind = RawWindow("dialog", "launcher", "Home", home.root, false, whole, id = 10)
        val view = checkNotNull(read(power, behind).first).view
        assertEquals("systemui", view.app)
        assertEquals(listOf("Power off", "Restart"), view.items.map { it.text })
        assertNull(view.pictureBlock)
    }

    @Test fun passwordFieldInASystemDialogIsNeverReadAndBlocksThePicture() {
        val box = listOf(400, 400, 1800, 1400)
        val dialog = RawWindow("dialog", "systemui", "", RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("EditText", text = "hunter2", editable = true, password = true, bounds = listOf(500, 700, 1700, 800)),
            button("Join", listOf(1400, 1200, 1700, 1300)))), false, box, id = 30)
        val view = checkNotNull(read(dialog, status, home).first).view
        val field = view.items.single { it.editable }
        assertTrue(field.secret)
        assertEquals("", field.text)
        assertTrue(view.items.none { it.text.contains("hunter2") })
        assertEquals(PictureBlock.PRIVATE, view.pictureBlock)
    }

    @Test fun barsStillHoldTheirSecretCheck() {
        // A bar is not content, but a secret field anywhere still withholds the picture, as before.
        val bar = RawWindow("system", "systemui", "", RawNode("window", secret = true), false, listOf(0, 0, 2208, 74), id = 8)
        assertEquals(PictureBlock.PRIVATE, PictureBlock.from(listOf(bar, home)))
    }

    @Test fun sliderLevelIsShownAndAChangeIsSeen() {
        assertEquals("52% (13 of 0 to 25)", LiveScreen.level(android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, 25f, 13f))
        assertEquals("40%", LiveScreen.level(android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, 40f))
        assertEquals("", LiveScreen.level(android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 5f, 5f, 5f))
        val panel = listOf(2029, 434, 2187, 1517)
        fun volume(level: String) = RawWindow("dialog", "systemui", "", RawNode("FrameLayout", bounds = panel, children = listOf(
            RawNode("SeekBar", desc = "Media", value = level, bounds = listOf(2060, 600, 2150, 1400)))), false, panel, id = 48)
        val low = checkNotNull(read(volume("12% (3 of 0 to 25)"), home).first).view
        val high = checkNotNull(read(volume("52% (13 of 0 to 25)"), home).first).view
        assertEquals("52% (13 of 0 to 25)", high.items.single { it.role == "slider" }.value)
        assertTrue(ScreenJson.item(high.items.single { it.role == "slider" }).contains("\"value\":\"52% (13 of 0 to 25)\""))
        assertNotEquals(ScreenReader.signature(low), ScreenReader.signature(high))
        // The same slider is still found after its level changed.
        assertNotNull(ScreenReader.match(low.items.single { it.role == "slider" }, high))
    }

    @Test fun refusedPictureSaysSoPlainly() {
        Pictures.allowed = true
        val view = checkNotNull(read(status, home).first).view.copy(imageBlock = PictureBlock.REFUSED)
        val json = ScreenJson.view(view).toString()
        assertTrue(json, json.contains("Android does not allow a picture of this window"))
    }
}
