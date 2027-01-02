package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class MessagesHeadersTest(private val name: String, private val recipient: String, private val group: Boolean) {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases() = listOf("", "-cover").flatMap { suffix ->
            listOf(arrayOf<Any>("number$suffix", "(202) 555-0134", false), arrayOf<Any>("contact$suffix", "Robin Vale", false),
                arrayOf<Any>("empty$suffix", "(202) 555-0162", false), arrayOf<Any>("group$suffix", "Robin Vale, (202) 555-0134", true))
        }
    }

    private fun read(id: String) = ScreenJson.readView(checkNotNull(
        javaClass.getResourceAsStream("/screens/messages-chat-$id.view.json")).bufferedReader().use { it.readText() })
    private val screen = read(name)
    // The empty recordings show a recorder. Simulate the filled composer and separate Send button.
    private val filled = screen.copy(items = screen.items.map {
        when (it.id) {
            "compose_message_text" -> it.copy(text = "hi")
            "Compose:Draft:Send" -> it.copy(text = "Send SMS")
            else -> it
        }
    })
    private val send = Decision(Act.Tap(filled.items.single { it.id == "Compose:Draft:Send" }.ref), "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND)
    @Test fun onlyTheActiveTitleReachesTheAnnouncement() {
        val facts = (AgentGate.classify(filled, emptyList(), send) as AgentGate.Check.Review).action
        assertEquals(AgentGate.Kind.SEND, facts.kind)
        assertEquals(listOf(recipient), facts.recipientOrItem)
        assertEquals(emptyList<String>(), facts.recipientDetails)
        assertEquals(group, facts.group)
        assertEquals(group, facts.warning().contains("to a group"))
        assertTrue(facts.warning().contains(recipient))
        val who = if (group || name.startsWith("contact")) recipient else
            "the number ending in " + recipient.filter(Char::isDigit).takeLast(4).toList().joinToString(" ")
        assertEquals("Sending a message to $who. hi", SpokenFinal.words(facts, filled, send))
    }

    @Test fun aKnownTitleIdIsNotAnActionEvenWhenItsNameSoundsLikeOne() {
        for (name in listOf("Call center", "Post office", "Online store", "Info desk", "Phone shop",
                "Save the date", "Block party")) {
            val title = if (group) "$name, (202) 555-0134" else name
            val page = filled.copy(items = filled.items.map {
                if (it.id == "top_app_bar_title_row") it.copy(text = title) else it
            })
            val facts = (AgentGate.classify(page, emptyList(), send) as AgentGate.Check.Review).action
            assertEquals(listOf(title), facts.recipientOrItem)
            assertEquals(group, facts.group)
        }
    }
}
