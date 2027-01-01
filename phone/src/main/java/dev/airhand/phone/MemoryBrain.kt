package dev.airhand.phone

/** Attach the current book, if there is one to read, to each planner step without changing the owner's request for local actions. */
internal class MemoryBrain(private val inner: Brain, private val use: MemoryTurn.Use?,
                           private val decided: (String, Decision) -> Unit = { _, _ -> },
                           /** Told of each screen the planner is about to be asked about. */
                           private val seen: (ScreenView) -> Unit = {}) : Brain by inner {
    override val taskMemory get() = use

    override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                      permit: AccessWindow, run: String): Decision =
        inner.next(use?.plannerGoal(goal) ?: goal, view.also(seen), history, apps, permit, run).also { decided(run, it) }

    override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                      permit: AccessWindow, run: String, progress: BrainProgress): Decision =
        inner.next(use?.plannerGoal(goal) ?: goal, view.also(seen), history, apps, permit, run, progress).also { decided(run, it) }
}
