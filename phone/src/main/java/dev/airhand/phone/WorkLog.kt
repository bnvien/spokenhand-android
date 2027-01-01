package dev.airhand.phone

/**
 * What a running request found, kept for the questions that follow it. The planner writes the facts in its notes as
 * it goes; the phone adds what it knows for certain: the pages it was on and the ways that failed. [SessionThread] keeps
 * it. Untrusted earlier text like the rest of the thread: never permission, a recipient or a source for a final action.
 */
internal interface WorkLog {
    /** Facts in the planner's words, one a line. */
    fun noted(facts: String)
    fun seen(view: ScreenView)
    /** Facts are being collected in [app], or the request before this one collected some there. */
    fun gathering(app: String): Boolean
    /** A step the phone turned down, and why. */
    fun failed(way: String)
}

internal object Notes {
    /** One request's notes for its own next steps. */
    const val MOST = 2_000

    /** [old] with [new] after it. A line said again counts once, at its newest place. The oldest lines go first. */
    fun join(old: String, new: String, most: Int = MOST): String {
        val fresh = lines(new)
        val all = lines(old).filter { line -> fresh.none { line in it } } + fresh
        var from = 0
        while (from < all.size - 1 && all.drop(from).sumOf { it.length + 1 } > most) from++
        return all.drop(from).joinToString("\n").takeLast(most)
    }

    fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
}
