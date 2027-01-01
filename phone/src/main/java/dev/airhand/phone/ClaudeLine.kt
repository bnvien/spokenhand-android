package dev.airhand.phone

import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.util.Base64
import java.util.concurrent.ScheduledThreadPoolExecutor
import javax.net.ssl.HttpsURLConnection

/**
 * Claude as the planner. Both have one speed on this kind of key: fast mode is not sold for them there.
 */
internal enum class ClaudeProfile(
    override val id: String, override val model: String, override val title: String
) : LineProfile {
    OPUS("claude-opus-low", "claude-opus-5-6", "Claude Opus 5.6"),
    SONNET("claude-sonnet-low", "claude-sonnet-5-6", "Claude Sonnet 5.6");

    override val effort = "low"
    override val speed = ServiceTier.DEFAULT
    override val provider: LineProvider get() = ClaudeLine

    override fun describe(part: Part) = EngineInfo(part, id, title, runs = Runs.CLOUD, provider = KeySlot.ANTHROPIC.provider,
        sends = setOf(Sends.TRANSCRIPT, Sends.SCREEN), needsKey = true)

    companion object {
        fun find(id: String?) = entries.singleOrNull { it.id == id }
    }
}

/**
 * Anthropic's message threads (beta): each step is one web request, and the provider remembers the conversation for a few
 * minutes after the last one. A thread that is gone is refused before the model runs, and [PlannerLine] says everything again.
 *
 * Measured on December 22, 2026 with the planner's own rules: rules read from the cache save about 0.3 s on the first step. A
 * picture sent ahead saves nothing, so none is sent.
 */
internal object ClaudeLine : LineProvider {
    const val URL = AnthropicFormat.URL
    const val MAX_OUTPUT = 2_048
    /** The provider keeps the rules for five minutes after they were last read. */
    private const val KEPT_MS = 270_000L

    override val slot = KeySlot.ANTHROPIC
    override val picturesAhead = false
    /** A thread keeps the effort it began with. */
    override val effortCanChange = false

    private val schema by lazy { simpler(LineWire.schema) }
    /** Anthropic refuses limits on length. [LineWire] checks them on every answer. */
    private fun simpler(schema: Any?): Any? = when (schema) {
        is Map<*, *> -> schema.filterKeys { it != "maxItems" && it != "maxLength" }.mapValues { simpler(it.value) }
        is List<*> -> schema.map(::simpler)
        else -> schema
    }

    private val cached = mapOf("type" to "ephemeral")
    private fun text(words: String, keep: Boolean = false) =
        linkedMapOf<String, Any?>("type" to "text", "text" to words).apply { if (keep) put("cache_control", cached) }
    private fun picture(bytes: ByteArray, mime: String) = mapOf("type" to "image", "source" to
        mapOf("type" to "base64", "media_type" to mime, "data" to Base64.getEncoder().encodeToString(bytes)))

    private fun envelope(profile: LineProfile, effort: String, rules: Boolean, content: List<Any?>, room: Int, set: SkillSet, skills: String? = null) =
        linkedMapOf<String, Any?>("model" to profile.model, "max_tokens" to room, "stream" to true, "thinking" to mapOf("type" to "adaptive"),
            "tools" to listOf(mapOf("type" to "web_search_20260318", "name" to "web_search", "max_uses" to 6, "allowed_callers" to listOf("direct"))),
            "output_config" to mapOf("effort" to effort, "format" to mapOf("type" to "json_schema", "schema" to schema))).apply {
            // What is the same for every request comes first and is kept. The skills of this one follow it.
            if (rules) put("system", listOf(text(LineWire.instructions(set), keep = true)) +
                set.library.let { parts -> parts.mapIndexed { i, it -> text(it, keep = i == parts.lastIndex) } } + listOfNotNull(skills?.let { text(it) }))
            // Later on a thread takes them as a message of the app's own, behind the user's.
            put("messages", listOf(mapOf("role" to "user", "content" to content)) +
                listOfNotNull(skills?.takeIf { !rules }?.let { mapOf("role" to "system", "content" to listOf(text(it))) }))
        }

    private data class Kept(val model: String, val effort: String, val set: SkillSet)
    @Volatile private var kept: Pair<Kept, Long>? = null
    private fun clock() = System.nanoTime() / 1_000_000
    override fun rulesDue(profile: LineProfile, effort: String, set: SkillSet) =
        kept?.let { (what, at) -> what == Kept(profile.model, effort, set) && clock() - at < KEPT_MS } != true
    /** For tests: as if nothing was sent for a while. */
    fun forget() { kept = null }
    override fun rulesKept(profile: LineProfile, effort: String, set: SkillSet) { kept = Kept(profile.model, effort, set) to clock() }

    /** The shortest answer there is: only the rules matter, which the provider then has ready. */
    override fun ahead(profile: LineProfile, picture: Pair<ByteArray, String>?, previous: String?, tier: ServiceTier, effort: String, set: SkillSet) =
        envelope(profile, effort, rules = true, listOf(text("Ready?")), room = 1, set)

    override fun question(profile: LineProfile, view: ScreenView, words: String, picture: ByteArray?, previous: String?, tier: ServiceTier,
                          opening: Boolean, mime: String, effort: String, closer: Pair<String, ByteArray>?, camera: CameraSight.View?,
                          saved: MemoryPhoto?, sight: FileSight?, skills: String?, set: SkillSet): Map<String, Any?> {
        val said = if (opening) LineWire.conversation(view) else emptyList()
        val content = said.mapIndexed { i, it -> text(it, keep = i == said.lastIndex) } +
            listOfNotNull(picture?.let { picture(it, mime) }) +
            closer?.let { (label, crop) -> listOf(text(label), picture(crop, "image/" + AgentBudget.CLOSER_FORMAT.lowercase())) }.orEmpty() +
            camera?.let { listOfNotNull(text(it.words), it.picture?.let { bytes -> picture(bytes, "image/jpeg") }) }.orEmpty() +
            saved?.let { listOf(text(it.label), picture(it.bytes, "image/jpeg")) }.orEmpty() +
            sight?.let { s -> listOfNotNull(s.framed?.let { text(it) }) + s.pictures.flatMap { (label, page) -> listOf(text(label), picture(page, "image/jpeg")) } }.orEmpty() +
            text(words)
        return envelope(profile, effort, rules = previous == null, content, MAX_OUTPUT, set, skills).apply {
            // Each question ends a cached part, so the next one pays the cached price for everything before it.
            put("cache_control", cached)
            put("thread", if (previous == null) mapOf("type" to "create") else mapOf("type" to "continue", "previous_message_id" to previous))
        }
    }

    /** The credit is used up. Anthropic mostly says so as an ordinary refusal of a bad request, only in its words. */
    fun broke(error: Map<*, *>?) = error?.get("type") == "billing_error" || (error?.get("message") as? String)?.contains("credit balance", ignoreCase = true) == true

    override fun refusal(status: Int) = when (status) {
        401, 403 -> Blocked("Anthropic declined this key. Check it in Setup.", FeedbackKind.SETUP)
        402 -> Blocked("Your Anthropic credit is used up.", FeedbackKind.LIMIT)
        429 -> Blocked("Anthropic rate or usage limit reached.", FeedbackKind.LIMIT)
        else -> Blocked("Anthropic couldn’t complete the request.", retryable = status in 500..599)
    }

    override fun reader(): (Map<String, Any?>) -> LineEvent? {
        var id: String? = null
        val usage = mutableMapOf<Any?, Any?>()
        val said = StringBuilder()
        val web = LineSearch()
        var stop: Any? = null
        fun count(more: Any?) { (more as? Map<*, *>)?.forEach { (k, v) -> if (v != null) usage[k] = v } }
        fun number(key: String) = (usage[key] as? Number)?.toInt()?.takeIf { it >= 0 }
        return { event ->
            when (event["type"]) {
                "message_start" -> { (event["message"] as Map<*, *>).let { id = it["id"] as String; count(it["usage"]) }; null }
                "content_block_start" -> {
                    val block = event["content_block"] as Map<*, *>
                    when (block["type"]) {
                        "server_tool_use" -> { said.clear(); web.count++; LineEvent.Searching }
                        "web_search_tool_result" -> {
                            (block["content"] as? List<*>)?.forEach { web.source(it) }
                            LineEvent.Searching
                        }
                        else -> null
                    }
                }
                "content_block_delta" -> (event["delta"] as Map<*, *>).also { web.source(it["citation"], citation = true) }.takeIf { it["type"] == "text_delta" }?.let {
                    val words = it["text"] as String
                    said.append(words)
                    words.takeIf(String::isNotEmpty)?.let(LineEvent::Words)
                }
                "message_delta" -> { stop = (event["delta"] as Map<*, *>)["stop_reason"]; count(event["usage"]); null }
                "message_stop" -> {
                    val read = number("cache_read_input_tokens") ?: 0
                    val written = number("cache_creation_input_tokens") ?: 0
                    LineEvent.Done(LineReply(when (stop) {
                        "end_turn" -> LineReply.End.COMPLETE
                        "max_tokens" -> LineReply.End.LENGTH
                        "schema_enforcement_failed" -> LineReply.End.FORM
                        "refusal" -> LineReply.End.DECLINED
                        else -> LineReply.End.FAILED
                    }, id, said.toString(), Tokens((number("input_tokens") ?: 0) + read + written, number("output_tokens") ?: 0, read), null,
                        web = web, thinking = ((usage["output_tokens_details"] as? Map<*, *>)?.get("thinking_tokens") as? Number)?.toInt()))
                }
                "error" -> {
                    val error = event["error"] as? Map<*, *>
                    val status = (event["status"] as? Number)?.toInt()
                    val code = (error?.get("details") as? Map<*, *>)?.get("error_code") as? String
                    LineEvent.Refused(if (broke(error)) 402 else status, gone = code?.startsWith("thread_") == true,
                        ends = status in setOf(401, 402) || broke(error))
                }
                else -> null
            }
        }
    }
}

/**
 * A [ModelLink] over ordinary web requests: [send] posts one packet and [receive] gives the events of its answer. A refusal
 * comes back as an "error" event with its status, as on OpenAI's connection. Android keeps the connection for the next packet.
 * Every packet carries the key, so each gets its own permit from [allow]: one permit for the whole link would run out after
 * two minutes, in the middle of a conversation.
 */
internal class ClaudeLink(private val key: (AccessWindow) -> String?, private val allow: () -> AccessWindow) : ModelLink {
    @Volatile private var permit: AccessWindow? = null
    @Volatile private var open: HttpsURLConnection? = null
    @Volatile private var shut = false
    private var body: InputStream? = null
    @Volatile override var lastReceived = 0L
        private set

    override fun connect() = Unit

    /** Prepares the connection the next packet will use. Sends no key and no words. */
    override fun ping() {
        runCatching { OpenAI.prepare(connection("HEAD")) }
        open = null
    }

    private fun connection(method: String) = (URL(ClaudeLine.URL).openConnection() as HttpsURLConnection).apply {
        requestMethod = method
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = 2_500
        readTimeout = 90_000
        open = this
        if (shut) throw IOException("Closed")
    }

    override fun send(text: String) {
        val permit = allow().also { this.permit = it }
        if (shut) throw IOException("Closed")
        val secret = try { key(permit) } catch (_: Exception) {
            throw Blocked("Unlock and check the Anthropic key in Setup.", FeedbackKind.SETUP)
        } ?: throw Blocked("Add your Anthropic key in Setup.", FeedbackKind.SETUP)
        val bytes = text.toByteArray()
        finish()
        val connection = connection("POST")
        connection.doOutput = true
        // Also prevents a silent second attempt on a dropped connection.
        connection.setFixedLengthStreamingMode(bytes.size)
        for ((name, value) in AnthropicFormat.headers(secret) + mapOf("anthropic-beta" to THREADS, "Content-Type" to "application/json",
            "Accept" to "text/event-stream", "Accept-Encoding" to "identity")) connection.setRequestProperty(name, value)
        check(permit.active())
        connection.outputStream.use { it.write(bytes) }
        if (shut) throw IOException("Closed")
    }

    override fun receive(): String {
        val connection = open ?: throw java.io.EOFException()
        val input = body ?: run {
            val status = connection.responseCode
            if (status != 200) {
                // An error may repeat the request, so only its kind is kept.
                val error = runCatching { connection.errorStream?.use { EngineJson.read(it.readNBytes(16_384).decodeToString()) } }.getOrNull()?.get("error") as? Map<*, *>
                open = null
                val details = (error?.get("details") as? Map<*, *>)?.get("error_code")?.let { mapOf("error_code" to it) }
                return EngineJson.write(mapOf("type" to "error", "status" to status, "error" to mapOf("type" to error?.get("type"), "details" to details)))
            }
            connection.inputStream.buffered().also { body = it }
        }
        while (true) {
            val line = line(input) ?: throw java.io.EOFException()
            lastReceived = System.nanoTime() / 1_000_000
            if (!line.startsWith("data:")) continue
            return line.substring(5).trim().also { if (it.startsWith(LAST)) finish() }
        }
    }

    private fun line(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) return if (bytes.size() == 0) null else bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            if (next == '\n'.code) return bytes.toByteArray().decodeToString(throwOnInvalidSequence = true).trimEnd('\r')
            bytes.write(next)
            require(bytes.size() <= 262_144)
        }
    }

    /** Reads the answer to its end, so that the next packet can use the same connection. */
    private fun finish() {
        body?.let { input -> runCatching { input.use { it.readNBytes(4_096) } } }
        body = null
        open = null
    }

    /** From any thread, also the main one: ends a blocked send or receive. */
    override fun close() {
        shut = true
        permit?.close()
        val running = open ?: return
        open = null
        closer.execute { runCatching { running.disconnect() } }
    }

    companion object {
        const val THREADS = "message-threads-2026-08-12"
        private const val LAST = "{\"type\":\"message_stop\""
        private val closer = ScheduledThreadPoolExecutor(1) { Thread(it, "airhand-claude-close").apply { isDaemon = true } }
    }
}
