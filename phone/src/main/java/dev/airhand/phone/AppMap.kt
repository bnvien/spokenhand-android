package dev.airhand.phone

/**
 * What one app looks like inside, so that the planner can plan steps on pages it has not seen: its main pages, how to get there
 * and the exact names of the controls that matter. A file of its own in resources/app-skills; docs/skills.md says how to write one.
 *
 * It helps planning and nothing else. Every step planned with it is found on the page that is there when it runs, or not carried out
 * ([DescribedTargets]). So a map that has grown old costs a question and never a wrong touch. It is the app's own text, like the rules
 * of a skill, and never comes from a page.
 */
internal class AppMap(val name: String, val title: String, val app: String, names: List<String>, val text: String, val own: OwnMap? = null, val note: String = "",
                      /** A short way that no run finds, such as an address of the app that Android knows. It also goes with the owner's own map of the app. */
                      val ways: String = "") {
    /** The app's version it was made for, if it is known. */
    val version get() = own?.version ?: dated.find(note)?.groupValues?.get(1).orEmpty()
    /** Its pages, one by one, also of the one that came with the app. */
    val pages: OwnMap by lazy { OwnMap.of(this) }

    /** What people call it, its title last. */
    val called = names + title
    private val names = called.map { Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }

    /** This very app is in front. A package that holds several apps is told apart by the name of the page's own app. */
    fun shows(view: ScreenView) = !view.chat && !view.dark && view.app == app.substringBefore('/') &&
        app.substringAfter('/', view.appName) == view.appName

    /** One of the owner's own sentences names the app, and the phone has it. */
    fun meant(said: List<String>, apps: List<String>) = there(apps) && names.any { name -> said.any(name::containsMatchIn) }

    fun there(apps: List<String>) = apps.any { it.equals(title, ignoreCase = true) }

    override fun toString() = name
    /** The same to a conversation that was given it, also when only a day or a version of it is another. */
    override fun equals(other: Any?) = other is AppMap && app == other.app && title == other.title && called == other.called && text == other.text && ways == other.ways
    override fun hashCode() = app.hashCode()

    companion object {
        /** How the note of a map that came with the app begins. */
        private val dated = Regex("^\\p{L}+ \\d{1,2}, \\d{4}\\. Version (\\d[\\w.]*)")
        /** The head's lines, an empty one, then the text. */
        fun read(name: String, file: String): AppMap {
            val lines = file.substringBefore("\n\n").lines()
            val head = lines.associate { it.substringBefore(": ") to it.substringAfter(": ").trim() }
            require((head.keys - setOf("title", "app", "called", "note", "ways")).isEmpty() && listOf("title", "app").none { head[it].isNullOrBlank() }) { name }
            return AppMap(name, head.getValue("title"), head.getValue("app"), head["called"]?.split(", ").orEmpty(), file.substringAfter("\n\n").trim(), note = head["note"].orEmpty(), ways = head["ways"].orEmpty())
        }

        /** One the owner had made. Its name goes to the log, so it says nothing of the app. [came]: the one of the same app that came with SpokenHand. */
        fun of(map: OwnMap, came: AppMap? = null) =
            AppMap(OWN, map.title, map.app, (map.called.split(", ").filter { it.isNotBlank() } + came?.called.orEmpty()).distinct() - map.title, map.text, map, ways = came?.ways.orEmpty())
        const val OWN = "own"
    }
}

internal object AppMaps {
    private val NAMES = listOf("amazon-shopping", "play-store")
    val all: List<AppMap> by lazy { NAMES.map { name ->
        AppMap.read(name, checkNotNull(javaClass.getResourceAsStream("/app-skills/$name.txt")).bufferedReader().use { it.readText() })
    } }

    /** Lab only: maps of the lab's own apps. */
    @Volatile internal var testMaps: List<AppMap> = emptyList()
        get() = if (BuildConfig.DEBUG) field else emptyList()
    /** The owner's own maps, and which of [all] they deleted. Null until the phone was unlocked: then those that came with the app count. */
    @Volatile internal var shelf: () -> AppMapBook.Shelf? = { null }
    @Volatile private var made: Pair<AppMapBook.Shelf, List<AppMap>>? = null
    /** What the owner has: their own maps, and those that came with the app where they have none of their own and did not delete it. */
    val kept: List<AppMap> get() {
        val shelf = shelf() ?: return all
        // The same objects as long as nothing changes: a request counts by them which map it was given.
        made?.takeIf { it.first === shelf }?.let { return it.second }
        // An own map also answers to the names of the one that came with SpokenHand, and has its short ways.
        val own = shelf.maps.map { map -> AppMap.of(map, all.firstOrNull { it.app == map.app }) }
        return (own + all.filter { map -> map.name !in shelf.gone && own.none { it.app == map.app } }).sortedBy { it.title.lowercase() }.also { made = shelf to it }
    }
    val known get() = kept + testMaps
    /** The map of the same app as it is kept now, which is [map] itself as long as nothing changed. Null: it was deleted. */
    fun now(map: AppMap) = kept.firstOrNull { it.app == map.app }

    /** How many one request can have. */
    const val MOST = 3

    /** [map] as it is kept now, also when it was chosen a while ago. Null: the owner deleted it meanwhile. */
    fun current(map: AppMap) = known.let { all -> all.firstOrNull { it == map } ?: all.firstOrNull { it.app == map.app } }

    /** The app in front first. Then those that the owner names, which is asked once for the same words: [said] is what they said themselves. Never the
     * planner's goal: that holds all of Memory too, so each app Memory names got its map in every request. [needs]: the decision model's
     * answer, if it is in. It also knows a name said in another way, and that a word such as "journal" is no app here. */
    fun due(said: List<String>, view: ScreenView, apps: List<String>, needs: QuickChoice.Needs? = null) = known.let { all ->
        (all.filter { it.shows(view) } + listOfNotNull(needs?.map(view, apps)?.let(::current)) + if (needs?.noMap == true) emptyList() else all.filter { it.meant(said, apps) }).distinct()
    }

    /** The map's name for the timing log and the counts. An app without one is only "other". */
    fun of(view: ScreenView) = known.firstOrNull { it.shows(view) }?.name ?: "other"

    /** The title is the app's own, so nothing of it stands outside its quotation marks. */
    fun told(map: AppMap) = "Map of the app “${AppOwnWords.plain(ChatItem.unquoted(map.title))}”\n${if (map.ways.isEmpty()) "" else map.ways + "\n\n"}${map.text}"

    /** Beside a question, as the rules of a skill come. */
    fun given(maps: Collection<AppMap>) = maps.takeIf { it.isNotEmpty() }?.let { ABOUT + it.joinToString("\n\n", "\n\n", transform = ::told) }
    private const val ABOUT = "From the phone, until this request is done: what an app looks like inside. Use it to plan more steps in one answer, " +
        "also on pages still to come: names in “ ” are labels of controls there. An app may have changed since; what screen shows counts."
}
