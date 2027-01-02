package dev.airhand.phone

/** A control as the planner names it. [point] is null for one on a screen it has not seen; [others] are more names it may
 * have there. With [ref] it is named by its number in the screen data instead. */
internal data class DescribedTarget(val label: String, val role: String, val point: DropSpot?, val ref: Int? = null,
                                    val others: List<String> = emptyList()) {
    override fun toString() = "DescribedTarget($role)"
}

/**
 * Finds a described control among the controls the phone itself reads on the current screen. By its label; the point
 * only tells two controls with that label apart, or finds an icon or a field that has no label to match. A control the
 * planner has not seen may also carry one of the other names it gave ([other]). No match or several is a miss: the
 * planner gets a new picture. Never the nearest control and never a touch at a bare point.
 */
internal object DescribedTargets {
    enum class Way { LABEL, POINT, NUMBER, NONE, OTHER_NAME }
    enum class Why { NOT_FOUND, SEVERAL, OTHER_APP, PRIVATE, OLD_NUMBER, FINAL, FILLED }

    sealed interface Result {
        data class Found(val decision: Decision, val way: Way) : Result
        data class Miss(val why: Why, val note: String) : Result
    }

    private val ANYWHERE = setOf("OpenApp", "OpenSettings", "Home", "Request", "Control", "Wait")

    fun readable(view: ScreenView) = !view.secret && !view.unreadable

    private val space = Regex("[\\s\\p{Z}]+")
    fun words(text: String) = text.trim().replace(space, " ").lowercase()

    private fun names(item: ScreenItem) = listOf(item.text, item.hint, item.fullLabel, item.fullHint).map(::words).filter { it.isNotEmpty() }
    private fun named(item: ScreenItem, want: String) = names(item).any { it == want || want in it.split(" · ") }
    private fun mentions(item: ScreenItem, want: String): Boolean {
        return names(item).any(whole(want)::containsMatchIn)
    }
    private fun whole(want: String) = Regex("(?:^|[^\\p{L}\\p{N}])" + Regex.escape(want) + "(?:$|[^\\p{L}\\p{N}])")

    /** Its whole name, or its title. Not a detail further on in the row, such as "Open" behind a shop's name. */
    private fun titled(item: ScreenItem, want: String) = names(item).any { it == want || it.substringBefore(" · ") == want }

    /** As [titled], for a field: by its own name, never by what is typed in it. */
    private fun entitled(field: ScreenItem, want: String) = listOf(field.hint, field.fullHint).map(::words).any { it == want || it.substringBefore(" · ") == want }

    /** A box known as a search that still holds the last one: the new words take its place. Never an address bar, by its name, its own
     * words or what it holds: that is another field, and typing there leaves the page. */
    private fun oldSearch(view: ScreenView, field: ScreenItem) = SearchBox.field(field) && !AgentGate.addressBar(view.app, field) &&
        listOf(field.hint, field.fullHint, field.id).none { address.containsMatchIn(words(it.replace('_', ' '))) } && !location.containsMatchIn(field.text.trim())
    private val address = Regex("\\b(?:url|web ?address|address|website|location)\\b")
    private val location = Regex("://|^\\S+\\.\\p{L}{2,}(?:[/:?#]\\S*)?$")

    private fun usable(item: ScreenItem, op: String) = !item.secret && item.enabled && when (op) {
        "Tap", "DoubleTap", "LongPress" -> item.tappable || item.editable
        "Type" -> item.editable || item.settable
        "Paste" -> item.editable
        "Scroll" -> item.scrollable
        else -> true
    }

    private fun suits(item: ScreenItem, role: String) = when (role) {
        "field" -> item.editable
        "switch" -> item.checked != null
        "list" -> item.scrollable
        "tab" -> item.role == "tab"
        "button" -> item.role == "button"
        else -> !item.editable
    }

    private fun ScreenItem.holds(p: DropSpot) = area.size == 4 && p.x in area[0]..area[2] && p.y in area[1]..area[3]
    private fun ScreenItem.size() = if (area.size == 4) (area[2] - area[0]).toLong() * (area[3] - area[1]) else Long.MAX_VALUE

    private fun find(view: ScreenView, target: DescribedTarget, op: String, nameOnly: Boolean): Pair<List<ScreenItem>, Way> {
        val want = words(target.label)
        val controls = view.items.filter { usable(it, op) }
        fun narrow(found: List<ScreenItem>): List<ScreenItem> {
            if (nameOnly || found.size <= 1) return found
            // The same label twice: the one the planner pointed at, then the kind it named.
            val pointed = target.point?.let { p -> found.filter { it.holds(p) }.minByOrNull { it.size() } }
            if (pointed != null) return listOf(pointed)
            return found.filter { suits(it, target.role) }.ifEmpty { found }
        }
        if (want.isNotEmpty()) {
            controls.filter { named(it, want) }.let { if (it.isNotEmpty()) return narrow(it) to Way.LABEL }
            // A Type may name a bar directly. A partial name or a nearby point still looks only for editors.
            if (op == "Type") view.items.filter { SearchBox.bar(it) && named(it, want) }
                .let { if (it.isNotEmpty()) return narrow(it) to Way.LABEL }
            controls.filter { mentions(it, want) }.let { if (it.isNotEmpty()) return narrow(it) to Way.LABEL }
            // A label that is its own text inside a row or card: the control that holds it.
            val texts = view.items.filter { !it.secret && named(it, want) }
            val holders = texts.mapNotNull { text ->
                controls.firstOrNull { it.ref == text.within } ?: text.area.takeIf { it.size == 4 }?.let { a ->
                    val middle = DropSpot((a[0] + a[2]) / 2, (a[1] + a[3]) / 2)
                    val rows = controls.filter { it.holds(middle) && it.size() >= text.size() }
                    if (nameOnly && rows.size > 1) return rows to Way.LABEL
                    rows.minByOrNull { it.size() }
                }
            }.distinctBy { it.ref }
            if (holders.isNotEmpty()) return narrow(holders) to Way.LABEL
        }
        // Without its label on the screen, only something that has none to compare: an icon, a field, a list, a switch.
        val p = target.point?.takeUnless { nameOnly } ?: return emptyList<ScreenItem>() to Way.NONE
        val here = controls.filter { it.holds(p) }.minByOrNull { it.size() } ?: return emptyList<ScreenItem>() to Way.NONE
        val nameless = names(here).isEmpty() || target.role == "icon" && here.role in setOf("button", "image", "icon")
        return if (nameless || target.role in setOf("field", "switch", "list") && suits(here, target.role)) listOf(here) to Way.POINT
            else emptyList<ScreenItem>() to Way.NONE
    }

    /** A list can settle between matching a planned tap and the click. Use its name once on the live page. */
    fun plannedTap(act: Act, view: ScreenView, fresh: ScreenView): ScreenItem? {
        val target = (act as? Act.Tap)?.plannedTarget ?: return null
        if (!readable(fresh) || view.app != fresh.app || view.window != fresh.window || view.dialog != fresh.dialog) return null
        val old = view.items.singleOrNull { it.ref == act.ref } ?: return null
        return ScreenReader.shifted(old, fresh) ?: find(fresh, target, "Tap", nameOnly = true).first
            .ifEmpty { other(fresh, target, "Tap", nameOnly = true).first }
            .singleOrNull()
            ?.takeIf { it.area != old.area && !it.passing && !old.passing }
    }

    /** The one control a step found here acts on. Null when it needs two or none. */
    fun used(view: ScreenView, found: Result.Found): ScreenItem? = when (val act = found.decision.act) {
        is Act.Tap -> act.ref
        is Act.Type -> act.ref
        is Act.Paste -> act.ref
        else -> null
    }?.let { ref -> view.items.singleOrNull { it.ref == ref } }

    /** The same control in two readings of a page, whose numbers and places may have changed. */
    fun same(a: ScreenItem, b: ScreenItem) = sign(a) == sign(b)

    /** What the phone can tell a control by when its place or its field's text may have changed. */
    private fun sign(item: ScreenItem) = listOf(item.role, item.id, item.hint, item.editable, if (item.editable) "" else item.text)

    /** The control a number stands for. The number is valid only on the screen it came with, [from]. Later in the same answer
     * that screen must still be there: the same window with nothing new on it, and the control the only one of its kind. */
    private fun numbered(view: ScreenView, from: ScreenView, ref: Int): ScreenItem? {
        val want = from.items.singleOrNull { it.ref == ref } ?: return null
        if (view === from) return want
        if (view.app != from.app || view.window != from.window || view.dialog != from.dialog) return null
        val known = from.items.map(::sign).toSet()
        if (view.items.any { !it.passing && sign(it) !in known }) return null
        val same = view.items.filter { sign(it) == sign(want) }
        return same.singleOrNull() ?: same.singleOrNull { it.area == want.area }
    }

    /** The controls that carry one of the planner's other names as their whole name or title. All names count alike, so two
     * controls are never told apart by the order the planner guessed in. */
    private fun other(view: ScreenView, target: DescribedTarget, op: String, nameOnly: Boolean): Pair<List<ScreenItem>, Way> {
        val wants = target.others.map(::words).filter { it.isNotEmpty() }
        val found = view.items.filter { item -> usable(item, op) && wants.any { titled(item, it) } }
        return (if (!nameOnly && found.size > 1) found.filter { suits(it, target.role) }.ifEmpty { found } else found) to Way.OTHER_NAME
    }

    /** For the planner's next answer: the controls that share most words with the names it gave. */
    private fun closest(view: ScreenView, target: DescribedTarget, op: String): String {
        fun split(text: String) = words(text).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
        // A field by its name, not by what is in it.
        fun shown(item: ScreenItem) = if (item.editable) item.hint else item.text.ifBlank { item.hint }
        val asked = split((target.others + target.label).joinToString(" "))
        val near = view.items.filter { usable(it, op) }.map { it to split(shown(it)).count(asked::contains) }
            .filter { it.second > 0 }.sortedByDescending { it.second }
            .map { (item, _) -> shown(item).take(60) }.distinct().take(3)
        return if (near.isEmpty()) "" else near.joinToString(prefix = " Closest there: ", postfix = ".") { "“$it”" }
    }

    /** [others]: whether the other names count too. A page may still be loading, so the caller waits until the match holds. */
    fun resolve(view: ScreenView, step: DescribedStep, others: Boolean = false): Result {
        val keys = listOf("target", "from", "to").filter { it in step.act && step.act[it] is Map<*, *> }
        // Opening something else works from anywhere. Everything else belongs to the app the answer opened before it.
        if (step.app.isNotEmpty() && step.op !in ANYWHERE && words(step.app) != words(view.appName) && words(step.app) != words(view.app))
            return Result.Miss(Why.OTHER_APP, "${step.app.take(60)} is not in front yet, so this step and the rest did not run.")
        if (keys.isEmpty()) return Result.Found(step.plainDecision(), Way.NONE)
        if (!readable(view)) return Result.Miss(Why.PRIVATE, "This page is private or cannot be read, so nothing on it was touched.")
        val refs = mutableMapOf<String, Int>()
        var way = Way.LABEL
        for (key in keys) {
            val target = checkNotNull(step.target(key))
            if (target.ref != null) {
                refs[key] = numbered(view, step.from, target.ref)?.ref ?: return Result.Miss(Why.OLD_NUMBER,
                    "Number ${target.ref} does not belong to the screen that is there now. This step and the rest did not run. Use the newest screen.")
                way = Way.NUMBER
                continue
            }
            // On a later page the planner could only guess where a button would be and what kind it would be.
            val nameOnly = step.op == "Tap" && view !== step.from
            val (found, how) = find(view, target, step.op, nameOnly).let {
                if (others && it.first.isEmpty()) other(view, target, step.op, nameOnly) else it
            }
            val what = "“${target.label.take(80)}” (${target.role})"
            if (found.isEmpty()) return Result.Miss(Why.NOT_FOUND, "$what is not on the screen that is there now. This step and the rest did not run." +
                closest(view, target, step.op))
            if (found.size > 1) return Result.Miss(Why.SEVERAL, "${found.size} controls match $what. This step and the rest did not run. Point at one in the new picture.")
            // On a page the planner has not seen, a field that holds text must carry one of the given names in full: an
            // address bar that only mentions "Search" and holds an address is another field than the one meant.
            if ((step.op == "Type" || step.op == "Paste") && target.point == null && view !== step.from && found.single().let { field ->
                    field.editable && field.text.isNotBlank() && (target.others + target.label).map(::words).none { it.isNotEmpty() && entitled(field, it) } && !(step.op == "Type" && oldSearch(view, field)) })
                return Result.Miss(Why.FILLED, "$what already holds text. Nothing was ${if (step.op == "Paste") "pasted" else "typed"}, and the rest did not run. Look at the page and choose the field there.")
            refs[key] = found.single().ref
            if (how != Way.LABEL) way = how
        }
        return Result.Found(step.plainDecision(refs).let { it.copy(act = levelled(view, it.act)) }, way)
    }

    /** A value typed at a slider sets it. From here on it is a tap on that control, with every check a tap gets. */
    private fun levelled(view: ScreenView, act: Act): Act {
        if (act !is Act.Type) return act
        val item = view.items.singleOrNull { it.ref == act.ref }
        return if (item?.settable == true && !item.editable) Act.Tap(act.ref, level = act.text) else act
    }

    /** Whether the settled screen shows what the planner expected at the end of its steps. */
    fun shows(view: ScreenView, evidence: String): Boolean {
        val want = words(evidence)
        return want.isNotEmpty() && readable(view) && view.items.any { !it.secret && (named(it, want) || mentions(it, want) ||
            // Where a slider stands is on the screen as well.
            it.settable && whole(want).containsMatchIn(words(it.value))) || words(view.appName) == want }
    }
}