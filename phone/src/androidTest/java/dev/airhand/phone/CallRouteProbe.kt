package dev.airhand.phone

import android.app.Instrumentation
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock

/**
 * Lab only, silent: where a notification sound and the model's voice play while both are open, first as Android
 * routes them by default, then with [CallSpeaker], then after it is closed. The audio mode must stay as it was.
 */
internal class CallRouteProbe(private val test: Instrumentation, private val report: Bundle) {
    private val manager = test.targetContext.getSystemService(AudioManager::class.java)!!

    fun run() {
        report.putString("outputs", manager.availableCommunicationDevices.joinToString(",") { name(it) })
        report.putString("before", measure())
        val route = CallSpeaker({ VoiceRoute.callSpeaker(manager) }, manager::setCommunicationDevice, manager::clearCommunicationDevice)
        route.update()
        SystemClock.sleep(500)
        report.putString("open", measure())
        route.close()
        SystemClock.sleep(500)
        report.putString("closed", measure())
    }

    /** The loudness in dB that Android's mixer gives each of this app's playing tracks, by its usage: 1 is an app's media, 2 a call. */
    private fun loudness(shell: (String) -> String): String {
        val lines = shell("dumpsys media.audio_flinger").lines()
        val head = lines.firstOrNull { "PortVol dB" in it && "Client(pid/uid)" in it } ?: return "loudness unknown"
        val port = head.indexOf("PortVol dB")
        val usage = head.indexOf("Usg")
        return lines.filter { android.os.Process.myPid().toString() + "/" in it && " yes " in it }.joinToString { line ->
            "usage " + line.drop(usage - 2).take(6).trim() + " at " + line.drop(port - 4).take(16).trim() + " dB"
        }
    }

    /**
     * Free and silent: what Airhand's own volume step does to the sound of an app while the voice of a call is open
     * beside it, by the number Android keeps and by the loudness its mixer uses.
     */
    fun volume(shell: (String) -> String) {
        val hands = DirectHands(test.targetContext) { null }
        val streams = listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_VOICE_CALL)
        val old = streams.map(manager::getStreamVolume)
        val route = CallSpeaker({ VoiceRoute.callSpeaker(manager) }, manager::setCommunicationDevice, manager::clearCommunicationDevice)
        fun state() = streams.joinToString("/") { manager.getStreamVolume(it).toString() + " of " + manager.getStreamMaxVolume(it) } + " " +
            loudness(shell)
        val rows = mutableListOf<String>()
        try {
            for (open in listOf(false, true)) {
                if (open) { route.update(); SystemClock.sleep(500) }
                // The last ones beside a louder call volume.
                for (value in listOf("40%", "up", "+10", "down", "-40", "mute", "up", "80%", "max", "up", "40%", "call", "80%", "max")) {
                    if (value == "call") { if (open) manager.setStreamVolume(streams[1], manager.getStreamMaxVolume(streams[1]) * 4 / 5, 0); continue }
                    val voice = if (open) track(AudioAttributes.USAGE_VOICE_COMMUNICATION, VoiceRoute.speaker(manager)) else null
                    val media = track(AudioAttributes.USAGE_MEDIA, null)
                    var said: DirectHands.Set? = null
                    test.runOnMainSync { said = hands.control(Act.Control(SystemControl.MEDIA_VOLUME, value)) }
                    SystemClock.sleep(400)
                    rows += "call=$open mode=${manager.mode} media on ${name(media.routedDevice)} | $value | $said | capped ${hands.mediaCapped()} | media/call ${state()}"
                    media.release(); voice?.release()
                }
            }
        } finally {
            route.close()
            streams.forEachIndexed { i, s -> manager.setStreamVolume(s, old[i], 0) }
        }
        report.putString("rows", rows.joinToString("\n"))
    }

    /**
     * Free and silent. An emulator has no Bluetooth sound, so the app is told that earbuds are there ([VoiceVolume.testEarbuds]) and all
     * plays from the loudspeaker: which volume the keys change by the kind of sound, whether the voice changes over in the middle of a
     * sentence without losing a sample, and which volume a warning looks at. How it sounds in real earbuds cannot be seen here.
     */
    fun earbuds(shell: (String) -> String) {
        val streams = listOf(AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_MUSIC, ASSISTANT_STREAM)
        fun levels() = streams.map { runCatching { manager.getStreamVolume(it) }.getOrDefault(-1) }
        val rows = mutableListOf<String>()
        val hands = DirectHands(test.targetContext) { null }
        try {
            for ((name, kind) in listOf("call" to AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build(),
                "assistant" to AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build(), "media" to VoiceVolume.MEDIA)) {
                SystemClock.sleep(6_000)
                val voice = track(kind, VoiceRoute.speaker(manager))
                SystemClock.sleep(700)
                if (name == "media") {
                    // The same kind of sound from another app, while SpokenHand plays none as media, and then its own.
                    rows += "another app's speech, marked the same: other sound=${hands.playing()}"
                    VoiceVolume.track = voice
                }
                val before = levels()
                repeat(2) { shell("input keyevent 25"); SystemClock.sleep(300) }
                rows += "keys while it plays as $name: call/media/assistant $before to ${levels()}, other sound=${hands.playing()} android=${manager.isMusicActive}"
                repeat(2) { shell("input keyevent 24"); SystemClock.sleep(300) }
                if (name == "media") {
                    val music = track(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(), null)
                    SystemClock.sleep(500)
                    rows += "with an app's music beside it: other sound=${hands.playing()}"
                    music.release()
                }
                voice.release()
            }
            rows += "sentence: " + sentence()
            rows += warnings()
        } finally { VoiceVolume.testEarbuds = null }
        report.putString("rows", rows.joinToString("\n"))
    }

    /** Eight seconds of the voice as they come in a call; the earbuds come after two, a hold over them after four, and they go after six. */
    private fun sentence(): String {
        val audio = AndroidVoiceAudio({ report.putString("failed", it) }, output = { VoiceRoute.speaker(manager) }, volume = VoiceVolume(test.targetContext))
        val route = CallSpeaker({ VoiceRoute.callSpeaker(manager) }, manager::setCommunicationDevice, manager::clearCommunicationDevice, voice = audio::follow)
        fun connect(on: Boolean) { VoiceVolume.testEarbuds = on; route.update(); SystemClock.sleep(1_500) }
        // The longest time in which the voice stood still, seen every few milliseconds.
        var still = 0L
        var watching = false
        val watch = Thread {
            var last = -1L
            var since = SystemClock.elapsedRealtime()
            while (!Thread.interrupted()) {
                val now = SystemClock.elapsedRealtime()
                val played = audio.playedSamples
                if (played != last || !watching) { last = played; since = now } else still = maxOf(still, now - since)
                try { Thread.sleep(2) } catch (_: InterruptedException) { return@Thread }
            }
        }.apply { start() }
        val feeder = Thread { repeat(80) { n -> audio.play(ShortArray(RATE / 10) { 40 }); if (n > 3) SystemClock.sleep(100) } }.apply { start() }
        val seen = mutableListOf<String>()
        fun state(at: String) { seen += "$at played=${audio.playedSamples * 1000 / RATE}ms of ${audio.acceptedSamples * 1000 / RATE}ms ${usages()}" }
        SystemClock.sleep(2_000); state("speaker")
        val resume = audio.pauseForSpeech()
        connect(true); state("earbuds,held")
        resume?.invoke(); SystemClock.sleep(500); state("earbuds")
        watching = true; SystemClock.sleep(500); val usual = still
        connect(false); state("speaker"); watching = false; val moving = still
        feeder.join(); SystemClock.sleep(3_500); state("end")
        // Between two sentences: nothing is left to play when they come and when they go.
        for (on in listOf(true, false)) {
            connect(on)
            audio.play(ShortArray(RATE) { 40 }); SystemClock.sleep(1_800); state("next sentence, earbuds=$on")
        }
        val whole = audio.playedSamples == audio.acceptedSamples && audio.pendingSamples == 0
        val lost = (0 until audio.acceptedSamples step 240).count { (audio.playedAt(it) ?: -1) < 0 }
        watch.interrupt(); route.close(); audio.close()
        return "whole=$whole longest_still_ms usual=$usual moving=$moving lost_marks=$lost held=${resume != null} | " + seen.joinToString(" | ")
    }

    private fun usages() = manager.activePlaybackConfigurations.joinToString(",", "usages=") { it.audioAttributes.usage.toString() }

    /** The phone's own voice in a call: played or refused, and why. */
    private fun warnings(): List<String> {
        val app = test.targetContext.applicationContext as PhoneApp
        val notifications = app.getSystemService(android.app.NotificationManager::class.java)!!
        val old = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        fun say(name: String, call: Boolean = true): String {
            val ticket = ReadbackWindow.Ticket()
            var usage = "none"
            var done = false
            val watch = Thread { while (!done) { if (ticket.playing) usages().takeIf { it != "usages=" }?.let { usage = it }; SystemClock.sleep(50) } }.apply { start() }
            val ok = AndroidReadback(app, call, java.util.concurrent.atomic.AtomicReference(null)).play("Calling the lab market now.", ticket) { true }
            done = true; watch.join()
            return "warning $name: played=$ok ${if (ok) "" else "cause=" + ticket.failure} $usage filter=${notifications.currentInterruptionFilter}"
        }
        val out = mutableListOf<String>()
        try {
            for (earbuds in listOf(false, true)) {
                VoiceVolume.testEarbuds = earbuds
                for (level in listOf(5, 0)) {
                    manager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
                    SystemClock.sleep(500)
                    out += say("earbuds=$earbuds media=$level")
                    if (!earbuds) out += say("outside a call media=$level", call = false)
                }
            }
        } finally {
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, maxOf(old, 5), 0)
        }
        return out
    }

    private fun measure(): String {
        val voice = track(AudioAttributes.USAGE_VOICE_COMMUNICATION, VoiceRoute.speaker(manager))
        SystemClock.sleep(700)
        val notice = track(AudioAttributes.USAGE_NOTIFICATION, null)
        SystemClock.sleep(700)
        try {
            return "voice=${name(voice.routedDevice)} notification=${name(notice.routedDevice)} " +
                "call_route=${name(manager.communicationDevice)} mode=${manager.mode}"
        } finally { notice.release(); voice.release(); SystemClock.sleep(500) }
    }

    private fun track(usage: Int, device: AudioDeviceInfo?) = track(AudioAttributes.Builder().setUsage(usage).build(), device)

    private fun track(kind: AudioAttributes, device: AudioDeviceInfo?): AudioTrack {
        val silence = ShortArray(RATE * 3)
        return AudioTrack.Builder().setAudioAttributes(kind)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(silence.size * 2).build().also {
                it.write(silence, 0, silence.size)
                device?.let(it::setPreferredDevice)
                it.play()
            }
    }

    private fun name(device: AudioDeviceInfo?) = when (device?.type) {
        null -> "none"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "loudspeaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        else -> "type${device.type}"
    }

    private companion object {
        const val RATE = 24_000
        /** AudioManager.STREAM_ASSISTANT, which apps cannot name. */
        const val ASSISTANT_STREAM = 11
    }
}
