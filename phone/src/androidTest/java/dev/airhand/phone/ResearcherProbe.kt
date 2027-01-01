package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock

/**
 * Free, lab only: the shipped lookups, sorters and summaries against prepared answers of both companies, each error once. No
 * connection is ever opened ([FarEnd]) and both keys are made up. Run: am instrument -w -r -e case researchers …/.PhoneProbe
 */
internal class ResearcherProbe(private val phone: PhoneApp, private val report: Bundle) {
    /** The lab's own cap, which so is checked too. */
    private val meter = TrialMeter(Long.MAX_VALUE / 2)
    private val asked = mutableListOf<FarEnd.Call>()
    private var replies = ArrayDeque<FarEnd.Reply>()
    private val failed = mutableListOf<String>()
    private var scenes = 0
    private fun body(call: FarEnd.Call) = checkNotNull(EngineJson.read(call.body.decodeToString()))

    private class Seen(val answer: WebEvidence?, val error: String?, val ms: Long, val calls: Int, val held: Long, val cost: Long)

    private fun scene(name: String, step: Act.Lookup, vararg prepared: FarEnd.Reply, check: (Seen) -> Boolean) {
        asked.clear()
        replies = ArrayDeque(prepared.toList())
        val before = meter.calls().size
        val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }.child()
        val began = SystemClock.elapsedRealtime()
        val got = runCatching { phone.model.search(step, permit, {}, null) }
        val spent = meter.calls().drop(before)
        val seen = Seen(got.getOrNull(), got.exceptionOrNull()?.let { (it as? Blocked)?.explanation ?: it.toString() }, SystemClock.elapsedRealtime() - began, spent.size, spent.filter { it.held }.sumOf { it.cost }, spent.filterNot { it.held }.sumOf { it.cost })
        // No question goes to the company that was not chosen, and none carries the other one's key.
        val claude = step.engine.model.slot == KeySlot.ANTHROPIC
        val right = asked.all { (it.url == AnthropicFormat.URL) == claude && (it.headers["x-api-key"]?.startsWith("sk-ant-lab") == true) == claude &&
            (it.headers["Authorization"]?.startsWith("Bearer sk-lab-") == true) == !claude }
        note(name, right && replies.isEmpty() && check(seen), "asked=${asked.size} left=${replies.size} right=$right calls=${seen.calls} held=${seen.held} cost=${seen.cost} " +
            "ms=${seen.ms} error=${seen.error} answer=${seen.answer?.quote}")
    }

    private fun note(name: String, ok: Boolean, what: String) {
        scenes++
        if (!ok) failed += name
        report.putString("scene_$name", (if (ok) "ok " else "FAILED ") + what)
    }

    // ---- Claude's events

    private fun sse(vararg events: Map<String, Any?>) = events.joinToString("") { "event: ${it["type"]}\ndata: ${EngineJson.write(it)}\n\n" }
    private fun begins() = mapOf("type" to "message_start", "message" to mapOf("id" to "m", "usage" to mapOf("input_tokens" to 5, "output_tokens" to 1)))
    private fun block(i: Int, first: Map<String, Any?>, vararg deltas: Map<String, Any?>) = (listOf(mapOf("type" to "content_block_start", "index" to i, "content_block" to first)) +
        deltas.map { mapOf("type" to "content_block_delta", "index" to i, "delta" to it) } + mapOf("type" to "content_block_stop", "index" to i)).toTypedArray()
    private fun search(i: Int, id: String) = block(i, mapOf("type" to "server_tool_use", "id" to id, "name" to "web_search", "input" to emptyMap<String, Any>()), mapOf("type" to "input_json_delta", "partial_json" to "{\"query\":\"lamp\"}"))
    private fun results(i: Int, id: String) = block(i, mapOf("type" to "web_search_tool_result", "tool_use_id" to id, "content" to listOf(mapOf("type" to "web_search_result", "url" to "https://lamps.example/pebble",
        "title" to "Pebble lamp", "encrypted_content" to "eA=="))))
    private fun says(i: Int, words: String) = block(i, mapOf("type" to "text", "text" to ""), mapOf("type" to "citations_delta", "citation" to mapOf("type" to "web_search_result_location",
        "url" to "https://lamps.example/pebble", "title" to "Pebble lamp", "encrypted_index" to "eA==")), mapOf("type" to "text_delta", "text" to words))
    private fun ends(stop: String, searches: Int = 1) = arrayOf(mapOf("type" to "message_delta", "delta" to mapOf("stop_reason" to stop, "container" to mapOf("id" to "box")), "usage" to mapOf("input_tokens" to 1_000,
        "output_tokens" to 100, "server_tool_use" to mapOf("web_search_requests" to searches))), mapOf("type" to "message_stop"))
    /** 1,000 tokens in and 100 out, and one search. */
    private val once = 4_000L + 2_000 + 10_000
    private fun refused(status: Int, type: String) = FarEnd.Reply(status, EngineJson.write(mapOf("type" to "error", "error" to mapOf("type" to type, "message" to "made up"))))

    private fun claude() {
        val deep = Act.Research("How heavy is the lamp?")
        val light = Act.Research("How heavy is the lamp?", kind = ResearchKind.QUICK, answer = false)
        val good = FarEnd.Reply(200, sse(begins(), *search(0, "s1"), *results(1, "s1"), *says(2, "It weighs 2 kg.\nThe maker says 2 kg."), *ends("end_turn")))
        scene("claude_deep", deep, good) { it.answer?.draft?.summary == "It weighs 2 kg." && it.answer.links.values.toList() == listOf("lamps.example") && it.cost == once && it.held == 0L }
        scene("claude_paused", deep, FarEnd.Reply(200, sse(begins(), *search(0, "s1"), *results(1, "s1"), *search(2, "s2"), *ends("pause_turn"))),
            FarEnd.Reply(200, sse(begins(), *results(0, "s2"), *says(1, "It weighs 2 kg.\nThe maker says 2 kg."), *ends("end_turn")))) {
            it.answer?.draft?.partial == false && it.calls == 2 && it.cost == 2 * once && body(asked[1])["container"] == "box" && (body(asked[1])["messages"] as List<*>).size == 2 }
        scene("claude_paused_forever", deep, *Array(1 + ClaudeSearch.PAUSES) { FarEnd.Reply(200, sse(begins(), *search(0, "s$it"), *ends("pause_turn"))) }) { it.answer == null && it.error == null && it.calls == 4 && it.held == 0L }
        scene("claude_light", light, FarEnd.Reply(200, sse(begins(), *search(0, "s1"), *results(1, "s1"), *says(2, "2 kg."), *ends("end_turn")))) {
            it.answer?.quote == "Light Researcher | 2 kg. | Sources: Pebble lamp https://lamps.example/pebble" && it.cost == once }
        scene("claude_unsearched", light, FarEnd.Reply(200, sse(begins(), *says(0, "2 kg."), *ends("end_turn", 0)))) { it.answer == null && it.error == null && it.cost == once - 10_000 }
        scene("claude_search_failed", light, FarEnd.Reply(200, sse(begins(), *search(0, "s1"), *block(1, mapOf("type" to "web_search_tool_result", "tool_use_id" to "s1",
            "content" to mapOf("type" to "web_search_tool_result_error", "error_code" to "unavailable"))), *says(2, "Perhaps 2 kg."), *ends("end_turn", 0)))) { it.answer == null && it.error == null }
        scene("claude_refuses", deep, FarEnd.Reply(200, sse(begins(), *search(0, "s1"), *results(1, "s1"), *says(2, "I can't.\nNo."), *ends("refusal")))) { it.answer == null && it.error == null && it.held == 0L }
        scene("claude_key", deep, refused(401, "authentication_error")) { it.error == "Anthropic declined this key. Check it in Setup." }
        scene("claude_credit", deep, refused(400, "billing_error")) { it.error == "Your Anthropic credit is used up." }
        scene("claude_limit", light, refused(429, "rate_limit_error")) { it.error == "Anthropic rate or usage limit reached." && it.held == 0L && it.cost == 0L }
        scene("claude_busy", deep, refused(529, "overloaded_error")) { it.error == "Anthropic couldn’t complete the request." && it.held == 0L }
        scene("claude_breaks", deep, FarEnd.Reply(200, sse(begins(), *search(0, "s1"), mapOf("type" to "error", "error" to mapOf("type" to "overloaded_error"))))) { it.error == "Anthropic couldn’t complete the request." && it.held > 0 }
        scene("claude_lost", deep, FarEnd.Reply(200, sse(begins(), *search(0, "s1"))), good) { it.answer?.draft?.summary == "It weighs 2 kg." && it.calls == 2 && it.held > 0 }
        scene("claude_slow", deep, FarEnd.Reply(200, sse(begins(), *search(0, "s1"), *results(1, "s1"), *says(2, "It weighs 2 kg.\nThe maker says")), stalls = true)) {
            it.answer?.draft?.partial == true && it.answer.draft.answer == "Partial answer. The maker says" && it.ms in 89_000..93_000 && it.held > 0 }
        scene("claude_slow_light", light, FarEnd.Reply(200, sse(begins(), *search(0, "s1")), stalls = true)) { it.answer == null && it.ms in 24_000..28_000 }
        val pictures = FarEnd.Reply(200, EngineJson.write(sol("fast") + ("output" to listOf(mapOf("id" to "w", "type" to "web_search_call", "status" to "completed", "results" to emptyList<Any>())))))
        scene("claude_no_pictures", Act.FindPictures("A lamp"), pictures) { body(asked[0])["model"] == Sol.MODEL && body(asked[0])["service_tier"] == "fast" }
        DeviceKey(phone, KeySlot.ANTHROPIC).eraseStoredKey()
        scene("claude_no_key", deep) { it.error == "Unlock and check the Anthropic key in Setup." && it.calls == 0 }
    }

    // ---- OpenAI's

    private fun sol(tier: String, text: String = "2 kg.") = mapOf("id" to "r", "status" to "completed", "service_tier" to tier, "usage" to mapOf("input_tokens" to 1_000, "output_tokens" to 100),
        "output" to listOf(mapOf("id" to "w", "type" to "web_search_call", "status" to "completed", "action" to mapOf("type" to "search")), mapOf("id" to "a", "type" to "message", "role" to "assistant",
            "content" to listOf(mapOf("type" to "output_text", "text" to text, "annotations" to listOf(mapOf("type" to "url_citation", "url" to "https://lamps.example/pebble", "title" to "Pebble lamp")))))))
    private fun small(tier: String, answer: Any) = FarEnd.Reply(200, EngineJson.write(mapOf("status" to "completed", "service_tier" to tier, "usage" to mapOf("input_tokens" to 1_000, "output_tokens" to 100),
        "output" to listOf(mapOf("type" to "message", "content" to listOf(mapOf("type" to "output_text", "text" to EngineJson.write(answer))))))))
    private fun busy(status: Int = 503) = FarEnd.Reply(status, EngineJson.write(mapOf("error" to mapOf("code" to "server_is_overloaded"))))
    private fun tiers() = asked.map { body(it)["service_tier"] }

    private fun openAi() {
        val deep = Act.Research("How heavy is the lamp?")
        val light = Act.Research("How heavy is the lamp?", kind = ResearchKind.QUICK, answer = false)
        fun streamed(tier: String) = FarEnd.Reply(200, sse(mapOf("type" to "response.completed", "response" to sol(tier, "It weighs 2 kg.\nThe maker says 2 kg."))))
        scene("sol_busy", deep, busy(429), streamed("fast")) { it.answer?.draft?.summary == "It weighs 2 kg." && tiers() == listOf("ultrafast", "fast") && it.held == 0L && it.cost == (2_500L + 1_000) * 2 + 10_000 }
        scene("sol_busy_late", deep, FarEnd.Reply(200, sse(mapOf("type" to "error", "error" to mapOf("code" to "server_is_overloaded")))), streamed("fast")) { it.answer != null && tiers() == listOf("ultrafast", "fast") && it.held == 0L }
        scene("sol_all_busy", light, busy(), busy(), busy()) { it.error == ResponseStream.OVERLOAD && tiers() == listOf("ultrafast", "fast", "default") && it.cost == 0L && it.held == 0L }
        scene("sol_served_slower", light, FarEnd.Reply(200, EngineJson.write(sol("default")))) { it.answer?.text == "2 kg." && it.cost == 2_500L + 1_000 + 10_000 }
        scene("sol_no_credit", light, FarEnd.Reply(429, EngineJson.write(mapOf("error" to mapOf("code" to "insufficient_quota"))))) { it.error == "OpenAI rate or usage limit reached." }
    }

    private fun helper() {
        var before = meter.calls().size
        fun paid() = meter.calls().drop(before).sumOf { it.cost }
        asked.clear()
        replies = ArrayDeque(listOf(busy(), small("default", mapOf("intent" to "CORRECT"))))
        val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
        val intent = runCatching { LiveFollowUp.create(phone.model).decide(listOf("Find a lamp"), listOf("a green one"), permit) }
        note("sorter_call", intent.getOrNull() == LiveFollowUp.Intent.CORRECT && tiers() == listOf("fast", "default") && paid() == 3_500L, "$intent ${tiers()} ${paid()}")
        asked.clear()
        replies = ArrayDeque(listOf(small("fast", mapOf("relation" to "CHANGE", "of" to listOf(1)))))
        fun typed(key: String, words: String) = ChatItem(key, 0, ChatItem.Kind.TYPED, words)
        val verdict = runCatching { ChatFollowUp.create(phone.model).decide(listOf(listOf(typed("a", "Which lamps?"))), typed("b", "only green ones"), permit) }
        note("sorter_chat", verdict.getOrNull() == ChatFollowUp.Verdict(ChatFollowUp.Kind.CHANGE, listOf(1)) && tiers() == listOf("fast"), "$verdict ${tiers()}")
        asked.clear()
        replies = ArrayDeque(listOf(small("fast", mapOf("narrative" to "They want a green lamp.", "new_items" to listOf(mapOf("item" to "Green lamp", "from" to 1)), "corrections" to emptyList<Any>()))))
        before = meter.calls().size
        val fold = SessionTranscript.Fold(null, listOf(SessionTranscript.Entry(1, 0, true, SessionTranscript.Kind.CONVERSATION, "I want a green lamp")), 1)
        val summary = runCatching { phone.model.summarise(fold, AccessWindow(SystemClock::elapsedRealtime) { true }) }
        note("summary", summary.getOrNull()?.narrative == "They want a green lamp." && body(asked[0])["model"] == Sol.MODEL && tiers() == listOf("fast") && paid() == 7_000L, "$summary ${tiers()} ${paid()}")
    }

    /** The decision models: one question to their own address with their own key, never asked again, and what it cost. */
    private fun choice(model: QuickModel) {
        val skills = QuickChoice.open(Skills.now(), dark = false)
        val word = model.name.lowercase()
        fun ask(name: String, reply: FarEnd.Reply, right: (Map<String, Any?>?, Long) -> Boolean) {
            asked.clear()
            replies = ArrayDeque(listOf(reply))
            val before = meter.calls().size
            val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }.child()
            val got = runCatching { phone.model.choose(QuickChoice.body(QuickChoice.facts("Find a lamp", "Home", null), skills, emptyList(), true, model = model), permit) }
            val spent = meter.calls().drop(before)
            val cost = spent.sumOf { it.cost }
            val sent = asked.singleOrNull()
            val google = model == QuickModel.GEMINI
            val address = sent?.url == if (google) "https://generativelanguage.googleapis.com/v1beta/decisions" else "https://api.openai.com/v1/decisions"
            val key = (sent?.headers?.get("x-goog-api-key")?.startsWith("AQ.lab") == true) == google && (sent?.headers?.get("Authorization")?.startsWith("Bearer sk-lab-") == true) == !google
            note(name, address && key && spent.size == 1 && right(got.getOrNull(), cost), "cost=$cost ${got.exceptionOrNull()?.javaClass?.simpleName}")
        }
        val choice = mapOf("type" to "choice", "choice" to "scroll_down", "confidence" to 0.9)
        val good = if (model == QuickModel.LUNA) mapOf("answers" to listOf(choice + ("name" to "move")),
            "usage" to mapOf("input_tokens" to 2_000, "output_tokens" to 60, "input_tokens_details" to mapOf("cached_tokens" to 0, "cache_write_tokens" to 0)))
        else mapOf("answers" to mapOf("move" to choice), "usage" to mapOf("total_input_tokens" to 2_000, "total_output_tokens" to 0))
        ask("choice_$word", FarEnd.Reply(200, EngineJson.write(good))) { answer, cost -> QuickChoice.read(checkNotNull(answer), skills, emptyList(), true, model = model).usable == "scroll_down" && cost == 200L }
        for (status in listOf(401, 429, 503)) ask("choice_${word}_$status", FarEnd.Reply(status, "{}")) { answer, cost -> answer == null && cost == 0L }
    }

    fun run() {
        val claude = DeviceKey(phone, KeySlot.ANTHROPIC)
        val google = DeviceKey(phone, KeySlot.GOOGLE)
        check(!claude.configured && !google.configured) { "A key is in place" }
        val before = ResearchSettings.researcher to ResearchSettings.helper
        meter.start(standIn = true)
        try {
            FarEnd.standIn(phone, { call ->
                asked += call
                replies.removeFirstOrNull() ?: FarEnd.Reply(500, "{}")
            }) {
                claude.save(("sk-ant-lab" + "0".repeat(40)).toByteArray())
                ResearchSettings.use(ModelChoice(SearchModel.OPUS, ServiceTier.DEFAULT), Job.HELPER.preselected)
                claude()
                ResearchSettings.use(Job.RESEARCHER.preselected, Job.HELPER.preselected)
                openAi()
                helper()
                google.save(("AQ.lab" + "0".repeat(40)).toByteArray())
                QuickModel.entries.forEach(::choice)
            }
        } finally {
            meter.stop()
            claude.eraseStoredKey()
            google.eraseStoredKey()
            ResearchSettings.use(before.first, before.second)
        }
        report.putString("scenes", "$scenes, failed: ${failed.joinToString().ifEmpty { "none" }}")
        check(failed.isEmpty()) { failed.joinToString() }
    }
}
