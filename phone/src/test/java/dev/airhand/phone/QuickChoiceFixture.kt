package dev.airhand.phone

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/** For a paid measurement on the Mac. With a file of invented cases it writes each model's request for each, and once the answers lie beside them, what
 * the phone would do with each: by a fixed pattern, by a move that passes every check, or nothing. Does nothing without its variable. */
class QuickChoiceFixture {
    @get:org.junit.Rule val pictures: org.junit.rules.TestRule = PicturesOn()

    @Test fun write() {
        val from = System.getenv("AIRHAND_QUICK_CASES")
        assumeTrue(from != null)
        val file = checkNotNull(EngineJson.read(File(checkNotNull(from)).readText()))
        val cases = (file["cases"] as List<*>).map { it as Map<*, *> }
        val apps = (file["apps"] as List<*>).map { it as String }
        val skills = QuickChoice.open(Skills.now(), dark = false)
        // The titles of invented maps, as the owner's own have them. A case takes the first [maps] of them, or all.
        val made = (file["maps"] as? List<*>)?.mapIndexed { n, title -> AppMap.of(OwnMap.read(title as String, "lab.app$n", title, 0, "", "HOME")) } ?: AppMaps.all
        val web = file["web"] == true
        fun maps(case: Map<*, *>) = made.take((case["maps"] as? Number)?.toInt() ?: made.size)
        for (model in QuickModel.entries) {
            val name = "$from.${model.name.lowercase()}"
            File("$name.out").writeText(cases.joinToString("\n") { case ->
                val facts = QuickChoice.facts(case["request"] as String, case["front_app"] as String, case["last_move"] as String?,
                    (case["before"] as? List<*>).orEmpty().map { it as Map<*, *> }.map { SaidBefore(it["words"] as String, (it["seconds"] as Number).toInt()) })
                EngineJson.write(QuickChoice.body(facts, skills, maps(case), true, apps, model, web))
            })
            val answers = File("$name.answers").takeIf { it.isFile }?.readLines() ?: continue
            File("$name.did").writeText(answers.withIndex().joinToString("\n") { (n, line) -> did(cases[n], QuickChoice.read(checkNotNull(EngineJson.read(line)), skills, maps(cases[n]), true, apps, model, web), apps) })
        }
    }

    private fun did(case: Map<*, *>, found: QuickChoice.Answer, apps: List<String>): String {
        val said = LocalMoves.said(case["request"] as String)
        val view = ScreenView("fixture.app", case["front_app"] as String, listOf(ScreenItem(1, "list", "", scrollable = true, area = listOf(0, 0, 1000, 1000))),
            window = "w", frame = FrameStamp(1, intArrayOf(1))).pictured()
        val moves = LastMove().apply { if (case["last_move"] != null) made(Act.Scroll(null, Direction.DOWN), view, view, listOf("before"), "r", quiet = true, again = false) }
        fun told(act: Act?) = when (act) { null -> ""; is Act.OpenApp -> "open_app:" + act.name; else -> act.toString() }
        val fixed = Reflexes.appShortcut(said)?.let { AppNames.choice(it, apps, listOf(said)) }?.selected?.let(Act::OpenApp)
            ?: Reflexes.directScroll(said, view, Reflexes.scrollOnly(said))?.let { Act.Scroll(null, it) }
            ?: (Reflexes.navigationOnly(said, view, apps) ?: Reflexes.settled(said, view, apps))?.act
        // Whatever the limit is, so that it can be chosen from these.
        val choice = if (found.move == "none") null else LocalMoves.choose(found.move, found.app, said, view, apps, moves, true)
        return EngineJson.write(linkedMapOf("fixed" to told(fixed), "move" to found.move, "sure" to found.moveSure, "app" to found.app, "usable" to found.usable,
            "needs" to found.sure, "web" to found.web, "map" to found.map?.title, "act" to told(choice?.step?.act), "why" to choice?.why))
    }
}
