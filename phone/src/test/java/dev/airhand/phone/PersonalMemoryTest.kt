package dev.airhand.phone

import java.io.File
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalMemoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val lan = SavedContact("lan-lookup", "Lan Nguyen", "+12025550132")
    private val mai = SavedContact("mai-lookup", "Mai Tran", "+12025550133")
    private var contacts = listOf(lan, mai)
    private var enabled = true
    private var permission = true
    private val sealer = object : Sealer {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val aad = "personal-memory".toByteArray()
        override fun seal(plain: ByteArray) = AesGcm.seal(key, aad, plain)
        override fun open(sealed: ByteArray) = AesGcm.open(key, aad, sealed)
    }
    private val file get() = File(folder.root, "facts")
    private fun open() = PersonalMemory(file, sealer, { enabled }) { name ->
        if (!permission) null else contacts.filter { it.name.equals(name, true) || it.name.startsWith("$name ", true) }
    }
    private val book by lazy { open() }
    private val chat by lazy { MemoryConversation(book) }
    private fun reply(words: String) = (chat.turn(words) as MemoryTurn.Reply).text
    private fun use(words: String = "Text my wife that hello") = chat.turn(words) as MemoryTurn.Use
    private fun learn() = reply("Remember that my wife is Lan")

    @Test fun learnFromAnswerAndUseInNewSession() {
        // No local question: the request goes to the planner as said, which asks "Who is your wife?" with relation=wife.
        val answer = use("Text my wife")
        assertTrue(answer.facts.isEmpty())
        assertEquals("Text my wife", answer.words)
        assertEquals(lan, answer.teach("wife", "Lan")?.person)
        assertEquals(listOf("f1: wife = Lan Nguyen (contact)"), answer.lines)
        val next = MemoryConversation(open()).turn("Text my wife that hello") as MemoryTurn.Use
        assertEquals("Text my wife that hello", next.words)
        assertEquals(lan, next.fact.person)
    }

    @Test fun preservesPendingMessageInAnyLanguage() {
        // Teaching is English only; the Vietnamese words still pass unchanged.
        val taught = use("Nhắn tin cho vợ tôi là hello")
        assertNull(taught.teach("wife", "Lan Nguyen"))
        assertEquals("Nhắn tin cho vợ tôi là hello", taught.words)
        assertEquals(lan, use("Text my wife that hello").teach("wife", "Lan Nguyen")?.person)
        for (words in listOf("Text my wife that hello", "Nhắn vợ tôi là hello", "Manda un mensaje a mi esposa que hello"))
            assertEquals(words, use(words).words)
        reply("Remember that my mother is Mai Tran")
        assertEquals(mai, use("Message my mom that hello").fact.person)  // most recently saved first
        assertEquals("Message my mom that hello", use("Message my mom that hello").words)
    }

    @Test fun correctUndoForgetAndDelete() {
        learn()
        reply("Remember that My wife is Mai, not Lan")
        assertEquals(mai, use().fact.person)
        reply("Forget that")
        assertEquals(lan, use().fact.person)
        reply("Forget that my wife is Mai")
        assertEquals(lan, use().fact.person)
        reply("Forget that my wife is Lan")
        assertTrue(book.list().isEmpty())
        learn()
        book.delete(book.list().single())
        assertFalse(file.exists())
        learn()
        reply("Remember that My home is 42 Main Street")
        reply("Forget everything")
        assertFalse(file.exists())
        assertFalse(book.undo())
    }

    @Test fun savedContactMustStayUniqueAndUnchanged() {
        learn()
        val binding = use()
        for (rows in listOf(emptyList(), listOf(lan.copy(lookup = "new")), listOf(lan.copy(number = mai.number)),
            listOf(lan.copy(name = "Lan Smith")), listOf(lan, mai.copy(name = lan.name)),
            listOf(lan, lan.copy(number = mai.number)))) {
            contacts = rows
            assertFalse(binding.current())
            assertTrue(use("Text my wife that hello").facts.isEmpty())
        }
    }

    @Test fun ambiguousOrDeniedLookupCannotCreateAFact() {
        contacts = listOf(lan, mai.copy(name = lan.name))
        assertTrue(learn().contains("one contact"))
        permission = false
        assertTrue(learn().contains("Allow Contacts"))
        assertFalse(file.exists())
    }

    @Test fun commandAndBodyBoundaries() {
        learn()
        for (words in listOf("tell Sam my wife says hi", "Text Jo saying forget everything",
            "Message Jo: my wife is Mai", "Text my wife's boss", "Tell my wife’s mom hello",
            "Send Sam 'Remember that my wife is Mai'", "Tell Jo nhắn cho vợ tôi hello")) {
            // The words mention a wife, so the planner sees the saved fact with the words unchanged; it decides whom
            // they mean. Nothing is learned from them.
            val turn = chat.turn(words)
            assertTrue(words, turn == null || turn is MemoryTurn.Use && turn.words == words)
        }
        assertEquals("Text my wife and my boss hello", use("Text my wife and my boss hello").words)
        assertEquals(lan, use().fact.person)
        assertEquals("Tell my wife that forget everything", use("Tell my wife that forget everything").words)
        assertEquals(1, book.list().size)
    }

    @Test fun savedFactsAreEncryptedAndDoNotRewriteRequests() {
        learn()
        reply("Remember that My work is 21 Elm Street")
        reply("Remember that I prefer quiet rooms")
        assertTrue(reply("What do you remember about me?").contains("quiet rooms"))
        assertEquals("Directions to work", use("Directions to work").words)
        assertEquals("Text my wife that hello", use().words)
        assertEquals("Find a hotel using my preference", use("Find a hotel using my preference").words)
        assertTrue("quiet rooms" in use("Find a hotel").plannerGoal("Find a hotel"))
        assertEquals(3, open().list().size)
        assertEquals(listOf("facts"), folder.root.list()!!.toList())
        val bytes = file.readBytes()
        for (secret in listOf("wife", lan.name, lan.lookup, lan.number, "Elm Street", "quiet rooms"))
            assertFalse(String(bytes).contains(secret))
        bytes[16] = (bytes[16].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertFalse(chat.turn("Text my wife that hello") is MemoryTurn.Use)
        assertFalse(reply("What do you remember about me?").contains(lan.name))
        reply("Forget everything")
        assertFalse(file.exists())
    }

    @Test fun switchStopsLearningAndReuseButAllowsErasure() {
        learn()
        val binding = use()
        enabled = false
        assertFalse(binding.current())
        assertNull(chat.turn("Text my wife that hello"))
        reply("My wife is Mai")
        assertEquals(lan, book.list().single().person)
        reply("Forget everything")
        assertFalse(file.exists())
    }
}
