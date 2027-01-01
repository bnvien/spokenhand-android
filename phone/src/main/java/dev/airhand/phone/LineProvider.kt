package dev.airhand.phone

/** A planner model at a speed, as Setup offers it. [provider] says how its company is asked on a [PlannerLine]. */
internal interface LineProfile {
    val id: String
    val model: String
    val title: String
    val effort: String
    val speed: ServiceTier
    val provider: LineProvider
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
    class Done(val reply: LineReply) : LineEvent
    /** An error instead of an answer. [gone]: only the conversation or its connection is over. [ends]: asking again cannot help. */
    class Refused(val status: Int?, val gone: Boolean = false, val ends: Boolean = false) : LineEvent
}

/** The end of one call. [tokens] and [served] are what the provider reported, [served] null when it named none of the known speeds. [id] is where the conversation goes on, or null. */
internal class LineReply(val end: End, val id: String?, val text: String?, val tokens: Tokens, val served: ServiceTier?, val busy: Boolean = false,
                         /** The part of the output tokens that went to hidden thinking, if the provider reports it apart. */
                         val thinking: Int? = null) {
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

    override fun reader(): (Map<String, Any?>) -> LineEvent? = { event ->
        when (event["type"]) {
            "response.output_text.delta" -> LineEvent.Words(event["delta"] as String)
            "response.completed", "response.failed", "response.incomplete" -> LineEvent.Done(reply(event["response"] as Map<*, *>))
            "error" -> {
                val code = (event["error"] as? Map<*, *>)?.get("code") as? String ?: event["code"] as? String
                val status = (event["status"] as? Number)?.toInt()
                LineEvent.Refused(status, gone = code == "previous_response_not_found" || code == "websocket_connection_limit_reached",
                    ends = code == "insufficient_quota" || status == 401)
            }
            else -> null
        }
    }

    private fun reply(response: Map<*, *>): LineReply {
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
        val text = (response["output"] as? List<*>)?.map { it as Map<*, *> }?.singleOrNull { it["type"] == "message" }?.let { message ->
            val part = (message["content"] as List<*>).single() as Map<*, *>
            require(part["type"] == "output_text")
            part["text"] as String
        }
        return LineReply(end, response["id"] as? String, text, tokens, served,
            busy = end == LineReply.End.FAILED && TierFallback.failed(response["error"] as? Map<*, *>, false),
            thinking = ((usage?.get("output_tokens_details") as? Map<*, *>)?.get("reasoning_tokens") as? Number)?.toInt())
    }
}
