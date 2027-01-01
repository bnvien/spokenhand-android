package dev.airhand.phone

/**
 * Where a Type goes once its field has been focused. Many apps show a stand-in box that hands the input to another field
 * the moment it is focused: a browser's new-tab box gives it to the address bar, a search box opens its own search page.
 * Follow the focus only if the action clearly opened a single field. Otherwise leave the text untouched and let the planner look again.
 */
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

    sealed interface Target {
        /** Type into the field the planner chose, as before. */
        data object Chosen : Target
        /** The focus action handed the input to this one other field of the same app. */
        data class Moved(val field: Field) : Target
        /** The input went to a password, code or card field. */
        data object Secret : Target
        /** The chosen field is gone or unusable and the input focus does not name one field: do not guess. */
        data object Unclear : Target
    }

    /** [before] had the input focus before the focus action, [now] has it now. */
    fun choose(chosen: Field, before: Field?, now: Field?): Target {
        val present = chosen.refresh()
        if (present && chosen.focused) return Target.Chosen
        val usable = present && chosen.editable && chosen.visible && chosen.enabled
        // The focus did not move, or moved to something that takes no text: the chosen field is still the one, if usable.
        if (now == null || now.same(chosen) || before != null && now.same(before) || !now.editable)
            return if (usable) Target.Chosen else Target.Unclear
        if (now.app != chosen.app) return Target.Unclear
        if (now.secret) return Target.Secret
        if (!now.visible || !now.enabled) return Target.Unclear
        return Target.Moved(now)
    }

    /** Polls [input] for up to [limit] ms after the focus action, until the chosen field has the focus or the focus moved. */
    fun await(chosen: Field, before: Field?, input: () -> Field?, clock: () -> Long, sleep: (Long) -> Unit,
              limit: Long = FOCUS_WAIT): Target {
        val until = clock() + limit
        while (true) {
            val target = choose(chosen, before, input())
            val settled = target is Target.Moved || target is Target.Secret || target is Target.Chosen && chosen.focused
            val left = until - clock()
            if (settled || left <= 0) return target
            sleep(minOf(STEP, left))
        }
    }

    /** The moved field found on a fresh read of the screen, or why it may not be typed into. */
    sealed interface Found<out P> {
        data class At<P>(val place: P) : Found<P>
        data class No(val reason: String) : Found<Nothing>
    }

    sealed interface Outcome {
        /** Nothing was submitted. [untouched]: nothing was typed either. */
        data class Refused(val reason: String, val untouched: Boolean) : Outcome
        /** Android's answer to the edit, after Enter when asked. */
        data class Acted(val accepted: Boolean) : Outcome
    }

    /**
     * One Type once its field was focused: into the chosen [place] or the field the focus moved to ([resolve] finds it on
     * the screen), then read back, then Enter once when [submit] and only after the text was seen in that same field.
     * [turned]: why the field, as it is now, may not take the text or Enter: the same one can have become another, such as a search box that
     * is a message box once it has the focus. Asked before each of the two, for a step nobody announced.
     */
    fun <P> type(place: P, landed: Target, resolve: (Field) -> Found<P>, submit: Boolean, final: Boolean,
                 turned: (P) -> String?, write: (P) -> Boolean, seen: (P) -> Boolean, enter: (P) -> Unit): Outcome {
        val field = when (landed) {
            Target.Chosen -> place
            Target.Secret -> return Outcome.Refused(SECRET, untouched = true)
            Target.Unclear -> return Outcome.Refused(CHANGED, untouched = true)
            is Target.Moved -> when (val found = resolve(landed.field)) {
                is Found.At -> found.place
                is Found.No -> return Outcome.Refused(found.reason, untouched = true)
            }
        }
        if (!final) turned(field)?.let { return Outcome.Refused(it, untouched = true) }
        val typed = write(field)
        val observed = typed && seen(field)
        // A final step (a message) keeps its own words. Any other Type tells the planner plainly and lets it decide: the
        // text may be in a field, so it is not an untouched refusal, and nothing is asked of the owner.
        if (typed && submit && !observed) return if (final) Outcome.Refused(Hands.TYPED, untouched = true)
            else Outcome.Refused(UNCONFIRMED, untouched = false)
        // If Enter is unavailable, the edit stays for the planner to inspect.
        if (typed && submit) {
            if (!final && turned(field) != null) return Outcome.Refused(UNCONFIRMED, untouched = false)
            enter(field)
        }
        return Outcome.Acted(typed)
    }

    /**
     * The moved field on the fresh screen read after the focus action, or why it may not be typed into: the same app,
     * one editable item for the focused node, and the screen's own secret rules for it, exactly as for the chosen field. The planner has
     * not seen it, so Enter may not look final there: a search must not become a message. [typing] is null for a paste, which has no Enter.
     */
    fun check(before: ScreenView, after: ScreenView, item: ScreenItem?, typing: Act.Type?): String? = when {
        after.app != before.app || item == null || !item.editable || item.overlay -> CHANGED
        item.secret || after.secret -> SECRET
        typing != null && AgentGate.finalInPlan(after, typing.copy(ref = item.ref)) -> CHANGED
        else -> null
    }
}
