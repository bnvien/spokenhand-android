package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class StereoWaveTest {
    private fun near(expected: Float, actual: Float) = assertEquals(expected, actual, .0001f)

    @Test fun oneCompletePassAtTheSelectedTempoInEitherDirection() {
        val entry = WavePass.entry
        val exit = WavePass.exit(1f)!!
        assertEquals(1_600L, entry.duration)
        assertEquals(930L, exit.duration)
        for (i in 0..100) near(entry.position(i / 100f), exit.position(1f - i / 100f))
        near(0f, entry.position(-.1f))
        near(0f, exit.position(1.1f))
    }

    @Test fun muteAppearsOnlyAfterTheLastEntryFrame() {
        val timing = WaveTiming(WavePass.entry, false, 1f)
        assertEquals(1750L, timing.duration)
        for (ms in 0..1600) {
            near(0f, timing.muteAlpha(ms.toFloat()))
            near(ms / 1600f, timing.waveFraction(ms.toFloat()))
        }
        near(1f, timing.waveFraction(1675f))
        near(.5f, timing.muteAlpha(1675f))
        near(1f, timing.muteAlpha(1750f))
    }

    @Test fun departureWaitsOnlyForTheMuteFadeThenPlaysTheOriginalPass() {
        val exit = WavePass.exit(1f)!!
        val timing = WaveTiming(exit, true, 1f)
        assertEquals(1080L, timing.duration)
        for (ms in 0..150) {
            near(1f - ms / 150f, timing.muteAlpha(ms.toFloat()))
            near(0f, timing.waveFraction(ms.toFloat()))
        }
        for (ms in 0..930) {
            near(0f, timing.muteAlpha(150f + ms))
            near(ms / 930f, timing.waveFraction(150f + ms))
        }
        assertEquals(945L, WaveTiming(exit, true, 10f).duration)
    }

    @Test fun disabledAnimationsAddNoFade() {
        for (pass in listOf(WavePass.entry, WavePass.exit(1f)!!)) {
            assertEquals(pass.duration, WaveTiming(pass, true, 0f).duration)
        }
    }

    @Test fun voiceRowCanAppearAfterShowButAbsentMuteSkipsBothFades() {
        val timing = WaveTiming(WavePass.entry, false, 1f)
        assertFalse(timing.skipReveal(100f, muteVisible = false))
        assertFalse(timing.skipReveal(1600f, muteVisible = true))
        assertTrue(timing.skipReveal(1600f, muteVisible = false))
        assertEquals(930L, WaveTiming(WavePass.exit(1f)!!, false, 1f).duration)
    }

    @Test fun closingDuringFadeInAndCancellingDuringFadeOutRetiresEachLayerOnce() {
        val playback = WavePlayback()
        var restored = 0
        var removed = 0
        val entry = playback.start(WavePass.entry) { restored++ }
        val start = WaveTiming(entry.pass, false, 1f)
        near(1f, entry.frame(start.waveFraction(1675f))!!)
        val alpha = start.muteAlpha(1675f)
        val leaving = playback.start(playback.departure()!!) { removed++ }
        val end = WaveTiming(leaving.pass, true, 1f)
        near(.5f, alpha * end.muteAlpha(0f))
        near(.25f, alpha * end.muteAlpha(75f))
        near(1f, leaving.frame(end.waveFraction(75f))!!)
        playback.cancel()
        playback.cancel()
        leaving.finish()
        assertNull(entry.frame(1f))
        assertNull(leaving.frame(1f))
        assertEquals(1, restored)
        assertEquals(1, removed)
    }

    @Test fun immediateStopRetracesOnlyTheLastFrameThatWasDrawn() {
        val playback = WavePlayback()
        val entry = playback.start(WavePass.entry) {}
        assertNull(playback.departure())
        near(.4f, entry.frame(.4f)!!)
        val exit = playback.departure()!!
        assertEquals(372L, exit.duration)
        near(.4f, exit.position(0f))
        near(.2f, exit.position(.5f))
        near(0f, exit.position(1f))
    }

    @Test fun fastReopenReleasesEachLayerOnceAndIgnoresRetiredFramesAndCompletions() {
        val released = mutableListOf<String>()
        val playback = WavePlayback()
        val first = playback.start(WavePass.entry) { released += "first" }
        first.frame(.625f)
        val leaving = playback.start(playback.departure()!!) { released += "ink" }
        assertEquals(listOf("first"), released)
        near(.625f, leaving.frame(0f)!!)
        val second = playback.start(WavePass.entry) { released += "second" }
        first.finish()
        leaving.finish()
        assertNull(first.frame(1f))
        assertNull(leaving.frame(.95f))
        assertEquals(listOf("first", "ink"), released)
        near(.25f, second.frame(.25f)!!)
        second.finish()
        playback.cancel()
        assertEquals(listOf("first", "ink", "second"), released)
        assertEquals(930L, playback.departure()!!.duration)
    }

    @Test fun cancellingForANoticeOrRebuildDoesNotReplayOrHoldAFrame() {
        val playback = WavePlayback()
        var restored = 0
        val run = playback.start(WavePass.entry) { restored++ }
        run.frame(.2f)
        playback.cancel()
        playback.cancel()
        assertNull(run.frame(.6f))
        assertEquals(1, restored)
        near(1f, playback.departure()!!.position(0f))
    }

    @Test fun rememberedOffCenterIconStaysPutAsCaptionsGrow() {
        val room = Box(8, 40, 832, 780)
        val orb = Box(584, 48, 650, 114)
        for (extra in listOf(0, 24, 93)) {
            val panel = LivePlacement.iconPanel(room, orb, 400, 400, 66 + extra, 167, 0)
            assertEquals(orb.left, panel.left + 167)
            assertEquals(orb.top, panel.top)
            assertEquals(400, panel.width)
            assertEquals(66 + extra, panel.height)
        }
    }

    @Test fun newScreenInsetsAndKeyboardDiscardStaleAnchors() {
        val room = Box(8, 40, 352, 780)
        // In the lower half of the screen.
        val low = Box(147, 706, 213, 772)
        assertEquals(40, LivePlacement.iconPanel(room, low, 400, 344, 66, 139, 0).top)
        // Under the keyboard.
        val keys = LivePlacement.aboveKeys(room, Box(0, 490, 360, 800), 8, 96)
        assertEquals(40, LivePlacement.iconPanel(keys, low, 780, 344, 106, 139, 40).top)
        val tallerInset = room.copy(top = 62)
        assertEquals(62, LivePlacement.iconPanel(tallerInset, Box(147, 40, 213, 106), 400, 344, 66, 139, 0).top)
        val landscape = Box(8, 12, 792, 332)
        val rotated = LivePlacement.iconPanel(landscape, null, 180, 400, 66, 167, 0)
        assertEquals(400, rotated.centerX)
        assertEquals(12, rotated.top)
    }

    @Test fun sampledOffCenterStrokesMatchTheChosenCanvasReference() {
        // 360-unit preview with the disc at (308,123). Only the initial spacing is capped.
        val wave = StereoWave(false)
        wave.sample(.25f, -128f, 360f)
        near(192.55566f, 308f + wave.origin)
        near(14.333685f, wave.bars.first().half)
        near(.9838034f, wave.bars[17].alpha)
        near(0f, wave.radius)
        wave.sample(.5f, -128f, 360f)
        near(270.8129f, 308f + wave.origin)
        near(6.655733f, wave.radius)
        near(176.13715f, wave.hazeRadius)
        near(.570418f, wave.hazeAlpha)
        near(143.9823f, 308f + wave.bars.first().x)
        near(.095022f, wave.bars.first().alpha)
        near(24.164745f, wave.bars[17].half)
        assertEquals(0xff1e7b70.toInt(), wave.bars[17].solid)
        wave.sample(.75f, -128f, 360f)
        near(0f, wave.origin)
        near(28.654655f, wave.radius)
        assertEquals(9, wave.bars.count { it.alpha > 0f })
    }

    @Test fun coverKeepsItsOriginalSpacingThroughTheGatherDespiteRoundedIconPixels() {
        // 904 px at 420 dpi. The 66 dp control and its two 6 dp pads round separately.
        val unit = (173 - 2 * 16) / 54f
        val width = (904 - 2 * 21 + 2 * 8 * unit) / unit
        val wave = StereoWave(false)
        for ((position, outer) in listOf(.05f to 163.44916f, .25f to 163.44916f,
            .4f to 157.70047f, .5f to 127.35205f)) {
            wave.sample(position, 0f, width, 2.625f / unit)
            near(-outer, wave.bars.first().x)
            near(outer, wave.bars.last().x)
        }
    }

    @Test fun wideDisplaysKeepTheCoverSpanThroughoutBothPasses() {
        for (night in listOf(false, true)) {
            val cover = StereoWave(night)
            val wide = StereoWave(night)
            for (tick in 0..520) {
                val position = tick / 520f
                cover.sample(position, 0f, 344.38f)
                wide.sample(position, 0f, 752f)
                for ((i, bar) in wide.bars.withIndex()) {
                    near(cover.bars[i].alpha, bar.alpha)
                    if (bar.alpha > 0f) near(cover.bars[i].x, bar.x)
                }
            }
        }
    }

    @Test fun bothSidesStartAroundScreenCenterThenMeetAtTheMeasuredIconAtAnyWidth() {
        for (night in listOf(true, false)) for (width in listOf(280f, 360f, 840f)) {
            val wave = StereoWave(night)
            val center = width / 2 - 52f
            wave.sample(.05f, center, width)
            val outer = minOf(width, 344.38f) * 17 / 36
            near(width / 2 - outer, wave.bars.first().x + 52)
            near(width / 2 + outer, wave.bars.last().x + 52)
            assertTrue(wave.bars.first().alpha > 0f)
            near(0f, wave.bars[17].alpha)
            wave.sample(.5f, -center, width)
            assertTrue(wave.origin in -center..0f)
            wave.sample(1f, -center, width)
            near(27f, wave.radius)
            near(0f, wave.hazeAlpha)
            near(0f, wave.blur)
            val visible = wave.bars.filter { it.alpha > 0f }
            assertEquals(5, visible.size)
            for ((i, bar) in visible.withIndex()) {
                near((i - 2) * 7.875f, bar.x)
                near(listOf(2.25f, 9f, 15.75f, 9f, 2.25f)[i], bar.half)
                near(3.94f, bar.width)
                near(1f, bar.alpha)
                assertEquals(StereoWave.MINT, bar.solid)
            }
            wave.sample(0f, center, width)
            assertTrue(wave.bars.all { it.alpha == 0f })
            near(0f, wave.hazeAlpha)
            near(0f, wave.radius)
        }
    }

    @Test fun everySampleIsSymmetricAndFiniteWithNoResidualStrokesOnReverse() {
        val wave = StereoWave(true)
        for (ms in 930 downTo 0) {
            wave.sample(ms / 930f, 0f, 360f)
            assertTrue(wave.hazeAlpha in 0f..1f)
            for ((i, b) in wave.bars.withIndex()) {
                val other = wave.bars[34 - i]
                assertTrue(b.alpha in 0f..1f)
                near(other.alpha, b.alpha)
                if (b.alpha == 0f) continue
                near(-other.x, b.x)
                near(other.half, b.half)
                assertTrue(b.half in 0f..40f)
                assertTrue(b.width in 3.94f..5.9f)
            }
        }
        assertTrue(wave.bars.none { it.alpha > 0f })
    }
}
