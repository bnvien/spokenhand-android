package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An explicit request to send a research draft reaches review and the phone reads the visible draft aloud. */
class ModelDecidesFinalTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val draft = "Hey! Here are five Portuguese spots we could try in Lab Harbor:\n\nDowntown picks:\n" +
        "• Lantern Yard Restaurant — 120 E 5th Ave. \$20–30. Reviewers like the bean stew and custard pie.\n" +
        "• The Little Anchor — 7000 S Example St."
    private fun chat(field: ScreenItem = ScreenItem(15, "field", draft, editable = true, hint = "Message")) =
        ScreenView("com.facebook.orca", "Messenger", listOf(
            ScreenItem(1, "button", "Back", tappable = true),
            ScreenItem(2, "button", "Pebble, Thread details · Active 2 hours ago", tappable = true, area = listOf(70, 50, 700, 110)),
            ScreenItem(3, "button", "Audio call", tappable = true),
            ScreenItem(12, "row", "Pebble, Một lát nữa nhé!", tappable = true),
            field,
            ScreenItem(16, "button", "Additional attachment options", tappable = true),
            ScreenItem(17, "button", "Send", tappable = true)))
    private fun send(ref: Int = 17) = Decision(Act.Tap(ref), "Send the current draft", Effect.COMMIT, kind = AgentGate.Kind.SEND)

    @Test fun aSendOfALongDraftWithPricesKeepsItsTextForTheAnnouncement() {
        val facts = AgentGate.finalAction(chat(), emptyList(), send())
        assertNotNull(facts)
        assertEquals(AgentGate.Kind.SEND, facts!!.kind)
        assertEquals(listOf(draft), facts.content)
    }

    @Test fun anyNamedControlCanBeDescribedForReviewAndNothingIsHandedBackByRule() {
        val view = chat()
        for (ref in listOf(1, 2, 3, 12, 16, 17)) {
            assertNotNull("ref $ref", AgentGate.finalAction(view, emptyList(), send(ref)))
            assertTrue(AgentGate.classify(view, emptyList(), send(ref)) is AgentGate.Check.Review)
            assertEquals(AgentGate.Check.Allow, AgentGate.classify(view, emptyList(), send(ref).copy(effect = Effect.NONE)))
        }
    }

    /** The announcement must work even when the screen offers more than one possible name. */
    @Test fun theAnnouncementNeverFailsWhateverNamesAndTextTheScreenGives() {
        val view = chat()
        val facts = AgentGate.finalAction(view, emptyList(), send())!!
        for (names in listOf(emptyList(), listOf(""), listOf("Pebble"), listOf("Pebble", "Active 2 hours ago")))
            for (content in listOf(emptyList(), listOf("Hi"), listOf(draft), listOf("a", "b")))
                for (kind in listOf(AgentGate.Kind.SEND, AgentGate.Kind.CALL)) {
                    val words = SpokenFinal.words(facts.copy(kind = kind, recipientOrItem = names, content = content), view)
                    assertTrue("$kind $names", !words.isNullOrBlank())
                    facts.copy(kind = AgentGate.Kind.REPLACE, recipientOrItem = names, content = content, previousText = "x").warning()
                }
        assertEquals("Sending a message to Pebble. Hi",
            SpokenFinal.words(facts.copy(recipientOrItem = listOf("Pebble"), content = listOf("Hi")), view))
        assertEquals("Sending the message.", SpokenFinal.words(facts.copy(recipientOrItem = emptyList(), content = emptyList()), view))
        assertNotNull(SpokenFinal.words(facts, view))
        // No name could be picked out of this header, so the phone keeps the header for matching.
        if (facts.recipientOrItem.none { it.isNotBlank() })
            assertTrue(facts.recipientDetails.toString(), facts.recipientDetails.any { "Pebble" in it })
    }

    @Test fun aPlannerHintMustMatchAWholeHeaderLabelAndTheVisibleBodyWins() {
        val screen = chat()
        val facts = AgentGate.finalAction(screen, emptyList(), send())!!
        for (hint in listOf("Pebble", "Pebbl", "Robin", "")) {
            val text = SpokenFinal.words(facts, screen, send().copy(recipient = hint, message = "invented"))!!
            // Where the page names nobody, the planner's note stands in place of "Sending the message.", without its guess at a name.
            val lead = if (hint == "Pebble") "Sending a message to Pebble." else "Send the current draft."
            // The visible draft is long, so none of it is read; a short visible body is, never the planner's.
            assertEquals(lead, text)
            assertEquals("$lead See you at six",
                SpokenFinal.words(facts.copy(content = listOf("See you at six")), screen, send().copy(recipient = hint, message = "invented")))
        }
    }

    @Test fun onlyAMissingControlOrAPasswordFieldStopsTheDescription() {
        assertNull(AgentGate.finalAction(chat(), emptyList(), send(99)))
        val secret = chat(ScreenItem(15, "field", "", editable = true, hint = "Password", secret = true))
        assertNull(AgentGate.finalAction(secret, emptyList(), Decision(Act.Type(15, "x", submit = true), "Enter", Effect.COMMIT)))
        assertTrue(AgentGate.classify(secret, emptyList(), Decision(Act.Type(15, "x"), "Type")) is AgentGate.Check.HandOver)
    }
}
