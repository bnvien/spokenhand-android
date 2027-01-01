package dev.airhand.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory

/**
 * After a connection was lost: is there a network to ask again on? Android itself says which ones there are. Like
 * [CallNetwork] it counts the real networks, not the default one: with a VPN on, the default stays the same when Wi-Fi goes.
 * [watch] reports each network that is there, comes or goes, and returns what ends that.
 */
internal class NextNetwork(private val settleMs: Long = SETTLE_MS, private val waitMs: Long = WAIT_MS,
                           private val watch: (up: (Any) -> Unit, gone: (Any) -> Unit) -> () -> Unit) {
    private class News(val network: Any?, val up: Boolean = false)

    /** Blocking, off the main thread. False when none came in time, or as soon as [permit] ends. */
    fun await(permit: AccessWindow): Boolean {
        val news = LinkedBlockingQueue<News>()
        try { permit.bind { news.put(News(null)) } } catch (_: IllegalStateException) { return false }
        var stop: (() -> Unit)? = null
        try {
            stop = try { watch({ news.put(News(it, up = true)) }, { news.put(News(it)) }) } catch (_: RuntimeException) { return false }
            val up = mutableSetOf<Any>()
            val began = System.nanoTime()
            while (true) {
                val passed = (System.nanoTime() - began) / 1_000_000
                if (passed >= waitMs || passed >= settleMs && up.isNotEmpty()) return up.isNotEmpty()
                val next = news.poll((if (up.isEmpty()) waitMs else settleMs) - passed, TimeUnit.MILLISECONDS) ?: continue
                val network = next.network ?: return false
                if (next.up) up += network else up -= network
            }
        } finally {
            stop?.invoke()
            permit.unbind()
        }
    }

    companion object {
        /** The connection breaks a moment before Android says that its network went, and before another one takes over. */
        const val SETTLE_MS = CallNetwork.GONE_MS
        /** Mobile data needs a second or two to come up. A longer loss ends the lookup as before. */
        const val WAIT_MS = 5_000L

        fun of(context: Context) = NextNetwork { up, gone ->
            val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = up(network)
                override fun onLost(network: Network) = gone(network)
            }
            manager.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback);
            { manager.unregisterNetworkCallback(callback) }
        }
    }
}

/** A question whose connection was lost on the way is asked once more, never twice. Nothing of the first answer is kept. */
internal object SecondTry {
    /** [lost]: before the wait for a network. [ready]: the last word before the second try. */
    fun <T> ask(permit: AccessWindow, network: NextNetwork, lost: () -> Unit, ready: () -> Boolean, question: (again: Boolean) -> T): T =
        try { question(false) } catch (problem: Blocked) {
            if (!problem.lost || !permit.active()) throw problem
            lost()
            if (!network.await(permit) || !permit.active() || !ready()) throw problem
            question(true)
        }
}

/** Android shares open connections between requests with the same socket factory. One of its own never gets a shared one, which
 * may still belong to the network that went. */
internal open class OwnSockets(private val real: SSLSocketFactory) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = real.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = real.supportedCipherSuites
    override fun createSocket(): Socket = real.createSocket()
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket = real.createSocket(s, host, port, autoClose)
    override fun createSocket(host: String, port: Int): Socket = real.createSocket(host, port)
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = real.createSocket(host, port, local, localPort)
    override fun createSocket(host: InetAddress, port: Int): Socket = real.createSocket(host, port)
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = real.createSocket(host, port, local, localPort)
}
