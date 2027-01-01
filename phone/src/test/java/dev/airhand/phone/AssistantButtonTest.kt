package dev.airhand.phone

import android.service.voice.VoiceInteractionSession.*
import dev.airhand.phone.AssistantButton.Action.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AssistantButtonTest {
    private val button = AssistantButton()
    private fun press(time: Long, live: Boolean = false, unlocked: Boolean = true,
                      disabled: Int = AssistantButton.NO_CONTEXT, source: Int = SHOW_SOURCE_ASSIST_GESTURE) =
        button.press(time, unlocked, live, disabled, source or SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)

    @Test fun lockedOrInactiveScreenCannotStartOrOpenSetup() {
        assertEquals(IGNORE, press(10, unlocked = false))
        assertEquals(START, press(15))
    }

    @Test fun duplicateCallbacksCannotStartTwiceOrEndTheNewSession() {
        assertEquals(START, press(1000))
        assertEquals(IGNORE, press(1001))
        assertEquals(IGNORE, press(1050, live = true))
        assertEquals(END, press(1550, live = true))
        assertEquals(IGNORE, press(1560))
    }

    @Test fun aHoldEndsEvenASessionOpenedFromTheOrb() {
        assertEquals(END, press(1000, live = true))
        assertEquals(START, press(2000, source = SHOW_SOURCE_PUSH_TO_TALK))
    }

    @Test fun requireSystemGestureAndBothPrivacySwitchesBeforeDispatch() {
        for (disabled in listOf(0, SHOW_WITH_ASSIST, SHOW_WITH_SCREENSHOT))
            assertEquals(IGNORE, press(1000, disabled = disabled))
        for (source in listOf(0, SHOW_SOURCE_APPLICATION, SHOW_SOURCE_ACTIVITY,
            SHOW_SOURCE_ACTIVITY or SHOW_SOURCE_ASSIST_GESTURE, SHOW_SOURCE_NOTIFICATION))
            assertEquals(IGNORE, press(1000, source = source))
        assertEquals(START, press(1000))
    }

    @Test fun noAssistPayloadIsHeldAcrossGestures() {
        for (type in listOf(AssistantButton::class.java, AssistantService::class.java, AssistantSessions::class.java,
            AssistantSession::class.java)) {
            assertTrue(type.declaredFields.none {
                it.type == android.os.Bundle::class.java || it.type == android.graphics.Bitmap::class.java ||
                    it.type == android.app.assist.AssistContent::class.java ||
                    it.type == android.app.assist.AssistStructure::class.java || it.type == AssistState::class.java
            })
        }
    }

    @Test fun privateEntryPointsAndNoAssistContentOrExtraPermissions() {
        fun xml(path: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/$path"))
        val manifest = xml("AndroidManifest.xml")
        val permissions = manifest.getElementsByTagName("uses-permission")
        // Relationship memory rechecks Contacts on use. Only the private Memory page requests the grant.
        // Direct requests: a direct call (granted in Setup), alarms without the clock screen, and resolving the
        // planner's request to the app that answers it. The live camera, asked for at the first tap on its button.
        assertEquals(setOf("INTERNET", "RECORD_AUDIO", "ACCESS_NETWORK_STATE", "READ_CONTACTS", "CALL_PHONE", "SET_ALARM",
            // An open call goes on with the screen off: the microphone's foreground service and a wake lock.
            "QUERY_ALL_PACKAGES", "CAMERA", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MICROPHONE", "WAKE_LOCK",
            // Felt when a call is still not connected after three seconds.
            "VIBRATE",
            // The screen's brightness without the planner, once the owner allows it in Android's own settings.
            "WRITE_SETTINGS",
            // "Your answer is ready", asked for the first time a typed question takes long.
            "POST_NOTIFICATIONS"), (0 until permissions.length)
            .map { permissions.item(it).attributes.getNamedItem("android:name").nodeValue.substringAfterLast('.') }.toSet())
        val activities = manifest.getElementsByTagName("activity")
        val memory = (0 until activities.length).map { activities.item(it).attributes }
            .single { it.getNamedItem("android:name").nodeValue == ".MemoryActivity" }
        assertEquals("false", memory.getNamedItem("android:exported").nodeValue)
        assertEquals("false", manifest.getElementsByTagName("application").item(0).attributes
            .getNamedItem("android:allowBackup").nodeValue)
        val services = manifest.getElementsByTagName("service")
        for (name in listOf(".AssistantService", ".AssistantSessions")) {
            val service = (0 until services.length).map { services.item(it).attributes }
                .single { it.getNamedItem("android:name").nodeValue == name }
            assertEquals("android.permission.BIND_VOICE_INTERACTION", service.getNamedItem("android:permission").nodeValue)
        }
        val assistant = xml("res/xml/assistant.xml").documentElement
        assertEquals("true", assistant.getAttribute("android:supportsAssist"))
        assertTrue(assistant.hasAttribute("android:recognitionService"))
        for (attr in listOf("usesAssistData", "usesAssistScreenshots", "usesAssistStructureScreenContent",
            "supportsLaunchVoiceAssistFromKeyguard", "supportsLocalInteraction"))
            assertEquals(attr, "false", assistant.getAttribute("android:$attr"))
    }

    @Test fun liveModeRequiresAllSavedChoicesAndNeverReadsAKey() {
        fun issue(controls: Boolean = true, mic: Boolean = true, mode: String? = Engines.FIRST_TRY,
                  share: Boolean = true, ready: Boolean = true) =
            liveSetupIssue(controls, mic, mode, share) { ready }
        assertTrue(issue(controls = false)!!.contains("controls"))
        assertTrue(issue(mic = false)!!.contains("microphone"))
        assertTrue(issue(mode = null)!!.contains("Voice setup"))
        assertNotNull(issue(mode = "unknown"))
        assertTrue(issue(share = false)!!.contains("screen"))
        assertTrue(issue(ready = false)!!.contains("OpenAI"))
        assertNull(issue())
    }
}
