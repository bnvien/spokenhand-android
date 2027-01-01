package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class RouteTest {
    private val request = "Find the Space Needle in Seattle and prepare a text with its address for Tess."

    @Test fun replaceWholeLocalAliasOnly() {
        val rewritten = Route.request(request, "Tess")
        assertFalse(rewritten.contains("Tess"))
        assertTrue(rewritten.contains("SelectedRecipient"))
        assertEquals("Space Needle Seattle",
            Route.accept(rewritten, "address_draft", "Space Needle", "Seattle", "selected").query)
        assertTrue(Route.request("Find Tessera Square", "Tess").contains("Tessera"))
    }

    @Test fun repairsOnlyTheAddressPhraseAndKeepsRecipientChecks() {
        val draft = "Find the Space Needle in Seattle and draft a message with is address"
        val checked = Route.request("$draft for Tess.", "Tess")
        assertEquals("Find the Space Needle in Seattle and draft a message with its address for SelectedRecipient.", checked)
        assertEquals(Place("Space Needle", "Seattle"),
            Route.accept(checked, "address_draft", "Space Needle", "Seattle", "selected"))
        for (text in listOf("$draft for Tess", "$draft and send it", "$draft. Meet at noon.",
            draft.replace("with is", "with his"), draft.replace("with is", "containing is"),
            draft.replace("the Space Needle in Seattle", "a Mexican restaurant near me")))
            assertThrows(text, Blocked::class.java) { Route.request(text, "Tess Lee") }
    }

    @Test fun refuseIdentifiersAndPrivateDetails() {
        for (bad in listOf("Draft to 202-555-0175", "find @home", "Find https://example.org", "SelectedRecipient",
                "Find A\nand also B"))
            assertThrows(Blocked::class.java) { Route.request(bad, "") }
    }

    @Test fun aLookupAloneCannotAuthorizeADraft() {
        val words = Route.request("Find the Space Needle in Seattle", "")
        assertThrows(Blocked::class.java) {
            Route.accept(words, "address_draft", "Space Needle", "Seattle", "unspecified")
        }
    }

    @Test fun cannotInventAPlaceOrChangeRecipientsOrSend() {
        fun invalid(intent: String = "address_draft", name: String = "Space Needle",
                    area: String = "Seattle", recipient: String = "unspecified") {
            assertThrows(Blocked::class.java) { Route.accept(request, intent, name, area, recipient) }
        }
        invalid(name = "Space Needle Tower")
        invalid(area = "Portland")
        invalid(name = "Seat")
        invalid(intent = "send")
        invalid(intent = "clarify")
        invalid(recipient = "other")
        invalid(recipient = "selected")
    }
}
