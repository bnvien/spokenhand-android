package dev.airhand.phone

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * tools/claude_parity.py builds the planner's opening question from the app's own rules, for OpenAI and for Claude. This test
 * builds the same questions through the live planner line and compares the hashes of both in one sorted, compact JSON form.
 */
class ClaudeParityTest {
    private val golden = File("../tools/claude_parity_golden.json")

    // Python's json.dumps(ensure_ascii=False, separators=(",", ":"), sort_keys=True).
    private fun canonical(value: Any?): String = when (value) {
        null -> "null"
        is String -> buildString {
            append('"')
            for (c in value) when (c) {
                '"', '\\' -> append('\\').append(c)
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
            append('"')
        }
        is Map<*, *> -> value.entries.sortedBy { it.key as String }
            .joinToString(",", "{", "}") { (k, v) -> canonical(k) + ":" + canonical(v) }
        is List<*> -> value.joinToString(",", "[", "]") { canonical(it) }
        is Boolean, is Int, is Long -> value.toString()
        else -> error("Unexpected value")
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun theMacToolsBuildTheQuestionThePhoneSends() {
        val cases = checkNotNull(EngineJson.read(golden.readText()))["cases"] as List<Map<String, Any?>>
        assertEquals(9, cases.size)
        for (case in cases) {
            val planner = checkNotNull(LineProfile.find(case["planner"] as String))
            val picture = (case["screen"] as String?)?.let { File("src/test/resources/screens/$it.jpg").readBytes() }
            val sent = canonical(planner.provider.question(planner, ScreenView("app", "App", emptyList()), case["text"] as String, picture,
                null, planner.speed, true, "image/jpeg", planner.effort, null, set = Skills.now()))
            val hash = MessageDigest.getInstance("SHA-256").digest(sent.toByteArray()).joinToString("") { "%02x".format(it) }
            assertEquals("${case["name"]} ${case["planner"]}", case["sha256"], hash)
        }
    }
}
