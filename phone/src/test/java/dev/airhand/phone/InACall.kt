package dev.airhand.phone

/** The real lock, with an icon that is always there. [drawing]: what happens while it is drawn for a final tap. */
internal fun inertSpeech(available: () -> Boolean = { true }, timing: (String) -> Unit = {}, window: ReadbackWindow = ReadbackWindow(), drawing: (ReadbackWindow.Ticket) -> Unit = {}): SpokenFinal {
    return SpokenFinal(window, { 0L }, { window.stopFrame(it, true, 0L); drawing(it); true }, available, timing = timing)
}

/** In a call, where the owner can be asked about a final step. */
internal fun AgentExecutor.inACall(run: String = "run") = forRun(run, LiveApproval().apply { voiceExchange = ReviewExchange() })

/** [step] as it is done in a call ([inACall]): the owner is asked, [between] happens, and they say yes. What is not asked about ends with its first answer. */
internal fun AgentExecutor.withAYes(view: ScreenView, step: Decision, words: List<String>, apps: List<String> = emptyList(), between: (HeldStep) -> Unit = {}, current: () -> Boolean = { true }): Done {
    val first = execute(words.last(), view, apps, step, words, current = current)
    val held = asks ?: return first
    check(first is Done.Refused && first.untouched) { "Done without a yes: $first" }
    between(held)
    return execute(words.last(), view, apps, step, words, agreed = held, current = current)
}

/** The decision model that reads every answer as a yes. */
internal val YES_TO_ALL: (HeldStep, Dialogue, AccessWindow) -> FinalAnswer.Said? = { _, _, _ -> FinalAnswer.Said.YES }

/** A request of a call in which the owner says yes to every final step they are asked about. [asked] gets each question before they answer. */
internal fun AgentLoop.withYeses(request: AgentLoop.Request, run: String = "run", asked: (String) -> Unit = {}): AgentResult {
    var result = start(request, run)
    while (result.state == AgentState.ASK && asksFirst) {
        asked(result.summary)
        result = resume("Yes", said = listOf(false to result.summary, true to "Yes"))
    }
    return result
}
internal fun AgentLoop.withYeses(goal: String, run: String = "run", words: List<String> = listOf(goal), asked: (String) -> Unit = {}) = withYeses(AgentLoop.Request(goal, words), run, asked)
