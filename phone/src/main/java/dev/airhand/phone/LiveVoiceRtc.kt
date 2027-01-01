package dev.airhand.phone

import android.os.SystemClock
import java.io.InputStream
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/** Which connection a GPT Live call uses. */
internal object LiveConnection {
    /** On: one WebRTC connection with an empty video line for the camera. False here goes back to the WebSocket that carries
     * sound only, and the camera is then shown to the owner and sent nowhere. */
    @Volatile var webRtc = true

    /** Lab tests only: a line that stays on the phone, in place of the provider's. Null in normal use. */
    @Volatile internal var testLine: (() -> LiveVoiceTransport)? = null
        get() = if (BuildConfig.DEBUG) field else null

    fun open(phone: PhoneApp, rate: Int, camera: CallCamera? = null): LiveVoiceTransport =
        testLine?.invoke() ?: if (!webRtc) LiveVoiceSocket(phone) else phone.instant?.let { instant ->
            InstantLine(instant.lines::take, { LiveVoiceRtc(phone, rate) }, camera,
                { ms, job -> android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(job, ms) }, SystemClock::elapsedRealtime, instant::report)
        } ?: LiveVoiceRtc(phone, rate, camera)
    /** Only the new connection can carry the camera. On today's it is shown to the owner and goes nowhere. */
    fun camera(phone: PhoneService): LiveCamera = if (webRtc) CallCamera(phone) else PhoneCamera(phone)
}

/**
 * GPT Live over one WebRTC connection. Sound travels on its own line instead of inside JSON; every other message is the
 * same as on [LiveVoiceSocket], on the "oai-events" channel. Never reconnects.
 */
internal class LiveVoiceRtc(private val phone: PhoneApp, rate: Int, override var camera: CallCamera? = null) : HeldLine, CameraLine {
    private val wire = LiveVoiceWire(rate)
    @Volatile private var started = false
    /** The way to OpenAI's answer broke. A refusal, such as of the key, is something else. */
    @Volatile private var unreached = false
    private val permit = AccessWindow(SystemClock::elapsedRealtime) { phone.reachable() }
    private val closed = AtomicBoolean()
    @Volatile private var draining = false
    @Volatile private var raw = Socket()
    @Volatile private var hear: (ShortArray) -> Unit = {}
    private lateinit var receive: (String) -> Unit
    private lateinit var failed: (String) -> Unit
    internal val call = LiveCall(phone, rate, { if (!closed.get()) hear(it) }, ::received, {
        fail(StartWatch.words(if (it == "connect") "Couldn’t connect to GPT Live. Check your connection, key and model access."
            else "GPT Live lost its connection. Check the phone before retrying.", !started && (it != "connect" || unreached)))
    })

    private fun received(text: String) {
        receive(text)
        if (!started && EngineJson.read(text)?.get("type") == "session.started") { started = true; if (!closed.get()) camera?.attach(this) }
    }

    override fun share(ready: (((org.webrtc.VideoFrame) -> Unit)?) -> Unit) = call.share(ready)
    override fun unshare() = call.unshare()
    @Volatile override var pictures = false
        private set
    override fun note(on: Boolean) { if (on) pictures = true; send(wire.camera(on)) }

    override fun hear(sound: (ShortArray) -> Unit) { hear = sound }

    private var held: String? = null
    override fun prepare(first: String, gone: () -> Unit, done: (Long?, Boolean) -> Unit) {
        receive = {}
        var refused = false
        val told = AtomicBoolean()
        failed = { if (told.compareAndSet(false, true)) done(null, refused) else gone() }
        if (!phone.vault.configured) return fail("Add your OpenAI key in Setup.")
        held = first
        var holds = 0L
        call.hold({ offer ->
            try {
                dial().use { exchange(it, LiveCallRequest.body(first, offer), LiveCallRequest.HELD) }.also { holds = it.holdsMs ?: 0L }.sdp
            } catch (e: Exception) { refused = e is LiveCallRequest.Refused; throw e }
        }) { if (told.compareAndSet(false, true)) done(holds, false) }
    }

    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        this.receive = receive
        this.failed = failed
        if (held != null) {
            check(held == first)
            // It can have ended a moment ago.
            return if (closed.get()) failed("") else call.begin()
        }
        if (!phone.vault.configured) return fail("Add your OpenAI key in Setup.")
        val began = SystemClock.elapsedRealtime()
        // The line to OpenAI opens while the phone prepares its offer.
        val line = CompletableFuture<SSLSocket>()
        thread(name = "Live call line", isDaemon = true) { runCatching { dial() }.fold(line::complete, line::completeExceptionally) }
        call.open { offer ->
            val offered = SystemClock.elapsedRealtime()
            val answer = try { line.get(DIAL_S, TimeUnit.SECONDS).use { exchange(it, LiveCallRequest.body(first, offer)).sdp } } catch (e: Exception) {
                unreached = LiveCallRequest.broken(e)
                throw e
            }
            val offerMs = offered - began
            val answerMs = SystemClock.elapsedRealtime() - began
            TimingLog.i("AirhandVoice", "Live call offer_ms=$offerMs answer_ms=$answerMs")
            answer
        }
    }

    private fun dial(): SSLSocket {
        raw = Dial.connect(LiveCallRequest.HOST, 443, { raw = it }) { closed.get() }
        raw.tcpNoDelay = true
        val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, LiveCallRequest.HOST, 443, true) as SSLSocket
        tls.soTimeout = 15_000
        tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        tls.startHandshake()
        return tls
    }

    private fun exchange(tls: SSLSocket, body: ByteArray, path: String = LiveCallRequest.NOW): LiveCallRequest.Reply {
        val output = tls.outputStream.buffered()
        phone.vault.authorize(permit) { key ->
            output.write(LiveCallRequest.head(body.size, path))
            output.write(key)
            output.write("\r\n\r\n".toByteArray())
        }
        output.write(body)
        output.flush()
        val answer = LiveCallRequest.reply(tls.inputStream.buffered())
        check(permit.active())
        return answer
    }

    override fun microphone(samples: ShortArray): Boolean {
        if (closed.get() || draining) return true
        if (!phone.reachable()) fail("GPT Live lost its connection. Check the phone before retrying.")
        else call.microphone(samples)
        return true
    }

    override fun send(text: String) {
        if (closed.get() || draining && text != LiveVoiceWire.CLOSE) return
        if (text != LiveVoiceWire.CLOSE && !phone.reachable() || !call.send(text))
            fail("GPT Live lost its connection. Check the phone before retrying.")
    }

    override fun finish() {
        camera?.detach()
        send(LiveVoiceWire.CLOSE)
        draining = true
        call.unshare()
    }

    private fun fail(message: String) {
        if (closed.get()) return
        close()
        failed(message)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        camera?.detach()
        permit.close()
        runCatching { raw.close() }
        call.close()
    }

    private companion object { const val DIAL_S = 15L }
}

/** The one HTTPS request that starts a WebRTC session: our settings and offer out, OpenAI's answer back. */
internal object LiveCallRequest {
    const val HOST = "api.openai.com"
    /** The session starts with the request. */
    const val NOW = "/v1/live/sessions"
    /** The answer is kept, and the session starts when the phone uses it. */
    const val HELD = "/v1/live/connections"
    private const val MOST = 262_144

    /** [first] is the WebSocket's opening message. WebRTC agrees on the sound's format itself, so that part is left out. */
    fun body(first: String, offer: String): ByteArray {
        val session = (requireNotNull(EngineJson.read(first))["session"] as Map<*, *>).toMutableMap()
        session["audio"] = (session["audio"] as Map<*, *>).filterKeys { it != "format" }
        return EngineJson.write(mapOf("session" to session, "transport" to mapOf("type" to "webrtc", "sdp" to offer))).toByteArray()
    }

    /** Up to the key itself, which is written after it and never kept in a string. */
    fun head(length: Int, path: String = NOW) = ("POST $path HTTP/1.1\r\nHost: $HOST\r\nConnection: close\r\nAccept: application/json\r\n" +
        "Accept-Encoding: identity\r\nContent-Type: application/json\r\nContent-Length: $length\r\nAuthorization: Bearer ").toByteArray()

    /** The network failed, not the request. */
    fun broken(why: Throwable): Boolean = why is java.io.IOException || why is java.util.concurrent.TimeoutException ||
        why is java.util.concurrent.ExecutionException && why.cause?.let(::broken) == true

    /** OpenAI answered, and it was no: such as a wrong key or a model it does not give. */
    class Refused : IllegalArgumentException()
    /** [holdsMs]: how long a kept answer can be used, by OpenAI's own clock. */
    class Reply(val sdp: String, val holdsMs: Long?)
    fun answer(input: InputStream): String = reply(input).sdp

    fun reply(input: InputStream): Reply {
        var left = MOST
        fun byte(): Int { require(--left > 0); return input.read().also { if (it < 0) throw java.io.EOFException() } }
        fun line() = buildString { while (true) { val c = byte(); if (c == 13) { require(byte() == 10); break }; append(c.toChar()) } }
        line().split(" ", limit = 3).let {
            require(it[0] == "HTTP/1.1")
            if (it[1].startsWith("4") && it[1] !in setOf("408", "429")) throw Refused()
            require(it[1] in setOf("200", "201"))
        }
        val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        fun bytes(n: Int) = ByteArray(n.also { require(it in 0..left) }) { byte().toByte() }
        val body = if (headers["transfer-encoding"].equals("chunked", true)) {
            generateSequence { line().substringBefore(';').trim().toInt(16).takeIf { it > 0 }?.let { n -> bytes(n).also { line() } } }
                .fold(ByteArray(0), ByteArray::plus)
        } else bytes(requireNotNull(headers["content-length"]).toInt())
        val answer = requireNotNull(EngineJson.read(body.decodeToString()))
        val sdp = ((answer["transport"] as Map<*, *>)["sdp"] as String).also { require(it.startsWith("v=0")) }
        val now = headers["date"]?.let { runCatching { java.time.ZonedDateTime.parse(it, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull() }
        return Reply(sdp, (answer["expires_at"] as? Number)?.let { (it.toLong() - (now ?: (System.currentTimeMillis() / 1_000))) * 1_000 })
    }
}
