package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** The answer form is written with shared definitions to keep it short. These tests say what it allows. */
class AnswerFormTest {
    /** answer-form.txt was first written from the form of 4.7.0, which had no shared definitions. After a wanted change write it anew with
     * AIRHAND_UPDATE_GOLDEN=1 and read the difference: each line is an operation with every field, value and limit it may have. */
    @Test fun theFormAllowsExactlyTheseAnswers() {
        val golden = File("src/test/resources/answer-form.txt")
        if (System.getenv("AIRHAND_UPDATE_GOLDEN") == "1") golden.writeText(formTable())
        assertEquals(golden.readText(), formTable())
    }

    /** Both providers take definitions. OpenAI's planner was reported to refuse one within one within one, so none of them goes deeper than two. */
    @Test fun definitionsAreUsedAndNeverStandMoreThanTwoDeep() {
        val shared = LineWire.schema["\$defs"] as Map<*, *>
        fun names(part: Any?): List<String> = when (part) {
            is Map<*, *> -> listOfNotNull((part["\$ref"] as? String)?.removePrefix("#/\$defs/")) + part.values.flatMap(::names)
            is List<*> -> part.flatMap(::names)
            else -> emptyList()
        }
        fun deep(part: Any?): Int = names(part).maxOfOrNull { 1 + deep(shared[it]) } ?: 0
        assertEquals(shared.keys, (names(LineWire.schema - "\$defs") + shared.values.flatMap(::names)).toSet())
        assertEquals(2, deep(LineWire.schema - "\$defs"))
        // A closed choice stands in the form itself. Length limits are the only thing Anthropic does not take, and the phone checks them.
        assertTrue(EngineJson.write(LineWire.schema).length < 13_000)
    }
}
