package dev.airhand.phone

/** The planner of the saved choice, for lab runs that start a request without a call. */
internal object AgentEngines {
    /** Null when screen sharing is off or the key is missing. */
    fun brain(app: PhoneApp): Brain? {
        if (!app.shareScreen || !app.vault.configured) return null
        return runCatching { Engines.brain(Engines.choice(app.engineChoice ?: Engines.FIRST_TRY, app.plannerChoice).brain, app) }.getOrNull()
    }
}
