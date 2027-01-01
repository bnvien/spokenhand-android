package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** Lab case wifi-note-open: "Note down the Wi-Fi name" listed no notes app, so the planner rightly said there was none. */
class NoteAppsTest {
    private val view = ScreenView("dev.airhand.lab", "Lab Settings", listOf(ScreenItem(1, "row", "LabNet · Connected")))
    private val installed = listOf("Messages", "Lab Chat", "Keep Notes", "Lab Notes", "Files", "Settings",
        "Photo Editor", "Google News", "Samsung Notes")

    private fun apps(goal: String) = (EngineJson.read(asked(goal, "now", view, emptyList(), installed))!!["apps"]
        as List<*>).map { it as String }

    @Test fun aRequestToNoteSomethingDownListsTheNotesApps() {
        assertEquals(listOf("Keep Notes", "Lab Notes", "Samsung Notes", "Messages", "Settings"), apps("Note down the Wi-Fi name."))
        assertEquals(listOf("Keep Notes", "Lab Notes", "Samsung Notes", "Messages", "Settings"), apps("Add it to my notes"))
    }

    @Test fun aCommonAppIsNotMovedAheadOfTheNamedOneAndOtherWordsListNothing() {
        assertEquals(listOf("Lab Chat", "Messages", "Settings"), apps("In Lab Chat send Sam the message 'Ready'"))
        assertEquals(listOf("Messages", "Settings"), apps("Send a new message with the photo to Ari"))
        // The same word lists other uncommon apps by what they hold.
        assertEquals(listOf("Files", "Messages", "Settings"), apps("Find my file"))
    }
}
