package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class KeySlotTest {
    private fun ok(value: String, slot: KeySlot) = DeviceKey.valid(value.toByteArray(), slot)

    @Test fun eachSlotTakesOnlyItsOwnKindOfKey() {
        val keys = mapOf(KeySlot.OPENAI to "sk-proj-" + "aB3_".repeat(10), KeySlot.ANTHROPIC to "sk-ant-api03-" + "aB3_".repeat(10),
            KeySlot.GOOGLE to "AQ." + "aB3_-".repeat(10))
        for ((slot, key) in keys) for ((other, value) in keys)
            if (slot == other) assertTrue("$slot", ok(value, slot))
            else assertFalse("$other in $slot", ok(value, slot))
        assertTrue("The older kind", ok("AIza" + "aB3_-".repeat(7), KeySlot.GOOGLE))
        for (slot in KeySlot.entries) for (bad in listOf("", "short", "sk-ant-" + "é".repeat(20), "a b".repeat(20), "a".repeat(513)))
            assertFalse(ok(bad, slot))
        assertEquals(KeySlot.entries.size, KeySlot.entries.map { it.suffix }.toSet().size)
        assertFalse("What a version before 1.0 left there is no key of today", KeySlot.entries.any { it.suffix in setOf("-google", "-mac") })
    }
}

class EngineJsonTest {
    @Test fun roundTripAndHostileInput() {
        val text = "Line\n\"quoted\" \\ 時間 { [ 🚲"
        val value = mapOf("a" to listOf(1, true, null, text), "b" to emptyMap<String, Any>(), "c" to emptyList<Any>(), "d" to -3)
        assertEquals(value, EngineJson.read(EngineJson.write(value)))
        assertEquals(5_000_000_000L, EngineJson.read("""{"n":5000000000}""")!!["n"])
        for (bad in listOf("", "[]", "1", "{", "{\"a\":}", "{\"a\":1}x", "{\"a\":" + "[".repeat(90_000), "{\"a\":<html>}", "{\"a\":\"b"))
            assertNull(bad.take(20), EngineJson.read(bad))
        // Brackets inside words are not nesting.
        assertNotNull(EngineJson.read("{\"a\":\"" + "[".repeat(500) + "\"}"))
    }
}
