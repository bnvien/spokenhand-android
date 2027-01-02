package dev.airhand.phone

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Replay the whole accessibility tree, since a saved view no longer has the list parents. */
@RunWith(Parameterized::class)
class RecordedHeaderReplayTest(private val recording: String) {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    companion object {
        @JvmStatic @Parameterized.Parameters
        fun screens() = System.getenv("AIRHAND_CHAT_HEADERS")?.split(File.pathSeparator)
            ?: listOf("messages-chat-contact-cover.windows.json", "messages-chat-contact.windows.json")
    }

    @Test fun theAnnouncementNamesOnlyTheContactInTheTitle() {
        val file = File(recording)
        val json = if (file.isAbsolute) file.readText() else checkNotNull(
            javaClass.getResourceAsStream("/screens/$recording")).bufferedReader().use { it.readText() }
        val (windows, width, height) = ScreenJson.readWindows(json)
        val page = checkNotNull(ScreenReader.summarize(windows, width, height, { "Messages" }).first).view
        // Only the bundled examples need a draft. Replay lab captures as recorded.
        val view = if (file.isAbsolute) page else page.copy(items = page.items.map {
            when (it.id) {
                "compose_message_text" -> it.copy(text = "See you soon")
                "Compose:Draft:Send" -> it.copy(text = "Send SMS")
                else -> it
            }
        })
        val title = view.items.single { it.id == "top_app_bar_title_row" }.text
        val send = Decision(Act.Tap(view.items.single { it.id == "Compose:Draft:Send" }.ref), "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND)
        val facts = (AgentGate.classify(view, emptyList(), send) as AgentGate.Check.Review).action
        assertEquals(SpokenFinal.sendWords(title, view.items.single { it.editable }.text), SpokenFinal.words(facts, view, send))
        assertEquals(AgentGate.Header(listOf(title)), AgentGate.confirmationHeader(view))
    }
}
