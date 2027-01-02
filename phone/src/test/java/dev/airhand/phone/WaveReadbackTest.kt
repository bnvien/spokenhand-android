package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class WaveReadbackTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    @Test fun cancellingEntryNeedsANewIconDrawEvenIfTheViewNeverWentAway() {
        val icon = StopIconDrawing()
        assertFalse(icon.ready)
        icon.drawn()
        assertTrue(icon.ready)
        val playback = WavePlayback()
        for (fraction in listOf(0f, .38f, 1f)) {
            icon.wave = true
            val entry = playback.start(WavePass.entry) { icon.wave = false }
            entry.frame(fraction)
            icon.drawn()
            assertFalse(icon.ready)
            playback.cancel()
            assertFalse(icon.wave)
            assertFalse(icon.ready)
            icon.drawn()
            entry.finish()
            assertNull(entry.frame(1f))
            assertTrue(icon.ready)
        }
    }

    @Test fun stopCannotSlideUnderDockedOrFloatingKeysEvenForOneFrame() {
        val display = Box(0, 0, 360, 800)
        val lower = Box(153, 710, 207, 764)
        val keys = Box(144, 600, 325, 720)
        assertTrue(LivePlacement.stopClear(lower, display, null, 36))
        assertFalse(LivePlacement.stopClear(lower, display, null, 37))
        assertFalse(LivePlacement.stopClear(lower, display, keys, 0))
        assertTrue(LivePlacement.stopClear(Box(44, 610, 98, 664), display, keys, 0))
        assertFalse(LivePlacement.stopClear(null, display, keys, 0))
        assertFalse(LivePlacement.stopClear(lower.copy(bottom = 810), display, null, 0))
        val window = ReadbackWindow()
        val ticket = window.begin()!!
        for ((time, ime) in listOf(0L to 0, 200L to 300, 220L to 0))
            window.stopFrame(ticket, LivePlacement.stopClear(lower, display, null, ime), time)
        assertFalse(window.stopReady(ticket, 220))
    }

    /** Real readback, wave and aim lifetimes with synthetic traversal, sound and main-thread dispatch. */
    @Test fun competingAimEntryStopAndDetachNeverStealStopOrDispatchTwice() {
        for (mode in listOf("complete", "missing draw", "close", "rebuild", "recognized", "stop feedback")) {
            val window = ReadbackWindow()
            val playback = WavePlayback()
            val icon = StopIconDrawing().apply { wave = true }
            val entry = playback.start(WavePass.entry) { icon.wave = false }
            entry.frame(.2f)
            val stale = window.aimToken()
            var pass = true // pointer prepared before readback
            var now = 0L
            var attempts = 0
            var sounds = 0
            lateinit var current: ReadbackWindow.Ticket
            fun frame() {
                assertFalse(pass)
                assertFalse(window.allowsAim(stale))
                assertFalse(window.allowsAim(window.aimToken()))
                assertNull(entry.frame(.9f))
                entry.finish()
                window.stopFrame(current, icon.ready, now)
            }
            val gate = SpokenFinal(window, { now }, { step ->
                now += step
                frame()
                if (mode == "close" && now == 1_600L) window.interrupt()
                if (mode == "rebuild" && now == 200L) {
                    window.interrupt()
                    playback.cancel()
                    icon.drawn() // a replacement cannot revive the old ticket
                }
            }, { ticket ->
                current = ticket
                playback.cancel()
                pass = false
                if (mode != "missing draw") icon.drawn()
                frame()
                window.stopReady(ticket, now)
            }, { _, ticket, valid ->
                assertTrue(valid())
                assertTrue(icon.ready)
                assertFalse(pass)
                sounds++
                ticket.playing = true
                now += 100
                frame()
                if (ticket.feedback) {
                    if (mode == "stop feedback") window.interrupt()
                } else if (mode == "recognized" || mode == "stop feedback") window.recognized(ticket, "recognizer")
                valid()
            }, beforeTap = {
                assertTrue(icon.ready)
                assertFalse(pass)
                assertEquals(1_600L, now)
                pass = true
                true
            }, feedback = true)
            val result = gate.run("Calling example.", { true }, AgentGate.Kind.CALL) { valid ->
                assertTrue(valid() && gate.beforeTap() && valid())
                assertTrue(pass)
                attempts++
                Done.Refused("unknown")
            } as Done.Refused
            assertEquals(mode, if (mode == "complete") 1 else 0, attempts)
            assertEquals(mode == "complete", pass)
            assertEquals(when (mode) {
                "missing draw" -> 0
                "recognized", "stop feedback" -> 2
                else -> 1
            }, sounds)
            if (sounds == 2) assertEquals(mode == "recognized", result.interruptedFinal?.acknowledged)
            assertFalse(window.active)
            assertFalse(window.allowsAim(stale))
            assertTrue(window.allowsAim(window.aimToken()))
        }
    }

    // JVM tests cannot attach Android windows. Guard the binding of the simulated transitions above.
    @Test fun mainThreadRestoresTheRealStopBeforeFramesAndOnlyPassesAtDispatch() {
        val dir = listOf(File("src/main/java/dev/airhand/phone"), File("phone/src/main/java/dev/airhand/phone"))
            .first { it.isDirectory }
        fun source(name: String) = File(dir, "$name.kt").readText()
        fun ordered(text: String, vararg parts: String) {
            var from = 0
            for (part in parts) {
                val at = text.indexOf(part, from)
                assertTrue("Missing or out of order: $part", at >= 0)
                from = at + part.length
            }
        }
        val wave = source("SessionWave")
        ordered(wave, "fun enter(", "if (!ValueAnimator.areAnimatorsEnabled()) return", "panel.entryFrame(true, 0f)",
            "fun leave(", "if (pass == null || !ValueAnimator.areAnimatorsEnabled()) return remove()", "play(layer, pass,")
        val overlay = source("LiveOverlay")
        ordered(overlay, "private fun restoreStop", "if (!readback.owns(ticket))", "wave?.cancel()",
            "panel.way(emptyList())", "wm.updateViewLayout(panel, params)", "readback.stopFrame(ticket, usableStop(panel)",
            "panel.postOnAnimation(this)")
        ordered(overlay, "beforeTap = { pill?.let(::usableStop) == true }", "private fun usableStop(")
        ordered(overlay, "fun aim(aim:", "if (!readback.allowsAim(generation))", "reaching = true")
        // The pill with Stop on it always takes touches. Only its spots for Airhand's own finger let one through, a few pixels
        // wide, also for words that grow over them later, and every way out takes them back. The picture and the drawing layer differ.
        assertEquals(2, overlay.split("FLAG_NOT_TOUCHABLE").size - 1)
        assertFalse("FLAG_NOT_TOUCHABLE" in overlay.substringAfter("private fun pillFlags()").substringBefore("// ----"))
        ordered(overlay, "fun giveWay(", "if (touch <= over)", "pill?.way(spots.map { it.grow(WAY) })", "if (!onPill && !onPicture",
            // A phone that does not tell the way costs an ordinary finger a moment and never the step. A final one is not guessed.
            "val final = readback.active", "if (!final && !tells) {", "SystemClock.sleep(UNTOLD_MS)", "return true", "if (final) SEEN_MS else TOLD_MS",
            "while (seen < 2)", "if (final) return false", "tells = false", "return true", "private fun letsThrough(", "getBoundsInScreen", "getRegionInScreen")
        ordered(source("PhoneHands"), "if (!onGesture(reach, spots)) {", "return false", "val sent = dispatch {")
        ordered(overlay, "private val passDone = Runnable", "pill?.way(emptyList())")
        ordered(source("LivePill"), "private fun touches()", "for (part in small) region.op(part, Region.Op.UNION)", "for (spot in way) region.op(", "Region.Op.DIFFERENCE", "root.setTouchableRegion(region)")
        ordered(overlay, "private fun detach()", "readback.interrupt()", "wave?.cancel()", "wm.removeViewImmediate")
        ordered(source("LivePill"), "if (drawingWave) return", "super.draw(canvas)", "stopDrawing.drawn()",
            "fun usableStop()", "stopDrawing.ready", "icon.isClickable", "getGlobalVisibleRect")
        ordered(source("PhoneService"), "fun startSession()", "live.show()", "listen(true)", "opened.start()")
        // The icon takes touches again as soon as the finger is up, and on every other way out of the gesture.
        ordered(source("PhoneHands"), "private fun gesture(", "return try {", "onGesture(reach, spots)", "val sent = dispatch {", "} finally {", "onTarget(null)")
        // A double-tap's second touch asks again, of the request that began it, before it goes out. A lift is never held back.
        ordered(source("PhoneHands"), "private fun gesture(", "val current = requestCurrent", "private fun continueTouch() {",
            "if (again != null && (expired.get() || !available() || !current() || screenStop())) return done.countDown()", "send(lift, finish)")
        assertEquals("the one place that asks for it", 1, Regex("\\bonGesture\\(").findAll(source("PhoneHands")).count())
        ordered(source("PhoneHands"), "touch = {", "if (observed) aimFor(", "tap(item.area, 60)", "observed = true",
            "private fun afterAction(", "onTarget(null)", "launch.await(", "val after = observe()")
        // The release does not wait behind other work on main, and an aim for a touch that is over does not undo it.
        ordered(source("LiveOverlay"), "val touch = touches.incrementAndGet()", "touch <= over", "pill?.way(", "val touch = touches.incrementAndGet()", "touch <= over", "reaching = true",
            "fun released()", "over = touches.get()", "main.postAtFrontOfQueue(now)")
        ordered(source("PhoneHands"), "private fun dispatch(", "speech.beforeTap()", "!mayDispatch()", "!current()", "action()")
    }
}
