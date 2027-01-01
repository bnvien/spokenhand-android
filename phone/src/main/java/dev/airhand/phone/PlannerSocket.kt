package dev.airhand.phone

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** A line that stays open to a model: one text out, one text in. */
internal interface ModelLink : AutoCloseable {
    val lastReceived: Long
    fun connect()
    fun send(text: String)
    fun ping()
    fun receive(): String
}

/** The planner's line to OpenAI. One fixed TLS endpoint, UTF-8 JSON frames only. Closing the raw socket interrupts
 * a blocked handshake, read or write without waiting for the writer lock on main. */
internal class PlannerSocket(private val vault: DeviceKey, private val permit: AccessWindow,
                              private val path: String = RESPONSES,
                              /** The owner's subscription in place of the key. */ private val plan: ChatGpt? = null) : ModelLink {
    @Volatile private var raw = Socket()
    @Volatile private var shut = false
    private lateinit var frames: WebSocketFrames
    @Volatile override var lastReceived = 0L
        private set

    override fun connect() {
        val endpoint = "api.openai.com"
        val begin = android.os.SystemClock.elapsedRealtime()
        fun at() = android.os.SystemClock.elapsedRealtime() - begin
        var dialed = 0L
        val tls = testDial?.invoke()?.also { raw = it } ?: run {
            raw = Dial.connect(endpoint, 443, { raw = it }) { shut }
            raw.tcpNoDelay = true
            dialed = at()
            ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, endpoint, 443, true) as SSLSocket).apply {
                soTimeout = 10_000
                sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                startHandshake()
            }
        }
        val secured = at()
        check(permit.active())
        frames = WebSocketFrames(tls.inputStream, tls.outputStream) {
            lastReceived = android.os.SystemClock.elapsedRealtime()
        }
        if (plan != null) {
            var token = ""
            plan.authorize(permit) { token = it }
            try { frames.upgrade(token, path, why = true) } catch (problem: UpgradeRefused) { throw plan.refused(problem.status, problem.code, token, permit) }
        } else vault.authorize(permit) { bytes ->
            val key = String(bytes, Charsets.US_ASCII)
            require(key.length in 8..4096 && key.all { it.code in 33..126 })
            frames.upgrade(key, path)
        }
        tls.soTimeout = 90_000
        TimingLog.i("AirhandVoice", "Planner connect: dial=${dialed}ms tls=${secured}ms upgraded=${at()}ms")
    }

    override fun send(text: String) = frames.send(text)
    override fun ping() = frames.ping()
    override fun receive() = frames.receive()
    override fun close() {
        shut = true
        permit.close()
        runCatching { raw.close() }
    }

    companion object {
        const val RESPONSES = "/v1/responses"
        /** Instrumented lab only: a line to a stand-in. */
        @Volatile internal var testDial: (() -> Socket)? = null
            get() = if (BuildConfig.DEBUG) field else null
    }
}

/** The provider answered the connection request with an HTTP status instead of opening it. [code]: its word for why, if it was read. */
internal class UpgradeRefused(val status: Int, val code: String? = null) : IllegalArgumentException("HTTP $status")

/** RFC 6455. No redirects, compression or extensions. One reader, one writer plus control replies. */
internal class WebSocketFrames(input: InputStream, output: OutputStream, private val received: () -> Unit = {}) {
    private val reader = DataInputStream(input.buffered())
    private val writer = DataOutputStream(output.buffered())
    private val random = SecureRandom()

    /** [why]: when refused, the reason is read too. */
    fun upgrade(secret: String, path: String, why: Boolean = false) {
        val key = Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))
        writer.writeBytes("GET $path HTTP/1.1\r\nHost: api.openai.com\r\n" +
            "Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\n" +
            "Sec-WebSocket-Key: $key\r\nAuthorization: Bearer $secret\r\n\r\n")
        writer.flush()
        var left = 16_384
        fun line() = buildString {
            while (true) {
                require(--left > 0)
                val c = reader.readUnsignedByte()
                if (c == 13) { require(reader.readUnsignedByte() == 10); break }
                append(c.toChar())
            }
        }
        val (version, status) = line().split(" ", limit = 3).also { require(it.size >= 2) }
        require(version == "HTTP/1.1")
        val headers = mutableMapOf<String, String>()
        if (status != "101" && !why) throw UpgradeRefused(status.toIntOrNull() ?: 0)
        while (true) {
            val text = line()
            if (text.isEmpty()) break
            require(':' in text)
            headers[text.substringBefore(':').lowercase()] = text.substringAfter(':').trim()
        }
        if (status != "101") throw UpgradeRefused(status.toIntOrNull() ?: 0, runCatching {
            val body = ByteArray(checkNotNull(headers["content-length"]).toInt().also { require(it in 1..left) }).also(reader::readFully)
            (EngineJson.read(body.decodeToString())?.get("error") as? Map<*, *>)?.get("code") as? String
        }.getOrNull())
        require(headers["upgrade"].equals("websocket", true) &&
            headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", true) } == true &&
            "sec-websocket-extensions" !in headers && "sec-websocket-protocol" !in headers)
        val hash = MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray())
        require(headers["sec-websocket-accept"] == Base64.getEncoder().encodeToString(hash))
    }

    fun send(text: String) = write(1, text.toByteArray())
    fun ping() = write(9, ByteArray(0))

    @Synchronized private fun write(opcode: Int, bytes: ByteArray) {
        require(bytes.size <= LIMIT)
        writer.writeByte(128 or opcode)
        when {
            bytes.size < 126 -> writer.writeByte(128 or bytes.size)
            bytes.size <= 65535 -> { writer.writeByte(254); writer.writeShort(bytes.size) }
            else -> { writer.writeByte(255); writer.writeLong(bytes.size.toLong()) }
        }
        val mask = ByteArray(4).also(random::nextBytes)
        writer.write(mask)
        for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor mask[i % 4].toInt()).toByte()
        writer.write(bytes)
        writer.flush()
    }

    fun receive(): String {
        val data = ByteArrayOutputStream()
        var first = true
        while (true) {
            val header = reader.readUnsignedByte()
            val length = reader.readUnsignedByte()
            val end = header and 128 != 0
            val op = header and 15
            require(header and 112 == 0 && length < 128)
            val size = when (length) {
                126 -> reader.readUnsignedShort().also { require(it >= 126) }
                127 -> reader.readLong().also { require(it in 65536..LIMIT.toLong()) }.toInt()
                else -> length
            }
            if (op >= 8) require(end && size <= 125)
            require(size <= LIMIT - data.size())
            val bytes = ByteArray(size).also(reader::readFully)
            received()
            when (op) {
                8 -> { require(size != 1); write(8, bytes); throw EOFException() }
                9 -> write(10, bytes)
                10 -> Unit
                else -> {
                    require(op == if (first) 1 else 0)
                    first = false
                    data.write(bytes)
                    if (end) return data.toByteArray().decodeToString(throwOnInvalidSequence = true)
                }
            }
        }
    }

    companion object {
        const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val LIMIT = 1_048_576
    }
}
