package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Seen with Opus: it typed the copied value, then every next decision failed with
 * "IllegalArgumentException: Failed requirement." three times. The Tap and Type forms can cite a saved fact; Anthropic's schema
 * offers them on every step, and an ordinary send to a person in the form with a blank or made-up fact was refused.
 */
class ClaudeCiteFormTest {
    private fun reply(act: String) = """{"steps":[{"note":"Send order number","effect":"COMMIT","act":""" + act + """}],""" +
        """"notes":"Order number 7241 from Jo Diaz typed for Ari Lane."}"""

    @Test fun aSendInTheCitingFormWithNoFactIsAnOrdinaryTap() {
        for (fact in listOf("", "Ari Lane", "none", "f0", "F1", "f100")) {
            val step = decided(reply("""{"op":"Tap","ref":5,"fact":""" + ScreenJson.quote(fact) + ""","text_message":true}"""))
            assertEquals(fact, Act.Tap(5), step.act)
            assertEquals(fact, Effect.COMMIT, step.effect)
            assertNull(fact, step.cite)
        }
    }

    @Test fun aTypeInTheCitingFormWithNoFactIsAnOrdinaryType() {
        val step = decided("""{"steps":[{"note":"Type order number","effect":"NONE","act":""" +
            """{"op":"Type","ref":4,"text":"7241","submit":false,"fact":"","text_message":false}}],"notes":""}""")
        assertEquals(Act.Type(4, "7241", false), step.act)
        assertNull(step.cite)
    }

    @Test fun aRealFactIdStillCites() {
        val step = decided(reply("""{"op":"Tap","ref":5,"fact":"f2","text_message":true}"""))
        assertEquals(Cite("f2", true), step.cite)
    }

    @Test fun theCitingFormIsStillCheckedForItsShape() {
        // The flag must still be a boolean and no other key may ride along.
        for (act in listOf("""{"op":"Tap","ref":5,"fact":"f2","text_message":"yes"}""",
                """{"op":"Tap","ref":5,"fact":"f2"}""",
                """{"op":"Tap","ref":5,"fact":7,"text_message":true}""",
                """{"op":"Tap","ref":5,"fact":"","text_message":true,"to":"Ari Lane"}"""))
            assertThrows(act, IllegalArgumentException::class.java) { decided(reply(act)) }
    }
}
