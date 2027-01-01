package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The focused window's launcher title names the app. Synthetic windows. */
class LabOpenOrderReviewTest {
    private val lab = "dev.airhand.lab"
    private val mail = "$lab.MailActivity"
    private val chat = "$lab.ChatActivity"
    private val messages = "com.google.android.apps.messaging"
    private val chrome = "com.android.chrome"
    private val names = AppNames.names(listOf(
        AppNames.Entry("Lab Mail", lab, mail), AppNames.Entry("Lab Chat", lab, chat),
        AppNames.Entry("Messages", messages, "$messages.ui.ConversationListActivity"),
        AppNames.Entry("Lab Chat Beta", "com.example.labchatbeta", "com.example.labchatbeta.Main"),
        AppNames.Entry("Chrome", chrome, "com.google.android.apps.chrome.Main"),
        AppNames.Entry("YouTube", "com.google.android.youtube", "com.google.android.youtube.HomeActivity"),
        AppNames.Entry("Phone", "com.google.android.dialer", "com.google.android.dialer.extensions.GoogleDialtactsActivity"),
    )) { if (it == lab) "Task Lab" else it }

    private fun page(app: String, label: String, title: String, focused: Boolean, box: List<Int>, kind: String = "app", id: Int = 1, action: String = "Send") =
        RawWindow(kind, app, title, RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("TextView", text = label, heading = true, bounds = listOf(box[0] + 20, box[1] + 20, box[2] - 20, box[1] + 80)),
            RawNode("Button", text = action, clickable = true, bounds = listOf(box[0] + 20, box[3] - 90, box[2] - 20, box[3] - 20)))), focused, box, id = id)
    private val whole = listOf(0, 0, 1000, 2000)
    private fun read(event: Pair<String, String>?, vararg windows: RawWindow): ScreenView =
        ScreenReader.summarizeWindow(windows.toList(), 1000, 2000, names, { app ->
            AppNames.shown(names, app, event?.takeIf { it.first == app }?.second) ?: names.entries.firstOrNull { it.value.packageName == app }?.key ?: app
        }).let { checkNotNull(it.first) { "No view: " + it.second } }.view
    private fun shownHeading(v: ScreenView) = v.items.first { it.role == "heading" }.text

    @Test fun keyboardShadeAndPictureInPictureLeaveTheFocusedApp() {
        val chatPage = page(lab, "Chat: Ari Lane", "Lab Chat", true, whole)
        val keyboard = RawWindow("keyboard", "com.google.android.inputmethod.latin", "", null, false, listOf(0, 1400, 1000, 2000))
        val shade = RawWindow("system", "com.android.systemui", "Notification shade", null, true, whole)
        val pip = page("com.google.android.youtube", "Video", "YouTube", false, listOf(600, 1500, 980, 1700), kind = "dialog", id = 2)
        for (windows in listOf(listOf(keyboard, chatPage), listOf(shade, chatPage), listOf(pip, chatPage)))
            assertEquals(windows.map { it.kind }.toString(), "Lab Chat", read(lab to mail, *windows.toTypedArray()).appName)
    }

    @Test fun anotherPackagesTitleNeverNamesThisOne() {
        // A window may carry any title: a page title, a conversation, another app's launcher name.
        for ((app, title) in listOf("com.example.labchatbeta" to "Lab Chat", chrome to "Lab Chat", messages to "Lab Chat",
                "com.google.android.permissioncontroller" to "Lab Chat", chrome to "Lab Mail")) {
            val v = read(null, page(app, "Page", title, true, whole))
            assertEquals(app, v.app)
            assertNotEquals("$app titled $title", title, v.appName)
        }
    }

    @Test fun similarTitlesInOnePackageNeedAnExactMatch() {
        // Surrounding spaces are trimmed (the same icon); case, joined words, another app's name and the package label are not matches.
        for (title in listOf("Lab chat", "LAB CHAT", "Lab Chat Beta", "LabChat", "Lab  Chat", "Task Lab"))
            assertEquals(title, "Lab Mail", read(lab to mail, page(lab, "Mail", title, true, whole)).appName)
    }

    // Split screen on a foldable: two halves, each about half the display. The focused half is the base.
    @Test fun splitScreenNamesTheHalfWhoseControlsAreShown() {
        val top = listOf(0, 0, 1000, 990)
        val bottom = listOf(0, 1010, 1000, 2000)
        val cases = listOf(
            "Lab Mail focused, Lab Chat in front" to listOf(page(lab, "Chat: Ari Lane", "Lab Chat", false, top, "dialog", 2),
                page(lab, "Mail: Jo Diaz", "Lab Mail", true, bottom)),
            "Lab Chat focused, Lab Mail in front" to listOf(page(lab, "Mail: Jo Diaz", "Lab Mail", false, top, "dialog", 2),
                page(lab, "Chat: Ari Lane", "Lab Chat", true, bottom)))
        val wrong = cases.mapNotNull { (name, windows) ->
            val v = read(lab to mail, *windows.toTypedArray())
            val heading = shownHeading(v)
            val expected = if (heading.startsWith("Chat")) "Lab Chat" else if (heading.startsWith("Mail")) "Lab Mail" else "Messages"
            (name + ": shows '" + heading + "' as " + v.appName + " in " + v.app + " (dialog=" + v.dialog + ")").takeIf { v.appName != expected }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun splitScreenAcrossPackagesNamesTheShownHalf() {
        val top = listOf(0, 0, 1000, 990)
        val bottom = listOf(0, 1010, 1000, 2000)
        val v = read(lab to mail, page(lab, "Chat: Ari Lane", "Lab Chat", false, top, "dialog", 2),
            page(messages, "Messages: Sam", "Messages", true, bottom))
        assertEquals("Chat: Ari Lane", shownHeading(v))
        assertEquals(lab to "Lab Chat", v.app to v.appName)
    }

    private fun assertForeign(view: ScreenView) {
        assertTrue(view.foreign)
        assertFalse(PostDelete.lab(view))
        val buttons = view.items.filter { it.tappable }
        assertTrue(buttons.isNotEmpty())
    }

    @Test fun eitherHalfCanReplaceTheFocusedApp() {
        val left = listOf(0, 0, 490, 2000)
        val right = listOf(510, 0, 1000, 2000)
        for ((app, label) in listOf(messages to "Messages", lab to "Lab Chat")) {
            val other = if (app == messages) lab else messages
            val v = read(lab to mail, page(app, "Shown", label, false, left, "dialog", 4),
                page(other, "Behind", "Lab Mail", true, right))
            assertEquals("Shown", shownHeading(v))
            assertEquals(app to label, v.app to v.appName)
            assertEquals("$app#4", v.window)
            assertForeign(v)
        }
    }

    @Test fun mixedPopupStopsFinalActionsButFocusedPopupStandsAlone() {
        val box = listOf(20, 400, 900, 800)
        val base = page(lab, "Chat", "Lab Chat", true, whole)
        val popup = page(messages, "Other", "Messages", false, box, "dialog", 3)
        val mixed = read(lab to mail, popup, base)
        assertEquals(setOf("Chat", "Other"), mixed.items.filter { it.role == "heading" }.map { it.text }.toSet())
        assertForeign(mixed)
        val alone = read(lab to mail, page(messages, "Other", "Messages", true, box, "dialog", 3), base)
        assertEquals(messages to "Messages", alone.app to alone.appName)
        assertEquals("Other", shownHeading(alone))
        assertFalse(alone.foreign)
    }

    @Test fun threeWindowsKeepTheTopControlsAndCheckEveryPackageInFrontOfFocus() {
        val top = page(lab, "Chat", "Lab Chat", false, listOf(0, 0, 1000, 700), "dialog", 3)
        val middle = page(messages, "Messages", "Messages", false, listOf(0, 700, 1000, 1400), "dialog", 2)
        val bottom = page(lab, "Mail", "Lab Mail", true, listOf(0, 1400, 1000, 2000))
        val v = read(lab to mail, top, middle, bottom)
        assertEquals("Chat", shownHeading(v))
        assertEquals(lab to "Lab Chat", v.app to v.appName)
        assertEquals("$lab#3", v.window)
        assertForeign(v)
    }

    @Test fun missingPackageCannotAuthorizeFinalActions() {
        assertForeign(read(null, page("", "Unknown", "Lab Chat", true, whole)))
    }

    @Test fun unreadableWindowOverLabStopsEveryFinalButton() {
        val unknown = RawWindow("dialog", "", "", null, false, whole, id = 2)
        for (action in listOf("Send", "Post", "Delete", "Pay now")) {
            val base = page(lab, "Ari Lane", "Lab Chat", true, whole, action = action)
            assertForeign(read(lab to mail, unknown, base))
        }
    }

    // A slow launch: the old window is still focused, the new activity event already arrived.
    @Test fun slowLaunchKeepsTheOldName() {
        assertEquals("Lab Mail", read(lab to chat, page(lab, "Mail: Jo Diaz", "Lab Mail", true, whole)).appName)
        // The new window has arrived but is not focused yet: the title is not used, the event is.
        assertEquals("Lab Chat", read(lab to chat, page(lab, "Chat: Ari Lane", "Lab Chat", false, whole)).appName)
        val v = read(lab to chat, page(messages, "Messages: Sam", "Messages", true, whole))
        assertEquals(messages to "Messages", v.app to v.appName)
    }

    // A window title that is not a launcher name falls back to the event, as before the change.
    @Test fun ownTitleThatIsNotALauncherName() {
        assertEquals("Lab Mail", read(lab to mail, page(lab, "Chat: Ari Lane", "Ari Lane", true, whole)).appName)
    }

    // Gates keyed on the package see the same package whatever the title says.
    @Test fun packageKeyedGatesUnchanged() {
        val pay = read(null, page("com.example.pay", "Pay", "Messages", true, whole))
        assertEquals("com.example.pay" to "com.example.pay", pay.app to pay.appName)
        val dialer = read(null, page("com.google.android.dialer", "Keypad", "Lab Chat", true, whole))
        assertEquals("com.google.android.dialer" to "Phone", dialer.app to dialer.appName)
        val labPage = read(lab to mail, page(lab, "Chat: Ari Lane", "Lab Chat", true, whole))
        assertTrue(PostDelete.lab(labPage))
    }
}
