package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AccessTest {
    private var clock = 100L
    private var awake = true
    private val permit = AccessWindow({ clock }, { awake })

    @Test fun expiresWithoutExtension() {
        clock += AccessWindow.LIFETIME - 1
        assertTrue(permit.active())
        clock += 1
        assertFalse(permit.active())
        clock = 100L
        assertFalse(permit.active())
    }

    @Test fun lockOrClockRollbackInvalidatesPermanently() {
        awake = false
        assertFalse(permit.active())
        awake = true
        assertFalse(permit.active())
        val second = AccessWindow({ clock }, { awake })
        clock--
        assertFalse(second.active())
    }

    @Test fun stopCancelsOnlyTheCurrentCallAndRejectsLateUse() {
        val calls = mutableListOf<Int>()
        permit.bind { calls.add(1) }
        assertThrows(IllegalStateException::class.java) { permit.bind { calls.add(3) } }
        permit.unbind()
        permit.bind { calls.add(2) }
        permit.close()
        permit.close()
        assertEquals(listOf(2), calls)
        assertThrows(IllegalStateException::class.java) { permit.bind { } }
        assertFalse(permit.active())
    }

    @Test fun rejectsMalformedKeysBeforeStorage() {
        for (bad in listOf("", "key", "sk-short", "sk-" + "a".repeat(40) + "\n",
            "sk-" + "a".repeat(510), "sk-" + "a".repeat(30) + " secret")) {
            assertFalse(DeviceKey.valid(bad.toByteArray()))
        }
        assertTrue(DeviceKey.valid(("sk-" + "zA1_-".repeat(34)).toByteArray()))
    }
}
