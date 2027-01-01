package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What Setup says about the chat's conversations and attachments. */
class AttachmentsPageTest {
    @Test fun roomIsSaidInOneShortForm() {
        assertEquals(listOf("0 KB", "1 KB", "85 KB", "0.1 MB", "0.8 MB", "9.1 MB", "9.9 MB", "10 MB", "38 MB", "500 MB"),
            listOf(0L, 1, 84_200, 100_000, 800_000, 9_100_000, 9_949_999, 9_950_000, 38_200_000, 500_000_000).map(KindSquare::size))
        fun kept(size: Long) = ChatStore.Kept("", ChatStore.Sort.PHOTO, "Photo", size, 0, "")
        assertEquals("66 MB · 2 items", KindSquare.total(listOf(kept(60_000_000), kept(6_000_000))))
        assertEquals("1 KB · 1 item", KindSquare.total(listOf(kept(3))))
        assertEquals("every kind has a colour", 6, (FileKind.entries.map { it.label } + KindSquare.PHOTO).map(KindSquare::tone).toSet().size)
    }

    @Test fun theOwnerReadsSavedConversationsEverywhere() {
        for (name in listOf("SettingsActivity", "ConversationsActivity", "ConversationArchive", "AgentLoop", "ChatActivity", "AttachmentsActivity"))
            assertFalse(name, Regex("\"[^\"\\n]*[Rr]ememb(er|ering|ered) conversations").containsMatchIn(AppSource.text(name)))
        assertTrue("Setup › History" in FileRefusal.ROOM.line("x") && "Setup › History" in ChatPhotos.NO_ROOM)
        // The choice made before stays: it is the same setting.
        assertTrue("setting(\"Save conversations\", R.drawable.setup_chat, phone.rememberConversations)" in AppSource.text("SettingsActivity"))
    }
}
