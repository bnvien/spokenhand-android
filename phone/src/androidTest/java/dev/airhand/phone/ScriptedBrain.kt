package dev.airhand.phone

/**
 * A Brain with fixed rules and no network: each call picks the next step from what is on the screen.
 * It records how long Airhand's hands took to look and act before each decision.
 */
internal class ScriptedBrain(private val rule: ScriptedBrain.(ScreenView) -> Decision) : Brain {
    override val info = EngineInfo(Part.BRAIN, "scripted", "Scripted", runs = Runs.PHONE)
    val timings = mutableListOf<String>()
    val state = mutableMapOf<String, Any>()
    /** State before the last decision, and the history it was made after, to undo a decision that was discarded. */
    private var before: Map<String, Any>? = null
    private var after: Turn? = null
    var calls = 0
    var apps: List<String> = emptyList()

    override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                      permit: AccessWindow, run: String): Decision {
        calls++
        this.apps = apps
        // No step happened since the last decision, so it was a speculative answer the run threw away.
        if (before != null && history.lastOrNull() === after) { state.clear(); state.putAll(before!!) }
        before = state.toMap()
        after = history.lastOrNull()
        // Stand-in for a model's thinking time. A cancelled speculative call stops early.
        val until = android.os.SystemClock.uptimeMillis() + thinkMs
        while (android.os.SystemClock.uptimeMillis() < until && permit.active()) Thread.sleep(20)
        val hands = PhoneService.active?.agentHands
        val started = android.os.SystemClock.uptimeMillis()
        // The numbers belong to the step before this decision: check look, pointer wait, action, settle.
        return rule(view).also { timings += "${view.appName}/${view.items.size} look=${hands?.lastLookMs} wait=${hands?.lastWaitMs} act=${hands?.lastActMs} settle=${hands?.lastSettleMs} picture=${view.picture?.size ?: 0} decide=${android.os.SystemClock.uptimeMillis() - started} > ${it.note}" }
    }

    fun ScreenView.find(predicate: (ScreenItem) -> Boolean) = items.firstOrNull(predicate)
    fun ScreenView.text(t: String) = find { it.text.equals(t, true) }
    fun ScreenView.starts(t: String) = find { it.text.startsWith(t, true) }
    fun open(app: String) = Decision(Act.OpenApp(app), "Opening $app")
    fun tap(item: ScreenItem, note: String, effect: Effect = Effect.NONE) = Decision(Act.Tap(item.ref), note, effect)
    fun type(item: ScreenItem, text: String, submit: Boolean = false) = Decision(Act.Type(item.ref, text, submit), "Typing $text")
    fun finish(evidence: ScreenItem, summary: String) = Decision(Act.Finish(summary, evidence.text), summary)
    fun wait() = Decision(Act.Wait, "Waiting for the screen")
    fun back() = Decision(Act.Back, "Going back")
    fun give(reason: String) = Decision(Act.GiveUp(reason), reason)

    companion object {
        /** Thinking time for every decision, set by the probe. */
        @Volatile var thinkMs = 0L
        val goals = mapOf(
            "alarm" to "Set an alarm for 7:00 PM in Clock",
            "alarm-8" to "Set an alarm for 8:00 PM in Clock",
            "dark-on" to "Turn on dark theme in Settings",
            "dark-off" to "Turn off dark theme in Settings",
            "point-dark" to "Where do I turn on dark theme?",
            "chrome" to "Open example.com in Chrome",
            "contact" to "Create a contact named Airhand Labtest",
            "maps" to "Search for coffee in Maps",
            "labmail" to "Open Lab Mail",
            "frontname" to "Say which app is in front",
            "alarms-show" to "Show me the alarms I've got",
            "labchat-touch" to "In Lab Chat text Ari Lane Running late",
            "labchat-digits" to "In Lab Chat text Ari Lane 7241",
            "fields" to "Say what the fields on this page hold",
            "version" to "What Android version is this phone on? Check in Settings",
            "network" to "Open Network and internet settings",
        )

        fun forTask(task: String): ScriptedBrain = ScriptedBrain(when (task) {
            "alarm", "alarm-8" -> { v ->
                val hour = if (task == "alarm") "7" else "8"
                val time = "$hour:00 PM"
                when {
                    v.app != "com.google.android.deskclock" -> open("Clock")
                    v.text(time) != null && v.text("Select time") == null -> finish(v.text(time)!!, "Alarm set for $time")
                    v.text("Select time") != null -> {
                        val am = v.text("PM")
                        when {
                            state["hour"] == null -> v.text(hour)?.let { state["hour"] = true; tap(it, "Choosing $hour") } ?: wait()
                            am != null && am.checked == false && am.selected.not() && state["am"] == null ->
                                { state["am"] = true; tap(am, "Choosing PM") }
                            else -> v.text("OK")?.let { tap(it, "Saving the alarm", Effect.CHANGE) } ?: wait()
                        }
                    }
                    v.find { it.text.contains("Add alarm", true) } != null ->
                        tap(v.find { it.text.contains("Add alarm", true) }!!, "Adding an alarm")
                    v.starts("Alarms")?.takeIf { it.tappable } != null -> tap(v.starts("Alarms")!!, "Opening alarms")
                    else -> give("No alarm controls")
                }
            }
            "dark-on", "dark-off" -> { v ->
                val on = task == "dark-on"
                val toggle = v.find { it.checked != null && it.text.contains("Dark theme", true) }
                when {
                    v.app != "com.android.settings" -> open("Settings")
                    toggle != null && toggle.checked == on -> finish(toggle, if (on) "Dark theme is on" else "Dark theme is off")
                    toggle != null -> tap(toggle, if (on) "Turning on dark theme" else "Turning off dark theme", Effect.CHANGE)
                    v.find { it.tappable && it.text.startsWith("Display") } != null ->
                        tap(v.find { it.tappable && it.text.startsWith("Display") }!!, "Opening Display")
                    v.find { it.scrollable } != null && (state["scrolls"] as? Int ?: 0) < 3 -> {
                        state["scrolls"] = (state["scrolls"] as? Int ?: 0) + 1
                        Decision(Act.Scroll(v.find { it.scrollable }!!.ref, Direction.DOWN), "Looking for Display")
                    }
                    else -> back()
                }
            }
            "point-dark" -> { v ->
                // Goes to the page, then shows the switch and leaves it alone.
                val toggle = v.find { it.checked != null && it.text.contains("Dark theme", true) }
                val row = v.find { it.tappable && it.text.startsWith("Display") }
                when {
                    v.app != "com.android.settings" -> open("Settings")
                    toggle != null -> Decision(Act.Point(toggle.ref, "Dark theme is here"), "Dark theme is here",
                        following = listOf(finish(toggle, "Tap this switch to turn on dark theme.").copy(note = "Answering")))
                    row != null -> tap(row, "Opening Display")
                    v.find { it.scrollable } != null && (state["scrolls"] as? Int ?: 0) < 3 -> {
                        state["scrolls"] = (state["scrolls"] as? Int ?: 0) + 1
                        Decision(Act.Scroll(v.find { it.scrollable }!!.ref, Direction.DOWN), "Looking for Display")
                    }
                    else -> back()
                }
            }
            "version", "network" -> { v ->
                // Like the paid model: Settings may reopen on an inner page, so go up first, then find the row.
                // The row is the control that opens the page. The opened page shows the same words as its title,
                // which is not a control: tapping it, or going up from the page, never finds the answer.
                val row = if (task == "version") "About emulated device" else "Network & internet"
                val goal = if (task == "version") v.starts("Android version") else v.starts("Internet")
                val up = v.find { it.text == "Navigate up" || it.hint == "Navigate up" }
                val entry = v.find { it.tappable && it.text.startsWith(row, true) }
                val opened = state["row"] != null
                val unreadable = v.items.singleOrNull()?.text?.let { "can't read" in it || it == PrivateScreens.NOTE } == true
                val scrolls = state[if (opened) "pageScrolls" else "scrolls"] as? Int ?: 0
                when {
                    v.app != "com.android.settings" -> open("Settings")
                    unreadable -> Decision(Act.Back, "Going back from a page I can't read")
                    goal != null && opened -> finish(goal, "${goal.text.take(40)} shown")
                    !opened && entry != null -> { state["row"] = true; tap(entry, "Opening ${row}") }
                    !opened && up != null && state["up"] == null -> { state["up"] = true; tap(up, "Going up") }
                    v.find { it.scrollable } != null && scrolls < 4 -> {
                        state[if (opened) "pageScrolls" else "scrolls"] = scrolls + 1
                        Decision(Act.Scroll(v.find { it.scrollable }!!.ref, Direction.DOWN),
                            if (opened) "Looking for ${if (task == "version") "Android version" else "Internet"}" else "Looking for ${row}")
                    }
                    else -> give("No ${row}")
                }
            }
            "labchat-touch" -> { v ->
                // A final send that the person's touch must stop after the notice. Lab Chat is synthetic.
                val field = v.find { it.editable }
                val send = v.text("Send")
                when {
                    v.appName != "Lab Chat" -> open("Lab Chat")
                    field == null -> v.text("Ari Lane")?.let { tap(it, "Opening Ari Lane") } ?: give("No Ari Lane")
                    field.text != "Running late" -> type(field, "Running late")
                    send != null -> tap(send, "Sending to Ari Lane", Effect.COMMIT).copy(kind = AgentGate.Kind.SEND)
                    else -> give("No Send button")
                }
            }
            "labchat-digits" -> { v ->
                // Airhand's own short number stays readable in its field and can be sent. Lab Chat is synthetic.
                val field = v.find { it.editable }
                val send = v.text("Send")
                when {
                    PrivateScreens.told(v) -> give("The page closed")
                    state["sent"] != null -> v.text("Sent")?.let { finish(it, "Sent 7241") } ?: give("No receipt")
                    v.appName != "Lab Chat" -> open("Lab Chat")
                    field == null -> v.text("Ari Lane")?.let { tap(it, "Opening Ari Lane") } ?: give("No Ari Lane")
                    field.text == "7241" && send != null -> { state["sent"] = true; tap(send, "Sending to Ari Lane", Effect.COMMIT).copy(kind = AgentGate.Kind.SEND) }
                    state.put("typed", true) == null -> type(field, "7241")
                    else -> give("The field shows something else")
                }
            }
            "fields" -> { v ->
                val filled = v.items.filter { it.editable && it.text.isNotEmpty() }
                when {
                    PrivateScreens.told(v) -> give("Closed: ${v.items.single().text.take(40)}")
                    filled.isEmpty() -> give("Open without a filled field")
                    else -> finish(filled.first(), "Open: " + filled.joinToString { "${it.hint}=${it.text}" })
                }
            }
            "frontname" -> { v -> give("Front app is ${v.appName}") }
            "alarms-show" -> { v ->
                when {
                    v.app != "com.google.android.deskclock" -> open("Clock")
                    // The Alarms tab is on every Clock tab. Only the selected one shows the alarms.
                    v.find { it.text == "Alarms" && it.selected } != null -> finish(v.find { it.text == "Alarms" && it.selected }!!, "Clock shows the alarms")
                    v.find { it.text == "Alarms" && it.tappable } != null && state.put("tab", true) == null ->
                        tap(v.find { it.text == "Alarms" && it.tappable }!!, "Opening the Alarms tab")
                    else -> give("No alarms list")
                }
            }
            "labmail" -> { v ->
                // Checks the name reported for one of several launcher icons in the same package.
                if ("Lab Mail" !in apps) give("Lab names offered: " + apps.filter { "Lab" in it }.joinToString())
                else if (state["opened"] == null) { state["opened"] = true; open("Lab Mail") }
                else finish(v.items.first(), "Front app is ${v.appName}")
            }
            "chrome" -> { v ->
                val field = v.find { it.editable }
                val bar = v.find { it.tappable && (it.text + it.hint).contains("Search or type", true) }
                when {
                    v.app != "com.android.chrome" -> open("Chrome")
                    v.text("Example Domain") != null -> finish(v.text("Example Domain")!!, "Chrome shows Example Domain")
                    // Retry when the typing was refused; stop once the field holds the address.
                    field != null && !field.text.contains("example.com") -> type(field, "example.com", submit = true)
                    bar != null -> tap(bar, "Opening the address bar")
                    v.text("Stay signed out") != null -> tap(v.text("Stay signed out")!!, "Skipping Chrome sign-in")
                    v.text("No thanks") != null -> tap(v.text("No thanks")!!, "Skipping the offer")
                    else -> wait()
                }
            }
            "contact" -> { v ->
                val first = v.find { it.editable && it.hint.contains("First name", true) }
                val last = v.find { it.editable && it.hint.contains("Last name", true) }
                when {
                    v.app != "com.google.android.contacts" -> open("Contacts")
                    v.text("Airhand Labtest") != null && first == null -> finish(v.text("Airhand Labtest")!!, "Contact saved")
                    first != null && first.text != "Airhand" -> type(first, "Airhand")
                    last != null && last.text != "Labtest" -> type(last, "Labtest")
                    first != null -> v.text("Save")?.let { tap(it, "Saving the contact", Effect.CHANGE) } ?: wait()
                    v.find { it.tappable && it.text.contains("Create contact", true) } != null ->
                        tap(v.find { it.tappable && it.text.contains("Create contact", true) }!!, "Creating a contact")
                    else -> give("No contact form")
                }
            }
            "maps" -> { v ->
                val field = v.find { it.editable }
                val result = v.find { !it.editable && it.text.contains("coffee", true) && it.area[1] > 150 }
                when {
                    v.app != "com.google.android.apps.maps" -> open("Maps")
                    state["typed"] != null && result != null -> finish(result, "Maps shows coffee results")
                    field != null && state["typed"] == null -> { state["typed"] = true; type(field, "coffee", submit = true) }
                    v.find { it.tappable && it.area[0] < 60 && it.area[1] < 130 && it.area[3] < 160 } != null ->
                        tap(v.find { it.tappable && it.area[0] < 60 && it.area[1] < 130 && it.area[3] < 160 }!!, "Opening Maps search")
                    else -> wait()
                }
            }
            else -> error("Unknown task")
        })
    }
}
