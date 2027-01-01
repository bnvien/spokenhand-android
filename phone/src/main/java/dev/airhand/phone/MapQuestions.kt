package dev.airhand.phone

import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Asks the planner's model about an app that is being mapped: each question by itself, with none of the planner's rules, at the regular speed.
 * tools/map_sort.py measures the first two, with the texts in resources/map as they are sent here. A failed question is no answer, and nothing is
 * pressed without one.
 */
internal class MapQuestions(private val profile: LineProfile, private val title: String, private val allowed: () -> Boolean,
                            private val known: Set<String>, private val hosts: Set<String>, private val app: String, private val link: () -> ModelLink) : MapMind, AutoCloseable {
    private val aside = Executors.newSingleThreadExecutor { Thread(it, "airhand-map-look").apply { isDaemon = true } }
    @Volatile private var closed = false
    private val open = java.util.Collections.synchronizedSet(HashSet<ModelLink>())
    /** Lab only: fewer than [MOST], and none of them kept back. */
    internal var most = MOST
    internal var brief = false
    var asked = 0
        private set
    /** Why the last question got no answer, in words for the owner. Null: it got one. */
    @Volatile var refusal: String? = null
        private set
    @Volatile override var ended = false
        private set
    /** An answer that was on its way beside it takes back nothing that is over. */
    @Synchronized private fun told(problem: Blocked?, over: Boolean = problem?.over == true) { if (!ended) { refusal = problem?.explanation; ended = over } }

    override fun sort(controls: List<MapControl>): Map<MapControl, MapMind.Sorted>? {
        val page = listOf(mapOf("page" to 1, "app" to title, "controls" to controls.mapIndexed { i, it ->
            linkedMapOf<String, Any?>("n" to i + 1, "label" to it.name, "kind" to it.kind).apply { if (it.id.isNotEmpty()) put("id", it.id) } }))
        val said = ask("sort", controlForm("does" to words(MapMind.Does.entries.map { it.name.lowercase() }), "worth" to words(MapMind.Worth.entries.reversed().map { it.name.lowercase() })), wrapped(page)) ?: return null
        return numbered(said).mapNotNull { one -> controls.getOrNull(one.first - 1)?.let { it to MapMind.Sorted(MapMind.Does.entries.firstOrNull { d -> d.name.lowercase() == one.second["does"] } ?: MapMind.Does.UNSURE,
            MapMind.Worth.entries.firstOrNull { w -> w.name.lowercase() == one.second["worth"] } ?: MapMind.Worth.LITTLE) } }
            // Two answers for one control: the more serious one counts.
            .groupBy({ it.first }, { it.second }).mapValues { (_, all) -> all.firstOrNull { it.does != MapMind.Does.OPENS } ?: all.first() }
    }

    override fun look(picture: ByteArray, name: String): Future<Boolean> = if (closed) CompletableFuture.completedFuture(false) else aside.submit<Boolean> {
        val said = ask("look", controlForm("shows" to TEXT, "leaves" to words(listOf("nothing", "something", "unclear"))), ring(name), listOf(picture))
        said != null && numbered(said).let { all -> all.isNotEmpty() && all.all { it.second["leaves"] == "nothing" } }
    }

    override fun basket(picture: ByteArray, name: String): Future<Boolean> = if (closed) CompletableFuture.completedFuture(false) else aside.submit<Boolean> {
        val said = ask("basket", controlForm("shows" to TEXT, "at_once" to words(listOf("no", "yes", "unclear"))), ring(name), listOf(picture))
        said != null && numbered(said).let { all -> all.isNotEmpty() && all.all { it.second["at_once"] == "no" } }
    }

    /** A name on the screen may hold a quotation mark. Nothing of it stands outside its own. */
    private fun ring(name: String) = "One ring, number 1 on page 1, around “${ChatItem.unquoted(name.take(100))}”. Answer for it."

    override fun after(pictures: List<ByteArray>, name: String, kind: String, change: MapChange): Future<MapMind.After?> = if (closed) CompletableFuture.completedFuture(null) else aside.submit<MapMind.After?> {
        val said = ask("after", AFTER, noticed(name, kind, change), pictures) ?: return@submit null
        MapMind.Did.entries.firstOrNull { it.name.lowercase() == said["what"] }?.let { MapMind.After(it, reason(said["why"] as? String ?: "")) }
    }
    private fun noticed(name: String, kind: String, change: MapChange) = EngineJson.write(linkedMapOf<String, Any?>("app" to title, "pressed" to name.take(100), "kind" to kind).apply {
        put("still_in_place", !change.gone)
        if (change.name) {
            // Of long names the part where they differ.
            val from = change.was.commonPrefixWith(change.now).length.let { if (it <= 60) 0 else it - 30 }
            put("called_before", change.was.drop(from).take(100))
            put("called_now", change.now.drop(from).take(100))
        }
        if (change.selected) put("selected", "differs")
        if (change.checked) put("ticked", "differs")
        put("words_that_differ_elsewhere", change.words)
    })

    override fun last() { walking = false }
    /** Some questions are kept for the last thing a run does, and for writing. */
    private var walking = true

    override fun addresses(pages: List<MapPage>): List<Pair<MapAddress.Kind, String>> {
        val said = ask("addresses", form("addresses", "kind" to words(MapAddress.Kind.entries.map { it.name.lowercase() }), "address" to TEXT), EngineJson.write(mapOf("app" to title, "package" to app,
            "hosts" to offered(hosts), "pages" to pages.take(8).map { p -> p.labels.keys.take(12).toList() }))) ?: return emptyList()
        return (said["addresses"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.mapNotNull { one ->
            val kind = MapAddress.Kind.entries.firstOrNull { it.name.lowercase() == one["kind"] } ?: return@mapNotNull null
            (one["address"] as? String)?.let { kind to it }
        }
    }

    /** A large shop has dozens of hosts, most of them for links or for other countries. Its own pages are mostly on "www". */
    private fun offered(hosts: Set<String>) = hosts.sortedWith(compareBy({ !it.startsWith("www.") }, { it.substringAfterLast('.') !in setOf("com", "org", "net", "app", java.util.Locale.getDefault().country.lowercase()) }, { it.length }, { it })).take(12)

    /** What the pages are called and which labels matter. The model sees only labels that passed [MapLabels]. */
    fun names(pages: List<MapPage>): Map<Int, MapText.Named> = pages.filter { it.labels.isNotEmpty() }.chunked(PAGES).fold(emptyMap()) { all, some ->
        val labels = some.associate { it.number to it.labels.values.toList() }
        val said = ask("write", form("pages", "page" to NUMBER, "name" to TEXT, "labels" to NUMBERS, "passing" to NUMBERS), EngineJson.write(mapOf("app" to title, "names_taken" to all.values.mapNotNull { it.name }, "pages" to some.map { p ->
            mapOf("page" to p.number, "opened_by" to MapText.opened(p, pages), "is" to if (p.panel) "menu" else if (p.example) "one entry of a list" else "page",
                "labels" to labels.getValue(p.number).mapIndexed { i, it -> mapOf("n" to i + 1, "label" to it.text, "kind" to it.kind.name.lowercase()) }) })))
        all + (said?.get("pages") as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.mapNotNull { one ->
            val number = one["page"] as? Int
            val mine = labels[number] ?: return@mapNotNull null
            fun labels(which: String) = (one[which] as? List<*>).orEmpty().mapNotNull { n -> (n as? Int)?.let { mine.getOrNull(it - 1) } }.distinct()
            // The tabs are known by how they stand on the page.
            checkNotNull(number) to MapText.Named((one["name"] as? String)?.let { MapText.name(it, known) }, labels("labels").map { it.text }, labels("passing").filter { it.kind != MapLabel.Kind.TAB }.map { it.text }.toSet())
        }
    }

    // ---- One question

    private fun wrapped(list: List<Any?>) = EngineJson.write(mapOf("x" to list)).removePrefix("{\"x\":").removeSuffix("}")
    private fun numbered(said: Map<String, Any?>) = (said["controls"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.mapNotNull { one -> (one["n"] as? Int)?.let { it to one } }
    private fun controlForm(vararg more: Pair<String, Any?>) = form("controls", "page" to NUMBER, "n" to NUMBER, *more)

    /** The packet, whole, as it leaves the phone. */
    internal fun packet(question: String, form: Map<String, Any?>, words: String, pictures: List<ByteArray>): String {
        val rules = text(question)
        val images = pictures.map { Base64.getEncoder().encodeToString(it) }
        val request: Map<String, Any?> = if (profile.provider.slot == KeySlot.ANTHROPIC) linkedMapOf("model" to profile.model, "max_tokens" to ROOM, "stream" to true, "thinking" to mapOf("type" to "adaptive"),
            "system" to listOf(mapOf("type" to "text", "text" to rules)), "output_config" to mapOf("effort" to "low", "format" to mapOf("type" to "json_schema", "schema" to form)),
            "messages" to listOf(mapOf("role" to "user", "content" to images.map { mapOf("type" to "image", "source" to mapOf("type" to "base64", "media_type" to "image/jpeg", "data" to it)) } + mapOf("type" to "text", "text" to words))))
        else linkedMapOf("type" to "response.create", "model" to profile.model, "store" to false, "max_output_tokens" to ROOM, "reasoning" to mapOf("effort" to "low"), "service_tier" to ServiceTier.DEFAULT.wire,
            "text" to mapOf("format" to mapOf("type" to "json_schema", "name" to "app_map", "strict" to true, "schema" to form)),
            "input" to listOf(mapOf("role" to "developer", "content" to listOf(mapOf("type" to "input_text", "text" to rules))),
                mapOf("role" to "user", "content" to images.map { mapOf("type" to "input_image", "detail" to "high", "image_url" to "data:image/jpeg;base64,$it") } + mapOf("type" to "input_text", "text" to words))))
        return EngineJson.write(if (profile.provider.slot == KeySlot.CHATGPT) ChatGpt.body(request) else request)
    }

    private fun ask(question: String, form: Map<String, Any?>, words: String, pictures: List<ByteArray> = emptyList()): Map<String, Any?>? {
        val packet = packet(question, form, words, pictures)
        synchronized(this) {
            // The last few are for writing: also a run that ends at its caps gives a map with good names.
            // Whatever may still be pressed, the question after it has to be left.
            val kept = if (question == "write") 0 else if (question == "after") WRITING else if (walking) WRITING + BASKET + 1 else WRITING
            if (closed || ended || !allowed() || asked >= most - (if (most == MOST) kept else minOf(kept, most / 2 - 1).takeIf { !brief } ?: 0)) return null
            asked++
        }
        val began = System.nanoTime()
        fun ms() = (System.nanoTime() - began) / 1_000_000
        val wire = link()
        open += wire
        val late = timer.schedule({ wire.close() }, LATE_MS, TimeUnit.MILLISECONDS)
        var end = "failed"
        try {
            wire.connect()
            if (closed || ended || !allowed()) return null
            wire.send(packet)
            val read = profile.provider.reader()
            var room = 262_144
            while (true) {
                val data = wire.receive()
                room -= data.length
                require(room >= 0)
                when (val event = read(checkNotNull(EngineJson.read(data)))) {
                    is LineEvent.Refused -> { end = "refused"; profile.provider.refusal(event.status ?: 500).let { told(it, over = it.over && !event.gone) }; return null }
                    is LineEvent.Done -> {
                        val reply = event.reply
                        end = reply.end.name.lowercase()
                        told(null)
                        return if (reply.end == LineReply.End.COMPLETE && !closed) reply.text?.let { EngineJson.read(it) } else null
                    }
                    else -> Unit
                }
            }
        } catch (problem: Exception) {
            if (problem is Blocked) { told(problem); if (!problem.retryable) end = "blocked" }
            return null
        } finally {
            late.cancel(false)
            open -= wire
            runCatching { wire.close() }
            runCatching { TimingLog.i("AirhandTiming", "Map question=$question ms=${ms()} end=$end asked=$asked") }
        }
    }

    /** From any thread: no further question, and those on their way end. */
    override fun close() {
        closed = true
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
        aside.shutdownNow()
    }

    companion object {
        /** The most questions of one run. */
        const val MOST = 90
        private const val WRITING = 3
        private const val BASKET = 5
        const val ROOM = 2_048
        private const val LATE_MS = 25_000L
        private const val PAGES = 7
        private val timer = java.util.concurrent.ScheduledThreadPoolExecutor(1) { Thread(it, "airhand-map-timer").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }

        private val TEXT = mapOf("type" to "string")
        private val NUMBER = mapOf("type" to "integer")
        private val NUMBERS = mapOf("type" to "array", "items" to NUMBER)
        private fun words(of: List<String>) = mapOf("type" to "string", "enum" to of)
        private fun form(name: String, vararg fields: Pair<String, Any?>) = mapOf("type" to "object", "additionalProperties" to false, "required" to listOf(name), "properties" to mapOf(name to mapOf("type" to "array", "items" to
            mapOf("type" to "object", "additionalProperties" to false, "required" to fields.map { it.first }, "properties" to linkedMapOf(*fields)))))
        internal val AFTER = mapOf("type" to "object", "additionalProperties" to false, "required" to listOf("why", "what"), "properties" to linkedMapOf("why" to TEXT, "what" to words(MapMind.Did.entries.map { it.name.lowercase() })))
        /** What the owner may read of a model's words: one short line. */
        internal fun reason(raw: String): String {
            val line = raw.map { if (it.isWhitespace()) ' ' else it }.filterNot { it in "“”\"{}<>" || LocalDraft.unsafeCharacter(it) }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ").trimEnd('.', '!', ' ')
            return if (line.length <= LONGEST_REASON) line else line.take(LONGEST_REASON + 1).substringBeforeLast(' ').take(LONGEST_REASON).trimEnd(',', ';', ' ') + "…"
        }
        private const val LONGEST_REASON = 60
        fun text(name: String) = checkNotNull(MapQuestions::class.java.getResourceAsStream("/map/$name.txt")).bufferedReader().use { it.readText() }.trim()
    }
}
