package dev.airhand.phone

/** Where Anthropic is asked and what every request carries. The request itself is [ClaudeLine]'s. */
internal object AnthropicFormat {
    const val URL = "https://api.anthropic.com/v1/messages"
    fun headers(key: String?) = mapOf("x-api-key" to checkNotNull(key), "anthropic-version" to "2026-10-21")
}

/** Plain JSON for engines, so that requests and replies can be tested without a phone. */
internal object EngineJson {
    fun write(value: Any?): String = StringBuilder().also { write(value, it) }.toString()

    private fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is String -> out.append(ScreenJson.quote(value))
            is Boolean, is Int, is Long -> out.append(value)
            is Double -> out.append(value.also { require(it.isFinite()) })
            is Map<*, *> -> value.entries.forEachIndexed { i, (k, v) ->
                out.append(if (i == 0) "{" else ",").append(ScreenJson.quote(k as String)).append(':')
                write(v, out)
            }.also { out.append(if (value.isEmpty()) "{}" else "}") }
            is List<*> -> value.forEachIndexed { i, v ->
                out.append(if (i == 0) "[" else ",")
                write(v, out)
            }.also { out.append(if (value.isEmpty()) "[]" else "]") }
            else -> error("Unsupported value")
        }
    }

    /** An object from outside the app. Whole numbers become Int, as AgentWire expects. Null if it is not one. */
    @Suppress("UNCHECKED_CAST")
    fun read(text: String, strict: Boolean = false): Map<String, Any?>? {
        // The shared reader recurses, so bound the nesting first.
        var depth = 0
        var quoted = false
        var at = 0
        while (at < text.length) {
            when (val c = text[at]) {
                '\\' -> if (quoted) at++
                '"' -> quoted = !quoted
                '{', '[' -> if (!quoted && ++depth > 40) return null
                '}', ']' -> if (!quoted) depth--
                else -> if (!quoted && c.isLetter() && c !in "truefalsn" && c !in "eE") return null
            }
            at++
        }
        return runCatching { whole(ScreenJson.parse(text, strict)) as? Map<String, Any?> }.getOrNull()
    }

    private fun whole(value: Any?): Any? = when (value) {
        is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else value
        is Map<*, *> -> value.mapValues { whole(it.value) }
        is List<*> -> value.map(::whole)
        else -> value
    }
}
