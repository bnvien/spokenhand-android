package dev.airhand.phone

/** The lock around a final tap that the owner has said yes to, held open for [ms] as if Android took its time. Gives whether the tap would have gone out. */
internal fun FinalGate.held(ms: Long = 2_000): Boolean {
    val view = ScreenView("lab", "Lab", emptyList())
    val facts = ActionFacts("Lab", AgentGate.Kind.OTHER, "Go", emptyList(), emptyList(), emptyList())
    return run(HeldStep(Decision(Act.Tap(1), "Doing it", Effect.COMMIT), facts, view, "", ""), facts, { true }) { valid ->
        val end = android.os.SystemClock.elapsedRealtime() + ms
        while (valid() && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(20)
        if (valid()) Done.Changed(view) else Done.Refused(Hands.CHANGED, untouched = true)
    } is Done.Changed
}

/** The action that is on its way. */
internal val FinalGate.ticket get() = (FinalGate::class.java.getDeclaredField("current").apply { isAccessible = true }.get(this) as java.util.concurrent.atomic.AtomicReference<*>).get() as FinalGate.Ticket?
