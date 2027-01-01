package dev.airhand.phone

import android.os.SystemClock
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.CharacterCodingException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Requests have one fixed origin and never follow redirects. Only unlock the key for an active call. */
internal class OpenAI(private val vault: DeviceKey, private val network: NextNetwork, googleKey: DeviceKey? = null,
                      plan: ChatGpt? = null,
                      /** Google refused its key. Nothing waits for the decision model, so nobody else would say it. */ private val refused: (String) -> Unit = {}) {
    /** What differs between the companies in one [post]. The decision model can also be Google's. */
    private class Company(val name: String, val url: String, val key: DeviceKey?, val headers: (String) -> Map<String, String>,
                          /** In place of a key. */ val plan: ChatGpt? = null, val refusal: (Int, Map<String, Any?>?) -> Blocked)
    private val openAi = Company("OpenAI", RESPONSES, vault, { mapOf("Authorization" to "Bearer $it") }) { status, _ -> refusal(status) }
    /** The same requests on the owner's subscription. It never has the key, and the key's never have its token. */
    private val chatGpt = Company("ChatGPT", RESPONSES, null, openAi.headers, plan) { status, error -> ChatGpt.refusal(status, error?.get("code") as? String) }
    private fun company(slot: KeySlot) = when (slot) { KeySlot.CHATGPT -> chatGpt; KeySlot.OPENAI -> openAi; else -> error("Unknown helper") }
    /** A sign-in that OpenAI no longer took has been renewed: the same once more. */
    private fun <T> renewed(ask: () -> T): T = try { ask() } catch (_: ChatGpt.Renewed) { ask() }
    private val quick = mapOf(QuickModel.LUNA to Company(openAi.name, DECISIONS, vault, openAi.headers, refusal = openAi.refusal),
        QuickModel.GEMINI to Company("Google", GOOGLE, googleKey, { mapOf("x-goog-api-key" to it) }) { status, error ->
            googleRefusal(status, error).also { if (it.kind == FeedbackKind.SETUP) refused(it.explanation) }
        })

    /** A bodyless, anonymous request to the same HTTPS origin while the microphone is active.
     * No credential, audio or transcript is needed to prepare DNS and TLS. Never block recording. */
    fun prepareVoice() {
        warmup.execute {
            runCatching { prepare(URL(RESPONSES).openConnection() as HttpsURLConnection) }
        }
    }

    /** Wakes the Decisions API for the first request of a call ([QuickChoice.ready]). Nobody waits for it, and a failure means nothing. */
    fun prepareChoices(model: QuickModel, set: SkillSet, web: Boolean) {
        warmup.execute { runCatching { choose(QuickChoice.ready(set, model, web), AccessWindow.agent(SystemClock::elapsedRealtime) { true }) } }
    }

    /** One small question to the helper, answered as an object. A refused, rate-limited or overloaded speed gives way to the next slower
     * one within the same question. [general]: it belongs to a request, whose window bounds it. */
    fun small(request: Map<String, Any?>, permit: AccessWindow, helper: Helper, general: Boolean = true, lent: SummaryKey? = null) =
        helperCall(request, permit, helper, general, lent, finish = ::answer)

    private fun <T> helperCall(request: Map<String, Any?>, permit: AccessWindow, helper: Helper,
                               general: Boolean = true, lent: SummaryKey? = null, until: Long? = null,
                               ownSocket: Boolean = false, finish: (JSONObject) -> T): T {
        check(permit.active() && (permit.agent || !general))
        require(request["model"] == Sol.MODEL && request["stream"] == null)
        val timing = CallTiming()
        var speed = helper.speed
        while (true) {
            val asked = request + ("service_tier" to speed.wire)
            val bytes = EngineJson.write(if (helper.slot == KeySlot.CHATGPT) ChatGpt.streamed(asked) else asked).toByteArray()
            RequestLimit.check(bytes.size)
            timing.mark(CallTiming.Mark.BUILT)
            try {
                return renewed { post(permit, bytes.size, {
                    check(permit.active())
                    it.write(bytes)
                }, if (general) minOf(until?.let { it - SystemClock.elapsedRealtime() } ?: CALL_TIMEOUT_MS, permit.remainingMs) else CALL_TIMEOUT_MS,
                    timing, name = if (until == null) "helper" else "picture_search", speed = speed, ownSocket = ownSocket, company = company(helper.slot),
                    lent = lent?.let { own -> { use -> own.lend(helper.slot, use) } }) { response ->
                    // Refused before any work.
                    if (refused(response)) throw TierBusy(Blocked(ResponseStream.OVERLOAD, retryable = true))
                    finish(response)
                } }
            } catch (busy: TierBusy) {
                speed = ServiceTier.entries.find { it > speed } ?: throw busy.blocked
                Thread.sleep(TierFallback.PAUSE_MS)
                check(permit.active())
            }
        }
    }

    /** One request to the Decisions API of the decision model's company ([QuickChoice]). Never tried again. */
    fun choose(request: Map<String, Any?>, permit: AccessWindow): Map<String, Any?> {
        check(permit.agent && permit.active())
        val model = QuickModel.entries.single { it.id == request["model"] }
        val bytes = EngineJson.write(request).toByteArray()
        RequestLimit.check(bytes.size)
        return post(permit, bytes.size, { check(permit.active()); it.write(bytes) }, minOf(QuickChoice.MOST_MS, permit.remainingMs), readMs = QuickChoice.MOST_MS.toInt(),
            name = "quick", tiered = false, company = quick.getValue(model)) { checkNotNull(EngineJson.read(it.toString())) }
    }

    /** A lost connection gets one fresh attempt inside the original allowance. */
    fun pictures(step: Act.FindPictures, permit: AccessWindow): PictureRequest.Matches? {
        val helper = Helper.current
        val start = SystemClock.elapsedRealtime()
        val until = start + minOf(CALL_TIMEOUT_MS, permit.remainingMs)
        val request = PictureRequest.request(step)
        return SecondTry.ask(permit, network,
            lost = { TimingLog.i("AirhandTiming", "Picture search connection lost") },
            ready = { until > SystemClock.elapsedRealtime() && permit.renewTask() }) { again ->
            helperCall(request, permit, helper, until = until, ownSocket = again) { response ->
                PictureRequest.pictures(checkNotNull(EngineJson.read(response.toString()))) {
                    TimingLog.i("AirhandTiming", "picture_search duration_ms=${SystemClock.elapsedRealtime() - start} result=$it")
                }
            }
        }
    }

    /** One rolling conversation summary, by the helper, not streamed. [lent]: of a call that has ended. */
    fun summarise(fold: SessionTranscript.Fold, permit: AccessWindow, lent: SummaryKey? = null): SessionTranscript.FoldReply {
        val helper = Helper.current
        val request = checkNotNull(EngineJson.read(ConversationSummary.request(fold, ConversationSettings.summariser.copy(model = Sol.MODEL))))
        return ConversationSummary.parse(checkNotNull(EngineJson.read(small(request, permit, helper, general = false, lent = lent).toString())), fold)
    }

    private fun refused(response: JSONObject, used: Boolean = false) =
        response.optString("status") == "failed" && TierFallback.failed(map(response.optJSONObject("error")), used)

    /** A tier gave way. The decision goes on at the next tier, or ends with [blocked] at the last. */
    private class TierBusy(val blocked: Blocked) : Exception()

    private fun <T> post(
        permit: AccessWindow, length: Int, write: (OutputStream) -> Unit, timeoutMs: Long, timing: CallTiming = CallTiming(), readMs: Int = 18_000,
        /** For the timing log. */
        name: String? = null, speed: ServiceTier? = null,
        /** A busy speed gives way to the next one ([TierBusy]). */
        tiered: Boolean = true,
        /** Never a connection from the shared pool. */
        ownSocket: Boolean = false, company: Company,
        /** The company's credential as [SummaryKey] holds it, used before the stored one. */
        lent: (((ByteArray) -> Unit) -> Boolean)? = null, finish: (JSONObject) -> T
    ): T {
        // Each post is one physical call: a tier fallback reuses the timing but never an earlier attempt's counts.
        timing.attempt()
        val connection = URL(company.url).openConnection() as HttpsURLConnection
        if (ownSocket) connection.sslSocketFactory = OwnSockets(connection.sslSocketFactory)
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(length)
        connection.setRequestProperty("Content-Type", "application/json")
        val plan = company.plan
        if (plan != null) {
            connection.setRequestProperty("Accept", "text/event-stream")
            connection.setRequestProperty("Accept-Encoding", "identity")
        }
        // On a Wi-Fi with dead IPv6, each new connection waited the whole timeout on the IPv6
        // address before Android tried IPv4. A healthy connect takes well under a second.
        connection.connectTimeout = 2_500
        connection.readTimeout = readMs
        permit.bind { abort.execute { connection.disconnect() } }
        // Connect and read timeouts alone do not cover a stalled upload or a trickling response.
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val timeout = abort.schedule({ connection.disconnect() }, timeoutMs, TimeUnit.MILLISECONDS)
        fun checkAccess() {
            check(permit.active())
            if (SystemClock.elapsedRealtime() >= deadline) throw SocketTimeoutException()
        }
        var consumed = false
        var connected = false
        var token = ""
        try {
            fun attach(secret: String) { for ((name, value) in company.headers(secret)) connection.setRequestProperty(name, value) }
            if (lent?.invoke { held -> String(held, Charsets.US_ASCII).let { if (plan != null) token = it; attach(it) } } == true) Unit
            else if (plan != null) plan.authorize(permit) { token = it; attach(it) }
            else try {
                checkNotNull(company.key).authorize(permit) { key -> attach(String(key, Charsets.US_ASCII)) }
            } catch (_: Exception) {
                throw Blocked("Unlock and check the ${company.name} key in Setup.", FeedbackKind.SETUP)
            }
            timing.mark(CallTiming.Mark.KEY)
            checkAccess()
            // Sending would connect anyway. On its own, a reused connection can be told from a new one.
            connection.connect()
            connected = true
            timing.mark(CallTiming.Mark.CONNECTED)
            connection.outputStream.use {
                checkAccess()
                write(it)
            }
            timing.mark(CallTiming.Mark.SENT)
            val status = connection.responseCode
            timing.mark(CallTiming.Mark.FIRST_BYTE)
            val error = if (status != 200 && (permit.agent || plan != null)) errorOf(connection) else null
            if (status == 401 && plan != null) throw plan.refused(status, error?.get("code") as? String, token, permit)
            if (plan != null) ChatGpt.ending(error)?.let { throw it }
            if (status != 200 && tiered && TierFallback.status(status, error))
                throw TierBusy(if (ResponseStream.overloaded(error?.get("code")))
                    Blocked(ResponseStream.OVERLOAD, retryable = status != 429) else company.refusal(status, error))
            if ((status == 429 || status in 500..599) && ResponseStream.overloaded(error?.get("code")))
                throw Blocked(ResponseStream.OVERLOAD, retryable = status != 429)
            if (status != 200) throw company.refusal(status, error)
            val response = connection.inputStream.use { input ->
                if (plan == null) JSONObject(readResponse(input))
                else JSONObject(ResponseStream.read(input, errors = true, onTerminal = { timing.mark(CallTiming.Mark.TERMINAL) },
                    previewEvent = { false }, parts = true) {}).getJSONObject("response")
            }
            if (plan != null) {
                ChatGpt.ending(map(response.optJSONObject("error")))?.let { throw it }
                if (response.optString("status") == "completed") ChatGpt.limit(false)
            }
            consumed = true
            timing.mark(CallTiming.Mark.COMPLETE)
            response.optJSONObject("usage")?.let { usage ->
                fun number(o: org.json.JSONObject?, name: String) = o?.opt(name)?.let { (it as? Number)?.toLong() }
                timing.usage(number(usage, "input_tokens"), number(usage.optJSONObject("input_tokens_details"), "cached_tokens"),
                    number(usage, "output_tokens"), number(usage.optJSONObject("output_tokens_details"), "reasoning_tokens"))
                timing.count("cache_write_tokens", number(usage.optJSONObject("input_tokens_details"), "cache_write_tokens"))
            }
            checkAccess()
            val result = finish(response)
            check(permit.active())
            timing.mark(CallTiming.Mark.READY)
            return result
        } catch (_: JSONException) {
            throw Blocked("I couldn’t verify the ${company.name} response.", retryable = true)
        } catch (error: IOException) {
            val over = SystemClock.elapsedRealtime() >= deadline
            if (error is SocketTimeoutException || over)
                throw Blocked("${company.name} timed out.", FeedbackKind.NETWORK, timedOut = true, lost = !over && !connected)
            throw Blocked("The internet connection failed.", FeedbackKind.NETWORK, lost = true)
        } finally {
            timeout.cancel(false)
            permit.unbind()
            // Closing a consumed response returns the socket to Android’s shared connection pool. One of its own fits nobody else.
            if (!consumed || ownSocket) connection.disconnect()
            if (name != null) TimingLog.i("AirhandTiming", "call $name $timing asked=${speed?.wire ?: "none"}")
            if (BuildConfig.DEBUG) CallTiming.observer?.invoke(timing.fields())
        }
    }

    companion object {
        private const val RESPONSES = "https://api.openai.com/v1/responses"
        private const val DECISIONS = "https://api.openai.com/v1/decisions"
        private const val GOOGLE = "https://generativelanguage.googleapis.com/v1beta/decisions"

        /** Google refuses a key that is none with 400 and a reason. */
        internal fun googleRefusal(status: Int, error: Map<String, Any?>?) = when {
            status in 401..403 || "API_KEY_INVALID" in error?.get("details").toString() -> Blocked("Google declined this key. Check it in Setup.", FeedbackKind.SETUP)
            status == 429 -> Blocked("Google rate or usage limit reached.", FeedbackKind.LIMIT)
            else -> Blocked("Google couldn’t complete the request.", retryable = status in 500..599)
        }

        internal fun refusal(status: Int) = when (status) {
            401, 403 -> Blocked("OpenAI declined this key. Check project access.", FeedbackKind.SETUP)
            429 -> Blocked("OpenAI rate or usage limit reached.", FeedbackKind.LIMIT)
            else -> Blocked("OpenAI couldn’t complete the request.", retryable = status in 500..599)
        }

        private fun map(json: JSONObject?): Map<String, Any?>? = json?.let { j -> j.keys().asSequence().associateWith { j.opt(it) } }

        /** The error object of a refused request, read within a small bound. */
        private fun errorOf(connection: HttpsURLConnection): Map<String, Any?>? = runCatching {
            connection.errorStream?.use { map(JSONObject(it.readNBytes(16_384).decodeToString()).optJSONObject("error")) }
        }.getOrNull()
        private val warmup = Executors.newSingleThreadExecutor()

        internal fun prepare(connection: java.net.HttpURLConnection) {
            var complete = false
            try {
                connection.requestMethod = "HEAD"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 1500
                connection.readTimeout = 1500
                // Even a method-not-allowed reply establishes the TLS session. No redirects or retries.
                val status = connection.responseCode
                if (status >= 400) connection.errorStream?.close() else connection.inputStream.close()
                complete = status in 200..599
            } finally {
                if (!complete) connection.disconnect()
            }
        }

        private const val CALL_TIMEOUT_MS = 25_000L
        private val abort = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }

        internal fun readResponse(input: InputStream): String {
            val limit = 131_072
            val data = input.readNBytes(limit + 1)
            if (data.size > limit) throw Blocked("The OpenAI response was too large.")
            return try {
                data.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                throw Blocked("I couldn’t verify the OpenAI response.", retryable = true)
            }
        }

        fun answer(response: JSONObject): JSONObject {
            require(response.getString("status") == "completed")
            val out = response.getJSONArray("output")
            val message = (0 until out.length()).map { out.getJSONObject(it) }
                .filter { it.getString("type") != "reasoning" }.single()
            require(message.getString("type") == "message")
            val content = message.getJSONArray("content")
            require(content.length() == 1)
            val part = content.getJSONObject(0)
            require(part.getString("type") == "output_text")
            return JSONObject(part.getString("text"))
        }
    }
}
