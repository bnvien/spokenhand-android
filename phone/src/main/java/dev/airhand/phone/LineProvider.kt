package dev.airhand.phone

/** A planner model at a speed, as Setup offers it. [provider] says how its company is asked on a [PlannerLine]. */
internal interface LineProfile {
    val id: String
    val model: String
    val title: String
    val effort: String
    val speed: ServiceTier
    val provider: LineProvider
    /** Its connection can search the web. Where that makes every step slower it cannot, and [searching] is the same planner on another one that can. */
    val searches: Boolean get() = true
    fun searching(): LineProfile? = null
    fun describe(part: Part): EngineInfo

    companion object {
        fun find(id: String?): LineProfile? = OpenAiProfile.find(id) ?: ClaudeProfile.find(id)
    }
}

/**
 * Everything that differs between the companies on a [PlannerLine]: the packets, and the events that come back.
 * What the planner is told, the checks on its answer, recovery and Stop are the same for all. To add a company, write one of
 * these with its profiles and its [ModelLink].
 */
internal interface LineProvider {
    val slot: KeySlot
    /** A picture sent before the request saves time, and the provider remembers it. */
    val picturesAhead: Boolean
    /** A conversation can go on at another effort, so a retry may think less. */
    val effortCanChange: Boolean

    /** The rules, a picture or both, before a request is known. It asks for no answer. */
    fun ahead(profile: LineProfile, picture: Pair<ByteArray, String>?, previous: String?, tier: ServiceTier, effort: String, set: SkillSet): Map<String, Any?>
    /** False when the provider still has the rules from a moment ago, so sending them ahead would save nothing. */
    fun rulesDue(profile: LineProfile, effort: String, set: SkillSet): Boolean = true
    /** The provider just read the rules. */
    fun rulesKept(profile: LineProfile, effort: String, set: SkillSet) = Unit

    /** One question, see [LineWire]. [closer]: an enlarged area with its label.
     * [camera]: what the owner's camera sees, never the screen. [saved]: one photo from Memory the planner asked for.
     * [sight]: what files of the chat say, and more of the owner's photos. [skills]: the rules of skills that are open and not yet told. They go
     * as the app's own instructions, never within the user's message. [set]: what the conversation has ahead, the same from its first packet to its last. */
    fun question(profile: LineProfile, view: ScreenView, words: String, picture: ByteArray?, previous: String?, tier: ServiceTier,
                 opening: Boolean, mime: String, effort: String, closer: Pair<String, ByteArray>?, camera: CameraSight.View? = null,
                 saved: MemoryPhoto? = null, sight: FileSight? = null, skills: String? = null, set: SkillSet): Map<String, Any?>
    /** Reads the events of one call, in order. */
    fun reader(): (Map<String, Any?>) -> LineEvent?
    /** What the owner hears when the provider refuses the call for good. */
    fun refusal(status: Int): Blocked
}

internal sealed interface LineEvent {
    /** More of the answer. */
    class Words(val text: String) : LineEvent
    data object Searching : LineEvent
    class Done(val reply: LineReply) : LineEvent
    /** An error instead of an answer. [gone]: only the conversation or its connection is over. [ends]: asking again cannot help. */
    class Refused(val status: Int?, val gone: Boolean = false, val ends: Boolean = false) : LineEvent
}

/** The end of one call. [tokens] and [served] are what the provider reported, [served] null when it named none of the known speeds. [id] is where the conversation goes on, or null. */
internal class LineReply(val end: End, val id: String?, val text: String?, val tokens: Tokens, val served: ServiceTier?, val busy: Boolean = false,
                         /** The part of the output tokens that went to hidden thinking, if the provider reports it apart. */
                         val thinking: Int? = null, val web: LineSearch = LineSearch()) {
    enum class End {
        COMPLETE,
        /** The answer ran into its length limit. */
        LENGTH,
        /** The provider could not make the answer fit the schema. */
        FORM,
        /** The model would not do this step. */
        DECLINED,
        FAILED
    }
}

/** A single planner answer. Only two short addresses survive, preferring those cited over those merely visited. */
internal class LineSearch {
    var count = 0
    var used = false
        private set
    private val cited = linkedSetOf<java.net.URI>()
    private val visited = linkedSetOf<java.net.URI>()
    val links get() = (cited + visited).take(2)

    fun source(row: Any?, citation: Boolean = false) {
        val urls = if (citation) cited else visited
        val url = (row as? Map<*, *>)?.get("url") as? String ?: return
        if (urls.size < 2 && url.toByteArray().size <= 120) webAddress(url)?.let(urls::add)
    }

    fun call(row: Map<*, *>) {
        used = true
        if (row["status"] == "searching") return
        val action = row["action"] as? Map<*, *>
        when (action?.get("type")) {
            "open_page", "find_in_page" -> Unit
            else -> count++
        }
        if (row["status"] != "completed" || action == null) return
        source(action)
        (action["sources"] as? List<*>)?.forEach { source(it) }
    }
}

/** OpenAI: one WebSocket that remembers what was said on it ("store" is false). */
internal object OpenAiLine : LineProvider {
    override val slot = KeySlot.OPENAI
    override val picturesAhead = true
    override val effortCanChange = true

    override fun ahead(profile: LineProfile, picture: Pair<ByteArray, String>?, previous: String?, tier: ServiceTier, effort: String, set: SkillSet) =
        framed(LineWire.ahead(profile, picture, previous, tier, effort, set))

    override fun question(profile: LineProfile, view: ScreenView, words: String, picture: ByteArray?, previous: String?, tier: ServiceTier,
                          opening: Boolean, mime: String, effort: String, closer: Pair<String, ByteArray>?, camera: CameraSight.View?, saved: MemoryPhoto?, sight: FileSight?, skills: String?, set: SkillSet) =
        framed(LineWire.question(profile, view, words, picture, previous, tier, opening, mime, effort, closer, camera, saved, sight, skills, set))

    private fun framed(body: Map<String, Any?>) = linkedMapOf<String, Any?>("type" to "response.create") + body

    override fun refusal(status: Int) = OpenAI.refusal(status)

    override fun reader(): (Map<String, Any?>) -> LineEvent? {
        var commentary = false
        val web = LineSearch()
        // After a search the end of a subscription's answer need not repeat its text.
        val said = mutableListOf<Map<*, *>>()
        return { event -> when (event["type"]) {
            "response.output_item.added", "response.output_item.done" -> {
                val item = event["item"] as? Map<*, *>
                when (item?.get("type")) {
                    "message" -> {
                        commentary = item["phase"] == "commentary"
                        if (event["type"] == "response.output_item.done") said += item
                        null
                    }
                    "web_search_call" -> {
                        if (event["type"] == "response.output_item.done") web.call(item)
                        LineEvent.Searching
                    }
                    else -> null
                }
            }
            "response.web_search_call.in_progress", "response.web_search_call.searching", "response.web_search_call.completed" -> LineEvent.Searching
            "response.output_text.delta" -> if (commentary) null else LineEvent.Words(event["delta"] as String)
            "response.completed", "response.failed", "response.incomplete" -> LineEvent.Done(reply(event["response"] as Map<*, *>, web, said))
            "error" -> {
                val code = (event["error"] as? Map<*, *>)?.get("code") as? String ?: event["code"] as? String
                val status = (event["status"] as? Number)?.toInt()
                LineEvent.Refused(status, gone = code == "previous_response_not_found" || code == "websocket_connection_limit_reached",
                    ends = code == "insufficient_quota" || status == 401)
            }
            else -> null
        } }
    }

    private fun reply(response: Map<*, *>, web: LineSearch, said: List<Map<*, *>>): LineReply {
        // Without a count the line reckons with the most it can have been.
        val usage = response["usage"] as? Map<*, *>
        val details = usage?.get("input_tokens_details") as? Map<*, *>
        fun count(map: Map<*, *>?, key: String) = (map?.get(key) as? Number)?.toInt()?.takeIf { it >= 0 }
        val tokens = Tokens(count(usage, "input_tokens") ?: 0, count(usage, "output_tokens") ?: 0,
            count(details, "cached_tokens") ?: 0)
        val served = (response["service_tier"] as? String).let(ServiceTier::find)
        val end = when (response["status"]) {
            "completed" -> LineReply.End.COMPLETE
            "incomplete" -> LineReply.End.LENGTH
            else -> LineReply.End.FAILED
        }
        // A request sent ahead has no message in its answer.
        val output = (response["output"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        if (!web.used) output.filter { it["type"] == "web_search_call" }.forEach(web::call)
        // Words before a search can stand in a message of their own. The last one is the answer.
        fun answer(rows: List<Map<*, *>>) = rows.lastOrNull { it["type"] == "message" && it["phase"] != "commentary" && (it["content"] as? List<*>)?.isNotEmpty() == true }
        val text = (answer(output) ?: answer(said))?.let { message ->
            (message["content"] as List<*>).joinToString("") { row ->
                val part = row as Map<*, *>
                require(part["type"] == "output_text")
                (part["annotations"] as? List<*>)?.forEach { web.source(it, citation = true) }
                part["text"] as String
            }
        }
        return LineReply(end, response["id"] as? String, text, tokens, served, web = web,
            busy = end == LineReply.End.FAILED && TierFallback.failed(response["error"] as? Map<*, *>, false),
            thinking = ((usage?.get("output_tokens_details") as? Map<*, *>)?.get("reasoning_tokens") as? Number)?.toInt())
    }
}
