package dev.airhand.phone

internal enum class Axis { VERTICAL, HORIZONTAL }

/**
 * Which way a scrolling node moves, and which node and action carry out a scroll on the axis asked for.
 * Forward and backward say nothing about the axis: on a horizontal tab pager, forward is the next tab.
 */
internal object Scrolling {
    private val horizontalRoles = Regex("""ViewPager2?|HorizontalScrollView|HorizontalGridView|Gallery|TabLayout|.*Carousel.*|HorizontalPager""")
    private val verticalRoles = Regex("""ScrollView|NestedScrollView|ListView|ExpandableListView|GridView|VerticalGridView""")

    /** The axis a scrollable moves on, from what it reports or failing that its layout; null when nothing says. */
    fun axis(n: RawNode): Axis? = knownAxis(n) ?: if (n.scrollable && !grid(n)) layout(n) else null

    /** A list that reports several rows and several columns: one row on screen says nothing about which way it moves. */
    fun grid(n: RawNode): Boolean = n.collection?.let { (rows, columns) -> rows > 1 && columns > 1 } == true

    // A whole-page gesture has no binding to a particular list. Detect
    // distinct vertical regions, including a sheet over a full-screen view.
    fun multiplePanels(view: ScreenView): Boolean {
        val panels = view.items.filter { it.scrollable && it.axis != "horizontal" && !it.overlay }
        return panels.size > 1 && (panels.any { it.area.size != 4 } ||
            panels.any { it.area != panels.first().area })
    }

    fun needsPanel(view: ScreenView, act: Act, retarget: Boolean = false): Boolean {
        if (act !is Act.Scroll && act !is Act.ScrollBy) return false
        if (act !is Act.Scroll || act.ref == null) return retarget || multiplePanels(view)
        // After a sheet disappears only the background may remain. Never let
        // an invalid explicit reference fall back to that remaining list.
        val item = view.items.singleOrNull { it.ref == act.ref } ?: return true
        return !item.scrollable || !item.enabled || item.overlay || item.secret || item.area.size != 4 ||
            item.area[0] >= item.area[2] || item.area[1] >= item.area[3] ||
            (item.axis == "horizontal" && act.direction in listOf(Direction.UP, Direction.DOWN))
    }

    fun source(act: Act.Scroll, planned: ScreenView, now: Summary, found: ScreenItem?): RawNode? {
        val fresh = now.view
        val sources = now.sources
        if (found != null) return sources.getOrNull(fresh.items.indexOf(found))
        // A list chosen on the previous screen disappeared or became unusable.
        // Picking a different list here could turn a page in another part of the app.
        if (act.ref != null && planned.items.any { it.ref == act.ref && it.scrollable && it.enabled }) return null
        val side = act.direction == Direction.LEFT || act.direction == Direction.RIGHT
        val pane = fresh.panes.firstOrNull { it.active }?.area
        return pick(fresh.items.indices.filter { fresh.items[it].run {
            scrollable && enabled && (!side || !overlay && !secret && middle(area, pane) && role !in draggable &&
                !(tappable && AgentGate.looksFinal(fresh, Act.Tap(ref)))) } }
            .mapNotNull { sources.getOrNull(it) }, act.direction)
    }

    private fun middle(area: List<Int>, pane: List<Int>? = null): Boolean = area.size == 4 && (0..1).all { i ->
        (pane?.let { (it[i] + it[i + 2]) / 2 } ?: 500) in area[i] until area[i + 2] }

    /**
     * The list a scroll with no list named goes to: for up or down the largest list not known to move only sideways
     * (the planner's view decides inside it), for left or right a page turn or the largest sideways list.
     * With neither there, the caller looks for a safe place to swipe.
     */
    fun pick(candidates: List<RawNode>, direction: Direction): RawNode? {
        val usable = candidates.filter { it.scrollable && it.enabled && it.visible && it.bounds.size == 4 }
        fun size(n: RawNode) = (n.bounds[2] - n.bounds[0]).toLong() * (n.bounds[3] - n.bounds[1])
        return if (direction == Direction.LEFT || direction == Direction.RIGHT)
            usable.filter { "page-${direction.name.lowercase()}" in it.scrollActions.orEmpty() }.maxByOrNull(::size)
                ?: usable.filter { axis(it) == Axis.HORIZONTAL }.maxByOrNull(::size)
        else usable.filter { knownAxis(it) != Axis.HORIZONTAL }.maxByOrNull(::size) ?: usable.maxByOrNull(::size)
    }

    /**
     * The axis from a directional action, collection info or a known class. Only this may permit forward or backward,
     * or rule out a gesture: a layout seen on screen can mislead, as a two-column grid showing one row looks like a strip.
     */
    fun knownAxis(n: RawNode): Axis? {
        if (!n.scrollable) return null
        val actions = n.scrollActions.orEmpty()
        val vertical = "up" in actions || "down" in actions
        val horizontal = "left" in actions || "right" in actions || "page-left" in actions || "page-right" in actions
        if (vertical != horizontal) return if (vertical) Axis.VERTICAL else Axis.HORIZONTAL
        if (vertical) return null
        n.collection?.let { (rows, columns) ->
            // A lazy list may report an unknown count (-1 or 0) on its long side and 1 on the other.
            if (rows > 1 && columns <= 1 || columns == 1 && rows <= 0) return Axis.VERTICAL
            if (columns > 1 && rows <= 1 || rows == 1 && columns <= 0) return Axis.HORIZONTAL
        }
        if (horizontalRoles.matches(n.role)) return Axis.HORIZONTAL
        if (verticalRoles.matches(n.role)) return Axis.VERTICAL
        return null
    }

    /** Entries side by side on one line scroll sideways; entries stacked in one column scroll up and down. */
    private fun layout(n: RawNode): Axis? {
        val shown = n.children.filter { it.visible && it.bounds.size == 4 && it.bounds[2] > it.bounds[0] && it.bounds[3] > it.bounds[1] }
        if (shown.size < 2) return null
        val tops = shown.map { it.bounds[1] }; val lefts = shown.map { it.bounds[0] }
        val oneRow = tops.max() - tops.min() <= 8 && lefts.distinct().size == shown.size
        val oneColumn = lefts.max() - lefts.min() <= 8 && tops.distinct().size == shown.size
        return when {
            oneRow && !oneColumn -> Axis.HORIZONTAL
            oneColumn && !oneRow -> Axis.VERTICAL
            else -> null
        }
    }

    sealed interface Plan {
        /** Perform [action] (up, down, left, right, forward or backward) on [node]. */
        data class Action(val node: RawNode, val action: String) : Plan
        /** Swipe on the asked axis inside these screen pixels. */
        data class Swipe(val bounds: List<Int>) : Plan
        /** Nothing here offers an action on the asked axis. Left and right may still be a finger swipe, see [onRow]. */
        data object None : Plan
    }

    /** Drawing order is comparable only between siblings. */
    fun front(old: ScreenItem, view: ScreenView, order: (ScreenItem) -> Pair<Any, Int>?): ScreenItem? {
        if (!old.scrollable || view.partial || !middle(old.area, view.panes.firstOrNull { it.active }?.area)) return null
        val lists = view.items.filter { it.scrollable && it.copy(ref = old.ref, axis = old.axis, more = old.more) == old }
        if (lists.size != 2 || lists.any { !it.enabled || it.overlay || it.secret }) return null
        val (a, b) = lists.map { order(it) ?: return null }
        if (a.first != b.first || minOf(a.second, b.second) <= 0 || a.second == b.second) return null
        return if (a.second > b.second) lists.first() else lists.last()
    }

    /**
     * When two lists look like [old]: a pager and the page it holds, one inside the other on the fresh screen. Only the pager moves [sideways],
     * only the page up and down, so that one is meant, whichever of the two was named. Lists that merely lie over each other are for [front].
     */
    fun stacked(old: ScreenItem, now: Summary, sideways: Boolean): ScreenItem? {
        if (!old.scrollable || now.view.partial || !middle(old.area, now.view.panes.firstOrNull { it.active }?.area)) return null
        val lists = now.view.items.indices.filter { now.view.items[it].scrollable && ScreenReader.same(old, now.view.items[it]) }
        if (lists.size != 2 || lists.any { now.view.items[it].run { !enabled || overlay || secret } }) return null
        val (a, b) = lists.map { now.sources.getOrNull(it) ?: return null }
        if (ScreenReader.walk(a).none { it === b } && ScreenReader.walk(b).none { it === a }) return null
        return lists.map { now.view.items[it] }.singleOrNull { (it.axis == "horizontal") == sideways }
    }

    /**
     * The place that several lists like [old] share when neither [front] nor [stacked] can tell them apart, or null. A finger there reaches
     * the one on top, as a person's does. A list that is gone, or a strip beside the middle of the page, has no such place.
     */
    fun shared(old: ScreenItem, view: ScreenView): List<Int>? {
        if (!old.scrollable || view.partial || !middle(old.area, view.panes.firstOrNull { it.active }?.area)) return null
        val lists = view.items.filter { it.scrollable && ScreenReader.same(old, it) }
        return lists.firstOrNull()?.area?.takeIf { lists.size > 1 && lists.none { !it.enabled || it.overlay || it.secret } }
    }

    /** One list of the page moves sideways, or several in one place, and a step without a name would take it. */
    fun onlySideways(view: ScreenView): Boolean = view.items.filter { it.scrollable && it.enabled && it.axis == "horizontal" }.let { lists ->
        lists.isNotEmpty() && lists.all { !it.overlay && !it.secret && ScreenReader.same(lists[0], it) } &&
            middle(lists[0].area, view.panes.firstOrNull { it.active }?.area) }

    const val ON_ROW = "On a row this can archive or delete. " + Swiping.RETRY
    /** Why a sideways step was not a finger swipe where it was asked for. [word] is all the log says, [reason] goes to the planner. */
    enum class Held(val word: String, val reason: String) {
        ROOM("no_room", "No room to swipe there. " + Swiping.RETRY),
        ROW("row", ON_ROW),
        ACTIONS("row_actions", "Rows here have actions of their own. Try a tab or button for the same page, or Back only if clearly meant to close what opened."),
        CONTROL("control", "A control or another list is in the way. " + Swiping.RETRY),
        END("end", "This list is at its end that way. A swipe would move what is around it.")
    }

    /** Taller than this part of the page (thousandths), an entry is content such as a photo, not a row. */
    private const val ROW = 250

    /**
     * Whether a sideways finger swipe starting at [x], [y] (thousandths) would start on a row of an up and down list,
     * where it can archive or delete that row. A photo, a map, a page or a tall post is no row.
     * "next photo" was refused six times in a viewer that offers no list. [strips] are the areas of lists that take the
     * swipe themselves ([strip]): such a list inside an up and down list is no row of it. One that holds the up and down
     * list, as a tab pager does, or covers the same area changes nothing.
     */
    fun onRow(view: ScreenView, x: Int, y: Int, strips: List<List<Int>> = emptyList(), clear: ((ScreenItem, Boolean) -> Boolean)? = null): Boolean {
        fun List<Int>.has() = size == 4 && x >= this[0] && x < this[2] && y >= this[1] && y < this[3]
        fun ScreenItem.at() = area.has()
        fun within(s: List<Int>, a: List<Int>) = s != a && s[0] >= a[0] && s[1] >= a[1] && s[2] <= a[2] && s[3] <= a[3]
        fun ScreenItem.low() = area[3] - area[1] <= ROW
        val entries = view.items.filter { !it.scrollable && !it.overlay && it.area.size == 4 }
        return view.items.filter { it.scrollable && it.axis != "horizontal" && it.at() }.any { list ->
            if (strips.any { it.has() && within(it, list.area) }) return@any false
            val inside = entries.filter { it.area[1] < list.area[3] && it.area[3] > list.area[1] &&
                it.area[0] < list.area[2] && it.area[2] > list.area[0] }
            val here = inside.filter { it.at() }
            // On an entry, its own size decides. Between entries, a list of three or more low ones is a list of rows.
            val row = if (here.isNotEmpty()) here.none { !it.low() } else inside.filter { it.low() }.distinctBy { it.area[1] }.size >= 3
            row && clear?.invoke(list, here.isNotEmpty()) != true
        }
    }

    /**
     * Whether [n] is known to move sideways through several entries of like width: photos, cards, tabs. A mail row that
     * only slides aside to show its buttons moves sideways too, but holds one entry; it stays a row.
     */
    fun strip(n: RawNode): Boolean {
        if (knownAxis(n) != Axis.HORIZONTAL) return false
        if (n.collection?.let { (_, columns) -> columns > 1 } == true) return true
        var inside = n.children
        while (inside.size == 1) inside = inside[0].children
        fun width(c: RawNode) = if (c.bounds.size == 4) c.bounds[2] - c.bounds[0] else 0
        val widest = inside.maxByOrNull(::width)?.takeIf { width(it) > 0 } ?: return false
        if (inside.filter { width(it) * 10 >= width(widest) * 9 }.map { it.bounds[0] }.distinct().size >= 2) return true
        // One photo at a time: the others have no true width while they are out of sight. On one line with it, there are
        // more of them than a row has buttons.
        return inside.count { it.role == widest.role && it.bounds.size == 4 && it.bounds[1] == widest.bounds[1] &&
            it.bounds[3] == widest.bounds[3] } > ROW_PARTS
    }
    /** The most parts of one kind in a row that slides aside: its content and up to three buttons. */
    private const val ROW_PARTS = 4

    /** Whether [n] lies in another list that moves sideways. The app then decides which of the two a finger moves. */
    fun nested(root: RawNode?, n: RawNode): Boolean =
        root?.let { path(it, n) }.orEmpty().dropLast(1).any { it.scrollable && axis(it) == Axis.HORIZONTAL }

    /** A pager turns a page. In an ordinary web strip the scroll action can stop between two photos. */
    fun turns(plan: Plan.Action) = plan.action.startsWith("page-") || horizontalRoles.matches(plan.node.role) ||
        plan.node.collection?.first == 1 && knownAxis(plan.node) == Axis.HORIZONTAL

    /**
     * Whether a finger may follow a page action that the app answered with no after [answered] ms (null: it took it, or was never asked).
     * Such a pager still offers the action on its first page, where a finger opens the side menu around it. In a [nested] list the
     * finger would move the list around it. Android also says no when an app is silent for seconds, and then the page may yet turn.
     */
    fun fingerToo(turn: Boolean, nested: Boolean, final: Boolean, answered: Long?) =
        turn && !nested && !final && answered != null && answered < SILENT_MS
    private const val SILENT_MS = 2_000L

    /**
     * Whether a finger swipe on [n] would move a list around it instead: [n] reports that it can go back the other way
     * but not further this way, and something around it moves sideways as well.
     */
    fun leaves(root: RawNode?, n: RawNode, direction: Direction, rtl: Boolean): Boolean {
        val actions = n.scrollActions ?: return false
        if (knownAxis(n) != Axis.HORIZONTAL) return false
        val right = direction == Direction.RIGHT
        val (on, back) = when {
            "left" in actions || "right" in actions -> if (right) "right" to "left" else "left" to "right"
            rtl -> return false
            else -> if (right) "forward" to "backward" else "backward" to "forward"
        }
        return on !in actions && back in actions && nested(root, n)
    }

    /**
     * Where a sideways finger swipe may not start. [strips]: see [onRow]. [others]: areas of other lists that move
     * sideways inside the one meant. [named]: the control the step named itself. [search]: try other places in the list
     * before giving up. [page] has the actual row boxes and their actions on the fresh screen.
     */
    data class Guard(val strips: List<List<Int>> = emptyList(), val others: List<List<Int>> = emptyList(),
                     val named: Int? = null, val search: Boolean = false, val page: List<RawNode>? = null) {
        fun held(view: ScreenView, x: Int, y: Int, final: Boolean, px: Int = x, py: Int = y, pad: Int = 0, rows: Boolean = false): Held? {
            fun List<Int>.has() = size == 4 && x >= this[0] && x < this[2] && y >= this[1] && y < this[3]
            var reason = Held.ROW
            return when {
                // A short list may fit without scrolling. Its rows can still report actions.
                !final && page != null && view.items.indices.any { i -> view.items[i].run {
                    role == "row" && area.has() && page.getOrNull(i)?.let { ScreenReader.walk(it).any { node -> node.rowAction } } == true } } -> Held.ACTIONS
                !final && onRow(view, x, y, strips) { list, hit ->
                    !view.partial && !view.secret && !view.unreadable &&
                        rowBlock(page?.getOrNull(view.items.indexOf(list)), px, py, pad, hit, rows)?.also { reason = it } == null
                } -> reason
                !final && page != null && view.items.any { it.tappable && it.area.has() && AgentGate.looksFinal(view, Act.Tap(it.ref)) } -> Held.CONTROL
                others.any { it.has() } || view.items.any { it.role in draggable && it.ref != named && it.area.has() } -> Held.CONTROL
                else -> null
            }
        }
    }
    /** Controls that a sideways finger changes. */
    private val draggable = setOf("slider", "switch")

    /** Check the actual entry boxes in pixels, including rows whose labels do not fill them. */
    fun rowBlock(list: RawNode?, x: Int, y: Int, pad: Int, hit: Boolean, allowRow: Boolean): Held? {
        val children = list?.takeUnless { it.mayHoldSecret }?.children ?: return Held.ROW
        val rows = (children.singleOrNull()?.takeIf { !it.clickable && !it.longClickable && !it.scrollable && !it.rowAction }?.children ?: children).filter { it.visible }
        val start = Box(x, y, x, y)
        fun RawNode.box() = bounds.let { Box(it[0], it[1], it[2], it[3]) }
        if (rows.any { it.bounds.size != 4 || it.box().empty }) return Held.ROW
        if (!hit && rows.size >= 3 && rows.all { it.clickable && start !in it.box().grow(pad) }) return null
        val under = rows.filter { start in it.box() }
        if (!allowRow || under.isEmpty() || under.any { it.scrollable }) return Held.ROW
        return Held.ACTIONS.takeIf { under.any { row -> ScreenReader.walk(row).any { it.rowAction } } }
    }

    fun beside(buttons: List<Box>, x: Int, y: Int, pad: Int) = buttons.any { y in it.top until it.bottom } &&
        buttons.none { it.grow(pad).contains(Box(x, y, x, y)) }

    /**
     * Left and right are an accessibility action here, or [Plan.None]. The caller uses a page action first. For a list
     * inside another sideways list ([nested]) the action comes first: it goes to that one list, while a finger may move the
     * list around it, as a tab pager took the swipe meant for the clips on its page. The action is the asked direction, or forward or backward on a list known to move sideways, on [target], else
     * the largest list inside it, else (unless [target] itself is seen moving sideways) the nearest list around it.
     * Nothing offered: [Plan.None].
     *
     * Up and down: the asked direction on [target] itself, else the generic action only when [target] is known to move on that axis,
     * else the largest visible scrollable inside it with either. Failing those, a swipe inside the target when it moves
     * on that axis, else the nearest list around it with an action on that axis, else a swipe inside the largest list
     * within it on that axis. Last: a swipe inside a target whose axis nobody knows (never sideways on a grid), a drag
     * up or down inside one seen sideways only by layout, else nothing.
     */
    fun plan(root: RawNode?, target: RawNode, direction: Direction, confined: Boolean = false, rtl: Boolean = false): Plan {
        if (confined) {
            val area = target.bounds
            if (area.size != 4) return Plan.None
            val local = plan(null, target, direction, rtl = rtl)
            val box = when (local) {
                is Plan.Action -> local.node.bounds
                is Plan.Swipe -> local.bounds
                Plan.None -> return Plan.None
            }
            return if (box[0] >= area[0] && box[1] >= area[1] && box[2] <= area[2] && box[3] <= area[3])
                local else Plan.None
        }
        val want = if (direction == Direction.UP || direction == Direction.DOWN) Axis.VERTICAL else Axis.HORIZONTAL
        val named = direction.name.lowercase()
        val generic = if (direction == Direction.DOWN || direction == Direction.RIGHT) "forward" else "backward"
        fun offers(n: RawNode, a: String) = n.scrollActions?.contains(a) ?: true
        fun usable(n: RawNode) = n.scrollable && n.enabled && n.visible && n.bounds.size == 4
        fun use(n: RawNode): Plan.Action? = when {
            !usable(n) -> null
            want == Axis.HORIZONTAL && "page-$named" in n.scrollActions.orEmpty() -> Plan.Action(n, "page-$named")
            n.scrollActions?.contains(named) == true -> Plan.Action(n, named)
            // Right to left, apps disagree on whether forward is to the left: only left and right say it.
            rtl && want == Axis.HORIZONTAL -> null
            knownAxis(n) == want && offers(n, generic) -> Plan.Action(n, generic)
            else -> null
        }
        fun size(n: RawNode) = (n.bounds[2] - n.bounds[0]).toLong() * (n.bounds[3] - n.bounds[1])
        use(target)?.let { return it }
        val inner = ScreenReader.walk(target).drop(1).filter { it.visible && it.bounds.size == 4 }
        inner.mapNotNull { n -> use(n)?.let { n to it } }.maxByOrNull { size(it.first) }?.let { return it.second }
        val own = axis(target)
        if (want == Axis.HORIZONTAL) {
            // A carousel with no action of its own refuses rather than turning the tab pager around it.
            if (own == Axis.HORIZONTAL) return Plan.None
            return root?.let { path(it, target) }?.asReversed()?.drop(1).orEmpty()
                .firstNotNullOfOrNull { n -> n.takeIf { it.visible }?.let(::use) } ?: Plan.None
        }
        // Up or down from here. The target itself moves this way: it goes before anything around it, so a list at its
        // end gets a harmless vertical drag rather than its container's next page.
        if (own == want) return Plan.Swipe(target.bounds)
        val around = root?.let { path(it, target) }?.asReversed()?.drop(1).orEmpty()
        around.firstNotNullOfOrNull { n -> n.takeIf { it.visible }?.let(::use) }?.let { return it }
        inner.filter { usable(it) && axis(it) == want }.maxByOrNull(::size)?.let { return Plan.Swipe(it.bounds) }
        return when {
            // Nothing says which way it moves: a vertical drag inside it, which cannot cross a row sideways.
            own == null -> Plan.Swipe(target.bounds)
            // Seen moving sideways by layout alone: up and down still get a drag inside it.
            knownAxis(target) == null -> Plan.Swipe(target.bounds)
            else -> Plan.None
        }
    }

    /**
     * Whether the page's list says that it ends [direction]-wards (up or down only), after a finger went down on it at [x], [y]
     * in pixels and nothing moved. Not when it is unclear which list was meant, or while it still loads.
     */
    fun ended(now: Summary, direction: Direction, x: Int, y: Int): Boolean {
        if (multiplePanels(now.view)) return false
        val lists = now.view.items.indices.filter { i -> now.view.items[i].let { it.scrollable && it.axis != "horizontal" && !it.overlay } }
            .map { now.sources.getOrNull(it) ?: return false }
        return lists.isNotEmpty() && lists.all { n -> ends(n, direction) && n.bounds.size == 4 &&
            x >= n.bounds[0] && x < n.bounds[2] && y >= n.bounds[1] && y < n.bounds[3] }
    }

    /**
     * Whether what was to scroll surely stands as it stood, though the page reads otherwise: rows that a page loads by itself come without a finger.
     * Only what lies inside the scrolled list counts, never the bars around it. All of it has to be found again as it was, and with it
     * something that has words and is no heading, nor stands at the list's edge where a heading sticks. Whenever that is not certain the answer
     * is no: nothing to compare, a picture or a video that fills the list and has no words, something in another place. [x], [y]: where the finger went down, in thousandths.
     * [over]: the windows over the page, such as the status bar. Of a row wholly behind one Android says at one time that it is there and at
     * the next that it is not, so such a row tells nothing. A window over most of the list hides nothing in this sense: it lets the page through.
     */
    fun stood(act: Act.Scroll, before: ScreenView, after: ScreenView, x: Int = 500, y: Int = 500, over: List<List<Int>> = emptyList()): Boolean {
        if (before.app != after.app || before.window != after.window || before.dialog != after.dialog || before.keyboard != after.keyboard || after.unreadable) return false
        val sideways = act.direction == Direction.LEFT || act.direction == Direction.RIGHT
        fun size(a: List<Int>) = (a[2] - a[0]).toLong() * (a[3] - a[1])
        // A page that is not long enough yet has no list. Its bars are known only by standing at its edges.
        fun list(view: ScreenView) = view.items.filter { it.scrollable && it.area.size == 4 && !it.overlay && !it.passing && (it.axis == "horizontal") == sideways }.let { lists ->
            lists.firstOrNull { act.ref != null && it.ref == act.ref } ?: lists.filter { x in it.area[0]..it.area[2] && y in it.area[1]..it.area[3] }.minByOrNull { size(it.area) }
                ?: lists.maxByOrNull { size(it.area) } }?.area
        val box = list(before) ?: if (sideways) return false else (before.panes.firstOrNull { it.active }?.area ?: listOf(0, 0, 1000, 1000)).let { (l, t, r, b) -> listOf(l, t + (b - t) * 15 / 100, r, b - (b - t) * 15 / 100) }
        val (left, top, right, bottom) = box
        val hiding = over.filter { size(it) * 2 < size(box) }
        val inside = before.items.filter { val a = it.area; a.size == 4 && !it.scrollable && !it.overlay && !it.passing &&
            a[0] >= left - 5 && a[1] >= top - 5 && a[2] <= right + 5 && a[3] <= bottom + 5 &&
            hiding.none { a[0] >= it[0] && a[1] >= it[1] && a[2] <= it[2] && a[3] <= it[3] } }
        fun words(item: ScreenItem) = item.text.ifBlank { item.hint }
        if (inside.any { words(it).isBlank() && (it.area[3] - it.area[1]) * 2 >= bottom - top }) return false
        val now = after.items.map { listOf(it.role, words(it), it.area) }.toSet()
        return inside.all { listOf(it.role, words(it), it.area) in now } &&
            inside.any { words(it).isNotBlank() && it.role != "heading" && if (sideways) it.area[0] > left + 5 else it.area[1] > top + 5 }
    }

    /** It offers to go back and not to go on. Forward and backward count only on a list known to move up and down. */
    internal fun ends(n: RawNode, direction: Direction): Boolean {
        val on = ways(direction) ?: return false
        val back = ways(if (direction == Direction.UP) Direction.DOWN else Direction.UP).orEmpty()
        val actions = n.scrollActions ?: return false
        return n.enabled && n.visible && knownAxis(n) == Axis.VERTICAL && on.none { it in actions } && back.any { it in actions } &&
            !loads(n)
    }
    /** A turning wheel without a level: more may be on its way. */
    private fun loads(n: RawNode) = ScreenReader.walk(n).any { it.visible && it.role == "ProgressBar" && it.value.isEmpty() }

    /** Whether [n], read anew after [way], is at its end. A part of a web page can go on offering steps there until the page changes. Its words are
     * up to date, so when it took no step and none of them are left that way, it is at its end too. */
    fun there(n: RawNode, direction: Direction, way: Way, web: Boolean) = way == Way.END && ends(n, direction) ||
        web && way == Way.REFUSED && !loads(n) && farthest(n, direction) == null

    private fun ways(direction: Direction) = when (direction) {
        Direction.DOWN -> listOf("down", "forward")
        Direction.UP -> listOf("up", "backward")
        else -> null
    }

    /** The action of its own by which [n] goes on up or down, or would if it were not at its end. Null when none surely does. */
    fun onward(n: RawNode, direction: Direction): String? {
        val (named, generic) = ways(direction) ?: return null
        val actions = n.scrollActions.orEmpty()
        return when {
            named in actions -> named
            generic in actions -> generic.takeIf { knownAxis(n) == Axis.VERTICAL }
            !ends(n, direction) -> null
            else -> if ("up" in actions || "down" in actions) named else generic
        }
    }

    /** The first or last words of [n] straight above or below what is in sight. A heading that always stays in sight is none of them, nor are words
     * beside the page or in a part that scrolls by itself: to show those would move that part too. */
    fun farthest(n: RawNode, direction: Direction): RawNode? {
        if (n.bounds.size != 4) return null
        val (left, top, right, bottom) = n.bounds
        fun away(b: List<Int>) = b.size == 4 && b[0] < b[2] && b[0] >= left && b[2] <= right &&
            if (direction == Direction.UP) b[1] <= top && b[1] + b[3] < top + bottom else b[3] >= bottom && b[1] + b[3] > top + bottom
        fun words(of: RawNode): Sequence<RawNode> = of.children.asSequence().filter { !it.scrollable }.flatMap { sequenceOf(it) + words(it) }
        return words(n).filter { !it.visible && it.text.isNotBlank() && !it.secret && away(it.bounds) }.let { if (direction == Direction.UP) it.firstOrNull() else it.lastOrNull() }
    }

    /** How long a page may go on, in ms. A feed has no bottom, but everything has a top, so the way up goes on while the page moves. */
    fun limit(direction: Direction) = if (direction == Direction.DOWN) 5_000L else 30_000L
    /** How long a page that offers no step must stay so before it is at its end: a feed may be fetching more. */
    fun rest(direction: Direction) = if (direction == Direction.DOWN) 1_200L else 0L
    /** A web page begins each step slowly, so one that comes too soon takes the way from the one before. A list of an app begins fast. */
    fun pace(web: Boolean) = if (web) 300L else 60L
    /** Steps that move nothing for this long lead nowhere. */
    private const val STUCK = 900L

    /** How the way to the end went. SHORT: the time was over, or the page stood. REFUSED: it took no step though it offers more. TAKEN: the owner or another
     * window came in between. */
    enum class Way { END, SHORT, REFUSED, TAKEN }
    /** Why the phone did not go all the way: the page cannot do it, so the planner may. After any other reason nobody tries it again. */
    const val UNSURE = "This page does not say how it scrolls."
    const val TAKEN = "I stopped before scrolling."
    fun taken(act: Act, done: Done) = act is Act.Scroll && act.far && done is Done.Refused && done.untouched && done.reason != UNSURE

    /**
     * Takes [step] after step, one every [pace] with the time that takes itself, until the page takes no more. [may]: nothing came in between.
     * [offers]: the page offers a step, null when it is gone. A web page can say for a while that it offers none though it does, so it is asked for one before that is believed. Each step is
     * a short one, so nothing goes on for long once the next is not made. [moved]: when the page last did.
     */
    fun toEnd(limit: Long, rest: Long, pace: Long, may: () -> Boolean, offers: () -> Boolean?, step: () -> Boolean, moved: () -> Long, now: () -> Long, sleep: (Long) -> Unit): Way {
        val began = now()
        /** Since when it has offered steps without a pause, and since when it offers none. */
        var since = began
        var gone: Long? = null
        var refused = false
        while (now() - began < limit) {
            val at = now()
            if (!may()) return Way.TAKEN
            if (offers() ?: return Way.TAKEN) { if (gone != null) since = now(); gone = null } else if (gone == null) gone = now()
            if (gone == null || now() - gone >= rest) {
                val stands = now() - maxOf(since, moved()) >= STUCK
                if (!stands && step()) refused = false
                else if (!may()) return Way.TAKEN
                else when (offers()) {
                    null -> return Way.TAKEN
                    // A step can come in the very moment in which the one before it arrives, so it is asked for once more.
                    true -> if (stands) return Way.SHORT else if (refused) return Way.REFUSED else refused = true
                    false -> if (gone != null || rest == 0L) return Way.END
                }
            }
            sleep((pace - (now() - at)).coerceAtLeast(1))
        }
        return Way.SHORT
    }

    /** The nodes from [root] down to [target], both included, or null when [target] is not under [root]. */
    private fun path(root: RawNode, target: RawNode): List<RawNode>? {
        if (root === target) return listOf(root)
        for (child in root.children) path(child, target)?.let { return listOf(root) + it }
        return null
    }

    /**
     * One drag, in screen pixels: start x, start y, end x, end y. Never shorter than [minimum], which must be well above
     * the touch slop so the gesture can never be read as a tap: a target too thin on the asked axis uses the [page] span
     * on that axis instead, and a page too small refuses (null). Where the target has room, the start avoids [taps].
     * Sideways the drag never leaves the target: 65 % of its own width, more than half of a page and less than a whole
     * one, so a gallery settles on the next page. It starts where [bad] allows it, or not at all.
     * Only whole-page sideways swipes may start in the clear strip beside [pageButtons]. Up or down with every usual start under [bar], it starts below
     * the bar and may be shorter, but not less than a quarter of the way.
     */
    fun stroke(area: List<Int>, page: List<Int>, direction: Direction, minimum: Int, taps: List<List<Int>> = emptyList(),
               slop: Int = 0, safe: List<Int> = page, distance: Int? = null, confined: Boolean = false, bar: List<Int>? = null,
               pageButtons: List<Box>? = null, bad: (Int, Int) -> Boolean = { _, _ -> false }): List<Int>? {
        val vertical = direction == Direction.UP || direction == Direction.DOWN
        val (lo, hi) = if (vertical) 1 to 3 else 0 to 2
        val (clo, chi) = if (vertical) 0 to 2 else 1 to 3
        var a = area[lo]; var b = area[hi]
        // A thin target can borrow the page span only when part of it is in the usable pane.
        if (maxOf(a, safe[lo]) >= minOf(b, safe[hi])) return null
        val wide = minOf(b, page[hi]) - maxOf(a, page[lo])
        if (distance != null || confined || !vertical) {
            a = maxOf(a, safe[lo])
            b = minOf(b, safe[hi])
        } else if ((b - a) * 65 / 100 < minimum) { a = page[lo]; b = page[hi] }
        val span = b - a
        var length = maxOf(minimum, (distance ?: ((if (vertical) span else wide) * 65 / 100)) + slop)
        // Cut short by the edge of the screen, it must still pass the middle of the page.
        if (!vertical && length > span * 9 / 10 && span * 9 / 10 >= maxOf(minimum, wide * 55 / 100 + slop)) length = span * 9 / 10
        if (length > span * 9 / 10 || area[chi] <= area[clo]) return null
        // Content moves the other way from the finger: to see further down, the finger moves up.
        val towardLow = direction == Direction.DOWN || direction == Direction.RIGHT
        fun inside(p: List<Int>, x: Int, y: Int) = x >= p[0] && x < p[2] && y >= p[1] && y < p[3]
        val left = maxOf(area[clo], safe[clo])
        val right = minOf(area[chi], safe[chi])
        if (left >= right) return null
        // Beside a row, never up in the title just because the call bar is there.
        val levels = pageButtons.orEmpty().map { maxOf(left, it.centerY) }.filter { y -> taps.isEmpty() || taps.any { y in it[1] until it[3] } }
        val gaps = if (pageButtons == null) emptyList() else taps.sortedBy { it[1] }.zipWithNext().mapNotNull { (a, b) ->
            if (b[1] - a[3] > 2 * slop) (a[3] + b[1]) / 2 else null }
        val crosses = (if (vertical) listOf(50, 8, 92, 25, 75) else listOf(50, 35, 65, 25, 75, 15, 85)).map { left + (right - left) * it / 100 }
            .plus((levels + gaps).distinct().filter { it in left until right })
        // Take up touch slop before the intended start. Check the actual down point against tappable rows.
        val starts = if (distance != null || !vertical) {
            // Fit both endpoints inside the viewport, even for a very short correction.
            val room = span - 1 - length
            (if (pageButtons == null) listOf(50, 80, 20) else listOf(50, 80, 20, 95, 5)).map { offset ->
                val low = a + room * offset / 100
                if (towardLow) low + length else low
            }
        } else listOf(82, 90, 73).map { a + span * it / 100 + slop }.map { if (towardLow) it else a + b - it }
            .filter { s -> s in safe[lo] until safe[hi] &&
                (if (towardLow) s < b && s - length >= maxOf(a, safe[lo]) else s >= a && s + length < minOf(b, safe[hi])) }
        fun free(c: Int, s: Int): Boolean {
            val (x, y) = if (vertical) c to s else s to c
            return (bar == null || x !in bar[0]..bar[2] || y !in bar[1]..bar[3] || beside(pageButtons.orEmpty(), x, y, slop)) && !bad(x, y)
        }
        fun best(open: List<Pair<Int, Int>>) = open.firstOrNull { (c, s) ->
            val (x, y) = if (vertical) c to s else s to c
            taps.none { inside(it, x, y) }
        } ?: open.firstOrNull()
        /** The first line below the bar with a free start and enough room, and how far the finger can go from there. */
        fun below(): Pair<Pair<Int, Int>, Int>? {
            if (bar == null || !vertical) return null
            val from = maxOf(a, safe[lo]); val to = minOf(b, safe[hi]) - 1
            val least = minOf(length, maxOf(minimum, span / 4))
            return generateSequence(maxOf(from, bar[3] + 1)) { it + maxOf(1, span / 20) }.takeWhile { it <= to }
                .map { s -> s to minOf(length, if (towardLow) s - from else to - s) }.filter { (_, far) -> far >= least }
                .firstNotNullOfOrNull { (s, far) -> best(crosses.map { it to s }.filter { (c, _) -> free(c, s) })?.let { it to far } }
        }
        val (at, far) = best(crosses.flatMap { c -> starts.map { c to it } }.filter { (c, s) -> free(c, s) })?.let { it to length } ?: below() ?: return null
        val (cross, start) = at
        val end = if (towardLow) start - far else start + far
        return if (vertical) listOf(cross, start, cross, end) else listOf(start, cross, end, cross)
    }
}
