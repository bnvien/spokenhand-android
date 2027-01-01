package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A volume wish is a clear change on any phone, and only what was read back is reported. */
class VolumeLevelTest {
    private fun to(value: String, now: Int, max: Int, min: Int = 0) = VolumeLevel.target(value, now, min, max)

    @Test fun upAndDownAreAFifthOfTheRangeWhateverItsSteps() {
        assertEquals(listOf(8, 13, 90), listOf(to("up", 5, 15), to("up", 8, 25), to("up", 60, 150)))
        assertEquals(listOf(2, 3, 30), listOf(to("down", 5, 15), to("down", 8, 25), to("down", 60, 150)))
        // At least one step, also where a fifth is less than that.
        assertEquals(2, to("+1", 1, 7))
    }

    @Test fun aBitAndALotDiffer() {
        assertEquals(listOf(65, 75, 85), listOf("+10", "up", "+30").map { to(it, 55, 100) })
        assertEquals(listOf(45, 35, 15), listOf("-10%", "down", "-40").map { to(it, 55, 100) })
    }

    @Test fun louderIsNeverTheLoudestAndQuieterNeverSilence() {
        assertEquals(14, to("up", 13, 15)); assertEquals(14, to("+100", 3, 15)); assertEquals(1, to("down", 2, 15)); assertEquals(1, to("-100", 9, 15))
        // From the step next to it there is only that one.
        assertEquals(15, to("up", 14, 15)); assertEquals(0, to("down", 1, 15))
        assertEquals(15, to("up", 15, 15)); assertEquals(0, to("down", 0, 15)); assertEquals(1, to("down", 1, 7, min = 1))
        assertEquals(15, to("max", 3, 15)); assertEquals(0, to("mute", 3, 15)); assertEquals(6, to("40%", 15, 15)); assertEquals(6, to("40", 15, 15))
    }

    @Test fun onlyTheseFormsAreTaken() {
        for (ok in listOf("up", "down", "mute", "max", "0", "100", "40%", "+10", "-5%")) assertTrue(ok, SystemControl.MEDIA_VOLUME.accepts(ok))
        for (bad in listOf("", "101", "+0", "+101", "--5", "40 or so", "loud", "4.5")) assertFalse(bad, SystemControl.MEDIA_VOLUME.accepts(bad))
        assertFalse(SystemControl.FLASHLIGHT.accepts("+10"))
    }

    @Test fun whatAndroidRefusedIsNeverDone() {
        fun said(value: String, before: Int, target: Int, after: Int) = VolumeLevel.outcome("Media volume", value, before, target, after, 15)
        assertEquals(true to "Media volume is now 53% (8 of 15); it was 33%.", said("up", 5, 8, 8))
        assertEquals(true to "Media volume was already at 40% (6 of 15).", said("40", 6, 6, 6))
        for ((done, words) in listOf(said("up", 5, 8, 5), said("up", 5, 8, 6), said("up", 15, 15, 15), said("down", 0, 0, 0), said("mute", 5, 1, 1))) assertFalse(words, done)
        assertTrue(said("up", 15, 15, 15).second, "already at its highest" in said("up", 15, 15, 15).second)
        assertTrue(said("down", 0, 0, 0).second, "already at its lowest" in said("down", 0, 0, 0).second)
    }

    @Test fun thePlannerIsToldWhereTheyStandAndWhichIsAirhandsVoice() {
        val levels = listOf(SystemControl.MEDIA_VOLUME to 40, SystemControl.CALL_VOLUME to 70)
        assertEquals("Volumes now: media_volume 40%, call_volume 70%.", VolumeLevel.line(levels, talking = false))
        assertTrue(VolumeLevel.line(levels, talking = true).endsWith(" Your own voice plays on call_volume now; sound of apps on media_volume."))
        // Beside a quiet call volume, a louder media volume alone would not be heard.
        assertTrue(VolumeLevel.capped(-15f, -15f)); assertFalse(VolumeLevel.capped(-17f, -15f)); assertFalse(VolumeLevel.capped(0f, 0f))
        assertTrue(VolumeLevel.line(levels, talking = true, capped = true).endsWith("so louder apps need both raised."))
        assertFalse("both" in VolumeLevel.line(levels, talking = false, capped = true))
        assertEquals("", VolumeLevel.line(emptyList(), talking = true))
        assertTrue(PlannerLimits.available(true, "Volumes now: x.").endsWith("told. Volumes now: x."))
    }
}
