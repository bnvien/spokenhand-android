package dev.airhand.phone

/** Optional preview only. The provider must still validate and return the whole answer.
 * The answer follows [LineWire]: controls are named, and found on the view by the phone.
 * Accept the schema's exact key order. Any unfamiliar representation waits for full decoding.
 * Call feed serially, on the thread running Brain.next, with assistant text deltas only.
 */
internal class StepStream(
    private val progress: BrainProgress, private val view: ScreenView, private val apps: List<String>,
    /** The skills this request has open, and how many more it may open. */
    private val open: Set<Skill> = Skills.all.toSet(), private val left: Int = 0,
    /** Those whose rules this conversation has from its start. */
    private val set: SkillSet = SkillSet.NONE,
    private val clock: (() -> Long)? = null
) {
    var completedAt: Long? = null
        private set

    /** The skills this answer names, once its first part is there. */
    private var names: List<*> = emptyList<Any>()
    private var headed = false
    private val prefix = StringBuilder()
    private var quoted = false
    private var escaped = false
    private var depth = 0
    private var done = false
    private var comma = false
    private var announced = false
    /** The first step's note, held until its operation is known. */
    private var held: String? = null
    private var noteEnd = 0

    fun feed(delta: String) {
        for (c in delta) {
            if (done || prefix.length >= 2048) return
            if (!quoted && c.isWhitespace()) continue
            prefix.append(c)
            // The names of skills come first. What follows reads as an answer without them.
            if (!headed && prefix.length >= HEAD.length) {
                if (!prefix.startsWith(HEAD)) headed = true
                else if (c == ']' && !quoted) {
                    headed = true
                    names = runCatching { ScreenJson.parse(prefix.substring(HEAD.length - 1)) as List<*> }.getOrElse { done = true; return }
                    prefix.setLength(0)
                    prefix.append('{')
                    depth = 1
                    comma = true
                    continue
                }
            }
            if (comma) { comma = false; if (c == ',') { prefix.setLength(1); continue } }
            if (quoted) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> {
                        quoted = false
                        if (!announced) announce()
                    }
                }
            } else when (c) {
                '"' -> quoted = true
                '{', '[' -> if (++depth > 6) done = true
                '}', ']' -> {
                    if (--depth == 2 && c == '}') {
                        done = true
                        if (prefix.startsWith(STEPS)) completedAt = clock?.invoke()
                        first()?.let(progress::first)
                    }
                }
            }
        }
    }

    /** Nothing the model wrote is shown before its operation is known. A mark gets a fixed status, and an answer,
     * a question or a final step shows nothing here: each is checked or shown in its own way. */
    private fun announce() {
        val note = held
        if (note == null) {
            if (!prefix.startsWith(NOTE) || prefix.length <= NOTE.length) return
            held = runCatching { ScreenJson.parse(prefix.substring(NOTE.length - 1)) as String }.getOrNull()
                ?.takeIf { it.isNotBlank() && it.length <= 120 && it.none(LocalDraft::unsafeCharacter) }.orEmpty()
            noteEnd = prefix.length
            return
        }
        val (effect, op) = OPERATION.matchEntire(prefix.substring(noteEnd))?.destructured ?: return
        announced = true
        when {
            op == "Point" -> progress.note(Pointing.STATUS)
            op in SHOWN && !effect.startsWith("COMMIT") && note.isNotEmpty() -> progress.note(note)
        }
    }

    private fun first(): Decision? = runCatching {
        if (!prefix.startsWith(NOTE) || depth != 2) return null
        LineWire.first(prefix.substring(STEPS.length), view, names, open, left, set)?.takeIf { AgentGate.preview(view, apps, it) }
    }.getOrNull()

    companion object {
        private const val HEAD = "{\"skills\":["
        private const val STEPS = "{\"steps\":["
        private const val NOTE = STEPS + "{\"note\":\""
        private val OPERATION = Regex(""",\"effect\":\"(NONE|CHANGE|COMMIT(?:_[A-Z]+)?)\",\"act\":\{\"op\":\"(\w+)\"""")
        private val SHOWN = setOf("OpenApp", "OpenSettings", "Tap", "DoubleTap", "TapAt", "Swipe", "LongPress", "Type", "Scroll", "ScrollBy", "Zoom", "DragDrop", "Place", "Copy", "Draw", "Back", "Home", "Lock", "Wait", "Request", "Control", "ReadNotifications")
    }
}
