package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AboutPhoneTest {
    private fun page(vararg nodes: RawNode): ScreenView {
        val root = RawNode("FrameLayout", children = nodes.toList(), bounds = listOf(0,0,1000,1000))
        val window = RawWindow("app", "com.android.settings", "Settings", root, true, root.bounds)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Settings" }).first).view
    }
    private fun text(y: Int, label: String, id: String = "") =
        RawNode("TextView", text = label, id = id, bounds = listOf(40,y,950,y + 50))

    /** What the voice is told of a page by itself, in every size. */
    private fun told(view: ScreenView) = PhoneNow.of(view).let { it.about.orEmpty() + it.brief + it.more.orEmpty() }

    /** Every row is there and can be tapped. The numbers reach the planner and never the voice by itself. */
    @Test fun aboutPhoneShowsItsRowsAndKeepsTheNumbersFromTheVoice() {
        val page = page(text(40, "About phone"),
            text(110, "Phone number (SIM 1)"), text(180, "+1 (202) 555-0142"),
            text(250, "Serial number"), text(320, "RF8X0000977"),
            RawNode("View", clickable = true, bounds = listOf(40,400,950,520),
                children = listOf(text(410,"IMEI (slot 1)"), text(470,"359999999999997"))),
            text(565, "359999999999989", "imei_2"),
            text(650, "Software information"))
        val exported = ScreenJson.view(page)
        for (value in listOf("555-0142", "RF8X0000977", "359999999999997", "359999999999989")) {
            assertTrue(value, value in exported)
            assertFalse(value, value in told(page))
        }
        assertTrue("Software information" in exported && "Software information" in told(page))
        val row = page.items.single { it.tappable }
        assertTrue(row.enabled && "359999999999997" in row.text)
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(page, emptyList(), Decision(Act.Tap(row.ref), "Opening it")))
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(page, emptyList(), Decision(Act.Point(row.ref, "IMEI"), "Here")))
    }

    @Test fun ordinaryNamesStayReadableEvenWhenTheyContainDigits() {
        val labels = listOf("Home5G2024", "WH1000XM4", "AndroidAP7f2c", "Pixel8Pro", "UP1A.231005.007",
            "16", "256 GB", "54.98 GB of 128 GB used", "1 024 000 bytes", "192.0.2.1")
        val page = page(*labels.mapIndexed { index, name -> text(30 + 60 * index, name) }.toTypedArray())
        assertEquals(labels, page.items.map { it.text })
        assertFalse(ScreenReader.hidesImage(Summary(page, emptyList())))
        assertFalse(DeviceIdentifiers.sensitiveTitle(labels.first()))
    }

    @Test fun datesAndTimesAreToldToTheVoiceAndLongNumbersAreNot() {
        val readable = listOf("2026-12-17", "2026-12-05 08:30", "2026-12-17T08:30:15", "08:30", "23:59:59")
        val view = page(*readable.mapIndexed { i, s -> text(30 + 60 * i, s) }.toTypedArray(), text(400, "356938035643809"))
        assertEquals(readable + "356938035643809", view.items.map { it.text })
        assertEquals(readable, view.items.filterNot { it.unspoken }.map { it.text })
        for (s in readable) assertFalse(s, DeviceIdentifiers.sensitiveTitle(s))
        // Digit runs that only look like a date are no date.
        for (s in listOf("2026-12-170", "1202-555-0142", "2026-13-45", "20261217")) assertTrue(s, DeviceIdentifiers.sensitiveTitle(s))
    }

    @Test fun aNumberWhoseCaptionIsScrolledOffIsKeptFromTheVoiceToo() {
        for (value in listOf("356938035643809", "356 938 035 643 809", "202-555-0142", "+1 (202) 555-0142",
            "12:34:56:78:90:AB", "10-2b-FF-a0-00-09")) {
            val view = page(text(20, value), text(170, "Pixel8Pro"))
            assertTrue(value, value in ScreenJson.view(view))
            assertFalse(value, value in told(view))
            assertTrue("Pixel8Pro" in told(view))
            assertFalse(value, ScreenReader.hidesImage(Summary(view, emptyList())))
            assertTrue(DeviceIdentifiers.marks(view, "IMEI").isEmpty())
        }
    }

    @Test fun networkAndSimIdentifiersAreKeptFromTheVoiceWithTheirLabels() {
        for ((label, value) in listOf("Wi-Fi MAC address" to "AA:BB:CC:DD:EE:FF",
            "Bluetooth address" to "11:22:33:44:55:66", "Bluetooth MAC address" to "AA:11:22:33:44:55",
            "ICCID" to "8901000000000000000", "EID" to "88888888888888888888888888888888",
            "MEID (SIM slot 1)" to "A1000012345678")) {
            for (view in listOf(page(text(40,label), text(110,value), text(190,"Pixel8Pro")),
                    page(text(40,"$label · $value"), text(190,"Pixel8Pro")))) {
                assertTrue(label, value in ScreenJson.view(view))
                assertFalse(label, value in told(view))
                assertEquals("Pixel8Pro", view.items.last().text)
                assertFalse(ScreenReader.hidesImage(Summary(view, emptyList())))
            }
        }
    }

    @Test fun hiddenPagesDoNotRepeatIdentifiersThroughWindowTitles() {
        val title = RawWindow("app", "com.android.settings", "IMEI: 359999999999989", null, focused = true)
        assertNull(HiddenWindow.ordinary(title, title.app))
        assertNotNull(HiddenWindow.ordinary(RawWindow("app", title.app, "Software information", null, focused = true), title.app))
    }

    @Test fun softwareInformationStillHasAndroidVersion() {
        val view = page(text(40,"Software information"), text(140,"One UI version"), text(210,"9.0"),
            text(300,"Android version"), text(370,"17"))
        assertEquals(listOf("Software information","One UI version","9.0","Android version","17"), view.items.map { it.text })
    }

    @Test fun aRequestForOneNumberIsPointedAtOnlyWhereItStands() {
        val original = page(text(40,"About phone"), text(100,"Serial number"), text(170,"VERYPRIVATE"),
            text(270,"IMEI2: 359999999999989"), text(340,"+1 (202) 555-0142", "phoneNumber"),
            RawNode("View", clickable = true, id = "serialNumber", text = "A".repeat(110) + "RF8X0000977",
                bounds = listOf(10,450,900,600)))
        for (value in listOf("555-0142", "VERYPRIVATE", "RF8X0000977", "359999999999989"))
            assertFalse(value, value in told(original))
        val mark = DeviceIdentifiers.marks(original, "IMEI 2").single()
        assertTrue(DeviceIdentifiers.marks(original, "IMEI 1").isEmpty())
        assertNull(Pointing.find(mark.item, page(text(270,"Phone number: (202) 555-0142"))))
        assertEquals("phone number", DeviceIdentifiers.requested("What's my phone number?"))
        assertEquals("serial number", DeviceIdentifiers.requested("Show me my phone’s serial number"))
        assertNull(DeviceIdentifiers.requested("Show me Sam's phone number"))
        assertNull(DeviceIdentifiers.requested("What version of Android is this?"))
    }

    @Test fun explicitlyRequestedIdentifierIsPointedOutLocally() {
        val page = page(text(30, "About phone"), text(140,"IMEI (slot 1)"), text(220,"359999999999997"))
        val phone = object : Hands {
            override fun apps() = listOf("Settings")
            override fun observe() = page
            override fun perform(act: Act, view: ScreenView) = error("Only point")
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String) = Decision(Act.GiveUp("Can't see it"), "No result")
        }
        val result = AgentLoop(brain, phone, AccessWindow.agent({ 0L }) { true }).start("What is my IMEI?", "test")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(1, result.points.size)
        assertFalse("359999999999997" in result.summary + result.spoken)
    }
}
