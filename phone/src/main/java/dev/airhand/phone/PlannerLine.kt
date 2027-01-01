package dev.airhand.phone

import android.graphics.BitmapFactory
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Nothing was sent: the screen moved just before the question, so the loop looks again first. */
internal class MissedPicture : Exception()

/**
 * The planner's one connection. It stays open while a voice session needs it, and the provider remembers what was said
 * on it, so a step sends only what is new: its results, a fresh picture and the screen data. [LineProvider] holds what differs
 * between OpenAI and Anthropic.
 *
 * Where web search slows every step, this line has none, and [search] is a second connection of the same planner that has it. A [Request]
 * asks that one when it needs the web and goes on here with what was found.
 *
 * What is known before a request is sent ahead without asking for an answer: the rules when the session opens, and the
 * current screen when the owner starts to speak, where that saves time.
 *
 * A request that loses the connection goes on with a new one ([Request]). Nothing here acts on the phone.
 */
internal class PlannerLine(
    @Volatile private var profile: LineProfile,
    private val medium: () -> Boolean = { PlannerLine.medium },
    private val mime: (ByteArray) -> String = ::imageType,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Runs a job after some milliseconds and returns what cancels it. */
    private val after: (Long, () -> Unit) -> () -> Unit = ::later,
    /** The skills to have ahead, asked whenever a request begins. A call gives the same ones to its end. */
    private val sets: () -> SkillSet = Skills::now,
    /** Never held while it waits for this line, so this one may wait for it. */
    internal val search: PlannerLine? = null,
    private val socket: () -> ModelLink
) : AutoCloseable {
    /** For the timing log: what happened on the line, never what was said. */
    private enum class Event { CONNECTED, RULES, PICTURE, ANSWER, AGAIN, BUSY, LOST, UNUSABLE, SKILLS, RESTED, CLOSED }

    internal val provider = profile.provider
    @Volatile private var link: ModelLink? = null
    @Volatile private var closed = false
    private var tier = profile.speed
    /** The speed picked in Setup. It starts with the next request, on the same connection. */
    @Volatile private var wanted = profile
    private var previous: String? = null
    /** Tokens the provider already holds for this chain. They count in the size of each later call. */
    private var held = 0
    /** The picture sent ahead, until the first question uses or passes it over. */
    private var sent: ByteArray? = null
    /** When the line was last in use. The provider may close one that has been idle for a while. */
    private var used = 0L
    /** Counts uses of the line, so a rest that was planned before one of them does nothing. */
    private var uses = 0
    @Volatile private var rest: (() -> Unit)? = null

    /** When a skill was last used in this conversation. A request soon after begins with it. */
    private val recent = mutableMapOf<Skill, Long>()

    /** What this conversation has ahead. For tests. */
    internal val holds: SkillSet get() = ahead

    val isOpen get() = link != null
    /** A request is being answered on this line. */
    @Volatile var working = false
        private set

    /** Another speed of the same model, for the next request. Never waits for a running one. */
    fun speed(next: LineProfile) {
        if (next.model == profile.model && next.provider === provider) wanted = next
        next.searching()?.let { search?.speed(it) }
    }

    /** The skills this conversation has ahead: in the rules that went out, in what is still to be sent and in what an answer may do. */
    @Volatile private var ahead = sets()

    /** Only between two requests. Rules that went ahead with other skills are no beginning for the next one: it sends its own. */
    private fun settle() {
        val now = sets()
        if (now == ahead) return
        ahead = now
        clear()
    }

    private fun adopt() {
        if (working) return
        settle()
        if (wanted == profile) return
        profile = wanted
        tier = profile.speed
    }

    /** Never waits for a running call: closing the connection is what ends it. */
    override fun close() {
        if (closed) return
        closed = true
        search?.close()
        awake()
        val open = link
        link = null
        open?.close()
        if (open != null) note(Event.CLOSED)
    }

    /** The connection that was opened with a key which has been removed or replaced since. */
    @Volatile private var spent: ModelLink? = null

    /** The stored key was removed or replaced. The connection opened with it ends at once if nothing runs on it, else with the request that does. No other
     * request is asked on it. This waits for a call that runs, so not on a thread that somebody needs. */
    fun keyChanged(slot: KeySlot) {
        if (provider.slot != slot) return
        val lines = listOfNotNull(this, search).filter { line -> line.link?.also { line.spent = it } != null }
        for (line in lines) synchronized(line) { if (!line.working) line.retire() }
    }
    private fun retire() {
        if (link != null && link === spent) { forget(); note(Event.CLOSED) }
        spent = null
    }

    private fun forget() {
        link?.close()
        link = null
        clear()
    }

    private fun clear() {
        previous = null
        held = 0
        sent = null
    }

    private fun awake() {
        rest?.invoke()
        rest = null
    }

    /** An open line with nothing to do closes by itself. The next words open another. */
    private fun rest() {
        awake()
        if (closed || link == null) return
        val use = ++uses
        rest = after(REST_MS) {
            synchronized(this) {
                if (use != uses || closed || link == null) return@synchronized
                rest = null
                forget()
                note(Event.RESTED)
            }
        }
        // Closed between the check and the timer: leave none behind.
        if (closed) rest?.invoke()
    }

    /** Opens the connection and sends the rules. Off the main thread. A failure costs only the head start. The one for the web is only opened: its rules go
     * with its first question, so they cost nothing where none is asked. */
    fun open(permit: AccessWindow) {
        ready(permit)
        search?.dial(permit)
    }

    private fun dial(permit: AccessWindow) = quietly(permit) { connection(permit).ping() }

    private fun ready(permit: AccessWindow) = quietly(permit) {
        if (previous != null) return@quietly
        // The first use of the clock and the writer costs a fifth of a second on a cold start. Spend it here.
        LineWire.opening("", AgentWire.now(), ScreenView("", "", emptyList()), emptyList(), emptyList())
        if (!provider.rulesDue(profile, effort(), ahead)) return@quietly connection(permit).ping()
        val began = clock()
        exchange(permit, provider.ahead(profile, null, null, tier, effort(), ahead), null, null)
        note(Event.RULES, clock() - began)
    }

    /** Sends the screen the owner is looking at as they start to speak. [view] gives a picture only if it may be shown, and
     * is asked again at the moment of sending. */
    fun show(view: ScreenView, permit: AccessWindow) {
        ahead(view, permit)
        search?.dial(permit)
    }

    private fun ahead(view: ScreenView, permit: AccessWindow) = quietly(permit) {
        if (sent != null) return@quietly
        // Nothing of the screen leaves the phone early where that saves no time. The connection is made ready.
        if (!provider.picturesAhead) { if (link == null) connection(permit).ping(); return@quietly }
        val picture = view.picture ?: return@quietly
        val began = clock()
        exchange(permit, provider.ahead(profile, picture to mime(picture), previous, tier, effort(), ahead), picture, null) {
            view.picture != null
        }
        sent = picture
        note(Event.PICTURE, clock() - began, picture.size)
    }

    /** What goes ahead on this line right now. */
    @Volatile private var warming: AccessWindow? = null

    /** Takes this line for a question. What goes ahead on it is waited for, and gives way as soon as the question ends. */
    private fun <T> held(permit: AccessWindow, work: () -> T): T {
        permit.bind { warming?.let { it.close(); link?.close() } }
        return synchronized(this) { permit.unbind(); work() }
    }

    private fun quietly(permit: AccessWindow, send: () -> Unit) = synchronized(this) {
        warming = permit
        try { prepare(permit, send) } finally { warming = null }
    }

    private fun prepare(permit: AccessWindow, send: () -> Unit) {
        if (!working) retire()
        adopt()
        // A line at rest may have been closed by the other side. That shows only when it is used, so then try a new one once.
        for (attempt in 1..2) {
            if (closed || !permit.active()) return
            val reused = link != null
            try {
                send()
                return rest()
            } catch (_: MissedPicture) {
                return rest()
            } catch (_: Exception) {
                note(Event.LOST)
                forget()
                if (!reused) return
            }
        }
    }

    /** The request is over. The next one starts from the rules again, not from this one's screens. */
    @Synchronized fun finished() {
        search?.takeIf { it.working }?.finished()
        working = false
        retire()
        clear()
        adopt()
        tier = profile.speed
        rest()
    }

    private fun effort(low: Boolean = false) = if (!(low && provider.effortCanChange) && medium() && profile.effort == "low") "medium" else profile.effort

    /** A picture was taken and then dropped because the screen moved. That is no private page. */
    private fun missed(view: ScreenView) = Pictures.allowed && view.frame != null && view.pictureBlock.let { it == null || it == PictureBlock.UNKNOWN }

    /** The line could not answer. [stale]: it was idle for a while, and nothing came back at all. [busy]: the provider refused this
     * service tier, and a slower one is left to ask. Neither says that the connection is bad. */
    private class Lost(val stale: Boolean, val busy: Boolean = false) : Exception()

    /**
     * One request at a time, a new one whenever the run changes. It keeps everything that was done, because the provider remembers
     * this only on the connection.
     *
     * A lost connection is replaced once per question, and the new one is told what was done. If the first step already went out
     * while the answer was arriving, the question is never asked again: the loop records the step and looks at the screen first.
     * An answer that cannot be used is asked for once more with the reason, then on a new connection. Every further failure ends
     * the request with its true reason.
     */
    inner class Request : Brain {
        override val info = wanted.describe(Part.BRAIN)
        override fun warm() = ready(AccessWindow.agent(clock) { !closed })

        /** The line its next question goes to. */
        private var on = this@PlannerLine
        /** The goal for which that was chosen, and what the decision model said of it. */
        private var chosen: String? = null
        private var said: Boolean? = null
        /** The last question was given up, so it is chosen for anew. */
        private var dropped = false
        /** The last answer needs the web, and what the planner had noted beside that. Both belong to its question alone. */
        private var wanting = false
        private var carried = ""

        /** The decision model says whether the web comes first. Not known: the planner says so itself if it needs it. */
        private fun choose(goal: String, progress: BrainProgress) {
            if (search == null || chosen == goal && !dropped) return
            if (chosen != goal) said = progress.web()
            chosen = goal
            dropped = false
            wanting = false
            carried = ""
            turn(if (said == true) search else this@PlannerLine, if (said == null) "late" else "quick")
        }

        /** The next question goes to [line], which is told everything. What the other one was told of this request ends there. */
        private fun turn(line: PlannerLine, why: String) {
            if (line !== on) {
                if (on !== this@PlannerLine) on.finished() else if (goalSent != null) clear()
                goalSent = null
                on = line
            }
            runCatching { TimingLog.i("AirhandTiming", "Planner line asks=${if (line === search) "search" else "steps"} why=$why") }
        }

        private var run: String? = null
        private var misses = 0
        private var goalSent: String? = null
        private var webSent: Map<String, Any?>? = null
        private var beforeSent = emptyList<SaidBefore>()
        /** What was said, as far as the connection has been told: the number of the last entry, and a sentence that was still being spoken. */
        private var heard = 0
        private var overheard: String? = null
        private var unusable = 0
        /** What the planner is told with its next question of its last answer, when that or a part of it was not usable. */
        private var reason: String? = null
        private var losses = 0
        /** This question already lost its connection, or found an idle one closed. Kept while the loop looks again for a picture. */
        private var lost = false
        private var stale = false
        private var chain: String? = null
        /** Every step of this request, oldest first. The loop passes only the newest. */
        private val done = mutableListOf<Turn>()
        /** Those of [done] the connection has been told about. */
        private val told = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Turn, Boolean>())

        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
            next(goal, view, history, apps, permit, run, BrainProgress.Silent)

        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String,
                          progress: BrainProgress): Decision {
            var answered = false
            try { return held(permit) { answer(goal, view, history, apps, permit, run, progress) }.also { answered = true } }
            finally { if (!answered && !permit.active()) dropped = true }
        }

        private fun answer(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String,
                           progress: BrainProgress): Decision {
            if (this.run != run) begin(run)
            remember(history)
            var acted = false
            val watched = object : BrainProgress by progress {
                override fun first(step: Decision) { acted = true; progress.first(step) }
            }
            adopt()
            working = true
            // A search can take longer than a line may rest, and the timer must not wait for it here.
            awake()
            choose(goal, watched)
            val began = clock()
            try {
                while (true) try {
                    val answer = if (on === this@PlannerLine) ask(goal, view, apps, permit, watched) else on.used(permit) { ask(goal, view, apps, permit, watched) }
                    asked(); losses = 0; unusable = 0
                    if (wanting) turn(checkNotNull(search), "planner") else if (on !== this@PlannerLine) { carried = ""; turn(this@PlannerLine, "found") }
                    wanting = false
                    if (answer != null) return answer
                } catch (problem: Lost) {
                    if (!permit.active()) throw problem
                    val harmless = problem.busy || problem.stale && !stale
                    if (!harmless) losses++
                    // The loop records the step and looks again before anything else is asked, so it is never done twice.
                    if (acted) { asked(); throw Blocked(LOST, FeedbackKind.NETWORK, retryable = losses < MOST_LOSSES) }
                    if (!harmless && (lost || losses >= MOST_LOSSES)) throw Blocked(LOST, FeedbackKind.NETWORK, retryable = false)
                    if (problem.stale) stale = true
                    if (!harmless) lost = true
                    note(Event.AGAIN, clock() - began)
                } catch (problem: LineWire.Unusable) {
                    asked()
                    // The loop tells the planner of a step that went out early. "No step of it ran" would say the opposite.
                    reason = problem.reason.told.takeUnless { acted }
                    note(Event.UNUSABLE, clock() - began, reason = problem.reason)
                    // Asked twice on one conversation without a usable answer: the next question starts a new one.
                    if (++unusable % 2 == 0) on.run { synchronized(this) { forget() } }
                    throw problem
                }
                @Suppress("UNREACHABLE_CODE") error("Unreachable")
            } finally { rest() }
        }

        /** The skills this request has open, in the order they came, and those whose rules this connection was given. */
        private val skills = linkedSetOf<Skill>()
        private val taught = mutableSetOf<Skill>()
        /** How many the planner had sent to it. */
        private var opened = 0
        private fun left() = Skills.MOST - opened

        /** The maps of apps this request needs, and those this connection was given. */
        private val maps = linkedSetOf<AppMap>()
        private val charted = mutableSetOf<AppMap>()
        /** The owner's words in which the names of apps were looked for, each once: what the decision model ruled out for them stays out. */
        private var searched = emptyList<String>()
        private fun chart(said: List<String>, view: ScreenView, apps: List<String>, needs: QuickChoice.Needs?) = AppMaps.due(said, view, apps, needs).forEach { map ->
            if (maps.size < AppMaps.MOST && maps.add(map)) runCatching { TimingLog.i("AirhandTiming", "Planner line map=${map.name} in_front=${map.shows(view)}") }
        }

        /** For the timing log: names from the app's own files and who opened them. */
        private fun open(more: Collection<Skill>, by: String) {
            val fresh = more.filter(skills::add)
            if (fresh.isNotEmpty()) runCatching { TimingLog.i("AirhandTiming", "Planner line skills=${fresh.joinToString("+") { it.name }} by=$by way=${ahead.way.name.lowercase()}") }
        }

        override val camera get() = shown
        private var shown: CameraSight.View? = null
        /** The last saved photo the planner asked for. A new connection is shown it again. */
        private var album: MemoryPhoto? = null
        /** What the last Recall found. The view carries it once. */
        private var recalled: String? = null
        /** What this request read in files, the newest last. A new connection is given the newest of it again. */
        private val sights = mutableListOf<FileSight>()
        private var shownFor: String? = null
        /** What the owner showed when they asked for [goal], or last showed in this call. A new connection is told the same again, also
         * when the camera is off by then. */
        private fun sight(goal: String, opening: Boolean): CameraSight.View? {
            if (shownFor != goal) {
                shownFor = goal
                val now = CameraSight.now()
                // The line remembers what this request was given. With the camera off, only something newer is sent again.
                if (!opening && now?.ageMs != null && shown.let { it?.picture != null && it.at >= now.at }) return null
                shown = now
            } else if (shown?.picture == null) shown = CameraSight.now() ?: shown?.takeIf { it.ageMs == null }
            return shown
        }

        /** The last question carried its picture. The view may drop it while the answer is on its way. */
        private var pictured = false

        private fun asked() { lost = false; stale = false }

        private fun begin(run: String) {
            this.run = run
            if (on !== this@PlannerLine) on.finished()
            on = this@PlannerLine
            chosen = null
            // Also when the request before it never said that it was over.
            retire()
            settle()
            asked()
            misses = 0
            goalSent = null
            shown = null
            shownFor = null
            album = null
            recalled = null
            sights.clear()
            webSent = null
            beforeSent = emptyList()
            heard = 0
            overheard = null
            unusable = 0
            reason = null
            losses = 0
            chain = null
            done.clear()
            told.clear()
            skills.clear()
            taught.clear()
            maps.clear()
            charted.clear()
            searched = emptyList()
            opened = 0
            // Rules that stand ahead are known without being opened. To name them here would say that this request needs them.
            open(recent.filter { (skill, at) -> clock() - at < Skills.RECENT_MS && !ahead.stands(skill) }.keys, "recent")
        }

        /** Joins the newest steps to what is known. The loop may have reworded a result since, and drops steps on a correction. */
        private fun remember(history: List<Turn>) {
            fun same(old: Turn, new: Turn) = old === new || history.none { it === old } && old.decision.act == new.decision.act &&
                old.decision.note == new.decision.note
            val shared = (minOf(done.size, history.size) downTo 0).first { n ->
                (0 until n).all { same(done[done.size - n + it], history[it]) }
            }
            val from = done.size - shared
            for (i in 0 until shared) {
                val old = done[from + i]
                if (old.result == history[i].result && old in told) told += history[i]
                done[from + i] = history[i]
            }
            done += history.drop(shared)
        }

        /** Null: no step, it needs the web first. */
        private fun ask(goal: String, view: ScreenView, apps: List<String>, permit: AccessWindow, progress: BrainProgress): Decision? = with(on) {
            var text = question(goal, view, apps, permit, progress, pending = carried)
            chain = previous
            goalSent = goal
            webSent = view.web
            beforeSent = view.before
            talk(view)?.let { block ->
                block.said.lastOrNull()?.let { heard = maxOf(heard, it.first) }
                overheard = block.saying ?: overheard
            }
            told += done
            var notes = carried
            var fromWeb = ""
            while (true) {
                val answer = LineWire.answer(text, view, pictured, final = done.any { it.decision.effect == Effect.COMMIT }, skills, left(), ahead, profile.searches)
                opened += answer.opens.count { !ahead.stands(it) }
                open(answer.opens, "planner")
                open(listOfNotNull(answer.lacks), "step")
                // Sent ahead, the rules of every skill can be read: one that was not named is only noted.
                open(answer.used, "step")
                // A skill without its own steps cannot signal use through a step. Keep it current across follow-ups while open.
                for (skill in answer.opens + answer.used + skills.filter { it.steps.isEmpty() && it.adds == null }) this@PlannerLine.recent[skill] = clock()
                // A search ended its conversation. Keep plain findings, with addresses apart for follow-ups.
                val searched = previous == null
                val finding = if (searched) ChatText.withoutCitations(answer.notes) else answer.notes
                notes = Notes.join(notes, finding)
                // What was noted before the search is no part of the web's answer.
                if (searched) { fromWeb = Notes.join(fromWeb, finding); progress.finding(fromWeb) }
                reason = answer.told
                answer.flaw?.let { note(Event.UNUSABLE, reason = it) }
                wanting = answer.search
                if (answer.search && answer.decision == null) { carried = notes; return null }
                answer.decision?.let {
                    val act = it.act
                    val plain = if (searched && act is Act.Finish) act.copy(summary = ChatText.withoutCitations(act.summary).ifBlank { act.summary }) else act
                    return it.copy(act = plain, notes = notes)
                }
                // Only the rules are missing. They go to the same conversation at once, with no new look at the screen.
                text = question(goal, view, apps, permit, progress, LineWire.opened(answer.lacks, came = answer.opens.any { !ahead.stands(it) }), notes)
                chain = previous
            }
            @Suppress("UNREACHABLE_CODE") error("Unreachable")
        }

        /** The conversation goes on while the request runs. The chat page has no voice beside it: its messages arrive as the goal. */
        private fun talk(view: ScreenView) = view.thread?.conversation?.takeUnless { view.chat }

        /** What the connection has not been told of it. [opening]: the entries go ahead of the question, so only a sentence still being spoken is left. */
        private fun fresh(view: ScreenView, opening: Boolean): List<String> {
            val block = talk(view) ?: return emptyList()
            val entries = if (opening) emptyList() else block.said.filter { (n, line) -> n > heard && overheard?.let { line.endsWith(": $it") } != true }.map { it.second }
            return entries + listOfNotNull(block.saying?.takeIf { opening || it != overheard }?.let { "$APP_NAME (is saying now): $it" })
        }

        /** The result of a closer look promises a picture. It is said only with the picture. */
        private fun honest(turns: List<Turn>, closer: Boolean) = turns.mapIndexed { i, turn ->
            if (turn.decision.act is Act.LookCloser && turn.result.startsWith(CloserLook.ATTACHED) && !(closer && i == turns.lastIndex))
                turn.copy(result = CloserLook.GONE) else turn
        }

        /** [rules]: what goes along when the planner only waits for the rules of a skill. Then nothing else is said again. */
        private fun question(goal: String, view: ScreenView, apps: List<String>, permit: AccessWindow, progress: BrainProgress, rules: String? = null, pending: String = ""): String = with(on) {
            var picture = view.picture
            var older = LineWire.OLDER
            progress.photo?.let { album = it }
            view.memory?.let { recalled = it }
            progress.sight?.let { if (sights.lastOrNull() !== it) sights += it }
            var pages = MOST_SIGHT
            while (true) {
                // A lost connection took the conversation with it: say everything again.
                val opening = goalSent == null || chain == null || chain != previous
                if (opening) { taught.clear(); charted.clear(); open(Skills.known(view), "phone") }
                // Like a fact the phone knows, but only if it is in: this question never waits for it.
                val needs = if (goalSent == null) progress.needs() else null
                needs?.let { open(it.skills(view).filterNot(ahead::stands), "quick") }
                chart(progress.said - searched.toSet(), view, apps, needs)
                searched = progress.said
                val only = rules?.takeIf { !opening }
                if (only != null) picture = null
                var closer = progress.closer?.takeIf { picture != null && it.matches(view) }
                val web = view.web
                fun say(): String {
                    val turns = honest(if (opening) done else done.filter { it !in told }, closer != null)
                    val page = if (profile.searches) view else LineWire.apart(view)
                    val context = if (pending.isBlank()) page else page.copy(web = view.web.orEmpty() + ("untrusted_web" to (view.web?.get("untrusted_web")?.let { listOf(it, pending) } ?: pending)))
                    return only ?: if (opening) LineWire.opening(goal, AgentWire.now(), if (context.memory == null && recalled != null) context.copy(memory = recalled) else context, turns, apps, older, reason, skills, fresh(view, true))
                        else LineWire.next(goal.takeIf { it != goalSent }, if (view.before === beforeSent) page.copy(before = emptyList()) else page, turns, reason, web.takeIf { it != webSent }, fresh(view, false))
                }
                var words = say()
                // The screen moved while this was written. The words and the picture must say the same.
                if (picture != null && view.picture == null) { picture = null; closer = null; words = say() }
                if (only == null && picture == null && missed(view) && misses++ < MISSES) throw MissedPicture()
                val crop = closer?.bytes
                if (closer != null && crop == null) { closer = null; words = say() }
                val same = opening && picture != null && sent?.contentEquals(picture) == true
                val upload = picture.takeUnless { same }
                // Once a request, with its first question: what the owner showed when they asked. The line remembers it.
                val seen = if (opening || goal != goalSent) sight(goal, opening) else null
                val photo = if (only != null) null else progress.photo ?: album.takeIf { opening }
                val read = (if (opening) again(sights, pages) else progress.sight.takeIf { only == null })?.within(pages)
                val lesson = skills - taught
                val waiting = maps - charted
                val charts = waiting.mapNotNull(AppMaps::current)
                val effort = effort(low = unusable > 0)
                val packet = provider.question(profile, view, words, upload, previous, tier, opening, upload?.let(mime) ?: "image/jpeg",
                    effort, closer?.let { look -> crop?.let { look.label to it } }, seen, photo, read, listOfNotNull(ahead.given(lesson), AppMaps.given(charts)).joinToString("\n\n").ifEmpty { null }, ahead)
                val extra = crop?.let { bytes -> checkNotNull(closer).tokens(bytes) } ?: 0
                val others = listOfNotNull(seen?.picture, photo?.bytes) + read?.pictures.orEmpty().map { it.second }
                val size = size(packet, upload, crop, extra, others)
                // A long request fills the line. Start again from the rules with what was done, instead of ending the request.
                if (previous != null && held + size > RequestLimit.TIDY) {
                    // Old screens, pictures and texts stay behind. What was done and found, the open skills and the newest screen go along.
                    val counts = Tidied(held, size, done.size)
                    runCatching { TimingLog.i("AirhandTiming", "Planner line tidied $counts") }
                    progress.tidied(counts)
                    clear()
                    if (only != null) picture = view.picture
                    continue
                }
                if (size > RequestLimit.TIDY && older > 0) { older /= 4; continue }
                // Then a file gives way. ReadFile brings the rest of it.
                if (size > RequestLimit.TIDY && read != null && pages > LEAST_SIGHT) { pages = minOf(pages - LEAST_SIGHT, read.bytes - (size - RequestLimit.TIDY)).coerceAtLeast(LEAST_SIGHT); continue }
                val answer = try {
                    exchange(permit, packet, upload, StepStream(progress, view, apps, skills, left(), ahead), crop, extra, others,
                        progress, effort) {
                        (picture == null || view.picture != null) && (crop == null || closer?.bytes != null)
                    }
                } catch (_: MissedPicture) {
                    // Refused at the last moment. Nothing was sent.
                    picture = null
                    if (misses++ < MISSES) throw MissedPicture()
                    continue
                }
                misses = 0
                sent = null
                taught += lesson
                charted += waiting
                if (only == null) pictured = picture != null
                return answer
            }
            @Suppress("UNREACHABLE_CODE") error("Unreachable")
        }
    }

    /** The newest that fits, in the order in which it was read. */
    private fun again(sights: List<FileSight>, room: Int): FileSight? {
        var left = room
        val kept = sights.takeLastWhile { s -> (left == room || s.bytes <= left).also { left -= s.bytes } }
        return if (kept.size < 2) kept.firstOrNull() else FileSight(kept.joinToString("\n\n") { it.text }, kept.flatMap { it.pictures }.takeLast(FilePages.PICTURES))
    }

    private fun encoded(bytes: ByteArray?) = bytes?.let { (it.size + 2) / 3 * 4 } ?: 0
    /** The most tokens one call can add. Every byte of text may be a token; the picture's own bytes are not text.
     * [others]: the camera's picture and a saved photo. */
    private fun size(payload: String, picture: ByteArray?, crop: ByteArray? = null, extra: Int = 0, others: List<ByteArray> = emptyList()) =
        payload.toByteArray().size - encoded(picture) - encoded(crop) - others.sumOf(::encoded) + 2_000 + extra +
            (listOfNotNull(picture) + others).size * AgentBudget.IMAGE_TOKENS
    private fun size(body: Map<String, Any?>, picture: ByteArray?, crop: ByteArray? = null, extra: Int = 0, others: List<ByteArray> = emptyList()) =
        size(EngineJson.write(body), picture, crop, extra, others)

    /** One question on this line for a request that began on another. */
    private fun <T> used(permit: AccessWindow, ask: () -> T): T = held(permit) {
        if (!working) retire()
        adopt()
        working = true
        try { ask() } finally { rest() }
    }

    /** One call. Returns the answer's text. [allowed] is asked at the moment of sending. A failure leaves no connection behind. */
    private fun exchange(permit: AccessWindow, body: Map<String, Any?>, picture: ByteArray?, stream: StepStream?,
                         crop: ByteArray? = null, extra: Int = 0, others: List<ByteArray> = emptyList(),
                         progress: BrainProgress = BrainProgress.Silent, effort: String = profile.effort, allowed: () -> Boolean = { true }): String {
        if (closed || !permit.active()) throw Lost(false)
        require(picture == null || picture.size in 1..AgentBudget.IMAGE_BYTES)
        require(crop == null || crop.size in 1..AgentBudget.CLOSER_BYTES)
        require(others.all { it.size in 1..AgentBudget.IMAGE_BYTES })
        val payload = EngineJson.write(body)
        val bound = held + size(payload, picture, crop, extra, others)
        // The last line of defence, whatever was estimated before.
        RequestLimit.check(bound)
        awake()
        uses++
        val asked = tier
        val began = clock()
        val reused = link != null
        val idle = began - used
        var heard = false
        var late = false
        var spoke = false
        fun cut() { late = true; link?.close() }
        // First: it refuses when the request has ended, and then no timer may be left.
        permit.bind { link?.close() }
        val silence = after(if (stream == null) AHEAD_MS else if (asked == ServiceTier.DEFAULT) SLOW_SILENCE_MS else SILENCE_MS, ::cut)
        var limit = after(CALL_MS, ::cut)
        var searchAt: Long? = null
        var searchEnd: Long? = null
        fun searching() {
            silence()
            heard = true
            if (searchAt != null) { searchEnd = clock(); return }
            if (!permit.active()) return
            searchAt = clock()
            limit()
            limit = after(SEARCH_MS, ::cut)
            progress.searching(true)
        }
        try {
            val wire = connection(permit)
            if (!allowed()) throw MissedPicture()
            wire.send(payload)
            var first = -1L
            var life = -1L
            val reply = receive(wire, permit, asked, { if (life < 0) life = clock() - began }, ::searching) { delta ->
                if (first < 0) { heard = true; first = clock() - began }
                silence()
                if (delta != null) { spoke = true; if (searchAt == null) stream?.feed(delta) }
            }
            heard = true
            val served = reply.served ?: asked
            val searched = searchAt != null || reply.web.used || reply.web.count > 0
            if (stream != null) {
                val counts = AnswerNumbers(first.takeIf { it >= 0 }, clock() - began, reply.tokens, reply.thinking, effort,
                    reply.web.count, searchAt?.let { (searchEnd ?: clock()) - it } ?: 0L)
                progress.answered(counts)
                runCatching { TimingLog.i("AirhandTiming", "Planner answer $counts") }
            }
            provider.rulesKept(profile, effort(), ahead)
            if (closed || !permit.active()) throw Lost(false)
            if (stream == null && !provider.picturesAhead) return ""
            when (reply.end) {
                LineReply.End.COMPLETE -> Unit
                LineReply.End.LENGTH, LineReply.End.FORM -> {
                    check(stream != null)
                    // The provider keeps no usable end of this conversation: say everything again.
                    clear()
                    throw LineWire.Unusable(if (reply.end == LineReply.End.LENGTH) LineWire.Reason.LENGTH else LineWire.Reason.FORM)
                }
                LineReply.End.DECLINED -> throw Blocked("The AI declined this step. Try other words.")
                LineReply.End.FAILED -> {
                    val busy = reply.busy && !(stream != null && spoke) && asked.next != null
                    if (busy) tier = checkNotNull(asked.next)
                    throw Refused(busy)
                }
            }
            previous = checkNotNull(reply.id).also { require(it.isNotBlank()) }
            // What the provider counted, or else the most it can have been.
            held = if (reply.tokens.input > 0) reply.tokens.input + reply.tokens.output else bound + ClaudeLine.MAX_OUTPUT
            // Keep the connection and cached rules, never the pages behind a search.
            if (searched) {
                clear()
                progress.found(reply.web.links)
            }
            if (stream == null) return ""
            val text = checkNotNull(reply.text)
            note(Event.ANSWER, clock() - began, picture?.size ?: 0, first, speed = served, asked = asked, life = life)
            return text
        } catch (problem: Exception) {
            if (problem is MissedPicture || problem is LineWire.Unusable) throw problem
            val stopped = !permit.active()
            forget()
            // A refused key decides for the whole request. Another connection does not change it.
            if (stopped || problem is Blocked && !problem.retryable) throw problem
            val refused = problem as? Refused
            if (problem is UpgradeRefused) {
                if (problem.status in setOf(401, 403, 429)) throw provider.refusal(problem.status)
            }
            note(if (refused?.busy == true) Event.BUSY else Event.LOST, clock() - began)
            val why = when { late -> "silence"; refused != null -> "refused"; problem is java.io.IOException || problem is Blocked -> "connection"; else -> "answer" }
            runCatching { TimingLog.i("AirhandTiming", "Planner line lost why=$why") }
            throw Lost(stale = refused?.gone == true || reused && idle >= STALE_MS && !heard && !late && !closed, busy = refused?.busy == true)
        } finally {
            used = clock()
            silence()
            limit()
            permit.unbind()
            if (searchAt != null) progress.searching(false)
        }
    }

    private fun connection(permit: AccessWindow): ModelLink = link ?: run {
        val began = clock()
        val opened = socket()
        link = opened
        try {
            check(!closed && permit.active())
            opened.connect()
        } catch (problem: Exception) {
            opened.close()
            throw problem
        }
        note(Event.CONNECTED, clock() - began)
        opened
    }

    /** [alive]: anything at all came. */
    private fun receive(wire: ModelLink, permit: AccessWindow, asked: ServiceTier, alive: () -> Unit, searching: () -> Unit, heard: (String?) -> Unit): LineReply {
        var room = 1_048_576
        var words = false
        val read = provider.reader()
        while (true) {
            val data = wire.receive()
            alive()
            room -= data.length
            require(room >= 0)
            when (val event = read(checkNotNull(EngineJson.read(data)))) {
                null -> Unit
                LineEvent.Searching -> searching()
                is LineEvent.Words -> if (permit.active()) { words = true; heard(event.text) }
                is LineEvent.Done -> return event.reply
                is LineEvent.Refused -> {
                    heard(null)
                    val status = event.status
                    // This connection or conversation cannot go on, though the provider can.
                    if (event.gone) throw Refused(busy = false, gone = true)
                    if (event.ends) throw provider.refusal(status ?: 429)
                    // A tier that is full or refused gives way to the next one.
                    val next = asked.next
                    if (next == null && status in setOf(403, 429)) throw provider.refusal(checkNotNull(status))
                    next?.let { tier = it }
                    throw Refused(busy = next != null && !words)
                }
            }
        }
    }

    /** The provider answered with an error. [busy]: a slower tier is next. [gone]: only this connection is over. */
    private class Refused(val busy: Boolean, val gone: Boolean = false) : java.io.IOException("Refused")

    /** For the timing log: one of two lines is the one for the web. */
    private val which = if (profile is SearchingProfile) " line=search" else ""

    private fun note(event: Event, ms: Long = 0, bytes: Int = 0, first: Long = -1, reason: LineWire.Reason? = null,
                     speed: ServiceTier? = null, asked: ServiceTier? = null, life: Long = -1) {
        val served = speed?.wire ?: "none"
        val wished = asked?.wire ?: "none"
        runCatching { TimingLog.i("AirhandTiming", "Planner line ${event.name.lowercase()} ms=$ms picture_bytes=$bytes first_ms=$first reason=${reason?.name?.lowercase()} speed=$served asked=$wished life_ms=$life$which") }
    }

    companion object {
        /** Setup's planner effort. Medium raises a low profile to medium. */
        @Volatile var medium = false
        /** An open line that nothing uses closes after this time. */
        const val REST_MS = 60_000L
        private const val AHEAD_MS = 8_000L
        /** How often a picture may drop out at the last moment before the question goes without one. */
        private const val MISSES = 2
        /** No first word of an answer by now: the line is given up. */
        private const val SILENCE_MS = 6_000L
        /** The regular speed took up to 6.5 s for a short answer, so it gets longer. */
        private const val SLOW_SILENCE_MS = 12_000L
        private const val CALL_MS = 25_000L
        private const val SEARCH_MS = 90_000L
        /** What files may take of one question, in bytes, and what is always left for them. */
        private const val MOST_SIGHT = 48_000
        private const val LEAST_SIGHT = 4_000
        /** A line unused for this long may have been closed by the other side without a fault. */
        private const val STALE_MS = 10_000L
        /** Lost connections in a row, also over several questions, before the request ends. */
        private const val MOST_LOSSES = 4
        const val LOST = "The connection to the AI was lost twice, so I stopped."

        /** Its thread ends when no job is waiting. */
        private val timer = ScheduledThreadPoolExecutor(1) { Thread(it, "airhand-line-timer").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true; setKeepAliveTime(5, TimeUnit.SECONDS); allowCoreThreadTimeOut(true) }

        private fun later(ms: Long, job: () -> Unit): () -> Unit {
            val waiting = timer.schedule(job, ms, TimeUnit.MILLISECONDS)
            return { waiting.cancel(false) }
        }

        private fun imageType(bytes: ByteArray): String {
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            require(info.outWidth in 1..AgentBudget.IMAGE_EDGE && info.outHeight in 1..AgentBudget.IMAGE_EDGE)
            require(info.outMimeType in setOf("image/jpeg", "image/png", "image/webp"))
            return checkNotNull(info.outMimeType)
        }
    }
}
