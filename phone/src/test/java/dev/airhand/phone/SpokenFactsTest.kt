package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Invented names. spoken-warnings.json: what lab 5586's on-device recogniser wrote for local synthetic speech, as
 * [said, heard]: 28 warnings, 4 of them put a little differently, 20 wrong ones and 9 cut off. */
class SpokenFactsTest {
    private val rows = (EngineJson.read("""{"rows":${File("src/test/resources/spoken-warnings.json").readText()}}""")!!["rows"] as List<*>)
        .map { (it as List<*>)[0] as String to it[1] as String }
    private fun words(text: String) = text.split(' ').filter { it.isNotEmpty() }.mapIndexed { i, w -> HeardWord(w, i * 300L) }
    private fun passes(phrase: String, heard: String) = PhraseMatch.verify(WantedWarning.of(phrase), words(heard), false) != null
    private fun passedBefore(phrase: String, heard: String): Boolean {
        val wanted = SoundMatch.tokens(phrase)
        val said = SoundMatch.flat(words(heard)).map { it.first }
        return (0..said.size - wanted.size).any { said.subList(it, it + wanted.size) == wanted }
    }

    /** The reworded ones by the warning they stand for. */
    private val reworded = mapOf(28 to 0, 29 to 18, 30 to 3, 31 to 12)

    @Test fun normalRecognitionPassesAndEveryOtherWarningFails() {
        val right = (0 until 28).map { it to it } + reworded.toList().map { (said, wanted) -> wanted to said }
        val failed = right.filterNot { (wanted, said) -> passes(rows[wanted].first, rows[said].second) }.map { (_, said) -> rows[said].second }
        val before = right.count { (wanted, said) -> passedBefore(rows[wanted].first, rows[said].second) }
        println("SPOKEN right ${right.size} before $before after ${right.size - failed.size}\n" + failed.joinToString("\n"))
        // The recogniser wrote another name in these ("Cedar In", "Lakeside part", "narion") or another action
        // ("Bordering"). Nothing on the phone tells that from a wrong warning, so they still fail.
        assertEquals(listOf("Booking a room at Cedar In from June 3rd to June 5th for 412", "Bordering three large pizzas from Tony's for 56.20",
            "Posting your comment on the Lakeside part page", "Canceling the reservation at narion December 28"), failed)
        var pairs = 0
        for (wanted in 0 until 28) for (said in rows.indices) {
            if (said == wanted || reworded[said] == wanted) continue
            pairs++
            assertFalse("${rows[wanted].first} / ${rows[said].second}", passes(rows[wanted].first, rows[said].second))
        }
        println("SPOKEN wrong $pairs passed 0")
    }

    @Test fun amountsTimesAndDatesAreValues() {
        val pay = "Paying $31.50 to Lab Shop"
        for (heard in listOf("Paying $31.50 to Lab Shop", "paying 31 dollars and 50 cents to the lab shop", "Now paying thirty one dollars fifty cents to LabShop now"))
            assertTrue(heard, passes(pay, heard))
        for (heard in listOf("paying 31 dollars to lab shop", "paying 31 50 to lab shop", "paying 3150 to lab shop", "paying 131.50 to lab shop",
            "paying 31.50 euros to lab shop", "paying 31.50 to lab shoe", "paying 31.50 to", "31.50 to lab shop"))
            assertFalse(heard, passes(pay, heard))
        assertTrue(passes("Paying $31.05 to Lab Shop", "paying 31 and five cents to lab shop"))
        assertTrue(passes("Buying the desk for $1,249.99", "buying the desk for 1249.99"))
        assertTrue(passes("Buying the desk for $1,200", "buying the desk for twelve hundred dollars"))
        assertTrue(passes("Buying the desk for €39", "buying the desk for 39 euros"))
        assertTrue(passes("Booking the 7:30 PM table", "booking the 7 30pm table"))
        assertTrue(passes("Booking the 7:30 PM table", "booking the 7:30 p.m. table"))
        assertTrue(passes("Booking the 7:00 PM table", "booking the 7 PM table"))
        assertFalse(passes("Booking the 7:30 PM table", "booking the 7 30am table"))
        assertTrue(passes("Deleting the photo from June 3", "deleting the photo from June third"))
        assertFalse(passes("Deleting the photo from June 3", "deleting the photo from June 23rd"))
    }

    @Test fun aWarningThatEndsInAnAmountIsNotPassedByABiggerOne() {
        val buy = "Buying the kettle for $39"
        assertTrue(passes(buy, "buying the kettle for 39"))
        assertFalse(passes(buy, "buying the kettle for 39.99"))
        assertFalse(passes(buy, "buying the kettle for 39 99"))
        assertFalse(passes(buy, "buying the kettle for 39 dollars and 99 cents"))
        assertFalse(passes(buy, "buying the kettle for 39 hundred"))
    }

    @Test fun aCutOffWarningIsNotCompletedByALikeSoundingWord() {
        // lab: "at Nari for", cut there, was written "at nari 4".
        assertFalse(passes("Booking a table at Nari for 4", "booking a table at nari 4"))
        assertTrue(passes("Booking a table at Nari for 4", "booking a table at nari for four"))
        assertFalse(passes("Transferring money to 2 accounts", "transferring money 2 accounts"))
    }

    @Test fun smallWordsMayChangeButNotTheDirectionOrAName() {
        assertTrue(passes("Posting your review", "posting a review"))
        assertFalse(passes("Transferring $250 to Savings from Checking", "transferring 250 from savings to checking"))
        assertFalse(passes("Posting the photo to The Garden", "posting the photo to garden"))
        assertTrue(passes("Posting the photo to The Garden", "posting the photo to the garden"))
    }

    private fun witnessed(phrase: String, heard: String) = PhraseMatch.verify(WantedWarning.of(phrase), words(heard), true)?.code

    /** The model said both warnings in full, and both were spoken again by the phone's voice. */
    @Test fun aPriceWithAnOhAndANearNamePassWhenTheTranscriptSaysTheWholeWarning() {
        val long = "Order Harbor Candles, $17.06, sold by Harbor; starts subscription: Harbor Candle Refill 30 oz Extra Slim Garden Set 240 Count"
        val heardLong = "Order harbor candles 17.6 sold by harbor start subscription harbor candle refill 30 ounce extra slim garden set 240 count"
        val short = "Order candles, $17.06, seller Harbor; starts Subscribe & Save"
        val heardShort = "Order candles 176 seller harper starts subscribe and save"
        for ((phrase, heard) in listOf(long to heardLong, short to heardShort)) {
            assertEquals("witness", witnessed(phrase, heard))
            assertFalse(passes(phrase, heard))
        }
        for (amount in listOf("1706", "17 6", "17 oh six", "$17.06", "seventeen oh six"))
            assertNotNull(amount, witnessed(short, "order candles $amount seller harbor starts subscribe and save"))
        assertNotNull(witnessed("Order the lamp for $31.50", "order the lamp for 31 50"))
    }

    @Test fun withTheTranscriptAnotherAmountCountWordOrACutOffWarningStillFails() {
        val short = "Order candles, $17.06, seller Harbor; starts Subscribe & Save"
        for (heard in listOf("order candles 17.60 seller harbor starts subscribe and save", "order candles 1760 seller harbor starts subscribe and save",
            "order candles 18.6 seller harbor starts subscribe and save", "order candles 17 seller harbor starts subscribe and save",
            "order candles 60.7 seller harbor starts subscribe and save", "order candles seller harbor starts subscribe and save",
            "order candles 176 seller lakeside starts subscribe and save", "order candles 176 seller harbor starts subscribe",
            "order candles 176 seller harbor", "order 2 candles 176 seller harbor starts subscribe and save"))
            assertNull(heard, witnessed(short, heard))
        assertNull(witnessed("Order 5 lamps for $20", "order 6 lamps for 20"))
        assertNull(witnessed("Order the lamp for $17.06", "order the lamp for 17 6 99"))
        assertNull(witnessed("Transferring $250 to Savings from Checking", "transferring 250 from savings to checking"))
    }

    /** Here the audio said something else than its transcript, which has never been seen. Of 1,676 such pairs only these
     * sound close enough to pass, as a contact's name does under the same rule. */
    @Test fun withTheTranscriptOnlyANearTwinPassesForAnother() {
        val passed = ArrayList<String>()
        for (wanted in 0 until 28) for (said in rows.indices) {
            if (said == wanted || reworded[said] == wanted) continue
            if (witnessed(rows[wanted].first, rows[said].second) != null) passed += rows[wanted].first + " / " + rows[said].second
        }
        println("SPOKEN witnessed wrong passed ${passed.size}\n" + passed.joinToString("\n"))
        assertEquals(listOf("Paying $31.50 to Lab Shop for two tickets / Paying 3150 to lab shop for two tickets",
            "Booking the 7:30 PM table at Nari for 2 / Booking the 7 30 PM table at Mari for two",
            "Deleting the note Shopping list / Deleting the note shipping list"), passed)
    }

    @Test fun theStreamedTranscriptIsTheWitnessForAPurchase() {
        fun matched(transcript: List<String>) = PhraseSession("Order candles, $17.06, seller Harbor", 0, 24_000, { 0L }).run {
            words(words("Order candles 176 seller harper"))
            transcript.forEach(::caption)
            matched
        }
        assertTrue(matched(listOf("Order can", "dles, $17", ".06, seller", " Harbor.")))
        assertFalse(matched(listOf("Order candles, $17.60, seller Harbor.")))
        assertFalse(matched(emptyList()))
    }
}
