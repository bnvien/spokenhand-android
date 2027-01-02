package dev.airhand.phone

/** A page as use saw it. [top], [end]: its first screen, and the end of what scrolls, were seen at rest. [was]: the page of the map that it is. */
internal class UsePage(val page: MapPage, var was: OwnPage?) {
    var top = false
    var end = false
    var start = false
    /** What stood on its first screen at rest. */
    val above = HashSet<String>()
    override fun toString() = "UsePage(${page.number})"
}

/**
 * Maps grow and renew themselves from use. After a request this goes through what it read anyway. A page of the map is renewed as far as it was
 * seen; a new one comes in only if SpokenHand itself opened it, for else nobody could say how to get there. No page is taken out here: only a run does that.
 */
internal class MapUse(/** As in [AppMap]. */ private val key: String, private val texts: Set<String>, labels: MapLabels, private val tabWords: Set<String>, private val old: OwnMap?) {
    private val app = key.substringBefore('/')
    /** Nobody looks at what use brings, and no model sorts out what is only today's. So only what is fixed in the app passes. */
    private val labels = labels.fixed()
    val pages = mutableListOf<UsePage>()
    var tabs = emptyList<String>()
        private set
    /** The page the last look showed. Null: another app, or a page that is not read. */
    private var here: UsePage? = null
    private var step: UseNotes.Step? = null

    fun step(step: UseNotes.Step) { this.step = step }
    /** Another app or a page that nobody may read lies between: what comes next was not opened from here. */
    fun away() { here = null; step = null }

    fun seen(sight: MapSight, still: Boolean) {
        val by = step?.takeIf { it.went }
        val from = here
        here = null
        step = null
        if (sight.state(app, texts, "") != MapSight.State.READY) return
        val rows = MapDoors.tabs(sight, tabWords)
        val tab = rows.firstOrNull { it.selected }?.label.orEmpty()
        val names = names(sight)
        val list = MapDoors.list(sight)
        val scrolled = list?.scrollActions.orEmpty().any { it == "up" || it == "backward" }
        val more = list?.scrollActions.orEmpty().any { it == "down" || it == "forward" }

        val common = rows.map { it.label }.toSet()
        // What was pressed: a name of the app's own is a way. Anything else is an entry, whose page is somebody's.
        val opens = by != null && by.node == null && !by.scroll
        val pressed = by?.node?.takeIf { from != null && !by.final }
        val said = pressed?.let { node -> rows.firstOrNull { r -> r.selected && r.label == MapLabels.tab(MapLabels.name(node), tabWords) }?.label ?: MapLabels.name(node).substringBefore(", ").substringBefore(". ") }
        val ours = said != null && said in from!!.page.labels
        // What a run left out as only today's is no way either, and what it opens is not learned.
        val way = said?.takeIf { ours && from?.was?.names.orEmpty().none { n -> n.text == it && !n.shown } }
        val entry = pressed != null && !ours
        fun read(opened: Boolean) = labels.read(sight, below = scrolled, example = entry, opened = opened)
        val own = read(entry).let { (all, lists) -> all.filter { !it.held && (it.list == null || lists.getValue(it.list).own) } }.map { it.text }.toSet()

        var use = from.takeIf { by?.scroll == true && it?.page?.tab == tab } ?: pages.firstOrNull { it.page.alike(names, tab, common) } ?: from.takeIf { by == null && it?.page?.alike(names, it.page.tab, common + tab) == true }
        if (use == null) {
            val target = way?.let { w -> from?.was?.leads?.firstOrNull { it.first == w } }?.let { (_, id) -> old?.pages?.firstOrNull { it.id == id } }
            // By what stands on it. Where it has to be this one, half of that is enough, for an update can change much of a page.
            val was = target?.takeIf { MapMerge.alike(it, own, tab) } ?: old?.pages?.firstOrNull { MapMerge.alike(it, own, tab) }
                ?: listOfNotNull(target, old?.pages?.firstOrNull { it.kind == OwnPage.Kind.START }.takeIf { opens }).firstOrNull { MapMerge.alike(it, own, tab, 50, 1) }
            val begins = opens && old?.pages.orEmpty().none { it.kind == OwnPage.Kind.START } && pages.none { it.start } && !scrolled && !inner(sight)
            if (was == null && way == null && !(entry && from != null) && !begins) return
            use = UsePage(MapPage(if (begins) 1 else pages.size + 2, entry), was)
            use.page.opened = entry && was?.kind != OwnPage.Kind.PAGE || was?.kind == OwnPage.Kind.ENTRY
            use.page.tab = tab
            use.start = begins || was?.kind == OwnPage.Kind.START
            if (entry) use.page.from = from?.page
            pages += use
        }
        if (use !== from && way != null) { from!!.page.leads[way] = use.page; use.page.ways += "“$way” on" }
        val page = use.page
        if (tab.isNotEmpty() && page.tab.isEmpty()) page.tab = tab
        page.raw += names
        page.take(read(page.opened))
        // A page that is still coming takes nothing out, nor one of which a part could not be read.
        val rest = still && sight.full() && !sight.comes()
        if (rest && !scrolled) { use.top = true; use.above += read(page.opened).first.map { it.text } }
        if (rest && !more) use.end = true
        if (rest && rows.size > 1) tabs = rows.map { it.label }.filter { it in page.labels }
        here = use
    }

    /** It has the app's own Back or Close, so it is not the page the app opens with. */
    private fun inner(sight: MapSight) = MapControl.candidates(sight, labels, tabWords).any {
        !it.tab && (AgentGate.closes(ScreenItem(1, "button", MapLabels.name(it.node), tappable = true, id = it.id)) ||
            "back" in Route.words(it.id.replace('_', ' ')).split(' '))
    }

    private fun names(sight: MapSight): Set<String> = sight.root?.let { r -> ScreenReader.walk(r).filter { it.visible && !it.silent && !it.field }.flatMap { listOf(it.text, it.desc) }.map(AppOwnWords::plain).filter { it.isNotEmpty() }.toSet() }.orEmpty()

    /** The map with what was seen, or null if there is nothing to keep. */
    fun map(title: String, called: String, version: String, at: Long): OwnMap? {
        val before = old?.pages.orEmpty()
        val may = MapText.passed(pages.map { it.page })
        val named = pages.filter { it.was == null && it.page.labels.values.any { l -> l.kind != MapLabel.Kind.TITLE } }
        // One example of what a list holds is enough.
        val fresh = named.filter { u -> !u.page.example || u.page.from?.let { f -> val at = pages.firstOrNull { it.page === f }; before.none { p -> p.from != 0 && p.from == at?.was?.id } && named.first { it.page.from === f } === u } == true }.take(OwnMap.PAGES - before.size)
        if (pages.none { it.was != null } && fresh.isEmpty()) return null
        val titles = MapText.names(fresh.map { it.page }, emptyMap(), MapText.whole(pages.map { it.page }), before.map { it.name }.toSet())
        var next = before.maxOfOrNull { it.id } ?: 0
        val ids = java.util.IdentityHashMap<MapPage, Int>()
        for (u in pages) u.was?.let { ids[u.page] = it.id }
        for (u in fresh) ids[u.page] = ++next
        fun leads(u: UsePage) = u.page.leads.mapNotNull { (label, to) -> may(label)?.let { l -> ids[to]?.let { l to it } } }
        val new = fresh.map { u ->
            OwnPage(ids.getValue(u.page), titles.getValue(u.page).name, if (u.start) OwnPage.Kind.START else if (u.page.example) OwnPage.Kind.ENTRY else OwnPage.Kind.PAGE,
                u.page.labels.values.map { PageName(it.text, it.kind, it.below) }, leads(u), tab = may(u.page.tab).orEmpty(), from = u.page.from?.let { ids[it] } ?: 0, version = version, at = at, byRun = false, used = 1)
        }
        val held = pages.flatMap { it.page.held }.toSet() - pages.flatMap { it.page.labels.keys }.toSet()
        val seen = pages.filter { it.was != null }.groupBy { it.was!!.id }
        val all = before.map { MapMerge.without(it, held) }.map { p -> seen[p.id]?.fold(p) { page, u -> renewed(page, u, leads(u), version, at) }?.copy(used = p.used + 1) ?: p } + new
        return (old ?: OwnMap(title, key, called, all)).let { it.copy(pages = all, tabs = tabs.ifEmpty { it.tabs - held }, tail = MapMerge.tail(it, held)) }
    }

    /** Only what was seen: its first screen, and the rest once it was seen from there to its end. Until then the rest stays as it was, with its own version. */
    private fun renewed(page: OwnPage, use: UsePage, leads: List<Pair<String, Int>>, version: String, at: Long): OwnPage {
        val now = use.page.labels
        val held = use.page.held
        if (page.old.isNotEmpty()) {
            // Written by hand, or by an older run: its sentences say more than names do. They count again if all their names are there, and else wait for a run.
            val there = use.top && use.end && page.names.all { MapText.stands(it.text, use.page.raw) }
            return if (there) page.copy(version = version, lower = version, at = at) else page
        }
        val whole = use.top && use.end
        // A name goes only once all of the page was seen and it stands nowhere on it, also not in a part that nothing is learned from. Else it may only be out of sight.
        fun gone(n: PageName) = n.text in held || whole && n.text !in now && !MapText.stands(n.text, use.page.raw)
        val kept = page.names.filterNot(::gone).map { n -> now[n.text]?.let { l -> n.copy(kind = l.kind, below = l.below && n.text !in use.above) } ?: n.copy(below = n.below || use.top && !whole) }
        val names = kept + now.values.filter { l -> kept.none { it.text == l.text } }.map { PageName(it.text, it.kind, it.below) }
        val still = names.map { it.text }.toSet()
        val ways = leads + page.leads.filter { (label, _) -> leads.none { it.first == label } && (label in still || page.names.none { it.text == label }) && label !in held }
        return page.copy(names = names, leads = ways, tab = if (use.top) use.page.tab.takeIf { it in now }.orEmpty() else page.tab,
            version = if (use.top) version else page.version, lower = if (whole) version else page.lower, at = if (use.top) at else page.at)
    }
}
