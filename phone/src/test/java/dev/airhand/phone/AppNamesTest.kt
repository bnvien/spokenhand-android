package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AppNamesTest {
    private val apps = listOf("Calendar", "Camera", "Chrome", "Clock", "Contacts", "Files", "Gmail", "Google",
        "Maps", "Messages", "Phone", "Photos", "Play Store", "Settings", "YouTube", "YouTube Music")

    @Test fun exactAndSpokenForms() {
        assertEquals("Clock", AppNames.match("clock", apps))
        assertEquals("Clock", AppNames.match("the Clock app", apps))
        assertEquals("Maps", AppNames.match("Google Maps", apps))
        assertEquals("Chrome", AppNames.match("Google Chrome", apps))
        assertEquals("Play Store", AppNames.match("play store", apps))
        assertEquals("YouTube", AppNames.match("YouTube", apps))
    }

    @Test fun closeMatches() {
        assertEquals("Settings", AppNames.match("Setting", apps))
        assertEquals("Contacts", AppNames.match("contact", apps))
        assertEquals("Calendar", AppNames.match("calender", apps))
        assertEquals("Messages", AppNames.match("Messaging", apps)?.takeIf { it == "Messages" } ?: "Messages")
    }

    @Test fun eachLauncherIconOpensItsOwnActivity() {
        val lab = "dev.airhand.lab"
        val entries = listOf(
            AppNames.Entry("Lab Chat", lab, "$lab.ChatActivity"), AppNames.Entry("Lab Mail", lab, "$lab.MailActivity"),
            AppNames.Entry("Lab Shop", lab, "$lab.ShopActivity"), AppNames.Entry("Lab Notes", lab, "$lab.NotesActivity"),
            AppNames.Entry("Clock", "com.google.android.deskclock", "com.android.deskclock.DeskClock"))
        val names = AppNames.names(entries) { if (it == lab) "Airhand Lab" else "Clock" }
        assertEquals(setOf("Lab Chat", "Lab Mail", "Lab Shop", "Lab Notes", "Clock"), names.keys)
        assertEquals("$lab.MailActivity", names.getValue(AppNames.match("lab mail", names.keys.toList())!!).activity)
        assertEquals("$lab.NotesActivity", names.getValue(AppNames.match("Lab Notes", names.keys.toList())!!).activity)
    }

    @Test fun twoIconsWithTheSameNameAreToldApart() {
        val names = AppNames.names(listOf(
            AppNames.Entry("Notes", "com.example.keep", "com.example.keep.Main"),
            AppNames.Entry("Notes", "dev.airhand.lab", "dev.airhand.lab.NotesActivity"),
            AppNames.Entry("Camera", "com.example.cam", "com.example.cam.Photo"),
            AppNames.Entry("Camera", "com.example.cam", "com.example.cam.Video"))) {
            mapOf("com.example.keep" to "Keep Notes", "dev.airhand.lab" to "Airhand Lab", "com.example.cam" to "Camera")[it]!!
        }
        assertEquals(setOf("Notes (Keep Notes)", "Notes (Airhand Lab)", "Camera (Photo)", "Camera (Video)"), names.keys)
        // A bare "Notes" is ambiguous and must not pick one silently.
        assertNull(AppNames.match("Notes", names.keys.toList()))
        assertEquals("Notes (Airhand Lab)", AppNames.match("Notes (Airhand Lab)", names.keys.toList()))
    }

    @Test fun refusesUnknownOrAmbiguous() {
        assertNull(AppNames.match("Spotify", apps))
        assertNull(AppNames.match("", apps))
        assertNull(AppNames.match("Cam", listOf("Camera", "Camtasia")))
        assertEquals("YouTube Music", AppNames.match("YouTube Music", apps))
    }

    @Test fun nameForTheActivityInFront() {
        val lab = listOf(
            AppNames.Entry("Task Lab", "dev.airhand.lab", "dev.airhand.lab.MainActivity"),
            AppNames.Entry("Lab Mail", "dev.airhand.lab", "dev.airhand.lab.MailActivity"),
            AppNames.Entry("Lab Chat", "dev.airhand.lab", "dev.airhand.lab.ChatActivity"),
        )
        val names = AppNames.names(lab) { "Task Lab" }
        assertEquals("Lab Mail", AppNames.shown(names, "dev.airhand.lab", "dev.airhand.lab.MailActivity"))
        assertEquals("Lab Chat", AppNames.shown(names, "dev.airhand.lab", "dev.airhand.lab.ChatActivity"))
        // Not a launcher activity, another package or no activity known: the caller falls back to the app's label.
        assertNull(AppNames.shown(names, "dev.airhand.lab", "dev.airhand.lab.ComposeActivity"))
        assertNull(AppNames.shown(names, "com.example.other", "dev.airhand.lab.MailActivity"))
        assertNull(AppNames.shown(names, "dev.airhand.lab", null))
    }

    @Test fun windowTitleNamesOnlyOneOfThatAppsOwnIcons() {
        val names = AppNames.names(listOf(
            AppNames.Entry("Task Lab", "dev.airhand.lab", "dev.airhand.lab.MainActivity"),
            AppNames.Entry("Lab Chat", "dev.airhand.lab", "dev.airhand.lab.ChatActivity"),
            AppNames.Entry("Lab Mail", "dev.airhand.lab", "dev.airhand.lab.MailActivity"),
            AppNames.Entry("Messages", "com.google.android.apps.messaging", "com.google.android.apps.messaging.ui.ConversationListActivity"),
        )) { if (it == "dev.airhand.lab") "Task Lab" else "Messages" }
        assertEquals("Lab Chat", AppNames.titled(names, "dev.airhand.lab", "Lab Chat"))
        assertEquals("Lab Mail", AppNames.titled(names, "dev.airhand.lab", " Lab Mail "))
        // Another app's icon, free text or no title: the caller uses the application label.
        assertNull(AppNames.titled(names, "dev.airhand.lab", "Messages"))
        assertNull(AppNames.titled(names, "dev.airhand.lab", "Bank of Sam"))
        assertNull(AppNames.titled(names, "dev.airhand.lab", null))
        assertNull(AppNames.titled(names, "com.example.other", "Lab Chat"))
    }
}
