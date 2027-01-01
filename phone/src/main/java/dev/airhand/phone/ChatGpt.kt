package dev.airhand.phone

import java.io.IOException

/** What stays of a sign-in with ChatGPT, sealed like an API key in a slot of its own ([KeySlot.CHATGPT]). No name, address or account. */
internal class ChatGptSession(val client: String, val access: String, val refresh: String, private val until: Long) {
    fun lasts(ms: Long, now: Long) = until - now > ms
    fun bytes() = EngineJson.write(linkedMapOf("client" to client, "access" to access, "refresh" to refresh, "until" to until)).toByteArray()
    override fun toString() = "ChatGptSession"

    companion object {
        fun read(bytes: ByteArray): ChatGptSession = checkNotNull(EngineJson.read(bytes.decodeToString())).let {
            ChatGptSession(it["client"] as String, it["access"] as String, it["refresh"] as String, (it["until"] as Number).toLong())
        }
        /** From OpenAI's answer. [refresh]: the one before, if it sends no other. */
        fun of(reply: Map<String, Any?>, client: String, refresh: String?, now: Long) = ChatGptSession(client, reply["access_token"] as String,
            reply["refresh_token"] as? String ?: checkNotNull(refresh), now + (reply["expires_in"] as Number).toLong() * 1_000)
    }
}

/** One request to OpenAI's sign-in: [form] is posted, without one a page is read. The status and what came as JSON. */
internal fun interface ChatGptWeb { fun ask(path: String, form: Map<String, String>?): Pair<Int, Map<String, Any?>> }

/**
 * The owner's ChatGPT subscription, on which OpenAI's models can run instead of the API key: the planner, the researcher and the helper.
 * The voice and the decision model stay on their keys. Whether it is chosen stands in [on]. Nothing here ever turns to the key by itself.
 */
internal class ChatGpt(private val vault: Vault, private val web: ChatGptWeb, private val clock: () -> Long = System::currentTimeMillis) {
    /** Where the sign-in is kept. */
    interface Vault {
        /** It can be written now. The key store gives nothing out while the phone is locked. */
        val open: Boolean
        fun read(permit: AccessWindow): ChatGptSession
        fun save(session: ChatGptSession)
        fun forget()
    }

    /** OpenAI gives each renewal once. One that could not be stored yet is stored before anything uses it. */
    private var unstored: ChatGptSession? = null
    private var renewedAt = 0L

    /** Lends the access token for one connection to the Responses endpoint, renewed before if it ends within [early]. */
    fun authorize(permit: AccessWindow, early: Long = EARLY_MS, attach: (String) -> Unit) {
        val kept = read(permit)
        val now = if (kept.lasts(early, clock())) kept else renewed(permit, kept.access, must = false)
        check(permit.active())
        attach(now.access)
    }

    /** OpenAI did not take [access]. What to say, or [Renewed]: there is another one now, so the same can be asked again. */
    fun refused(status: Int, code: String?, access: String, permit: AccessWindow): Exception {
        if (status != 401) return refusal(status, code)
        val now = try { renewed(permit, access, must = true) } catch (problem: Blocked) { return problem }
        return if (now.access == access) refusal(status, code) else Renewed()
    }
    class Renewed : Exception()

    private fun read(permit: AccessWindow) = try { vault.read(permit) } catch (_: Exception) {
        throw Blocked(if (vault.open) AGAIN else LOCKED, FeedbackKind.SETUP, over = vault.open)
    }

    /** One at a time: who waited here finds the new one. [must]: the old one is of no use. */
    @Synchronized private fun renewed(permit: AccessWindow, seen: String, must: Boolean): ChatGptSession {
        val kept = read(permit)
        if (kept.access != seen || must && clock() - renewedAt < YOUNG_MS) return kept
        val good = !must && kept.lasts(LAST_MS, clock())
        if (!vault.open) return if (good) kept else throw Blocked(LOCKED, FeedbackKind.SETUP)
        val fresh = unstored ?: run {
            val (status, reply) = try { web.ask(TOKEN, mapOf("grant_type" to "refresh_token", "client_id" to kept.client, "refresh_token" to kept.refresh, "resource" to RESOURCE)) }
            catch (_: IOException) { return if (good) kept else throw Blocked("The internet connection failed.", FeedbackKind.NETWORK, lost = true) }
            if (reply.error in DEAD) { drop(); throw Blocked(AGAIN, FeedbackKind.SETUP, over = true) }
            if (status != 200) return if (good) kept else throw Blocked("ChatGPT couldn’t renew your sign-in. Try again soon.", retryable = true)
            ChatGptSession.of(reply, kept.client, kept.refresh, clock()).also { unstored = it }
        }
        vault.save(fresh)
        unstored = null
        renewedAt = clock()
        return fresh
    }

    @Synchronized fun keep(session: ChatGptSession) { unstored = null; vault.save(session); renewedAt = clock() }
    @Synchronized private fun drop() { unstored = null; vault.forget() }

    /** Ends the sign-in at OpenAI and here. False: OpenAI did not confirm it. */
    @Synchronized fun signOut(permit: AccessWindow): Boolean = try {
        val kept = unstored ?: vault.read(permit)
        web.ask(REVOKE, mapOf("token" to kept.refresh, "token_type_hint" to "refresh_token", "client_id" to kept.client)).first == 200
    } catch (_: Exception) { false } finally { drop() }

    companion object {
        /** Setup's choice: OpenAI's models run on the subscription. */
        @Volatile var on = false
        /** The subscription's limit was met, or a request has worked again. */
        @Volatile var limit: (Boolean) -> Unit = {}

        const val TOKEN = "/api/accounts/oauth/token"
        const val REVOKE = "/api/accounts/oauth/revoke"
        const val RESOURCE = "https://api.openai.com/v1"
        const val AGAIN = "Sign in to ChatGPT again in Setup."
        const val LOCKED = "Unlock the phone to go on with your ChatGPT subscription."
        const val LIMIT = "Your ChatGPT usage limit is reached. Choose API key in Setup to go on now."
        private const val EARLY_MS = 300_000L
        /** For a call, which may go on with the phone locked. */
        const val CALL_MS = 1_800_000L
        private const val LAST_MS = 10_000L
        /** A token so new is not to blame. */
        private const val YOUNG_MS = 60_000L
        private val DEAD = setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused")
        private const val FULL = "subscription_sharing_usage_limit_exceeded"

        /** The word for what went wrong, in either form of OpenAI's sign-in. */
        val Map<String, Any?>.error get() = this["error"].let { (it as? Map<*, *>)?.get("code") ?: it } as? String

        /** What the owner hears when the subscription refuses a request for good. */
        fun refusal(status: Int, code: String?): Blocked = when {
            code == FULL -> Blocked(LIMIT, FeedbackKind.LIMIT, over = true).also { limit(true) }
            code == "subscription_sharing_user_not_eligible" -> Blocked("Your ChatGPT subscription can’t be used here. Choose API key in Setup.", FeedbackKind.SETUP, over = true)
            status == 401 -> Blocked(AGAIN, FeedbackKind.SETUP, over = true)
            status == 403 -> Blocked("ChatGPT didn’t allow this. Choose API key in Setup to go on now.", FeedbackKind.SETUP, over = true)
            status == 429 -> Blocked("ChatGPT is busy. Try again soon.", FeedbackKind.LIMIT)
            else -> Blocked("ChatGPT couldn’t complete the request.", retryable = status in 500..599)
        }
        /** An error that came with a status of its own or within an answer that had begun. Null: another speed or another try may help. */
        fun ending(error: Map<*, *>?): Blocked? = (error?.get("code") as? String)?.let { code ->
            if (code == FULL) refusal(429, code) else if (code.startsWith("subscription_sharing_user_not") || code.startsWith("chatpass_")) refusal(403, code)
            else if (code == "subscription_sharing_invalid_user") refusal(401, code) else null
        }

        private val UNKNOWN = setOf("max_output_tokens", "max_tool_calls", "prompt_cache_options")
        /** A request as a subscription takes it. */
        fun body(request: Map<String, Any?>): Map<String, Any?> = (request - UNKNOWN).mapValues { (name, value) ->
            // The speed Fast has another name there.
            if (name == "service_tier" && value == ServiceTier.FAST.wire) "priority" else if (name != "input") value else (value as? List<*> ?: listOf(mapOf("role" to "user", "content" to value))).map { message ->
                (message as Map<*, *>).mapValues { (part, inside) -> if (part == "content" && inside is List<*>) inside.map { (it as Map<*, *>) - "prompt_cache_breakpoint" } else inside }
            }
        }
        /** Over HTTP a subscription answers only as a stream. */
        fun streamed(request: Map<String, Any?>) = body(request) + ("stream" to true)

        /** The same planner on the subscription, if that is chosen for its company. */
        fun running(profile: LineProfile): LineProfile = if (on && profile is OpenAiProfile) OnSubscription(profile) else profile
        fun running(choice: ModelChoice) = if (!on || choice.model.slot != KeySlot.OPENAI) choice else ModelChoice(
            // It takes no code from OpenAI's side.
            choice.model.copy(slot = KeySlot.CHATGPT, shell = false), choice.speed)
    }

    private data class OnSubscription(private val own: OpenAiProfile) : LineProfile by own {
        override val provider: LineProvider get() = ChatGptLine
    }
}

/** OpenAI's models on the subscription: the same line, without what a subscription refuses. */
internal object ChatGptLine : LineProvider by OpenAiLine {
    override val slot = KeySlot.CHATGPT
    override fun ahead(profile: LineProfile, picture: Pair<ByteArray, String>?, previous: String?, tier: ServiceTier, effort: String, set: SkillSet) =
        ChatGpt.body(OpenAiLine.ahead(profile, picture, previous, tier, effort, set))
    override fun question(profile: LineProfile, view: ScreenView, words: String, picture: ByteArray?, previous: String?, tier: ServiceTier,
                          opening: Boolean, mime: String, effort: String, closer: Pair<String, ByteArray>?, camera: CameraSight.View?, saved: MemoryPhoto?, sight: FileSight?, skills: String?, set: SkillSet) =
        ChatGpt.body(OpenAiLine.question(profile, view, words, picture, previous, tier, opening, mime, effort, closer, camera, saved, sight, skills, set))
    override fun refusal(status: Int) = ChatGpt.refusal(status, null)

    /** The limit can also be met in the middle of an answer. */
    override fun reader(): (Map<String, Any?>) -> LineEvent? {
        val read = OpenAiLine.reader()
        return { event ->
            ChatGpt.ending(((event["response"] as? Map<*, *>)?.get("error") ?: event["error"] ?: event.takeIf { it["type"] == "error" }) as? Map<*, *>)?.let { throw it }
            read(event).let {
                if (it is LineEvent.Done && it.reply.end == LineReply.End.COMPLETE && it.reply.text != null) ChatGpt.limit(false)
                // The token this line was opened with has ended. A new line gets a new one.
                if (it is LineEvent.Refused && it.status == 401) LineEvent.Refused(401, gone = true) else it
            }
        }
    }
}
