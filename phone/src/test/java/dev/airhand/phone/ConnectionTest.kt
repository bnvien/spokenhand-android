package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class ConnectionTest {
    private class Fake(val status: Int) : HttpURLConnection(URL("https://example.invalid/")) {
        var closed = false
        var dropped = false
        val stream = object : ByteArrayInputStream(byteArrayOf()) {
            override fun close() { closed = true }
        }
        override fun connect() = error("No network")
        override fun disconnect() { dropped = true }
        override fun usingProxy() = false
        override fun getResponseCode(): Int {
            assertEquals("HEAD", requestMethod)
            assertFalse(instanceFollowRedirects || doOutput || useCaches)
            assertTrue(requestProperties.isEmpty())
            assertTrue(connectTimeout in 1..1500 && readTimeout in 1..1500)
            if (status == 0) throw IOException()
            return status
        }
        override fun getInputStream() = stream
        override fun getErrorStream() = stream
    }

    @Test fun warmupIsAnonymousAndRetainsTheSocketForReuse() {
        for (status in listOf(200, 302, 401, 405)) {
            val connection = Fake(status)
            OpenAI.prepare(connection)
            assertTrue(connection.closed)
            assertFalse(connection.dropped)
        }
        val failed = Fake(0)
        assertThrows(IOException::class.java) { OpenAI.prepare(failed) }
        assertTrue(failed.dropped)
    }

    @Test fun drainStreamTrailerWithoutAnnouncingAnotherAction() {
        val terminal = """{"type":"response.completed","response":{}}"""
        val bytes = ("data: $terminal\n\n" + "ignored".repeat(900)).byteInputStream()
        assertEquals(terminal, ResponseStream.read(bytes) { fail("Already complete") })
        assertEquals(0, bytes.available())
    }
}
