package dev.airhand.phone

/** What a test brain reads: the app's own opening question. */
internal fun asked(goal: String, now: String, view: ScreenView, history: List<Turn>, apps: List<String>) =
    LineWire.opening(goal, now, view, history, apps)

/** A whole answer in the form the planner's steps are checked in. */
@Suppress("UNCHECKED_CAST")
internal fun decided(answer: String): Decision = checkNotNull(EngineJson.read(answer)).let {
    AgentWire.batch(it["steps"] as List<Map<String, Any?>>, it["notes"] as String)
}

/** The planner's rules and schema as the app sends them. */
internal fun liveTemplate(): String =
    EngineJson.write(mapOf("instructions" to LineWire.basics) + LineWire.spec)

/** Which evidence a scripted research step keeps, as the loop is given it. */
internal fun selected(notes: Map<*, *>) = PhoneResearch.Selection(notes["mode"] as String, notes["source"] as String,
    (notes["refs"] as List<*>).map { it as Int })
