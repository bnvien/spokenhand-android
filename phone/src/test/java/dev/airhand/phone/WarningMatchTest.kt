package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Invented names only. Renderings marked "lab" are what lab 5586's on-device recogniser wrote for GPT Live. */
class WarningMatchTest {
    private fun heard(vararg words: String) = words.mapIndexed { i, w -> HeardWord(w, i * 300L) }
    private fun verdict(phrase: String, vararg words: String, caption: String = ""): String? {
        val wanted = WantedWarning.of(phrase)
        val named = SoundMatch.captionNames(wanted, SoundMatch.tokens(caption, folded = false))
        return PhraseMatch.verify(wanted, heard(*words), named)?.code
    }

    @Test fun theAnnouncementSplitsIntoTheActionAndTheRecipient() {
        val call = WantedWarning.of("Calling Bích Ngọc (Chị Hai)")
        assertEquals(listOf("calling"), call.fixed)
        assertEquals(listOf("bich", "ngoc", "chi", "hai"), call.recipient)
        assertEquals(listOf("bích", "ngọc", "chị", "hai"), call.spelled)
        val send = WantedWarning.of("Sending a message to Team 7 Lead")
        assertEquals(listOf("sending", "message"), send.action)
        assertEquals(listOf("team", "seven", "lead"), send.recipient)
        // A recipient with no letters or digits (a symbol only) leaves every word fixed.
        assertTrue(WantedWarning.of("Calling ✨").recipient.isEmpty())
        assertEquals(listOf("placing", "the", "call"), WantedWarning.of("Placing the call").fixed)
    }

    @Test fun digitsAccentsAndWordBreaksAreReadAsSpoken() {
        assertEquals(listOf("bao", "third", "floor"), SoundMatch.tokens("Bao 3rd Floor"))
        assertEquals(listOf("uncle", "bob", "twenty", "two"), SoundMatch.tokens("Uncle Bob 22"))
        assertEquals(listOf("soren", "kjaergaard"), SoundMatch.tokens("Søren Kjærgaard"))
        // lab: "Team 7 Lead" was written "team 7weed".
        assertEquals(listOf("team", "seven", "weed"), SoundMatch.tokens("team 7weed"))
        assertEquals("own", verdict("Calling Team 7 Lead", "Calling", "team", "seven", "lead"))
        assertEquals("own", verdict("Calling Søren Kjærgaard", "calling", "Soren", "Kjaergaard"))
        assertEquals("own", verdict("Calling Moo Moo", "Now", "calling", "MooMoo", "now"))
    }

    @Test fun theRecogniserAloneMustWriteTheSameLetters() {
        // lab: "Bích Ngọc (Chị Hai)" was written "bicnock Chihai". Close in sound, but so is another contact's name.
        assertNull(verdict("Calling Bích Ngọc (Chị Hai)", "Opening", "the", "phone", "app", "now", "calling", "bicnock", "Chihai"))
        assertNull(verdict("Calling Mom", "Calling", "Dad"))
        assertNull(verdict("Calling Grandpa Ike", "Calling", "Grandpa", "Mike"))
    }

    @Test fun theModelsTranscriptVouchesForTheNameWhenTheSoundAgrees() {
        assertEquals("witness", verdict("Calling Bích Ngọc (Chị Hai)", "now", "calling", "bicnock", "Chihai",
            caption = " Opening the phone app now. Calling Bích Ngọc, Chị Hai."))
        // lab: "Niamh O'Keeffe-Byrne" written "neve o keefe byrne".
        assertEquals("witness", verdict("Calling Niamh O'Keeffe-Byrne", "Now", "calling", "neve", "o", "keefe", "byrne",
            caption = "Now calling Niamh O'Keeffe-Byrne."))
        // A transcript naming someone else, or the right name without its accents, vouches for nothing here (it can at the end of the voice).
        assertNull(verdict("Calling Bích Ngọc (Chị Hai)", "now", "calling", "bicnock", "Chihai", caption = "Calling Minh Ngọc, Chị Hai."))
        assertNull(verdict("Calling Bích Ngọc (Chị Hai)", "now", "calling", "bicnock", "Chihai", caption = "Calling Bich Ngoc, Chi Hai."))
        // A different contact in the audio is not passed by a transcript naming the right one.
        assertNull(verdict("Calling Zhou Jiahao", "calling", "Grandpa", "Ike", caption = "Calling Zhou Jiahao."))
    }

    // The review: only the announcement names the recipient, not the text behind it or another sentence.
    @Test fun aNameInTheMessageDoesNotVouchForTheRecipient() {
        val heard = arrayOf("Sending", "a", "message", "to", "Marta", "good", "morning", "Maria")
        assertNull(verdict("Sending a message to María", *heard, caption = "Sending a message to Marta. Good morning María."))
        assertNull(verdict("Sending a message to María", "Sending", "a", "message", "to", "Marta", caption = "María wrote. Sending a message to Marta."))
        assertEquals("witness", verdict("Sending a message to María", *heard, caption = "Sending a message to María. Good morning María."))
    }

    @Test fun theActionMustBeHeardOnThePhoneItself() {
        // lab: "Seo-yeon Park" written "Now so young Park": "calling" was lost, so nothing times the warning.
        assertNull(verdict("Calling Seo-yeon Park", "Now", "so", "young", "Park", caption = "Now calling Seo-yeon Park."))
        assertNull(verdict("Sending a message to Zhou Jiahao", "Sending", "Joe", "Jia", "how", caption = "Sending a message to Zhou Jiahao."))
    }

    @Test fun aNameTheRecogniserDroppedIsNotVouchedFor() {
        // lab: for "Zhou Jiahao" the recogniser once wrote only "Now calling".
        assertNull(verdict("Calling Zhou Jiahao", "Now", "calling", caption = "Now calling Zhou Jiahao."))
        assertNull(verdict("Calling Zhou Jiahao", "Now", "calling", "the", "bar", caption = "Now calling Zhou Jiahao."))
    }

    @Test fun aMessageWarningMayPutTheRecipientBeforeMessageAndItsEvidenceEndsThere() {
        val wanted = WantedWarning.of("Sending a message to Uncle Bob 2")
        val words = heard("Sending", "Uncle", "Bob", "two", "a", "message", "now")
        val v = checkNotNull(PhraseMatch.verify(wanted, words, false))
        assertEquals("own", v.code)
        assertEquals("message", v.found.first.text)
        assertEquals(words[6].startMs, v.found.second)
        assertEquals("own", verdict("Sending a message to Uncle Bob 2", "Sending", "a", "message", "to", "Uncle", "Bob", "2"))
        assertEquals("own", verdict("Sending the message", "OK", "sending", "the", "message"))
    }

    @Test fun soundDistanceIsSmallForTheRecognisersRenderingAndLargeForAnotherName() {
        val (rendering, _) = SoundMatch.distance(SoundMatch.key(listOf("bicnock", "chihai")), SoundMatch.tokens("Bích Ngọc (Chị Hai)"))
        val (other, _) = SoundMatch.distance(SoundMatch.key(listOf("grandpa", "ike")), SoundMatch.tokens("Bích Ngọc (Chị Hai)"))
        assertTrue("$rendering", rendering < 0.3)
        assertTrue("$other", other > 0.6)
    }
}
