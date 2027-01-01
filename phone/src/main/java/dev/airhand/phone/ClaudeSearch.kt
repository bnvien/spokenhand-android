package dev.airhand.phone

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.TreeMap

/**
 * Claude as the researcher: Anthropic's messages with its own web search, page opening and code. [Reader] puts the answer into the
 * form of OpenAI's, so that the limits, the sources, the spoken first line and an answer cut off by time are the same code for both.
 *
 * The form is that of the comparison, checked again on December 25, 2026 in platform.claude.com/docs/en/agents-and-tools/tool-use:
 * web-search-tool, web-fetch-tool, code-execution-tool, server-tools and tool-use-with-prompt-caching.
 */
internal object ClaudeSearch {
    private const val SEARCH = "web_search_20260318"
    private const val FETCH = "web_fetch_20260318"
    private const val CODE = "code_execution_20260521"
    /** A longer page is cut, so that six of them cannot fill the request. */
    private const val PAGE_TOKENS = 20_000
    /** How often one answer may pause and be asked further. */
    const val PAUSES = 3
    // A page that is a PDF comes back whole, in one line.
    private const val MAX_LINE = 12 * 1024 * 1024
    private const val MAX_BYTES = 24 * 1024 * 1024

    /**
     * The search is called directly: run from code, as is the default, its results never reached the answer in the comparison. This model
     * cannot be made to use a tool. Asked for a well-known fact it left out the search (3 of 3), and [LightResearcher.evidence]
     * refuses such an answer, because it has no source. So it is told to search.
     */
    fun request(engine: SearchEngine, rules: String, words: String, mime: String? = null, picture: ByteArray? = null): Map<String, Any?> {
        require(engine.web && (mime == null) == (picture == null))
        val direct = listOf("direct")
        val several = engine.shell
        return buildMap {
            put("model", engine.model.id)
            put("max_tokens", engine.output)
            put("stream", true)
            put("thinking", mapOf("type" to "adaptive"))
            put("output_config", mapOf("effort" to engine.effort))
            // Two tools cannot share one limit there, so the model is told of it.
            put("system", rules + if (several) "\nYou have at most ${engine.calls} web calls in all, searches and page openings together. Running code does not count."
                else "\nAlways search once before you answer, also when you already know the answer.")
            put("tools", buildList {
                add(mapOf("type" to SEARCH, "name" to "web_search", "max_uses" to engine.calls, "allowed_callers" to direct))
                if (several) {
                    add(mapOf("type" to FETCH, "name" to "web_fetch", "max_uses" to engine.calls, "allowed_callers" to direct,
                        "citations" to mapOf("enabled" to true), "max_content_tokens" to PAGE_TOKENS))
                    add(mapOf("type" to CODE, "name" to "code_execution"))
                }
            })
            put("messages", listOf(mapOf("role" to "user", "content" to if (picture == null) words else listOf(
                mapOf("type" to "text", "text" to words),
                mapOf("type" to "image", "source" to mapOf("type" to "base64", "media_type" to mime, "data" to Base64.getEncoder().encodeToString(picture)))))))
            // Each search is one more round within the answer, which reads all results again: from the cache, at a twentieth of the price.
            if (several) put("cache_control", mapOf("type" to "ephemeral"))
        }
    }

    /** A paused answer goes on when its own words are sent back as they came, with the same tools and the same place for its files. */
    fun further(request: String, said: List<Map<String, Any?>>, container: String?): String {
        val before = checkNotNull(EngineJson.read(request))
        return EngineJson.write(before + ("messages" to (before["messages"] as List<*>) + mapOf("role" to "assistant", "content" to said)) +
            (container?.let { mapOf("container" to it) } ?: emptyMap()))
    }

    fun refusal(status: Int, error: Map<*, *>?): Blocked = ClaudeLine.refusal(if (ClaudeLine.broke(error)) 402 else status)

    /** Reads one request's events to their end. */
    fun read(input: InputStream, reader: Reader, onTerminal: () -> Unit = {}) {
        val source = input.buffered()
        val line = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val next = source.read()
            if (next < 0) throw Blocked("The model response was interrupted.", FeedbackKind.NETWORK, lost = true)
            if (++total > MAX_BYTES || line.size() > MAX_LINE) throw Blocked("The model response was too large.")
            if (next != '\n'.code) { line.write(next); continue }
            val text = line.toByteArray().decodeToString(throwOnInvalidSequence = true)
            line.reset()
            if (!text.startsWith("data:")) continue
            val event = checkNotNull(EngineJson.read(text.substring(5)))
            if (event["type"] == "error") {
                val error = event["error"] as? Map<*, *>
                throw refusal(when (error?.get("type")) { "authentication_error", "permission_error" -> 401; "rate_limit_error" -> 429; else -> 529 }, error)
            }
            reader.event(event)
            if (event["type"] == "message_stop") {
                onTerminal()
                // What is left is the end of the transfer. Read, it lets the connection be used again.
                while (source.available() > 0 && source.read() >= 0) Unit
                return
            }
        }
    }

    /** One answer, over all its requests. [live] follows it for a deep question: progress, counts, and what there is when time runs out. */
    class Reader(private val live: DeepResearcher.Stream? = null) {
        private val earlier = mutableListOf<Map<String, Any?>>()
        private val blocks = TreeMap<Int, MutableMap<String, Any?>>()
        private val parts = HashMap<Pair<Int, String>, StringBuilder>()
        private val usage = HashMap<String, Any?>()
        private var stop: String? = null
        private var writing = false
        private var messages = 0
        private val said = StringBuilder()
        var container: String? = null
            private set
        val paused get() = stop == "pause_turn"
        /** The tokens of the last request that were read anew or written. */
        val fresh get() = listOf("input_tokens", "cache_creation_input_tokens", "output_tokens").sumOf { (usage[it] as? Number)?.toInt() ?: 0 }

        fun event(event: Map<String, Any?>) {
            val index = event["index"] as? Int
            when (event["type"]) {
                "message_start" -> (event["message"] as Map<*, *>).let { count(it["usage"]); place(it["container"]) }
                "content_block_start" -> start(checkNotNull(index), event["content_block"] as Map<*, *>)
                "content_block_delta" -> delta(checkNotNull(index), event["delta"] as Map<*, *>)
                "content_block_stop" -> stop(checkNotNull(index))
                "message_delta" -> {
                    val delta = event["delta"] as Map<*, *>
                    (delta["stop_reason"] as? String)?.let { stop = it }
                    place(delta["container"])
                    count(event["usage"])
                }
            }
        }

        private fun count(more: Any?) { (more as? Map<*, *>)?.forEach { (k, v) -> if (v != null) usage[k as String] = v } }
        private fun place(where: Any?) { ((where as? Map<*, *>)?.get("id") as? String)?.let { container = it } }

        private fun start(index: Int, given: Map<*, *>) {
            val block = given.entries.associateTo(LinkedHashMap()) { (k, v) -> k as String to v }
            blocks[index] = block
            when (val type = block["type"] as String) {
                "text" -> {
                    if (!writing) {
                        writing = true
                        said.clear()
                        live?.event(added("answer-${++messages}", null))
                    }
                    (block["text"] as? String)?.takeIf { it.isNotEmpty() }?.let { more(index, "text", it) }
                }
                "thinking", "redacted_thinking" -> Unit
                else -> {
                    // Words before a tool were not the answer.
                    if (writing) live?.event(added("aside-$messages", "commentary"))
                    writing = false
                    if (type.endsWith("_tool_result")) row(block)?.let { live?.event(mapOf("type" to "response.output_item.done", "item" to it)) }
                }
            }
        }

        private fun added(id: String, phase: String?) =
            mapOf("type" to "response.output_item.added", "item" to mapOf("type" to "message", "id" to id, "role" to "assistant", "phase" to phase))

        private fun more(index: Int, key: String, words: String) {
            parts.getOrPut(index to key) { StringBuilder() }.append(words)
            if (key != "text") return
            said.append(words)
            live?.event(mapOf("type" to "response.output_text.delta", "item_id" to "answer-$messages", "delta" to words))
        }

        private fun delta(index: Int, delta: Map<*, *>) {
            when (delta["type"]) {
                "text_delta" -> more(index, "text", delta["text"] as String)
                "input_json_delta" -> more(index, "input", delta["partial_json"] as String)
                "thinking_delta" -> more(index, "thinking", delta["thinking"] as String)
                "signature_delta" -> more(index, "signature", delta["signature"] as String)
                "citations_delta" -> {
                    val block = checkNotNull(blocks[index])
                    val cite = delta["citation"] as Map<*, *>
                    block["citations"] = (block["citations"] as? List<*>).orEmpty() + cite
                    note(cite)?.let { live?.event(mapOf("type" to "response.output_text.annotation.added", "item_id" to "answer-$messages", "annotation" to it)) }
                }
            }
        }

        private fun stop(index: Int) {
            val block = checkNotNull(blocks[index])
            for (key in listOf("text", "input", "thinking", "signature")) {
                val whole = parts.remove(index to key)?.toString() ?: continue
                block[key] = if (key != "input") whole else if (whole.isBlank()) emptyMap<String, Any?>() else checkNotNull(EngineJson.read(whole))
            }
            // It worked on something, which counts as progress as with OpenAI. The words themselves are not kept anywhere else.
            if (block["type"] == "thinking") live?.event(mapOf("type" to "response.output_item.done", "item" to mapOf("type" to "reasoning", "id" to "thought-${earlier.size + index}")))
        }

        /** The words so far, to be sent back. The answer goes on behind them. */
        fun resume(): List<Map<String, Any?>> {
            check(paused)
            val sent = blocks.values.toList()
            earlier += sent
            blocks.clear()
            parts.clear()
            usage.clear()
            stop = null
            return sent
        }

        /** A search or an opened page as OpenAI lists it. One that failed says so in a successful answer. */
        private fun row(block: Map<String, Any?>): Map<String, Any?>? {
            val content = block["content"]
            fun call(done: Boolean, action: Map<String, Any?>) = mapOf("type" to "web_search_call", "id" to block["tool_use_id"],
                "status" to if (done) "completed" else "failed", "action" to action)
            return when (block["type"]) {
                "web_search_tool_result" -> call(content is List<*>, mapOf("type" to "search", "sources" to (content as? List<*>).orEmpty()
                    .filterIsInstance<Map<*, *>>().map { mapOf("url" to it["url"], "title" to it["title"]) }))
                "web_fetch_tool_result" -> page(block).let { call(it != null, mapOf("type" to "open_page", "url" to it?.first)) }
                "code_execution_tool_result", "bash_code_execution_tool_result" -> mapOf("type" to "shell_call", "id" to block["tool_use_id"], "status" to "completed")
                else -> null
            }
        }

        private fun page(block: Map<String, Any?>): Pair<String, String?>? {
            val result = (block["content"] as? Map<*, *>)?.takeIf { block["type"] == "web_fetch_tool_result" && it["type"] == "web_fetch_result" } ?: return null
            return (result["url"] as? String)?.let { it to (result["content"] as? Map<*, *>)?.get("title") as? String }
        }

        /** A source in an opened page comes without its address, only with the title and the number of that page. */
        private fun note(cite: Map<*, *>): Map<String, Any?>? {
            (cite["url"] as? String)?.let { return mapOf("type" to "url_citation", "url" to it, "title" to cite["title"]) }
            val pages = (earlier + blocks.values).mapNotNull(::page)
            val title = cite["document_title"] as? String
            val url = pages.filter { title != null && it.second == title }.map { it.first }.distinct().singleOrNull()
                ?: (cite["document_index"] as? Int)?.let(pages::getOrNull)?.first ?: return null
            return mapOf("type" to "url_citation", "url" to url, "title" to title)
        }

        /** The answer so far in the form of OpenAI's, with the counts of its last request. */
        fun response(): Map<String, Any?> {
            val all = earlier + blocks.values
            val last = all.indexOfLast { it["type"] !in listOf("text", "thinking", "redacted_thinking") }
            val answer = all.drop(last + 1).filter { it["type"] == "text" }
            val notes = answer.flatMap { (it["citations"] as? List<*>).orEmpty() }.mapNotNull { note(it as Map<*, *>) }
            fun number(key: String, of: Map<*, *> = usage) = (of[key] as? Number)?.toInt() ?: 0
            val read = number("cache_read_input_tokens")
            val written = number("cache_creation_input_tokens")
            val state = when (stop) {
                "end_turn", "stop_sequence" -> mapOf("status" to "completed")
                "max_tokens", "model_context_window_exceeded" -> mapOf("status" to "incomplete", "incomplete_details" to mapOf("reason" to "max_output_tokens"))
                // Declined, or paused too often.
                else -> mapOf("status" to "incomplete", "incomplete_details" to mapOf("reason" to stop))
            }
            return state + mapOf(
                "output" to all.mapNotNull(::row) + mapOf("type" to "message", "role" to "assistant", "content" to
                    listOf(mapOf("type" to "output_text", "text" to answer.joinToString("") { it["text"] as? String ?: "" }, "annotations" to notes))),
                "usage" to mapOf("input_tokens" to number("input_tokens") + read + written, "output_tokens" to number("output_tokens"),
                    "input_tokens_details" to mapOf("cached_tokens" to read, "cache_write_tokens" to written),
                    "output_tokens_details" to mapOf("reasoning_tokens" to number("thinking_tokens", usage["output_tokens_details"] as? Map<*, *> ?: emptyMap<String, Any?>()))))
        }

        /** When time ran out: what was written, if the answer itself had begun. One line alone may still be a word on the way to the next search. */
        fun timeout(): WebEvidence? = if (writing && '\n' in said.trim()) live?.timeout() else null
    }
}
