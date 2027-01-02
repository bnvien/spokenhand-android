package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

internal fun announceSend(approval: LiveApproval?, words: String, name: String, body: String, app: String = "Messages"): String {
    val speech = mutableListOf<String>()
    val screen = ScreenView("chat", app, listOf(
        ScreenItem(1, "button", "Send", tappable = true),
        ScreenItem(2, "heading", name, area = listOf(10, 20, 800, 70)),
        ScreenItem(3, "field", body, "Message", editable = true, area = listOf(0, 700, 800, 800))))
    val hands = object : Hands {
        override val spokenFinal = inertSpeech { line, _ -> speech += line }
        override fun apps() = listOf(app)
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView) = Done.Changed(screen)
    }
    val commit = Decision(Act.Tap(1), "Sending", Effect.COMMIT, kind = AgentGate.Kind.SEND, recipient = name, message = body)
    val result = AgentExecutor(hands, AccessWindow.agent({ 0L }) { true }).forRun("send", approval)
        .execute(words, screen, hands.apps(), commit, listOf(words))
    assertTrue(result.toString(), result is Done.Changed)
    return speech.single()
}

class RecipientPositionReviewTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private fun checkSend(words: String, name: String, body: String, app: String = "Messages", first: String? = null) {
        val live = LiveApproval().apply {
            if (first != null) input(first, false, false)
            input(words, false, first != null)
        }
        assertEquals("Sending a message to $name. $body", announceSend(live, words, name, body, app))
    }

    @Test fun firstTryAndLostWordsWordingsNeedNoTypedName() {
        val cases = listOf(
            Triple("Text Ari Lane, running late", "Ari Lane", "Running late") to "Messages",
            Triple("Text Ari Lane running late", "Ari Lane", "Running late") to "Messages",
            Triple("Text Ari Lane I'm running late", "Ari Lane", "I'm running late") to "Messages",
            Triple("Text Sam Carter, Test message one.", "Sam Carter", "Test message one") to "Messages",
            Triple("Text Sam Carter test message 1", "Sam Carter", "Test message one") to "Messages",
            Triple("Text Sam Carter, Test message one.", "Sam Carter", "Test message one.") to "Messages",
            Triple("In Lab Chat, text Ari Lane, Test message one.", "Ari Lane", "Test message one") to "Lab Chat",
            Triple("In lab chat text Ari Lane test message 1", "Ari Lane", "Test message one") to "Lab Chat",
        )
        cases.forEach { (c, app) -> checkSend(c.first, c.second, c.third, app) }
    }

    @Test fun sendItAgainAsAFollowUp() {
        for (name in listOf("Sam Carter", "Sam"))
            checkSend("Send it to $name again", name, "Test message one", first = "Text $name, Test message one.")
        for (words in listOf("Send it to Sam Carter again", "Send it to Sam Carter too", "Send it again to Sam Carter"))
            checkSend(words, "Sam Carter", "Test message one")
    }

    @Test fun visibleNumbersAreAnnouncedAsWritten() {
        val words = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
            "sixteen seventeen eighteen nineteen twenty").split(' ')
        words.withIndex().flatMap { (n, w) ->
            listOf("Text Ari Lane meet at $w" to "Meet at $n", "Text Ari Lane meet at $n" to "Meet at $w")
        }.forEach { (said, body) -> checkSend(said, "Ari Lane", body) }
    }
}
