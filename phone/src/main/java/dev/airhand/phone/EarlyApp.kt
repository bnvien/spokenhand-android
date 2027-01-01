package dev.airhand.phone

/**
 * While the owner is still speaking: which app is already certain to be opened for them, or none. One question to the decision model
 * they have chosen ([QuickModel]), in the same words for both. It gets the words so far, the title of the app in front and the names of the
 * phone's apps, and it can only choose one of those names.
 */
internal object EarlyApp {
    /** [app]: as the phone's list names it, or null for none. */
    class Answer(val app: String?, val sure: Double) {
        /** Sure enough to open it. */
        fun certain(model: QuickModel) = app?.takeIf { sure >= limit(model) }
    }

    /** The limits belong to the words of the question. From here on none of the invented sentences opened a wrong app: Gemini 132, opening
     * 74 of 86 that may; Luna 47, opening 10 of 29. */
    fun limit(model: QuickModel) = when (model) { QuickModel.LUNA -> 0.7; QuickModel.GEMINI -> 0.8 }

    private const val NAME = "app"
    private const val APP = "open "
    private const val NONE = "none"
    /** What is certain stands near the end as well as at the beginning, so of a long speech the last words are kept. */
    private const val WORDS = 1_000

    fun body(words: String, front: String, apps: List<String>, model: QuickModel): Map<String, Any?> = model.body(
        linkedMapOf("words_so_far" to words.takeLast(WORDS), "front_app" to front),
        listOf(QuickModel.Question(NAME, QuickChoice.text("early"),
            offered(apps, words).associate { APP + it to QuickChoice.text("early_app").replace("{app}", it) } + (NONE to QuickChoice.text("early_none")))))

    fun offered(apps: List<String>, words: String) = QuickChoice.offered(apps, words)

    /** Only an app that was offered counts, and only a whole number between 0 and 1. */
    fun read(reply: Map<String, Any?>, apps: List<String>, model: QuickModel): Answer {
        val chosen = model.answers(reply)[NAME]?.takeIf { it["type"] == "choice" }
        val name = chosen?.get("choice") as? String ?: NONE
        val sure = (chosen?.get("confidence") as? Number)?.toDouble()?.takeIf { it in 0.0..1.0 } ?: 0.0
        return Answer(name.removePrefix(APP).takeIf { name.startsWith(APP) && it in apps }, sure)
    }
}
