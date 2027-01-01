package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** The app's name: one constant, the files that write it out, and how it is understood when it is said. */
class OwnNameTest {
    private val own = OwnName.LABEL
    private val apps = listOf("Clock", "Gallery", "Maps", "YouTube", own)
    private fun page(app: String, vararg names: String) = ScreenView(app, "App", names.mapIndexed { i, name ->
        ScreenItem(i + 1, "button", name, tappable = true, area = listOf(0, 100 * i, 1000, 100 * i + 90)) })
    private val home = page("com.example.launcher", "Clock", own)

    @Test fun theFilesThatCannotReadTheConstantHaveTheSameName() {
        val values = File("src/main/res/values").listFiles()!!.sorted().joinToString("\n") { it.readText() }
        assertTrue(values.contains("<string name=\"app_name\">$APP_NAME</string>"))
        assertTrue(File("src/debug/res/values/strings.xml").readText().contains("<string name=\"app_name\">$APP_NAME Test</string>"))
        val texts = Regex("<string[^>]*>(.*?)</string>").findAll(values).map { it.groupValues[1].replace("Download/Airhand", "") }
        assertEquals(emptyList<String>(), texts.filter { "Airhand" in it || "AirHands" in it }.toList())
        val text = LineWire.basics + File("src/main/resources/airhand-line-step.json").readText()
        assertTrue(text.contains("You are $APP_NAME,"))
        // Named once more each, as the former names.
        for (former in listOf("AirHands", "Airhand")) assertEquals(former, 1, Regex("\\b$former\\b").findAll(text).count())
        assertTrue(LiveVoiceWire(24_000).start().contains("You are $APP_NAME,"))
    }

    @Test fun everyWayToSayItOpensTheApp() {
        for (name in listOf("SpokenHand", "spoken hand", "Spoken Hand", "spoken hands", "Spoken-Hand", "the SpokenHand app", "AirHands", "Airhand", "air hands", "air hand", "Air Hands", "the Airhand app"))
            for (words in listOf("Open $name", "Go back to $name.", "Could you open $name please?", "return to $name", "switch back to $name")) {
                assertEquals(words, Act.OpenApp(own), Reflexes.decide(words, home, apps)?.act)
                assertEquals(words, Act.OpenApp(own), Reflexes.launch(words, apps)?.act)
            }
        assertEquals(own, AppNames.match("Airhand", apps, strict = true))
        assertEquals(own, AppNames.match("spoken hand", apps, strict = true))
        assertEquals(own, AppNames.match("air hands", apps, strict = true))
        assertEquals("YouTube", AppNames.match("you tube", apps, strict = true))
        // The planner's step too, by whichever name it was asked for.
        for (name in listOf("SpokenHand", "spoken hand", "AirHands", "Airhand", "air hands"))
            assertEquals(Act.OpenApp(own), AppNames.chosen(Act.OpenApp(name), apps, listOf("Open it")))
    }

    @Test fun anotherThingOfThatNameComesFirst() {
        val gallery = page("com.example.gallery", "Airhand", "Holiday")
        assertEquals(Act.Tap(1), Reflexes.decide("Open Airhand", gallery, apps)?.act)
        assertEquals(Act.OpenApp(own), Reflexes.decide("Open Airhand", page("com.example.gallery", "Holiday"), apps)?.act)
        // An installed app that is really called so.
        val both = apps + "Airhand"
        assertEquals(Act.OpenApp("Airhand"), Reflexes.decide("Open Airhand", home, both)?.act)
        assertEquals(Act.OpenApp("Airhand"), AppNames.chosen(Act.OpenApp("Airhand"), both, listOf("Open Airhand")))
        assertNull(Reflexes.launch("Open Airhand", apps - own))
    }

    @Test fun theChatIsThisAppsPage() {
        for (name in listOf("the chat", "chat", "our chat", "the chat window", "my chat", "the SpokenHand chat", "the spoken hand chat", "the AirHands chat"))
            for (words in listOf("Open $name", "Go to $name.", "Could you open $name please?", "go back to $name")) {
                assertEquals(words, Act.OpenApp(own), Reflexes.decide(words, home, apps)?.act)
                assertEquals(words, Act.OpenApp(own), Reflexes.decide(words, page("com.example.shop", "Red kettle"), apps)?.act)
            }
        assertEquals(Act.OpenApp(own), AppNames.chosen(Act.OpenApp("Chat"), apps, listOf("Show me what we wrote")))
        for (words in listOf("Open the chat with Nora", "Open Nora's chat", "Open the group chat", "Open the chat settings"))
            assertNull(words, Reflexes.decide(words, home, apps))
    }

    @Test fun aChatOfAnotherAppIsForThePlanner() {
        assertNull(Reflexes.decide("Open the chat", page("com.example.messenger", "Chats", "Calls"), apps))
        assertNull(Reflexes.decide("Open the chat", page("com.example.messenger", "Start chat"), apps))
        // An installed app that is really called so.
        assertEquals(Act.OpenApp("Chat"), Reflexes.decide("Open the chat", home, apps + "Chat")?.act)
    }

    @Test fun homeStaysHomeAfterGoBackTo() {
        for (words in listOf("go back to home", "go back to the home screen", "return to home", "go to home"))
            assertNull(words, Reflexes.requestedApp(words))
        assertEquals("maps", Reflexes.requestedApp("Go back to Maps"))
        assertNull(Reflexes.requestedApp("to Maps"))
    }

    @Test fun anOldChatShowsThePresentName() {
        for (former in listOf("AirHands", "Airhand")) {
            assertEquals(APP_NAME, OwnName.of(former))
            assertEquals(APP_NAME, OwnName.stored(former))
        }
        assertEquals("You", OwnName.of("You"))
        assertEquals("Call", OwnName.of("Call"))
    }
}
