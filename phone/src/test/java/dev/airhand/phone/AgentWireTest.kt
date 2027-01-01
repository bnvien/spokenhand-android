package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AgentWireTest {
    private fun fields(op: String, vararg args: Pair<String, Any>) = mapOf(
        "act" to (mapOf<String, Any>("op" to op) + args), "note" to "Looking", "effect" to "NONE")
    private val defaults = fields("Wait")
    private fun step(op: String, vararg args: Pair<String, Any>) = AgentWire.parse(fields(op, *args))

    @Test fun thePlannerIsAskedForShortStepNotes() {
        val rule = "Keep step.note short, at most 80 characters including spaces."
        assertEquals(1, LineWire.instructions.split(rule).size - 1)
    }

    @Test fun relationshipSearchUsesOrderedDeviceDataOutsideTheInstructions() {
        val tags = "en-US,es-MX"
        val view = ScreenView("home", "Home", emptyList())
        fun context(locales: String) = asked("Call my mom", "now",
            view.copy(systemLocales = locales), emptyList(), emptyList())
        val plain = context("")
        val bilingual = context(tags)
        val data = EngineJson.read(bilingual)!!
        assertEquals(tags, data["system_locales"])
        assertEquals(EngineJson.read(plain), data - "system_locales")
        assertEquals(35, ScreenJson.quote(bilingual).toByteArray().size - ScreenJson.quote(plain).toByteArray().size)
        val rules = LineWire.instructions + Skills.told(Skills.named("contacts")!!)
        assertFalse(tags in rules)
        assertTrue("system_locales" in rules && "single plausible match" in rules)
        assertTrue("call step.note" in rules)
    }

    @Test fun stepNotesKeepTheFullNormalizedTextUpTo120Utf16UnitsAndRejectOverflow() {
        val tap = fields("Tap", "ref" to 1)
        fun decode(note: String) = AgentWire.batch(listOf(tap + ("note" to note)))
        val prefix = "x".repeat(117)
        val limit = "$prefix 😀"
        assertEquals(limit, decode("  $prefix\n  😀  ").note)
        for (invalid in listOf(limit + "x", "x".repeat(121), " \t ", "Open\u202Emenu")) {
            assertThrows(IllegalArgumentException::class.java) { decode(invalid) }
        }
    }

    @Test fun finishCanRequestSilenceAndLegacyResultsAlwaysSpeak() {
        fun finish(vararg extra: Pair<String, Any>) =
            step("Finish", "text" to "Opened", "evidence" to "Menu", *extra).act as Act.Finish
        assertTrue(finish().announce)
        assertFalse(finish("announce" to false).announce)
        assertThrows(IllegalArgumentException::class.java) { finish("announce" to "false") }
    }

    @Test fun theParserReadsEveryOperation() {
        val commit = fields("Tap", "ref" to 1, "recipient" to "Pat", "message" to "Hello")
        val parsed = AgentWire.parse(commit + ("effect" to "COMMIT"))
        assertEquals("Pat", parsed.recipient)
        assertEquals("Hello", parsed.message)
        assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(commit) }
        assertThrows(IllegalArgumentException::class.java) {
            AgentWire.parse(fields("Tap", "ref" to 1, "recipient" to "Pat") + ("effect" to "COMMIT"))
        }
        assertEquals(Act.Zoom(ZoomDirection.OUT), step("Zoom", "direction" to "OUT").act)
        assertEquals(Act.Copy(2, "Gate", "C4"), step("Copy", "ref" to 2, "from" to "Gate", "to" to "C4").act)
        assertEquals(Act.Place(3, Alignment.CENTER), step("Place", "ref" to 3, "alignment" to "CENTER").act)
        assertEquals(Act.ScrollBy(Direction.UP, 40), step("ScrollBy", "direction" to "UP", "percent" to 40).act)
        assertEquals(Cite("f2", true), step("Tap", "ref" to 1, "fact" to "f2", "text_message" to true).cite)
        assertEquals(Act.Ask("Who is your wife?", "wife"), step("Ask", "text" to "Who is your wife?", "relation" to "wife").act)
        assertEquals(Act.Point(3, "Looking"), step("Point", "ref" to 3).act)
        assertEquals(Act.OpenApp("Clock"), step("OpenApp", "text" to "Clock").act)
        assertEquals(Act.OpenSettings(SettingsPage.STORAGE), step("OpenSettings", "page" to "storage").act)
        assertEquals(Act.Tap(1), step("Tap", "ref" to 1).act)
        assertEquals(Act.LongPress(2), step("LongPress", "ref" to 2).act)
        assertEquals(Act.TapAt(0, 1000), step("TapAt", "x" to 0, "y" to 1000).act)
        assertEquals(Act.Type(3, "tea", true), step("Type", "ref" to 3, "text" to "tea", "submit" to true).act)
        assertEquals(Act.Scroll(null, Direction.DOWN), step("Scroll", "ref" to -1, "direction" to "DOWN").act)
        assertEquals(Act.Back, step("Back").act)
        assertEquals(Act.Home, step("Home").act)
        assertEquals(Act.Wait, step("Wait").act)
        assertEquals(Act.Ask("When?"), step("Ask", "text" to "When?").act)
        assertEquals(Act.Finish("Set", "Alarm set"), step("Finish", "text" to "Set", "evidence" to "Alarm set").act)
        assertEquals(Act.GiveUp("Blocked"), step("GiveUp", "text" to "Blocked").act)
        assertEquals(Effect.COMMIT, AgentWire.parse(fields("Tap", "ref" to 1) + ("effect" to "COMMIT")).effect)
    }

    @Test fun onlyASingleNonFinalZoomWithAKnownDirectionIsAccepted() {
        val zoom = fields("Zoom", "direction" to "IN")
        assertEquals(Act.Zoom(ZoomDirection.IN), AgentWire.batch(listOf(zoom)).act)
        for (bad in listOf(fields("Zoom", "direction" to "LEFT"), fields("Zoom", "direction" to "IN", "x" to 0),
            fields("Zoom"), zoom + ("effect" to "COMMIT"), zoom + ("effect" to "CHANGE")))
            assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(bad) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(zoom, zoom)) }
        assertThrows(IllegalArgumentException::class.java) {
            AgentWire.batch(listOf(zoom, fields("Finish", "text" to "Done", "evidence" to "Zoomed")))
        }
    }

    @Test fun doubleTapAndLock() {
        assertEquals(Act.Tap(3, double = true), step("DoubleTap", "ref" to 3).act)
        assertEquals(Act.Lock, step("Lock").act)
        val lock = fields("Lock")
        assertEquals(Act.Lock, AgentWire.batch(listOf(lock)).act)
        // Nothing can be read after a lock: an answer after it is dropped, and the lock runs alone.
        val withAnswer = AgentWire.batch(listOf(lock, fields("Finish", "text" to "Locked", "evidence" to "Locked")))
        assertEquals(Act.Lock, withAnswer.act)
        assertEquals(emptyList<Decision>(), withAnswer.following)
        assertEquals(Effect.NONE, AgentWire.batch(listOf(lock + ("effect" to "CHANGE"))).effect)
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(fields("Home"), lock)) }
    }

    @Test fun atMostFourActionsAndNoFinalOrNestedPlans() {
        val tap = fields("Tap", "ref" to 4)
        val type = fields("Type", "ref" to 4, "text" to "line\ntwo", "submit" to false)
        assertEquals(3, AgentWire.batch(listOf(tap, type, tap, type)).following.size)
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(List(5) { tap }) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(tap, defaults)) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(tap, tap + ("effect" to "COMMIT"))) }
        val point = fields("TapAt", "x" to 200, "y" to 350)
        assertEquals(Act.TapAt(200, 350), AgentWire.batch(listOf(point, point)).following.single().act)
        val nested = AgentWire.batch(listOf(tap, type))
        assertThrows(IllegalArgumentException::class.java) { nested.copy(following = listOf(nested)) }
        // Navigation and unsent drafts may carry a final answer.
        val answer = fields("Finish", "text" to "Drafted", "evidence" to "line")
        assertEquals(Act.Finish("Drafted", "line"), AgentWire.batch(listOf(tap, type, answer)).following.last().act)
        assertEquals(Act.Finish("Drafted", "line"), AgentWire.batch(listOf(tap, answer)).following.single().act)
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(type, answer, tap)) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(type + ("submit" to true), answer)) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(type + ("effect" to "CHANGE"), answer)) }
        assertThrows(IllegalArgumentException::class.java) { AgentWire.batch(listOf(type, answer + ("effect" to "COMMIT"))) }
    }

    @Test fun rejectMixedOrMalformedStepsBeforeActing() {
        listOf(defaults - "note", defaults + ("ref" to "-1"), defaults + ("submit" to 1),
            defaults + ("then" to "Tap"), defaults + ("effect" to "ALLOW"), defaults + ("note" to "\n"),
            fields("Tap"), fields("Tap", "ref" to 1, "text" to "extra"), fields("Wait", "x" to 1),
            fields("OpenApp", "text" to ""), fields("Scroll", "direction" to "UP"), fields("Wait", "evidence" to "abc"),
            fields("RunShell"), fields("Type", "ref" to 1), fields("Tap", "ref" to 1.0),
            fields("TapAt", "x" to -5, "y" to 1), fields("Tap", "ref" to Long.MAX_VALUE),
            fields("Finish", "text" to "Saved")
        ).forEach { fields -> assertThrows(IllegalArgumentException::class.java) { AgentWire.parse(fields) } }
    }

    @Test fun appListContainsOnlyCommonOrExplicitlyRequestedNames() {
        val apps = listOf("Health", "Health Vault", "Private Bank", "Clock", "Maps", "Chat", "Club")
        val request = asked("Open private bank. Find healthy breakfast at Clubhouse.", "now",
            ScreenView("home", "Home", emptyList()), emptyList(), apps)
        val parsed = ScreenJson.parse(request) as Map<*, *>
        assertEquals(listOf("Private Bank", "Clock", "Maps"), parsed["apps"])
    }

    @Test fun cloudAndLocalEnginesExposeTheirOwnData() {
        val sol = OpenAiProfile.info("openai-sol-low")
        assertTrue(sol.needsKey)
        val local = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        assertTrue(local.onPhone && local.sends.isEmpty())
        assertThrows(NoSuchElementException::class.java) { OpenAiProfile.info("unknown") }
    }
}
