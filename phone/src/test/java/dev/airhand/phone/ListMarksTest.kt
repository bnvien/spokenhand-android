package dev.airhand.phone

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The one part of the pages with a list: marks, totals and what a deletion comes to. */
class ListMarksTest {
    @get:Rule val folder = TemporaryFolder()
    private fun line(id: String, size: Long? = null) = ListLine(id, "Name $id", "Dec 24", size)
    private fun marks(one: String = "item", vararg lines: ListLine) = ListMarks(one).apply { show(lines.toList()) }

    @Test fun theTotalSaysHowManyAndHowMuch() {
        assertEquals("", marks().total)
        assertEquals("1 conversation", marks("conversation", line("a")).total)
        assertEquals("8 conversations", marks("conversation", *Array(8) { line("$it") }).total)
        assertEquals("66 MB · 2 items", marks("item", line("a", 60_000_000), line("b", 6_000_000)).total)
        assertEquals("Dec 24 · 15 MB", line("a", 15_000_000).under)
        assertEquals("Name a, Dec 24, 15 MB", line("a", 15_000_000).told)
        assertEquals("without a day there is no line for it", "", ListLine("a", "x", "").under)
    }

    @Test fun theRedButtonFollowsTheMarks() {
        val m = marks("item", line("a", 38_000_000), line("b", 15_000_000), line("c", 100_000))
        assertEquals("", m.delete)
        m.turn("a"); m.turn("b")
        assertEquals("Delete 2 · 53 MB", m.delete)
        assertFalse(m.everything)
        m.turn("a")
        assertEquals(listOf("b"), m.chosen.map { it.id })
        assertEquals("Delete 1", marks("conversation", line("a")).apply { turn("a") }.delete)
    }

    @Test fun allAndNone() {
        val m = marks("item", line("a"), line("b"))
        assertEquals("Select all", m.select)
        m.turn("a"); m.turnAll()
        assertTrue(m.everything)
        assertEquals("Select none", m.select)
        m.turnAll()
        assertEquals("Select all" to "", m.select to m.delete)
        assertFalse("nothing there is not everything", marks().everything)
        // One more has come while the page was open: all that were marked are not all that there is.
        m.turnAll(); m.show(listOf(line("a"), line("b"), line("new")))
        assertFalse(m.everything)
        assertEquals("Delete 2", m.delete)
    }

    @Test fun marksOutliveALockAndANewPageButNotTheirRow() {
        val m = marks("item", line("a"), line("b"))
        m.turn("a"); m.turn("b")
        m.show(null)
        assertEquals("", m.delete)
        m.show(listOf(line("b"), line("c")))
        assertEquals(listOf("b"), m.ids)
        val again = ListMarks("item").apply { restore(m.ids); show(listOf(line("b"), line("c"))) }
        assertEquals("Delete 1", again.delete)
    }

    @Test fun whatCouldNotBeDeletedIsSaid() {
        val m = marks("item", line("a"), line("b"))
        assertEquals("", m.missed(listOf("x", "y")))
        assertEquals("Couldn’t delete 1 of 3. Try again.", m.missed(listOf("a", "x", "y")))
        assertEquals(ListMarks.FAILED, m.missed(listOf("a", "b")))
        assertEquals(ListMarks.FAILED, m.missed(listOf("a")))
    }

    @Test fun daysAreSaidShortly() {
        fun at(day: Int, hour: Int, year: Int = 2026) = LocalDateTime.of(year, 12, day, hour, 12).toInstant(ZoneOffset.UTC).toEpochMilli()
        val now = at(24, 15)
        fun near(at: Long, always: Boolean) = ListDate.near(at, always, now, ZoneOffset.UTC) { "1:12 PM" }
        assertEquals(listOf("Today, 1:12 PM", "Yesterday, 1:12 PM", "Dec 22, 1:12 PM"), listOf(24, 23, 22).map { near(at(it, 13), true) })
        assertEquals(listOf("Today, 1:12 PM", "Yesterday", "Dec 22", "Dec 24, 2025"), listOf(at(24, 13), at(23, 13), at(22, 13), at(24, 13, 2025)).map { near(it, false) })
        assertEquals("Dec 24", ListDate.day(at(24, 13), now, ZoneOffset.UTC))
    }

    // ---- Memory: all against some

    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private var clock = 1_000L
    private fun book() = PersonalMemory(File(folder.root, "memory"), sealer, { true }, { clock }) { emptyList() }
    private fun fact(words: String, short: Boolean = false) = PersonalFact("fact", words, short = short)

    @Test fun everythingTheShortListOrOnlyThese() {
        val (a, b) = fact("Parked on level 3", true) to fact("The lamp costs 31 dollars", true)
        val long = fact("Nora likes tulips")
        val all = listOf(a, b, long)
        assertEquals(Forgetting.EVERYTHING, Forgetting.of(all, all))
        assertEquals("unread", Forgetting.EVERYTHING, Forgetting.of(emptyList(), emptyList()))
        assertEquals("all of the long list while something short stays", Forgetting.SOME, Forgetting.of(listOf(long), all))
        assertEquals(Forgetting.SHORT, Forgetting.of(listOf(a, b), all))
        assertEquals(Forgetting.SOME, Forgetting.of(listOf(a), all))
        assertEquals("nothing else is left", Forgetting.EVERYTHING, Forgetting.of(listOf(a, b), listOf(a, b)))
        assertNull("one row was marked, and what it stood for has changed meanwhile", Forgetting.of(emptyList(), all, chosen = 1))
        assertNull(Forgetting.of(listOf(a), all, chosen = 2))
    }

    @Test fun severalMemoriesGoInOneGoWithTheirPhotosAndTheConversationHearsOnce() {
        val book = book()
        val told = mutableListOf<PersonalFact?>()
        book.forgotten = { told += it }
        val one = book.remember(fact("Parked on level 3", true), picture = "P".toByteArray())
        val two = book.remember(fact("Nora likes tulips"))
        val kept = book.remember(fact("I can't eat walnuts"))
        book.delete(listOf(one, two))
        assertEquals(listOf(kept), book().list())
        assertEquals(0, File(folder.root, "memory-photos").list()!!.size)
        assertEquals(listOf<PersonalFact?>(null), told)
        book.delete(listOf(one))
        assertEquals("nothing went", 1, told.size)
    }

    @Test fun aNewMemoryKnowsItsDayAndKeepsItWhenItMoves() {
        val book = book()
        val talk = MemoryConversation(book)
        val old = book.remember(fact("From before"))
        assertEquals(0L, old.at)
        val saved = talk.remember("fact", "I can't eat walnuts", "").saved!!
        assertEquals(1_000L, saved.at)
        clock = 9_000L
        val moved = talk.edit(saved, saved.description, short = true).saved!!
        assertEquals(1_000L to true, moved.at to moved.short)
        assertEquals(listOf(old, moved), book().list())
    }

    @Test fun thePagesShareOnePart() {
        for (name in listOf("ConversationsActivity", "AttachmentsActivity", "MemoryActivity")) AppSource.text(name).let {
            assertTrue(name, "class $name : ListScreen()" in it)
            assertFalse("$name has no list of its own", "ListView" in it || "ScrollView" in it)
        }
    }
}
