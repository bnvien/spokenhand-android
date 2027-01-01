package dev.airhand.phone

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import javax.net.ssl.HttpsURLConnection

/** Lab only: OpenAI's sign-in and models are a stand-in on the Mac (tools/chatgpt_lab.mjs), reached over "adb reverse". Only the shell can start it. */
internal object PlanLab {
    private var set = false

    fun run(phone: PhoneApp, what: String, words: String) {
        when (what) {
            "plan-on" -> {
                val port = words.toInt()
                if (!set) { set = true; URL.setURLStreamHandlerFactory { scheme -> if (scheme == "https") Handler(port) else null } }
                ChatGptDesk.testSite = "http://127.0.0.1:$port"
                PlannerSocket.testDial = { Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port) }
            }
        }
        android.util.Log.i("AirhandLab", "plan signed_in=${phone.subscription.signedIn} on=${phone.onSubscription} limit=${phone.limitReached} front=${phone.setupShowing}")
    }

    private class Handler(private val port: Int) : URLStreamHandler() {
        override fun openConnection(url: URL): URLConnection = Line(url, port)
    }

    /** One request over a plain line to the Mac, whatever https address was asked for. The stand-in learns the address from the Host line. */
    private class Line(url: URL, private val port: Int) : HttpsURLConnection(url) {
        private val headers = LinkedHashMap<String, String>()
        private val body = ByteArrayOutputStream()
        private var socket: Socket? = null
        private var status = 0
        private lateinit var input: InputStream
        override fun setRequestProperty(key: String, value: String) { headers[key] = value }
        override fun getOutputStream() = body
        override fun connect() = Unit
        override fun disconnect() { runCatching { socket?.close() } }
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = emptyArray<java.security.cert.Certificate>()
        override fun getResponseCode(): Int {
            if (status != 0) return status
            val line = Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).also { socket = it; it.soTimeout = readTimeout }
            line.getOutputStream().run {
                write("$requestMethod ${url.file} HTTP/1.0\r\nHost: ${url.host}\r\n${headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }}Content-Length: ${body.size()}\r\nConnection: close\r\n\r\n".toByteArray())
                write(body.toByteArray()); flush()
            }
            input = line.getInputStream().buffered()
            fun row() = buildString { while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) append(c.toChar()) } }
            status = row().split(' ').getOrNull(1)?.toInt() ?: throw java.io.IOException("Closed")
            while (row().isNotEmpty()) Unit
            return status
        }
        override fun getInputStream(): InputStream { responseCode; if (status >= 400) throw java.io.IOException("HTTP $status"); return input }
        override fun getErrorStream(): InputStream? = if (status >= 400) input else null
    }
}
