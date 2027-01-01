package dev.airhand.phone

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Writes the exact step text of a measurement (a script that is not in this repository). Runs only when asked. */
class TranscriptMeasureFixture {
    @Test fun writeStepTexts() {
        val target = System.getenv("AIRHAND_TRANSCRIPT_FIXTURE")
        assumeTrue(target != null)
        val apps = listOf("Calendar", "Chrome", "Clock", "Contacts", "Files", "Gmail", "Maps", "Messages", "Phone",
            "Photos", "Settings", "YouTube")
        val home = ScreenView("com.google.android.apps.nexuslauncher", "Home", listOf(
            ScreenItem(1, "button", "Maps", area = listOf(60, 1500, 260, 1700)),
            ScreenItem(2, "button", "Chrome", area = listOf(300, 1500, 500, 1700)),
            ScreenItem(3, "button", "Messages", area = listOf(540, 1500, 740, 1700)),
            ScreenItem(4, "button", "Calendar", area = listOf(780, 1500, 980, 1700)),
            ScreenItem(5, "field", "Search", area = listOf(60, 1800, 1020, 1900))), id = 1)
        val now = "2026-12-21T09:00:00+07:00"
        val goals = listOf("Show it on the map", "Find a quiet cafe near there", "What time does it open?")
        val texts = goals.associateWith { goal -> asked(goal, now, home, emptyList(), apps) }
        File(target).writeText(EngineJson.write(mapOf("now" to now, "steps" to texts, "template" to liveTemplate())))
    }
}
