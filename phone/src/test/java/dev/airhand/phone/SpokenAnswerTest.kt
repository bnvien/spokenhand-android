package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class SpokenAnswerTest {
    @Test fun aShortAnswerIsSaidAsShown() {
        assertEquals("You have two alarms, both off.", SpokenAnswer.words("You have two alarms, both off."))
        assertEquals("Your next alarm is at 8:30 AM.", SpokenAnswer.words("Your next alarm is at 8:30 AM."))
    }

    @Test fun signsUnitsAndSymbolsAreReadAsMeant() {
        assertEquals("It is minus 4 degrees in Oslo.", SpokenAnswer.words("It is -4 degrees in Oslo."))
        assertEquals("It is minus 4 degrees Celsius.", SpokenAnswer.words("It is \u22124°C."))
        assertEquals("High of 72 degrees Fahrenheit, low of minus 3 degrees.", SpokenAnswer.words("High of 72°F, low of -3°."))
        assertEquals("Battery is at 45 percent.", SpokenAnswer.words("Battery is at 45%."))
        assertEquals("The time zone is GMT plus 2.", SpokenAnswer.words("The time zone is GMT +2."))
        assertEquals("12.5 gigabytes of 128 gigabytes used.", SpokenAnswer.words("12.5 GB of 128 GB used."))
        assertEquals("Wind 15 kilometers per hour, 3-5 days.", SpokenAnswer.words("Wind 15 km/h, 3-5 days."))
        assertEquals("It is minus 4 degrees Celsius.", SpokenAnswer.words("It is -4 °C."))
        // Hyphens in words, dates and times stay as shown.
        assertEquals("A well-known café opens 2026-12-16 at 8:30 a.m.", SpokenAnswer.words("A well-known café opens 2026-12-16 at 8:30 a.m."))
    }

    @Test fun anExpressionOrNumberIsNeverChangedOrCut() {
        // An expression, a phone number and a range keep every sign as shown.
        assertEquals("Then 4−2=2.", SpokenAnswer.words("Then 4−2=2."))
        assertEquals("Call 202-555 0142.", SpokenAnswer.words("Call 202-555 0142."))
        assertEquals("Lows of -4–-1°C.", SpokenAnswer.words("Lows of -4–-1°C."))
        assertEquals("Pay $18.50 for 1/2 a box at 8:30 AM.", SpokenAnswer.words("Pay $18.50 for 1/2 a box at 8:30 AM."))
        // At the length limit a grouped number goes whole, never as its first part.
        val long = "Call " + "the front desk ".repeat(14) + "on 202 555 0142 today."
        val said = checkNotNull(SpokenAnswer.words(long))
        assertFalse(said, "202" in said || "555" in said)
        assertTrue(said.endsWith(SpokenAnswer.REST))
    }

    @Test fun aLongAnswerKeepsTwoSentencesAndPointsToTheScreen() {
        val answer = "You have three alarms. The 6:30 AM alarm is on. The 7:00 AM and 8:30 AM alarms are off."
        assertEquals("You have three alarms. The 6:30 AM alarm is on. The rest is on screen.", SpokenAnswer.words(answer))
        // a.m. and a decimal point do not end a sentence.
        assertEquals(listOf("Leave at 8 a.m. Tuesday for the 3.5 km walk.", "Bring water."),
            SpokenAnswer.sentences("Leave at 8 a.m. Tuesday for the 3.5 km walk. Bring water."))
        val long = "Gate C4 " + "and more words ".repeat(30) + "end."
        val said = checkNotNull(SpokenAnswer.words(long))
        assertTrue(said.endsWith(SpokenAnswer.REST))
        assertTrue(said.length < 260)
    }

    @Test fun nothingUnsafeOrEmptyIsSaid() {
        assertNull(SpokenAnswer.words("  "))
        assertNull(SpokenAnswer.words("Done\u202Eevil"))
    }
}
