package dev.airhand.phone

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * On one Wi-Fi the phone resolved api.openai.com to an IPv6 address that never answered, and the
 * voice connection hung on it until the owner gave up. Try every address, IPv4 first, a few seconds each.
 */
internal object Dial {
    private const val EACH_MS = 3_000

    /** Connects a new socket; [use] gets each attempt's socket first, so the caller's close() can interrupt it. */
    fun connect(host: String, port: Int, use: (Socket) -> Unit, closed: () -> Boolean): Socket {
        val addresses = InetAddress.getAllByName(host).sortedBy { if (it is Inet4Address) 0 else 1 }
        var last: Exception? = null
        for (address in addresses) {
            if (closed()) break
            val socket = Socket()
            use(socket)
            try {
                socket.connect(InetSocketAddress(address, port), EACH_MS)
                return socket
            } catch (e: Exception) {
                last = e
                runCatching { socket.close() }
            }
        }
        throw last ?: java.net.SocketException("Socket closed")
    }
}
