package dev.airhand.phone

import android.os.SystemClock
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

internal interface LiveVoiceTransport : AutoCloseable {
    fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit)
    fun send(text: String)
    fun finish()
    /** Takes the microphone's sound on the connection's own line. False: the sound goes out as messages. */
    fun microphone(samples: ShortArray): Boolean = false
    /** Where the far end's sound goes when it does not come as messages. Set before [connect]. */
    fun hear(sound: (ShortArray) -> Unit) = Unit
    /** The far end has seen the owner's camera in this call. */
    val pictures get() = false
}

/** Never reconnect or replay a task whose result might have been lost. */
internal class LiveVoiceSocket(private val phone: PhoneApp) : LiveVoiceTransport {
    @Volatile private var raw = Socket()
    private val permit = AccessWindow(SystemClock::elapsedRealtime) { phone.reachable() }
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(100))
    /** No silence limit. A ping every [PING_S] seconds draws a pong, so a quiet session never reaches the read
     *  timeout below; a connection that has really died still does. */
    private val keepAlive = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { Thread(it, "Live voice ping").apply { isDaemon = true } }
    private val closed = AtomicBoolean()
    @Volatile private var draining = false
    private lateinit var frames: WebSocketFrames
    private lateinit var failed: (String) -> Unit

    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        this.failed = failed
        writer.execute {
            try {
                if (!phone.vault.configured) return@execute fail("Add your OpenAI key in Setup.")
                val host = "api.openai.com"
                raw = Dial.connect(host, 443, { raw = it }) { closed.get() }
                raw.tcpNoDelay = true
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, host, 443, true) as SSLSocket
                tls.soTimeout = 10_000
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                val input = tls.inputStream.buffered()
                val output = tls.outputStream
                val upgrade = LiveVoiceUpgrade()
                phone.vault.authorize(permit) { key -> upgrade.request(output, key) }
                upgrade.verify(input)
                check(permit.active())
                frames = WebSocketFrames(input, output)
                frames.send(first)
                tls.soTimeout = 60_000
                keepAlive.scheduleWithFixedDelay(::ping, PING_S, PING_S, TimeUnit.SECONDS)
                thread(name = "Live voice events", isDaemon = true) {
                    try {
                        while (!closed.get()) receive(frames.receive())
                    } catch (_: Exception) {
                        fail("GPT Live disconnected. Check the phone before retrying.")
                    }
                }
            } catch (_: Exception) {
                fail("Couldn’t connect to GPT Live. Check your connection, key and model access.")
            }
        }
    }

    override fun send(text: String) {
        if (closed.get() || draining && text != LiveVoiceWire.CLOSE) return
        try {
            writer.execute {
                if (closed.get() || draining && text != LiveVoiceWire.CLOSE) return@execute
                try {
                    if (text != LiveVoiceWire.CLOSE) check(phone.reachable())
                    frames.send(text)
                } catch (_: Exception) {
                    fail("GPT Live lost its connection. Check the phone before retrying.")
                }
            }
        } catch (_: RejectedExecutionException) {
            fail("GPT Live couldn’t keep up with the microphone.")
        }
    }

    private fun ping() {
        if (closed.get() || draining) return
        try {
            writer.execute {
                if (!closed.get() && !draining) try { frames.ping() } catch (_: Exception) {
                    fail("GPT Live lost its connection. Check the phone before retrying.")
                }
            }
        } catch (_: RejectedExecutionException) { /* The microphone queue is full; the next ping tries again. */ }
    }

    override fun finish() {
        draining = true
        writer.queue.clear()
        send(LiveVoiceWire.CLOSE)
    }

    private fun fail(message: String) {
        if (!closed.get()) {
            close()
            failed(message)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        permit.close()
        runCatching { raw.close() }
        writer.shutdownNow()
        keepAlive.shutdownNow()
    }

    private companion object { const val PING_S = 25L }
}

/** Live's own upgrade: the key goes out as bytes and never becomes a text. After it both lines speak [WebSocketFrames]. */
internal class LiveVoiceUpgrade {
    private val nonce = Base64.getEncoder().encodeToString(ByteArray(16).also(SecureRandom()::nextBytes))

    fun request(output: OutputStream, key: ByteArray) {
        val prefix = "GET /v1/live/sessions HTTP/1.1\r\nHost: api.openai.com\r\n" +
            "Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\n" +
            "Sec-WebSocket-Key: $nonce\r\nAuthorization: Bearer "
        output.write(prefix.toByteArray())
        output.write(key)
        output.write("\r\n\r\n".toByteArray())
        output.flush()
    }

    fun verify(input: InputStream) {
        var remaining = 16_384
        fun line() = buildString {
            while (true) {
                require(--remaining > 0)
                val c = input.read()
                if (c == 13) {
                    require(input.read() == 10)
                    break
                }
                require(c in 32..126 || c == 9)
                append(c.toChar())
            }
        }
        require(line().split(" ", limit = 3).take(2) == listOf("HTTP/1.1", "101"))
        val headers = mutableMapOf<String, String>()
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            require(':' in header)
            val name = header.substringBefore(':').lowercase()
            val value = header.substringAfter(':').trim()
            if (name in setOf("upgrade", "connection", "sec-websocket-accept"))
                require(headers.put(name, value) == null)
            require(name != "sec-websocket-extensions" && name != "sec-websocket-protocol")
        }
        require(headers["upgrade"].equals("websocket", true))
        require(headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", true) } == true)
        val digest = MessageDigest.getInstance("SHA-1").digest((nonce + WebSocketFrames.GUID).toByteArray())
        require(headers["sec-websocket-accept"] == Base64.getEncoder().encodeToString(digest))
    }
}
