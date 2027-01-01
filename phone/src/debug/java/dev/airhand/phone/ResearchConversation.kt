package dev.airhand.phone

/** Session-only, read-only Q&A. There is no source adapter or action interface here. */
internal class ResearchConversation(private val window: AccessWindow, private val model: MilestoneLoop.Model) {
    private val lock = Any()
    private var report: Map<String, Any?>? = null
    private val history = mutableListOf<Map<String, Any>>()
    // Keep user speech apart from released question/reply pairs. Never retain a draft.
    private val interrupted = mutableListOf<String>()

    fun interrupted(question: String) = synchronized(lock) {
        if (report == null || !active() || !valid(question, 600) || interrupted.size >= 6) return false
        interrupted.add(question)
    }

    fun clearInterrupted() = synchronized(lock) { interrupted.clear() }

    private fun fragments(): Map<String, Any> = if (interrupted.isEmpty()) emptyMap()
        else mapOf("interrupted_questions" to interrupted.toList())

    fun active(): Boolean = window.agent && window.active()

    fun retain(goal: String, updates: List<String>, evidence: Map<String, String>,
               state: MilestoneLoop.State, plan: String, summary: String) = synchronized(lock) {
        check(active() && report == null)
        report = mapOf("goal" to goal, "user_updates" to updates, "untrusted_evidence" to evidence,
            "result" to state.name.lowercase(), "plan" to plan, "summary" to summary)
    }

    fun summary(): String? = synchronized(lock) {
        if (active()) report?.get("summary") as? String else null
    }

    class Draft(val input: Map<String, Any?>, val text: String)

    private fun snapshot(question: String): Map<String, Any?>? = synchronized(lock) {
        val record = report ?: return null
        if (!valid(question, 600)) return null
        record + fragments() + mapOf("question" to question, "dialogue" to history.toList())
    }

    private fun ask(input: Map<String, Any?>, current: () -> Boolean): Map<String, Any?>? {
        return try {
            val body = EngineJson.write(input)
            if (body.toByteArray().size > 16384 || !active() || !current()) return null
            val raw = model.respond(body)
            if (!active() || !current() || raw.length > 8192) return null
            EngineJson.read(raw)
        } catch (_: RuntimeException) { null }
    }

    fun draft(question: String, current: () -> Boolean): Draft? {
        val data = snapshot(question) ?: return null
        val reply = ask(data, current) ?: return null
        if (reply.keys != setOf("spoken")) return null
        val text = reply["spoken"] as? String ?: return null
        return if (valid(text, 1200)) Draft(data, text) else null
    }

    /** Reuse early work only for the identical settled question and conversation. */
    fun answer(question: String, early: Draft? = null, current: () -> Boolean): String? {
        val candidate = early?.takeIf { it.input == snapshot(question) }
            ?: draft(question, current) ?: return null
        return candidate.text.takeIf { current() && active() && candidate.input == snapshot(question) }
    }

    /** Commit history on the voice queue only if we actually release this answer. */
    fun remember(question: String, reply: String) = synchronized(lock) {
        if (report != null && active()) {
            history.add(fragments() + mapOf("question" to question, "reply" to reply))
            interrupted.clear()
            if (history.size > 6) history.removeAt(0)
        }
    }

    fun close() {
        window.close()
        synchronized(lock) {
            report = null
            history.clear()
            interrupted.clear()
        }
    }

    private fun valid(value: String, max: Int) = value.isNotBlank() && value.length <= max &&
        value.none(Char::isISOControl)
}
