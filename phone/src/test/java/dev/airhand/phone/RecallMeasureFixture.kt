package dev.airhand.phone

import java.io.File
import java.time.OffsetDateTime
import java.time.ZoneId
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The phone side of a script that is not in this repository. Runs only when asked. Reads synthetic past sessions and the
 * planner's chosen Recall words, saves the sessions through the real [ConversationArchive] (an in-memory store with
 * the same full-text rules as FTS4) and writes the exact step texts and untrusted_memory blocks the phone would send.
 */
class RecallMeasureFixture {
    @Test fun writeRecallFixture() {
        val input = System.getenv("AIRHAND_RECALL_FIXTURE")
        assumeTrue(input != null)
        val spec = checkNotNull(EngineJson.read(File(input).readText()))
        val zone = ZoneId.of(spec["zone"] as String)
        val now = spec["now"] as String
        val store = FakeArchiveStore()
        val key = MemoryKey(ByteArray(MemoryKey.SIZE) { (it * 7).toByte() })
        val archive = ConversationArchive({ ArchiveOpen.Ready(store, key) }, { true }, null, { it() },
            now = { OffsetDateTime.parse(now).toInstant().toEpochMilli() }, zone = { zone }, log = {})
        for (s in spec["sessions"] as List<*>) {
            val session = s as Map<*, *>
            val start = OffsetDateTime.parse(session["start"] as String).toInstant().toEpochMilli()
            var clock = 0L
            val t = SessionTranscript(wall = { start }, clock = { clock })
            for (e in session["entries"] as List<*>) {
                val (owner, text) = (e as List<*>).let { it[0] as Boolean to it[1] as String }
                clock += 20_000
                if (owner) t.owner(text) else t.airhand(text)
            }
            check(archive.save(t.snapshot()) == true)
        }
        val blocks = (spec["queries"] as List<*>?).orEmpty().associate { q ->
            val query = q as Map<*, *>
            val found = archive.recall((query["words"] as List<*>).map { it as String }, query["from"] as String,
                query["to"] as String, null)
            query["id"] as String to mapOf("status" to found.status, "block" to found.block, "sessions" to found.sessions,
                "entries" to found.entries)
        }
        val apps = listOf("Calendar", "Chrome", "Clock", "Contacts", "Files", "Gmail", "Maps", "Messages", "Phone",
            "Photos", "Settings", "YouTube")
        val home = ScreenView("com.google.android.apps.nexuslauncher", "Home", listOf(
            ScreenItem(1, "button", "Maps", area = listOf(60, 1500, 260, 1700)),
            ScreenItem(2, "button", "Chrome", area = listOf(300, 1500, 500, 1700)),
            ScreenItem(3, "button", "Messages", area = listOf(540, 1500, 740, 1700)),
            ScreenItem(4, "button", "Calendar", area = listOf(780, 1500, 980, 1700)),
            ScreenItem(5, "field", "Search", area = listOf(60, 1800, 1020, 1900))), id = 1)
        val goals = (spec["goals"] as List<*>).map { it as String }
        val first = goals.associateWith { goal -> asked(goal, now, home, emptyList(), apps) }
        // After a Recall: its turn in the history and the block in untrusted_memory, as AgentLoop sends them.
        val recalled = Turn(Decision(Act.Recall(listOf("x"), "", ""), "Remembering"), "@@STATUS@@")
        val second = goals.associateWith { goal ->
            asked(goal, now, home.copy(memory = "\"@@MEMORY@@\""), listOf(recalled), apps) }
        val out = File(spec["out"] as String)
        out.writeText(EngineJson.write(mapOf("now" to now, "template" to liveTemplate(),
            "old_template" to (spec["old_template"] ?: ""), "steps" to first, "after_recall" to second, "blocks" to blocks)))
    }
}
