package dev.airhand.phone

/** Android may accept a semantic click without activating the control. Only an
 * ordinary single tap may fall back to touch, and at most once per decision. */
internal object TapDispatch {
    fun run(act: Act.Tap, before: ScreenView, item: ScreenItem, finalStep: Boolean,
            clickable: Boolean, click: () -> Boolean, touch: () -> Boolean,
            observe: (Boolean) -> Done, recheck: () -> ScreenView?, log: (String) -> Unit): Done {
        val fallbackAllowed = !finalStep && act.playbackPause == null && !act.double &&
            !(item.checked != null && DeviceIdentifiers.settingsPackage(before.app)) &&
            !AgentGate.settingsDestination(before, item) &&
            // The touch goes to the centre. A button there that sends or deletes was neither meant nor announced.
            AgentGate.centred(before, item)?.let { AgentGate.finalInPlan(before, Act.Tap(it.ref)) } != true

        fun touchOnce(reason: String): Done {
            val ok = touch()
            val method = if (reason == "none") "touch" else "click+touch"
            log("Tap method=$method fallback=$reason accepted=$ok")
            return observe(ok)
        }

        if (act.double && act.playbackPause == null) {
            val ok = touch()
            log("Tap method=double_touch fallback=none accepted=$ok")
            return observe(ok)
        }
        if (!clickable && fallbackAllowed) return touchOnce("none")
        val accepted = clickable && click()
        if (!accepted && fallbackAllowed) return touchOnce("refused_click")
        val result = observe(accepted)
        if (accepted && fallbackAllowed && result is Done.Unchanged && item.enabled &&
            !item.secret && item.area.size == 4 && samePage(before, result.view) &&
            recheck()?.let { samePage(before, it) } == true) {
            return touchOnce("unchanged_click")
        }
        val method = if (clickable) "click" else "none"
        log("Tap method=$method fallback=none accepted=$accepted")
        return result
    }

    // An unchanged signature alone misses window switches and changes to enabled
    // state. Dense lists can be partial, so also compare the rows past the limit.
    private fun samePage(before: ScreenView, after: ScreenView) =
        !after.secret && !after.unreadable && before.window == after.window && before.panes == after.panes &&
            before.beyond == after.beyond && before.cut == after.cut && AgentExecutor.sameScreen(before, after)

    /** Describe only the area the tap addressed. A changing label elsewhere is
     * not evidence that the target responded. Keep window and keyboard changes. */
    fun changedNear(ref: Int, before: ScreenView, after: ScreenView): Boolean {
        if (before.app != after.app || before.window != after.window || before.dialog != after.dialog ||
            before.panes != after.panes || before.keyboard != after.keyboard || after.unreadable) return true
        val box = before.items.singleOrNull { it.ref == ref }?.area?.takeIf { it.size == 4 } ?: return true
        fun nearby(view: ScreenView) = view.items.filter {
            val a = it.area
            a.size == 4 && a[0] < box[2] && a[2] > box[0] && a[1] < box[3] && a[3] > box[1]
        }.map { it.copy(ref = 0, within = null) }
        return nearby(before) != nearby(after)
    }
}
