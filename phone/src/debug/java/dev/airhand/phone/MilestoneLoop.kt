package dev.airhand.phone

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Read-only source discovery in the synthetic speech and directory trials. */
internal class MilestoneLoop(
    private val sources: Sources,
    private val model: Model,
    private val permit: AccessWindow,
    private val progress: (String) -> Unit = {},
    val conversation: ResearchConversation? = null
) {
    interface Sources {
        fun index(): Map<String, String>
        fun read(key: String): String
    }

    /** Results are references, never evidence. Resolve only a key this request discovered. */
    interface Directory : Sources {
        override fun index(): Map<String, String> = emptyMap()
        fun search(query: String): Map<String, String>
    }

    fun interface Model {
        fun respond(input: String): String
    }

    enum class State { COMPLETE, STOPPED, UNVERIFIED }
    data class Result(val state: State, val text: String, val calls: Int, val reads: Int, val revisions: Int)
    private data class Finding(val purpose: String, val text: String)
    private data class Choice(val action: String, val steps: List<Pair<String, String>>, val answer: String, val summary: String)

    private var calls = 0
    private var reads = 0
    private var revisions = 0
    private var started = false
    private val findings = linkedMapOf<String, Finding>()
    private val edits = mutableListOf<String>()
    private var accepting = false
    private var speech: CountDownLatch? = null
    private var applied = 0
    private val callLimit get() = MAX_CALLS + applied * EXTRA_CALLS

    /** Trusted user input only. Never wait for a running model call to finish.
     * A correction we cannot represent must not leave the old plan publishable. */
    fun correct(text: String): Boolean = synchronized(edits) {
        if (!accepting || !permit.active()) return false
        if (edits.size >= MAX_EDITS || text.isBlank() || text.length > 600 || text.any(Char::isISOControl)) {
            accepting = false
            speech?.countDown()
            permit.close()
            return false
        }
        edits.add(text)
        speech?.countDown()
        speech = null
        true
    }

    /** Freeze publication on the first user words, before delegation settles. */
    fun hearing(): Boolean = synchronized(edits) {
        if (!accepting || !permit.active()) return false
        if (speech == null) speech = CountDownLatch(1)
        true
    }

    fun stop() {
        permit.close()
        synchronized(edits) { speech?.countDown() }
    }

    private fun stale() = synchronized(edits) { edits.size != applied || speech != null }

    private fun currentUpdates(): List<String> {
        while (true) {
            val waiting = synchronized(edits) { speech ?: return edits.toList() }
            // No network or main-thread wait holds the correction lock. A lost
            // caption must never let an obsolete answer through on timeout.
            if (!waiting.await(20, TimeUnit.SECONDS)) stop()
            active()
        }
    }

    private fun active() = check(permit.agent && permit.active())
    private fun bounded(text: String, max: Int) = text.also {
        require(it.isNotBlank() && it.length <= max && it.none(Char::isISOControl))
    }

    private fun read(key: String): String {
        active()
        check(reads < MAX_READS)
        reads++
        val value = bounded(sources.read(key), 1600)
        active()
        return value
    }

    private fun refresh(): List<String> {
        val changed = mutableListOf<String>()
        for ((key, old) in findings.toMap()) {
            val value = read(key)
            if (value != old.text) {
                findings[key] = old.copy(text = value)
                changed += key
            }
        }
        return changed
    }

    private fun request(data: Map<String, Any?>): Map<String, Any?>? {
        active()
        if (stale()) return null
        check(calls < callLimit)
        val input = EngineJson.write(data)
        require(input.toByteArray().size <= 16_384)
        calls++
        val raw = model.respond(input)
        active()
        if (stale()) return null
        require(raw.length <= 8192)
        return checkNotNull(EngineJson.read(raw))
    }

    private val searches = linkedMapOf<String, List<String>>()

    private fun validateIndex(index: Map<String, String>) {
        require(index.size <= 12 && index.keys.all { it.matches(Regex("[A-Za-z0-9_-]{1,32}")) })
        index.values.forEach { bounded(it, 100) }
    }

    private fun discover(index: MutableMap<String, String>, steps: List<Pair<String, String>>) {
        val directory = sources as Directory
        val queries = steps.map { (text, _) -> bounded(text, 160).trim().replace(Regex("""\s+"""), " ") }
        val normalized = (searches.keys + queries.toList()).map { it.lowercase() }
        require(searches.size + queries.size <= MAX_SEARCHES &&
            normalized.distinct().size == searches.size + queries.size)
        for (query in queries) {
            active()
            progress("Searching for sources")
            active()
            if (stale()) return
            val hits = directory.search(query).toMap()
            active()
            validateIndex(hits)
            val added = hits.keys.any { it !in index }
            for ((key, label) in hits) {
                val old = index.putIfAbsent(key, label)
                require(old == null || old == label)
            }
            validateIndex(index)
            searches[query] = hits.keys.toList()
            if (added) check(permit.renewAgent())
        }
    }

    private fun decode(reply: Map<String, Any?>): Choice {
        val fields = setOf("action", "milestones", "answer")
        require(reply.keys == if (conversation == null) fields else fields + "summary")
        val action = reply["action"] as String
        val steps = (reply["milestones"] as List<*>).map {
            val row = it as Map<*, *>
            require(row.keys == setOf("source", "purpose"))
            (row["source"] as String) to bounded(row["purpose"] as String, 360)
        }
        val answer = reply["answer"] as String
        val summary = if (conversation != null) reply["summary"] as String else ""
        if (action != "draft") require(summary.isEmpty())
        else if (conversation != null) bounded(summary, 1200)
        when (action) {
            "search" -> require(sources is Directory && steps.size in 1..3 && answer.isEmpty())
            "read" -> require(steps.size in 1..2 && answer.isEmpty())
            "draft" -> {
                require(steps.isEmpty() && (findings.isNotEmpty() || searches.isNotEmpty() && searches.values.all { it.isEmpty() }))
                bounded(answer.replace('\n', ' '), 2400)
            }
            else -> error("Unknown planner action")
        }
        return Choice(action, steps, answer, summary)
    }

    fun run(goal: String): Result {
        synchronized(edits) {
            check(!started)
            started = true
            accepting = permit.agent
        }
        fun result(state: State, text: String) = Result(state, text, calls, reads, revisions)
        try {
            val outcome = try {
                execute(goal)
            } catch (_: RuntimeException) {
                // Invalid model data, lost screen or a refused read all fail closed.
                null
            }
            return when {
                !permit.agent || !permit.active() -> result(State.STOPPED, "Stopped.")
                outcome == null -> result(State.UNVERIFIED, "I couldn’t verify a complete plan.")
                else -> result(State.COMPLETE, outcome)
            }
        } finally {
            synchronized(edits) {
                accepting = false
                edits.clear()
                speech = null
            }
            // The conversation owns a snapshot. Do not also retain
            // working copies of sources and search terms for the voice session.
            findings.clear()
            searches.clear()
            permit.close()
        }
    }

    private fun execute(goal: String): String? {
        active()
        bounded(goal, 1200)
        val index = sources.index().toMutableMap()
        validateIndex(index)
        require(if (sources is Directory) index.isEmpty() else index.isNotEmpty())
        var changed = emptyList<String>()
        while (true) {
            active()
            val updates = currentUpdates()
            if (applied != updates.size) {
                applied = updates.size
                progress("Updating the request")
            }
            if (calls >= callLimit) break
            val common = mapOf("goal" to goal, "available" to index,
                "untrusted_evidence" to findings.mapValues { it.value.text }) +
                (if (conversation == null) emptyMap() else mapOf("voice" to true)) +
                (if (updates.isEmpty()) emptyMap() else mapOf("user_updates" to updates)) +
                if (sources is Directory) mapOf("search_results" to searches) else emptyMap()
            val proposal = decode(request(common + mapOf(
                "completed" to findings.mapValues { it.value.purpose }, "changed" to changed,
                "calls_left" to callLimit - calls))
                ?: continue)
            if (stale()) continue
            if (proposal.action == "search") {
                discover(index, proposal.steps)
                continue
            }
            if (proposal.action == "read") {
                val keys = proposal.steps.map { it.first }
                require(keys.distinct() == keys && keys.all { it in index && it !in findings })
                for ((key, purpose) in proposal.steps) {
                    progress("Checking ${index.getValue(key)}")
                    if (stale()) break
                    findings[key] = Finding(purpose, read(key))
                    check(permit.renewAgent())
                }
                continue
            }

            progress("Rechecking the sources")
            if (stale()) continue
            changed = refresh()
            if (stale()) continue
            if (changed.isEmpty()) {
                active()
                synchronized(edits) {
                    if (applied == edits.size && speech == null) {
                        accepting = false
                        conversation?.retain(goal, updates, findings.mapValues { it.value.text },
                            State.COMPLETE, proposal.answer, proposal.summary)
                        return proposal.answer
                    }
                }
                continue
            }
            if (revisions >= MAX_REVISIONS) break
            revisions++
            progress("The details changed. Replanning.")
        }
        return null
    }

    companion object {
        const val MAX_CALLS = 10
        const val MAX_EDITS = 2
        const val EXTRA_CALLS = 4
        const val MAX_SEARCHES = 8
        const val MAX_READS = 45
        const val MAX_REVISIONS = 2
    }
}
