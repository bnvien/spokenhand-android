package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class OneUiSerialTest {
    private fun told(view: ScreenView) = PhoneNow.of(view).let { it.about.orEmpty() + it.brief + it.more.orEmpty() }

    /** All rows for the planner; for the voice by itself only those known to hold no number of the phone. */
    @Test fun aDeviceInformationPageHasAllItsRowsAndTheVoiceOnlyTheHarmlessOnes() {
        val view = OneUi.view("oneui-software-information")
        assertFalse(told(view), "R5CX0000CDE" in told(view))
        assertTrue("Android version" in told(view))
        // Versions and builds stay, so "What version of Android is this?" still works.
        assertEquals("14", view.items[view.items.indexOfFirst { it.text == "Android version" } + 1].text)
        assertEquals("6.1", view.items[view.items.indexOfFirst { it.text == "One UI version" } + 1].text)
        for (kept in listOf("UP1A.231005.007.S921USQU2AXB3", "1 February 2024", "Kernel version", "Navigate up"))
            assertTrue(kept, view.items.any { kept in it.text })
        // Samsung puts the serial number inside other values, so no other row is told to the voice, whatever it holds.
        for (gone in listOf("Service provider software version", "SAOMC", "Knox", "SE for Android", "Google Play system update",
                "R5CX0000CDE")) {
            assertTrue(gone, view.items.any { gone in it.text })
            assertFalse(gone, gone in told(view))
        }
        assertFalse(ScreenReader.hidesImage(Summary(view, emptyList())))
        val about = OneUi.view("oneui-about-phone")
        for (kept in listOf("Model name", "Galaxy S24", "SM-S921U", "Software information", "Status information"))
            assertTrue(kept, about.items.any { it.text == kept })
        assertEquals(3, about.items.count { it.deviceLabel != null })
        for (value in listOf("R5CX0000CDE", "350000000000006", "555-0142")) {
            assertTrue(value, value in ScreenJson.view(about))
            assertFalse(value, value in told(about))
        }
    }

    // Further cases.
    @Test fun homeStillNavigable(){
        val view=OneUi.view("oneui-settings-home")
        assertTrue(view.items.map{it.text}.toString(),view.items.any { it.tappable && it.text.startsWith("Connections") })
    }

    @Test fun serialInBuild(){
        val key="oneui-software-information"
        val (windows,_,_)=OneUi.windows(key)
        val view=OneUi.view(key,windows.map{it.withText("UP1A.231005.007.S921USQU2AXB3","Build 24 R5CX0000CDE")})
        assertTrue("Build 24 R5CX0000CDE" in ScreenJson.view(view))
        assertFalse("R5CX0000CDE" in told(view))
    }

    @Test fun aRowLeadingToAboutPhoneDoesNotMakeAPage() {
        val home = OneUi.windows("oneui-settings-home").first.first { it.root != null && it.app == "com.android.settings" }
        assertFalse(DeviceIdentifiers.visible(home))
        assertTrue(DeviceIdentifiers.visible(OneUi.windows("oneui-about-phone").first.first { it.root != null && it.app == "com.android.settings" }))
    }

    // Another case.
    @Test fun newlineCaption(){
        val row=RawNode("android.widget.TextView",text="Service provider software version\nSAOMC_SM-S921U_OYN_TMB_UP1A_0001 R5CX0000CDE TMB/TMB/TMB",bounds=listOf(10,30,990,250))
        val page=RawWindow("app","com.android.settings","Settings",RawNode("android.widget.LinearLayout",children=listOf(row),bounds=listOf(0,0,1000,1800)),true)
        assertTrue(DeviceIdentifiers.visible(page))
        val screen=OneUi.view("oneui-software-information",listOf(page))
        assertFalse("R5CX0000CDE" in told(screen))
    }

    @Test fun headsetAndNetworkNamesOutsideDeviceInformationStayReadable() {
        val (windows, _, _) = OneUi.windows("oneui-connections")
        val page = OneUi.view("oneui-connections", windows.map { it.withText("Home5G", "WH1000XM4") })
        assertTrue(page.items.any { "WH1000XM4" in it.text })
        assertFalse(ScreenReader.hidesImage(Summary(page, emptyList())))
    }

    // One more case.
    private fun window(vararg nodes:RawNode) = RawWindow("app","com.android.settings","Software information",RawNode("android.widget.LinearLayout",children=nodes.toList(),bounds=listOf(0,0,1000,1800)),true)
    @Test fun groupedCaption(){
        val row=RawNode("android.widget.TextView",text="Service provider software version · SAOMC_SM-S921U_OYN_TMB_UP1A_0001 R5CX0000CDE TMB/TMB/TMB",bounds=listOf(10,30,990,250))
        val screen=OneUi.view("oneui-software-information",listOf(window(row)))
        assertFalse("R5CX0000CDE" in told(screen))
    }

}

/** Replaces one exact text in a recorded or synthetic window. */
internal fun RawWindow.withText(old: String, new: String): RawWindow {
    fun copy(n: RawNode): RawNode = RawNode(n.role, n.id, if (n.text == old) new else n.text, n.desc, n.hint, n.bounds, n.visible,
        n.enabled, n.clickable, n.longClickable, n.editable, n.scrollable, n.checkable, n.checked, n.selected, n.focused,
        n.password, n.heading, n.children.map(::copy))
    return RawWindow(kind, app, title, root?.let(::copy), focused, bounds, inputUnread, id)
}
