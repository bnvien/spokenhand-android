package dev.airhand.phone

/**
 * A spoken final action (a call or a message) on its way to the tap. Nobody checks that the screen
 * stayed the same during the announcement: after it and its Stop window the tap
 * goes through the same mechanics as any other tap. This only carries one fixed log code for the outcome.
 */
internal class AnnouncedAction(val kind: AgentGate.Kind? = null) {
    // Fixed diagnostic codes only. Never derive a reason from a label or refusal message.
    @Volatile var reason: String? = null
        private set

    fun refuse(code: String): Nothing? {
        reason = code
        return null
    }

    companion object {
        fun control(view: ScreenView, act: Act): ScreenItem? = when (act) {
            is Act.Tap -> view.items.singleOrNull { it.ref == act.ref }
            is Act.Type -> view.items.singleOrNull { it.ref == act.ref }
            is Act.LongPress -> view.items.singleOrNull { it.ref == act.ref }
            is Act.TapAt -> view.items.filter {
                val box = it.area
                box.size == 4 && act.x in box[0]..box[2] && act.y in box[1]..box[3]
            }.minByOrNull { (it.area[2] - it.area[0]) * (it.area[3] - it.area[1]) }
            else -> null
        }

        // Use the row linked by the tree. A matching label somewhere else on the
        // page (including the search field) cannot identify this control.
        private fun row(view: ScreenView, item: ScreenItem) =
            view.items.singleOrNull { it.ref == item.within }

        /** Who the announcement names, read only from the screen. */
        fun recipient(facts: ActionFacts, view: ScreenView, step: Decision?, contact: (String) -> String? = { null }): String {
            val item = step?.let { control(view, it.act) }
            val owner = item?.let { row(view, it) }
            if (owner == null) return AgentGate.announcementTarget(facts, view, step?.recipient.orEmpty(), contact)
            if (owner.secret || owner.truncated || owner.ref in view.cut) return ""
            // Use the entry's primary label, never a section title or a different result.
            // A number explicit on the control still takes precedence.
            val local = facts.copy(recipientOrItem = listOf(owner.primary()), recipientDetails = emptyList())
            return AgentGate.announcementTarget(local, view.copy(items = listOf(item)), "", contact)
        }

        /** The entry [item] stands in, by its name. */
        fun rowName(view: ScreenView, item: ScreenItem) = row(view, item)?.primary()

        /** What tells [item] from the others on a later look, where its number may be another one. A button without a name has none
         * here either: the word that is said for it is not its own. */
        fun mark(view: ScreenView, item: ScreenItem) = listOf(item.role, item.text, item.fullHint, item.rowInfo?.id ?: item.id, rowName(view, item))

        private fun ScreenItem.primary() = text.substringBefore(" · ").trim()

        // The owner or the request stopped it: nothing was tapped and the tap is not tried again.
        private val STOPPED = setOf("paused", "request_changed", "display_changed", "history", "unverified_edit", "stop_control")

        /** The fixed reason logged with a refused dispatch, or null when the outcome says it all. */
        fun reason(result: Done.Refused, announcement: AnnouncedAction?): String? = announcement?.reason ?: when (result.reason) {
            Hands.NOT_SENT -> "paused"
            Hands.TYPED -> "unverified_edit"
            Hands.CHANGED -> "request_changed"
            else -> null
        }

        /** The spoken_final outcome after the Stop window: acted, stopped, target_missing or dispatch_uncertain. */
        fun outcome(result: Done, reason: String?): String = when {
            result !is Done.Refused -> "acted"
            !result.untouched -> "dispatch_uncertain"
            reason in STOPPED -> "stopped"
            else -> "target_missing"
        }
    }
}

/** Only [AgentExecutor] can issue a [FinalPermit]: this key is private to this file. */
private object GuardKey

/**
 * Proof that the one guard for final actions ran: the spoken warning, its Stop window, and no Stop. Issued by
 * [AgentExecutor.commitDirect] only, after the window, and good for one action while the guard still allows it.
 * Whatever sends something on the owner's behalf without a screen tap (a notification reply) takes one and calls
 * [spend] at the moment it acts.
 */
internal class FinalPermit private constructor(private val out: () -> Unit, private val allowed: () -> Boolean) {
    private var spent = false

    /** True once, and only while the request is still current and nothing stopped it. */
    @Synchronized fun spend(): Boolean {
        if (spent || !allowed()) return false
        spent = true
        out()
        return true
    }

    /** Still nothing stopped it. For whoever has something left to do between [spend] and the moment it acts. */
    fun holds() = allowed()

    companion object {
        internal fun issue(key: Any, out: () -> Unit = {}, allowed: () -> Boolean): FinalPermit {
            check(key === GuardKey) { "Final actions go through AgentExecutor.commitDirect" }
            return FinalPermit(out, allowed)
        }
    }
}

/**
 * A final action with no screen control. [facts] describes it for the session's history (the same send is not repeated
 * in a run); [warning] is what the owner hears before the Stop window; [perform] acts once with the permit.
 */
internal class DirectFinal(val facts: ActionFacts, val warning: String,
                           /** It goes through [Hands.perform], which notes the moment Android takes it. Otherwise that is [FinalPermit.spend]. */
                           val byHands: Boolean = false, val perform: (FinalPermit) -> Done)

/** One per request, shared by voice tools and deep tasks. Call serially off main.
 * Pass the real owner's turns separately from a possibly model-generated task description.
 * The current request and speaking state are checked again before dispatch.
 * Every final action (a step the planner marks COMMIT) is guarded the same way: the spoken warning of what will
 * happen, its Stop window, and Stop. No second model reviews an action.
 */
internal class AgentExecutor(
    private val hands: Hands, private val permit: AccessWindow,
    private val held: () -> Boolean = { false },
    private val actions: SessionActions = SessionActions(),
    private val onStep: (String) -> Unit = {}
) {
    // A dispatch can outlive its request. Retain uncertainty for the next request.
    var attempted = false
        private set
    val verified: String? = null

    var interrupted: SpokenResume.Interrupted? = null
        private set
    var resumed: SpokenResume.Retry? = null
    /** The owner's replies to this run's own questions: words of the request, not corrections of it. */
    var answers = 0
    /** The final step the owner has just said yes to, for the next [execute] alone. */
    var agreed: HeldStep? = null
    /** The final step that [execute] held back until the owner is asked. */
    var asks: HeldStep? = null
        private set
    private fun retryCurrent() = resumed?.current?.invoke() != false
    /** A live session's per-request state: saved people in use and the shared control reservation. */
    private var approval: LiveApproval? = null
    private var run = ""
    private var shown: String? = null

    fun progress(note: String) {
        if (permit.active() && note.length in 1..120 && note.none(LocalDraft::unsafeCharacter)) {
            shown = note
            onStep(note)
        }
    }

    /** The run this executor acts for, and a live session's approval state when there is one. */
    fun forRun(run: String, approval: LiveApproval?) = apply {
        check(run.isNotBlank() && this.run.isEmpty())
        this.run = run
        this.approval = approval
    }

    private var launchedFor: MemoryTurn.Use? = null
    private var launchedChat: PersonalChat? = null

    /**
     * The saved person the planner's step names in the default SMS app, for a text-message request: a tap on their
     * conversation row, or their exact saved name typed in its search or To field. The planner chose them from the owner's words and the saved facts; the phone then
     * opens that person's chat by number, once per run, so typing and Send are bound to it.
     */
    fun cited(view: ScreenView, step: Decision): SavedContact? {
        if (step.effect == Effect.COMMIT) return null
        val use = approval?.personal ?: return null
        if (launchedFor != null) return null
        // Only for a step citing a saved fact, that the planner marked as a text message, in the default SMS app: an
        // email, a WhatsApp message or a contact card never becomes an SMS chat.
        val cite = step.cite?.takeIf { it.textMessage } ?: return null
        if (view.foreign) return null
        val sms = try { hands.smsApp() } catch (_: Exception) { null }
        if (sms.isNullOrBlank() || view.app != sms) return null
        val fact = use.byId(cite.fact) ?: return null
        val p = fact.person ?: return null
        val act = step.act
        val names = when (act) {
            is Act.Tap -> view.items.singleOrNull { it.ref == act.ref }?.let { row ->
                !row.editable && (row.text == p.name || row.text.startsWith(p.name + " · ")) } == true
            is Act.Type -> !act.submit && view.items.singleOrNull { it.ref == act.ref }?.let { field ->
                SearchBox.field(field) || with(AgentGate) { field.addressField() } } == true && act.text == p.name
            else -> false
        }
        if (!names) return null
        use.cite(fact)
        return p
    }

    // Once per run. A failed or revoked launch cannot be retried by answering a question, going Back or reopening a row.
    fun openSavedChat(person: SavedContact, current: () -> Boolean): Boolean {
        val live = approval ?: return false
        val use = live.personal ?: return false
        if (launchedFor != null || person !in use.people) return false
        launchedFor = use
        fun ready() = permit.active() && current() && !held() && live.personal === use && use.current()
        if (!ready()) return false
        val chat = try { hands.openPersonalChat(person, ::ready) } catch (_: Exception) { null } ?: return false
        if (ready()) { launchedChat = chat; use.used(); return true }
        chat.revoke()
        return false
    }

    /** A reviewed refusal may be corrected, but never resubmitted on the same control. */
    var declined = false
        private set

    /**
     * A refused direct operation dispatched nothing. The planner may still complete the request by tapping.
     */
    var phoneRefused = false
        private set

    private fun commit(view: ScreenView, apps: List<String>, step: Decision, owner: List<String>,
                       sameRequest: () -> Boolean): Done {
        fun stop(reason: String) = Done.Refused(reason, untouched = true)
        val action = AgentGate.finalAction(view, apps, step) ?: run {
            val secret = view.secret || AnnouncedAction.control(view, step.act)?.secret == true
            SpokenFinal.log("outcome=refused reason=" + if (secret) "secret" else "not_final_action")
            return stop(AgentGate.HANDOVER)
        }
        fun beforeSpeech(message: String, code: String): Done.Refused {
            SpokenFinal.log("outcome=refused reason=$code")
            return stop(message)
        }
        preflight(action, owner)?.let { return it }
        val live = approval
        val use = live?.personal
        resumed?.target?.let { previous ->
            if (previous.action != action || previous.personal != (use != null)) return beforeSpeech(Hands.CHANGED, "act_changed")
            // A fact number can now name somebody else. Require the original fact
            // in the fresh book and repeat the ordinary verified-chat check below.
            previous.cited?.let { saved ->
                if (use == null || saved !in use.facts || !use.current()) return beforeSpeech(Hands.CHANGED, "facts_changed:cited")
                use.cite(saved)
            }
        }
        val cited = use?.cited
        fun currentRequest() = permit.active() && sameRequest() && retryCurrent()
        val announcement = AnnouncedAction(action.kind)
        // A message or a call is announced from the screen and the planner's recipient and message, as before.
        // Every other final action is announced in the planner's own words for its commit step.
        val spoken = SpokenFinal.words(action, view, step) { hands.contactName(it) } ?: FinalWarning.words(step, fallback = action.warning())
        val speech = hands.spokenFinal
        val result = announced(action, spoken, owner, sameRequest, announcement, {
                val who = if (action.announced) AnnouncedAction.recipient(action, view, step) { hands.contactName(it) } else step.recipient
                // Without one button to find again, such as for a spot in a picture, the last tap stays the owner's.
                HeldStep.of(step, action, view, who, spoken).takeIf { AnnouncedAction.control(view, step.act) != null && it.on(view, apps) != null }
            },
            perform = { allowed -> hands.performFinal(step.act, view, announcement, allowed) },
            status = { done -> (done as? Done.Changed)?.view?.takeIf { it.app == view.app }?.let {
                AgentGate.observedStatus(it, action, actions.priorNotices(view.app))
            } })
        if (speech == null) return result
        val session = speech.window.resume
        // Only a single tap can be done again from what is kept of it.
        val tapped = (step.act as? Act.Tap)?.takeIf { it == Act.Tap(it.ref) }?.let { AnnouncedAction.control(view, it) }
        if (result is Done.Refused && result.untouched && result.interruptedFinal?.kind == action.kind && tapped != null &&
            live != null && session != null && !actions.completedBefore(action, run, owner) && currentRequest() &&
            !attempted && owner.size == 1 + answers)
            interrupted = SpokenResume.Interrupted(run, live.controls, view.app, view.window,
                action, AnnouncedAction.mark(view, tapped), use != null, cited, session.time(), step.recipient, step.message)
        return result
    }

    /** Before any warning: the same final action already done in this run. */
    private fun preflight(action: ActionFacts, owner: List<String>): Done.Refused? {
        val known = actions.refusal(action, run, owner) ?: return null
        SpokenFinal.log("outcome=refused reason=history")
        return Done.Refused(known.reason, untouched = true)
    }

    /**
     * The one guard for every final action: the spoken warning [spoken], its Stop window and Stop, then [perform]
     * exactly once while the request is still current. No voice, no action. A tap on the screen and a direct final
     * action (such as a reply through a notification) both come through here.
     */
    private fun announced(action: ActionFacts, spoken: String, owner: List<String>, sameRequest: () -> Boolean,
                          announcement: AnnouncedAction, asking: () -> HeldStep?, perform: (allowed: () -> Boolean) -> Done,
                          status: (Done) -> String? = { null }): Done {
        fun stop(reason: String) = Done.Refused(reason, untouched = true)
        fun currentRequest() = permit.active() && sameRequest() && retryCurrent()
        fun ready() = currentRequest() && !held()
        fun dispatch(allowed: () -> Boolean): Done {
            if (!allowed()) return stop(Hands.CHANGED)
            actions.begin(action, run, owner)?.let { announcement.refuse("history"); return stop(it.reason) }
            val result = try {
                perform(allowed)
            } catch (_: Exception) {
                announcement.refuse("dispatch_exception")
                Done.Refused(SessionActions.UNCERTAIN)
            }
            if (result is Done.Refused && result.untouched) {
                actions.release(action)
                // The control is gone. Report it and let the planner decide what to do next; the same tap on the
                // same screen is not announced again (the loop keeps it as declined).
                if (AnnouncedAction.outcome(result, AnnouncedAction.reason(result, announcement)) == "target_missing")
                    declined = true
                return stop(result.reason)
            }
            attempted = true
            actions.outcome(action, run, owner, null, status(result))
            return result
        }
        val speech = hands.spokenFinal
        if (speech == null) {
            SpokenFinal.log("outcome=announcement_failed reason=speech_unavailable")
            return stop(SpokenFinal.FAILED)
        }
        val yes = agreed?.same(action) == true
        agreed = null
        if (!Languages.now.announces && !yes) return stop(unasked(speech, ::ready, asking))
        // Only for local feedback after proof that the tap was untouched. Dispatch always needs ready().
        fun canReport(ticket: ReadbackWindow.Ticket) =
            (permit.active() && (retryCurrent() || ticket.voiceStopped) ||
                ticket.voiceStopped && permit.canReportStop()) && sameRequest() && !held()
        // A message's own text stands last in its warning.
        val lead = action.content.filter { it.isNotBlank() && spoken.endsWith(" $it") }.maxByOrNull { it.length }?.let { spoken.removeSuffix(" $it") }
        return speech.run(spoken, ::ready, action.kind, ::canReport, announcement, lead ?: spoken, yes, ::dispatch)
    }

    /** Where nothing is announced the owner is asked first, by the voice they talk with: [asks] holds the step until then. Gives why it is not done now. */
    private fun unasked(speech: SpokenFinal, ready: () -> Boolean, asking: () -> HeldStep?): String {
        if (approval?.voiceExchange == null) return SpokenFinal.LAST_TAP.also { SpokenFinal.log("outcome=last_tap") }
        if (!ready() || !speech.available()) return SpokenFinal.FAILED
        asks = asking() ?: return SpokenFinal.LAST_TAP
        SpokenFinal.log("outcome=asked")
        return SpokenFinal.NOT_DONE
    }

    /**
     * A final action with no control on the screen, such as a reply through a notification. It takes the same
     * reservation and the same guard as a COMMIT tap: the spoken warning, the Stop window, Stop; no voice, no action.
     * [DirectFinal.perform] receives the only [FinalPermit] there is, after the Stop window, and must spend it at the
     * moment it acts.
     */
    fun commitDirect(final: DirectFinal, ownerWords: List<String>, current: () -> Boolean = { true },
                     /** What waits for the owner's yes where nothing can be announced. */ asking: () -> HeldStep? = { null }): Done {
        interrupted = null
        asks = null
        declined = false
        phoneRefused = false
        attempted = false
        val live = approval
        val controls = live?.controls ?: actions.controls
        fun sameRequest() = current() && (live == null || live.controls === controls)
        if (!permit.active() || !sameRequest() || ownerWords.isEmpty() || ownerWords.any { it.isBlank() })
            return Done.Refused("No active instruction.", untouched = true)
        val owner = ownerWords.toList()
        val scope = if (live == null) run else ""
        if (!controls.reserve(scope, owner))
            return Done.Refused("A final action is already in progress.", untouched = true)
        try {
            preflight(final.facts, owner)?.let { return it }
            val announcement = AnnouncedAction(final.facts.kind)
            return announced(final.facts, final.warning, owner, { sameRequest() && ownerWords == owner }, announcement, asking,
                perform = { allowed -> final.perform(FinalPermit.issue(GuardKey,
                    out = { if (!final.byHands) hands.spokenFinal?.window?.out(final.facts.kind) }, allowed = allowed)) })
        } finally {
            controls.dispatched(scope, owner)
        }
    }

    /**
     * A final direct request: a call, or anything that reaches someone without a further screen. The phone's own
     * checks run first, so a request it would refuse is never announced; then the one guard through [commitDirect].
     */
    private fun commitRequest(view: ScreenView, step: Decision, request: Act.Request, ownerWords: List<String>,
                              current: () -> Boolean): Done {
        fun refuse(reason: String, code: String): Done.Refused {
            SpokenFinal.log("outcome=refused reason=$code")
            phoneRefused = true
            return Done.Refused(reason, untouched = true)
        }
        if (DirectRequest.isCall(request) && DirectRequest.number(request) == null) return refuse(NO_NUMBER, "direct_no_number")
        runCatching { hands.requestRefusal(request) }.getOrElse { DirectRequest.refused(DirectRequest.Refusal.REJECTED) }
            ?.let { return refuse(it, "direct_refused") }
        val facts = directFacts(view, step, request)
        // No control on this screen is involved: the warning names only what the phone read from the request.
        val warning = SpokenFinal.words(facts, view.copy(items = emptyList()), step)
            ?: FinalWarning.words(step, fallback = facts.warning())
        return commitDirect(DirectFinal(facts, warning, byHands = true) { permit ->
            if (!permit.spend()) return@DirectFinal Done.Refused(Hands.CHANGED, untouched = true)
            // The phone reads the screen once more before it hands the request over. A touch or a Stop then still counts.
            hands.owner(ownerWords.joinToString("\n")) { current() && permit.holds() }
            val done = hands.perform(request, view)
            if (done !is Done.Refused || !done.untouched) return@DirectFinal done
            if (!permit.holds()) return@DirectFinal Done.Refused(Hands.CHANGED, untouched = true)
            // Android refused to start it: nothing went out, so the planner may still do it on screen.
            phoneRefused = true
            done
        }, ownerWords, current) { HeldStep.of(step, facts, view, facts.recipientOrItem.joinToString(", ").ifEmpty { facts.control }, warning) }
    }

    /**
     * A reply through a notification: always final. The phone finds the notification again and builds the
     * warning from it and the words; the planner's note is never spoken. Sent only through [commitDirect].
     */
    private fun replyNotice(view: ScreenView, act: Act.ReplyNotice, ownerWords: List<String>, current: () -> Boolean): Done {
        fun refuse(reason: String, code: String): Done.Refused {
            SpokenFinal.log("outcome=refused reason=$code")
            phoneRefused = true
            return Done.Refused(reason, untouched = true)
        }
        val desk = hands.notices() ?: return refuse(Notices.Access.NOT_GRANTED.sentence, "notice_unavailable")
        val target = runCatching { desk.target(act.id, act.who, act.app) }.getOrElse { Notices.Target.None(Notices.NO_MATCH) }
        val reply = when (target) {
            is Notices.Target.One -> desk.reply(target.notice, act.text)
            is Notices.Target.Several -> return refuse(Notices.which(target.choices), "notice_several")
            is Notices.Target.None -> return refuse(target.reason, "notice_none")
        }
        val done = commitDirect(reply.final, ownerWords, current) { HeldStep.of(Decision(act, "Replying", Effect.COMMIT), reply.final.facts, view, reply.notice.audience, reply.final.warning) }
        if (asks != null) return done
        val said = reply.sentence(done)
        // The screen is untouched either way; what happened is the reply's own sentence.
        return if (done is Done.Refused) Done.Refused(said, untouched = done.untouched, interruptedFinal = done.interruptedFinal)
            else Done.Unchanged(view, said)
    }

    /**
     * What a final direct request is about. A call names the person the phone finds for its number in Contacts,
     * or the number itself; never the planner's words. Any other final request is announced in the planner's words.
     */
    private fun directFacts(view: ScreenView, step: Decision, request: Act.Request): ActionFacts {
        if (DirectRequest.isCall(request)) {
            val number = checkNotNull(DirectRequest.number(request))
            val name = runCatching { hands.contactName(number) }.getOrNull()?.takeIf { it.isNotBlank() && it.none(LocalDraft::unsafeCharacter) }
            return ActionFacts(view.app, AgentGate.Kind.CALL, if (name == null) number else "", listOfNotNull(name), emptyList(), emptyList())
        }
        return ActionFacts(view.app, AgentGate.Kind.OTHER, "", listOfNotNull(step.recipient.takeIf { it.isNotBlank() }),
            emptyList(), emptyList())
    }

    /** A drag or a swipe the planner marks as final: the owner's yes, or the spoken warning and the Stop window, then the finger. */
    private fun finalFinger(step: Decision, view: ScreenView, notice: String, active: () -> Boolean,
                          blocked: (String) -> Done.Refused): Done {
        val speech = hands.spokenFinal
        if (speech == null) {
            SpokenFinal.log("outcome=announcement_failed reason=speech_unavailable")
            return blocked(SpokenFinal.FAILED)
        }
        fun ready() = active() && !held()
        val words = FinalWarning.words(step, fallback = notice)
        // No button says what it is, so the question has the planner's words, whatever it does.
        val action = ActionFacts(view.app, AgentGate.Kind.OTHER, step.note, listOf(step.recipient).filter { it.isNotBlank() }, emptyList(), emptyList())
        val yes = agreed?.same(action) == true
        agreed = null
        if (!Languages.now.announces && !yes) return blocked(unasked(speech, ::ready) { HeldStep.of(step, action, view, step.recipient, words) })
        val result = speech.run(words, ::ready, step.kind, agreed = yes) { allowed ->
            if (!allowed()) Done.Refused(Hands.CHANGED, untouched = true)
            else hands.performFinal(step.act, view) { allowed() }.also { attempted = yes && !(it is Done.Refused && it.untouched) }
        }
        // A Stop stays one, with its own words.
        if (result is Done.Refused && result.untouched && result.interruptedFinal == null) return blocked(result.reason)
        return result
    }

    /** The app the owner chose for a name that several have. Resolve before binding a preview or a read-only decision. On a page the
     * control stays the one the planner chose. */
    fun resolveTarget(view: ScreenView, apps: List<String>, step: Decision, owner: List<String>): Decision {
        if (step.effect == Effect.COMMIT) return step
        var target = step
        while (true) {
            val next = AppNames.chosen(target.act, apps, owner, actions, view)
            if (next == target.act) return target
            target = target.copy(act = next)
        }
    }

    fun execute(goal: String, view: ScreenView, apps: List<String>, step: Decision,
                ownerWords: List<String>, more: Boolean = false, openOnly: Boolean = false,
                exact: Boolean = false,
                current: () -> Boolean = { true }): Done {
        interrupted = null
        asks = null
        declined = false
        phoneRefused = false
        attempted = false
        // A redacted page can still be left with Back. Never direct text to a private field.
        if (step.act is Act.Type && (view.secret || view.items.any { it.ref == step.act.ref && it.secret }) ||
            step.act is Act.Paste && (view.secret || view.items.any { it.ref == step.act.ref && it.secret }))
            return Done.Refused(AgentGate.HANDOVER, untouched = true)
        // Only the loop can show a saved answer.
        if (step.showAnswer) return Done.Refused(AgentGate.HANDOVER, untouched = true)
        val live = approval
        val controls = live?.controls ?: actions.controls
        fun sameRequest() = current() && (live == null || live.controls === controls)
        fun active() = permit.active() && sameRequest() && retryCurrent()
        // Live owns this reservation across runs. The panel shares it only within one run.
        val scope = if (live == null) run else ""
        val words = ownerWords.joinToString("\n")
        // A preview is already bound to its checked target.
        // Never reinterpret it here, even if a launcher choice has changed.
        if (!exact) {
            cited(view, step)?.let { person ->
                if (!permit.active() || !current() || goal.isBlank()) return Done.Refused("No active instruction.")
                if (!openSavedChat(person, current)) return Done.Refused("I couldn’t open that chat.")
                return Done.Changed(hands.observe() ?: view)
            }
            val target = resolveTarget(view, apps, step, ownerWords)
            if (target != step) return execute(goal, view, apps, target, ownerWords, more,
                openOnly = openOnly, current = current)
            // The tap and the resulting field each need their own screen check.
            if (step.effect != Effect.COMMIT && words.isNotBlank()) SearchBox.bar(view, step.act)?.let { tap ->
                fun search(screen: ScreenView, act: Act): Done {
                    val next = step.copy(act = act)
                    return execute(goal, screen, apps, next, ownerWords, more, exact = true, current = current)
                }
                val opened = when (val result = search(view, tap)) {
                    is Done.Refused -> return result
                    is Done.Changed -> result.view
                    is Done.Unchanged -> result.view // Only the input focus may have changed.
                }
                val typing = SearchBox.typing(view, opened, step.act as Act.Type)
                    ?: return Done.Refused(FieldSwap.CHANGED, untouched = false)
                val typed = search(opened, typing)
                // The bar was tapped, so the screen is no longer the one the planner saw.
                return if (typed is Done.Refused && typed.untouched) typed.copy(untouched = false) else typed
            }
        }
        if (step.act is Act.Remember || step.act is Act.Forget || step.act is Act.SeePhoto || step.act is Act.ReadFile || step.act is Act.ReadText) return Done.Refused("Memory requires the planner.", untouched = true)
        // The planner reads why and says so. It is no failure of the request.
        OwnPages.refusal(view, step.act)?.let { phoneRefused = true; return Done.Refused(it, untouched = true) }
        (step.act as? Act.Swipe)?.let { Swiping.refusal(view, it, step.effect == Effect.COMMIT) }
            ?.let { phoneRefused = true; return Done.Refused(it, untouched = true) }
        if (step.effect == Effect.COMMIT) hands.fingerRefusal(step.act, view)?.let { phoneRefused = true; return Done.Refused(it, untouched = true) }
        if (step.act is Act.PutInChat || step.act is Act.ShowPictures) return Done.Refused("The chat is not on the screen.", untouched = true)
        if (step.act is Act.Draw) return Done.Refused("A drawing touches nothing on the screen.", untouched = true)
        if (!active() || goal.isBlank() || ownerWords.isEmpty() || ownerWords.any { it.isBlank() })
            return Done.Refused("No active instruction.")
        if (step.following.isNotEmpty() || step.act is Act.Ask || step.act is Act.GiveUp || step.act is Act.Finish ||
            step.act is Act.Point || step.act is Act.FindPictures || step.act is Act.LookCloser)
            return Done.Refused("Pass one screen action.")
        actions.observeNotices(view)
        // PhoneHands also rechecks this callback at the actual dispatch boundary.
        hands.owner(words, if (openOnly || resumed != null) ::active else current)
        if (step.note != shown && (step.effect != Effect.COMMIT || step.act is Act.DragDrop || step.act is Act.Swipe)) onStep(step.note)
        shown = null
        if (!active()) return Done.Refused("Instruction changed.")
        // Where the owner is asked first, the words are written without Enter, so that they stand there meanwhile.
        if (!Languages.now.announces && step.act is Act.Type && step.effect == Effect.COMMIT) {
            phoneRefused = true
            return Done.Refused(NO_ENTER, untouched = true)
        }
        if (step.act is Act.DragDrop) {
            fun blocked(reason: String) = Done.Refused("I didn’t start the drag. $reason", untouched = true)
            val plan = DragDrop.plan(view, step.act) ?: return blocked("I couldn’t find the item or the spot on this screen.")
            // A drag the planner marks as a final action gets the same spoken warning and Stop window as any other.
            if (step.effect == Effect.COMMIT) return finalFinger(step, view, plan.notice, ::active, ::blocked)
            if (!active() || held()) return blocked("The request changed or was interrupted.")
            val result = hands.performFinal(step.act, view) { active() && !held() }
            if (result is Done.Refused && result.untouched) return blocked(result.reason)
            return result
        }
        // As strict as a final drag: after its warning the whole page must be the one it was chosen on.
        if (step.act is Act.Swipe && step.effect == Effect.COMMIT)
            return finalFinger(step, view, "Swiping on this page", ::active) { Done.Refused("I didn’t swipe. $it", untouched = true) }
        if (step.act is Act.ReplyNotice) return replyNotice(view, step.act, ownerWords) { sameRequest() }
        if (step.effect == Effect.COMMIT && step.act is Act.Request)
            return commitRequest(view, step, step.act, ownerWords) { sameRequest() }
        if (step.effect == Effect.COMMIT) {
            val owner = ownerWords.toList()
            if (!controls.reserve(scope, owner))
                return Done.Refused("A final action is already in progress.", untouched = true)
            try {
                val result = commit(view, apps, step, owner) { sameRequest() && ownerWords == owner }
                return result
            } finally {
                // Release the in-flight reservation even on interruption.
                controls.dispatched(scope, owner)
            }
        }
        if (openOnly && !more && step.act is Act.OpenApp) return hands.performOpenOnly(step.act, view)
        val result = hands.perform(step.act, view, more)
        if (step.act is Act.Type && step.cite != null && result is Done.Changed && active() &&
            AgentGate.messageField(view, step.act)) {
            // A planner can cite the saved person while writing instead of on the final tap.
            // The send still needs a current contact and a verified conversation.
            val use = approval?.personal
            use?.byId(step.cite.fact)?.let(use::cite)
        }
        return result
    }

    /** A shortcut on a page that was only read. It presses nothing there and is never final, so of [execute] it needs the checks of the
     * request alone. */
    fun move(page: ReadPage, move: ReadPage.Move, ownerWords: List<String>, current: () -> Boolean): Moved {
        interrupted = null
        asks = null
        declined = false
        phoneRefused = false
        attempted = false
        val live = approval
        val controls = live?.controls ?: actions.controls
        fun active() = permit.active() && current() && (live == null || live.controls === controls) && retryCurrent()
        if (!active() || ownerWords.isEmpty() || ownerWords.any { it.isBlank() }) return Moved.NOT
        // PhoneHands also rechecks this callback at the actual dispatch boundary.
        hands.owner(ownerWords.joinToString("\n"), if (move.step.act is Act.OpenApp) ::active else current)
        if (move.step.note != shown) onStep(move.step.note)
        shown = null
        return if (active()) hands.move(move, page) else Moved.NOT
    }

    companion object {
        /** For the planner, where the owner is asked before a final step: words that Enter would send. */
        const val NO_ENTER = "Not done: Enter can send here. Type the same without submit, effect NONE, then Tap the button that sends, COMMIT. Without such a button Finish: the last tap is the owner's."
        /** What a refusal says to the owner: one that is meant for the planner is not for them. */
        fun toOwner(reason: String) = if (reason == NO_ENTER) SpokenFinal.NOT_DONE else reason
        /** A direct call whose address names no phone number, or a code. */
        const val NO_NUMBER = "A direct call needs a phone number in its address, not a code with * or #. Nothing was dialled. Do it on screen instead."
        fun sameScreen(first: ScreenView, second: ScreenView) =
            first.app == second.app && first.appName == second.appName && first.dialog == second.dialog &&
                first.paymentMetadata == second.paymentMetadata && first.keyboard == second.keyboard &&
                first.items == second.items && first.partial == second.partial
    }
}