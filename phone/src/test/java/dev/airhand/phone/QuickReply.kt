package dev.airhand.phone

/** What the decision model answers, as the company of [model] writes it. [app]: the one to open. [needs]: how likely each skill is needed.
 * [map]: the title of the mapped app the request names, or "none". */
internal fun quickReply(move: String, sure: Double = 0.95, app: String? = null, model: QuickModel = QuickModel.LUNA, needs: List<Pair<String, Double>> = emptyList(), map: String? = null, mapSure: Double = 0.95): Map<String, Any?> {
    val choice = mapOf("type" to "choice", "choice" to if (app == null) move else "open $app", "confidence" to sure)
    val named = map?.let { mapOf("type" to "choice", "choice" to if (it == "none") it else "app $it", "confidence" to mapSure) }
    return mapOf("answers" to when (model) {
        QuickModel.LUNA -> needs.map { (name, yes) -> mapOf("type" to "predicate", "name" to name, "probability" to yes) } + listOfNotNull(named?.plus("name" to "map")) + (choice + ("name" to "move"))
        QuickModel.GEMINI -> needs.associate { (name, yes) -> name to mapOf("type" to "noul", "noul" to yes, "confidence" to 0.99) } + listOfNotNull(named?.let { "map" to it }) + ("move" to choice)
    })
}

/** An answer that is there before the planner is asked. [apps]: the list it chose from. */
internal fun quickAnswer(move: String, app: String? = null, sure: Double = 0.95, apps: List<String> = listOfNotNull(app), model: QuickModel = QuickModel.LUNA): QuickChoice.Asked {
    val asked = checkNotNull(QuickChoice(emptyList(), { emptyList() }, true, { apps }, model) { _, _ -> quickReply(move, sure, app, model) }
        .begin("do it", { "Lab" }, null, true, AccessWindow.agent({ 1L }) { true }))
    val until = System.nanoTime() + 5_000_000_000
    while (asked.answer == null) { check(System.nanoTime() < until) { "No answer" }; Thread.sleep(1) }
    return asked
}
