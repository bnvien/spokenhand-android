package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The planner, not word rules, resolves the person: memory hands it the owner's words unchanged with every saved person,
 * and the planner cites the person it means. */
class MemoryOwnerWordsTest {
    @get:Rule val folder = TemporaryFolder()
    private fun c(name: String, n: Int) = SavedContact("lookup-" + name.lowercase().replace(' ', '-'), name, "+120255502" + (10 + n))
    private val lan = c("Lan Nguyen", 1)
    private val mai = c("Mai Tran", 2)
    private val kim = c("Kim Ho", 4)
    private val ari = c("Ari Lane", 5)
    private val people = mutableListOf(lan, mai, c("Tuan Le", 3), kim, ari, c("Bo Pham", 6), c("Minh Vo", 7), c("Hoa Do", 8),
        c("May Lin", 9), c("Hope Diaz", 10), c("Will Tran", 11), c("Lân Vo", 12), c("Mai Nguyen", 13))
    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private val book by lazy {
        PersonalMemory(File(folder.root, "facts"), sealer, { true }) { name ->
            people.filter { it.name.equals(name, true) || ' ' !in name && it.name.startsWith("$name ", true) }
        }
    }
    private val chat by lazy { MemoryConversation(book) }
    private fun seeded() = chat.apply {
        for (w in listOf("Remember that my wife is Lan Nguyen", "Remember that my sister is Mai Tran", "Remember that my mom is Kim Ho",
                "Remember that my boss is Ari Lane"))
            check(turn(w) is MemoryTurn.Reply)
        check(book.list().size == 4)
    }

    // Every phrasing that word rules got wrong: the words reach the planner as said.
    private val phrasings = listOf(
        "Text my wife I'm on my way", "Text my sister Mai's husband I'm late", "Text my sister I mean my brother I'm late",
        "Nhắn vợ thằng Minh là em đến muộn", "nhắn sếp tôi anh minh là em đến muộn", "nhắn chị gái tôi mai em đến muộn",
        "text my mom may i borrow the car", "text my wife hope i'm not late", "Text my wife that movie was great",
        "Text my boss that report is done", "Escríbele a mi esposa que bonito día", "Text my wife Lân I'm late",
        "Text my sister Mai Nguyen I'm late", "Text my wife s friend I'm late", "Text my sister in Lisbon I'm late",
        "Nhắn mẹ vợ là con đến muộn", "Dile a mi jefe don Minh que llego tarde", "Text my wife, my sister and my mom that I'm late")

    @Test fun theOwnersWordsReachThePlannerUnchangedWithEverySavedPerson() {
        seeded()
        val all = listOf("f1: boss = Ari Lane (contact)", "f2: mom = Kim Ho (contact)", "f3: sister = Mai Tran (contact)",
            "f4: wife = Lan Nguyen (contact)")
        val wrong = mutableListOf<String>()
        for (words in phrasings + listOf("Text Minh I'm late", "Nhắn Ngọc Anh mình đến muộn nhé", "Let my wife know I'm late")) {
            val use = chat.turn(words) as? MemoryTurn.Use
            if (use == null) { wrong += "$words -> no facts"; continue }
            if (use.words != words) wrong += "$words rewritten to " + use.words
            if (use.lines != all) wrong += "$words lines=" + use.lines
            val goal = use.plannerGoal(words)
            val expected = words + "\n\n" + MemoryTurn.Use.PLANNER_HEADER + "\n" + all.joinToString("\n") { "- $it" }
            if (!goal.startsWith(expected) || !goal.endsWith(MemoryTurn.Use.PLANNER_RULE)) wrong += "$words goal=$goal"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun theBlockListsSavedPeopleMostRecentlyUsedFirstAndAtMostTwenty() {
        seeded()
        assertEquals("f1: boss = Ari Lane (contact)", (chat.turn("Text my wife I'm late") as MemoryTurn.Use).lines.first())
        book.touch(book.list().single { it.key == "wife" })
        assertEquals("f1: wife = Lan Nguyen (contact)", (chat.turn("Text my wife I'm late") as MemoryTurn.Use).lines.first())
        // A place or preference is not a person: no line, and the block says so.
        val none = MemoryConversation(PersonalMemory(File(folder.newFolder(), "f"), sealer, { true }) { null })
            .turn("Text Minh I'm late") as MemoryTurn.Use
        assertFalse(none.plannerGoal("Text Minh I'm late").contains(MemoryTurn.Use.PLANNER_HEADER))
        assertEquals(20, MemoryTurn.Use.MAX_LINES)
    }

    @Test fun onlyTheAnswerToThePlannersQuestionTeachesAndOnlyForOneContact() {
        // Requests never ask locally: the planner asks "Who is your wife?" with relation=wife.
        assertTrue(chat.turn("Text my wife I'm late") is MemoryTurn.Use)
        assertTrue(book.list().isEmpty())
        val use = chat.turn("Text my wife I'm late") as MemoryTurn.Use
        people += c("Lan Pham", 20)
        assertNull("two contacts named Lan", use.teach("wife", "Lan"))
        assertNull("a message is not a name", use.teach("wife", "I'm late"))
        assertNull("a command is not a name", use.teach("wife", "text my mom"))
        assertNull("a place key", use.teach("home", "Lan Nguyen"))
        assertTrue(book.list().isEmpty())
        val fact = checkNotNull(use.teach("wife", "Lan Nguyen"))
        assertEquals("My wife is Lan Nguyen", fact.description)
        assertEquals(listOf("f1: wife = Lan Nguyen (contact)"), use.lines)
        assertEquals(lan, use.byId("f1")?.person)
    }
}
