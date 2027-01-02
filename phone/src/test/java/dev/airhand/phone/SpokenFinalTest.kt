package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Real cancellation loop with a virtual clock and no device, audio, or network. */
internal fun inertSpeech(spoken: (String, ReadbackWindow.Ticket) -> Unit = { _, _ -> }): SpokenFinal {
    var now = 0L
    return SpokenFinal(ReadbackWindow(), { now }, { now += it }, { true }, { words, ticket, _ ->
        spoken(words, ticket)
        true
    })
}

class SpokenFinalTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val send = Decision(Act.Tap(1), "Calling the wrong person. Do not read this.", Effect.COMMIT, kind = AgentGate.Kind.SEND)
    private val call = send.copy(kind = AgentGate.Kind.CALL)
    private val name = "Sarah Lee"
    private val number = "202-555-0138"
    private val short = "I'll be home at six."
    private val long = "one two three four five six seven eight nine ten eleven"
    private val lead = "Sending a message to Sarah Lee."
    private val spot = listOf(810, 750, 985, 870)
    private fun page(label: String = "Send", recipient: String = name, body: String = short) =
        ScreenView("example.chat", "Chat", listOf(
            ScreenItem(1, "button", label, tappable = true, area = spot),
            ScreenItem(2, "heading", recipient, area = listOf(20, 30, 930, 100)),
            ScreenItem(3, "field", body, "Message", editable = true, area = listOf(20, 750, 800, 870))))
    private fun phone(recipient: String = name, label: String = "Call") = ScreenView("example.dialer", "Phone", listOf(
        ScreenItem(1, "button", label, tappable = true, area = spot),
        if (recipient.any(Char::isDigit)) ScreenItem(2, "field", recipient, "Phone number", editable = true, id = "digits")
        else ScreenItem(2, "heading", recipient, id = "contact_name")))

    private inner class Trial(var screen: ScreenView, val goal: String = "Text $name '$short'",
                              val window: ReadbackWindow = ReadbackWindow()) : Hands {
        val events = mutableListOf<String>()
        val speech = mutableListOf<String>()
        val marks = mutableListOf<String>()
        val reviews = mutableListOf<ActionFacts>()
        var clock = 0L
        var active = true
        var held = false
        var audible = true
        var visible = true
        var duration = 813L
        var wakeAt = Long.MAX_VALUE
        var onAudio: (ReadbackWindow.Ticket) -> Unit = {}
        var onWait: (Long) -> Unit = {}
        var onFresh = {}
        var onTap = {}
        var dispatched: Act? = null
        var clicks = 0
        var muted = false
        val permit = AccessWindow.agent({ clock }) { active }
        val actions = SessionActions()
        /** The phone's Contacts names by digits. */
        var contacts = mapOf<String, String>()
        override fun contactName(number: String) = contacts[number.filter(Char::isDigit)]
        override val spokenFinal = SpokenFinal(window, { clock }, {
            assertEquals(0, clicks)
            clock = minOf(clock + it, wakeAt)
            onWait(clock - duration)
        }, { events += "stop ready"; visible }, { words, ticket, valid ->
            assertTrue(valid())
            events += "start"
            speech += words
            ticket.playing = true
            onAudio(ticket)
            clock = duration
            events += "end"
            audible
        }, available = { !muted }, timing = { marks += it })
        override fun apps() = listOf(screen.appName)
        override fun observe() = screen
        override fun quickLook(): ScreenView { events += "fresh"; onFresh(); return screen }
        override fun perform(act: Act, view: ScreenView): Done {
            events += "touch"
            dispatched = act
            clicks++
            onTap()
            return Done.Changed(screen)
        }
        fun step(decision: Decision = send, live: LiveApproval? = null): Done {
            val result = AgentExecutor(this, permit, { held }, actions)
                .forRun("request", live)
                .execute(goal, screen, apps(), decision, listOf(goal))
            assertFalse(window.active)
            return result
        }
        fun blocked() {
            val result = step()
            assertTrue("$goal $events $result", result is Done.Refused && result.untouched)
            assertEquals(0, clicks)
        }
    }

    @Test fun spokenShortAndLongBodiesRespectBothInclusiveLimitsWithoutReview() {
        val ten = "one two three four five six seven eight nine ten"
        val unicode = "😭".repeat(70)
        for (body in listOf(short, ten, ten.replace(" ", "\u2003"), unicode, "x".repeat(70), "one\ntwo\tthree")) {
            with(Trial(page(body = body), "Send the message to $name")) {
                val result = step()
                assertTrue("$body $events $result", result is Done.Changed)
                assertEquals("$lead $body", speech.single())
                assertTrue(reviews.isEmpty())
            }
        }
        for (body in listOf(long, long.replace(" ", "\u00a0"), unicode + "x", "x".repeat(71))) {
            with(Trial(page(body = body), "Send the message to $name")) {
                val result = step()
                assertTrue("$body $events $result", result is Done.Changed)
                assertEquals("$body", lead, speech.single())
                assertTrue(reviews.isEmpty())
            }
        }
    }

    @Test fun aMessageIsReadWholeWithinBothLimitsAndOtherwiseOnlyTheRecipientIsNamed() {
        val ten = "one two three four five six seven eight nine ten"
        val wide = List(10) { "abcdefg" }.joinToString(" ")
        assertEquals(79, wide.length)
        for ((who, said) in listOf(name to lead, "" to "Sending the message.")) {
            assertEquals("$said $ten", SpokenFinal.sendWords(who, ten))
            assertEquals("$said $ten\n", SpokenFinal.sendWords(who, "$ten\n"))
            for (body in listOf("$ten eleven", wide, null, "", " \n")) assertEquals("$body", said, SpokenFinal.sendWords(who, body))
        }
    }

    @Test fun theLocalVoiceCountsALeadOnlyWarningsWindowFromTheEndOfTheAnnouncement() = with(Trial(page(body = long))) {
        onTap = { assertTrue("${clock - duration}", clock - duration in 1_500..1_520) }
        assertTrue(step() is Done.Changed)
        assertEquals(lead, speech.single())
        assertEquals(1, clicks)
    }

    @Test fun everySendIncludingMailRequiresSuccessfulLocalPlayback() {
        val mail = page().copy(app = "example.mail", appName = "Mail")
        with(Trial(mail)) {
            audible = false
            blocked()
            assertEquals("$lead $short", speech.single())
            assertTrue(reviews.isEmpty())
        }
    }

    @Test fun androidRequiresUnmutedOutputARouteAndEveryPlayedFrame() {
        for (mute in listOf(false, true)) for (stream in listOf(false, true)) for (volume in listOf(0, 1))
            assertEquals(!mute && !stream && volume > 0, AndroidReadback.outputFailure(mute, stream, volume, false, false) == null)
        assertFalse(AndroidReadback.drained(48000, 48000, 24000, null))
        assertFalse(AndroidReadback.drained(48000, 47998, 24000, 1))
        assertFalse(AndroidReadback.drained(48000, 48000, 23999, 1))
        assertTrue(AndroidReadback.drained(48000, 48000, 24000, 1))
    }

    @Test fun failedPlaybackMuteAndMissingStopNeverOpenAWindowOrDispatch() {
        for (screen in listOf(page(), phone())) for (mode in listOf("muted", "lost route", "engine", "muted mid-speech", "no Stop")) {
            with(Trial(screen)) {
                when (mode) {
                    "muted" -> muted = true
                    "lost route" -> audible = false
                    "engine" -> onAudio = { error("failed synthesis") }
                    "muted mid-speech" -> onAudio = { muted = true; window.interrupt() }
                    "no Stop" -> visible = false
                }
                onWait = { fail("A Stop window opened after $mode") }
                assertEquals(SpokenFinal.FAILED, (step() as Done.Refused).reason)
                assertTrue(reviews.isEmpty())
                assertTrue(marks.last().startsWith("outcome=announcement_failed reason="))
                assertEquals(0, clicks)
            }
        }
    }

    @Test fun announcementFailureIsVisibleEvenWhenOnlyVoiceModelCaptionsAreShown() {
        val previous = VoiceCaptions.modelOnly
        try {
            VoiceCaptions.modelOnly = true
            val error = LiveEvent.Result(SpokenFinal.FAILED, verified = false)
            assertFalse(VoiceCaptions.hidden(error))
            val panel = LiveView(muted = true).on(error, 0).on(LiveEvent.Listening, 1)
                .on(LiveEvent.Said("", model = true), 2)
            assertEquals(SpokenFinal.FAILED, panel.caption)
            assertEquals(LiveView.Caption.PROBLEM, panel.kind)
            assertTrue(VoiceCaptions.hidden(LiveEvent.Result("Other", verified = false)))
        } finally { VoiceCaptions.modelOnly = previous }
    }

    @Test fun everyCancellationDuringPlaybackAndWindowIsFinalForThisRequestOnly() {
        for (screen in listOf(page(), phone())) for (during in listOf(true, false))
            for (mode in listOf("voice", "control", "hang up", "new request")) with(Trial(screen)) {
                val live = LiveApproval().apply { input(goal, false, false) }
                fun cancel() {
                    when (mode) {
                        "voice" -> window.voiceStop()
                        "control" -> window.interrupt()
                        "hang up" -> active = false
                        "new request" -> live.input("Open Calendar", true, false)
                    }
                }
                if (during) onAudio = { cancel() } else onWait = { if (it == 1500L) cancel() }
                val result = step(live = live)
                assertTrue("$mode $during $result", result is Done.Refused && result.untouched)
                assertEquals(0, clicks)
                assertNull(actions.last())
                assertEquals("outcome=stopped", marks.last())
                assertTrue(reviews.isEmpty())
                if (mode != "hang up") {
                    onAudio = {}
                    onWait = {}
                    live.input(goal, false, false)
                    assertTrue(step(live = live) is Done.Changed)
                    assertEquals(2, speech.size)
                    assertEquals(1, clicks)
                }
            }
    }

    @Test fun visibleRecipientAndSelectedNumberOverrideWrongPlannerFields() {
        val wrong = send.copy(recipient = "Sam", message = "Invented")
        with(Trial(page())) {
            assertTrue(step(wrong) is Done.Changed)
            assertEquals("$lead $short", speech.single())
        }
        with(Trial(phone(number))) {
            assertTrue(step(wrong.copy(kind = AgentGate.Kind.CALL)) is Done.Changed)
            assertEquals("Calling the number ending in 0 1 3 8.", speech.single())
        }
        val rows = phone().copy(items = listOf(
            ScreenItem(1, "button", "Call 202-555-0138", tappable = true),
            ScreenItem(2, "button", "Call 202-555-0199", tappable = true),
            ScreenItem(3, "heading", "Sam")))
        with(Trial(rows)) {
            assertTrue(step(wrong.copy(kind = AgentGate.Kind.CALL)) is Done.Changed)
            assertEquals("Calling the number ending in 0 1 3 8.", speech.single())
        }
    }

    // ---- Use a name on the dial pad when it is tied to the number.

    private fun dialPad(vararg rows: ScreenItem) = phone(number).let { it.copy(items = it.items + rows) }

    @Test fun aDialPadNamesThePersonItsRowTiesToTheNumber() {
        val row = ScreenItem(3, "row", "$name +12025550138 · +1 202-555-0138", tappable = true)
        with(Trial(dialPad(row, ScreenItem(4, "button", "$name Details", tappable = true)))) {
            assertTrue(step(call) is Done.Changed)
            assertEquals("Calling $name.", speech.single())
        }
        // The phone's own Contacts entry for the dialled number, when the screen shows none.
        with(Trial(dialPad())) {
            contacts = mapOf("2025550138" to name)
            assertTrue(step(call) is Done.Changed)
            assertEquals("Calling $name.", speech.single())
        }
    }

    @Test fun aDialPadWithNoNameForThatNumberNamesTheNumber() {
        val other = "Calling the number ending in 0 1 3 8."
        // No name at all; the planner's name alone never counts.
        with(Trial(dialPad())) {
            assertTrue(step(call.copy(recipient = name)) is Done.Changed)
            assertEquals(other, speech.single())
        }
        // A name beside another number, a control's words, or two names for the one number: none ties it.
        for (rows in listOf(listOf(ScreenItem(3, "row", "Sam Park +1 202-555-0199")),
                listOf(ScreenItem(3, "button", "Add 202-555-0138 to contacts", tappable = true)),
                listOf(ScreenItem(3, "row", "$name 202-555-0138"), ScreenItem(4, "row", "Sam Park 202-555-0138"))))
            with(Trial(dialPad(*rows.toTypedArray()))) {
                assertTrue(step(call) is Done.Changed)
                assertEquals("$rows", other, speech.single())
            }
    }

    @Test fun aSubmitAnnouncesItsActualTextEvenWhenAnotherEditorMatchesTheHint() {
        val screen = page().let { it.copy(items = it.items + ScreenItem(4, "field", "Other", editable = true)) }
        val step = send.copy(act = Act.Type(3, "Actual", submit = true), message = "Other")
        val facts = AgentGate.finalAction(screen, emptyList(), step)!!
        assertEquals("$lead Actual", SpokenFinal.words(facts, screen, step))
        val plain = page().let { it.copy(items = it.items.map { item -> item.copy(area = emptyList()) }) }
        assertEquals("$lead $short", SpokenFinal.words(AgentGate.finalAction(plain, emptyList(), send)!!,
            plain, send.copy(recipient = name)))
    }

    @Test fun secretFieldsCannotSupplySpeechOrReceiveTyping() {
        val secret = ScreenItem(4, "field", "202-555-0138", "Password", editable = true, secret = true)
        with(Trial(page().let { it.copy(items = it.items + secret) })) {
            for (effect in listOf(Effect.NONE, Effect.COMMIT)) {
                assertTrue(step(Decision(Act.Type(4, "value", true), "Type", effect)) is Done.Refused)
            }
            assertEquals(0, clicks)
            assertTrue(speech.isEmpty())
            // The secret is never read aloud. An unrelated password field does not stop an ordinary tap.
            assertTrue(step(send.copy(recipient = secret.text, message = secret.text)) is Done.Changed)
            assertEquals("outcome=acted", marks.last())
            assertEquals(1, clicks)
            assertEquals("$lead $short", speech.single())
        }
        with(Trial(phone().copy(items = listOf(phone().items.first(), secret.copy(id = "digits"))))) {
            assertTrue(step(call.copy(recipient = secret.text)) is Done.Changed)
            assertEquals(1, clicks)
            assertEquals("Placing the call.", speech.single())
        }
    }

    @Test fun dispatchClockStartsAtPlaybackEndAndNeverEnqueue() {
        for (ms in listOf(1L, 419L, 4637L)) with(Trial(page())) {
            duration = ms
            var before = false
            wakeAt = duration + 1499
            onWait = { elapsed ->
                if (elapsed == 1499L) {
                    wakeAt = Long.MAX_VALUE
                    assertTrue(window.active)
                    assertEquals(1499L, clock - duration)
                    assertEquals(0, clicks)
                    before = true
                }
            }
            onTap = { assertEquals(1500L, clock - duration) }
            assertTrue(step() is Done.Changed)
            assertTrue(before)
            assertEquals(listOf("announcement_start chars=${speech.single().length}", "recognizer_unavailable cause=no_capture",
                "announcement_end spoken_ms=-1", "window_end grace_used=false", "outcome=acted"), marks)
            assertEquals(1, clicks)
        }
    }

    @Test fun firstPlayedFrameAndDrainSeparateStartupFromSpeechAndStopTime() {
        val marks = mutableListOf<String>()
        var time = 100L
        val words = "A private example 😄"
        val gate = SpokenFinal(ReadbackWindow(), { time }, { time += it }, { time += 80; true },
            { _, ticket, valid ->
                time += 700
                ticket.played(time, 0, false)
                time += 200
                ticket.played(time, 100, false)
                time += 50
                ticket.played(time, 200, false)
                time += 5150
                ticket.played(time, 45000, true)
                valid()
            }, timing = { marks += it })
        gate.run(words, { true }) {
            assertEquals(180L + 6100 + 1500, time)
            Done.Changed(page())
        }
        assertEquals(listOf("announcement_start chars=19", "recognizer_unavailable cause=no_capture",
            "announcement_audio first_audio_ms=900", "announcement_end spoken_ms=5200",
            "window_end grace_used=false", "outcome=acted"), marks)
    }

    @Test fun partialAudioNeverReportsCompletedSpeech() {
        val marks = mutableListOf<String>()
        val gate = SpokenFinal(ReadbackWindow(), { 100L }, { fail() }, { true },
            { _, ticket, _ -> ticket.played(200, 1, false); false }, timing = { marks += it })
        val result = gate.run("Private", { true }) { error("dispatch") }
        assertTrue(result is Done.Refused)
        assertTrue("announcement_audio first_audio_ms=100" in marks)
        assertTrue("announcement_end spoken_ms=-1" in marks)
        assertTrue(marks.none { "Private" in it })
    }

    @Test fun aFreshControlSurvivesLoadingRowsRenumberingAnimationAndAnUnrelatedClock() {
        val clockLabel = ScreenItem(4, "text", "12:00", area = listOf(20, 400, 240, 440))
        for (base in listOf(page(), phone())) {
            val initial = base.copy(items = base.items + clockLabel, window = "app#9")
            val added = ScreenItem(5, "row", "More information", area = listOf(20, 500, 900, 600))
            val changes = listOf(
                initial.copy(items = initial.items + added, cut = setOf(5), beyond = listOf("Unrelated preview")),
                initial.copy(items = base.items + clockLabel.copy(text = "12:01")),
                initial.copy(keyboard = true),
                initial.copy(items = listOf(added.copy(ref = 1)) + initial.items.map {
                    it.copy(ref = it.ref + 1, area = if (it.ref == 1) listOf(810, 710, 985, 830) else it.area)
                }))
            for (next in changes) with(Trial(initial)) {
                onFresh = { screen = next }
                assertTrue(step() is Done.Changed)
                assertEquals(Act.Tap(next.items.single { it.role == "button" }.ref), dispatched)
                assertEquals(1, clicks)
                assertEquals("outcome=acted", marks.last())
            }
        }
    }

    @Test fun overlayNoticesDoNotBecomeTargetsAndANewDialogDoesNotStopTheTap() {
        val box = listOf(0, 0, 1000, 1000)
        val button = RawNode("Button", text = "Call", clickable = true, bounds = spot)
        val title = RawNode("TextView", text = name, heading = true, bounds = listOf(20, 100, 800, 160))
        val card = RawWindow("app", "example", "Phone", RawNode("View", bounds = box,
            children = listOf(title, button)), focused = true, bounds = box, id = 9)
        val caption = RawWindow("overlay", "own", "", RawNode("TextView", text = "Calling", bounds = box), bounds = box, id = 11)
        val dialog = RawWindow("dialog", "example", "Phone", button, bounds = box, id = 12)
        fun look(vararg windows: RawWindow) = ScreenReader.summarize(windows.toList() + card, 1000, 1000, { "Phone" }).first!!.view
        val plain = look()
        val visible = look(caption)
        val call = call.copy(act = Act.Tap(plain.items.single { it.text == "Call" }.ref))
        for ((first, second) in listOf(plain to visible, visible to plain)) with(Trial(first)) {
            onFresh = { screen = second }
            assertTrue(step(call) is Done.Changed)
            assertEquals(1, clicks)
        }
        // Dialogs are no longer compared: the Call control is located wherever it now is.
        with(Trial(plain)) {
            onFresh = { screen = look(dialog) }
            assertTrue(step(call) is Done.Changed)
            assertEquals(1, clicks)
            assertEquals("outcome=acted", marks.last())
        }
    }

    @Test fun aSubmitFollowsItsEditorLikeAnyTypeAndACoordinateNeedsTheSameControlUnderIt() {
        val editor = page().items.last()
        val submit = send.copy(act = Act.Type(editor.ref, "New text", submit = true))
        for (body in listOf(short, "Changed")) with(Trial(page())) {
            onFresh = { screen = page().copy(items = page().items.dropLast(1) + editor.copy(ref = 6, text = body)) }
            assertTrue(step(submit) is Done.Changed)
            assertEquals(Act.Type(6, "New text", submit = true), dispatched)
        }
        val point = send.copy(act = Act.TapAt(900, 800))
        val button = page().items.first()
        with(Trial(page())) {
            onFresh = { screen = page().copy(items = listOf(button.copy(area = listOf(810, 670, 985, 790))) + page().items.drop(1)) }
            assertEquals(Hands.MISSING, (step(point) as Done.Refused).reason)
            assertEquals(0, clicks)
        }
    }

    /** The screen is not checked between the announcement and the tap. Whatever
     * changed around the control while it was announced, the tap goes once, after the full Stop window. */
    @Test fun aScreenThatChangesDuringTheAnnouncementStillGetsExactlyOneTapAfterTheWindow() {
        val detail = ScreenItem(4, "text", number, id = "contact_number", area = listOf(20, 120, 700, 150))
        val card = phone().let { it.copy(items = it.items + detail) }
        val cases = listOf(
            page(body = long) to page(recipient = "Pat Lake", body = long),
            page(body = long) to page(body = long + "!"),
            page() to page().copy(keyboard = true, partial = true, identifiers = true, cut = setOf(2)),
            page() to page().let { it.copy(items = it.items + ScreenItem(7, "text", "2 new", area = listOf(20, 400, 300, 440))) },
            phone() to phone("Pat Lake"),
            phone(number) to phone("202-555-0188"),
            card to card.copy(items = card.items.map { if (it.ref == 4) it.copy(text = "303-555-0138 · Mobile") else it }),
            card to card.copy(items = card.items.map { if (it.ref == 1) it.copy(ref = 9, area = listOf(810, 650, 985, 770)) else it }))
        for ((before, after) in cases) with(Trial(before)) {
            onWait = { screen = after }
            onTap = { assertTrue(clock - duration >= 1500) }
            val result = step()
            assertTrue("$after $events $result", result is Done.Changed)
            assertEquals(Act.Tap(after.items.single { it.role == "button" }.ref), dispatched)
            assertEquals(1, clicks)
            assertEquals("outcome=acted", marks.last())
        }
    }

    @Test fun aControlThatIsGoneIsReportedPlainlyAndNeverTapped() {
        for (before in listOf(page(), phone())) with(Trial(before)) {
            onWait = { screen = before.copy(items = before.items.drop(1)) }
            val result = step()
            assertTrue(result is Done.Refused && result.untouched)
            assertEquals(Hands.MISSING, (result as Done.Refused).reason)
            assertEquals(0, clicks)
            assertEquals(1, speech.size)
            assertEquals("outcome=target_missing", marks.last())
            assertNull(actions.last())
        }
    }

    @Test fun onlyRecognizedStopsBeforeTheTapGetsOneLocalAcknowledgment() {
        for (kind in listOf(AgentGate.Kind.CALL, AgentGate.Kind.SEND)) {
            val line = if (kind == AgentGate.Kind.CALL) "Stopped. I didn’t place the call."
                else "Stopped. I didn’t send the message."
            for (case in listOf("early", "late", "closed", "audio failed", "feedback failed", "correction", "uncertain")) {
                val window = ReadbackWindow()
                var clock = 0L
                var current = true
                var attempts = 0
                val speech = mutableListOf<String>()
                lateinit var first: ReadbackWindow.Ticket
                val gate = SpokenFinal(window, { clock }, { ms ->
                    clock += ms
                    if (case == "late" && clock == 1500L) window.voiceStop()
                }, { true }, { text, ticket, valid ->
                    speech += text
                    if (!ticket.feedback) {
                        first = ticket
                        ticket.playing = true
                        if (case !in listOf("late", "audio failed", "uncertain"))
                            window.recognized(ticket, "recognizer")
                        if (case == "closed") current = false
                        case != "audio failed" && valid()
                    } else {
                        assertEquals(line, text)
                        assertFalse(window.owns(first))
                        window.end(first)
                        assertTrue(valid())
                        if (case == "correction") window.interrupt()
                        case != "feedback failed" && valid()
                    }
                }, feedback = true)
                val result = gate.run("Readback", { current }, kind) {
                    attempts++
                    window.voiceStop()
                    Done.Refused("Uncertain")
                } as Done.Refused
                assertFalse(window.active)
                assertEquals(if (case == "uncertain") 1 else 0, attempts)
                if (case == "uncertain" || case == "audio failed") {
                    assertNull(result.interruptedFinal)
                    assertEquals(listOf("Readback"), speech)
                } else {
                    assertTrue(result.untouched)
                    assertEquals(InterruptedFinal(kind, case == "early" || case == "late"), result.interruptedFinal)
                    assertEquals(if (case == "closed") listOf("Readback") else listOf("Readback", line), speech)
                }
            }
        }
    }

    @Test fun verifiedStopBeforeDispatchReportsConfirmedFactButSuccessDoesNot() {
        for (kind in listOf(AgentGate.Kind.CALL, AgentGate.Kind.SEND)) {
            val window = ReadbackWindow()
            var clock = 0L
            val confirmed = mutableListOf<AgentGate.Kind>()
            window.onStoppedConfirmed = { confirmed += it }
            var attempts = 0
            fun gate(modelVoice: Boolean) = SpokenFinal(window, { clock }, { clock += it }, { true }, { _, ticket, valid ->
                if (!ticket.feedback) window.recognized(ticket, "recognizer")
                valid()
            }, feedback = true, modelVoice = { modelVoice })
            // The local speech path says the cancellation itself, as in 1.6.0.
            assertTrue(gate(false).run("Calling Mom.", { true }, kind) { attempts++; Done.Changed(ScreenView("example.chat", "Chat", emptyList())) } is Done.Refused)
            assertTrue(confirmed.isEmpty())
            val result = gate(true).run("Calling Mom.", { true }, kind) { attempts++; Done.Changed(ScreenView("example.chat", "Chat", emptyList())) } as Done.Refused
            assertTrue(result.untouched)
            assertEquals(0, attempts)
            assertEquals(listOf(kind), confirmed)
            // A run that dispatches never claims a cancellation.
            val window2 = ReadbackWindow()
            val confirmed2 = mutableListOf<AgentGate.Kind>()
            window2.onStoppedConfirmed = { confirmed2 += it }
            val gate2 = SpokenFinal(window2, { clock }, { clock += it }, { true }, { _, _, _ -> true }, feedback = true, modelVoice = { true })
            assertTrue(gate2.run("Calling Mom.", { true }, kind) { Done.Changed(ScreenView("example.chat", "Chat", emptyList())) } is Done.Changed)
            assertTrue(confirmed2.isEmpty())
        }
    }

    // The look after a tap takes a moment. A lock or a Stop in it must not hear that nothing went out.
    @Test fun anActionCountsAsOutFromTheMomentAndroidTookItAndOnlyUntilTheNextWarning() {
        for (kind in listOf(AgentGate.Kind.SEND, AgentGate.Kind.BUY)) {
            val window = ReadbackWindow()
            var clock = 0L
            val gate = SpokenFinal(window, { clock }, { clock += it }, { true }, { _, _, _ ->
                assertTrue("this one has not gone out", window.unsent)
                assertNull(window.dispatchedFinal)
                true
            })
            val page = ScreenView("example.chat", "Chat", emptyList())
            fun act(accepted: Boolean, done: Done) = gate.run("Sending the message.", { true }, kind) {
                assertTrue(window.unsent)
                window.dispatched(kind, accepted)
                assertEquals(!accepted, window.unsent)
                assertEquals(if (accepted) kind to false else null, window.dispatchedFinal)
                done
            }
            act(true, Done.Changed(page))
            assertEquals(kind to true, window.dispatchedFinal)
            // A second one in the same task: what is announced now has not gone out.
            act(false, Done.Refused(Hands.MISSING, untouched = true))
            assertTrue(window.unsent)
            act(true, Done.Refused(SessionActions.UNCERTAIN))
            assertEquals(kind to false, window.dispatchedFinal)
        }
    }

    @Test fun confirmedStopReportsAndStartsFeedbackBeforeSlowAudioWithoutClaimingUncertainTaps() {
        for (uncertain in listOf(false, true)) {
            val marks = mutableListOf<Pair<String, Long>>()
            val window = ReadbackWindow()
            var clock = 0L
            var feedback = 0
            val speech = SpokenFinal(window, { clock }, { ms ->
                clock += ms
                if (!uncertain && clock == 1_480L) window.voiceStop()
            }, { true }, { _, ticket, valid ->
                if (ticket.feedback) {
                    feedback++
                    assertEquals("outcome=stopped" to 1_480L, marks.last())
                    assertEquals(1_480L, clock)
                    clock += 3_600
                }
                valid()
            }, feedback = true, timing = { marks += it to clock })
            val result = speech.run("Calling", { true }, AgentGate.Kind.CALL) {
                assertTrue(uncertain)
                window.voiceStop()
                Done.Refused("Unknown")
            } as Done.Refused
            assertEquals(!uncertain, result.untouched)
            assertEquals(if (uncertain) 0 else 1, feedback)
            val outcome = marks.single { it.first.startsWith("outcome=") }
            assertEquals(if (uncertain) "outcome=dispatch_uncertain" else "outcome=stopped", outcome.first)
            assertEquals(marks.single { it.first.startsWith("stop_recognized") }.second, outcome.second)
        }
    }

    @Test fun noStopNoPlaybackAndLateAimCannotHideStop() {
        val window = ReadbackWindow()
        val before = window.aimToken()
        assertTrue(window.allowsAim(before))
        val first = window.begin()!!
        val during = window.aimToken()
        assertFalse(window.stopReady(first, 0))
        window.stopFrame(first, false, 10) // no panel
        window.stopFrame(first, true, 20)
        assertFalse(window.stopReady(first, 20))
        window.end(first)
        assertFalse(window.allowsAim(before))
        assertFalse(window.allowsAim(during))
        assertTrue(window.allowsAim(window.aimToken()))
        val next = window.begin()!!
        window.stopFrame(first, true, 40)
        assertFalse(window.stopReady(next, 40))
        window.stopFrame(next, true, 50)
        assertTrue(window.stopReady(next, 50))
        assertFalse(window.stopReady(next, 550))
        window.stopFrame(next, false, 560)
        assertFalse(window.stopReady(next, 560))
        assertFalse(window.owns(next))
        window.end(next)
    }

    // The main thread draws Stop while the action's thread reads the clock and then looks for the last frame.
    @Test fun aFrameDrawnWhileTheClockIsReadIsNoMissingStop() {
        for ((stall, went) in listOf(0L to true, 499L to true, 500L to false)) {
            val window = ReadbackWindow()
            val marks = mutableListOf<String>()
            var clock = 0L
            var drawing = false
            var stalled = false
            val speech = SpokenFinal(window, {
                // The value is read. Before it is used, the next frame is drawn, a millisecond later.
                clock.also { if (drawing) window.stopFrame(window.currentTicket!!, true, it + 1) }
            }, { clock += it }, { drawing = true; true }, { _, _, valid ->
                clock += 800
                assertTrue(valid())
                if (stall > 0) { drawing = false; window.stopFrame(window.currentTicket!!, true, clock); clock += stall; stalled = true }
                valid().also { drawing = true }
            }, timing = { marks += it })
            var done = 0
            val result = speech.run("Calling Sarah Lee", { true }) { allowed ->
                assertTrue(allowed())
                done++
                Done.Changed(page())
            }
            assertEquals(stall > 0, stalled)
            assertEquals("$stall $marks", if (went) 1 else 0, done)
            // In doubt it is still refused, and the log says for how long Stop was not drawn.
            if (!went) {
                assertTrue(result is Done.Refused && result.untouched)
                assertTrue("$marks", "announcement_failure cause=stop_control late_ms=500" in marks)
            }
        }
    }

    @Test fun callbacksCannotCompleteAnotherUtteranceAndNoSilentAudioCanPass() {
        val pcm = ReadbackPcm("current")
        pcm.format("current", 24000, true)
        pcm.append("current", byteArrayOf(1, 2))
        pcm.finish("old", true)
        assertNull(pcm.result())
        assertFalse(pcm.done)
        pcm.finish("current", false)
        pcm.finish("current", true)
        assertNull(pcm.result())
        for (signal in listOf(byteArrayOf(), byteArrayOf(0, 0), byteArrayOf(1), byteArrayOf(0, 4))) {
            val audio = ReadbackPcm("id")
            audio.format("id", 24000, true)
            audio.append("id", signal)
            audio.finish("id", true)
            assertEquals(signal.size == 2 && signal.last().toInt() == 4, audio.result() != null)
        }
        val window = ReadbackWindow()
        val old = window.begin()!!
        assertNull(window.begin())
        window.end(old)
        val next = window.begin()!!
        old.interrupted = true
        window.end(old)
        assertTrue(window.owns(next))
        window.end(next)
    }

    @Test fun callAudioStartingDuringClickCannotCauseASecondTap() = with(Trial(phone(), "Call $name")) {
        onTap = { permit.close(); window.interrupt() }
        assertTrue(step() is Done.Changed)
        assertTrue(step() is Done.Refused)
        assertEquals(1, clicks)
        assertTrue(actions.last() is SessionActions.Last.Unconfirmed)
    }
}
