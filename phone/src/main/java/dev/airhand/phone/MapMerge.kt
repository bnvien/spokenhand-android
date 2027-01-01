package dev.airhand.phone

/**
 * One map per app. What a run saw takes the place of what the map had of the same page. A page goes if the run was where it has to be and it is not
 * there. What it did not reach stays, with the version it was seen in. Only a run removes pages.
 */
internal object MapMerge {
    /** Null: nothing on the pages could be used, and there was no map. */
    fun ran(old: OwnMap?, title: String, app: String, called: String, found: MapFound, given: Map<Int, MapText.Named>, version: String, at: Long): OwnMap? {
        val seen = found.pages.filter { it.labels.isNotEmpty() }
        if (seen.isEmpty()) return old
        val may = MapText.passed(found.pages)
        val before = old?.pages.orEmpty()
        val same = same(seen, before, may)
        val taken = same.values.map { it.id }.toSet()
        val gone = gone(before, taken, same.entries.associate { (now, was) -> was.id to now }, found)
        // What this run found to be somebody's, or only today's, stands nowhere in the map, also not on a page that it did not reach.
        val held = found.pages.flatMap { it.held }.toSet() - found.pages.flatMap { it.labels.keys }.toSet()
        val today = given.values.flatMap { it.passing }.toSet() - given.values.flatMap { it.labels }.toSet()
        val out = (held + today).map { it.uppercase() }.toSet()
        val stay = before.filter { it.id !in taken && it.id !in gone }.take(OwnMap.PAGES - seen.size).map { without(it, held, today) }
        // A page keeps its name, for others may tell of it.
        val named = seen.mapNotNull { p -> (same[p]?.name?.takeIf { it.isNotEmpty() && it !in out && !it.startsWith("PAGE ") }?.let { MapText.Named(it, given[p.number]?.labels.orEmpty(), given[p.number]?.passing.orEmpty()) } ?: given[p.number])?.let { p.number to it } }.toMap()
        val names = MapText.names(seen, named, MapText.whole(found.pages), stay.map { it.name }.toSet())
        var next = before.maxOfOrNull { it.id } ?: 0
        val ids = seen.associateWith { same[it]?.id ?: ++next }
        val there = stay.map { it.id }.toSet() + ids.values
        val fresh = seen.map { p ->
            val was = same[p]
            val mine = names.getValue(p)
            val labels = (mine.labels + p.labels.keys).distinct().map { p.labels.getValue(it) }.map { PageName(it.text, it.kind, it.below, it.text in mine.labels || it.text !in mine.passing && p.leads.keys.any { l -> may(l) == it.text }) }
            val leads = p.leads.mapNotNull { (label, to) -> may(label)?.takeIf { it !in mine.passing }?.let { l -> ids[to]?.let { l to it } } }
            // What is missing on a page that the run did not see to its end, or while something was still coming, is not gone.
            val unseen = if (p.whole) emptyList() else was?.names.orEmpty().filter { it.text !in p.labels && it.text !in held && it.text !in today }.map { it.copy(below = true) }
            // The way to a page that was not reached this time is still there.
            val kept = was?.leads.orEmpty().filter { (label, to) -> to in there && leads.none { it.first == label } && label !in held && label !in today && (!p.whole || MapText.stands(label, p.raw)) }
            OwnPage(ids.getValue(p), mine.name, if (p.number == 1) OwnPage.Kind.START else if (p.panel) OwnPage.Kind.MENU else if (p.example) OwnPage.Kind.ENTRY else OwnPage.Kind.PAGE, labels + unseen, leads + kept,
                p.ways.firstOrNull { it.startsWith("https://") }.orEmpty(), may(p.tab).orEmpty(), p.from?.let(ids::get) ?: 0,
                if (was == null || p.calm) version else was.version, if (unseen.isEmpty() && p.calm || was == null) version else was.lower, at, byRun = true, used = was?.used ?: 0)
        }
        // In the order of the run, which on each page opens everyday things before settings, and then what it did not reach. A page that is no longer the first one is no start either.
        val pages = fresh + stay.map { if (it.kind == OwnPage.Kind.START && fresh.any { f -> f.kind == it.kind }) it.copy(kind = OwnPage.Kind.PAGE) else it }
        val all = pages.map { it.id }.toSet()
        val tabs = found.tabs.mapNotNull(may).distinct()
        return OwnMap(title, app, called, pages.map { p -> p.copy(leads = p.leads.filter { (_, to) -> to in all }) },
            tabs.ifEmpty { old?.tabs.orEmpty() - held - today }, old?.head.orEmpty().takeIf { pages.any { it.address.isNotEmpty() } }.orEmpty(), if (tabs.isEmpty()) tail(old, held + today) else "", found.skipped, version, at)
    }

    /** What an older map says after its pages, without a sentence that names one of [out]. */
    fun tail(old: OwnMap?, out: Set<String>) = old?.tail.orEmpty().takeIf { t -> out.none { "“$it”" in t } }.orEmpty()

    /** Which page of the map each one is: by its place, and else by what stands on it. */
    private fun same(seen: List<MapPage>, before: List<OwnPage>, may: (String) -> String?): Map<MapPage, OwnPage> {
        val out = LinkedHashMap<MapPage, OwnPage>()
        fun pair(now: MapPage?, was: OwnPage?) { if (now != null && was != null && now !in out && out.values.none { it === was }) out[now] = was }
        // The very same page is that one, wherever it stands now.
        for (now in seen) pair(now, before.singleOrNull { alike(it, now.top.filter { l -> l in now.labels }.toSet(), may(now.tab).orEmpty(), 100) })
        pair(seen.firstOrNull { it.number == 1 }, before.firstOrNull { it.kind == OwnPage.Kind.START })
        for (was in before) if (was.address.isNotEmpty()) pair(seen.firstOrNull { was.address in it.ways }, was)
        do {
            val known = out.size
            for ((now, was) in out.toList()) {
                for ((label, to) in now.leads) pair(to.takeIf { it in seen }, was.leads.firstOrNull { it.first == may(label) }?.let { (_, id) -> before.firstOrNull { it.id == id } })
                pair(seen.firstOrNull { it.from === now }, before.firstOrNull { it.from == was.id })
            }
        } while (out.size > known)
        for (now in seen) if (now !in out) pair(now, before.firstOrNull { was -> out.values.none { it === was } && was.names.isNotEmpty() && alike(was, now.top.filter { it in now.labels }.toSet(), may(now.tab).orEmpty()) })
        return out
    }

    /** As a run knows a page of a tab again ([MapWalk]): by the app's own names on its first screen. */
    fun alike(page: OwnPage, names: Set<String>, tab: String, percent: Int = 80, least: Int = 4): Boolean {
        val top = page.names.filter { !it.below }.map { it.text }.toSet()
        // The first look at a page can come before its tabs do.
        return (tab == page.tab || tab.isEmpty() || page.tab.isEmpty()) && names.size >= least && names.count { it in top } * 100 >= maxOf(names.size, top.size) * percent
    }

    /** Those whose every way was looked at and is gone, or leads elsewhere by now. */
    private fun gone(before: List<OwnPage>, taken: Set<Int>, now: Map<Int, MapPage>, found: MapFound): Set<Int> {
        val gone = HashSet<Int>()
        do {
            val known = gone.size
            for (page in before) {
                if (page.id in taken || page.id in gone) continue
                if (page.address.isNotEmpty()) { if (page.address in found.tried) gone += page.id; continue }
                val ways = before.filter { it.id != page.id }.flatMap { p -> p.leads.filter { it.second == page.id }.map { p to it.first } }
                fun shut(p: OwnPage, label: String): Boolean {
                    if (p.id in gone) return true
                    val there = now[p.id] ?: return false
                    return label in there.held || there.leads.any { (it, to) -> to.calm && MapText.stands(label, setOf(it)) } || there.whole && !MapText.stands(label, there.raw)
                }
                if (if (ways.isEmpty()) page.from in gone else ways.all { (p, label) -> shut(p, label) }) gone += page.id
            }
        } while (gone.size > known)
        return gone
    }

    /** [page] without what may be somebody's ([held]), and with what only stood there one day ([today]) out of sight. Words that somebody wrote go with it: the phone writes the page anew. */
    fun without(page: OwnPage, held: Set<String>, today: Set<String> = emptySet()): OwnPage {
        val out = held + today
        val name = if (out.none { it.uppercase() == page.name }) page.name else "PAGE ${page.id.toString().map { 'A' + (it - '0') }.joinToString("")}"
        if (name == page.name && page.names.none { it.shown && it.text in out } && page.leads.none { it.first in out } && out.none { "“$it”" in page.old }) return page
        return page.copy(name = name, names = page.names.filter { it.text !in held }.map { if (it.text in today) it.copy(shown = false) else it }, leads = page.leads.filter { it.first !in out }, old = "")
    }
}
