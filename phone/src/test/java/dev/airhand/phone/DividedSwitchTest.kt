package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class DividedSwitchTest {
    private val conn = OneUi.view("oneui-connections")
    private fun switch(name: String) = conn.items.single { it.role == "switch" && it.text == name }

    @Test fun anUnlabeledSwitchBesideItsRowTakesTheRowTitleAndState() {
        assertEquals(true, switch("Wi-Fi").checked)
        assertEquals(false, switch("Bluetooth").checked)
        assertTrue(switch("Bluetooth").tappable)
        // The row still opens the page.
        assertNull(conn.items.single { it.role == "row" && it.text == "Bluetooth" }.checked)
        // Plain switch rows are unchanged.
        assertEquals(false, conn.items.single { it.text == "Flight mode" }.checked)
        assertEquals(false, OneUi.view("oneui-hotspot").items.single { it.role == "switch" && it.text == "Mobile Hotspot" }.checked)
    }

    @Test fun aToggleUsesTheSwitchWithItsOwnChecksAndPointingMarksTheSwitch() {
        val toggle = Decision(Act.Tap(switch("Bluetooth").ref), "Turning on", Effect.CHANGE)
        // The separate NFC preference is not part of the Bluetooth request.
        val check = AgentGate.classify(conn, listOf("Settings"), toggle)
        assertEquals(AgentGate.Check.Allow, check)
        assertFalse(AgentGate.early(conn, listOf("Settings"), toggle.copy(effect = Effect.NONE)))
        val mark = Decision(Act.Point(switch("Bluetooth").ref, "Bluetooth"), "Bluetooth")
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(conn, listOf("Settings"), mark))
        assertTrue(switch("Bluetooth").area[0] > 800)
    }

    // A further case.
    @Test fun oneUiSwitchAndCheckedRowIgnoreAnUnrelatedPlainNfcSummary() {
        val nfc = listOf(ScreenItem(5, "text", "NFC and contactless payments"),
            ScreenItem(6, "text", "Make mobile payments, share data"))
        for (item in listOf(ScreenItem(1, "switch", "Bluetooth", tappable = true, checked = false),
                ScreenItem(1, "row", "Bluetooth · Off", tappable = true, checked = false))) {
            val view = ScreenView("com.android.settings", "Settings", listOf(item, ScreenItem(2, "heading", "Connections")) + nfc)
            val toggle = Decision(Act.Tap(1), "Turning on", Effect.CHANGE)
            assertEquals(AgentGate.Check.Allow, AgentGate.classify(view, emptyList(), toggle))
        }
    }

    private fun window(vararg nodes:RawNode) = RawWindow("app","com.android.settings","Settings",RawNode("android.widget.LinearLayout",children=nodes.toList(),bounds=listOf(0,0,1000,1800)),true)
    @Test fun splitSwitch(){
        val upper=RawNode("android.widget.TextView",id="android:id/title",text="Wi-Fi",bounds=listOf(10,30,750,150))
        val lower=RawNode("android.widget.TextView",id="android:id/title",text="Bluetooth",bounds=listOf(10,170,750,290))
        val toggle=RawNode("android.widget.Switch",clickable=true,checkable=true,bounds=listOf(790,170,980,290))
        val screen=OneUi.view("oneui-connections",listOf(window(upper,lower,toggle)))
        assertFalse(screen.items.toString(),screen.items.any{it.role=="switch" && it.text=="Wi-Fi"})
    }

    // Another one.
    @Test fun nestedTwoRows(){
        val upper=RawNode("android.widget.TextView",id="android:id/title",text="Wi-Fi",bounds=listOf(10,30,750,150))
        val lower=RawNode("android.widget.TextView",id="android:id/title",text="Bluetooth",bounds=listOf(10,170,750,290))
        val labels=RawNode("android.widget.LinearLayout",children=listOf(upper,lower),bounds=listOf(10,30,750,290))
        val toggle=RawNode("android.widget.Switch",clickable=true,checkable=true,bounds=listOf(790,100,980,220))
        val screen=OneUi.view("oneui-connections",listOf(window(labels,toggle)))
        assertFalse(screen.items.toString(),screen.items.any{it.role=="switch"})
    }

    @Test fun twoRowsLevelWithTheSwitchLeaveItUnlabelled() {
        val upper=RawNode("android.widget.TextView",text="Wi-Fi",bounds=listOf(10,30,750,150))
        val lower=RawNode("android.widget.TextView",text="Bluetooth",bounds=listOf(10,170,750,290))
        val toggle=RawNode("android.widget.Switch",clickable=true,checkable=true,bounds=listOf(790,100,980,220))
        val screen=OneUi.view("oneui-connections",listOf(window(upper,lower,toggle)))
        assertFalse(screen.items.toString(),screen.items.any{it.role=="switch"})
    }

}
