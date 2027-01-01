package dev.airhand.phone

/** What the phone does without the planner. At most one of these is set. [own]: no pattern of navigation, so its result is checked
 * the way of [LocalMoves.ended]. [quick]: the decision model chose it. */
internal class Direct(val app: AppNames.Choice? = null, val scroll: Direction? = null, val step: Decision? = null, val own: Boolean = false, val quick: Boolean = false)

/**
 * One request, as far as the phone may carry it out without the planner. It reads a page and keeps nothing of it.
 * [app]: the words are the owner's own first ones, so an app may be opened by its bare name. [whole]: they are one whole wish that nothing was
 * done for yet. [quick]: the answer of the decision model, if it may count.
 */
internal class Wish(goal: String, private val owner: List<String>, private val app: Boolean, private val whole: Boolean, private val settled: Boolean,
                    private val quick: QuickChoice.Answer?, private val apps: List<String>, private val actions: SessionActions, private val hands: Hands,
                    /** False: the owner said something before that is still open, so only the decision model may say whether this stands for itself. */ private val alone: Boolean = true) {
    private val said = LocalMoves.said(goal)
    /** Words that only a player can be meant by. What no player takes is the planner's, and not a move of the decision model. */
    val playback get() = alone && whole && Reflexes.settledMediaPause(said) != null

    /** The fixed patterns, then the move of the decision model. They read the data of the page, never its picture. */
    fun on(view: ScreenView): Direct? {
        if (!alone) return chosen(view)?.let { Direct(step = it, own = true, quick = true) }
        if (app) Reflexes.appShortcut(said)?.let { AppNames.choice(it, apps, owner.map(LocalMoves::said), actions) }
            // The phone never asks which app; the planner picks or asks.
            ?.takeIf { it.selected != null }?.let { return Direct(app = it) }
        if (!whole) return null
        // A plain vertical command needs no model to identify a list. The driver picks it on the dispatch read.
        Reflexes.directScroll(said, view, Reflexes.scrollOnly(said))?.let { return Direct(scroll = it) }
        (Reflexes.navigationOnly(said, view, apps)
            ?: if (settled) Reflexes.settled(said, view, apps, hands::qualifiedApp) else null)?.let { return Direct(step = it) }
        // Pause and play of a call's new request come here when no player in front took them ([VoiceSession]).
        Reflexes.settledMediaPause(said)?.let { pause ->
            Playback.step(said, view, pause)?.let { return Direct(step = it, own = true) }
            // The media key reaches the player that sounds, whichever app is in front, and what it did is checked. With nothing
            // playing, "pause it" means something else, such as a stopwatch, and a play could start another app: the planner's.
            return if (pause && hands.soundPlays) Direct(step = Decision(Act.Control(SystemControl.MEDIA, "pause"), "Pausing", Effect.CHANGE), own = true) else null
        }
        return chosen(view)?.let { Direct(step = it, own = true, quick = true) }
    }

    /** What the decision model chose as a step that passes every check of [LocalMoves], or null. */
    fun chosen(view: ScreenView): Decision? {
        val answer = quick ?: return null
        val kind = answer.usable ?: return null
        return runCatching { LocalMoves.choose(kind, answer.app, said, view, apps, actions.moves, hands.setsBrightness).step }.getOrNull()
            // The key would reach no player, and "Paused." would be untrue.
            ?.takeIf { it.act != Act.Control(SystemControl.MEDIA, "pause") || hands.soundPlays }
    }

    /** The app the owner chose earlier in this session, for a bare name such as Clock. */
    fun resolved(step: Decision) = step.copy(act = AppNames.chosen(step.act, apps, owner, actions))
}

/**
 * A page as it was read while its picture is still on the way. Android can refuse that picture a moment later, and until then nobody
 * may be told what the page says. So its text does not leave this class: whoever speaks, records, plans or keeps a page takes a [ScreenView], and
 * there is no way from here to one. Out come a [Move] and what became of it ([Moved]), which name nothing of the page.
 *
 * [page] carries a stamp as if it had its picture when the reading itself passed all that is checked before one is taken ([PagePictures.clear]).
 */
internal class ReadPage(private val page: ScreenView) {
    /** [step] names no more than an app of this phone and the number of a list. */
    class Move(val step: Decision, val own: Boolean, val quick: Boolean) {
        /** For the planner's history: a number of a page that the planner never saw would mislead it. */
        val told get() = (step.act as? Act.Scroll)?.let { step.copy(act = it.copy(ref = null)) } ?: step
    }

    /** What the phone does for [wish] at once. Whatever presses something on the page waits for its picture, because until then rows and buttons
     * can still come. So does what leaves or moves a page that is not clear. */
    fun move(wish: Wish): Move? {
        // The owner is told first that this page is not read.
        if (PrivateScreens.notice(page) != null) return null
        val found = wish.on(page) ?: return null
        val step = wish.resolved(found.step ?: found.scroll?.let { Decision(Act.Scroll(null, it), "Scrolling") }
            ?: Decision(Act.OpenApp(found.app?.selected ?: return null), "Choosing an app"))
        val act = step.act
        val may = when (act) {
            Act.Home, Act.Lock, is Act.Control -> true
            is Act.Own -> !act.move.shows || Reflexes.clearPage(page)
            Act.Back, is Act.Scroll, is Act.Zoom, is Act.OpenApp, is Act.OpenSettings -> Reflexes.clearPage(page)
            else -> false
        }
        return if (may && step.effect != Effect.COMMIT) Move(step, found.own, found.quick) else null
    }

    /** What became of [move], which ran on this page. The endings are those of [AgentLoop] for the same moves. */
    fun came(move: Move, done: Done): Moved {
        val act = move.step.act
        val after = when (done) { is Done.Changed -> done.view; is Done.Unchanged -> done.view; is Done.Refused -> null }
        // A control of the phone reports in the phone's own words, and knows no page. Of any other refusal only a reason that is known to name
        // nothing is told.
        val report = when (done) {
            is Done.Changed -> if (AgentWire.direct(act)) done.report else ""
            is Done.Unchanged -> if (AgentWire.direct(act)) done.report else ""
            is Done.Refused -> (if (done.untouched) "Not done. " else "") + when {
                done.reason == Hands.CHANGED -> "The page changed just before."
                AgentWire.direct(act) || done.reason in REASONS || act is Act.OpenSettings && done.reason == act.page.missing -> done.reason.take(200)
                else -> "The phone did not take this step."
            }
        }
        return Moved(if (done is Done.Refused && done.untouched && !Scrolling.taken(act, done)) null else end(move, done, after), report, refused = after == null) { moves, words, run ->
            if (after != null && LastMove.repeatable(move.step)) moves.made(act, page, after, words, run, quiet = true, again = false)
        }
    }

    private fun end(move: Move, done: Done, after: ScreenView?): Moved.End? {
        val act = move.step.act
        fun good(words: String, quiet: Boolean? = null) = Moved.End(AgentState.FINISH, words, FeedbackKind.AGENT_VISIBLE, quiet)
        fun failed(words: String) = Moved.End(AgentState.FAILED, words)
        fun unsure(words: String) = Moved.End(AgentState.UNVERIFIED, words)
        if (move.own) LocalMoves.ended(act, page, done)?.let { (words, quiet) -> return good(words, quiet) }
        return when (act) {
            Act.Lock -> if (after != null) good("Your phone is locked.") else null
            Act.Back, Act.Home -> {
                val button = if (act == Act.Back) "Back" else "Home"
                if (after == null) failed("I couldn’t press $button.")
                else if (done is Done.Changed) good("Pressed $button.")
                // The decision model may have meant something else by it, so the planner looks.
                else if (move.own && act == Act.Back) null else unsure("I couldn’t confirm the screen changed.")
            }
            is Act.OpenApp -> if (after?.appName == act.name) good("${act.name} is open.")
                else failed(if (after != null || (done as Done.Refused).reason == LaunchCheck.UNCONFIRMED) LaunchCheck.UNCONFIRMED else "I couldn’t open the app.")
            is Act.Scroll -> when {
                after == null -> failed(if (Scrolling.taken(act, done)) Scrolling.TAKEN else "I couldn’t scroll here.")
                done is Done.Changed && after.app == page.app && after.window == page.window && after.dialog == page.dialog && !after.unreadable &&
                    after.items != page.items -> good("Scrolled ${act.direction.name.lowercase()}.")
                done is Done.Unchanged && done.ended -> good("You’re already at the ${if (act.direction == Direction.UP) "top" else "bottom"}.", quiet = false)
                else -> unsure("I couldn’t confirm the screen moved.")
            }
            else -> null
        }
    }
}

/** Why a step on a page was not taken, in words that name nothing of it. */
private val REASONS = Scrolling.Held.entries.map { it.reason } + PassingPanel.IN_WAY + ScreenChange.NOTE

/** What became of a [ReadPage.Move]. It was tried, so it is not made again. [end]: how the request ends with it. Null: that is the planner's to say,
 * on a look of its own. [report]: the phone's words for a control, or why the step was not taken. [refused]: Android, the page or the phone
 * itself did not take it. */
internal class Moved(val end: End?, val report: String = "", val refused: Boolean = false, private val keep: (LastMove, List<String>, String) -> Unit = { _, _, _ -> }) {
    class End(val state: AgentState, val words: String, val kind: FeedbackKind = FeedbackKind.AGENT_UNVERIFIED, val quiet: Boolean? = null)

    /** For "again" and "next", which compare pages on the phone ([LastMove]). */
    fun kept(moves: LastMove, words: List<String>, run: String) = keep(moves, words, run)

    companion object {
        /** The hands never had it: the page is not theirs any more, the screen is off, or the request had ended or changed before. */
        val NOT = Moved(null)
    }
}
