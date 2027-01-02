package dev.airhand.phone

/** In a call, where the owner can be asked about a final step. */
internal fun AgentExecutor.inACall() = forRun("run", LiveApproval().apply { voiceExchange = ReviewExchange() })

/** [step] as it is done in a call: the owner is asked, [between] happens, and they say yes. What is not asked about ends with its first answer. */
internal fun AgentExecutor.withAYes(view: ScreenView, step: Decision, words: List<String>, between: (HeldStep) -> Unit = {}, current: () -> Boolean = { true }): Done {
    val first = execute(words.last(), view, emptyList(), step, words, current = current)
    val held = asks ?: return first
    check(first is Done.Refused && first.untouched) { "Done without a yes: $first" }
    between(held)
    agreed = held
    return execute(words.last(), view, emptyList(), step, words, current = current)
}
