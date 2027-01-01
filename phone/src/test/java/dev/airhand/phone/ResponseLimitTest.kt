package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ResponseLimitTest {
    @Test fun anAnswerIsBoundedBeforeItIsRead() {
        val most = 131_072
        val input = ByteArray(most + 9) { 0x61 }.inputStream()
        assertThrows(Blocked::class.java) { OpenAI.readResponse(input) }
        assertEquals("one byte past the limit is enough to know", 8, input.available())
        assertEquals(most, OpenAI.readResponse(ByteArray(most) { 0x61 }.inputStream()).length)
        assertThrows(Blocked::class.java) { OpenAI.readResponse(byteArrayOf(-1).inputStream()) }
    }
}
