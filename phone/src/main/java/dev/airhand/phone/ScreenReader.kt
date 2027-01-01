package dev.airhand.phone

/**
 * A recorded accessibility node, free of Android types so the screen summary can be tested from files.
 * [bounds] are screen pixels: left, top, right, bottom.
 */
internal class RawNode(
    val role: String, val id: String = "", val text: String = "", val desc: String = "", val hint: String = "",
    val bounds: List<Int> = listOf(0, 0, 0, 0), val visible: Boolean = true, val enabled: Boolean = true,
    val clickable: Boolean = false, val longClickable: Boolean = false, val editable: Boolean = false,
    val scrollable: Boolean = false, val checkable: Boolean = false, val checked: Boolean = false,
    val selected: Boolean = false, val focused: Boolean = false, val password: Boolean = false,
    val heading: Boolean = false, val children: List<RawNode> = emptyList(),
    secret: Boolean = password,
    /** Something inside was not read, so nobody knows whether it holds a secret field. */
    val unread: Boolean = false,
    /** Android says that the text is only the hint of an empty field. */
    val showingHint: Boolean = false,
    /** Tells this control from every other one while its page is open. */
    val key: Any? = null,
    /** The scroll actions a list offers: forward, backward, up, down, left, right. Null when the capture does not say. */
    val scrollActions: Set<String>? = null,
    /** Rows and columns a list reports for its whole content, when it reports them. */
    val collection: Pair<Int, Int>? = null,
    /** Local only. The full resource name with its package, which a web page cannot give its own controls. */
    val viewId: String = "",
    /** A slider's or progress bar's level as a person sees it, such as "52%" (the volume panel). Empty otherwise. */
    val value: String = "",
    /** A slider the app lets Android set to a value. Its [value] says where it stands. */
    val settable: Boolean = false,
    /** Only in a reading for its exact text ([PageText]): its row in the list, what the web page calls it, and where it stands on that
     * page also when it is out of sight. */
    val row: Int = -1, val web: String = "", val place: List<Int> = emptyList(),
    /** The same: what the app itself calls this kind of control, in the phone's language, such as "Tab". */
    val called: String = "",
    /** The same: a field for somebody's address, number or name, as a page has where one signs in, pays or orders. */
    val asks: Boolean = false,
    /** It shows words of its own that were left out, because it holds a secret or unread part and could repeat it. */
    val muted: Boolean = false,
    /** Dismiss or an app action. Its label stays in the app. */
    val rowAction: Boolean = false
) {
    /** Where text goes in, also while it is switched off or no longer says so. */
    val field = editable || fieldRole.containsMatchIn(role)
    /** A password, PIN, one-time-code or payment-card field, from its own flags, input type, hint, ID or description. */
    val secret = secret || password || field && PrivateScreens.named(id, hint, desc)
    /** This node or one inside it is a secret field. */
    val holdsSecret: Boolean = this.secret || children.any { it.holdsSecret }
    val holdsUnread: Boolean = unread || children.any { it.holdsUnread }
    /** The same, or it cannot be told. */
    val mayHoldSecret: Boolean = holdsSecret || holdsUnread
    /** An enclosing node can repeat what is in a secret or unread part, so none of its own words are used. */
    val silent get() = holdsSecret || holdsUnread
    /** Something stands in it that is not its hint. */
    val filled get() = field && !showingHint && text.isNotBlank() && text != hint
    /** The same with what a reading for its exact text has beside it ([LiveScreen.detailed]). */
    fun with(web: String, called: String, asks: Boolean, children: List<RawNode>) = RawNode(role, id, text, desc, hint, bounds, visible, enabled, clickable, longClickable, editable, scrollable, checkable, checked, selected, focused, password, heading,
        children, secret, unread, showingHint, key, scrollActions, collection, viewId, value, settable, row, web, place, called, asks, muted, rowAction)

    companion object {
        val fieldRole = Regex("EditText|TextField|TextInput|AutoComplete")
    }
}

/** One window as Android reports it. [kind] is "app", "dialog", "keyboard", "system" or "overlay". */
internal class RawWindow(val kind: String, val app: String, val title: String, val root: RawNode?,
                         val focused: Boolean = false, val bounds: List<Int> = listOf(0, 0, 0, 0),
                         /** The field with the input focus is in a part that could not be read. */
                         val inputUnread: Boolean = false, val id: Int = 0,
                         /** A small system panel that takes no input and asks nothing ([PassingPanel]). */
                         val passing: Boolean = false) {
    fun with(root: RawNode?) = RawWindow(kind, app, title, root, focused, bounds, inputUnread, id, passing)
}

/** A screen summary with the recorded node behind each item, in the same order. */
internal class Summary(val view: ScreenView, val sources: List<RawNode>,
                       /** The whole text of each cut label. */
                       val whole: Map<RawNode, String> = emptyMap())

/** Why Airhand will not look at a screen. Nothing from it is kept. */
internal enum class Private { LOCKED, PASSWORD,
    /** A field holds something nobody can place. See [FieldContents]. */
    UNPLACED, BLOCKED, NO_APP }

internal object ScreenReader {
    const val MAX_ITEMS = 120
    const val MAX_LABEL = 100
    /** A row or a text on the page, such as a message, keeps more: at 100 characters its end was lost without a word. */
    private const val MAX_ROW = 450
    private fun room(role: String) = if (role == "row" || role == "text") MAX_ROW else MAX_LABEL
    private const val MAX_FIELD = 2_000

    /**
     * Turns the windows of one display into what a person could see and use in the foreground app:
     * merged labels on tappable rows, roles, states and areas, visible items only, without duplicates.
     * A dialog in front of the app replaces it. Returns the reason instead when the screen is private.
     */
    /**
     * An app shown in compatibility mode, as on a Fold's cover display after it opened on the inner one, is scaled
     * down to the display's own shape and centered across it. It is the app, not a dialog in front of it.
     */
    private fun scaledToDisplay(window: RawWindow, width: Int, height: Int): Boolean {
        val (left, top, right, bottom) = window.bounds
        val w = (right - left).toLong()
        val h = (bottom - top).toLong()
        if (w <= 0 || h <= 0 || w * h * 10 < width.toLong() * height * 6) return false
        // Centered across the width, and down the height within the status bar's offset.
        return Math.abs(w * height - h * width) * 50 <= h * width && Math.abs(left + right - width) * 50 <= width &&
            Math.abs(top + bottom - height) * 20 <= height
    }

    /**
     * Packages with an edit the owner may not have saved, in any of their app or dialog windows, also one behind a
     * dialog: a field with a value (never its hint, nor a description that repeats it) that is not a search and
     * not exactly what Airhand wrote, or any secret field. Read locally before anything is dropped or summarized.
     * Only package names come out; no field text is kept or sent.
     */
    fun pendingEdits(windows: List<RawWindow>, fields: FieldContents): Set<String> =
        windows.filter { (it.kind == "app" || it.kind == "dialog") && it.root != null }.filter { window ->
            walk(window.root!!).any { n ->
                n.editable && n.visible && (n.secret || n.text.isNotBlank() && !n.showingHint && n.text != n.hint &&
                    !AgentGate.searchField(ScreenItem(0, if (AgentGate.searchRole(n.role)) "search" else "field",
                        hint = n.hint, id = n.id.take(60), editable = true)) && !fields.own(window, n))
            }
        }.map { it.app }.toSet()

    fun summarize(windows: List<RawWindow>, width: Int, height: Int, appName: (String) -> String,
                  id: Long = 0, fields: FieldContents = FieldContents()): Pair<Summary?, Private?> =
        summarizeWindow(windows, width, height, emptyMap(), appName, id, fields)

    /** Resolve the launcher label from the same read as the controls. */
    /** Told which part of a summary was slow, when one took over half a second. */
    @Volatile var slow: ((String) -> Unit)? = null

    fun summarizeWindow(windows: List<RawWindow>, width: Int, height: Int, launchers: Map<String, AppNames.Entry>,
                        appName: (String) -> String,
                        id: Long = 0, fields: FieldContents = FieldContents(),
                        /** The package of the last activity event and its uptime, when known. */
                        event: Pair<String, Long>? = null,
                        /** When a window first appeared, in the same uptime, when known. */
                        appeared: (RawWindow) -> Long? = { null }): Pair<Summary?, Private?> {
        val t0 = System.nanoTime()
        val t1 = System.nanoTime()
        val imageBlock = PictureBlock.from(windows)
        val keyboard = windows.any { it.kind == "keyboard" }
        // A passing panel is never the screen, also when nothing else can be read: the handle at the edge of the screen was once
        // taken for the app in front, over a page of this app. Its controls join the app's below.
        val stack = windows.filter { it.kind == "app" || it.kind == "dialog" }
        val everyApplication = stack.filterNot { it.passing }
        // Split screen: Airhand acts in one side. The other side, with any window over it alone, is read-only text.
        val split = splitSides(everyApplication, width, height)
        val applicationWindows = if (split == null) everyApplication else everyApplication.filter { w -> split.otherStack.none { it === w } }
        val apps = applicationWindows.filter { it.root != null }
        // Every window that was read, both sides of a split included, for what must never be missed: secrets and identifiers.
        val everyApp = stack.filter { it.root != null }
        val base = split?.active?.takeIf { it.root != null } ?: apps.firstOrNull { it.focused } ?: apps.firstOrNull() ?: return null to Private.NO_APP
        // A split side is the whole page of its app: compare a window in front with the side, not the display.
        val screenArea = split?.let { area(it.active) } ?: (width.toLong() * height)
        // Windows are listed front to back. A dialog in front of the focused app is what the person can use.
        val above = applicationWindows.takeWhile { it !== base }
        val front = above.firstOrNull { it.kind == "dialog" && it.root != null } ?: base
        // Only merge a small popup directly over the base. Never reach through an intervening window.
        val popup = front !== base && above.size == 1 && area(front) < screenArea * 3 / 10
        val shown = if (popup) listOf(front, base) else listOf(front)
        val panels = stack.takeWhile { it !== base }.filter { it.passing && it.root != null }
        if (panels.any(::blockedWindow) || blockedWindow(base) || above.any { it.root != null && blockedWindow(it) }) return null to Private.BLOCKED
        val found = mutableListOf<Pair<ScreenItem, RawNode>>()
        val cut = java.util.IdentityHashMap<RawNode, String>()
        for (window in shown) {
            val start = found.size
            val alarms = AlarmRows.times(window) { shownArea(it, width, height) != null }.let { times ->
                times + DividedSwitches.titles(window) { shownArea(it, width, height) != null }.filterKeys { it !in times }
            }
            collect(window.root!!, width, height, found, cut, popup && window === front, alarms)
            for (index in start until found.size) {
                if (window !== base) found[index] = found[index].first.copy(overlay = true) to found[index].second
                val (item, node) = found[index]
                if (item.editable && item.text.isNotEmpty() && fields.mayRewrite(window, node))
                    found[index] = item.copy(airhandText = true) to node
            }
            if (DeviceIdentifiers.settings(window.app)) DeviceIdentifiers.mark(found, cut, start, window)
        }
        val passing = mutableListOf<Pair<ScreenItem, RawNode>>()
        for (panel in panels) collect(panel.root!!, width, height, passing, cut, true, emptyMap())
        val t2 = System.nanoTime()
        val unique = LinkedHashMap<String, Pair<ScreenItem, RawNode>>()
        for (pair in found) {
            val (item, _) = pair
            // A tab pager and the feed it holds can share role and area: keep both, told apart by the axis.
            val prior = unique.putIfAbsent(listOf(item.role, item.text, item.hint, item.area, item.secret, item.axis).joinToString("|"), pair) ?: continue
            // Two sibling pagers can be identical. Keep both so a page action can check which one is in front.
            if (item.scrollable && item.axis == "horizontal" && shown.any { window ->
                    walk(window.root!!).any { prior.second in it.children && pair.second in it.children } }) unique["pager${unique.size}"] = pair
        }
        var all = unique.values.toList()
        val crowded = all.size > MAX_ITEMS
        val partial = crowded || shown.any { it.root!!.holdsUnread }
        var beyond = all.mapNotNull { cut[it.second] }
        if (crowded) {
            val (useful, plain) = all.partition { it.first.tappable || it.first.editable || it.first.scrollable }
            val keep = (useful + plain).take(MAX_ITEMS).toSet()
            beyond = beyond + all.filter { it !in keep }.map { (item, _) -> listOf(item.role, item.text, item.hint, item.checked, item.selected, item.enabled).joinToString("|") }
            all = all.filter { it in keep }
        }
        val inOrder = compareBy<Pair<ScreenItem, RawNode>>({ it.first.area[1] }, { it.first.area[0] })
        // The panel's controls come last, so the app's keep their numbers when it comes or goes.
        all = all.sortedWith(inOrder) + passing.map { (item, node) -> item.copy(overlay = true, passing = true) to node }.sortedWith(inOrder)
        val owners = owners((shown + panels).map { it.root!! }, all)
        val pickers = if (base.app == SamsungPicker.APP && shown.size == 1 && front === base)
            SamsungPicker.controls(base.root!!) else emptyMap()
        val items = all.mapIndexed { i, (item, node) ->
            item.copy(ref = i + 1, within = owners[i], samsungPicker = pickers[node])
        }
        // A merged tip leaves the base page in use. A replacement owns the entire summary,
        // including its launcher title, even when Android still gives focus to the other half.
        val page = if (popup) base else front
        fun icon(w: RawWindow) = AppNames.titled(launchers, w.app, w.title)
        // A dialog's question rarely names a launcher. Only borrow the underlying app title
        // within the same stack, never from the other half of a split or across another package.
        val own = if (page !== base || page.focused) icon(page) else null
        // Only the nearest overlapping window can own the dialog, and only when the dialog is smaller than it: a window as
        // large as the one behind replaces it and keeps the event's name. If that window has no launcher title, never
        // reach further back: in a package with several icons the owner is then unknown. Another package's window there
        // leaves the owner unknown in any package.
        val icons = launchers.values.count { it.packageName == page.app }
        val nearest = if (own == null && page.kind == "dialog") applicationWindows
            .dropWhile { it !== page }.drop(1).firstOrNull { it.root != null && it.overlaps(page) } else null
        val crossOwner = nearest != null && nearest.app != page.app
        val owner = nearest?.takeIf { !crossOwner && area(page) < area(it) }
        val behind = owner?.let(::icon)
        // A same-package window no larger than the dialog may be replaced by it, or may own it. With several icons the
        // event cannot tell which, so the owner is unknown. With one icon the event names the only choice.
        // A focused untitled window is a new activity that has not drawn its title yet: its own event names it.
        val replaced = nearest != null && !crossOwner && owner == null && icons > 1 && !page.focused
        // That holds only for an event at least as new as the window. An event only a little older may be this window's own
        // activity, listed late: the name is unknown. An event from long before is about an earlier screen: keep its name
        // only when the nearest same-package window behind names that same icon (the window is that activity's dialog).
        // Any other window behind proves nothing, so the name is unknown. This never names a window differently from the
        // event alone; it only adds foreign cases.
        val staleEvent = own == null && behind == null && page.focused && icons > 1 && event?.first == page.app &&
            EventAge.stale(event.second, appeared(page))
        // Read the event's name once: the activity can change between two reads, and both must give the same name.
        val eventName = appName(page.app)
        val recalled = if (!staleEvent || !EventAge.earlier(event?.second, appeared(page))) null else applicationWindows.dropWhile { it !== page }.drop(1)
            .firstOrNull { it.root != null && it.overlaps(page) }?.takeIf { it.app == page.app }?.let(::icon)
            ?.takeIf { it == eventName }
        // With no side focused, or two sides of one package and no title of its own, the event may name the other side.
        val unknownSide = split != null && (!split.focused || own == null && split.other.app == page.app)
        val unknownOwner = crossOwner || replaced || owner != null && behind == null && icons > 1 || staleEvent && recalled == null ||
            unknownSide
        val name = own ?: behind ?: recalled ?: eventName
        // A one-icon package cannot show two icons. Compare only when the base names its icon or there are several.
        val popupIcon = if (popup && (icon(base) != null || icons > 1)) icon(front) else null
        val unknownHalf = front !== base && !front.overlaps(base) && icon(front) == null
        // Keep the cross-package guard even when only one window's controls are shown.
        // An unreadable or unidentified window in front cannot supply trustworthy final-action context.
        // A passing panel counts too for final actions: none goes out with another window over the app. [ScreenView.otherInFront]
        // leaves it out for harmless steps.
        val other = unknownHalf || unknownOwner || base.app.isBlank() || above.any { it.root == null || it.app != base.app } ||
            (popupIcon != null && popupIcon != icon(base))
        val view = ScreenView(page.app, name, items, keyboard, null, partial, id,
            dialog = !popup && (front.kind == "dialog" || area(front) < screenArea * 85 / 100 &&
                !(front === base && scaledToDisplay(front, width, height))),
            blocks = if (popup || partial) emptyMap() else blocks(front.root!!, all),
            listEntries = if (items.any { it.editable }) listEntries(all) else emptyMap(),
            cut = all.indices.filter { !all[it].first.editable && all[it].second in cut }.map { it + 1 }.toSet(), beyond = beyond,
            window = front.app + "#" + front.id, under = if (popup) base.app + "#" + base.id else "", front = page.bounds, identifiers = everyApp.any(DeviceIdentifiers::visible),
            foreign = panels.isNotEmpty() || other, onlyPanels = panels.isNotEmpty() && !other,
            panels = panels.map { p -> listOf(p.bounds[0] * 1000 / width, p.bounds[1] * 1000 / height,
                (p.bounds[2] * 1000 + width - 1) / width, (p.bounds[3] * 1000 + height - 1) / height) },
            paymentMetadata = (shown + panels).any { window ->
                PaymentContext.paymentTitle(window.title) || walk(window.root!!).any { node ->
                    node.visible && node.id.isNotEmpty() && PaymentContext.paymentId(node.id) &&
                        shownArea(node, width, height) != null
                }
            })
        val panes = split?.let { sides(it, name, launchers, appName, width, height) }.orEmpty()
        val t3 = System.nanoTime()
        if (t3 - t0 > 500_000_000L) slow?.invoke("hidden=${(t1 - t0) / 1_000_000}ms collect=${(t2 - t1) / 1_000_000}ms " +
            "rest=${(t3 - t2) / 1_000_000}ms nodes=${found.size}")
        return Summary(view.copy(imageBlock = imageBlock, edits = pendingEdits(windows, fields), panes = panes), all.map { it.second }, cut) to null
    }

    private val area = { w: RawWindow -> (w.bounds[2] - w.bounds[0]).toLong() * (w.bounds[3] - w.bounds[1]) }

    /** The two sides of a split screen: the one Airhand acts in, the other one and every window over it alone. */
    private class Split(val active: RawWindow, val other: RawWindow, val otherStack: List<RawWindow>, val focused: Boolean)

    /**
     * Two app windows side by side ([Panes.split]). The active side holds the focus, or lies under the focused window.
     * With no focus the front side is used, and [Split.focused] is false so its name is unknown. A focused window over
     * both sides, or over neither, is not a clean split: null, and the screen reads as before.
     */
    private fun splitSides(application: List<RawWindow>, width: Int, height: Int): Split? {
        val panes = application.filter { it.kind == "app" }
        if (panes.size != 2) return null
        val (i, j) = Panes.split(panes.map { it.bounds }, width, height) ?: return null
        val a = panes[i]
        val b = panes[j]
        val focus = application.firstOrNull { it.focused }
        val active = when {
            focus == null -> a
            focus === a || focus === b -> focus
            focus.overlaps(a) && !focus.overlaps(b) -> a
            focus.overlaps(b) && !focus.overlaps(a) -> b
            else -> return null
        }
        val other = if (active === a) b else a
        val stack = application.filter { w -> w === other || w !== active && w.overlaps(other) && !w.overlaps(active) }
        return Split(active, other, stack, focus != null)
    }

    /** Both sides for the planner: which app is where and which is active, and the other side's visible text. */
    private fun sides(split: Split, activeName: String, launchers: Map<String, AppNames.Entry>, appName: (String) -> String,
                      width: Int, height: Int): List<Pane> {
        fun thousandths(b: List<Int>) = listOf(b[0].coerceIn(0, width) * 1000 / width, b[1].coerceIn(0, height) * 1000 / height,
            b[2].coerceIn(0, width) * 1000 / width, b[3].coerceIn(0, height) * 1000 / height)
        val other = split.other
        // The other side's own title names it. Only another package may take the name from its events.
        val otherName = AppNames.titled(launchers, other.app, other.title) ?: if (other.app != split.active.app) appName(other.app) else "Other app"
        // A blocked app or one with a window still unread gives no words. A secret field gives none of its own ([collect]).
        val readable = other.root != null && !blockedWindow(other) && split.otherStack.all { it.root != null && !blockedWindow(it) }
        var apart = false
        val text = if (!readable) emptyList() else {
            // The frontmost window on that side is what a person sees there.
            val shown = split.otherStack.first()
            val found = mutableListOf<Pair<ScreenItem, RawNode>>()
            val cut = java.util.IdentityHashMap<RawNode, String>()
            collect(shown.root!!, width, height, found, cut, false, emptyMap())
            apart = OwnPages.apart(shown.app, found.map { it.first })
            Panes.text(found.map { it.first }.sortedWith(compareBy({ it.area.getOrElse(1) { 0 } }, { it.area.getOrElse(0) { 0 } })))
        }
        // In screen order: left before right, top before bottom.
        return listOf(
            Pane(split.active.app, activeName, Panes.side(split.active.bounds, other.bounds), true, thousandths(split.active.bounds)),
            Pane(other.app, otherName, Panes.side(other.bounds, split.active.bounds), false, thousandths(other.bounds), text, readable, apart)
        ).sortedBy { it.side == "right" || it.side == "bottom" }
    }

    /** An application window in front of the focused app has no tree yet, as during a launch. Read again once. */
    fun treelessInFront(windows: List<RawWindow>): Boolean {
        val application = windows.filter { it.kind == "app" || it.kind == "dialog" }
        val base = application.firstOrNull { it.focused && it.root != null } ?: application.firstOrNull { it.root != null } ?: return false
        return application.takeWhile { it !== base }.any { it.root == null }
    }

    private fun RawWindow.overlaps(other: RawWindow) =
        bounds[0] < other.bounds[2] && other.bounds[0] < bounds[2] &&
            bounds[1] < other.bounds[3] && other.bounds[1] < bounds[3]

    private val listRole = Regex("RecyclerView|ListView|GridView|LazyColumn|LazyRow|ViewPager")
    /** Its children are separate entries. A scrolling page with one child is only a page. */
    fun listing(n: RawNode) = listRole.containsMatchIn(n.role) || n.scrollable && n.children.count { it.visible } > 1

    /** Lines belong together when they stand in the same container. One that holds a single thing is only a wrapper. */
    private fun blocks(root: RawNode, all: List<Pair<ScreenItem, RawNode>>): Map<Int, Int> {
        val parents = java.util.IdentityHashMap<RawNode, RawNode>()
        for (node in walk(root)) for (child in node.children) parents[child] = node
        val numbers = java.util.IdentityHashMap<RawNode, Int>()
        val result = mutableMapOf<Int, Int>()
        all.forEachIndexed { i, (item, node) ->
            if (item.role != "text" || item.tappable) return@forEachIndexed
            var block = parents[node] ?: return@forEachIndexed
            // A row of a list ends the text, also when it holds a single line.
            if (listing(block)) return@forEachIndexed
            while (block.children.count { it.visible } == 1) {
                val outer = parents[block] ?: break
                if (listing(outer)) break
                block = outer
            }
            result[i + 1] = numbers.getOrPut(block) { numbers.size }
        }
        return result
    }

    // A scrolling page around the editor can hold the title too. Only mark separate lists.
    private fun listEntries(all: List<Pair<ScreenItem, RawNode>>): Map<Int, Int> {
        val entries = mutableMapOf<RawNode, Int>()
        all.forEachIndexed { i, (item, node) ->
            if (!item.scrollable || item.axis == "horizontal") return@forEachIndexed
            val children = walk(node).drop(1).toList()
            if (children.none { it.editable }) children.forEach { entries[it] = i + 1 }
        }
        return all.mapIndexedNotNull { i, (_, node) -> entries[node]?.let { i + 1 to it } }.toMap()
    }

    private val controls = setOf("button", "switch", "checkbox", "radio")
    private val entries = setOf("row", "text", "heading")

    /**
     * For a control inside a list entry or a tappable row: the index of that row, or of the entry's first row or text.
     * Two Reply buttons then say which message each answers, also when their labels and positions do not.
     */
    private fun owners(roots: List<RawNode>, all: List<Pair<ScreenItem, RawNode>>): Map<Int, Int> {
        val parents = java.util.IdentityHashMap<RawNode, RawNode>()
        for (root in roots) for (node in walk(root)) for (child in node.children) parents[child] = node
        val index = java.util.IdentityHashMap<RawNode, Int>()
        all.forEachIndexed { i, (_, node) -> index[node] = i }
        fun listed(node: RawNode): Boolean {
            var up = parents[node]
            while (up != null) { if (listRole.containsMatchIn(up.role)) return true; up = parents[up] }
            return false
        }
        fun inside(node: RawNode, entry: RawNode): Boolean {
            var up: RawNode? = node
            while (up != null) { if (up === entry) return true; up = parents[up] }
            return false
        }
        val result = mutableMapOf<Int, Int>()
        all.forEachIndexed { i, (item, node) ->
            if (!item.tappable || item.role !in controls) return@forEachIndexed
            var up = parents[node]
            while (up != null) {
                val held = index[up]
                if (held != null) {
                    // A row of a list, not a tappable dialog or card that holds its own buttons.
                    if (all[held].first.role == "row" && listed(up)) result[i] = held
                    return@forEachIndexed
                }
                val above = parents[up]
                // A real list only: a dialog's scrolling page with several parts is not a list of entries.
                if (above != null && listRole.containsMatchIn(above.role)) {
                    val lines = all.indices.filter { k -> k != i && all[k].first.role in entries && inside(all[k].second, up!!) }
                    val owner = lines.firstOrNull() ?: return@forEachIndexed
                    result[i] = owner
                    // Keep sibling rows (e.g. a selected number) with the same entry.
                    // Rows in another list entry must never supply this button's evidence.
                    if (all[owner].first.role == "row") {
                        for (line in lines.drop(1)) if (all[line].first.role == "row") result[line] = owner
                    }
                    return@forEachIndexed
                }
                up = above
            }
        }
        return result.mapValues { it.value + 1 }
    }

    internal fun blockedWindow(window: RawWindow): Boolean =
        BlockedScreens.app(window.app) || BlockedScreens.screen(window.title) || blockedPage(window.root!!)

    /** The page's own heading names a closed page: a line marked as a heading, or one that stands outside every list. What can be
     * pressed is a way to that page and not the page. What scrolls, or fills most of the page around other controls, is the page
     * itself, also when it takes a tap. [hidden]: also a heading that is scrolled out of sight. */
    internal fun blockedPage(root: RawNode, hidden: Boolean = false): Boolean {
        fun area(n: RawNode) = (n.bounds[2] - n.bounds[0]).toLong() * (n.bounds[3] - n.bounds[1])
        fun way(n: RawNode) = (n.clickable || n.longClickable) && !n.scrollable &&
            (area(n) * 10 < area(root) * 6 || walk(n).drop(1).none { it.clickable || it.longClickable || it.scrollable || it.field })
        fun closed(n: RawNode, listed: Boolean): Boolean {
            if (way(n)) return false
            if ((n.visible || hidden) && (!listed || n.heading) && (BlockedScreens.screen(n.text) || BlockedScreens.screen(n.desc))) return true
            val inside = listed || listing(n)
            return n.children.any { closed(it, inside) }
        }
        return closed(root, false)
    }

    fun walk(node: RawNode): Sequence<RawNode> = sequence {
        yield(node)
        for (child in node.children) yieldAll(walk(child))
    }

    private fun actionable(n: RawNode) = n.enabled && (n.clickable || n.longClickable || n.editable || n.scrollable || n.settable)

    private fun shownArea(n: RawNode, width: Int, height: Int): List<Int>? {
        val l = n.bounds[0].coerceIn(0, width); val t = n.bounds[1].coerceIn(0, height)
        val r = n.bounds[2].coerceIn(0, width); val b = n.bounds[3].coerceIn(0, height)
        if (!n.visible || r - l < 2 || b - t < 2) return null
        return listOf(l * 1000 / width, t * 1000 / height, r * 1000 / width, b * 1000 / height)
    }

    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()

    private val plainRoles = setOf("TextView", "Button", "ImageButton", "ImageView", "View",
        "LinearLayout", "FrameLayout", "RelativeLayout", "RecyclerView", "Switch", "CheckBox")

    private fun role(n: RawNode): String {
        val type = n.role
        return when {
            n.editable -> if (AgentGate.searchRole(type)) "search" else "field"
            type.contains("Switch") || type.contains("Toggle") -> "switch"
            type.contains("CheckBox") -> "checkbox"
            type.contains("RadioButton") -> "radio"
            type.contains("SeekBar") || type.contains("Slider") -> "slider"
            n.scrollable && !n.clickable -> "list"
            type.contains("Button") || type.contains("ImageView") && n.clickable -> "button"
            n.clickable || n.longClickable -> if (n.selected || type.contains("Tab")) "tab" else "row"
            n.heading -> "heading"
            type.contains("Image") -> "image"
            else -> "text"
        }
    }

    private fun words(n: RawNode) = if (n.silent) emptyList() else listOf(n.text, n.desc).map(::clean).filter { it.isNotEmpty() }

    /** Text a person reads on this node and on its plain children, stopping at other controls. */
    private fun label(n: RawNode, top: Boolean = true): List<String> {
        if (!n.visible || n.secret) return emptyList()
        if (!top && actionable(n)) return emptyList()
        // A list is named by itself, not by everything inside it.
        if (top && n.scrollable) return words(n)
        val own = if (n.silent) emptyList() else if (n.editable) listOf(n.desc) else listOf(n.text, n.desc)
        return own.map(::clean).filter { it.isNotEmpty() } + n.children.flatMap { label(it, false) }
    }

    /** This node and what is inside it, without entering a secret field. */
    private fun open(node: RawNode): Sequence<RawNode> = sequence {
        if (node.secret) return@sequence
        yield(node)
        for (child in node.children) yieldAll(open(child))
    }

    /** A label drawn inside a field, such as an outlined field's floating title. */
    private fun fieldLabel(n: RawNode): String =
        open(n).drop(1).filter { it.visible && !it.editable && !it.silent }.map { clean(it.text.ifEmpty { it.desc }) }
            .firstOrNull { label -> label.any { it.isLetter() } }.orEmpty()

    /** Drops a part that repeats or contains an earlier one, such as a description that restates the text. */
    private fun merge(parts: List<String>): List<String> {
        val kept = mutableListOf<String>()
        for (p in parts) if (kept.none { it.contains(p, true) || p.contains(it, true) }) kept += p
        return kept
    }

    private fun state(n: RawNode): RawNode? =
        if (n.checkable) n else n.children.firstNotNullOfOrNull { if (!actionable(it)) state(it) else null }

    private fun collect(n: RawNode, width: Int, height: Int, out: MutableList<Pair<ScreenItem, RawNode>>,
                        cut: MutableMap<RawNode, String>, popup: Boolean, alarms: Map<RawNode, String>,
                        covered: Boolean = false) {
        // Some wrappers report themselves hidden while their children are on screen. Keep looking inside.
        if (!n.visible) { for (child in n.children) collect(child, width, height, out, cut, popup, alarms, covered); return }
        val area = shownArea(n, width, height)
        // Only a marker of a secret field is kept: that it is there and what it can do. Never its label, hint or text.
        if (n.secret) {
            if (area != null) out += ScreenItem(ref = 0, role = role(n), id = n.id.take(60), secret = true,
                tappable = n.clickable || n.longClickable, editable = n.editable, enabled = n.enabled, area = area) to n
            return
        }
        val acts = actionable(n)
        if (area != null && acts) {
            val parts = label(n)
            val words = merge(alarms[n]?.let { parts + it } ?: parts)
            val label = words.joinToString(" · ")
            val role = role(n)
            val text = label.take(room(role))
            if (!n.editable && label.length > text.length) cut[n] = label
            val checkable = state(n)
            val hint = if (!n.editable) "" else clean((if (n.silent) "" else n.hint.ifEmpty { n.desc }).ifEmpty { fieldLabel(n) }).take(MAX_LABEL)
            // An empty field reports its hint as text.
            val full = if (!n.editable || n.silent || n.showingHint || n.text == hint) "" else n.text
            // Field text is kept long enough to review a message before it is sent, and marked when cut.
            val value = full.take(MAX_FIELD)
            if (full.length > MAX_FIELD) cut[n] = full
            // A selected chip can be reported as a tab. Keep the full control metadata
            // for local review even when its displayed label or resource name is short.
            val action = if (n.editable || n.role in plainRoles) null else AgentGate.actionName(n.role)
            val ownHint = if (n.silent || n.editable) "" else clean(n.hint)
            val localHint = if (action == null) ownHint else "$action $ownHint".trimEnd()
            val row = when {
                n.editable -> if (n.id.length > 60) RowInfo(value, hint, n.id, popup) else null
                role == "row" || label.length > MAX_LABEL || localHint.isNotEmpty() || n.id.length > 60 ->
                    RowInfo(parts.distinct().joinToString(" · "), localHint, n.id, popup)
                        .takeIf { popup || parts.size > 1 || it.text != text || it.hint.isNotEmpty() || it.id.length > 60 }
                else -> null
            }
            // Keep a bare action icon if its resource name identifies what a tap would do.
            if (text.isNotEmpty() || n.editable || n.scrollable || n.settable || action != null ||
                n.id.isNotEmpty() && AgentGate.actionName(n.id) != null) out += ScreenItem(
                ref = 0, role = role, rowInfo = row, text = if (n.editable) value else text, hint = hint,
                value = if (n.silent) "" else n.value, settable = n.settable,
                descriptionLabel = !n.editable && n.desc.isNotEmpty() && n.desc == text,
                id = n.id.take(60), viewId = if (n.editable) n.viewId.take(100) else "", truncated = full.length > MAX_FIELD,
                tappable = n.clickable || n.longClickable, editable = n.editable, scrollable = n.scrollable,
                // Only a list that offers no scroll action in any direction, with every entry whole, shows all it holds.
                more = n.scrollable && (n.scrollActions?.isEmpty() != true || clipsEntries(n, width, height)),
                checked = checkable?.checked?.takeIf { checkable.checkable }, selected = n.selected,
                enabled = n.enabled, area = area, held = n.longClickable && !n.clickable,
                // A tab pager or carousel is not the feed: the planner is told which lists move sideways.
                axis = if (Scrolling.axis(n) == Axis.HORIZONTAL) "horizontal" else ""
            ) to n
        } else if (area != null && !covered) {
            val parts = words(n)
            val text = merge(alarms[n]?.let { parts + it } ?: parts).joinToString(" · ")
            val role = role(n)
            if (text.length > room(role)) cut[n] = text
            if (text.isNotEmpty()) out += ScreenItem(ref = 0, role = role, text = text.take(room(role)), id = n.id.take(60), value = n.value,
                checked = n.checked.takeIf { n.checkable }, selected = n.selected, enabled = n.enabled, area = area) to n
        }
        // Plain text under a control is already in its label. Controls inside it still get their own item.
        for (child in n.children) collect(child, width, height, out, cut, popup, alarms, covered || (acts && !n.scrollable))
    }

    /** An entry of a scrolling list runs past the list's visible edge, or lies beyond it. */
    private fun clipsEntries(n: RawNode, width: Int, height: Int): Boolean {
        if (n.bounds.size != 4) return false
        val left = maxOf(n.bounds[0], 0); val top = maxOf(n.bounds[1], 0)
        val right = minOf(n.bounds[2], width); val bottom = minOf(n.bounds[3], height)
        return n.children.any { c -> c.visible && c.bounds.size == 4 && c.bounds[3] > c.bounds[1] &&
            (c.bounds[1] < top || c.bounds[3] > bottom || c.bounds[0] < left || c.bounds[2] > right) }
    }

    /** The same controls lie under a point (thousandths) on both looks, so a touch by position lands as chosen. */
    fun sameUnder(old: ScreenView, fresh: ScreenView, x: Int, y: Int,
                  /** The picture around the spot is compared too and decides when nothing is listed there ([SpotCheck]). */
                  pictured: Boolean = false): Boolean {
        fun under(view: ScreenView) = view.items.filter { it.area.size == 4 &&
            x in it.area[0]..it.area[2] && y in it.area[1]..it.area[3] }
            .map { listOf(it.role, it.text, it.hint, it.tappable, it.editable, it.checked, it.area, it.id, it.rowInfo) }
        val before = under(old)
        // A panel that came or went over the spot changes what the finger meets. Elsewhere it changes nothing.
        val spot = listOf(x, y, x, y)
        if (PassingPanel.covers(old, spot) != PassingPanel.covers(fresh, spot)) return false
        // With nothing listed under the spot and no picture of it, only the rest of the page can tell that it is still the same place.
        return before == under(fresh) && (pictured || before.isNotEmpty() || AgentExecutor.sameScreen(page(old), page(fresh)))
    }

    /** The app's own page, without the controls of a passing panel over it. */
    fun page(view: ScreenView) = if (view.items.none { it.passing }) view else view.copy(items = view.items.filterNot { it.passing })

    fun hidesImage(summary: Summary): Boolean = summary.view.captureBlock != null

    /** What a control is, whatever it shows now: never another field, nor the same one once it holds a secret. */
    private fun sameControl(old: ScreenItem, now: ScreenItem) = now.samsungPicker == old.samsungPicker && now.role == old.role &&
        now.hint == old.hint && now.id == old.id && now.secret == old.secret

    /** All that [match] compares. Two items can be alike, as a pager and the one page it shows. */
    fun same(old: ScreenItem, now: ScreenItem) = sameControl(old, now) && now.text == old.text && now.checked == old.checked && now.rowInfo == old.rowInfo &&
        now.area.zip(old.area).all { (a, b) -> kotlin.math.abs(a - b) <= 3 }

    /** The same control on a fresh look: same role, label, state and place. Null when it moved or changed. */
    fun match(old: ScreenItem, fresh: ScreenView): ScreenItem? =
        fresh.items.singleOrNull { same(old, it) }
            ?: fresh.items.singleOrNull { sameControl(old, it) && it.editable && old.editable &&
                it.area.zip(old.area).all { (a, b) -> kotlin.math.abs(a - b) <= 3 } }

    /** [act] would put its text in the place of words that came into the field after the planner saw it, as while the owner goes on
     * writing. A text that goes on from those words, or takes the place of the app's own, takes nothing from anybody. */
    fun overwrites(old: ScreenItem, now: ScreenItem, act: Act): Boolean = now.text.isNotEmpty() && now.text != old.text && !now.airhandText &&
        (act is Act.Type && !act.text.startsWith(now.text) || act is Act.Paste && act.where == Act.Paste.Where.ALL)

    /**
     * For ordinary steps only: the same control after a layout shift, such as a toolbar collapsing or a list
     * growing. It must be the only item with the same role, label, hint and id, of a similar size, and close
     * to where it was. Final actions use [match] alone.
     */
    fun shifted(old: ScreenItem, fresh: ScreenView): ScreenItem? = match(old, fresh) ?: run {
        if (old.area.size != 4 || old.text.isBlank() && old.id.isNullOrBlank()) return null
        // Without a label, a matching id may belong to the same icon in the next row: follow it only in place.
        val unlabeled = old.text.isBlank()
        val same = fresh.items.filter { sameControl(old, it) && it.text == old.text && it.checked == old.checked && it.rowInfo == old.rowInfo }
        val now = same.singleOrNull() ?: return null
        if (now.area.size != 4) return null
        fun size(a: List<Int>) = (a[2] - a[0]) to (a[3] - a[1])
        val (w0, h0) = size(old.area); val (w1, h1) = size(now.area)
        val similar = kotlin.math.abs(w1 - w0) <= maxOf(20, w0 / 4) && kotlin.math.abs(h1 - h0) <= maxOf(20, h0 / 4)
        val dx = (now.area[0] + now.area[2] - old.area[0] - old.area[2]) / 2
        val dy = (now.area[1] + now.area[3] - old.area[1] - old.area[3]) / 2
        // A control that grew or shrank in place, such as a list widening when a side pane closes: each box
        // still holds the other's centre, so the touch lands on what was chosen.
        fun holds(a: List<Int>, x: Int, y: Int) = x in a[0]..a[2] && y in a[1]..a[3]
        val inPlace = holds(now.area, (old.area[0] + old.area[2]) / 2, (old.area[1] + old.area[3]) / 2) &&
            holds(old.area, (now.area[0] + now.area[2]) / 2, (now.area[1] + now.area[3]) / 2)
        now.takeIf { inPlace || !unlabeled && similar && kotlin.math.abs(dx) <= SHIFT && kotlin.math.abs(dy) <= SHIFT }
    }

    /** How far an ordinary step's control may have moved, in thousandths of the screen. */
    const val SHIFT = 120

    /** A short fingerprint to tell whether an action changed what is on the screen. */
    fun signature(view: ScreenView): String = view.app + view.dialog + view.keyboard +
        view.items.joinToString("\n") { "${it.role}|${it.text}|${it.checked}|${it.selected}|${it.area}" +
            // A slider without a name, such as a player's position, may move on its own: it does not keep a page from settling.
            if (it.value.isEmpty() || it.settable && it.text.isEmpty()) "" else "|" + it.value }
}
