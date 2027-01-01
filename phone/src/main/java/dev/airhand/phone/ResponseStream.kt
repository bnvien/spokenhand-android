package dev.airhand.phone

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Responses event framing only. No reconnect or retry. Only output text reaches the preview. */
internal object ResponseStream {
    const val OVERLOAD = "OpenAI is overloaded."
    fun overloaded(code: Any?) = code == "server_is_overloaded"

    private const val MAX_BYTES = 1_048_576
    private const val MAX_LINE = 131_072

    /** With [errors], an error event ends the stream as a failed response carrying that error, so that the
     * caller can tell an overloaded tier from a broken stream. */
    fun read(input: InputStream, errors: Boolean = false, onTerminal: () -> Unit = {},
             deepResearcher: DeepResearcher.Stream? = null,
             previewEvent: ((Map<*, *>) -> Boolean)? = null,
             /** The answer comes in parts, and its end holds none of them: they are put into it here (a ChatGPT subscription). */
             parts: Boolean = false,
             delta: (String) -> Unit): String {
        // Tool events and per-token SSE metadata can exceed the short planner's framing limits.
        val maxBytes = if (deepResearcher == null) MAX_BYTES else maxOf(MAX_BYTES, ResearchSettings.deepResearcher.output * 512)
        val maxLine = if (deepResearcher == null && previewEvent == null) MAX_LINE else 512 * 1024
        val bytes = ByteArray(4096)
        val line = ByteArrayOutputStream()
        val data = StringBuilder()
        var total = 0
        var item: Any? = null
        var terminal: String? = null
        val done = sortedMapOf<Long, Any?>()
        while (true) {
            // Drain only bytes already buffered after the terminal event.
            // Waiting for a delayed HTTP trailer adds nothing to the validated
            // answer. The caller still closes the stream and checks usage.
            val n = if (terminal == null) {
                input.read(bytes)
            } else {
                val buffered = input.available()
                if (buffered <= 0) return terminal
                input.read(bytes, 0, minOf(bytes.size, buffered))
            }
            if (n < 0) return terminal ?: throw Blocked("The model response was interrupted.", FeedbackKind.NETWORK, lost = true)
            total += n
            if (total > maxBytes) throw Blocked("The model response was too large.")
            if (terminal != null) continue
            for (i in 0 until n) {
                val c = bytes[i].toInt()
                if (c != 10) {
                    if (line.size() >= maxLine) throw Blocked("The model response was too large.")
                    line.write(c)
                    continue
                }
                val part = line.toByteArray().decodeToString(throwOnInvalidSequence = true).removeSuffix("\r")
                line.reset()
                if (part.startsWith("data:")) {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(part.drop(5).removePrefix(" "))
                }
                if (part.isNotEmpty() || data.isEmpty()) continue
                val raw = data.toString()
                data.clear()
                if (raw == "[DONE]") throw Blocked("The response ended without usage.")
                val event = ScreenJson.parse(raw) as Map<*, *>
                deepResearcher?.event(event)
                val preview = previewEvent?.invoke(event) != false
                if (parts && event["type"] == "response.output_item.done") done[(event["output_index"] as Number).toLong()] = event["item"]
                when (event["type"]) {
                    "response.output_text.delta" -> {
                        if (deepResearcher != null || !preview) continue // May contain several messages. Never preview the Deep Researcher’s answer.
                        val id = event["item_id"] ?: event["output_index"]
                        if (item == null) item = id
                        require(item == id && (event["content_index"] ?: 0L) == 0L)
                        delta(event["delta"] as String)
                    }
                    "response.completed", "response.incomplete", "response.failed" -> {
                        val whole = event["response"] as? Map<*, *>
                        terminal = if (done.isEmpty() || (whole?.get("output") as? List<*>)?.isNotEmpty() == true) raw
                            else EngineJson.write(mapOf("type" to event["type"], "response" to whole.orEmpty() + ("output" to done.values.toList())))
                        onTerminal()
                        break
                    }
                    "error" -> {
                        val error = event["error"] as? Map<*, *> ?: event.filterKeys { it != "type" }
                        if (!errors) {
                            if (overloaded(event["code"]) || overloaded(error["code"])) throw Blocked(OVERLOAD, retryable = true)
                            throw Blocked("The model couldn’t complete the response.", retryable = true)
                        }
                        onTerminal()
                        terminal = EngineJson.write(mapOf("type" to "response.failed",
                            "response" to mapOf("status" to "failed", "error" to error)))
                        break
                    }
                }
            }
        }
    }
}
