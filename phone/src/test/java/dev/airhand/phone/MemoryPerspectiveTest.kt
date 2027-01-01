package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Ticket 181: every saved item reads, and is edited, as one sentence in the owner's own first person. */
class MemoryPerspectiveTest {
    @get:Rule val folder = TemporaryFolder()
    private fun c(name: String, n: Int) = SavedContact("lookup-" + name.lowercase().replace(' ', '-'), name, "+120255502" + (10 + n))
    private val lan = c("Lan Nguyen", 1)
    private val kim = c("Kim Ho", 2)
    private val people = mutableListOf(lan, kim, c("Bo Pham", 3))
    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private val file get() = File(folder.root, "facts")
    private fun open() = PersonalMemory(file, sealer, { true }, { 0 }) { name ->
        people.filter { it.name.equals(name, true) || ' ' !in name && it.name.startsWith("$name ", true) }
    }
    private val book by lazy { open() }
    private val chat by lazy { MemoryConversation(book) }
    private fun shown() = open().list().map { it.description }

    @Test fun oneFormatterWordsEveryKindInTheOwnersFirstPerson() {
        assertEquals("My wife is Lan Nguyen", PersonalFact("wife", "Lan Nguyen", lan).description)
        assertEquals("My mom is Clara", PersonalFact("mom", "Clara").description)
        assertEquals("My home is 12 Elm Street", PersonalFact("home", "12 Elm Street").description)
        assertEquals("I prefer Chrome", PersonalFact("preference", "Chrome").description)
        assertEquals("My son plays football", PersonalFact("fact", "The owner's son plays football").inOwnerWords().description)
        assertEquals("Lan is my wife", PersonalFact("fact", "Lan is the owner’s wife").inOwnerWords().description)
        // Only the possessive has one first-person form; other wording is the writer's and is kept.
        assertEquals("The owner prefers tea", PersonalFact("fact", "The owner prefers tea").inOwnerWords().description)
        assertEquals("The ownership papers are in the desk",
            PersonalFact("fact", "The ownership papers are in the desk").inOwnerWords().description)
        // A relation's name is never rewritten.
        assertEquals(PersonalFact("wife", "Lan"), PersonalFact("wife", "Lan").inOwnerWords())
    }

    @Test fun everyWriterSavesTheSamePerspective() {
        // Local commands.
        assertTrue((chat.turn("Remember that my wife is Lan Nguyen") as MemoryTurn.Reply).text.startsWith("Remembered: My wife is Lan Nguyen."))
        chat.turn("Remember that my home is 12 Elm Street")
        chat.turn("Remember that I prefer Chrome")
        // The voice model's remember tool: a bound person, an unbound person (kept as the owner's sentence), a fact.
        assertEquals(kim, chat.remember("mom", "My mom is Kim Ho", "Kim Ho").saved?.person)
        assertEquals("My dad is Tam", chat.remember("dad", "My dad is Tam", "Tam").saved?.description)
        chat.remember("fact", "My daughter likes swimming", "")
        // The planner's Remember: a relation without a single contact keeps the name; a fact in its own words.
        assertEquals("My son is Theo", chat.rememberFromTask(Act.Remember("son", "Theo", "Remember my son is Theo")) { true }.saved?.description)
        assertEquals("My son plays football",
            chat.rememberFromTask(Act.Remember("fact", "The owner's son plays football", "Remember he plays football")) { true }.saved?.description)
        assertEquals(listOf("My wife is Lan Nguyen", "My home is 12 Elm Street", "I prefer Chrome", "My mom is Kim Ho",
            "My dad is Tam", "My daughter likes swimming", "My son is Theo", "My son plays football"), shown())
        assertTrue(shown().none { it.startsWith("your", true) || "the owner" in it.lowercase() })
    }

    @Test fun itemsSavedBeforeTheUpgradeReadInTheOwnersWordsAndNoneIsLost() {
        // Written as 1.7.x wrote them, straight to the sealed file.
        val legacy = listOf(PersonalFact("wife", "Lan Nguyen", lan), PersonalFact("mom", "Clara"),
            PersonalFact("fact", "My wife is Mai"), PersonalFact("fact", "The owner's son is Theo"),
            PersonalFact("fact", "The owner prefers tea"), PersonalFact("preference", "aisle seats"),
            PersonalFact("instruction", "When I say the group I mean the Family chat"))
        legacy.forEach { book.remember(it) }
        assertEquals(listOf("My wife is Lan Nguyen", "My mom is Clara", "My wife is Mai", "My son is Theo",
            "The owner prefers tea", "I prefer aisle seats", "When I say the group I mean the Family chat"), shown())
        // The contact link survives, and the next write keeps the migrated wording.
        val reopened = open()
        assertEquals(lan, reopened.list().first().person)
        reopened.delete(reopened.list().last())
        assertEquals("My son is Theo", open().list()[3].value)
        assertEquals(6, open().list().size)
    }

    @Test fun eachModelSeesWhoseSentencesTheyAre() {
        chat.turn("Remember that my wife is Lan Nguyen")
        val contactsOnly = chat.context("Text my wife hi")!!.plannerGoal("Text my wife hi")
        assertTrue("- f1: wife = Lan Nguyen (contact)" in contactsOnly)
        // Contact lines are structured; the planner block for them is unchanged.
        assertFalse(MemoryTurn.Use.OWNER_WORDS in contactsOnly)
        chat.remember("fact", "My son plays football", "")
        val goal = chat.context("Text my wife hi")!!.plannerGoal("Text my wife hi")
        assertTrue(goal.startsWith("Text my wife hi\n\n" + MemoryTurn.Use.PLANNER_HEADER + "\n- f1: wife = Lan Nguyen (contact)\n- m1: My son plays football\n" +
            MemoryTurn.Use.OWNER_WORDS + "\n"))
        val voice = book.voiceGuidance()
        assertTrue(voice.startsWith(MemoryTurn.Use.PLANNER_HEADER + "\n- My wife is Lan Nguyen\n- My son plays football\n" + MemoryTurn.Use.OWNER_WORDS))
    }

    @Test fun theSearchHintGoesOnlyWithASavedRelationNameToSearchFor() {
        val words = "Buy the desk lamp and stop before paying"
        fun goal() = chat.context(words)!!.plannerGoal(words)
        // Nothing saved: the planner gets the owner's words and nothing else.
        assertEquals(words, goal())
        // A preference or a place names nobody to search for.
        chat.remember("fact", "I like tea", "")
        chat.turn("Remember that My work is 21 Elm Street")
        assertTrue("I like tea" in goal() && "21 Elm Street" in goal())
        assertFalse("saved name" in goal())
        book.remember(PersonalFact("mom", "Clara"))
        assertTrue(goal().endsWith("\n\n" + MemoryTurn.Use.NAME_RULE))
        // A saved contact brings its own rule.
        chat.turn("Remember that my wife is Lan Nguyen")
        assertTrue(goal().endsWith(MemoryTurn.Use.PLANNER_RULE))
        assertFalse(MemoryTurn.Use.NAME_RULE in goal())
    }

    @Test fun aBoundPersonIsEditedAsTheWholeSentence() {
        chat.turn("Remember that my wife is Lan Nguyen")
        val saved = book.list().single()
        // The relation word changes, the name does not: the contact link stays.
        assertEquals(PersonalFact("partner", "Lan Nguyen", lan), chat.edit(saved, "My partner is Lan Nguyen").saved)
        // A new name that is exactly one contact links that contact.
        assertEquals(PersonalFact("partner", "Kim Ho", kim), chat.edit(book.list().single(), "My partner is Kim").saved)
        // A name that is not one contact keeps the name alone: no contact link.
        assertEquals(PersonalFact("partner", "Rosa"), chat.edit(book.list().single(), "My partner is Rosa.").saved)
        // A relation outside the closed list, or any other sentence, is kept as the owner wrote it.
        assertEquals(PersonalFact("fact", "My aunt is Rosa"), chat.edit(book.list().single(), "My aunt is Rosa").saved)
        assertEquals(PersonalFact("fact", "Rosa is my partner and lives in Lisbon"),
            chat.edit(book.list().single(), "Rosa is my partner and lives in Lisbon").saved)
        assertEquals(1, book.list().size)
    }

    @Test fun placesAndFreeTextAreEditedAsTheWholeSentence() {
        chat.turn("Remember that my work is 5 Oak Avenue")
        val work = book.list().single()
        assertEquals("My work is 5 Oak Avenue", work.description)
        assertEquals(PersonalFact("work", "7 Pine Road"), chat.edit(work, "My work is 7 Pine Road").saved)
        assertEquals(PersonalFact("home", "7 Pine Road"), chat.edit(book.list().single(), "My home is 7 Pine Road").saved)
        // A place word the structured check refuses is still kept, as the owner's sentence.
        assertEquals(PersonalFact("fact", "My home is behind the door with pin 4417"), chat.edit(book.list().single(), "My home is behind the door with pin 4417").saved)
        // Free text edited into a relation sentence becomes that relation.
        assertEquals(PersonalFact("wife", "Lan Nguyen", lan), chat.edit(book.list().single(), "My wife is Lan").saved)
        book.eraseAll()
        chat.remember("instruction", "When I say the group I mean the Family chat", "")
        assertEquals(PersonalFact("instruction", "When I say the group I mean the Book Club chat"),
            chat.edit(book.list().single(), "When I say the group I mean the Book Club chat").saved)
        book.eraseAll()
        book.remember(PersonalFact("preference", "aisle seats"))
        assertEquals(PersonalFact("stated preference", "I prefer window seats"), chat.edit(book.list().single(), "I prefer window seats").saved)
        assertEquals(1, book.list().size)
    }
}
