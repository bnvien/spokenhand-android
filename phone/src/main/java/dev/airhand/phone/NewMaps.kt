package dev.airhand.phone

/** What a run brought from one app. [map] null: there is no new one, and an old one stays. [note] null: there is nothing to tell. */
internal class NewMap(val map: OwnMap?, val note: MapNote?) {
    override fun toString() = "NewMap"

    companion object {
        /** [found] null: the run failed. [told]: what it changed and left behind until then. [run]: see [MapNote]. [refusal]: why the AI gave no answer in the end. */
        fun of(choice: MapPages.Choice, map: OwnMap?, found: MapFound?, told: List<Pair<String, Boolean>> = MapPages.notes(found?.surprise, found?.unsure.orEmpty(), found?.basket == true), run: Long = 0, refusal: String? = null): NewMap {
            // What the run changed comes first: the owner may have to put it right, with a map or without.
            val lines = told + listOfNotNull(if (map == null) none(choice, found, refusal) to false else null)
            return NewMap(map, if (lines.isEmpty()) null else MapNote(choice.app, choice.label, lines, run))
        }

        private fun none(choice: MapPages.Choice, found: MapFound?, refusal: String?): String {
            val why = if (found != null && (found.surprise != null || found.basket)) null else refusal ?: if (found == null) MapPages.FAILED else if (found.pages.isEmpty()) MapPages.UNREADABLE else MapPages.NOTHING
            return listOfNotNull(why, if (choice.mapped) "The old map stays." else "There is no new map.".takeIf { found != null }).joinToString(" ")
        }
    }
}

/** The apps of one run, one after the other, each with the map it renews. Everything that belongs to one app alone is in its own [MapRun]. */
internal class MapRound(val apps: List<Pair<MapPages.Choice, AppMap?>>) {
    var ended = 0
        private set
    /** The app that is mapped now, or null when all are done. */
    val now get() = apps.getOrNull(ended)
    /** How many of them have a new map or a renewed one. */
    var mapped = 0
        private set
    fun end(map: Boolean) { ended++; if (map) mapped++ }

    /** What stands under the icon while the app of [now] is mapped, by the number of screens. */
    fun line(): (Int) -> String {
        val head = if (apps.size == 1) "Mapping" else "${MapPages.short(checkNotNull(now).first.label)} · ${ended + 1} of ${apps.size}"
        return { screens -> if (screens == 0) head else "$head · ${MapPages.many(screens, "screen")}" }
    }
}
