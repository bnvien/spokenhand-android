package dev.airhand.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** What a run has to tell about one app, until the owner taps OK. [lines]: each with whether it is why the run ended. */
internal data class MapNote(val app: String, val title: String, val lines: List<Pair<String, Boolean>>, /** Its run, or 0. What a run tells later takes the place of what it told before, and of nothing else. */ val run: Long = 0) { override fun toString() = "MapNote" }

/**
 * The owner's own maps and which of those that came with the app they deleted: one sealed file outside backup, as Memory has. One that
 * cannot be read is never taken for an empty one and written over.
 */
internal class AppMapBook(private val file: File, private val sealer: Sealer) {
    class Shelf(val maps: List<OwnMap>, val gone: Set<String>, val notes: List<MapNote> = emptyList()) { override fun toString() = "Shelf(${maps.size}, ${gone.size}, ${notes.size})" }
    /** Whoever only reads gets this at once, also while the file is being written. */
    @Volatile private var read: Shelf? = null

    /** Null while it cannot be read, as before the first unlock. */
    fun shelf(): Shelf? = read ?: synchronized(this) { read ?: runCatching { open() }.getOrNull()?.also { read = it } }

    private val turns = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** When the owner deleted the map of [app] last, on the clock of the looks, or 0. What was on its way before that is not kept: Delete wins. */
    fun turn(app: String) = turns[app] ?: 0L

    private fun open(): Shelf {
        if (!file.exists()) return Shelf(emptyList(), emptySet())
        require(file.length() in 1..ROOM)
        return DataInputStream(ByteArrayInputStream(sealer.open(file.readBytes()))).use { from ->
            fun <T> many(most: Int = MANY, one: () -> T) = List(from.readInt().also { require(it in 0..most) }) { one() }
            fun word() = from.readUTF()
            val form = from.readInt().also { require(it in 1..FORM) }
            val gone = many { word() }.toSet()
            // Until 4.17 a map was one text, with the lines that were not seen again.
            if (form == 1) return Shelf(many { OwnMap.read(word(), word(), word(), from.readLong(), word(), word().also { many(OwnMap.MOST) { from.readInt() } }, many { word() }.toSet()) }, gone)
            val maps = many { OwnMap(word(), word(), word(), many { page(from) }, many { word() }, word(), word(), many { word() }.toSet()).let { map ->
                // 4.19.0 did not write down the version of the run. It is that of the page a run or use saw last.
                val run = if (form == 2) map.pages.filter { it.byRun }.maxByOrNull { it.at }?.version.orEmpty() else word()
                // Until 4.20.5 the day of the run was not written down.
                map.copy(run = run, ran = if (form < 4) OwnMap.ran(map.pages, run) else from.readLong())
            } }
            Shelf(maps, gone, many { MapNote(word(), word(), many { word() to from.readBoolean() }, from.readLong()) })
        }
    }

    private fun page(from: DataInputStream): OwnPage {
        fun <T> many(one: () -> T) = List(from.readInt().also { require(it in 0..NAMES) }) { one() }
        fun word() = from.readUTF()
        return OwnPage(from.readInt(), word(), OwnPage.Kind.valueOf(word()), many { PageName(word(), MapLabel.Kind.valueOf(word()), from.readBoolean(), from.readBoolean()) }, many { word() to from.readInt() },
            word(), word(), from.readInt(), word(), word(), from.readLong(), from.readBoolean(), from.readInt(), word())
    }

    private fun page(to: DataOutputStream, page: OwnPage) = with(page) {
        to.writeInt(id); to.writeUTF(name); to.writeUTF(kind.name)
        names.take(NAMES).let { some -> to.writeInt(some.size); some.forEach { to.writeUTF(it.text); to.writeUTF(it.kind.name); to.writeBoolean(it.below); to.writeBoolean(it.shown) } }
        leads.take(NAMES).let { some -> to.writeInt(some.size); some.forEach { to.writeUTF(it.first); to.writeInt(it.second) } }
        to.writeUTF(address); to.writeUTF(tab); to.writeInt(from); to.writeUTF(version); to.writeUTF(lower); to.writeLong(at); to.writeBoolean(byRun); to.writeInt(used); to.writeUTF(old)
    }

    private fun write(next: Shelf) {
        require(next.maps.size <= MANY && next.gone.size <= MANY)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { to ->
            fun words(all: Collection<String>) = all.take(MANY).let { some -> to.writeInt(some.size); some.forEach(to::writeUTF) }
            to.writeInt(FORM)
            words(next.gone)
            to.writeInt(next.maps.size)
            for (map in next.maps) {
                listOf(map.title, map.app, map.called).forEach(to::writeUTF)
                to.writeInt(map.pages.size)
                map.pages.forEach { page(to, it) }
                words(map.tabs)
                to.writeUTF(map.head); to.writeUTF(map.tail)
                words(map.skipped)
                to.writeUTF(map.run); to.writeLong(map.ran)
            }
            next.notes.takeLast(MANY).let { some -> to.writeInt(some.size); some.forEach { note -> to.writeUTF(note.app); to.writeUTF(note.title); to.writeInt(note.lines.size); note.lines.forEach { (line, ended) -> to.writeUTF(line); to.writeBoolean(ended) }; to.writeLong(note.run) } }
        }
        val sealed = sealer.seal(bytes.toByteArray())
        require(sealed.size <= ROOM)
        val fresh = File(file.path + ".new")
        try {
            java.io.FileOutputStream(fresh).use { it.write(sealed); it.fd.sync() }
            check(fresh.renameTo(file))
        } finally { fresh.delete() }
        read = next
    }

    private fun now() = checkNotNull(shelf()) { "The maps cannot be read" }

    /** Takes the place of an earlier one of the same app. */
    @Synchronized fun save(map: OwnMap) = ran(map.app, map.copy(turn = turn(map.app)), null)

    /** An app is done: its map counts at once, and what there is to tell waits for the owner's OK, also after a restart. [map] null, or begun before the
     * owner deleted that app's map: the shelf stays as it is. */
    @Synchronized fun ran(app: String, map: OwnMap?, note: MapNote?) = now().let { old ->
        val new = map?.takeIf { it.turn >= turn(app) }?.copy(turn = 0)
        val told = note?.takeIf { it !in old.notes }
        if (new != null || told != null) write(Shelf(if (new == null) old.maps else old.maps.filter { it.app != app } + new, old.gone, old.notes.filter { told == null || told.run == 0L || it.app != app || it.run != told.run } + listOfNotNull(told?.takeIf { it.lines.isNotEmpty() }))) }

    /** What use brought to [old]. False: another one stands there by now, such as that of a run, and this one is left out. */
    @Synchronized fun grew(old: OwnMap?, map: OwnMap): Boolean {
        val there = now().maps.firstOrNull { it.app == map.app }
        // The map that came with the app stands in no shelf. It has no day.
        if (map.turn < turn(map.app) || if (there != null) there != old else old != null && old.at > 0) return false
        ran(map.app, map, null)
        return true
    }

    /** The owner tapped OK. */
    @Synchronized fun told() = now().let { if (it.notes.isNotEmpty()) write(Shelf(it.maps, it.gone)) }

    /** The owner's own map of [app], or else the one that came with the app, called [shipped]: that stays away, also in later versions. */
    @Synchronized fun delete(app: String, shipped: String?) = now().let { old ->
        turns[app] = maxOf(System.nanoTime() / 1_000_000, turn(app) + 1)
        if (old.maps.any { it.app == app }) write(Shelf(old.maps.filter { it.app != app }, old.gone, old.notes))
        else if (shipped != null) write(Shelf(old.maps, old.gone + shipped, old.notes))
    }

    /** For tests and the lab: as if nothing was ever made or deleted. */
    @Synchronized internal fun clear() { file.delete(); read = null }

    private companion object {
        const val FORM = 4
        const val ROOM = 8_388_608L
        const val MANY = 200
        const val NAMES = 500
    }
}
