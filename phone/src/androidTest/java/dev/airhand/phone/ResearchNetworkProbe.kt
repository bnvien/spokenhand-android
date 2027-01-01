package dev.airhand.phone

import android.app.Instrumentation
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.SystemClock
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLStreamHandler
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/**
 * Free, lab only: the shipped lookup over real sockets while the emulator really changes its network. Every connection
 * goes to the stand-in provider of tools/network_change.py on the Mac, whose certificate is the only one trusted here, so
 * nothing can reach the real one. The key is made up. Reports counts, times and invented words only.
 */
internal class ResearchNetworkProbe(private val probe: Instrumentation, private val shell: (String) -> String, private val report: Bundle,
                                    private val port: Int, private val certificate: String) {
    private val phone = probe.targetContext.applicationContext as PhoneApp
    private val networks = phone.getSystemService(ConnectivityManager::class.java)

    /** Android's own connections, sent through the stand-in as their proxy. Once in a process, so nothing can undo it. */
    private fun provider() {
        val real = URL("https://api.openai.com/v1/responses")
        val stand = Proxy(Proxy.Type.HTTP, InetSocketAddress("10.0.2.2", port))
        URL.setURLStreamHandlerFactory { protocol ->
            if (protocol != "https") null else object : URLStreamHandler() {
                override fun openConnection(url: URL) = real.also { check(url.toString() == it.toString()) }.openConnection(stand)
            }
        }
    }

    private fun kind() = networks.getNetworkCapabilities(networks.activeNetwork)?.let {
        if (it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) "wifi" else if (it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) "mobile" else "other" } ?: "none"
    private fun until(ms: Long, done: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (!done()) { if (SystemClock.uptimeMillis() > end) return false; SystemClock.sleep(50) }
        return true
    }
    private fun restore() {
        shell("svc data enable"); shell("svc wifi enable")
        check(until(30_000) { kind() == "wifi" }) { "No Wi-Fi" }
        SystemClock.sleep(2_000)
    }

    fun run() {
        check(!phone.vault.configured) { "A key is in place" }
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("lab", CertificateFactory.getInstance("X.509").generateCertificate(Base64.getUrlDecoder().decode(certificate).inputStream()))
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory)
        provider()
        // Says why when the stand-in cannot be reached at all.
        restore()
        report.putString("open", runCatching { (URL("https://api.openai.com/v1/responses").openConnection() as HttpsURLConnection).run {
            connectTimeout = 5_000; readTimeout = 5_000
            report.putString("kind", javaClass.name)
            try { connect(); "ok" } finally { disconnect() }
        } }.getOrElse { generateSequence(it) { e -> e.cause }.joinToString(" < ") { e -> e.javaClass.simpleName + " " + e.message.orEmpty().take(160) } })
        if (report.getString("open") != "ok") error("The stand-in is out of reach")
        phone.vault.save(("sk-" + "lab-".repeat(8)).toByteArray())
        try {
            val deep = { name: String -> Act.Research("Lab question $name", "") }
            scene("deep", deep("deep")) { shell("svc wifi disable") }
            scene("light", Act.Research("Lab question light", kind = ResearchKind.QUICK, answer = false)) { shell("svc wifi disable") }
            // The provider ends the connection while the network stays.
            scene("cut", deep("cut")) { }
            // Mobile data comes up only after a while.
            scene("later", deep("later")) { shell("svc data disable"); shell("svc wifi disable"); SystemClock.sleep(2_000); shell("svc data enable") }
            // No network comes back in time.
            scene("none", deep("none")) { shell("svc data disable"); shell("svc wifi disable") }
            // Stop between the two tries.
            scene("stop", deep("stop")) { permit -> shell("svc data disable"); shell("svc wifi disable"); SystemClock.sleep(1_500); permit.close() }
            // Stop during the second try.
            scene("stop_second", deep("stop_second")) { permit -> shell("svc wifi disable"); SystemClock.sleep(6_000); permit.close() }
        } finally { phone.vault.eraseStoredKey(); restore() }
    }

    private fun scene(name: String, step: Act.Lookup, change: (AccessWindow) -> Unit) {
        restore()
        val task = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
        val permit = task.child()
        val notes = mutableListOf<Long>()
        val began = SystemClock.elapsedRealtime()
        val said = JSONObject().put("from", kind())
        var changed = 0L
        var stopped = 0L
        val changer = thread { SystemClock.sleep(4_000); changed = SystemClock.elapsedRealtime(); change(permit); stopped = SystemClock.elapsedRealtime() }
        val answer = runCatching { phone.model.search(step, permit, { synchronized(notes) { notes += SystemClock.elapsedRealtime() - began } }, null) }
        val ended = SystemClock.elapsedRealtime()
        changer.join()
        report.putString("net_$name", said.put("to", kind()).put("answer", answer.getOrNull()?.text ?: "none")
            .put("error", (answer.exceptionOrNull() as? Blocked)?.explanation ?: answer.exceptionOrNull()?.javaClass?.simpleName ?: "none")
            .put("ms", ended - began).put("after_change_ms", ended - changed).put("after_stop_ms", ended - stopped).put("notes_ms", notes.toString()).toString())
        permit.close(); task.close()
    }
}
