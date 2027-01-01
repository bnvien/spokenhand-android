package dev.airhand.phone

/** The planner's answer form with its shared definitions written out in every place, as an answer has to follow it. */
internal fun written(schema: Map<*, *> = LineWire.schema): Map<*, *> {
    val shared = schema["\$defs"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
    fun whole(part: Any?): Any? = when {
        part is List<*> -> part.map(::whole)
        part !is Map<*, *> -> part
        "\$ref" in part -> {
            check(part.size == 1) { "Something stands beside ${part["\$ref"]}" }
            whole(checkNotNull(shared[(part["\$ref"] as String).removePrefix("#/\$defs/")]) { "No such definition: ${part["\$ref"]}" })
        }
        "const" in part -> part - "const" + ("enum" to listOf(part["const"]))
        // A choice within a choice is one choice.
        "anyOf" in part -> part + ("anyOf" to (whole(part["anyOf"]) as List<*>).flatMap { (it as Map<*, *>)["anyOf"] as? List<*> ?: listOf(it) })
        else -> part.mapValues { whole(it.value) }
    }
    return whole(schema - "\$defs") as Map<*, *>
}

/** The forms a step's act may have. */
internal fun actForms(schema: Map<*, *> = LineWire.schema): List<Map<*, *>> {
    fun Map<*, *>.field(name: String) = this[name] as Map<*, *>
    return (written(schema).field("properties").field("steps").field("items").field("properties").field("act")["anyOf"] as List<*>).map { it as Map<*, *> }
}

/** The form in words, a line for every operation and shape. Says every limit and refuses what it does not know, so nothing is lost silently. */
internal fun formTable(schema: Map<*, *> = LineWire.schema): String {
    fun shape(part: Any?): String {
        part as Map<*, *>
        fun only(vararg keys: String) = check((part.keys - keys.toSet()).isEmpty()) { "Not known: ${part.keys}" }
        if ("anyOf" in part) return only("anyOf").let { (part["anyOf"] as List<*>).joinToString(" or ", "(", ")", transform = ::shape) }
        return when (val type = part["type"]) {
            "string" -> { only("type", "enum", "maxLength"); (part["enum"] as? List<*>)?.joinToString("|") ?: ("text" + (part["maxLength"]?.let { " up to $it" } ?: "")) }
            "integer", "boolean", "null" -> { only("type", "enum"); (part["enum"] as? List<*>)?.joinToString("|", "$type ") ?: type as String }
            "array" -> { only("type", "items", "minItems", "maxItems"); "list of ${part["minItems"] ?: 0} to ${part["maxItems"] ?: "any"} [${shape(part["items"])}]" }
            "object" -> {
                only("type", "properties", "required", "additionalProperties")
                val fields = part["properties"] as Map<*, *>
                check(part["additionalProperties"] == false && part["required"] == fields.keys.toList()) { "Not strict: ${fields.keys}" }
                fields.entries.joinToString(", ", "{", "}") { "${it.key}: ${shape(it.value)}" }
            }
            else -> error("Not known: $type")
        }
    }
    fun Map<*, *>.without(vararg path: String): Map<*, *> = mapValues { (k, v) ->
        if (k != path.first()) v else if (path.size == 1) mapOf("type" to "null") else (v as Map<*, *>).without(*path.drop(1).toTypedArray()) }
    val whole = written(schema)
    val acts = actForms(schema).flatMap { form ->
        val fields = form["properties"] as Map<*, *>
        check(fields.keys.first() == "op")
        val rest = shape(form + ("properties" to fields - "op") + ("required" to (form["required"] as List<*>) - "op"))
        ((fields["op"] as Map<*, *>)["enum"] as List<*>).map { "$it $rest" }
    }
    // The order of the forms means nothing. The order of the fields does: answers follow it.
    return (listOf("answer " + shape(whole.without("properties", "steps", "items", "properties", "act"))) + acts.sorted()).joinToString("\n", postfix = "\n")
}
