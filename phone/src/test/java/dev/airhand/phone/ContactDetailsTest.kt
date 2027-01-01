package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** All of a contact's numbers, and a word about those that are left out. */
class ContactDetailsTest {
    private fun e(kind: String, value: String) = ContactDetails.Entry(kind, value)
    private fun lines(vararg entries: ContactDetails.Entry) = ContactDetails.lines(entries.toList(), "number", "numbers")

    @Test fun everyWordMustBeWholeInTheSavedName() {
        fun find(query: String) = ContactDetails.match(query, 1, "Ann José Vale", listOf(e("mobile", "555-0142")))
        assertEquals("Ann José Vale", find("vale ANN")?.name)
        assertEquals("5550142", find("Jose\u0301 Vale")?.number)
        for (query in listOf("Ann Val", "Anne Vale", "Ann Jo", "Ann Ben", "!!!")) assertNull(query, find(query))
    }

    @Test fun localDigitsCannotHideTwoDifferentCountryCodes() {
        val numbers = listOf(e("home", "202-555-0142"), e("mobile", "+1 202-555-0142"), e("work", "+44 202-555-0142"))
        assertEquals("+12025550142", ContactDetails.match("Ann", 1, "Ann", numbers.take(2))?.number)
        assertNull(ContactDetails.match("Ann", 1, "Ann", numbers))
    }

    @Test fun doublesNoLongerHideTheWorkNumber() {
        assertEquals(listOf("mobile +1 202-555-0142", "work 202-555-0177", "home 202-555-0190"), lines(
            e("mobile", "+1 202-555-0142"), e("mobile", "(202) 555-0142"), e("other", "12025550142"), e("work", "202-555-0177"), e("home", "202-555-0190")))
        assertEquals(listOf("mobile +49 1520 0000001"), lines(e("mobile", "+49 1520 0000001"), e("mobile", "01520 0000001")))
        assertEquals(listOf("email pat@example.com"), lines(e("email", "pat@example.com"), e("email", "Pat@Example.com")))
    }

    @Test fun differentNumbersStayApart() {
        val all = arrayOf(e("mobile", "202-555-0142"), e("work", "202-555-0143"), e("work", "202-555-0142,,17"), e("other", "555-0142"), e("pager", "*86"), e("short", "86"),
            e("letters", "1-800-FLOWERS"), e("letters", "1-800-FLORIST"))
        assertEquals(all.map { "${it.kind} ${it.value}" }, lines(*all))
    }

    @Test fun tooManySaysHowManyAreLeftOut() {
        fun many(n: Int) = Array(n) { e("work", "202-555-${1000 + it}") }
        assertEquals(ContactDetails.MOST, lines(*many(ContactDetails.MOST)).size)
        assertEquals("1 more number left out", lines(*many(ContactDetails.MOST + 1)).last())
        assertEquals("3 more numbers left out", lines(*many(ContactDetails.MOST + 3)).last())
        // Doubles do not count.
        assertEquals(ContactDetails.MOST, lines(*many(ContactDetails.MOST), *many(ContactDetails.MOST)).size)
        assertTrue(lines().isEmpty())
    }
}
