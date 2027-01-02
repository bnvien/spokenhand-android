package dev.airhand.phone

/** Follow the field the planner chose. A replacement needs a new look, even in the same app. */
internal object FieldSwap {
    /** How long to wait after the focus action for the input focus to settle. Most fields take it at once. */
    const val FOCUS_WAIT = 500L
    private const val STEP = 40L

    /** For the planner: the field it chose was replaced when focused, and nothing was typed. Not a question for the owner. */
    const val CHANGED = "The field changed when it was focused, so nothing was typed. Look again and type into the field now shown."
    /** For the planner: an ordinary Type whose text could not be read back. Enter was not pressed. */
    const val UNCONFIRMED = "The typed text was not confirmed in the field; nothing was submitted. Look at the field before typing again."
    const val SECRET = "$APP_NAME never types into password, code or card fields."

    /** One text field as Android reports it. [refresh] reads it again and is false once it is gone. */
    interface Field {
        fun refresh(): Boolean
        val editable: Boolean
        val visible: Boolean
        val enabled: Boolean
        val focused: Boolean
        /** A password, code or card field, by the same rules as any other field. */
        val secret: Boolean
        val app: String
        fun same(other: Field): Boolean
    }

    enum class Target { Chosen, Moved, Secret, Unclear }

    /** [before] had the input focus before the focus action, [now] has it now. */
    fun choose(chosen: Field, before: Field?, now: Field?): Target {
        val present = chosen.refresh()
        val usable = present && chosen.editable && chosen.visible && chosen.enabled
        if (usable && chosen.focused) return if (chosen.secret) Target.Secret else Target.Chosen
        // The focus did not move, or moved to something that takes no text: the chosen field is still the one, if usable.
        if (now == null || now.same(chosen) || before != null && now.same(before) || !now.editable)
            return if (usable) Target.Chosen else Target.Unclear
        if (now.app != chosen.app) return Target.Unclear
        if (now.secret) return Target.Secret
        return Target.Moved
    }

    /** Polls [input] for up to [limit] ms after the focus action, until the chosen field has the focus or the focus moved. */
    fun await(chosen: Field, before: Field?, input: () -> Field?, clock: () -> Long, sleep: (Long) -> Unit,
              limit: Long = FOCUS_WAIT): Target {
        val until = clock() + limit
        while (true) {
            val target = choose(chosen, before, input())
            val settled = target == Target.Moved || target == Target.Secret || target == Target.Chosen && chosen.focused
            val left = until - clock()
            if (settled || left <= 0) return target
            sleep(minOf(STEP, left))
        }
    }

    sealed interface Outcome {
        /** Nothing was submitted. [untouched]: nothing was typed either. */
        data class Refused(val reason: String, val untouched: Boolean) : Outcome
        /** Android's answer to the edit, after Enter when asked. */
        data class Acted(val accepted: Boolean) : Outcome
    }

    /** A reused node can change identity both on focus and after the edit, before Enter. */
    fun type(landed: Target, submit: Boolean, final: Boolean, turned: () -> String?,
             write: () -> Boolean, seen: () -> Boolean, enter: () -> Unit): Outcome {
        when (landed) {
            Target.Chosen -> Unit
            Target.Secret -> return Outcome.Refused(SECRET, untouched = true)
            Target.Unclear, Target.Moved -> return Outcome.Refused(CHANGED, untouched = true)
        }
        if (!final) turned()?.let { return Outcome.Refused(it, untouched = true) }
        val typed = write()
        val observed = typed && seen()
        // A final step (a message) keeps its own words. Any other Type tells the planner plainly and lets it decide: the
        // text may be in a field, so it is not an untouched refusal, and nothing is asked of the owner.
        if (typed && submit && !observed) return if (final) Outcome.Refused(Hands.TYPED, untouched = true)
            else Outcome.Refused(UNCONFIRMED, untouched = false)
        // If Enter is unavailable, the edit stays for the planner to inspect.
        if (typed && submit) {
            if (!final && turned() != null) return Outcome.Refused(UNCONFIRMED, untouched = false)
            enter()
        }
        return Outcome.Acted(typed)
    }

    /** Compare the field itself, ignoring its value and its position above the keyboard. */
    fun check(was: RawNode, viewId: String, role: String, hint: String, desc: String, web: String = ""): String? = when {
        was.secret -> SECRET
        was.viewId != viewId || was.role != role || was.web != web -> CHANGED
        !was.silent && (was.hint.trim() != hint.trim() || was.desc.trim() != desc.trim()) -> CHANGED
        else -> null
    }
}
