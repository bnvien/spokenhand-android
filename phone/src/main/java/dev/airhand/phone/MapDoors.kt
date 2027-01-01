package dev.airhand.phone

/**
 * What the phone itself decides while it maps an app, from Android's own description of the page and never from a model or from words
 * on it: whether the page may be used at all, and which of its controls only show another page. Everything else is never touched.
 */
internal class MapSight(val windows: List<RawWindow>, val width: Int, val height: Int) {
    enum class State {
        READY,
        /** A menu or a sheet of the app itself stands in front. It is read, and nothing on it is pressed. */
        PANEL,
        /** Another app, two apps side by side, or nothing that can be read. */
        OUTSIDE,
        /** Somebody else's window stands in front, such as Android's question for a permission. Only Back. */
        QUESTION,
        /** For a password or a code. */
        PRIVATE,
        /** Asks for an e-mail address, a number or a name, as where one signs in, orders or pays. Only Back. */
        ASKS,
        /** Has a field that is no search box, as where one signs in, writes, orders or pays. It is read, and nothing on it is pressed. */
        FORM,
        /** Is about paying. Only Back. */
        PAYS,
        /** A field holds something the owner has written. */
        FILLED
    }

    private val pages = windows.filter { it.kind == "app" }
    private val front = windows.firstOrNull { it.kind == "dialog" && !it.passing }
    /** While a menu is open Android may list its window alone. It does not fill the screen, as a page does. */
    private val small = pages.singleOrNull()?.bounds?.let { b -> (b[2] - b[0]).toLong() * (b[3] - b[1]) }?.let { it in 1 until width.toLong() * height * 6 / 10 } == true
    /** What is read: the app's own menu or sheet, if one is open, and else the page. */
    val root: RawNode? get() = pages.singleOrNull()?.let { page -> if (front != null && front.app == page.app) front.root else page.root }

    /** Whose window stands in front. Null: nobody's, or two apps side by side. */
    val over: String? get() = pages.singleOrNull()?.let { (front ?: it).app }?.ifEmpty { null }

    /**
     * [texts]: the app's own, which some fields show as if they were typed. [ours]: what this run itself searched for.
     * [example]: the page of the example product. There a word about paying further down does not close it, as in "Payment: Secure transaction" among
     * what a shop says about each product. Its own title and fields still do, and so does a heading on every other page.
     */
    fun state(app: String, texts: Set<String>, ours: String, example: Boolean = false): State {
        val page = pages.singleOrNull() ?: return State.OUTSIDE
        if (page.app in HiddenWindow.promptApps && page.app != app) return State.QUESTION
        if (front != null && (front.app != page.app || front.root == null)) return State.QUESTION
        if (page.app != app || page.root == null) return State.OUTSIDE
        val root = checkNotNull(root)
        if (ScreenReader.blockedWindow(page) || page.root.holdsSecret || root.holdsSecret || page.inputUnread) return State.PRIVATE
        val all = ScreenReader.walk(root).filter { it.visible }.toList()
        if (all.any { it.asks }) return State.ASKS
        if (PaymentContext.paymentTitle(page.title) || all.any { it.field && PaymentContext.paymentId(it.id) } || (if (example) titles(root) else all.filter { it.heading }).any { PaymentContext.paymentTitle(it.text.ifEmpty { it.desc }) }) return State.PAYS
        val filled = ScreenReader.walk(root).any { it.visible && it.field && !it.showingHint && AppOwnWords.plain(it.text).let { said ->
            said.isNotEmpty() && said != AppOwnWords.plain(it.hint) && said !in texts && !said.equals(ours, ignoreCase = true) } }
        return if (filled) State.FILLED else if (front != null || small) State.PANEL else if (all.any { it.field && !search(it) }) State.FORM else State.READY
    }

    /** What a page calls itself: its first heading, also when it was scrolled out of sight, and the words in the bar above its list. */
    private fun titles(root: RawNode): List<RawNode> {
        val out = listOfNotNull(ScreenReader.walk(root).firstOrNull { it.heading && it.text.ifEmpty { it.desc }.isNotBlank() }).toMutableList()
        fun bar(n: RawNode) {
            if (n.scrollable || n.clickable || n.field) return
            if (n.visible && n.bounds.size == 4 && (n.bounds[1] + n.bounds[3]) / 2 <= height / 10) out += n
            n.children.forEach(::bar)
        }
        bar(root)
        return out
    }

    /** By its class, its hint or what the app's makers call it. In doubt it is none. */
    private fun search(n: RawNode) = n.web == "searchBox" || AgentGate.searchField(ScreenItem(1, if (AgentGate.searchRole(n.role)) "search" else "field", hint = n.hint.ifEmpty { n.desc.ifEmpty { n.text } }, id = n.id, editable = true))

    /** How many fields the page has, and how many of them are no search. */
    fun fields() = root?.let { r -> ScreenReader.walk(r).filter { it.visible && it.field }.toList() }.orEmpty().let { all -> all.size to all.count { !search(it) } }
    /** The fields that are no search, by what the app's makers call them. Never by their hint, which can be another one each time. */
    fun others() = root?.let { r -> ScreenReader.walk(r).filter { it.visible && it.field && !search(it) }.map { it.role + " " + it.id }.toList() }.orEmpty()
    /** Something on it is still coming or could not be read, so what is missing says nothing. A bar that shows how far it is belongs to the page. */
    fun comes() = root?.let { r -> r.holdsUnread || ScreenReader.walk(r).any { it.visible && it.role.contains("ProgressBar") && it.value.isEmpty() } } != false
    /** A message, a note, a text or a file is open: the page has a field to write in, or a large part of it is running text that nobody presses. */
    fun writes(): Boolean {
        var text = 0L
        fun look(n: RawNode) {
            if (MapLabels.acts(n)) return
            if (n.visible && n.children.isEmpty() && n.bounds.size == 4 && maxOf(n.text.length, n.desc.length) > AppOwnWords.LONGEST) text += (n.bounds[2] - n.bounds[0]).toLong() * (n.bounds[3] - n.bounds[1])
            n.children.forEach(::look)
        }
        root?.let(::look)
        return others().isNotEmpty() || text * 4 >= width.toLong() * height
    }
    /** The controls outside everything that scrolls, as in the bars of a page: they stay while what it holds changes. Without its [tabs], which other pages have as well. */
    fun frame(tabs: List<RawNode>): Set<String> {
        val out = LinkedHashSet<String>()
        fun look(n: RawNode) {
            if (n.scrollable || !n.visible || tabs.any { it === n }) return
            if ((n.clickable || n.longClickable || n.checkable) && !n.field) out += listOf(n.role, n.id, MapLabels.name(n).filterNot(Char::isDigit).trim()).joinToString(" ")
            n.children.forEach(::look)
        }
        root?.let(::look)
        return out
    }
    /** What stands there, for telling whether a page still moves or is another one. */
    fun sign(): Int = root?.let { r -> ScreenReader.walk(r).filter { it.visible }.map { Triple(it.role, it.text.ifEmpty { it.desc }, it.bounds) }.toList().hashCode() } ?: 0
    fun web() = root?.let { r -> ScreenReader.walk(r).any { it.visible && (it.role.contains("WebView") || it.web.isNotEmpty()) } } == true
    /** Something stands on it. Of a whole page the bars at its top and bottom do not count: they are there while the rest is still loading. */
    fun full() = root?.let { r ->
        val middle = if (front != null || small) 0..height else height / 5..height * 17 / 20
        ScreenReader.walk(r).count { it.visible && (it.text.isNotEmpty() || it.desc.isNotEmpty()) && it.bounds.size == 4 && (it.bounds[1] + it.bounds[3]) / 2 in middle } >= 3
    } == true
}

internal object MapDoors {
    /** [sure]: the app calls it a tab, in the words Android has for that. Else only the form of its row does, as it can of a toolbar. The app can say so of any button, so
     * that alone is no leave to press it. [free]: another one of its row is selected too, as with real tabs, and it may be pressed without a question: see [MapWalk]. */
    class Tab(val node: RawNode, val label: String, val selected: Boolean, val sure: Boolean, val free: Boolean)

    /** Android's own word for a tab, in the class of the control. */
    private val tabClass = Regex("(?:^|[.$])Tab(?:View)?$")

    /**
     * The tabs of a page. Either the app calls each of them one, or their form speaks for it: like controls side by side, exactly
     * one of them selected and none that can be ticked, along the top or bottom edge of the window, over most of its width and outside every
     * list. Reactions, a rating, a poll or a setting such as Light, Dark and Auto stand elsewhere. In doubt it is none.
     * [words]: what the phone's language calls a tab.
     */
    fun tabs(sight: MapSight, words: Set<String>): List<Tab> {
        val root = sight.root ?: return emptyList()
        val out = mutableListOf<Tab>()
        fun look(parent: RawNode, listed: Boolean) {
            // A strip of tabs may itself move sideways. One in a list that moves up and down is an entry.
            val inside = listed || parent.scrollable && Scrolling.axis(parent) != Axis.HORIZONTAL
            if (!inside) {
                val row = parent.children.filter { usable(it) }
                val called = row.filter { tabClass.containsMatchIn(it.role) || it.called.isNotEmpty() && words.any { w -> w.equals(it.called, ignoreCase = true) } }
                val sure = called.size >= 2 && called.count { it.selected } <= 1
                val strip = if (sure) called else if (edge(row, sight) && !parent.scrollable) row else emptyList()
                strip.mapNotNullTo(out) { node -> MapLabels.tab(MapLabels.name(node), words).takeIf { it.isNotEmpty() }?.let { Tab(node, it, node.selected, sure, free = sure && strip.any { one -> one !== node && one.selected }) } }
            }
            for (child in parent.children) look(child, inside)
        }
        look(root, false)
        // Two of one name cannot be told apart.
        return out.filter { tab -> out.count { it.label == tab.label } == 1 }
    }

    private fun usable(n: RawNode) = n.visible && n.enabled && (n.clickable || n.selected) && !n.field && !n.scrollable && !n.mayHoldSecret &&
        ScreenReader.walk(n).none { it.checkable || it.field || it.settable || it !== n && it.clickable }

    private fun edge(row: List<RawNode>, sight: MapSight): Boolean {
        if (row.size !in 3..7 || row.count { it.selected } != 1 || row.map { it.role }.toSet().size != 1 || row.any { it.bounds.size != 4 }) return false
        val left = row.minOf { it.bounds[0] }; val right = row.maxOf { it.bounds[2] }
        val top = row.minOf { it.bounds[1] }; val bottom = row.maxOf { it.bounds[3] }
        val level = row.all { it.bounds[1] - top <= sight.height / 100 && bottom - it.bounds[3] <= sight.height / 100 }
        val apart = row.sortedBy { it.bounds[0] }.zipWithNext().all { (a, b) -> a.bounds[2] <= b.bounds[0] + 2 }
        return level && apart && (right - left) * 10L >= sight.width * 8L && (bottom - top) * 100L <= sight.height * 15L &&
            (bottom * 100L >= sight.height * 93L || top * 100L <= sight.height * 12L)
    }

    private val wheel = Regex("Picker|SeekBar|Slider|Spinner|Pager|Wheel")

    /** The one list that may be moved: the page's own, which goes up and down. Never a wheel or slider, whose place is a value. */
    fun list(sight: MapSight): RawNode? = sight.root?.let { root ->
        ScreenReader.walk(root).filter { it.visible && it.enabled && it.scrollable && !it.settable && !it.mayHoldSecret && it.bounds.size == 4 && !wheel.containsMatchIn(it.role) &&
            // A web page says that it can go down, and nothing of its rows.
            (Scrolling.axis(it) == Axis.VERTICAL || it.role == "WebView" && it.scrollActions.orEmpty().any { way -> way == "down" || way == "forward" } && "right" !in it.scrollActions.orEmpty()) && (it.bounds[3] - it.bounds[1]) * 10L >= sight.height * 4L }
            .maxByOrNull { (it.bounds[2] - it.bounds[0]).toLong() * (it.bounds[3] - it.bounds[1]) }
    }
}

/** A name on a page that may stand in a map. [kind] says what carries it. */
internal data class MapLabel(val text: String, val kind: Kind, val below: Boolean = false, /** The list it stands in: see [MapLists]. */ val list: String? = null, /** It may be somebody's, and leaves the page in no way. */ val held: Boolean = false) {
    /** TITLE stands on nothing that can be used: it only helps to name the page. */
    enum class Kind { FIELD, SWITCH, TAB, BUTTON, ENTRY, TITLE }
    override fun toString() = "MapLabel($kind)"
}

/**
 * [built]: whether a text stands in the program of an app that keeps none where Android does ([AppOwnWords.built]).
 *
 * Which names may leave the page. Decided on the phone before a model sees any: a map holds what the app says to everybody, never what
 * it holds about its owner. A name passes if the app was built with that very text ([AppOwnWords]). A web page within an app has no such
 * texts; there it passes only on a button, a tab or a field, and only if nothing about it looks like somebody's. A button of an app with [built] has to
 * pass the same, and its name has to stand in the program.
 *
 * An app can have been built with the very word that somebody calls a note, such as "Family" or "Taxes". So a word of somebody's name passes only
 * on a tab or on a button with an id that the app made, and a list passes only as a whole: see [MapLists].
 */
internal class MapLabels(private val texts: Set<String>, private val known: Set<String>, private val tabWords: Set<String>, private val built: ((String) -> Boolean)? = null,
                         /** For what use teaches: only what is fixed in the app itself, and nothing of a web page, of a filled field or of the tabs of something that is open. */
                         private val fixed: Boolean = false) {
    /** [example]: the page of one product, conversation or post. There a button that its makers gave no id may be called after somebody, such as who sells it. */
    fun of(sight: MapSight, below: Boolean, example: Boolean = false) = read(sight, below, example).let { (all, lists) -> all.filter { !it.held && (it.list == null || lists.getValue(it.list).own) } }

    /** With those that may not leave the page, for looking whether it is the same one, and what its lists hold. [opened]: what led here is somebody's, such as a note. */
    fun read(sight: MapSight, below: Boolean, example: Boolean = false, opened: Boolean = example): Pair<List<MapLabel>, Map<String, MapLists.Entries>> {
        val root = sight.root ?: return emptyList<MapLabel>() to emptyMap()
        val tabs = MapDoors.tabs(sight, tabWords).associateBy { it.node }
        val entries = entries(root)
        val lists = MapLists(root, tabs.keys) { fits(it) && (it in texts || built(it)) }
        val open = opened || sight.writes()
        // The app itself gave it this name: Android sets the app's own before it, which a web page or a list drawn from data cannot do for one of its things alone.
        val made = ScreenReader.walk(root).map { it.viewId }.filter { it.startsWith("${sight.over}:id/") }.groupingBy { it }.eachCount().filterValues { it == 1 }.keys
        val out = LinkedHashMap<String, MapLabel>()
        fun add(node: RawNode, list: String?) {
            val control = node.clickable || node.longClickable || node.checkable || node.field || node in tabs
            val name = name(node).let { if (node in tabs) tabs.getValue(node).label else it }.ifEmpty { return }
            val kind = when {
                node in tabs -> MapLabel.Kind.TAB
                node.field -> MapLabel.Kind.FIELD
                node.checkable -> MapLabel.Kind.SWITCH
                !control -> MapLabel.Kind.TITLE
                button(node) -> MapLabel.Kind.BUTTON
                else -> MapLabel.Kind.ENTRY
            }
            // Everything an app shows by itself and was not built with came from somewhere: a search somebody made, a brand, a name.
            if (fixed && (node.web.isNotEmpty() || node.filled || kind == MapLabel.Kind.TAB && open)) return
            val text = if (fits(name) && (name in texts || fixed && (kind == MapLabel.Kind.BUTTON || kind == MapLabel.Kind.TAB) && built?.invoke(name) == true && foreign(name, kind).isNotEmpty())) name else if (fixed) return else if (node.web.isEmpty() && kind != MapLabel.Kind.TAB && !(kind == MapLabel.Kind.BUTTON && built(name)) || example && kind == MapLabel.Kind.BUTTON && node.id.isEmpty()) return else foreign(name, kind).takeIf { it.isNotEmpty() && node !in entries } ?: return
            val somebody = kind != MapLabel.Kind.TAB && !(kind == MapLabel.Kind.BUTTON && list == null && node.viewId in made) && MapLabels.words(listOf(text)).any { it in known }
            val label = MapLabel(text, kind, below, list, held = somebody || open && (list != null || kind == MapLabel.Kind.TITLE || kind == MapLabel.Kind.ENTRY))
            val old = out[text]
            // The same word can stand in a list and be the app's own elsewhere on the page.
            if (old == null || (old.held || old.list != null) && !label.held && label.list == null || old.kind == MapLabel.Kind.TITLE && (old.held || !label.held)) out[text] = label
        }
        fun walk(node: RawNode, held: Boolean, list: String?) {
            if (node.secret) return
            val now = list ?: lists.of[node]
            if (node.visible && !node.silent && !node.scrollable && (!held || acts(node))) add(node, now)
            // What stands on a control is that control's name.
            for (child in node.children) walk(child, held || acts(node), now)
        }
        walk(root, false, null)
        return out.values.toList() to lists.all
    }

    /** The same for what use teaches. */
    fun fixed() = MapLabels(texts, known, tabWords, built, fixed = true)

    /** The app was built with this very text. For what a run may press: what may stand in a map is asked of [of]. */
    fun own(name: String) = fits(name) && name in texts

    /** Whether this name of a button may stand in a map. */
    fun passes(name: String, web: Boolean) = fits(name) && (name in texts || (web || built(name)) && foreign(name, MapLabel.Kind.BUTTON).isNotEmpty())
    private fun built(name: String) = built != null && foreign(name, MapLabel.Kind.BUTTON).let { it.isNotEmpty() && built.invoke(it) }

    /** Not in the app's texts: only a button, tab or field, short, of plain words, and nothing that the phone knows of its owner. */
    private fun foreign(name: String, kind: MapLabel.Kind): String {
        if (kind != MapLabel.Kind.BUTTON && kind != MapLabel.Kind.TAB && kind != MapLabel.Kind.FIELD) return ""
        // A page may say behind a comma how the control stands now, such as "unselected".
        val text = name.substringBefore(", ").substringBefore(". ").trim()
        val words = text.split(' ')
        return if (words.size > 5 || text.length > 40 || !fits(text) || !plain.matches(text) || words.any { word(it) in known }) "" else text
    }

    companion object {
        private val plain = Regex("[\\p{L}\\p{M} &'’.,!?…()+-]*\\p{L}[\\p{L}\\p{M} &'’.,!?…()+-]*")
        private fun fits(name: String) = name.length <= AppOwnWords.LONGEST && name.none { it in "“”{}\n" || LocalDraft.unsafeCharacter(it) } && name.any(Char::isLetter)
        /** What stays the same of a tab's name: "Cart" of "Cart 2 items Tab 3 of 4". The phone finds whole words within a longer name. */
        fun tab(name: String, words: Set<String>) = name.split(' ').takeWhile { one -> one.none(Char::isDigit) && words.none { it.equals(one, ignoreCase = true) } }.joinToString(" ").trimEnd(',', '.', ':', '·', ' ')
        /** Words a person could read, and not the address of a link or a file, which a web page gives when it has none. */
        fun readable(name: String) = name.any(Char::isLetter) && name.split(' ').any { w -> w.count(Char::isLetter) >= 2 && w.none { it in "=/_&?%" } }
        fun word(raw: String) = raw.lowercase().trim { !it.isLetterOrDigit() }.removeSuffix("'s").removeSuffix("’s")
        /** Every word of somebody's name, as a set to look in. */
        fun words(names: Collection<String>) = names.flatMap { it.split(Regex("[\\s\\p{Z},.@_-]+")) }.map(::word).filter { it.length >= 2 }.toSet()

        fun acts(n: RawNode) = n.clickable || n.longClickable || n.checkable || n.field
        fun button(n: RawNode) = n.role.contains("Button") || n.web == "button"

        /** What a control is called: by itself, or by the first words on it. Of a field never what stands in it, unless that is the app's own hint. */
        fun name(n: RawNode): String {
            if (n.mayHoldSecret) return ""
            // A field can repeat in its description what somebody typed into it.
            if (n.field) return listOf(n.hint, n.desc.takeIf { !n.filled || AppOwnWords.plain(it) != AppOwnWords.plain(n.text) }.orEmpty(), if (n.showingHint) n.text else "").map(AppOwnWords::plain).firstOrNull { it.isNotEmpty() }.orEmpty()
            listOf(n.text, n.desc).map(AppOwnWords::plain).firstOrNull { it.isNotEmpty() }?.let { return it }
            if (!acts(n) && !n.selected) return ""
            return n.children.asSequence().filter { it.visible && !it.clickable && !it.field }.map(::name).firstOrNull { it.isNotEmpty() }.orEmpty()
                .ifEmpty { n.children.asSequence().filter { it.visible && !it.clickable && !it.field }.flatMap { ScreenReader.walk(it) }.filter { it.visible && !it.clickable && !it.field && !it.silent }
                    .map { AppOwnWords.plain(it.text.ifEmpty { it.desc }) }.firstOrNull { it.isNotEmpty() }.orEmpty() }
        }

        /** Controls that belong to what a list holds: several with one id and different words, or one whose id is a number from a database. */
        private fun entries(root: RawNode): Set<RawNode> {
            val all = mutableListOf<Pair<RawNode, RawNode>>()
            fun walk(n: RawNode, list: RawNode?) {
                val now = if (n.scrollable || n.role == "WebView") n else list
                if (now != null && acts(n) && n.id.isNotEmpty()) all += now to n
                for (c in n.children) walk(c, now)
            }
            walk(root, null)
            val kin = all.groupBy { (list, n) -> System.identityHashCode(list) to n.id }.values.filter { same -> same.map { name(it.second) }.distinct().size > 1 }.flatten().map { it.second }
            return java.util.Collections.newSetFromMap(java.util.IdentityHashMap<RawNode, Boolean>()).apply {
                addAll(kin)
                all.mapTo(this) { it.second }.retainAll { n -> n in kin || n.id.count(Char::isDigit) >= 5 }
            }
        }
    }
}

/**
 * The lists of a page, by its structure alone. What an app keeps for somebody stands in a list, such as their notes, and any of them can be called by a word
 * that the app was built with. So one name says nothing, but the list does: a menu holds the app's own words alone. If more than one in ten of its entries
 * are called otherwise, nothing in it may leave the page. An entry goes by the first words on it, for a menu often says below them how something stands now.
 */
internal class MapLists(root: RawNode, private val tabs: Set<RawNode>, private val ours: (String) -> Boolean) {
    /** Of one look each entry by itself, also where two are called the same. Of several looks each name once, for the same rows can be on all of them. */
    class Entries(val names: List<String>, val foreign: List<String>) {
        val own get() = foreign.size * 10 <= names.size
        operator fun plus(more: Entries?) = if (more == null) this else Entries((names + more.names).distinct(), (foreign + more.foreign).distinct())
        override fun toString() = "Entries(${foreign.size} of ${names.size})"
    }
    /** Each entry, and the list it belongs to. All that stands in it belongs there too. */
    val of = java.util.IdentityHashMap<RawNode, String>()
    val all = LinkedHashMap<String, Entries>()

    init { look(root) }

    /** True: [n] holds a list whose entries are pressed. So it is a part of the page and no entry itself. */
    private fun look(n: RawNode): Boolean {
        val holds = n.children.filter { it.visible }.associateWithTo(java.util.IdentityHashMap()) { look(it) }
        val list = list(n)
        val rows = n.children.filter { it.visible && it !in tabs && !it.scrollable && first(it).isNotEmpty() && (MapLabels.acts(thing(it)) || holds[it] != true) }
            .filter { if (list) !page(it, n) else MapLabels.acts(thing(it)) && !MapLabels.button(thing(it)) && !thing(it).field }
        // Anywhere else than in a list of Android's or a web page's own, entries are those of one kind.
        val groups = if (list) listOf(rows) else rows.groupBy { listOf(it.role, it.web, it.id) }.values.filter { it.size > 1 }
        for (group in groups) if (group.isNotEmpty()) {
            val key = listOf(n.role, n.id, n.web, n.bounds[0], n.bounds[2], if (list) "" else group.first().role + group.first().id).joinToString(" ")
            val names = group.map(::first)
            all[key] = Entries(names + all[key]?.names.orEmpty(), names.filterNot(ours) + all[key]?.foreign.orEmpty())
            group.forEach { of[it] = key }
        }
        return holds.values.any { it } || rows.any { !MapLabels.button(thing(it)) && MapLabels.acts(thing(it)) } && groups.isNotEmpty()
    }

    private fun list(n: RawNode) = n.role != "WebView" && !n.role.contains("Pager") && (n.collection != null || n.web == "list" || kinds.any { it in n.role })
    /** It fills the list, as a page does that is moved sideways. */
    private fun page(it: RawNode, n: RawNode) = (it.bounds[3] - it.bounds[1]) * 4 >= (n.bounds[3] - n.bounds[1]) * 3 && (it.bounds[2] - it.bounds[0]) * 4 >= (n.bounds[2] - n.bounds[0]) * 3
    /** Below wrappers that hold nothing else. */
    private fun thing(n: RawNode): RawNode = if (MapLabels.acts(n)) n else n.children.singleOrNull { it.visible }?.let(::thing) ?: n
    private fun first(n: RawNode): String = thing(n).let { one -> if (MapLabels.acts(one)) MapLabels.name(one) else
        ScreenReader.walk(one).filter { it.visible && !it.silent && !it.field }.map { MapLabels.name(it) }.firstOrNull { it.isNotEmpty() }.orEmpty() }
    private companion object { val kinds = listOf("RecyclerView", "ListView", "GridView", "LazyColumn", "LazyRow") }
}

/**
 * A web address a model proposes for a page of this app. It is opened only in this app and only if it can hardly do anything but show a
 * page: on a host Android has checked for the app, without any number, and with at most one value, which is our own neutral word.
 */
internal object MapAddress {
    enum class Kind { SEARCH, RESULTS, BASKET, ORDERS, ACCOUNT, MAIN }
    const val MOST = 6
    const val PLACE = "{words}"

    /** The one search of a run. It can stay in the app's own list of searches (the owner decides). Without it, set this to false: nothing else depends on it. */
    const val SEARCHES = true
    const val WORD = "lamp"

    private val form = Regex("https://([a-z][a-z.-]*[a-z])((?:/[A-Za-z][A-Za-z._~-]*){0,5})/?(?:\\?([A-Za-z][A-Za-z_-]{0,30})=(\\{words\\}))?")
    fun searches(address: String) = PLACE in address

    fun fits(address: String, hosts: Set<String>): Boolean {
        val parts = form.matchEntire(address)?.groupValues ?: return false
        return address.length <= 120 && parts[1] in hosts && (SEARCHES || !searches(address))
    }
    fun fill(address: String) = address.replace(PLACE, WORD)

    /** What of a model's list is opened: in its order, each once, one search at most. */
    fun chosen(proposed: List<Pair<Kind, String>>, hosts: Set<String>, before: Collection<String> = emptyList()): List<String> {
        var searched = before.any(::searches)
        return proposed.asSequence().map { (kind, address) -> kind to address.trim() }.filter { (kind, address) -> fits(address, hosts) && address !in before &&
            (!searches(address) || kind == Kind.SEARCH || kind == Kind.RESULTS) }.map { it.second }.distinct()
            .filter { !searches(it) || !searched.also { searched = true } }.take(MOST).toList()
    }
}
