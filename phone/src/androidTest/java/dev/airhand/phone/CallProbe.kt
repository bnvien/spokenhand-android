package dev.airhand.phone

import android.app.Instrumentation
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.LabEncoders
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** Lab only: the other end of a [LiveCall] inside the same process, in place of OpenAI. Free, no network. */
internal class LoopEnd(host: Instrumentation, private val rate: Int, private val heard: (ShortArray) -> Unit,
                      private val message: (String) -> Unit) : AutoCloseable {
    private val context = host.targetContext
    val voice = CallMicrophone(rate)
    val frames = AtomicInteger()
    @Volatile var lastFrame = 0L
    private val open = CountDownLatch(1)
    @Volatile private var channel: DataChannel? = null
    private val device: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private val peer: PeerConnection
    private val gathered = CountDownLatch(1)

    init {
        LiveCall.library(context)
        device = JavaAudioDeviceModule.builder(context).setInputSampleRate(rate).setAudioBufferCallback(voice)
            .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false).createAudioDeviceModule()
        device.setAudioRecordEnabled(false)
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(device)
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(null)).createPeerConnectionFactory()
        peer = factory.createPeerConnection(PeerConnection.RTCConfiguration(emptyList()), object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown()
            }
            override fun onDataChannel(got: DataChannel) {
                got.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(before: Long) = Unit
                    override fun onStateChange() = Unit
                    override fun onMessage(buffer: DataChannel.Buffer) =
                        message(ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }.decodeToString())
                })
                channel = got
                open.countDown()
            }
            override fun onTrack(transceiver: RtpTransceiver) {
                when (val track = transceiver.receiver.track()) {
                    is AudioTrack -> track.addSink(CallSound(rate, heard))
                    is VideoTrack -> track.addSink { frames.incrementAndGet(); lastFrame = SystemClock.elapsedRealtime() }
                    else -> Unit
                }
            }
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceCandidatesRemoved(gone: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onRenegotiationNeeded() = Unit
        })!!
        peer.setAudioPlayout(false)
    }

    private fun step(work: (SdpObserver) -> Unit): SessionDescription? {
        val done = CompletableFuture<SessionDescription?>()
        work(object : SdpObserver {
            override fun onCreateSuccess(made: SessionDescription?) { done.complete(made) }
            override fun onSetSuccess() { done.complete(null) }
            override fun onCreateFailure(why: String?) { done.completeExceptionally(IllegalStateException(why)) }
            override fun onSetFailure(why: String?) { done.completeExceptionally(IllegalStateException(why)) }
        })
        return done.get(10, TimeUnit.SECONDS)
    }

    fun answer(offer: String): String {
        step { peer.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, offer)) }
        val source = factory.createAudioSource(MediaConstraints().apply {
            for (name in listOf("googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter"))
                mandatory += MediaConstraints.KeyValuePair(name, "false")
        })
        peer.transceivers.first { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO }.apply {
            sender.setTrack(factory.createAudioTrack("voice", source), false)
            direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
        }
        val made = checkNotNull(step { peer.createAnswer(it, MediaConstraints()) })
        step { peer.setLocalDescription(it, made) }
        check(gathered.await(5, TimeUnit.SECONDS))
        return peer.localDescription.description
    }

    fun ready(ms: Long) = open.await(ms, TimeUnit.MILLISECONDS)
    fun send(text: String) = channel!!.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false))
    override fun close() { voice.close(); peer.dispose(); factory.dispose(); device.release() }
}

/** Lab only: a made-up picture in place of a camera, ten times a second. */
internal class FakePicture(private val take: (VideoFrame) -> Unit, private val width: Int = 1280, private val height: Int = 720) : AutoCloseable {
    @Volatile private var on = true
    private val maker = thread(name = "Fake camera", isDaemon = true) {
        var n = 0
        while (on) {
            val buffer = JavaI420Buffer.allocate(width, height)
            for (y in 0 until height) for (x in 0 until width step 8) {
                val v = (((x / 80 + y / 80 + n) % 5) * 45 + 20).toByte()
                for (k in 0 until 8) buffer.dataY.put(y * buffer.strideY + x + k, v)
            }
            for (i in 0 until buffer.strideU * ((height + 1) / 2)) { buffer.dataU.put(i, (100 + n % 50).toByte()); buffer.dataV.put(i, 150.toByte()) }
            val frame = VideoFrame(buffer, 0, System.nanoTime())
            take(frame)
            frame.release()
            n++
            Thread.sleep(100)
        }
    }
    override fun close() { on = false; maker.join(1_000) }
}

/** Lab only, free: tones of our own go through a [LiveCall] both ways while the video line is turned on and off. */
internal class CallProbe(private val host: Instrumentation, private val report: Bundle) {
    private val rate = VoiceSound.RATE

    /** When each tone began, by the count of samples and by the clock. */
    private inner class Tones {
        val at = CopyOnWriteArrayList<LongArray>()
        val quietGaps = AtomicInteger()
        @Volatile var samples = 0L
        @Volatile var last = 0L
        @Volatile var longest = 0L
        private var hush = rate
        fun hear(pcm: ShortArray) {
            val now = SystemClock.elapsedRealtime()
            if (last > 0) longest = maxOf(longest, now - last)
            last = now
            for ((i, s) in pcm.withIndex()) {
                if (s > 2_000 || s < -2_000) { if (hush > rate / 5) at += longArrayOf(samples + i, now); hush = 0 } else hush++
            }
            samples += pcm.size
        }
    }

    /** A 150 ms tone at the start of every second, given in 20 ms pieces in real time. */
    private fun speak(to: (ShortArray) -> Unit, seconds: Int, hertz: Int, sent: MutableList<LongArray>) = thread(isDaemon = true) {
        val began = System.nanoTime()
        val size = rate / 50
        for (n in 0 until seconds * 50) {
            val from = n * size
            if (from % rate == 0) sent += longArrayOf(from.toLong(), SystemClock.elapsedRealtime())
            to(ShortArray(size) { i -> val t = (from + i) % rate; if (t < rate * 15 / 100) (12_000 * sin(2 * PI * hertz * t / rate)).toInt().toShort() else 0 })
            Thread.sleep(((n + 1) * 20L - (System.nanoTime() - began) / 1_000_000).coerceAtLeast(0))
        }
    }

    private fun compare(name: String, sent: List<LongArray>, got: Tones) {
        val pairs = got.at.mapIndexedNotNull { i, g -> sent.getOrNull(i)?.let { s -> (g[1] - s[1]) to (g[0] - got.at[0][0]) - (s[0] - sent[0][0]) } }
        report.putString(name, "tones=${got.at.size}/${sent.size} delay_ms=${pairs.minOfOrNull { it.first }}..${pairs.maxOfOrNull { it.first }} " +
            "sample_drift_ms=${pairs.minOfOrNull { it.second * 1000 / rate }}..${pairs.maxOfOrNull { it.second * 1000 / rate }} longest_wait_ms=${got.longest}")
    }

    /** Free: how long a call goes on after Android has no network left, and after Wi-Fi went while mobile data stayed. */
    fun network() {
        fun shell(command: String) = host.uiAutomation.executeShellCommand(command).let {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { out -> out.readBytes() } }
        fun lost(cut: String, back: String, most: Long): Long? {
            val heard = CopyOnWriteArrayList<Long>()
            val end = LoopEnd(host, rate, { pcm -> if (pcm.any { it > 2_000 }) heard += SystemClock.elapsedRealtime() }) {}
            val gone = CompletableFuture<Long>()
            val call = LiveCall(host.targetContext, rate, {}, {}, { gone.complete(SystemClock.elapsedRealtime()) }, LabEncoders())
            try {
                call.open(end::answer)
                check(end.ready(10_000)) { "no channel" }
                speak(call::microphone, 12, 440, CopyOnWriteArrayList())
                Thread.sleep(2_000)
                val from = SystemClock.elapsedRealtime()
                shell(cut)
                return runCatching { gone.get(most, TimeUnit.MILLISECONDS) - from }.getOrNull().also {
                    // A tone comes every second. The longest silence between two is how long the sound was away.
                    val since = heard.filter { it > from - 1_500 }
                    report.putString("silence_ms ${cut.substringAfter("cmd ").substringBefore(' ')}", "${since.zipWithNext { a, b -> b - a }.maxOrNull()}, last ${since.lastOrNull()?.minus(from)}")
                }
            } finally {
                shell(back)
                call.close()
                Thread.sleep(500)
                end.close()
                Thread.sleep(6_000)
            }
        }
        val lines = CopyOnWriteArrayList<String>()
        val from = SystemClock.elapsedRealtime()
        LiveCall.testLog = org.webrtc.Loggable { text, _, tag ->
            if (Regex("(?i)network|candidate|wlan|rmnet|radio|eth0|switch|writable").containsMatchIn(text)) lines += "${SystemClock.elapsedRealtime() - from} $tag ${text.trim()}" }
        report.putString("wifi_gone_ms", lost("cmd wifi set-wifi-enabled disabled", "cmd wifi set-wifi-enabled enabled", 6_000).toString())
        java.io.File(host.targetContext.cacheDir, "call-network.log").writeText(lines.joinToString("\n"))
        val all = lost("cmd connectivity airplane-mode enable", "cmd connectivity airplane-mode disable", 12_000)
        report.putString("all_gone_ms", all.toString())
        check(all != null && all < 2_000)
    }

    fun run(seconds: Int) {
        val audio = host.targetContext.getSystemService(AudioManager::class.java)!!
        val began = SystemClock.elapsedRealtime()
        val near = Tones()
        val far = Tones()
        val messages = CopyOnWriteArrayList<String>()
        val failures = CopyOnWriteArrayList<String>()
        LiveCall.library(host.targetContext)
        report.putString("library_ms", (SystemClock.elapsedRealtime() - began).toString())
        val end = LoopEnd(host, rate, far::hear) { messages += "far:$it" }
        val start = SystemClock.elapsedRealtime()
        val call = LiveCall(host.targetContext, rate, near::hear, { messages += "near:$it" }, { failures += it }, LabEncoders())
        try {
            call.open { offer ->
                report.putString("offer_ms", (SystemClock.elapsedRealtime() - start).toString())
                report.putString("offer_video", offer.lines().filter { it.startsWith("m=video") || "H264" in it || it == "a=sendonly" }.joinToString("|"))
                end.answer(offer)
            }
            check(end.ready(10_000)) { "no channel" }
            report.putString("ready_ms", (SystemClock.elapsedRealtime() - start).toString())
            val mine = CopyOnWriteArrayList<LongArray>()
            val theirs = CopyOnWriteArrayList<LongArray>()
            val a = speak(call::microphone, seconds, 440, mine)
            val b = speak(end.voice::add, seconds, 660, theirs)
            check(call.send("hello")) { "not sent" }
            end.send("hello back")
            val video = mutableListOf<String>()
            repeat(3) {
                Thread.sleep(2_000)
                val asked = SystemClock.elapsedRealtime()
                val before = end.frames.get()
                val given = CompletableFuture<((VideoFrame) -> Unit)?>()
                call.share(given::complete)
                val take = checkNotNull(given.get(5, TimeUnit.SECONDS)) { "no video line" }
                val picture = FakePicture(take)
                while (end.frames.get() == before && SystemClock.elapsedRealtime() - asked < 5_000) Thread.sleep(5)
                val first = SystemClock.elapsedRealtime() - asked
                Thread.sleep(2_000)
                val off = CountDownLatch(1)
                call.unshare(off::countDown)
                off.await(5, TimeUnit.SECONDS)
                val shown = end.frames.get()
                Thread.sleep(700)
                video += "first_ms=$first frames=${shown - before} after_off=${end.frames.get() - shown}"
                picture.close()
            }
            report.putString("video", video.joinToString("; "))
            report.putString("library_microphones", audio.activeRecordingConfigurations.size.toString())
            report.putString("library_speakers", audio.activePlaybackConfigurations.size.toString())
            report.putString("mode", audio.mode.toString())
            a.join(); b.join()
            Thread.sleep(700)
            compare("microphone_to_far", mine, far)
            compare("far_to_us", theirs, near)
            report.putString("filled", call.filled.toString())
            report.putString("messages", messages.joinToString(","))
            report.putString("failures", failures.joinToString(","))
            check(failures.isEmpty())
        } finally {
            call.close()
            Thread.sleep(500)
            end.close()
        }
    }
}
