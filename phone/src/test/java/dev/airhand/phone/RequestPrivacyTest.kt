package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class RequestPrivacyTest {
    private val lookup = "Find the Space Needle in Seattle"
    private val command = "$lookup and draft a message with its address"

    private fun blocked(text: String, alias: String = "Pat Jones") {
        assertThrows(text, Blocked::class.java) { Route.request(text, alias) }
    }

    @Test fun acceptsTheReviewedExamples() {
        for ((text, name) in listOf(
            "$command." to "Space Needle",
            "Find the Fremont Troll in Seattle and prepare a message with its address. Leave it unsent." to "Fremont Troll"
        )) {
            val checked = Route.request(text, "")
            assertEquals(text, checked)
            assertEquals(Place(name, "Seattle"), Route.accept(checked, "address_draft", name, "Seattle", "unspecified"))
        }
    }

    @Test fun acceptsPublicNamesAndNegativeSendInstructions() {
        for ((name, city) in listOf(
            "Chihuly Garden and Glass" to "Seattle", "St. Patrick’s Cathedral" to "New York",
            "Pier 39" to "San Francisco", "Powell's City of Books" to "Portland",
            "Musée d’Orsay" to "Paris", "Tessera Square" to "St. Louis",
            "Lincoln Memorial" to "Washington, D.C.", "Pike Place Market" to "Seattle, WA"
        )) {
            val text = "Please look up $name in $city on Google Maps, then prepare an unsent text message " +
                "containing the street address in Messages. Don’t send it."
            val checked = Route.request(text, "Pat Jones")
            assertEquals(Place(name, city), Route.accept(checked, "address_draft", name, city, "unspecified"))
        }
    }

    @Test fun masksOnlyACompleteSelectedNameInARecipientPosition() {
        for ((alias, instruction) in listOf(
            "Pat" to "draft its address for Pat",
            "Pat Jones" to "prepare a text with its address for PAT JONES.",
            "Pat Jones" to "draft a message to Pat Jones with the address"
        )) {
            val checked = Route.request("$lookup and $instruction", alias)
            assertFalse(checked.contains("Pat", ignoreCase = true))
            assertFalse(checked.contains("Jones", ignoreCase = true))
            assertTrue(checked.contains(RequestPrivacy.SELECTED))
            assertEquals("Space Needle Seattle", Route.accept(checked, "address_draft", "Space Needle", "Seattle", "selected").query)
        }
    }

    @Test fun blocksPartialOrDifferentRecipientBeforeModelInput() {
        for (recipient in listOf("Pat", "jOnEs", "Pat J.", "Patrick", "my sister", "Pat Jones and Jo")) {
            blocked("$command for $recipient")
            blocked("$lookup and prepare a text to $recipient with its address")
            blocked("$lookup for $recipient and draft its address")
        }
        blocked("$command for Pat", alias = "")
        blocked("$command for Pat Jones", alias = "Pat")
        blocked("$lookup and draft a message to Pat Jones with its address for Pat Jones")
        blocked("Find Pat in Seattle and draft its address")
        blocked("Find the Space Needle in Seattle Pat and draft its address")
    }

    @Test fun blocksFreeTextEvenWhenTheRecipientIsMaskedOrAbsent() {
        for (text in listOf(
            "$command for Pat Jones. Meet at noon.",
            "$command, saying see you soon",
            "$lookup and draft a message to Pat Jones saying see you there",
            "$lookup and draft a text with its address and the words bring milk",
            "$lookup and add bring milk and draft its address",
            "$command. Leave it unsent. The code is 1234.",
            "Tell Pat Jones to $command"
        )) {
            blocked(text)
            blocked(text, alias = "")
        }
    }

    @Test fun blocksExtraClausesInsideTheLookup() {
        for (extra in listOf(". See everyone soon", ", coffee at noon", " (bring milk)", " and dinner at six")) {
            blocked("$lookup$extra and draft its address", alias = "")
            blocked("$lookup$extra", alias = "")
        }
    }

    @Test fun refusesSendEvenWhenTheModelClaimsDraft() {
        blocked("$command for Pat then send it", alias = "Pat then send it")
        for (text in listOf(
            "$lookup and send a message with its address",
            "$lookup and text its address to Pat",
            "$command and SEND IT now", "$command. Leave it unsent. Then send it.",
            "$command, then share it", "$lookup and forward its address"
        )) {
            blocked(text)
            assertThrows(text, Blocked::class.java) {
                Route.accept(text, "address_draft", "Space Needle", "Seattle", "unspecified")
            }
        }
    }

    @Test fun instructionsAreNotLiteralPlaceNames() {
        val checked = Route.request(command, "")
        for (name in listOf("draft", "message", "its address", "Space Needle Tower")) {
            assertThrows(Blocked::class.java) {
                Route.accept(checked, "address_draft", name, "Seattle", "unspecified")
            }
        }
    }
}
