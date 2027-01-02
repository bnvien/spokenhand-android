package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Screen summaries from trees recorded on the signed-out lab (synthetic content only). */
class ScreenReaderTest {
    // Checks the picture code kept for later, behind the switch.
    @get:org.junit.Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val dir = listOf("src/test/resources/screens", "phone/src/test/resources/screens").map(::File).first { it.isDirectory }
    private fun windows(name: String) = ScreenJson.readWindows(File(dir, "$name.windows.json").readText())
    private val labels = mapOf("com.google.android.deskclock" to "Clock", "com.android.settings" to "Settings")
    private fun summary(name: String) = windows(name).let { (w, width, height) ->
        ScreenReader.summarize(w, width, height, { labels[it] ?: it })
    }
    private fun view(name: String) = checkNotNull(summary(name).first).view
    private val names = dir.listFiles()!!.map { it.name }.filter { it.endsWith(".windows.json") }.map { it.removeSuffix(".windows.json") }

    @Test fun nestedIconsKeepTheirOwnBoundsAndHintWithoutInventingWords() {
        val all = listOf(0, 0, 1000, 1000)
        val icon = RawNode("ImageButton", id = "glyph", clickable = true, bounds = listOf(300, 300, 700, 700))
        val held = RawNode("SendButton", hint = "Ghim", longClickable = true, bounds = listOf(700, 300, 900, 700))
        val row = RawNode("View", text = "Ảnh", clickable = true, bounds = all, children = listOf(icon, held,
            RawNode("ImageView", bounds = all), RawNode("Button", clickable = true, enabled = false, bounds = all)))
        val page = RawWindow("app", "test.lab", "Album", row, true, all)
        val read = checkNotNull(ScreenReader.summarize(listOf(page), 1000, 1000, { it }).first)
        assertEquals(listOf(row, icon, held), read.sources)
        val (_, button, longPress) = read.view.items
        assertEquals("glyph", button.id)
        assertEquals(icon.bounds, button.area)
        assertTrue(button.tappable && button.text.isEmpty())
        assertEquals("Ghim", longPress.fullHint)
        assertTrue(longPress.held)
    }

    /** A page or a card that can be pressed as a whole, without a name or an id, tells the planner nothing. What stands in it stays. */
    @Test fun aNamelessCardAroundOthersIsNotListed() {
        val all = listOf(0, 0, 1000, 1000)
        fun read(id: String) = checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", "test.lab", "Map", RawNode("View", id = id, clickable = true, bounds = all,
            children = listOf(RawNode("ImageButton", clickable = true, bounds = listOf(800, 800, 950, 900)))), true, all)), 1000, 1000, { it }).first).view.items.map { it.role }
        assertEquals(listOf("button"), read(""))
        assertEquals(listOf("row", "button"), read("card"))
    }

    /** An icon that took the place of a nameless button during its announcement is another button. */
    @Test fun aFinalTapOnANamelessButtonStaysWithItsId() {
        val all = listOf(0, 0, 1000, 1000)
        fun page(vararg ids: String) = checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", "test.lab", "Chat", RawNode("View", bounds = all,
            children = ids.mapIndexed { i, id -> RawNode("ImageButton", id = id, clickable = true, bounds = listOf(800 - 200 * i, 800, 950 - 200 * i, 900)) }),
            true, all)), 1000, 1000, { it }).first).view
        val before = page("send")
        val tap = Act.Tap(before.items.single { it.id == "send" }.ref)
        fun found(now: ScreenView) = (Hands.locateFinal(tap, before, now) as Act.Tap?)?.let { act -> now.items.single { it.ref == act.ref }.id }
        assertNull(found(page("microphone")))
        assertEquals("send", found(page("microphone", "send")))
    }

    @Test fun everyRecordedScreenIsCompactUniqueAndVisible() {
        assertTrue(names.size >= 12)
        for (name in names) {
            val (summary, reason) = summary(name)
            if (summary == null) { assertNotNull(name, reason); continue }
            val v = summary.view
            assertTrue(name, v.items.size in 1..ScreenReader.MAX_ITEMS)
            assertEquals(name, (1..v.items.size).toList(), v.items.map { it.ref })
            assertEquals(name, v.items.size, v.items.map { listOf(it.role, it.text, it.hint, it.area) }.toSet().size)
            assertTrue(name, v.items.all { it.area.size == 4 && it.area.all { a -> a in 0..1000 } && it.area[0] < it.area[2] })
            assertTrue(name, v.items.all { it.text.length <= if (it.role == "row" || it.role == "text") 450 else 100 })
            assertEquals(v.items.size, summary.sources.size)
        }
    }

    @Test fun recordedSummariesMatchTheSavedViews() {
        val update = System.getenv("AIRHAND_UPDATE_SCREENS") == "1"
        for (name in names) {
            val v = summary(name).first?.view ?: continue
            val file = File(dir, "$name.view.json")
            val json = ScreenJson.view(v)
            if (update) file.writeText(json) else assertEquals(name, file.readText(), json)
            // The window stays on the phone, so the saved view has none. Whether a list has more is not saved either,
            // nor which apps hold an unsaved edit: that never leaves the phone.
            assertEquals(name, v.copy(id = 0, blocks = emptyMap(), cut = emptySet(), beyond = emptyList(), window = "", under = "", front = emptyList(),
                edits = emptySet(), foreign = false, listEntries = emptyMap(),
                items = v.items.map { it.copy(truncated = it.truncated || it.ref in v.cut, rowInfo = null, more = false, viewId = "", overlay = false, descriptionLabel = false, held = false,
                    focused = false, editorClass = "") }), ScreenJson.readView(json).copy(appName = v.appName))
        }
    }


    @Test fun aLongMessageIsWholeAndACutOneSaysSo() {
        fun page(vararg texts: String) = checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", "com.example.chat", "Chat",
            RawNode("FrameLayout", bounds = listOf(0, 0, 1000, 2000), children = texts.mapIndexed { i, text ->
                RawNode("TextView", text = text, bounds = listOf(20, 100 + i * 100, 900, 180 + i * 100)) }), true, listOf(0, 0, 1000, 2000), id = 1)),
            1000, 2000, { "Chat" }).first).view
        val message = "The door code changed. " + "Please read all of this. ".repeat(12) + "Use the side gate."
        val long = "word ".repeat(200).trim()
        val view = page(message, long)
        assertEquals(message, view.items[0].text)
        assertEquals(450, view.items[1].text.length)
        assertEquals(setOf(view.items[1].ref), view.cut)
        val sent = (checkNotNull(EngineJson.read(ScreenJson.view(view)))["items"] as List<*>).map { it as Map<*, *> }
        assertEquals(listOf(null, true), sent.map { it["truncated"] })
        // The local field that stops a final action on a cut field is not touched by a long row.
        assertTrue(view.items.none { it.truncated })
    }

    @Test fun rowsCarryTheirMergedLabels() {
        val settings = view("settings-main")
        assertTrue(settings.items.any { it.role == "row" && it.tappable && it.text == "Network & internet · Mobile, Wi‑Fi, hotspot" })
        val home = view("home-wide")
        val chrome = home.items.single { it.text == "Chrome" }
        assertTrue(chrome.tappable)
        // A description that restates the text is not repeated.
        assertTrue(home.items.none { it.text.contains("Airhand Test · ") && it.text.endsWith("Airhand Test") && it.text.count { c -> c == '·' } > 1 })
    }

    @Test fun aSmallPopupLeavesTheAppVisibleAndAPermissionDialogReplacesIt() {
        val clock = view("clock-alarms")
        assertFalse(clock.dialog)
        assertTrue(clock.items.any { it.text == "Dismiss" } && clock.items.any { it.text.startsWith("Alarms") || it.text == "Alarms" })
        val permission = view("contacts-list")
        assertTrue(permission.dialog)
        assertEquals("com.google.android.permissioncontroller", permission.app)
        assertTrue(permission.items.any { it.text == "Allow" && it.tappable })
    }

    @Test fun anAppScaledDownToTheDisplayShapeIsStillTheAppAndItsConversationRowsOpen() {
        // A Fold's cover display shows an app started on the inner display in compatibility mode: scaled down to
        // the display's own shape and centered, here to three quarters of the display.
        val (recorded, width, height) = windows("messages-inbox")
        fun placed(bounds: List<Int>) = recorded.map { w ->
            if (w.kind != "app") w else RawWindow(w.kind, w.app, w.title, w.root, w.focused, bounds, w.inputUnread, w.id)
        }
        val scaled = checkNotNull(ScreenReader.summarize(placed(listOf(147, 123, 2061, 1717)), width, height, { it }).first).view
        assertFalse(scaled.dialog)
        val row = scaled.items.single { it.role == "row" && it.text.startsWith("AirhandLabSam") }
        val decision = Decision(Act.Tap(row.ref), "Opening the conversation")
        assertEquals(AgentGate.Check.Allow, AgentGate.classify(scaled, emptyList(), decision))
        // One of the display's shape that is pinned to the top is not centered, so it is still a dialog.
        val pinned = checkNotNull(ScreenReader.summarize(placed(listOf(147, 0, 2061, 1594)), width, height, { it }).first).view
        assertTrue(pinned.dialog)
        // A window of the same size in another shape is still a dialog in front of the app.
        val squeezed = checkNotNull(ScreenReader.summarize(placed(listOf(221, 0, 1987, 1840)), width, height, { it }).first).view
        assertTrue(squeezed.dialog)
    }

    @Test fun theCoverDisplayBoundsRecordedOnTheLabReadAsTheApp() {
        // Messages in compatibility mode on the cover display, as logged on the lab: centered below the status bar.
        val (recorded, width, height) = windows("messages-chat-contact-cover")
        val placed = recorded.map { w ->
            if (w.kind != "app") w else RawWindow(w.kind, w.app, w.title, w.root, w.focused, listOf(70, 182, 1010, 2002), w.inputUnread, w.id)
        }
        assertFalse(checkNotNull(ScreenReader.summarize(placed, width, height, { it }).first).view.dialog)
    }

    @Test fun keyboardAndFieldsAreReported() {
        val form = view("contacts-new")
        assertTrue(form.items.any { it.editable && it.role == "field" })
        // Empty outlined fields are named by their hint or inner label, never reported as typed text.
        for (label in listOf("First name", "Last name", "Company", "Notes"))
            assertTrue(label, form.items.any { it.editable && it.hint == label && it.text.isEmpty() })
        assertTrue(form.items.any { it.editable && it.hint == "Phone (Mobile)" && it.text == "+1" })
        val (w, width, height) = windows("contacts-new")
        val typing = ScreenReader.summarize(w + RawWindow("keyboard", "com.google.android.inputmethod.latin", "", null),
            width, height, { it }).first!!.view
        assertTrue(typing.keyboard && !view("contacts-new").keyboard)
    }


    @Test fun aMovedOrChangedTargetIsRefused() {
        val v = view("settings-main")
        val row = v.items.first { it.tappable && it.text.startsWith("Network") }
        assertEquals(row, ScreenReader.match(row, v))
        val moved = v.copy(items = v.items.map { if (it == row) it.copy(area = listOf(it.area[0], it.area[1] + 40, it.area[2], it.area[3] + 40)) else it })
        assertNull(ScreenReader.match(row, moved))
        val renamed = v.copy(items = v.items.map { if (it == row) it.copy(text = "Delete all data") else it })
        assertNull(ScreenReader.match(row, renamed))
        // A field keeps its identity while its own text changes.
        val form = view("contacts-new")
        val field = form.items.first { it.editable }
        assertNotNull(ScreenReader.match(field, form.copy(items = form.items.map { if (it == field) it.copy(text = "Typed") else it })))
    }

    @Test fun signatureNoticesStateButNotRenumbering() {
        val v = view("settings-display")
        assertEquals(ScreenReader.signature(v), ScreenReader.signature(v.copy(id = 99, image = ByteArray(3))))
        val switched = v.copy(items = v.items.map { if (it.checked != null) it.copy(checked = !it.checked!!) else it })
        if (v.items.any { it.checked != null }) assertNotEquals(ScreenReader.signature(v), ScreenReader.signature(switched))
    }
}
