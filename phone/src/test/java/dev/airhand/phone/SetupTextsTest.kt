package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Setup explains itself: one list of permissions, the names the owner reads, and settings that keep what was chosen before. */
class SetupTextsTest {
    private val setup = AppSource.text("SettingsActivity")

    @Test fun thePageAndTheCountGoThroughOneList() {
        assertTrue("for (grant in Grant.entries) when (grant) {" in AppSource.body(setup, "LinearLayout.permissions"))
        assertEquals(10, Grant.entries.size)
        assertEquals("Camera stands below Microphone", Grant.MICROPHONE.ordinal + 1, Grant.CAMERA.ordinal)
        assertEquals(Grant.entries.size, Grant.entries.map { it.title }.distinct().size)
        // Read notifications counts only if it is on and Android allows it.
        assertTrue("Grant.READ_NOTIFICATIONS -> NoticeReader.switchedOn(this) && NoticeReader.granted(this)" in AppSource.text("Missing"))
    }

    /** The power button has a card of its own in Calls, and nothing of it is left in Permissions. */
    @Test fun thePowerButtonIsSetUpInCalls() {
        val calls = AppSource.body(setup, "LinearLayout.callsPage")
        val order = listOf("assistantName()", "languages()", "powerButton()", "heading(\"What you hear and see\")")
        assertEquals(order, order.filter { it in calls }.sortedBy { calls.indexOf(it) })
        assertTrue(Grant.entries.none { "assistant" in it.title.lowercase() })
        assertTrue("settings(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))" in AppSource.body(setup, "LinearLayout.powerButton"))
        // Looked up each time the page comes back, not only when it is built.
        assertTrue("AssistantService.selected(this)" in AppSource.body(setup, "refresh"))
    }

    /** The language has a card of its own there too. What is said about it stands in the card, and the phone is asked about the download only while the page is open. */
    @Test fun theLanguageIsChosenInCalls() {
        val card = AppSource.body(setup, "LinearLayout.languages")
        val order = listOf("heading(\"Language\")", "What you and your assistant speak.", "dropdown(\"Language\"", "note = notice()", "packLine = notice()", "packButton = action(\"Download\"", "Your phone isn’t set to English.", "addView(below")
        assertEquals(order, order.filter { it in card }.sortedBy { card.indexOf(it) })
        assertTrue("note.tell(\"End the call to change the language.\")" in card && "status" !in card)
        assertEquals("Once when the page comes, once for another choice", 2, setup.split("pack.look()").size - 1)
        assertTrue("pack.look()" in AppSource.body(setup, "refresh").substringAfter("Page.CALLS ->").substringBefore("Page.PERMISSIONS ->"))
        assertTrue("pack.close()" in AppSource.body(setup, "fill") && "pack.close()" in AppSource.body(setup, "onPause"))
        assertFalse("LANGUAGE" in setup.substringAfter("enum class Page").substringBefore("}"))
    }

    /** Whatever is written between quotes in the app that ships, but for the names on the disk, which stay. */
    @Test fun theOldNamesAreGoneFromWhatTheOwnerReads() {
        val old = Regex("Preferences\\b|[Rr]ecordings|Record sessions|[Dd]iagnostic copies|Voice replies|Updates during a task|Session length|Setup(?: ›|,) Chat|(?:next|this|the) session\\b.*(?:change|ends in)|changes next session|Save API keys")
        val disk = setOf("airhand.recordings.v1", "recordings", "airhand-recordings-")
        val found = AppSource.shipped.flatMap { file ->
            file.readLines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") || it.trimStart().startsWith("/*") }
                .flatMap { line -> Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(line.substringBefore(" // ")).map { it.groupValues[1] } }
                .filter { it !in disk && old.containsMatchIn(it) }.map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), found)
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        assertFalse(old.containsMatchIn(strings))
    }

    /** The switches show the owner's choice of before, two of them stored as the opposite. */
    @Test fun theSwitchesKeepWhatWasStored() {
        for (line in listOf("setting(\"Spoken answers\", null, !phone.muteVoice) { phone.muteVoice = !it; follow() }",
            // The switch that comes on by itself never overwrites the owner's own choice.
            "setting(\"Captions\", null, phone.showsCaptions) { if (!phone.muteVoice) phone.captions = it }",
            "setting(\"Keep the icon after a call\", null, !phone.hideOrbAfterCall) { phone.hideOrbAfterCall = !it }",
            "setting(\"Microphone button\", null, phone.showMuteButton) { phone.showMuteButton = it }",
            "setting(\"Camera button\", null, phone.showCameraButton) { phone.showCameraButton = it }",
            "setting(\"Keep logs\", R.drawable.setup_record, phone.recordSessions) {")) assertTrue(line, line in setup)
        val app = AppSource.text("PhoneApp")
        for (key in listOf("record_sessions", "diagnostic_copies_until", "diagnostic_files_since", "diagnostic_files_until", "diagnostic_files_earlier", "session_cap_minutes"))
            assertTrue(key, "\"$key\"" in app)
    }

    @Test fun callsStandsBelowAiModelsAndLogsIsTheLast() {
        val home = AppSource.body(setup, "LinearLayout.home")
        val order = listOf("Page.ASSISTANT", "Page.CALLS", "Page.MEMORY", "Page.HISTORY", "SkillsActivity.TITLE", "InstructionsActivity.TITLE", "\"Shortcuts\"", "Page.PERMISSIONS", "DataActivity.TITLE", "Page.RECORDINGS")
        assertEquals(order, order.sortedBy { home.indexOf(it) })
        assertTrue(order.all { it in home })
        assertTrue("keysSummary = entry(Page.ASSISTANT)" in home && "permissionsSummary = entry(Page.PERMISSIONS)" in home)
        // Below a name stands only what needs a look: no "On", no counts.
        for (quiet in listOf("entry(Page.MEMORY)", "InstructionsActivity.TITLE, null", "\"Shortcuts\", null", "entry(Page.RECORDINGS)")) assertTrue(quiet, quiet in home)
    }

    /** First steps: the keys come first, what is missing says so in words and in red, and one key can be saved without the other. */
    @Test fun whatIsMissingShowsAtOnce() {
        assertTrue("Page.ASSISTANT -> { addView(keyCard(), -1, -2); gap(12); subscriptionCards(); assistantPage() }" in setup)
        val card = setup.substringAfter("private fun keyCard()").substringBefore("private fun ready()")
        val order = listOf("heading(\"API keys\")", "subheading(slot.provider)", "label(KeyState.MISSING.word, 14, red, bold = true)", "action(\"Remove\"", "action(\"Add\"", "KeyState.SAVED.word", "KeyState.OPTIONAL.word", "action(\"Save on this phone\"")
        assertEquals(order, order.filter { it in card }.sortedBy { card.indexOf(it) })
        assertEquals(listOf("Saved", "Missing", "Optional"), KeyState.entries.map { it.word })
        assertTrue("One path for every key", "for (slot in KeySlot.keys) {" in card && "missing.stands(slot, fields.store.configured)" in card)
        assertTrue("save.visibility = if (providers.values.none { it.asked.visibility == View.VISIBLE }) View.GONE else View.VISIBLE" in card)
        assertTrue("the question before removing stays", "confirm(\"Remove the saved key for" in setup)
        assertTrue("if (grant.needed && !allowed(grant)) line.missing(\"Needed · " in setup)
        assertTrue("val valid = if (value.isEmpty()) some || " in setup)
    }
}
