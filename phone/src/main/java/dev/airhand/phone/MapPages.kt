package dev.airhand.phone

/** What the page with the app maps says, and which apps stand on it. */
internal object MapPages {
    /** One app of the list. [app] as in [AppMap]. [readable]: false for one that is never read, such as a store of passwords. [mapped]: by a run, or its map came
     * with the app. Not mapped and still with [pages]: known from use. [updated]: the app was updated since some of its pages were seen. [ran]: as in [OwnMap]. */
    class Choice(val label: String, val app: String, val entry: AppNames.Entry, val mapped: Boolean, val readable: Boolean, val pages: Int = 0, val updated: Boolean = false, val ran: Long = 0) { override fun toString() = "Choice" }

    fun installed(context: android.content.Context): List<Choice> {
        val from = context.packageManager
        val entries = from.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
            .map { AppNames.Entry(it.loadLabel(from).toString(), it.activityInfo.packageName, it.activityInfo.name) }
        val names = AppNames.names(entries) { app -> runCatching { from.getApplicationLabel(from.getApplicationInfo(app, 0)).toString() }.getOrDefault(app) }
        return choices(names, AppMaps.kept.associateBy { it.app }, context.packageName) { MapFacts.version(context, it) }
    }

    /** Every app that has an icon, by name. None is left out. */
    fun choices(names: Map<String, AppNames.Entry>, maps: Map<String, AppMap>, own: String, version: (String) -> String = { "" }): List<Choice> {
        val many = names.values.groupingBy { it.packageName }.eachCount()
        // A map outlives its app until it is deleted.
        val gone = maps.values.filter { map -> names.values.none { it.packageName == map.app.substringBefore('/') } }
            .map { Choice(it.title, it.app, AppNames.Entry(it.title, it.app.substringBefore('/'), ""), it.pages.mapped, false, it.pages.pages.size, ran = it.pages.ran) }
        return (gone + names.map { (label, entry) ->
            val app = if (many.getValue(entry.packageName) > 1) entry.packageName + "/" + label else entry.packageName
            val map = maps[app]
            Choice(label, app, entry, map != null && map.pages.mapped, !BlockedScreens.app(entry.packageName) && entry.packageName != own, map?.pages?.pages?.size ?: 0, map?.pages?.updated(version(entry.packageName)) == true, map?.pages?.ran ?: 0)
        }).sortedWith(compareBy(java.text.Collator.getInstance()) { it.label })
    }

    fun many(count: Int, what: String) = if (count == 1) "1 $what" else "$count ${what}s"
    /** So that the count behind it stays on the line. */
    fun short(label: String) = if (label.length <= NAME) label else label.take(NAME - 1).trimEnd() + "…"
    private const val NAME = 22

    const val TITLE = "App maps"
    const val MAPPED = "Mapped"
    const val NEW = "Not mapped yet"
    const val UPDATED = "Select updated"
    /** What the page says once a run is over. */
    fun done(apps: Int) = if (apps == 1) "1 app has been mapped" else "$apps apps have been mapped"

    /** The list: each heading with its apps below it. One without any is left out. */
    fun sections(shown: List<Choice>): List<Any> = shown.partition { it.mapped }.let { (old, new) -> listOf(MAPPED to old, NEW to new).filter { it.second.isNotEmpty() }.flatMap { listOf(it.first) + it.second } }

    /** When it was mapped. [near]: a day as [ListDate] says it. [opened]: on the page of the map, where no heading says "Mapped". */
    fun day(ran: Long, opened: Boolean, near: (Long) -> String) = if (ran == 0L) "Came with $APP_NAME" else if (!opened) near(ran)
        else "Mapped " + near(ran).replaceFirst("Today", "today").replaceFirst("Yesterday", "yesterday")

    /** What stands below the name of an app. [day]: as above, only for one that is mapped. */
    fun state(mapped: Boolean, pages: Int, updated: Boolean, day: String) = if (pages == 0) "" else (if (mapped) "$day · " else "") + many(pages, "page") + if (!mapped) " from use" else if (updated) " · app was updated since" else ""

    /** What stands above the button for these apps, and on the button. */
    fun estimate(apps: Int) = if (apps == 0) "" else "About ${apps * MINUTES} minutes and ${dollars(apps * Prices.MAP)}"
    fun button(chosen: List<Choice>): String {
        val (old, new) = chosen.partition { it.mapped }.let { it.first.size to it.second.size }
        return if (chosen.isEmpty()) "Map app(s)" else if (new == 0) "Update ${many(old, "map")}" else "Map ${many(new, "app")}" + if (old == 0) "" else ", update ${many(old, "map")}"
    }
    /** What one app takes, as measured. */
    private const val MINUTES = 7
    private fun dollars(usd: Double) = "$%.2f".format(java.util.Locale.US, usd)

    // ---- What a run has to tell, on the card

    const val BASKET = "The example product is still in your cart."
    const val FAILED = "Couldn’t map this app. Try again."
    const val NOT_BEGUN = "Couldn’t map these apps. Try again."
    const val UNREADABLE = "$APP_NAME can’t read this app."
    const val GONE = "This app is not on the phone."
    const val NOTHING = "Couldn’t find a button to press in this app."
    /** Why a run ended at a control. The words behind the colon are the model's: shown on the card only, and never kept with the map. */
    fun surprise(it: MapSurprise) = "Stopped. “${it.name}” changed something${if (it.why.isEmpty()) "." else ": ${it.why}."}".replace("….", "…")
    /** Each line, and whether it is why the run ended. */
    fun notes(stopped: MapSurprise?, unsure: Collection<String>, basket: Boolean): List<Pair<String, Boolean>> =
        listOfNotNull(stopped?.let { surprise(it) to true }) + unsure.map { "Not clear what “$it” did." to false } + listOfNotNull(if (basket) BASKET to false else null)

    // ---- One map

    private val name = Regex("^[A-Z][A-Z ]*[A-Z]\\b")
    /** A part of a map with the older version it was seen in, and how much of its beginning is the name of the page. */
    fun part(shown: MapText.Shown): Pair<String, Int> {
        val head = shown.text.substringBefore('\n')
        val version = if (shown.version.isNullOrEmpty()) "" else " · version ${AppVersion.short(shown.version)}"
        return head + version + shown.text.drop(head.length) to (name.find(head)?.value?.length ?: 0)
    }

    /** Those whose name has a word that begins with what is typed, or holds it as a whole. */
    fun found(all: List<Choice>, typed: String): List<Choice> {
        val want = typed.trim()
        return if (want.isEmpty()) all else all.filter { choice -> choice.label.startsWith(want, true) || choice.label.split(' ', '-', '(').any { it.startsWith(want, true) } || want.length >= 3 && choice.label.contains(want, true) }
    }
}
