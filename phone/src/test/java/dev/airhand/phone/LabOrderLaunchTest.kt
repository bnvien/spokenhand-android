package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The public order task opens Chat from Mail. Android may still report Mail as the last activity. */
class LabOrderLaunchTest {
    private val lab = "dev.airhand.lab"
    private val mail = "$lab.MailActivity"
    private val chat = "$lab.ChatActivity"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Mail", lab, mail),
        AppNames.Entry("Lab Chat", lab, chat),
        AppNames.Entry("Messages", "com.google.android.apps.messaging", "MessagesActivity")
    )) { "Task Lab" }
    private val request = "Send just this order number to Ari Lane in Lab Chat."

    private fun conversation(title: String, event: String, focused: Boolean = true,
                             popup: RawWindow? = null): ScreenView {
        val full = listOf(0, 0, 1000, 1000)
        val root = RawNode("FrameLayout", bounds = full, children = listOf(
            RawNode("Button", text = "Back to Chat", clickable = true, bounds = listOf(60, 30, 940, 90)),
            RawNode("TextView", text = "Ari Lane", heading = true, bounds = listOf(60, 100, 940, 150)),
            RawNode("EditText", hint = "Message", editable = true, bounds = listOf(60, 380, 940, 460)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(60, 480, 940, 550))))
        val window = RawWindow("app", lab, title, root, focused, full, id = 14)
        return checkNotNull(ScreenReader.summarizeWindow(listOfNotNull(popup, window), 1000, 1000, names, { app ->
            AppNames.shown(names, app, event) ?: "Task Lab"
        }).first).view
    }

    @Test fun staleMailEventDoesNotRelabelChat() {
        assertEquals("Lab Chat", conversation("Lab Chat", mail).appName)
    }



    @Test fun onlyTheFocusedBaseWindowNamesTheApp() {
        val area = listOf(120, 230, 550, 310)
        val tip = RawWindow("dialog", lab, "Lab Mail", RawNode("TextView", text = "Tip", bounds = area),
            false, area, id = 15)
        assertEquals("Lab Chat", conversation("Lab Chat", mail, popup = tip).appName)
        assertEquals("Lab Mail", conversation("Lab Chat", mail, focused = false).appName)
    }

    @Test fun duplicateTitlesDoNotOverrideAnExactActivity() {
        val duplicate = AppNames.names(listOfNotNull(names["Lab Mail"], names["Lab Chat"],
            AppNames.Entry("Lab Chat", lab, "$lab.SecondChatActivity"))) { "Task Lab" }
        assertEquals("Lab Mail", AppNames.shown(duplicate, lab, mail, "Lab Chat"))
    }

    @Test fun anotherPackageOrFreeTextCannotReplaceTheActivity() {
        for (title in listOf("", "Messages", "Ari Lane", "Lab Chat draft"))
            assertEquals("Lab Mail", AppNames.shown(names, lab, mail, title))
        assertEquals("Lab Mail", AppNames.shown(names, lab, null, "Lab Mail"))
    }
}
