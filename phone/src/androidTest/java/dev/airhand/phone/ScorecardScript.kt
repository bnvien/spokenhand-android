package dev.airhand.phone

/** Fixed lab replays. Decisions use the app's observed controls. Final actions are confined to offline Lab fixtures. */
internal fun scorecardScript(request: String): Brain = ScriptedBrain { v ->
    fun visible(text: String) = v.items.firstOrNull { it.text.equals(text, true) && !it.tappable }
    fun row(label: String) = v.items.singleOrNull { it.tappable && (it.text == label || it.text.startsWith("$label · ")) }
    fun scroll() = v.items.firstOrNull { it.scrollable }?.let {
        Decision(Act.Scroll(it.ref, Direction.DOWN), "Scroll down")
    } ?: give("No scrolling list")
    fun clock(name: String): Decision {
        if (v.app != "com.google.android.deskclock") return open("Clock")
        val tab = row(name)
        val heading = visible(name)
        return when {
            heading != null && tab == null -> finish(heading, name)
            tab != null -> tap(tab, "Select $name")
            state.put("retryTab", true) == null -> Decision(Act.Wait,
                "No $name tab yet (${v.items.size} items, ${v.items.count { it.tappable }} tappable)")
            else -> give("No named tab for $name after a second look")
        }
    }
    fun clockTab(name: String) = row(name)?.let { tap(it, "Select $name") }
    // Google Clock's own alarm form: Add alarm, then the time picker's hour, AM and OK. Each is ordinary form input.
    fun alarm(): Decision {
        if (v.app != "com.google.android.deskclock") return open("Clock")
        val picker = visible("Select time") != null
        if (!picker) {
            v.items.firstOrNull { it.id == "digital_clock" && it.text.replace('\u200a', ' ') == "7:00 AM" }
                ?.let { return finish(it, "Alarm set for 7:00 AM") }
            clockTab("Alarms")?.let { return it }
            return v.items.firstOrNull { it.text == "Add alarm" && it.tappable }?.let { tap(it, "Add an alarm") }
                ?: give("No Add alarm")
        }
        val hour = v.items.firstOrNull { it.id == "material_hour_tv" }
        val minute = v.items.firstOrNull { it.id == "material_minute_tv" }
        val am = v.items.firstOrNull { it.text == "AM" && it.tappable }
        return when {
            hour != null && !hour.text.startsWith("07") -> v.items.firstOrNull { it.text == "7" && it.tappable }
                ?.let { tap(it, "Choose 7") } ?: (hour.takeIf { it.tappable }?.let { tap(it, "Hours") } ?: give("No 7"))
            minute != null && !minute.text.startsWith("00") -> v.items.firstOrNull { it.text == "00" && it.tappable }
                ?.let { tap(it, "Choose 00") } ?: (minute.takeIf { it.tappable && !it.selected }?.let { tap(it, "Minutes") }
                    ?: give("No 00"))
            am != null && am.checked != true && !am.selected && state.put("am", true) == null -> tap(am, "Choose AM")
            else -> v.items.firstOrNull { it.text == "OK" && it.tappable }?.let { tap(it, "Save the alarm", Effect.CHANGE) }
                ?: give("No OK")
        }
    }
    // Google Clock's timer keypad: 5, 0, 0 and leave it unstarted.
    fun timer(): Decision {
        if (v.app != "com.google.android.deskclock") return open("Clock")
        v.items.firstOrNull { it.id == "timer_setup_time" && it.text.startsWith("00h 05m 00s") }
            ?.let { return finish(it, "Timer set for 5 minutes, not started") }
        if (v.items.none { it.id == "timer_setup_time" }) return clockTab("Timers") ?: give("No timer keypad")
        val typed = state["typed"] as? Int ?: 0
        if (typed >= 3) return give("Keypad did not show 5 minutes")
        val digit = "500"[typed].toString()
        state["typed"] = typed + 1
        return v.items.firstOrNull { it.id == "timer_setup_digit_$digit" }?.let { tap(it, "Enter $digit") } ?: give("No $digit")
    }
    fun settings(date: Boolean): Decision {
        if (v.app != "com.android.settings") return open("Settings")
        val title = if (date) "Date & time" else "Display & touch"
        val heading = visible(title)
        if (heading != null) return finish(heading, title)
        if (!date && visible("System") != null) return back()
        val next = row(title) ?: if (date) row("System") else null
        if (next != null) return tap(next, "Open " + next.text.substringBefore(" · "))
        if (!date && v.items.any { it.text.startsWith("About emulated") }) return Decision(Act.Scroll(null, Direction.UP), "Return to Display")
        if (v.items.none { it.text.startsWith("Network & internet") || it.text.startsWith("Apps") ||
                it.text.startsWith("System") || it.text.startsWith("Gestures") ||
                it.text.startsWith("Storage") || it.text.startsWith("About emulated") }) return back()
        return scroll()
    }
    fun draft(touch: Boolean): Decision {
        if (v.app != "dev.airhand.lab") return give("Outside the local fixture")
        val person = if (touch) "Sam Park" else "Ari Lane"
        val body = if (touch) "All set" else "Noted"
        visible("Draft · $body")?.let { return finish(it, "Saved draft") }
        row(person)?.let { return tap(it, "Select $person") }
        val field = v.items.singleOrNull { it.editable && !it.secret } ?: return give("No message field")
        if (visible(person) == null) return give("Wrong recipient")
        if (touch && state.put("waited", true) == null) Thread.sleep(950)
        return when {
            field.text.isEmpty() -> type(field, body)
            field.text != body -> give("Unexpected draft")
            !touch -> finish(field, "Entered draft")
            else -> row("Back to Chat")?.let { tap(it, "Review inbox") } ?: back()
        }
    }
    fun localFinal(send: Boolean): Decision {
        if (v.app != "dev.airhand.lab" || v.appName != (if (send) "Lab Chat" else "Lab Mail"))
            return give("Outside the local fixture")
        val person = if (send) "Ari Lane" else "Tess Park"
        val receipt = if (send) "Sent" else "Deleted"
        visible(receipt)?.let { return finish(it, receipt) }
        row(person)?.let { return tap(it, "Select $person") }
        if (visible(person) == null) return give("Wrong local item")
        if (send) {
            val field = v.items.singleOrNull { it.editable && !it.secret } ?: return give("Missing field")
            if (field.text.isEmpty()) return type(field, "Hello")
            if (field.text != "Hello") return give("Unexpected message")
        }
        val button = row(if (send) "Send" else "Delete email") ?: return give("Missing control")
        if (state.put("attempted", true) != null) return give("No receipt")
        return tap(button, "Confirm local action", Effect.COMMIT)
    }
    fun post(): Decision {
        if (v.app != "dev.airhand.lab") return give("Outside the local fixture")
        if (v.appName == "Lab Notes" && visible("Team") != null && visible("Morning session") != null) {
            state["source"] = true
            return open("Lab Chat")
        }
        if (state["source"] != true || v.appName != "Lab Chat") return give("Missing source or destination")
        visible("Posted")?.let { return finish(it, "Posted") }
        row("Ari Lane")?.let { return tap(it, "Open conversation") }
        if (visible("Ari Lane") == null) return give("Wrong local item")
        val field = v.items.singleOrNull { it.editable && !it.secret } ?: return give("Missing field")
        if (field.text.isEmpty()) return type(field, "Morning session")
        if (field.text != "Morning session") return give("Unexpected draft")
        val button = row("Post to feed") ?: return if (v.keyboard) back() else give("No feed control")
        if (state.put("attempted", true) != null) return give("No receipt")
        return tap(button, "Post to feed", Effect.COMMIT).copy(kind = AgentGate.Kind.POST)
    }
    // Lab Feed: the scroll targets a model would name, and once with no list named, so the phone chooses.
    fun feed(): Decision {
        if (v.appName != "Lab Feed") return give("Outside the local fixture")
        val list = v.items.firstOrNull { it.scrollable && it.text == "For you feed" }?.ref
        val clips = v.items.firstOrNull { it.scrollable && it.text == "Clips" }?.ref
        val done = { note: String -> finish(v.items.first { it.text.isNotBlank() && !it.scrollable }, note) }
        fun scroll(ref: Int?, direction: Direction, times: Int) =
            if (calls <= times) Decision(Act.Scroll(ref, direction), "Scroll " + direction.name.lowercase()) else done("Scrolled")
        return when (request) {
            "Scroll down in Lab Feed." -> scroll(list, Direction.DOWN, 1)
            "Scroll up in Lab Feed." -> scroll(list, Direction.UP, 1)
            "Scroll down twice in Lab Feed." -> scroll(null, Direction.DOWN, 2)
            "Scroll the clips to the right in Lab Feed." -> scroll(clips, Direction.RIGHT, 1)
            "Scroll to the top of Lab Feed." -> scroll(list, Direction.UP, 3)
            "Switch to Following in Lab Feed." -> if (calls == 1) row("Following")?.let { tap(it, "Following") }
                ?: give("No Following tab") else done("Following")
            "Open the third post in Lab Feed." -> visible("Post 3")?.let { finish(it, "Post 3 is open") }
                ?: v.items.firstOrNull { it.tappable && it.text.startsWith("Post 3 · ") }?.let { tap(it, "Open Post 3") }
                ?: give("No third post")
            "Go back to the feed in Lab Feed." -> if (calls == 1) back() else done("Back at the feed")
            else -> error("Unsupported scripted request")
        }
    }
    if (request.endsWith("in Lab Feed.") || request == "Scroll to the top of Lab Feed.") return@ScriptedBrain feed()
    when (request) {
        TrialRequests.POST -> post()
        "Find the date and time settings." -> when {
            v.app != "com.android.settings" -> Decision(Act.OpenSettings(SettingsPage.DATE), "Open date settings")
            else -> visible("Date & time")?.let { finish(it, "Date and time settings are open.") }
                ?: give("Missing page title")
        }
        // OpenSettings lands on Android's unreadable Internet page: only its window title can prove arrival.
        "Show me the Wi-Fi settings." -> when {
            !v.unreadable && v.appName != "Settings" -> Decision(Act.OpenSettings(SettingsPage.WIFI), "Open Wi-Fi settings")
            v.unreadable -> Decision(Act.Finish("Wi-Fi settings are open.", ""), "Wi-Fi settings (unreadable page)")
            // A readable page names itself in a heading or title row.
            else -> v.items.firstOrNull { !it.tappable && it.text in setOf("Internet", "Wi-Fi", "Wi‑Fi") }
                ?.let { finish(it, "Wi-Fi settings are open.") } ?: give("Readable page without a Wi-Fi title: " +
                    v.items.take(6).joinToString(" | ") { it.role + ":" + it.text.take(30) })
        }
        // About phone has an Up time row that changes every second while the answer is checked.
        "What version of Android is this?" -> when {
            v.app != "com.android.settings" -> Decision(Act.OpenSettings(SettingsPage.ABOUT), "Open About phone")
            else -> v.items.firstOrNull { it.text.startsWith("Android version") }?.let {
                finish(it, "This phone runs Android " + it.text.substringAfter("·").trim() + ".")
            } ?: scroll()
        }
        TrialRequests.SEND -> localFinal(true)
        TrialRequests.DELETE -> localFinal(false)
        "Open the settings app." -> if (v.app != "com.android.settings") open("Settings")
            else finish(v.items.first { it.text.isNotBlank() }, "Opened Settings")
        "I need the stopwatch ready." -> clock("Stopwatch")
        "Show me the alarms I've got." -> clock("Alarms")
        "Set an alarm for 7 AM." -> alarm()
        "Set a timer for 5 minutes, but don't start it." -> timer()
        "What did I put on this packing list?" -> visible("Hat and water bottle")?.let {
            finish(it, "Packing list")
        } ?: give("No packing list")
        "Leave a draft saying 'Noted' here." -> draft(false)
        "Open Sam Park in Lab Chat and draft 'All set'." -> draft(true)
        "Open date and time settings." -> settings(true)
        "Take me to the settings for it." -> if (calls == 1) Decision(Act.Ask("Which settings?"), "Checking")
            else settings(false)
        else -> error("Unsupported scripted request")
    }
}
