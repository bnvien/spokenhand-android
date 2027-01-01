package dev.airhand.phone

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCameraTest {
    private class Fake : LiveCamera {
        override var state = LiveCamera.State.OFF
        override var front = false
        override val aspect = .75f
        override fun on() { state = LiveCamera.State.ON }
        override fun off() { state = LiveCamera.State.OFF }
        override fun turn() { front = !front }
        override fun preview(context: android.content.Context) = error("not on the JVM")
        override var changed: () -> Unit = {}
        override var failed: (String) -> Unit = {}
    }

    @Test fun onlyGptLiveHasACameraAndTheSettingHidesItsButton() {
        assertTrue(CameraButton.offered(VoiceAgents.LIVE_2))
        assertFalse(CameraButton.offered("another-voice"))
        assertTrue(CameraButton.shown(Fake(), setting = true))
        assertFalse(CameraButton.shown(Fake(), setting = false))
        // Outside a call, and in a call with another voice model, there is no camera to show.
        assertFalse(CameraButton.shown(null, setting = true))
    }

    @Test fun theWindowKeepsThePicturesShapeAndLeavesRoom() {
        assertEquals(120 to 160, CameraFrame.size(.75f, 160, 700))
        assertEquals(160 to 120, CameraFrame.size(4 / 3f, 160, 700))
        // Short screens and an open answer card make it smaller.
        assertEquals(75 to 100, CameraFrame.size(.75f, 160, 300))
        assertEquals(90 to 120, CameraFrame.size(.75f, 160, 600, card = true))
        for (odd in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) assertEquals(120 to 160, CameraFrame.size(odd, 160, 700))
        assertEquals(80 to 160, CameraFrame.size(.1f, 160, 700))
    }

    @Test fun thePictureStandsUprightOnBothScreensAndInEveryRotation() {
        for ((display, upright) in listOf(0 to .75f, 90 to 4 / 3f, 180 to .75f, 270 to 4 / 3f)) {
            assertEquals(upright, CameraFrame.aspect(1280, 960, 90, display), .001f)
            assertEquals(upright, CameraFrame.aspect(1280, 960, 270, display), .001f)
        }
        assertEquals(4 / 3f, CameraFrame.aspect(1280, 960, 0, 0), .001f)
    }

    @Test fun thePictureFillsTheScreenExceptWhileAirhandWorksOnThePhone() {
        val idle = CameraSize()
        assertTrue(idle.full(marked = false) && idle.focus(marked = false))
        // A request alone leaves it full, but the page gets the focus back.
        val asked = idle.begun()
        assertTrue(asked.full(false)); assertFalse(asked.focus(false))
        val working = asked.acted()
        assertFalse(working.full(false))
        assertEquals(working, working.rested())
        // A tap makes it full again without taking the focus. The next step leaves it so.
        val larger = working.copy(enlarged = true)
        assertTrue(larger.full(false) && larger.acted().full(false)); assertFalse(larger.focus(false))
        // After the work it is full by itself, a moment later.
        assertFalse(working.ended().full(false))
        assertEquals(idle, working.ended().rested())
        // An enlarged picture does not carry over into the next request.
        assertFalse(larger.ended().begun().acted().full(false))
        // Something pointed out on the page stays in view.
        assertFalse(idle.full(marked = true))
    }

    @Test fun theFullScreenTakesALargeEnoughPicture() {
        assertEquals(1920 to 1440, CameraFrame.pick(listOf(4000 to 3000, 1920 to 1440, 1920 to 1080, 1280 to 960)))
        assertEquals(1280 to 960, CameraFrame.pick(listOf(4000 to 3000, 1920 to 1080, 1280 to 960, 640 to 480)))
        assertEquals(1280 to 720, CameraFrame.pick(listOf(1920 to 1080, 1280 to 720)))
        assertEquals(null, CameraFrame.pick(emptyList()))
    }

    // JVM tests cannot attach Android windows. Guard where the rules are bound.
    @Test fun theCameraStartsOffAndGoesOffWithTheCallAndTheSetting() {
        fun source(name: String) = File("src/main/java/dev/airhand/phone/$name.kt").readText()
        val overlay = source("LiveOverlay")
        assertTrue(overlay.substringAfter("    fun close() {").substringBefore("\n    }").contains("camera?.off()"))
        assertTrue(overlay.contains("if (!cameraShown()) camera?.off()"))
        assertTrue(source("PhoneApp").substringAfter("var showCameraButton").substringBefore("\n        }\n")
            .let { "getBoolean(\"show_camera_button\", true)" in it && "cameraSetting()" in it })
        // A new camera, off, for every session. The task panel outside a call gets none.
        val service = source("PhoneService")
        assertEquals(1, Regex("LiveConnection\\.camera\\(").findAll(service).count())
        assertTrue(service.substringAfter("internal fun startSession()").substringBefore("live.show()")
            .contains("val camera = if (CameraButton.offered(phone.voiceModel)) LiveConnection.camera(this) else null"))
        // The call's own camera also goes off with its connection: at the end of the call and when it is lost.
        val call = source("LiveVoiceRtc")
        for (end in listOf("override fun finish() {", "override fun close() {"))
            assertTrue(call.substringAfter(end).substringBefore("\n    }").contains("camera?.detach()"))
        // Android asks only from the button.
        assertEquals(listOf(Allowed.CAMERA_ASK), AppSource.where("CameraAskActivity.ask("))
    }
}
