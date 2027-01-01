package dev.airhand.phone

/** Replay only. Attaching the tool slowed every matched planner step.
 * Keep the candidate isolated from the shipping planner while the owner considers alternatives. */
internal class PlannerSearch(private val now: () -> Long = { System.nanoTime() / 1_000_000 },
                             private val progress: () -> Unit = {}) {
    private var started: Long? = null
    private var ended: Long? = null
    private var commentary = false
    private var result = "failed"
    val used get() = started != null
    private fun start() {
        if (!used) {
            started = now()
            progress()
        }
    }

    /** Return false only for text which must not reach StepStream. Always consume the terminal event. */
    fun event(event: Map<*, *>): Boolean {
        val item = event["item"] as? Map<*, *>
        when (event["type"]) {
            "response.output_item.added", "response.output_item.done" -> when (item?.get("type")) {
                "message" -> commentary = item["phase"] == "commentary"
                "web_search_call" -> {
                    start()
                    if (item["status"] == "completed" && ended == null) ended = now()
                }
            }
            "response.web_search_call.in_progress", "response.web_search_call.searching" -> start()
            "response.web_search_call.completed" -> {
                start()
                ended = now()
            }
            "response.output_text.delta" -> return !commentary && !used
        }
        return true
    }

    fun timing(active: Boolean): String? = started?.let {
        val code = if (active) result else "cancelled"
        "planner_search duration_ms=${(ended ?: now()) - it} result=$code"
    }

    var evidence: WebEvidence? = null
        private set

    /** Validate the final message separately from any tool output or intermediate messages. */
    fun finalText(response: Map<String, Any?>): String {
        val rows = (response["output"] as List<*>).map { it as Map<*, *> }
        val calls = rows.filter { it["type"] == "web_search_call" }
        if (calls.isNotEmpty()) start()
        require(response["status"] == "completed")
        val final = rows.filterNot { it["type"] == "reasoning" || it["type"] == "web_search_call" ||
            it["type"] == "message" && it["phase"] == "commentary" }.single()
        require(final["type"] == "message" && final["role"] == "assistant")
        val part = (final["content"] as List<*>).single() as Map<*, *>
        require(part["type"] == "output_text")
        val text = part["text"] as String
        if (!used) return text
        val completed = calls.filterNot { it["status"] == "searching" }.single()
        require(completed["status"] == "completed")
        val action = completed["action"] as Map<*, *>
        require(action["type"] == "search")
        val answer = checkNotNull(EngineJson.read(text, strict = true))
        val step = (answer["steps"] as List<*>).single() as Map<*, *>
        val act = step["act"] as Map<*, *>
        require(act["op"] == "Finish" && step["effect"] == "NONE")
        val finding = act["evidence"] as String
        val links = linkedMapOf<java.net.URI, String>()
        fun collect(items: Any?, annotation: Boolean) {
            for (item in items as? List<*> ?: return) {
                val source = item as? Map<*, *> ?: continue
                if (annotation && source["type"] != "url_citation") continue
                val url = HostedSearch.link(source["url"]) ?: continue
                // Strict JSON can cite a URL verbatim without a message annotation.
                // Accept it only when the tool itself reported that exact URL.
                if (!annotation && finding.split(' ', '\n', '\t').none { it == url.toString() }) continue
                val title = (source["title"] as? String)?.trim()?.takeIf { it.length in 1..120 }
                links[url] = title ?: url.host
            }
        }
        collect(part["annotations"], true)
        val annotated = links.isNotEmpty()
        if (!annotated) collect(action["sources"], false)
        result = "no_citation"
        require(links.isNotEmpty())
        val provenance = if (annotated) "provider annotation" else "planner citation matched to consulted URL"
        evidence = WebEvidence("Planner finding ($provenance): $finding", links)
        result = "cited"
        return text
    }

    companion object {
        val options = mapOf("tools" to listOf(mapOf("type" to "web_search", "search_context_size" to "low")),
            "tool_choice" to "auto", "max_tool_calls" to 1, "include" to listOf("web_search_call.action.sources"))
    }
}
