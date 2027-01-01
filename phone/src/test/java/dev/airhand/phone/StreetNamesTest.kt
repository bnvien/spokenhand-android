package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Home and work with a slash or an everyday word in the street. */
class StreetNamesTest {
    @get:Rule val folder = TemporaryFolder()
    private val seal = object : Sealer {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private val book by lazy { PersonalMemory(File(folder.root, "facts"), seal, { true }) { emptyList() } }
    private val memory by lazy { MemoryConversation(book) }
    private fun byPlanner(kind: String, value: String) = memory.rememberFromTask(Act.Remember(kind, value, "remember that"), current = { true })

    @Test fun anAddressIsSavedAsItIsSaid() {
        for (address in listOf("45/3 Lê Lợi", "Apt 3/4, Birch Lane 9", "12 Pin Oak Road", "7 Open Meadow", "Call Street 4", "2 Buttonwood, Menu Hill", "Secret Garden Lane 5", "The Settings 3")) {
            for (kind in listOf("home", "work")) {
                assertNotNull("$kind $address", byPlanner(kind, address).saved)
                assertEquals(address, book.list().single { it.key == kind }.value)
            }
            assertTrue(address, memory.turn("Remember that my home is $address").let { it is MemoryTurn.Reply && it.saved != null })
        }
    }

    @Test fun aSecretOrAPathIsNot() {
        for (value in listOf("Birch Lane 9, pin 4417", "Birch Lane 9, PIN code 4417", "the pin is 4417", "password meadow", "passcode 4417", "security code 12", "my secret code", "api key x7",
            "card number 4417", "Settings > Display", "C:\\home", "Birch\nLane")) for (kind in listOf("home", "work")) {
            val reply = byPlanner(kind, value)
            assertNull("$kind $value", reply.saved)
            assertEquals(MemoryRefusal.UNSAFE, reply.why)
        }
        assertTrue(book.list().isEmpty())
    }

    /** A name without a contact is no address: there the strict words stay. */
    @Test fun namesStayAsTheyWere() {
        for (name in listOf("Tap Settings", "Anna/Bea", "Open Menu")) assertNull(name, byPlanner("wife", name).saved)
    }
}
