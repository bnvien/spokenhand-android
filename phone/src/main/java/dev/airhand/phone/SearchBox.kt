package dev.airhand.phone

/**
 * Many apps show their search box as a bar that only becomes a field once it is tapped, such as Maps' "Search here".
 * A Type planned on that bar becomes a tap on the bar, then the same Type into the one search field the tap opened, so
 * no Retry round trip to the planner is needed. Only when all of these hold:
 * - the bar is tappable, enabled, not a field, not secret, in the app's own window, and named for search by its label,
 *   hint or resource name, never for voice, image or another action;
 * - neither the tap nor Enter in the field looks final: the planner chose neither, so nobody has weighed or announced them;
 * - the screen after the tap is the same app and shows exactly one search field.
 */
internal object SearchBox {
    private val search = Regex("""\bsearch\b""")
    private val other = Regex("""\b(?:voice|image|camera|lens|photo|mic|microphone|clear|cancel|close|back|up|filters?|settings|history|delete|remove)\b""")

    fun bar(view: ScreenView, act: Act): Act.Tap? {
        if (act !is Act.Type || view.dialog || view.otherInFront) return null
        val item = view.items.singleOrNull { it.ref == act.ref } ?: return null
        if (item.editable || !item.tappable || !item.enabled || item.secret || item.overlay || item.ref in view.cut) return null
        val names = listOf(Route.words(item.fullLabel), Route.words(item.fullHint), Route.words(item.id.replace('_', ' ')))
        if (names.none(search::containsMatchIn) || names.any(other::containsMatchIn)) return null
        return Act.Tap(item.ref).takeUnless { AgentGate.finalInPlan(view, it) }
    }

    /** [act] in the search field the tap opened, or null when it is not plain where the words belong. */
    fun typing(before: ScreenView, after: ScreenView, act: Act.Type): Act.Type? =
        field(before, after)?.let { act.copy(ref = it.ref) }?.takeUnless { AgentGate.finalInPlan(after, it) }

    fun field(before: ScreenView, after: ScreenView): ScreenItem? {
        if (after.app != before.app || after.dialog || after.otherInFront || after.secret) return null
        return after.items.filter { it.editable && !it.secret && !it.overlay && AgentGate.searchField(it) }.singleOrNull()
    }
}
