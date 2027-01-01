package dev.airhand.phone

/** A name on a page of a map. [shown] false: it only helps to know the page again, such as what an app shows today. */
internal data class PageName(val text: String, val kind: MapLabel.Kind, val below: Boolean = false, val shown: Boolean = true) { override fun toString() = "PageName" }

/** One page of a map, seen as a whole or renewed in part. Pages are found by [id], so a name can change. */
internal data class OwnPage(
    val id: Int, val name: String, val kind: Kind, val names: List<PageName>,
    /** A control on it, and the page behind that. */
    val leads: List<Pair<String, Int>> = emptyList(),
    val address: String = "",
    /** The tab that is selected on it. */
    val tab: String = "",
    /** The page whose entry it is, or 0. */
    val from: Int = 0,
    /** The app's version when its first screen was seen last, and when the rest of it was. */
    val version: String = "", val lower: String = version, val at: Long = 0,
    /** A run brought or saw it. Else it is known from use alone. */
    val byRun: Boolean = true,
    /** How many requests passed it. */
    val used: Int = 0,
    /** From a map that was kept as one text: its part, word for word, until the page is seen again. */
    val old: String = "") {
    enum class Kind { START, PAGE, MENU, ENTRY }
    val further get() = names.any { it.below && it.shown && it.kind != MapLabel.Kind.TITLE }
    /** All of it was seen in this version. */
    fun current(installed: String) = AppVersion.same(version, installed) && (!further || AppVersion.same(lower, installed))
    override fun toString() = "OwnPage($id)"
}

/** The whole version of an app, "32.21.0.100 #1234", so that no update is missed. It is shown short, and until 4.18 a map kept only that. */
internal object AppVersion {
    fun short(version: String) = version.substringBefore(" #").split('.').take(2).joinToString(".")
    fun same(seen: String, installed: String) = seen == installed || " #" !in seen && seen == short(installed)
}

/** The map of one app that the owner had made, or that grew from use. [app] as in [AppMap]. */
internal data class OwnMap(val title: String, val app: String, val called: String, val pages: List<OwnPage>, val tabs: List<String> = emptyList(),
                           /** What an older map says before and after its pages, if the phone would not write the same. */
                           val head: String = "", val tail: String = "",
                           /** Controls the owner skipped in a run, until 4.20.6. A later run leaves them out too. They go with the map. */
                           val skipped: Set<String> = emptySet(),
                           /** The app's version when it was mapped last, or empty if it never was. */
                           val run: String = "",
                           /** When the owner had it mapped last. 0: it came with the app, or is known from use alone. */
                           val ran: Long = 0,
                           /** [AppMapBook.turn] when this one was begun. Not kept: it only tells whether the owner deleted the map since. */
                           val turn: Long = 0) {
    init {
        require(title.isNotBlank() && app.isNotBlank() && pages.isNotEmpty() && pages.size <= PAGES && pages.map { it.id }.toSet().size == pages.size)
        require((pages.map { it.old } + head + tail).all { it.length <= MOST && it.none { c -> c != '\n' && LocalDraft.unsafeCharacter(c) } })
    }
    /** What the planner gets, at most [MOST] characters. */
    val text: String by lazy { MapText.write(this) }
    /** A run made it. Else its app counts as not mapped yet. */
    val mapped get() = pages.any { it.byRun }
    /** The app was updated since the owner had it mapped, and not all of it was seen again since. A page that a run could not reach stays as it was and
     * says so itself: it does not ask for one more run, which would not reach it either. [installed] empty: nobody can tell. */
    fun updated(installed: String) = installed.isNotEmpty() && !AppVersion.same(run, installed) && pages.any { !it.current(installed) }
    val at get() = pages.maxOf { it.at }
    val version get() = pages.maxBy { it.at }.version
    override fun toString() = "OwnMap"

    companion object {
        const val MOST = 2_000
        const val PAGES = 200
        /** A map that was kept as one text. All its pages were seen in its one version. */
        fun read(title: String, app: String, called: String, at: Long, version: String, text: String, skipped: Set<String> = emptySet()): OwnMap {
            require(text.isNotBlank() && text.length <= MOST)
            return MapText.read(text, version, at).let { OwnMap(title, app, called, it.pages, it.tabs, it.head, it.tail, skipped, version, at) }
        }
        /** The same for a map that was kept without it. Use gives a page a later day, so the first one counts of those that were seen in the version of the run.
         * What came with the app has none, and names its version short. */
        fun ran(pages: List<OwnPage>, run: String): Long {
            val days = pages.filter { it.byRun }.let { all -> all.filter { AppVersion.same(it.version, run) }.ifEmpty { all } }.map { it.at }
            return (if (" #" in run) days.filter { it > 0 } else days).minOrNull() ?: 0
        }
        /** The map that came with the app, as a base for what a run or use finds. */
        fun of(map: AppMap) = map.own ?: read(map.title, map.app, (map.called - map.title).joinToString(", "), 0, map.version, map.text)
    }
}
