package dev.airhand.phone

import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue

/**
 * Lab only: stands at the far end of the faster planner's line with prepared answers, one [Line] for each connection. It
 * refuses what a real one would refuse, and can fail in the ways a real one fails. Everything sent is kept for the check.
 */
internal class PreparedLine(answers: List<String>, faults: Map<Int, Fault> = emptyMap(),
                            /** Milliseconds a question waits for its answer. */
                            private val thinking: Long = 0, private val pace: (opening: Boolean) -> Long = { thinking }) {
    enum class Fault { /** Closed before a word. */ DROP, /** Closed after the first whole step. */ DROP_LATE, SILENT, /** An error status. */ REFUSE,
        /** Not in the form that was asked for. */ GARBAGE }

    val answers = CopyOnWriteArrayList(answers)
    val faults = java.util.concurrent.ConcurrentHashMap(faults)
    val sent = CopyOnWriteArrayList<JSONObject>()
    /** The same as they left the phone, to put them to a real provider later. */
    val raw = CopyOnWriteArrayList<String>()
    private val all = CopyOnWriteArrayList<Line>()
    /** The connections the steps go over. OpenAI's planner has one more, for the web ([searching]). */
    val lines get() = all.filter { it.used && !it.web }
    val searching get() = all.filter { it.web }
    /** For each question, how long after the answer before it (or after the start) it came. */
    val gaps = CopyOnWriteArrayList<Long>()
    var tailDelay: Long? = null
    @Volatile var firstAt = 0L
    @Volatile var tailAt = 0L
    private var free = android.os.SystemClock.uptimeMillis()
    val open get() = all.count { !it.closed }
    val ahead get() = sent.count { it.has("generate") && !it.has("tools") }
    /** A question that only brings the rules of a skill belongs to the one before it. */
    val questions get() = sent.filter { !it.has("generate") && !lacked(it) }
    private fun lacked(packet: JSONObject) = LineWire.LACKED in words(packet)
    /** The skills whose rules came while a request was running, in that order. Those that stand behind the basics do not count. */
    val skills get() = questions(sent).flatMap { Regex("(?m)^Skill ([a-z]+)$").findAll(it).map { m -> m.groupValues[1] } }
    private fun questions(packets: List<JSONObject>) = packets.flatMap(::content).filter { it.startsWith("From the phone, open until") }
    private var screen: JSONObject? = null
    /** A connection that can search the web does so before it answers. */
    @Volatile var searches = false
    /** Whether a spot refused for want of a picture, or an enlarged area that could not be taken, is asked for again. */
    var again = true
    /** A newly opened shop can still be moving. Repeat only a refused edit, once, on the new screen. */
    var retryMovedType = false
    private var next = 0
    private var asked = 0
    private var ids = 0

    fun line() = Line().also { all += it }

    private fun content(packet: JSONObject): List<String> {
        val input = packet.getJSONArray("input")
        return (0 until input.length()).flatMap { i -> input.getJSONObject(i).getJSONArray("content").let { c -> List(c.length()) { c.getJSONObject(it).optString("text") } } }
    }

    /** A Claude packet as the checks read it: the same parts under the names of OpenAI's. */
    private fun plain(claude: JSONObject): JSONObject {
        val ahead = claude.getInt("max_tokens") == 1
        val before = claude.optJSONObject("thread")?.optString("previous_message_id").orEmpty()
        check(ahead || claude.getJSONObject("thread").getString("type") == if (before.isEmpty()) "create" else "continue")
        check(claude.has("system") == before.isEmpty()) { "The rules go with a new thread only" }
        fun part(part: JSONObject) = if (part.getString("type") == "text") JSONObject().put("type", "input_text").put("text", part.getString("text"))
            else JSONObject().put("type", "input_image").put("image_url", "data:" + part.getJSONObject("source").let { it.getString("media_type") + ";base64," + it.getString("data") })
        fun parts(all: JSONArray) = JSONArray((0 until all.length()).map { part(all.getJSONObject(it)) })
        val input = JSONArray()
        claude.optJSONArray("system")?.let { input.put(JSONObject().put("role", "developer").put("content", parts(it))) }
        val messages = claude.getJSONArray("messages")
        for (i in 0 until messages.length()) messages.getJSONObject(i).let {
            input.put(JSONObject().put("role", if (it.getString("role") == "system") "developer" else "user").put("content", parts(it.getJSONArray("content"))))
        }
        return JSONObject().put("type", "response.create").put("store", false).put("model", claude.getString("model")).put("service_tier", "default")
            .put("reasoning", JSONObject().put("effort", claude.getJSONObject("output_config").getString("effort"))).put("input", input).apply {
                if (ahead) put("generate", false)
                if (before.isNotEmpty()) put("previous_response_id", before)
            }
    }
    fun words(packet: JSONObject) = content(packet).joinToString("\n")

    /** The newest screen data of a question. */
    private fun screen(packet: JSONObject) = content(packet).filter { it.startsWith("{") }.firstNotNullOfOrNull { JSONObject(it).optJSONObject("screen") }

    /** Names a control on the screen the question came with by its number, as a planner does. */
    private fun numbered(answer: JSONObject, screen: JSONObject?): JSONObject {
        val items = screen?.optJSONArray("items") ?: return answer
        val all = List(items.length()) { items.getJSONObject(it) }
        val steps = answer.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val act = steps.getJSONObject(i).getJSONObject("act")
            act.optJSONObject("target")?.takeIf { it.has("label") }?.let { target ->
                // The largest list that moves sideways.
                if (target.getString("label") == "LIST") all.filter { it.optString("axis") == "horizontal" }
                    .maxByOrNull { it.getJSONArray("area").let { a -> (a.getInt(2) - a.getInt(0)) * (a.getInt(3) - a.getInt(1)) } }
                    ?.let { act.put("target", JSONObject().put("ref", it.getInt("ref"))) }
                val typing = act.getString("op") == "Type"
                val label = target.getString("label")
                all.filter { it.optBoolean("edit") == typing && (label == it.optString("text") || label == it.optString("hint")) &&
                    (typing || it.optBoolean("tap")) }.singleOrNull()?.let { act.put("target", JSONObject().put("ref", it.getInt("ref"))) }
            }
            if (act.getString("op") != "Type") break
        }
        return answer
    }

    inner class Line : ModelLink {
        override val lastReceived = 0L
        private val waiting = LinkedBlockingQueue<String>()
        private var last: String? = null
        @Volatile var closed = false
            private set
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() { closed = true; waiting.put("") }
        /** The provider ends a line at rest: this shows only when it is used. */
        fun drop() { gone = true; waiting.put("") }
        @Volatile private var gone = false
        /** Something was sent on it. The one for the web is opened ahead and says nothing until it is asked. */
        @Volatile var used = false
            private set
        /** Its packets offer a web search. */
        @Volatile var web = false
            private set
        /** The packets on this line are Claude's, so the answers are too. */
        private var claude = false
        override fun receive(): String = waiting.take().ifEmpty { throw EOFException() }
        override fun send(text: String) {
            if (closed) throw EOFException()
            if (gone) return
            raw += text
            val packet = JSONObject(text).let { if (it.has("messages")) { claude = true; plain(it) } else it }
            used = true
            web = packet.has("tools")
            check(packet.getString("type") == "response.create" && !packet.getBoolean("store")) { "Not to be kept" }
            val before = packet.optString("previous_response_id").ifEmpty { null }
            check(before == null || before == last) { "Not the last answer" }
            sent += packet
            val id = "resp_${++ids}"
            if (packet.has("generate")) return done(packet, id, null)
            // A planner that gave a step without its skill has the rules now and gives the step again.
            val lacked = lacked(packet)
            if (lacked) next--
            val fault = if (lacked) null else faults[asked++]
            if (!lacked) gaps += android.os.SystemClock.uptimeMillis() - free
            screen(packet)?.let { screen = it }
            // A closed line ends the wait, as on a real connection.
            val until = android.os.SystemClock.uptimeMillis() + pace(before == null)
            while (!closed && android.os.SystemClock.uptimeMillis() < until) Thread.sleep(10)
            if (closed) throw EOFException()
            when (fault) {
                Fault.DROP -> return drop()
                Fault.SILENT -> return
                Fault.REFUSE -> { waiting.put(if (claude) """{"type":"error","status":529,"error":{"type":"overloaded_error"}}""" else """{"type":"error","status":503,"error":{"code":"server_is_overloaded"}}"""); return }
                Fault.GARBAGE -> return done(packet, id, """{"steps":[],"notes":""}""")
                else -> Unit
            }
            // Told that the enlarged area could not be taken, a planner asks for it again.
            if (again && next > 0 && "LookCloser" in answers.getOrNull(next - 1).orEmpty() && CloserLook.UNAVAILABLE in words(packet)) next--
            // Told that a spot was held because its picture changed or was missing, a planner that still sees it chooses it again.
            if (again && next > 0 && "\"TapAt\"" in answers.getOrNull(next - 1).orEmpty() && SpotCheck.REASON in words(packet)) next--
            if (retryMovedType && "\"Type\"" in answers.getOrNull(next - 1).orEmpty() && "Refused. That control moved or changed." in words(packet)) {
                retryMovedType = false
                next--
            }
            val said = answers.getOrNull(next++) ?: LineAnswers.answer(LineAnswers.giveUp())
            // A spot sent without a picture is refused with that reason. As a real planner would, it is given again to the next question.
            if (again && "\"TapAt\"" in said && "\"input_image\"" !in packet.toString()) next--
            val answer = numbered(JSONObject(said), screen).toString()
            if (searches && packet.has("tools")) waiting.put("""{"type":"response.web_search_call.searching"}""")
            if (fault == Fault.DROP_LATE) {
                val first = JSONObject(answer).getJSONArray("steps").getJSONObject(0).toString()
                delta("""{"steps":[$first,""")
                Thread.sleep(1_500)
                return drop()
            }
            done(packet, id, answer)
        }
        private fun delta(text: String) = text.chunked(40).forEach {
            if (claude) waiting.put(JSONObject().put("type", "content_block_delta").put("delta", JSONObject().put("type", "text_delta").put("text", it)).toString()) else
            waiting.put(JSONObject().put("type", "response.output_text.delta").put("delta", it).toString()) }
        private fun done(packet: JSONObject, id: String, said: String?) {
            if (claude) waiting.put("""{"type":"message_start","message":{"id":"$id","usage":{"input_tokens":1,"output_tokens":0}}}""")
            // Keep writing while the phone acts on the first step.
            val delay = tailDelay
            if (delay != null && said != null && firstAt == 0L) {
                val first = JSONObject(said).getJSONArray("steps").getJSONObject(0).toString()
                val prefix = said.substringBefore(first) + first
                firstAt = android.os.SystemClock.uptimeMillis()
                delta(prefix)
                kotlin.concurrent.thread {
                    Thread.sleep(delay)
                    tailAt = android.os.SystemClock.uptimeMillis()
                    complete(packet, id, said, prefix.length)
                }
            } else complete(packet, id, said, 0)
        }
        private fun complete(packet: JSONObject, id: String, said: String?, skip: Int) {
            last = id
            free = android.os.SystemClock.uptimeMillis()
            said?.drop(skip)?.let(::delta)
            if (claude) {
                waiting.put("""{"type":"message_delta","delta":{"stop_reason":"${if (said == null) "max_tokens" else "end_turn"}"},"usage":{"output_tokens":${if (said == null) 0 else 1}}}""")
                waiting.put("""{"type":"message_stop"}""")
                return
            }
            val output = JSONArray()
            if (said != null) output.put(JSONObject().put("type", "message").put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", said))))
            waiting.put(JSONObject().put("type", "response.completed").put("response", JSONObject().put("id", id).put("status", "completed")
                .put("model", packet.getString("model")).put("service_tier", packet.optString("service_tier", "default")).put("reasoning", packet.optJSONObject("reasoning"))
                .put("usage", JSONObject().put("input_tokens", 1).put("output_tokens", if (said == null) 0 else 1)
                    .put("input_tokens_details", JSONObject().put("cached_tokens", 0).put("cache_write_tokens", 0)))
                .put("output", output)).toString())
        }
    }
}

/** Answers in the form of the faster planner. */
internal object LineAnswers {
    fun answer(vararg steps: JSONObject) = JSONObject().put("steps", JSONArray(steps.toList())).put("notes", "").toString()
    /** An answer that names skills, with its first steps or none. */
    fun opens(vararg skills: String, steps: List<JSONObject> = emptyList()) = JSONObject().put("skills", JSONArray(skills.toList())).put("steps", JSONArray(steps)).put("notes", "").toString()
    fun step(act: JSONObject, effect: String = "NONE", note: String = "Working"): JSONObject = JSONObject().put("note", note).put("effect", effect).put("act", act)
    fun op(op: String, vararg fields: Pair<String, Any?>) = JSONObject().put("op", op).apply { for ((k, v) in fields) put(k, v ?: JSONObject.NULL) }
    fun target(label: String, role: String = "button"): JSONObject = JSONObject().put("label", label).put("role", role).put("x", -1).put("y", -1)
    fun app(name: String) = step(op("OpenApp", "text" to name))
    fun tap(label: String, effect: String = "NONE", note: String = "Working") = step(op("Tap", "target" to target(label)), effect, note)
    fun type(field: String, text: String) = step(op("Type", "target" to target(field, "field"), "text" to text, "submit" to false))
    fun back() = step(op("Back"))
    fun finish(evidence: String) = step(op("Finish", "text" to "Done", "evidence" to evidence, "announce" to true))
    fun giveUp() = step(op("GiveUp", "text" to "No more"))
    fun request(action: String, uri: String, effect: String, note: String) =
        step(op("Request", "action" to action, "uri" to uri, "app" to "", "mime" to "", "extras" to JSONArray(), "screen" to true), effect, note)
}
