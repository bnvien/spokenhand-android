package dev.airhand.phone

internal object PostDelete {
    /** Airhand's own test apps, only in a debug (testbed) build. The personal build never trusts a package name,
     * since any app can be installed under this one. Another app's window shown with it ends the leniency. */
    fun lab(view: ScreenView) = BuildConfig.DEBUG && view.app == LAB && !view.foreign

    const val LAB = "dev.airhand.lab"

    fun applies(kind: AgentGate.Kind) = kind == AgentGate.Kind.POST || kind == AgentGate.Kind.DELETE
}
