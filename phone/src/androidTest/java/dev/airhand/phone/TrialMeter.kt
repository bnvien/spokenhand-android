package dev.airhand.phone

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Proxy
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * The cap of a paid lab run. The app counts no costs, so this stands around what carries its requests: the planner's socket and every HTTPS
 * request to a provider. Each is held at about the most it can cost before it goes out, and none goes out past [cap] or [most]. Costs are in
 * millionths of a US dollar, by the prices of tools/usage.py. In this test process only. [ResearcherProbe] checks it without a connection.
 */
internal class TrialMeter(private val cap: Long, private val most: Int = Int.MAX_VALUE, /** Null: any. */ private val only: String? = null) {
    /** [hold]: what it was held at. As long as [held], no answer has said what it took. */
    class Call(val claude: Boolean, val price: Price, val times: Int, val hold: Long) {
        val began = SystemClock.elapsedRealtime()
        var held = true
        var input = 0
        var output = 0
        var ms = 0L
        var cost = hold
    }
    /** US cents per million tokens. Read from the cache a twentieth, written to it a quarter more. */
    class Price(val input: Int, val output: Int) {
        fun cost(fresh: Int, read: Int, written: Int, out: Int) = (fresh * 100L * input + read * 5L * input + written * 125L * input + out * 100L * output + 9_999) / 10_000
    }

    private val calls = mutableListOf<Call>()
    @Synchronized fun calls() = calls.toList()

    /** Before [body] goes out. [known]: tokens the provider already has of the conversation. */
    @Synchronized private fun before(body: String, known: Int = 0): Call {
        val request = checkNotNull(EngineJson.read(body))
        val model = request["model"] as String
        val price = checkNotNull(PRICES[model]) { "No price" }
        val pictures = PICTURE.findAll(body).count()
        val claude = model.startsWith("claude")
        val web = "tools" in request
        val input = if (web) if (claude) 400_000 else 140_000
            else known + PICTURE.replace(body, "").toByteArray().size + 2_000 + pictures * if ("\"original\"" in body) 36_000 else 2_800
        val output = (request["max_output_tokens"] ?: request["max_tokens"]) as? Int ?: Sol.MAX_OUTPUT
        val times = times(ServiceTier.find(request["service_tier"] as? String) ?: ServiceTier.DEFAULT)
        val hold = price.cost(0, 0, input, output) * times + if (web) 6 * SEARCH + CODE else 0
        if (only != null && model != only || calls.size >= most || only != null && calls.count { it.held } >= OPEN || calls.sumOf { it.cost } + hold > cap)
            throw Blocked("The cap of this trial is reached.", FeedbackKind.LIMIT)
        return Call(claude, price, times, hold).also { calls += it }
    }

    /** Refused without an answer. */
    @Synchronized private fun refused(call: Call) { call.held = false; call.cost = 0; call.ms = SystemClock.elapsedRealtime() - call.began }

    /** [events]: the whole answer, or all its events. One that broke off or has no counts stays held, unless OpenAI said that it made none. */
    @Synchronized private fun after(call: Call, events: List<Map<String, Any?>>) {
        val parts = events.flatMap { listOfNotNull(it, it["response"] as? Map<*, *>, it["message"] as? Map<*, *>) }
        val usage = parts.mapNotNull { it["usage"] as? Map<*, *> }.fold(emptyMap<Any?, Any?>()) { all, more -> all + more.filterValues { it != null } }
        fun count(name: String, of: Any? = usage) = ((of as? Map<*, *>)?.get(name) as? Number)?.toInt()
        val details = usage["input_tokens_details"]
        val read = count("cached_tokens", details) ?: count("cache_read_input_tokens") ?: 0
        val new = count("input_tokens") ?: count("total_input_tokens")
        if (new == null || call.claude && parts.none { it["type"] == "message_stop" }) {
            if (!call.claude && parts.any { it["type"] == "error" || it["status"] == "failed" }) refused(call)
            return
        }
        val created = count("cache_creation_input_tokens") ?: 0
        // Claude counts what is new apart from the cache, the others all together.
        val input = if (call.claude) new + read + created else new
        // Without a count of its own all that is new may have been written to the cache.
        val written = if (call.claude) created else count("cache_write_tokens", details) ?: if ("total_input_tokens" in usage) 0 else input - read
        val items = parts.flatMap { (it["output"] as? List<*>).orEmpty() }.mapNotNull { it as? Map<*, *> }
        val searches = count("web_search_requests", usage["server_tool_use"]) ?: items.count { it["type"] == "web_search_call" && (it["action"] as? Map<*, *>)?.get("type") !in PAGES }
        call.input = input
        call.output = count("output_tokens") ?: 0
        val times = parts.firstNotNullOfOrNull { ServiceTier.find(it["service_tier"] as? String) }?.let(::times) ?: call.times
        call.cost = call.price.cost(input - read - written, read, written, call.output) * times + searches * SEARCH + if (items.any { it["type"] == "shell_call" }) CODE else 0
        call.ms = (SystemClock.elapsedRealtime() - call.began).coerceAtLeast(1)
        call.held = false
    }

    /** The planner's socket. It keeps a conversation, which each of its calls reads again. */
    private inner class Line(private val real: ModelLink) : ModelLink by real {
        private var known = 0
        private var call: Call? = null
        override fun send(text: String) {
            call = before(text, if (EngineJson.read(text)?.get("previous_response_id") == null) 0 else known)
            real.send(text)
        }
        override fun receive() = real.receive().also { data ->
            val event = EngineJson.read(data) ?: return@also
            val now = call ?: return@also
            if (event["type"] == "error") refused(now)
            else if (event["response"] != null && event["type"] in ENDS) { after(now, listOf(event)); known = now.input + now.output }
        }
    }

    private inner class Request(private val real: HttpsURLConnection) : HttpsURLConnection(real.url) {
        private var call: Call? = null
        override fun getOutputStream(): OutputStream = object : ByteArrayOutputStream() {
            override fun close() {
                if (call != null) return
                call = before(toString("UTF-8"))
                real.outputStream.use(::writeTo)
            }
        }
        override fun getResponseCode() = real.responseCode.also { if (it >= 400) call?.let(::refused) }
        override fun getInputStream(): InputStream = object : FilterInputStream(real.inputStream) {
            private val copy = ByteArrayOutputStream()
            override fun read() = super.read().also { if (it >= 0) copy.write(it) }
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also { if (it > 0) copy.write(b, off, it) }
            override fun close() {
                super.close()
                val text = copy.toString("UTF-8")
                val events = if (text.startsWith("{")) listOf(text) else text.lines().filter { it.startsWith("data:") }.map { it.substring(5) }
                call?.let { after(it, events.mapNotNull { e -> runCatching { EngineJson.read(e) }.getOrNull() }) }
            }
        }
        override fun getErrorStream() = real.errorStream
        override fun setRequestProperty(key: String, value: String) = real.setRequestProperty(key, value)
        override fun setRequestMethod(method: String) { real.requestMethod = method }
        override fun setInstanceFollowRedirects(follow: Boolean) { real.instanceFollowRedirects = follow }
        override fun setUseCaches(use: Boolean) { real.useCaches = use }
        override fun setDoOutput(output: Boolean) { real.doOutput = output }
        override fun setFixedLengthStreamingMode(length: Int) = real.setFixedLengthStreamingMode(length)
        override fun setConnectTimeout(ms: Int) { real.connectTimeout = ms }
        override fun setReadTimeout(ms: Int) { real.readTimeout = ms }
        override fun getSSLSocketFactory(): SSLSocketFactory = real.sslSocketFactory
        override fun setSSLSocketFactory(factory: SSLSocketFactory) { real.sslSocketFactory = factory }
        override fun connect() = real.connect()
        override fun disconnect() = real.disconnect()
        override fun usingProxy() = real.usingProxy()
        override fun getCipherSuite(): String = real.cipherSuite
        override fun getLocalCertificates() = real.localCertificates
        override fun getServerCertificates() = real.serverCertificates
    }

    /** From here on every request of this process counts, until [stop]. [standIn]: [FarEnd] answers them, and opens every address itself. */
    fun start(standIn: Boolean = false) {
        check(active == null)
        if (!standIn) handler
        active = this
        FasterPlanner.testLink = { real -> real().let { if (it is PlannerSocket) Line(it) else it } }
    }
    fun stop() { active = null; FasterPlanner.testLink = null }

    companion object {
        /** Without one nothing paid may begin. */
        @Volatile var active: TrialMeter? = null
            private set
        private const val OPEN = 3
        private const val SEARCH = 10_000L
        private const val CODE = 30_000L
        private val ENDS = setOf("response.completed", "response.failed", "response.incomplete")
        private val PAGES = setOf("open_page", "find_in_page")
        private val PICTURE = Regex("[A-Za-z0-9+/=]{1000,}")
        private val PRICES = mapOf(Sol.MODEL to Price(200, 1_000), AgentBudget.ASTRA to Price(800, 4_000), ClaudeProfile.OPUS.model to Price(400, 2_000),
            ClaudeProfile.SONNET.model to Price(200, 1_000), QuickModel.LUNA.id to Price(10, 0), QuickModel.GEMINI.id to Price(10, 0))
        fun price(model: String) = PRICES.getValue(model)
        fun times(tier: ServiceTier) = when (tier) {
            ServiceTier.DEFAULT -> 1
            ServiceTier.FAST -> 2
            ServiceTier.ULTRAFAST -> if (java.time.LocalDate.now() > java.time.LocalDate.of(2027, 2, 28)) 6 else 3
        }
        /** What the Mac reckons with for one call of a planner, in cents (tools/usage.py). */
        fun holdCents(profile: LineProfile) = when (profile) {
            ClaudeProfile.OPUS -> 22
            ClaudeProfile.SONNET -> 11
            else -> (if (profile.model == AgentBudget.ASTRA) 40 else 10) * times(profile.speed)
        }

        fun around(real: HttpsURLConnection): HttpsURLConnection = active?.takeIf { real.url.host in HOSTS }?.Request(real) ?: real
        private val HOSTS = setOf("api.openai.com", "api.anthropic.com", "generativelanguage.googleapis.com")
        /** Once in a process. An address made from this one before that keeps Android's own way to open it. */
        private val handler by lazy {
            val android = URL("https://api.openai.com/")
            URL.setURLStreamHandlerFactory { protocol ->
                if (protocol != "https") null else object : URLStreamHandler() {
                    override fun openConnection(url: URL): URLConnection = around(URL(android, url.toString()).openConnection() as HttpsURLConnection)
                    override fun openConnection(url: URL, proxy: Proxy): URLConnection = URL(android, url.toString()).openConnection(proxy)
                }
            }
        }
    }
}
