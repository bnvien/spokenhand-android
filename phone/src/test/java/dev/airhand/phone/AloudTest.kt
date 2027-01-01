package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AloudTest {
    @Test fun resultsAreSpokenOnlyWhenAskedAndNoScreenReaderReadsThem() {
        assertTrue(Aloud.speak(setting = true, screenReader = false))
        assertFalse(Aloud.speak(setting = true, screenReader = true))
        assertFalse(Aloud.speak(setting = false, screenReader = false))
        assertFalse(Aloud.speak(setting = false, screenReader = true))
    }

    @Test fun everyPlaceThatSpeaksAResultAsksAloud() {
        // By construction: Airhand's own voice checks speaksAloud, never the bare "Spoken answers" setting.
        assertEquals(emptyList<String>(), AppSource.where(Regex("""if \(!?phone\.spoken\b|enabled get\(\) = phone\.spoken""")))
        // Where the preference lives it has no "phone." in front. Elsewhere "spoken" alone is some other value.
        assertFalse(Regex("""if \(!?spoken\b""").containsMatchIn(AppSource.text("PhoneApp")))
        AppSource.once("getBoolean(\"spoken\", false)")
        AppSource.once("if (speaksAloud) speech.speak(kind)")
    }
}
