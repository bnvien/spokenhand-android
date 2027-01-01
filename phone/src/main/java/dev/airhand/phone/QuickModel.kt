package dev.airhand.phone

/**
 * The models that can be the decision model, in the order of the list in Setup. Both get the same questions in the same words
 * ([QuickChoice]); here is only what differs between them: the form of a question and an answer, and [sure], the confidence
 * from which the phone may make the move. The limits belong to the words (docs/skills.md).
 */
internal enum class QuickModel(val id: String, val title: String, val slot: KeySlot, val sure: Double) {
    LUNA("gpt-6-luna", "OpenAI Decisions API", KeySlot.OPENAI, 0.85) {
        override fun body(facts: Map<String, Any?>, questions: List<Question>) = linkedMapOf("model" to id,
            "input" to listOf(linkedMapOf("role" to "user", "content" to listOf(linkedMapOf("type" to "input_json", "data" to facts)))),
            "questions" to questions.map { q ->
                if (q.options == null) linkedMapOf("type" to "predicate", "name" to q.name, "instructions" to q.words)
                else linkedMapOf("type" to "choice", "name" to q.name, "instructions" to q.words, "choices" to q.options.map { (value, what) -> linkedMapOf("value" to value, "description" to what) })
            })
        override fun answers(reply: Map<String, Any?>) = (reply["answers"] as List<*>).filterIsInstance<Map<*, *>>().associateBy { it["name"] }
        override fun yes(answer: Map<*, *>?) = answer?.takeIf { it["type"] == "predicate" }?.get("probability")
    },
    GEMINI("gemini-decision-2", "Gemini Decision 2", KeySlot.GOOGLE, 0.7) {
        override fun body(facts: Map<String, Any?>, questions: List<Question>) = linkedMapOf("model" to id, "input" to EngineJson.write(facts),
            "questions" to questions.associate { q ->
                q.name to if (q.options == null) linkedMapOf("type" to "noul", "instructions" to q.words) else linkedMapOf("type" to "choice", "instructions" to q.words, "criteria" to q.options)
            })
        override fun answers(reply: Map<String, Any?>) = (reply["answers"] as Map<*, *>).mapValues { it.value as? Map<*, *> ?: emptyMap<Any?, Any?>() }
        override fun yes(answer: Map<*, *>?) = answer?.takeIf { it["type"] == "noul" }?.get("noul")
    };

    /** [options]: what can be chosen, each with what it means. Without them it is a yes or no. */
    class Question(val name: String, val words: String, val options: Map<String, String>? = null)

    abstract fun body(facts: Map<String, Any?>, questions: List<Question>): Map<String, Any?>
    /** Each answer by the name of its question. */
    abstract fun answers(reply: Map<String, Any?>): Map<out Any?, Map<*, *>>
    /** How likely a yes is, as it stands in the answer. */
    abstract fun yes(answer: Map<*, *>?): Any?

    companion object {
        fun stored(id: String?) = entries.find { it.id == id } ?: LUNA
    }
}
