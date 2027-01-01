package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

class WebSocketFramesTest {
    private fun clientFrame(input: DataInputStream, op: Int): String {
        assertEquals(128 or op, input.readUnsignedByte())
        val code = input.readUnsignedByte()
        assertTrue(code >= 128)
        val size = when (code) {
            254 -> input.readUnsignedShort()
            255 -> input.readLong().toInt()
            else -> code - 128
        }
        val mask = ByteArray(4).also(input::readFully)
        val bytes = ByteArray(size).also(input::readFully)
        for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor mask[i % 4].toInt()).toByte()
        return bytes.decodeToString()
    }

    @Test fun fakeServerUpgradesAndInterleavesPingWithFragmentedUtf8ThenCloses() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val task = FutureTask {
                server.accept().use { peer ->
                    peer.soTimeout = 3000
                    val input = DataInputStream(peer.getInputStream())
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) header.append(input.readUnsignedByte().toChar())
                    val nonce = header.toString().substringAfter("Sec-WebSocket-Key: ").substringBefore("\r\n")
                    val digest = MessageDigest.getInstance("SHA-1").digest((nonce + WebSocketFrames.GUID).toByteArray())
                    val accept = Base64.getEncoder().encodeToString(digest)
                    val out = peer.getOutputStream()
                    out.write(("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\n" +
                        "Upgrade: websocket\r\nSec-WebSocket-Accept: $accept\r\n\r\n").toByteArray())
                    assertEquals("", clientFrame(input, 9))
                    out.write(byteArrayOf(-118, 0))
                    for (n in listOf(3, 126, 70_000)) assertEquals("a".repeat(n), clientFrame(input, 1))
                    out.write(byteArrayOf(1, 1, -62, -119, 1, 65, -128, 1, -93, -120, 2, 3, -24))
                    assertEquals("A", clientFrame(input, 10))
                    clientFrame(input, 8)
                    Unit
                }
            }
            thread(isDaemon = true) { task.run() }
            Socket(server.inetAddress, server.localPort).use { socket ->
                socket.soTimeout = 3000
                val wire = WebSocketFrames(socket.getInputStream(), socket.getOutputStream())
                wire.upgrade("", "/")
                wire.ping()
                for (n in listOf(3, 126, 70_000)) wire.send("a".repeat(n))
                assertEquals("£", wire.receive())
                assertThrows(EOFException::class.java) { wire.receive() }
                task.get()
            }
        }
    }

    @Test fun rejectsRedirectsBadHandshakeAndInvalidFrames() {
        fun wire(bytes: ByteArray) = WebSocketFrames(ByteArrayInputStream(bytes), ByteArrayOutputStream())
        for (status in listOf("302 Found", "101 Switching Protocols")) {
            val reply = "HTTP/1.1 $status\r\nUpgrade: websocket\r\nConnection: upgrade\r\nSec-WebSocket-Accept: bad\r\n\r\n"
            assertThrows(IllegalArgumentException::class.java) { wire(reply.toByteArray()).upgrade("", "/") }
        }
        for (bytes in listOf(byteArrayOf(-127, -128), byteArrayOf(-128, 0), byteArrayOf(9, 0),
            byteArrayOf(-126, 0), byteArrayOf(-127, 127, 0, 0, 0, 0, 1, 0, 0, 0))) {
            assertThrows(IllegalArgumentException::class.java) { wire(bytes).receive() }
        }
    }
}
