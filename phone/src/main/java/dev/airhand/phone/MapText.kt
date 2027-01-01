package dev.airhand.phone

/**
 * The text of a map made on the phone, in the form of those that came with the app. The phone writes every sentence itself: of a model
 * there are only names of pages and numbers of labels. So a page that tries to put an instruction into the map can at most be a short label in “ ”.
 */
internal object MapText {
    /** [name]: null if the model gave none that can be used. [passing]: labels that are only what the app shows today. They stand nowhere in the map. */
    class Named(val name: String?, val labels: List<String>, val passing: Set<String> = emptySet())
    class Page(val name: String, val labels: List<String>, val passing: Set<String>)

    private val pageName = Regex("[A-Z][A-Z ]{1,29}")
    private val title = Regex("^([A-Z][A-Z ]*[A-Z])\\b")
    private val quoted = Regex("“([^”]+)”( \\(sometimes\\))?")
    private const val COMMON = "On most pages"

    /** A model's name for a page, or null if it cannot be one. [known]: words of people's names. */
    fun name(raw: String, known: Set<String>): String? = raw.uppercase().trim().takeIf { pageName.matches(it) && it.split(' ').size <= 3 && it.split(' ').none { w -> MapLabels.word(w) in known } }

    /** Of a longer name what stays the same, as [MapLabels] cuts it. */
    private fun short(name: String) = name.substringBefore(", ").substringBefore(". ").trim()

    /**
     * What of a name that stood on the screen may leave the phone: it passed [MapLabels] on one of [pages], as a whole or by its beginning. Null: it did not. The
     * run finds tabs and ways again by their names as they stand there, so everything that is written down or asked of a model comes through here.
     */
    fun passed(pages: List<MapPage>): (String) -> String? {
        val all = pages.flatMap { it.labels.keys }.flatMap { listOf(it, short(it)) }.filter { it.isNotEmpty() }.toSet()
        return { raw -> listOf(raw, short(raw)).firstOrNull { it in all } }
    }

    /** How [page] was reached, for a model: only with names that passed on one of [pages]. */
    fun opened(page: MapPage, pages: List<MapPage>): List<String> = passed(pages).let { may -> page.ways.mapNotNull { opened(it, may) } }
    private fun opened(way: String, may: (String) -> String?) = if (!way.startsWith("“")) way else may(way.removePrefix("“").removeSuffix("” on"))?.let { "“$it” on" }

    /** For a heading, which stands outside every quotation: only a label that stood on the screen just so, never the beginning of a longer one. */
    fun whole(pages: List<MapPage>): (String) -> String? {
        val all = pages.flatMap { it.labels.keys }.toSet() intersect pages.flatMap { it.raw }.toSet()
        return { raw -> raw.takeIf { it in all } }
    }

    /** Each page with a name of its own, also when no model gave one. [may]: [whole]. */
    fun names(pages: List<MapPage>, given: Map<Int, Named>, may: (String) -> String?, taken: Set<String> = emptySet()): Map<MapPage, Page> {
        val used = taken.toMutableSet()
        val passing = given.values.flatMap { it.passing }.toSet()
        fun spare(page: MapPage): String {
            val way = page.ways.firstNotNullOfOrNull { way -> opened(way, may)?.let(quoted::find)?.groupValues?.get(1)?.takeIf { it !in passing } }.orEmpty().uppercase().takeIf { pageName.matches(it) && it.split(' ').size <= 3 }
            val tab = may(page.tab).orEmpty().uppercase().takeIf { pageName.matches(it) && it.split(' ').size <= 3 }
            return listOfNotNull(way, tab, if (page.number == 1) "START" else if (page.panel) "MENU" else if (page.example) "ENTRY" else null).firstOrNull { it !in used }
                ?: ('A'..'Z').map { "PAGE $it" }.firstOrNull { it !in used } ?: ('A'..'Z').flatMap { a -> ('A'..'Z').map { "PAGE $a$it" } }.first { it !in used }
        }
        return pages.associateWith { page ->
            val one = given[page.number]
            val name = (one?.name?.takeIf { it !in used } ?: spare(page)).also { used += it }
            val gone = one?.passing.orEmpty()
            Page(name, (one?.labels?.filter { it in page.labels }.orEmpty().ifEmpty { page.labels.keys.toList() }).filter { it !in gone }, gone)
        }
    }

    /** Only what each page is called, for a test. */
    internal fun titles(pages: List<MapPage>, given: Map<Int, Named>) = names(pages, given, whole(pages)).map { (page, one) -> Triple(page.number, one.name, one.labels) }

    private fun addresses(app: String) = "ADDRESSES work from any page and save typing: Request, action android.intent.action.VIEW, app ${app.substringBefore('/')}, screen true. In {words} a space is +."
    private fun list(names: List<String>) = names.joinToString(", ") { "“$it”" }
    private fun common(tabs: List<String>) = if (tabs.isEmpty()) "" else "$COMMON: the tabs ${list(tabs)}."

    /** [page] in the phone's own sentences. [among]: the pages that are told of. [most]: so many names at most. */
    private fun page(page: OwnPage, map: OwnMap, among: Map<Int, OwnPage>, most: Int): String {
        if (page.old.isNotEmpty()) return page.old
        val leads = page.leads.filter { (label, to) -> label !in map.tabs && to in among && to != page.id }.distinctBy { it.first }
        val behind = leads.map { it.first }.toSet()
        val names = page.names.filter { it.shown && it.text !in map.tabs }
        // In the order of their use, as the model gave it. What leads on also stands on the page behind it.
        val shown = names.take(most)
        val rest = shown.filter { it.text !in behind }
        val out = mutableListOf(page.name)
        val way = among.values.firstNotNullOfOrNull { p -> p.leads.firstOrNull { it.second == page.id && p.id != page.id }?.let { "“${it.first}” on ${p.name}" } }
        (page.address.ifEmpty { way })?.let { out += "Open: $it" }
        leads.filter { (label, _) -> shown.any { it.text == label } }.map { (label, to) -> "“$label” leads to ${among.getValue(to).name}" }.takeIf { it.isNotEmpty() }?.let { out += it.joinToString(", ") + "." }
        among.values.firstOrNull { it.from == page.id }?.let { out += "An entry leads to ${it.name}." }
        fun group(word: String, vararg kinds: MapLabel.Kind) = rest.filter { !it.below && it.kind in kinds }.takeIf { it.isNotEmpty() }?.let { "$word: ${list(it.map(PageName::text))}." }
        listOfNotNull(group("Fields", MapLabel.Kind.FIELD), group("Buttons", MapLabel.Kind.BUTTON, MapLabel.Kind.TAB), group("Switches", MapLabel.Kind.SWITCH), group("Entries", MapLabel.Kind.ENTRY))
            .takeIf { it.isNotEmpty() }?.let { out += it.joinToString(" ") }
        rest.filter { it.below && it.kind != MapLabel.Kind.TITLE }.takeIf { it.isNotEmpty() }?.let { out += "Further down: ${list(it.map(PageName::text))}." }
        return out.joinToString("\n")
    }

    private fun head(map: OwnMap) = map.head.ifEmpty { if (map.pages.any { it.address.isNotEmpty() && it.old.isEmpty() }) addresses(map.app) else "" }
    private fun tail(map: OwnMap) = map.tail.ifEmpty { common(map.tabs) }

    /** For the planner, never longer than [OwnMap.MOST]: the page the app opens with, those of its tabs, then the ones that requests passed most, as many as there is room for. */
    fun write(map: OwnMap): String {
        val start = map.pages.firstOrNull { it.kind == OwnPage.Kind.START }
        val behind = start?.leads.orEmpty().filter { it.first in map.tabs }.map { it.second }.toSet()
        val order = map.pages.sortedWith(compareBy<OwnPage> { if (it === start) 0 else if (it.id in behind) 1 else 2 }.thenByDescending { it.used })
        val all = map.pages.associateBy { it.id }
        fun text(count: Int, most: Int): String {
            val among = order.take(count).map { it.id }.toSet().let { some -> all.filterKeys { it in some } }
            return (listOf(head(map)) + among.values.map { page(it, map, among, most) } + tail(map)).filter { it.isNotEmpty() }.joinToString("\n\n")
        }
        // How many pages have room at all, counted once for each and then looked at as a whole.
        var room = OwnMap.MOST - head(map).length - tail(map).length
        var count = order.takeWhile { p -> room -= page(p, map, all, LEAST).length + 2; room >= -2 }.size.coerceAtLeast(1)
        while (count > 1 && text(count, LEAST).length > OwnMap.MOST) count--
        while (count < order.size && text(count + 1, LEAST).length <= OwnMap.MOST) count++
        return (NAMES downTo LEAST).firstNotNullOfOrNull { most -> text(count, most).takeIf { it.length <= OwnMap.MOST } } ?: text(1, LEAST).take(OwnMap.MOST)
    }
    private const val NAMES = 14
    private const val LEAST = 6

    /** One part of a map as its page in Setup shows it. [version]: the one it was last seen in, if another one is installed now. Then it is fainter. */
    class Shown(val text: String, val version: String?) { override fun toString() = "Shown" }

    /** Every page, with all its names. */
    fun shown(map: OwnMap, installed: String): List<Shown> {
        val all = map.pages.associateBy { it.id }
        return (listOf(Shown(head(map), null)) + map.pages.map { p -> Shown(page(p, map, all, Int.MAX_VALUE), if (installed.isEmpty() || p.current(installed)) null else if (p.version != installed) p.version else p.lower) } + Shown(tail(map), null)).filter { it.text.isNotEmpty() }
    }

    // ---- A map that was kept as one text

    class Read(val pages: List<OwnPage>, val tabs: List<String>, val head: String, val tail: String) { override fun toString() = "Read" }
    private val leading = Regex("“([^”]+)” leads to ([A-Z][A-Z ]*[A-Z])\\b")
    private val entering = Regex("\\bentry\\b[^.“”]* leads to ([A-Z][A-Z ]*[A-Z])\\b")

    /** Its parts stay word for word. What they say of names and ways is taken from them, so that a page can be known again. */
    fun read(text: String, version: String, at: Long): Read {
        val parts = text.split("\n\n").filter { it.isNotBlank() }
        fun name(part: String) = title.find(part)?.groupValues?.get(1).orEmpty()
        val (tails, more) = parts.partition { it.startsWith(COMMON) }
        val (heads, own) = more.partition { name(it) == "ADDRESSES" }
        val ids = own.withIndex().associate { (i, part) -> name(part) to i + 1 }
        val lines = own.map { it.lines() }
        fun way(at: Int) = lines[at].firstOrNull { it.startsWith("Open: ") }?.removePrefix("Open: ")?.trim().orEmpty()
        val behind = own.indices.flatMap { i -> entering.findAll(own[i]).mapNotNull { m -> ids[m.groupValues[1]]?.let { it to i + 1 } } }.toMap()
        val start = own.indices.firstOrNull { way(it).isEmpty() && it + 1 !in behind }
        var pages = own.mapIndexed { i, part ->
            val names = lines[i].filter { !it.startsWith("Open: ") }.flatMap { line ->
                val below = line.startsWith("Further down") || line.startsWith("Only after scrolling")
                quoted.findAll(line).map { found ->
                    val word = line.take(found.range.first).substringBeforeLast(':', "").substringAfterLast(". ").trim()
                    PageName(found.groupValues[1], when (word) { "Fields" -> MapLabel.Kind.FIELD; "Switches" -> MapLabel.Kind.SWITCH; "Entries" -> MapLabel.Kind.ENTRY; else -> MapLabel.Kind.BUTTON }, below)
                }.toList()
            }.distinctBy { it.text }
            // The way stands on the page it leads to, or on the one it leads from.
            val leads = leading.findAll(part).mapNotNull { m -> ids[m.groupValues[2]]?.let { m.groupValues[1] to it } }.toList() +
                own.indices.filter { it != i }.mapNotNull { to -> Regex("^“([^”]+)” on (.+)$").find(way(to))?.takeIf { it.groupValues[2].trim() == name(part) }?.let { it.groupValues[1] to to + 1 } }
            OwnPage(i + 1, name(part), if (i == start) OwnPage.Kind.START else if (i + 1 in behind) OwnPage.Kind.ENTRY else OwnPage.Kind.PAGE, names, leads.distinct(),
                way(i).takeIf { it.startsWith("https://") }.orEmpty(), from = behind[i + 1] ?: 0, version = version, at = at, old = part)
        }
        val tail = tails.joinToString("\n\n"); val head = heads.joinToString("\n\n")
        val tabs = quoted.findAll(tail).map { it.groupValues[1] }.toList()
        // What the phone would write the same needs no words of its own.
        if (pages.isNotEmpty()) OwnMap("x", "x", "", pages.map { it.copy(old = "") }, tabs).let { map ->
            val all = map.pages.associateBy { it.id }
            pages = pages.map { p -> if (page(all.getValue(p.id), map, all, Int.MAX_VALUE) == p.old && (p.address.isEmpty() || heads.isNotEmpty())) p.copy(old = "") else p }
        }
        // A text without any page of its own is one page.
        return Read(pages.ifEmpty { listOf(OwnPage(1, "", OwnPage.Kind.START, emptyList(), version = version, at = at, old = parts.joinToString("\n\n").take(OwnMap.MOST))) },
            tabs, if (pages.isEmpty()) "" else head, if (pages.isEmpty() || tail == common(tabs)) "" else tail)
    }

    /** Whole words within a longer name, as the phone finds a control. */
    fun stands(name: String, on: Set<String>): Boolean {
        val want = Regex("(?:^|[^\\p{L}\\p{N}])" + Regex.escape(name) + "(?:$|[^\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        return on.any(want::containsMatchIn)
    }
}
