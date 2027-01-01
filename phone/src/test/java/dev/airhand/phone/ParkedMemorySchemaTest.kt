package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The parser reads the forms that cite or ask for a saved fact. */
class ParkedMemorySchemaTest {
    @Test fun theParserReadsTheMemoryForms() {
        assertEquals(Cite("f2", true), AgentWire.parse(mapOf("note" to "Open chat", "effect" to "NONE",
            "act" to mapOf("op" to "Tap", "ref" to 3, "fact" to "f2", "text_message" to true))).cite)
        assertEquals(Act.Ask("Who is your wife?", "wife"), AgentWire.parse(mapOf("note" to "Ask", "effect" to "NONE",
            "act" to mapOf("op" to "Ask", "text" to "Who is your wife?", "relation" to "wife"))).act)
    }
}
