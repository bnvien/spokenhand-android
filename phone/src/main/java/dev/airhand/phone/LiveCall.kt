package dev.airhand.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.CandidatePairChangeEvent
import org.webrtc.DataChannel
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.Loggable
import org.webrtc.Logging
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One WebRTC connection for a whole voice call: sound both ways, the event channel, and a send-only video line that
 * stays empty until the camera is turned on. The library opens no microphone and no speaker. Airhand's own microphone
 * feeds [microphone], and the far end's sound comes out of [sound] as samples, so [AndroidVoiceAudio] still knows which
 * sample was accepted and has played.
 */
internal class LiveCall(private val context: Context, private val rate: Int,
                        private val sound: (ShortArray) -> Unit, private val message: (String) -> Unit,
                        private val failed: (String) -> Unit,
                        private val encoders: VideoEncoderFactory = testEncoders ?: H264Only(HardwareVideoEncoderFactory(null, false, false))) : AutoCloseable {
    // Every library object is made, used and released on this one thread, never on a library callback.
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "Live call").apply { isDaemon = true } }
    private val closed = AtomicBoolean()
    private val feed = CallMicrophone(rate)
    private val ears = CallSound(rate, sound)
    private val release = ArrayDeque<() -> Unit>()
    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var video: RtpTransceiver? = null
    private var camera: Shared? = null
    @Volatile private var channel: DataChannel? = null

    /** The microphone's next samples, in order. Never waits for the network. */
    fun microphone(samples: ShortArray) = feed.add(samples)
    /** Samples the call had to fill with silence because the microphone gave none. */
    val filled get() = feed.filled

    /** Connects. [exchange] gives the far end the offer and returns its answer; it may block. */
    fun open(exchange: (String) -> String) = ask(exchange, ::apply)

    /** All of [open] up to the answer, which stays here. Nothing goes to the far end itself before [begin]. */
    fun hold(exchange: (String) -> String, ready: () -> Unit) = ask(exchange) { kept = it; ready() }
    fun begin() = worker.execute { try { if (!closed.get()) apply(checkNotNull(kept)) } catch (e: Exception) { fail("connect") } }
    private var kept: String? = null

    private fun ask(exchange: (String) -> String, then: (String) -> Unit) = worker.execute {
        try {
            val offer = prepare()
            if (closed.get()) return@execute
            val answer = exchange(offer)
            if (closed.get()) return@execute
            then(answer)
        } catch (e: Exception) {
            fail("connect")
        }
    }

    private fun apply(answer: String) { wait { peer!!.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) } }

    private fun prepare(): String {
        library(context)
        val device = JavaAudioDeviceModule.builder(context).setInputSampleRate(rate).setAudioBufferCallback(feed)
            .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false).createAudioDeviceModule()
        release.addFirst { device.release() }
        // The library then runs its recording clock without a microphone and takes the samples from [feed].
        device.setAudioRecordEnabled(false)
        val made = PeerConnectionFactory.builder().setAudioDeviceModule(device).setVideoEncoderFactory(encoders).createPeerConnectionFactory()
        factory = made
        release.addFirst { made.dispose() }
        val gathered = CountDownLatch(1)
        val connection = checkNotNull(made.createPeerConnection(settings(false), Watch(gathered)))
        peer = connection
        release.addFirst { connection.dispose() }
        watchNetworks()
        // Sound is decoded without a speaker of the library's own.
        connection.setAudioPlayout(false)
        // Android already cleaned the microphone's sound. A second pass would change what the model hears.
        val source = made.createAudioSource(MediaConstraints().apply {
            for (name in listOf("googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter"))
                mandatory += MediaConstraints.KeyValuePair(name, "false")
        })
        release.addLast { source.dispose() }
        val voice = made.createAudioTrack("microphone", source)
        // The connection holds it by a reference of its own.
        release.addFirst { voice.dispose() }
        val audio = connection.addTransceiver(voice, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV))
        (audio.receiver.track() as AudioTrack).addSink(ears)
        video = connection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
        channel = connection.createDataChannel("oai-events", DataChannel.Init()).also { it.registerObserver(Events(it)) }
        val offer = create { connection.createOffer(it, MediaConstraints()) }
        wait { connection.setLocalDescription(it, offer) }
        gathered.await(GATHER_MS, TimeUnit.MILLISECONDS)
        return connection.localDescription.description
    }

    private val network = CallNetwork({ ms, work -> runCatching { worker.schedule({ if (!closed.get()) work() }, ms, TimeUnit.MILLISECONDS) } },
        ::received, { check(peer!!.setConfiguration(settings(it))) }) { fail("lost") }

    /** [hurry]: a path that stops answering is dropped after half a second instead of five, and the next best one is used. */
    private fun settings(hurry: Boolean) = PeerConnection.RTCConfiguration(emptyList()).apply {
        bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        // The mobile data path is made ready in advance, so a change from Wi-Fi needs no new offer.
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        // Often enough that a connection which still works shows it within [CallNetwork.MOVE_MS].
        stableWritableConnectionPingIntervalMs = 1_000
        if (hurry) { iceUnwritableTimeMs = 500; iceUnwritableMinChecks = 1; iceCheckIntervalStrongConnectivityMs = 200; stableWritableConnectionPingIntervalMs = 200 }
    }

    private fun watchNetworks() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(it: Network) = onCall({}) { network.available(it) }
            override fun onLost(it: Network) = onCall({}) { network.gone(it) }
        }
        manager.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), watch)
        release.addFirst { manager.unregisterNetworkCallback(watch) }
    }

    /** What came in on the pair of addresses in use, the far end's answers to the library's checks included. */
    private fun received(result: (Map<String, Long>) -> Unit) = peer!!.getStats { report ->
        val pair = report.statsMap.values.firstOrNull { it.type == "transport" }?.members?.get("selectedCandidatePairId") as? String
        val got = pair?.let { report.statsMap[it] }?.members
        fun count(name: String) = (got?.get(name) as? Number)?.toLong() ?: 0
        onCall({}) { result(if (pair == null) emptyMap() else mapOf(pair to count("bytesReceived") + count("responsesReceived"))) }
    }

    fun send(text: String): Boolean {
        val open = channel?.takeIf { !closed.get() && it.state() == DataChannel.State.OPEN } ?: return false
        return open.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false))
    }

    // ---- The camera's line.

    /** What the camera's frames go into while it is on. Null once it is off: a late frame is dropped. */
    private inner class Shared(val source: VideoSource, val track: VideoTrack) {
        private var open = true
        @Synchronized fun frame(frame: VideoFrame) { if (open) source.capturerObserver.onFrameCaptured(frame) }
        @Synchronized fun close() { open = false }
        fun dispose() { track.dispose(); source.dispose() }
    }

    /** Puts video on the call's own line: no new offer, and the sound goes on. [ready] gets where the frames go, or null. */
    fun share(ready: (((VideoFrame) -> Unit)?) -> Unit) = onCall({ ready(null) }) {
        val sender = video?.takeIf { it.currentDirection == RtpTransceiver.RtpTransceiverDirection.SEND_ONLY }?.sender
        if (sender == null || camera != null) return@onCall ready(null)
        val source = factory!!.createVideoSource(false)
        val shared = Shared(source, factory!!.createVideoTrack("camera", source))
        if (!sender.setTrack(shared.track, false)) { shared.dispose(); return@onCall ready(null) }
        sender.parameters = sender.parameters.apply {
            degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            encodings.forEach { it.maxBitrateBps = VIDEO_BPS; it.maxFramerate = VIDEO_FPS }
        }
        camera = shared
        ready(shared::frame)
    }

    fun unshare(done: () -> Unit = {}) = onCall(done) { emptyLine(); done() }

    private fun emptyLine() {
        val shared = camera ?: return
        camera = null
        shared.close()
        runCatching { video?.sender?.setTrack(null, false) }
        shared.dispose()
    }

    /** Frames and bytes of video sent so far, for the checks. */
    fun videoSent(result: (Long, Long) -> Unit) = onCall({ result(-1, -1) }) {
        peer!!.getStats { report ->
            val out = report.statsMap.values.firstOrNull { it.type == "outbound-rtp" && it.members["kind"] == "video" }?.members
            result((out?.get("framesSent") as? Number)?.toLong() ?: 0, (out?.get("bytesSent") as? Number)?.toLong() ?: 0)
        }
    }

    private fun onCall(otherwise: () -> Unit, work: () -> Unit) {
        try {
            worker.execute { if (closed.get() || peer == null) otherwise() else runCatching(work).onFailure { otherwise() } }
        } catch (_: java.util.concurrent.RejectedExecutionException) { otherwise() }
    }

    // ----

    private fun fail(why: String) { if (!closed.get()) { close(); failed(why) } }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        feed.close()
        ears.close()
        worker.execute {
            runCatching { emptyLine() }
            channel?.let { runCatching { it.unregisterObserver(); it.dispose() } }
            channel = null
            peer = null
            for (step in release) runCatching(step)
            release.clear()
            factory = null
        }
        worker.shutdown()
    }

    private inner class Events(private val from: DataChannel) : DataChannel.Observer {
        override fun onBufferedAmountChange(before: Long) = Unit
        override fun onStateChange() { if (from.state() == DataChannel.State.CLOSED) fail("channel") }
        override fun onMessage(buffer: DataChannel.Buffer) {
            if (closed.get() || buffer.binary) return
            message(ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }.decodeToString())
        }
    }

    private inner class Watch(private val gathered: CountDownLatch) : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) = gathered.countDown()
        // By itself the library tries for a quarter of a minute, with the microphone and the camera on. A change of
        // network comes back within this time.
        private val dropout = Dropout({ ms, work -> runCatching { worker.schedule(work, ms, TimeUnit.MILLISECONDS) } }) { fail("lost") }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            if (state == PeerConnection.PeerConnectionState.FAILED) fail("lost")
            dropout.state(down = state == PeerConnection.PeerConnectionState.DISCONNECTED)
        }
        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
        override fun onIceCandidatesRemoved(gone: Array<out IceCandidate>?) = Unit
        override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(channel: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    companion object {
        private const val GATHER_MS = 1_000L
        private const val STEP_S = 10L
        private const val VIDEO_BPS = 1_500_000
        private const val VIDEO_FPS = 10
        private var loaded = false

        /** Lab only: the library's own log. Off: it writes nothing, so no address or description reaches the phone's log. */
        @Volatile internal var testLog: Loggable? = null

        /** Lab only: the emulator has no H.264 encoder in hardware. */
        @Volatile internal var testEncoders: VideoEncoderFactory? = null

        /** Loads the native library once per process. */
        @Synchronized fun library(context: Context) {
            if (loaded) return
            val quiet = Loggable { text, severity, tag -> testLog?.onLogMessage(text, severity, tag) }
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .setInjectableLogger(quiet, if (testLog == null) Logging.Severity.LS_ERROR else Logging.Severity.LS_INFO)
                .createInitializationOptions())
            loaded = true
        }

        private fun wait(work: (SdpObserver) -> Unit) { step(work) }
        private fun create(work: (SdpObserver) -> Unit): SessionDescription = checkNotNull(step(work))
        private fun step(work: (SdpObserver) -> Unit): SessionDescription? {
            val done = CompletableFuture<SessionDescription?>()
            work(object : SdpObserver {
                override fun onCreateSuccess(made: SessionDescription?) { done.complete(made) }
                override fun onSetSuccess() { done.complete(null) }
                override fun onCreateFailure(why: String?) { done.completeExceptionally(IllegalStateException("offer")) }
                override fun onSetFailure(why: String?) { done.completeExceptionally(IllegalStateException("description")) }
            })
            return done.get(STEP_S, TimeUnit.SECONDS)
        }
    }
}

/** OpenAI takes H.264 only. Offering nothing else keeps the answer from choosing another. */
internal class H264Only(private val inner: VideoEncoderFactory) : VideoEncoderFactory {
    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? = inner.createEncoder(info)
    override fun getSupportedCodecs(): Array<VideoCodecInfo> = inner.supportedCodecs.filter { it.name.equals("H264", true) }.toTypedArray()
}

/** Airhand's microphone samples, taken by the library's recording thread ten milliseconds at a time. */
internal class CallMicrophone(private val rate: Int) : JavaAudioDeviceModule.AudioBufferCallback, AutoCloseable {
    private val lock = Object()
    private val queue = ArrayDeque<ShortArray>()
    private var at = 0
    private var waiting = 0
    private var begun = false
    private var closed = false
    @Volatile var filled = 0L
        private set

    fun add(samples: ShortArray): Unit = synchronized(lock) {
        if (closed || samples.isEmpty()) return
        queue.addLast(samples)
        waiting += samples.size
        begun = true
        lock.notifyAll()
    }

    override fun onBuffer(buffer: ByteBuffer, format: Int, channels: Int, sampleRate: Int, bytes: Int, time: Long): Long {
        val out = buffer.duplicate().order(ByteOrder.nativeOrder()).apply { clear() }.asShortBuffer()
        val size = out.remaining()
        val behind = synchronized(lock) {
            // The library has no clock of its own here: this wait is the clock. Nothing is sent before the first sample.
            while (!closed && !begun) lock.wait()
            val end = System.nanoTime() + STARVED_MS * 1_000_000
            while (!closed && waiting < size) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                lock.wait(left)
            }
            if (closed) return System.nanoTime()
            var n = 0
            while (n < size && queue.isNotEmpty()) {
                val head = queue.first()
                val take = minOf(size - n, head.size - at)
                out.put(head, at, take)
                n += take
                at += take
                if (at == head.size) { queue.removeFirst(); at = 0 }
            }
            waiting -= n
            filled += size - n
            waiting >= CATCH_UP_MS * rate / 1_000
        }
        // What was said while connecting goes out faster than it was spoken, but never as one burst.
        if (behind) Thread.sleep(CATCH_UP_PAUSE_MS)
        return System.nanoTime()
    }

    override fun close(): Unit = synchronized(lock) { closed = true; queue.clear(); waiting = 0; lock.notifyAll() }

    companion object {
        /** A microphone that gives nothing for this long is filled with silence, so the call stays alive. */
        const val STARVED_MS = 200L
        const val CATCH_UP_MS = 60
        const val CATCH_UP_PAUSE_MS = 2L
    }
}

/** The far end's decoded sound as mono samples at Airhand's rate, in pieces of [PIECE_MS]. */
internal class CallSound(private val rate: Int, private val sound: (ShortArray) -> Unit) : AudioTrackSink, AutoCloseable {
    private var piece = ShortArray(rate * PIECE_MS / 1_000)
    private var n = 0
    @Volatile private var closed = false

    override fun onData(data: ByteBuffer, bits: Int, sampleRate: Int, channels: Int, frames: Int, time: Long) {
        if (closed || bits != 16 || sampleRate % rate != 0) return
        val pcm = data.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
        val step = sampleRate / rate * channels
        // The model's voice is made at 24 kHz, so a mean of the doubled samples loses nothing that is heard.
        for (i in 0 until frames * channels / step) {
            var sum = 0
            for (k in 0 until step) sum += pcm.get(i * step + k)
            piece[n++] = (sum / step).toShort()
            if (n == piece.size) { sound(piece); piece = ShortArray(piece.size); n = 0 }
        }
    }

    override fun close() { closed = true }

    companion object { const val PIECE_MS = 20 }
}
