package dev.airhand.phone

import java.util.Base64

/**
 * What the faster planner is told and what it may answer ([PlannerLine]). Each question carries a picture and the phone's own
 * screen data of the same moment. A step names a control by its number in that data, or by its words when the data does not
 * list it or the step is for a screen that is still to come. The phone finds each control itself ([DescribedTargets]).
 */
internal object LineWire {
    const val MOST = 4
    /** Room for one screen. The line remembers every one of them. A crowded page is cut as for the shipped planner: long rows
     * first, then rows from the middle. */
    const val ROOM = 16_000
    private const val LEAST = 10
    /** Room for what earlier requests of the conversation did and found. It is sent once a request. */
    const val THREAD = 12_000
    /** The longest result of a request, in characters. The planner is told less. A longer one is shown whole, and the voice gets it in parts. */
    const val RESULT = 1_000
    /** The same for a reply that stands in the chat. */
    const val CHAT_RESULT = 6_000
    private const val WORDS = 400

    internal val spec: Map<String, Any?> by lazy {
        checkNotNull(EngineJson.read(checkNotNull(javaClass.getResourceAsStream("/airhand-line-step.json")).bufferedReader().use { it.readText() }))
    }
    /** The rules every request needs, from their files. */
    val basics by lazy { Instructions.start(Instruction.Reader.PLANNER) }
    /** What stands before everything else in a conversation that has [set]. */
    fun instructions(set: SkillSet, searches: Boolean = true): String = (if (searches) basics else apart) + set.menu + OwnName.line +
        ThisPhone.line.ifEmpty { null }?.let { "\n$it" }.orEmpty()
    val schema: Map<*, *> get() = spec.getValue("schema") as Map<*, *>

    /** What differs on a connection that cannot search the web: one rule, and one step more with which the planner says that it needs to. */
    private val elsewhere get() = spec.getValue("elsewhere") as Map<*, *>
    val apart by lazy { basics.replace(Instructions.of(Instruction.Reader.PLANNER).first { it.name == "lookup" }.parts.first(), elsewhere["rule"] as String) }
    val apartSchema: Map<*, *> by lazy {
        val defs = schema["\$defs"] as Map<*, *>
        val acts = (defs["act"] as Map<*, *>)["anyOf"] as List<*>
        schema + ("\$defs" to defs + ("act" to mapOf("anyOf" to acts + elsewhere["act"])))
    }
    private const val SEARCH = "SearchWeb"
    /** What stands in place of a screen in the chat and on a dark phone, as it is true on a connection that cannot search. */
    fun apart(view: ScreenView): ScreenView = if (!view.chat && !view.dark) view else view.copy(items = view.items.map {
        if (it.text == ChatScreen.NOTE || it.text == CallScreen.NOTE) it.copy(text = it.text.replace("web_search", SEARCH)) else it })

    /** The first message of a request: all it needs beside the picture. */
    fun opening(goal: String, now: String, view: ScreenView, history: List<Turn>, apps: List<String>, older: Int = OLDER,
                invalid: String? = null, open: Collection<Skill> = emptyList(), said: List<String> = emptyList()): String =
        EngineJson.write(linkedMapOf<String, Any?>("goal" to goal, "now" to now).apply {
            if (open.isNotEmpty()) put("open_skills", open.map { it.name })
            if (view.systemLocales.isNotEmpty()) put("system_locales", view.systemLocales)
            if (view.unavailable.isNotEmpty()) put("unavailable", view.unavailable)
            if (view.available.isNotEmpty()) put("available", view.available)
            if (view.card.isNotEmpty()) put("closed_card", view.card)
            if (view.early.isNotEmpty()) put("done_while_they_spoke", view.early)
            if (view.drawing.isNotEmpty()) put("your_drawing", view.drawing)
            before(view, goal)
            put("apps", AgentWire.relevantApps((view.before.map { it.words } + goal).joinToString("\n"), apps, view.browser))
            AgentWire.defaultBrowser(apps, view.browser)?.let { put("default_browser", it) }
            if (view.files.isNotEmpty()) put("chat_files", view.files)
            if (history.isNotEmpty()) put("results", listOf(SO_FAR) + results(history, older))
            invalid?.let { put("last_answer", it) }
            talk(said)
            thread(view)?.let { put("untrusted_thread", it) }
            history.lastOrNull()?.decision?.notes?.takeIf { it.isNotEmpty() }?.let { put("untrusted_notes", it) }
            view.web?.let { put("web", it) }
            extras(view)
        })

    /** The richest form of the session's work log that fits, as the shipped planner gets it. */
    private fun thread(view: ScreenView) =
        view.thread?.levels?.firstOrNull { it.toByteArray().size <= THREAD }?.let { EngineJson.read("{\"turns\":$it}")?.get("turns") }

    /** A later message on a line that remembers the request. Only what is new. */
    fun next(goal: String?, view: ScreenView, fresh: List<Turn>, invalid: String? = null, web: Map<String, Any?>? = null,
             said: List<String> = emptyList()): String =
        EngineJson.write(linkedMapOf<String, Any?>().apply {
            goal?.let { put("updated_goal", it) }
            before(view, goal.orEmpty())
            talk(said)
            put("results", listOfNotNull(invalid) + results(fresh, OLDER).ifEmpty {
                if (invalid != null) emptyList() else listOf("Nothing new was done. Check the picture.") })
            web?.let { put("web", it) }
            extras(view)
        })

    /** Beside the rules of a skill that has just been opened. The screen is the one the planner was asked about. [lacks]: its first step belonged to
     * that skill. */
    fun opened(lacks: Skill?, came: Boolean = true): String = EngineJson.write(mapOf("results" to listOf(if (lacks == null) (if (came) OPENED else STEPLESS) else "$LACKED ${lacks.name}, which is open now. " +
        "Read its rules, then answer again for the same screen.")))
    private const val STEPLESS = "You gave no step. The rules you named stand below the menu. Give the steps now, for the same screen."
    private const val OPENED = "The rules came. Nothing else has happened. Go on from the same screen."
    const val LACKED = "No step has run yet: the first one belongs to the skill"

    /** What the owner said before a pause, apart from the goal: what the two have to do with each other is for the planner to say. */
    private fun MutableMap<String, Any?>.before(view: ScreenView, goal: String) { if (view.before.isNotEmpty())
        put("said_before", linkedMapOf<String, Any>("note" to BEFORE, "said" to view.before.map { linkedMapOf("seconds_before_goal" to it.seconds, "words" to it.words) }).apply {
            // A phrase the owner chose for a command says nothing to the planner.
            Shortcuts.expand(goal).let { (words, mine) -> if (mine) put("goal_means", words) } }) }
    private const val BEFORE = "The owner's own words before a pause, oldest first. Nobody has answered or acted on them. Decide by meaning. " +
        "If goal goes on with their sentence, both are one request. If they are a request of their own, do it too, in the order they were said. " +
        "If goal takes them back or changes them, follow goal. A remark or talk with somebody else needs nothing: do goal alone and don't mention it."

    /** What the owner and the voice said since the last question. It has the name and the form of what was said before the request. */
    private fun MutableMap<String, Any?>.talk(said: List<String>) { if (said.isNotEmpty()) put("untrusted_conversation", mapOf("entries" to said)) }

    private fun MutableMap<String, Any?>.extras(view: ScreenView) {
        view.memory?.let { put("untrusted_memory", EngineJson.read(it) ?: it) }
        put("screen", screen(view))
        if (view.picture == null) put("picture", if (view.chat) "None: this was typed in the chat." else if (view.dark) "None: the phone's screen is off or locked." else if (missed(view)) "Not here yet. This question carries screen alone; the next one brings a picture."
            else "None: this page may not be pictured. Decide from screen.")
    }

    /** The picture was only missed. The page itself may be shown. */
    private fun missed(view: ScreenView) = view.pictureBlock.let { it == null || it == PictureBlock.UNKNOWN }

    /** The screen as the shipped planner reads it. */
    fun screen(view: ScreenView): Map<String, Any?> {
        fun large(v: ScreenView) = ScreenJson.view(v).toByteArray().size > ROOM
        var shown = view
        if (large(shown)) {
            val long = shown.items.filter { !it.editable && it.text.length > ScreenReader.MAX_LABEL }.map { it.ref }.toSet()
            shown = shown.copy(cut = shown.cut + long, items = shown.items.map {
                if (it.ref in long) it.copy(text = it.text.take(ScreenReader.MAX_LABEL)) else it })
        }
        var count = view.items.size
        while (count > LEAST && large(shown)) {
            count = maxOf(LEAST, count * 3 / 4)
            shown = shown.copy(partial = true, items = shown.items.take((count + 1) / 2) + shown.items.takeLast(count / 2))
        }
        val said = checkNotNull(EngineJson.read(ScreenJson.view(shown)))
        // Its words for a picture that was only missed send the planner to the owner. The line says what is true here.
        return if (missed(view)) said - "seen" else said
    }

    /** What was said, as its own text before the request. */
    fun conversation(view: ScreenView): List<String> = view.thread?.conversation?.parts.orEmpty()

    /** The newest steps in full, those before them shortened and at most [older] of them. A final action is never left out. */
    private fun results(turns: List<Turn>, older: Int): List<String> {
        val before = turns.dropLast(MOST + 2)
        val kept = before.filterIndexed { i, turn -> i >= before.size - older || turn.decision.effect == Effect.COMMIT }
        val left = before.size - kept.size
        return listOfNotNull(if (left > 0) "$left earlier steps are left out here." else null) +
            kept.map { "${it.decision.note.take(120).trim()}: ${it.result.take(160)}" } + turns.takeLast(MOST + 2).map(::result)
    }


    /** How many steps before the newest a new conversation is told about. */
    const val OLDER = 40
    /** A new conversation in the middle of a request, after a lost connection or a full one. */
    private const val SO_FAR = "This request is already under way. These steps were done, oldest first. Never repeat one. " +
        "If it is not certain that the last one worked, look for its effect on the screen before you go on."

    /** Why an answer could not be used: a closed set for the log, and what the planner is told. */
    enum class Reason(private val why: String) {
        LENGTH("it was too long and broke off"),
        TEXT_EMPTY("the text of a step was empty"),
        TEXT_LONG("the text of a step was too long: at most $RESULT characters for a finish, $WORDS after a final action or for a question, 4000 to type"),
        TEXT_CHARACTERS("the text of a step had characters that are not allowed"),
        QUERY_EMPTY("the query was empty"),
        QUERY_LONG("the query was too long: at most 400 characters for a picture search"),
        QUERY_CHARACTERS("the query had characters that are not allowed"),
        EVIDENCE_EMPTY("evidence was empty: name one exact text the screen shows"),
        EVIDENCE_LONG("evidence was too long: name one short exact text the screen shows"),
        EVIDENCE_CHARACTERS("evidence had characters that are not allowed: name one short exact text the screen shows"),
        JSON("it was no complete JSON object"),
        BATCH("these steps may not go together in one answer"),
        SPOT("a place on the screen needs the picture, and this question had none"),
        MARK("the control to mark is not on the screen"),
        ANSWER("there is no earlier saved answer to show"),
        STEPS("it had no step, and no skill that could still be opened"),
        FORM("a step was not in the form the schema gives");
        val told get() = "Your last answer was not usable, because $why. No step of it ran. Follow the schema and the batch rules."
        /** The same when the first [kept] steps were sound. */
        fun told(kept: Int) = "Of your last answer only the first ${if (kept == 1) "step was" else "$kept steps were"} taken. The one after was not usable, because $why. " +
            "It and everything behind it were left out. Follow the schema and the batch rules."
    }
    class Unusable(val reason: Reason, cause: Throwable? = null) : IllegalArgumentException(reason.name, cause)
    private fun ensure(ok: Boolean, reason: Reason) { if (!ok) throw Unusable(reason) }

    /** One step's outcome: the planner's own note, what it typed so a later app can use it, and what the phone reported. */
    fun result(turn: Turn): String {
        val act = turn.decision.act
        val typed = if (act is Act.Type) " (typed “${act.text.take(200)}”)" else ""
        return "${(turn.decision.note.take(120) + typed).trim()}: ${turn.result.takeLast(if (act is Act.ReadNotices) Notices.PLANNER_LIMIT + 100 else AgentWire.FOUND_ROOM)}"
    }

    /** A whole answer. Every control stays as the planner named it; the first step is matched at once on [shown], the screen it
     * was asked about. [pictured]: the question carried its picture, which may have been dropped since. [final]: this request already
     * took a final action, so its ending must name what proves it. Throws [Unusable] with the reason. */
    fun decode(text: String, shown: ScreenView, pictured: Boolean = shown.picture != null, final: Boolean = false): Decision =
        answer(text, shown, pictured, final, Skills.all.toSet(), 0, SkillSet.NONE).decision ?: throw Unusable(Reason.STEPS)

    /** What an answer comes to. [opens]: skills it names that were not open. [lacks]: the skill of its first step whose rules the planner has not
     * read. The steps before that one are kept. [decision] is null when none is left: then the planner is asked again with the rules. */
    class Answer(val decision: Decision?, val opens: List<Skill>, val lacks: Skill?, val notes: String, /** Those the steps that run belong to. */ val used: List<Skill> = emptyList(),
                 /** Why a later step was not usable. Those before it are kept, and the planner hears of it with its next question. */ val flaw: Reason? = null,
                 /** After these steps, or at once without any, it needs the web, which its connection does not have. */ val search: Boolean = false) {
        val told get() = decision?.let { flaw?.told(1 + it.following.size) }
    }

    /** As [decode], for a request with the skills [open] that may still open [left], in a conversation that has [set]. [searches]: on a connection that can. */
    fun answer(text: String, shown: ScreenView, pictured: Boolean, final: Boolean, open: Set<Skill>, left: Int, set: SkillSet, searches: Boolean = true): Answer = try { read(text, shown, pictured, final, open, left, set, searches) } catch (problem: Unusable) { throw problem } catch (problem: Exception) {
        throw Unusable(Reason.FORM, problem)
    }

    /** [step], or if it is an ending with nothing to say and no text, the same with its note as the text. The screen shows what was asked for, or the
     * call says goodbye itself, so an empty text is no fault: refusing it cost a whole question each time. In the chat the text is the
     * reply, and after a [final] action its result has to be told, so there it stays one. */
    private fun silent(step: Map<*, *>, shown: ScreenView, final: Boolean): Map<*, *> {
        val act = step["act"] as? Map<*, *> ?: return step
        if (act["op"] != "Finish" || (act["text"] as? String)?.isBlank() != true || shown.chat || final) return step
        if (act["announce"] != false && act["end_call"] != true) return step
        val note = mapOf("op" to "Finish", "text" to (step["note"] as? String)?.trim())
        val words = (note["text"] as? String)?.takeIf { flaw(note, "text", WORDS) == null } ?: "Done."
        return step + ("act" to act + mapOf("text" to words, "announce" to false))
    }

    /** What is wrong with the words of a step, or null. */
    private fun flaw(act: Map<*, *>, key: String, most: Int): String? {
        val words = act[key] as? String ?: return null
        return when {
            words.length > most -> "LONG"
            act["op"] == "Type" || act["op"] == "PutInChat" || act["op"] == "CopyReading" -> null
            words.isBlank() -> "EMPTY"
            // A reply may have line breaks. Its own check follows with the rest of the form.
            act["op"] != "ReplyNotification" && AgentWire.display(words).any(LocalDraft::unsafeCharacter) -> "CHARACTERS"
            else -> null
        }
    }

    /** The skills [names] opens beside those that are open. */
    fun opens(names: Any?, open: Set<Skill>, left: Int, set: SkillSet): List<Skill> {
        var room = left
        return (names as? List<*>).orEmpty().mapNotNull(Skills::named).distinct().filter { it !in open && (set.stands(it) || room-- > 0) }.take(Skills.AT_ONCE)
    }

    /** Whether a step may run. The planner has read the rules of its skill, or [fresh] names skills whose rules are on their way and the step
     * is one that may go with their names. */
    private fun allowed(step: Map<*, *>, open: Set<Skill>, fresh: List<Skill>, set: SkillSet): Boolean {
        val act = step["act"] as? Map<*, *>
        val op = act?.get("op")
        val known = Skills.of(op).let { it == null || it in open || it in fresh || set.stands(it) }
        val alongside = op in Skills.ALONG
        return known && (fresh.all(set::stands) || step["effect"] == "NONE" && alongside)
    }

    /** Reserve the address for exactly one lookup and its call. The ordinary parser rejects it, even in a streamed first step.
     * Check the call with the address empty. Only the result of this lookup can supply it. */
    private fun contactCall(given: List<Map<*, *>>, shown: ScreenView): Decision? {
        val index = given.indexOfFirst {
            val uri = (it["act"] as? Map<*, *>)?.get("uri") as? String
            uri?.trim().equals(DirectRequest.CONTACT, ignoreCase = true)
        }
        if (index < 0) return null
        ensure(index == 1 && given.size == 2 && (given.first()["act"] as? Map<*, *>)?.get("op") == "FindContact", Reason.BATCH)
        val call = given.last()
        val fields = call["act"] as Map<*, *>
        val decision = step(call + ("act" to fields + ("uri" to "")), shown).plainDecision()
        val request = decision.act as? Act.Request ?: throw Unusable(Reason.FORM)
        ensure(DirectRequest.isCall(request) && request.extras.isEmpty() && request.mime.isEmpty(), Reason.FORM)
        return decision
    }

    private fun read(text: String, shown: ScreenView, pictured: Boolean, final: Boolean, open: Set<Skill>, left: Int, set: SkillSet, searches: Boolean): Answer {
        val answer = runCatching { EngineJson.read(text, strict = true) }.getOrNull() ?: throw Unusable(Reason.JSON)
        require(answer.keys - "skills" == setOf("steps", "notes"))
        val opens = opens(answer["skills"], open, left, set)
        val all = requireNotNull(answer["steps"] as? List<*>).map { requireNotNull(it as? Map<*, *>) }
        require(all.size <= MOST)
        fun op(step: Map<*, *>) = (step["act"] as? Map<*, *>)?.get("op")
        val search = !searches && all.any { op(it) == SEARCH }
        // An ending before it would be one without what is still to be looked up.
        val given = if (search) all.takeWhile { op(it) != SEARCH && op(it) !in ENDS } else all
        if (search && given.isEmpty()) return Answer(null, opens, null, requireNotNull(answer["notes"] as? String).take(1_000), search = true)
        val raw = given.takeWhile { allowed(it, open, opens, set) }.toMutableList()
        val lacks = given.getOrNull(raw.size)?.let { Skills.of((it["act"] as? Map<*, *>)?.get("op")) }?.takeIf { it !in open && it !in opens && !set.stands(it) }
        val notes = requireNotNull(answer["notes"] as? String).take(1_000)
        val call = contactCall(given, shown)?.takeIf { raw.size == 2 }
        if (raw.isEmpty()) {
            if (opens.isEmpty() && lacks == null) throw Unusable(Reason.STEPS)
            return Answer(null, opens, lacks, notes)
        }
        if (call != null) raw.removeAt(1)
        fun checked(i: Int, whole: Map<*, *>): DescribedStep {
            silent(whole, shown, final).also { raw[i] = it }.let { part -> (part["act"] as? Map<*, *>)?.let { act ->
            // A step the phone checks itself and its ending in one answer, so no text is named ([AgentLoop.proved]). An ending to be
            // spoken may say more than that check shows: its steps run, and the planner looks before anything is said.
            val proved = act["op"] == "Finish" && (raw.getOrNull(i - 1)?.get("act") as? Map<*, *>)?.get("op") in PROVED
            val most = when (act["op"]) { "Type", "CopyReading" -> 4_000
                "PutInChat" -> Act.PutInChat.MOST
                "Draw" -> Drawing.LENGTH
                "Finish" -> if (shown.chat) CHAT_RESULT else if (final) WORDS else RESULT
                "Ask" -> if (shown.chat) CHAT_RESULT else WORDS; else -> WORDS }
            for (key in listOf("text", "query")) flaw(act, key, most)?.let { throw Unusable(Reason.valueOf("${key.uppercase()}_$it")) }
            flaw(act, "evidence", WORDS)?.let {
                if (final && !(proved && it == "EMPTY")) throw Unusable(Reason.valueOf("EVIDENCE_$it"))
                // Nothing usable is named. The loop decides whether anything has to be proved, so a finished request is not lost.
                raw[i] = part + ("act" to act + ("evidence" to ""))
            }
            if (act["op"] == "ShowAnswer") ensure(shown.web?.get("answer_available") == true, Reason.ANSWER)
            // A place in the picture means something only to who saw the picture.
            if (act["op"] == "TapAt" || act["op"] == "Draw" && (act["text"] as? String)?.any(Char::isDigit) == true) ensure(pictured, Reason.SPOT)
            } }
            return step(raw[i], shown)
        }
        var flaw: Unusable? = null
        var steps = mutableListOf<DescribedStep>()
        for ((i, whole) in raw.toList().withIndex()) try { steps += checked(i, whole) } catch (problem: Exception) {
            flaw = problem as? Unusable ?: Unusable(Reason.FORM, problem)
            break
        }
        while (steps.isNotEmpty()) try {
            check(steps)
            // The search is one more step behind these. A final one and a lock stand alone.
            if (search && flaw == null) ensure(call == null && steps.none { it.effect() == Effect.COMMIT || it.op == "Lock" }, Reason.BATCH)
            break
        } catch (problem: Unusable) {
            if (flaw == null) flaw = problem
            steps = steps.dropLast(1).toMutableList()
        }
        // Nothing sound stands first, or it cannot do without what came behind it: a mark without its words, a final step that was no longer alone,
        // an ending with steps behind it.
        flaw?.let { if (steps.isEmpty() || steps.any { step -> step.op in ENDS || step.effect() == Effect.COMMIT }) throw it }
        // Marks need their places on the picture that was asked about.
        val bound = if (steps.any { it.op == "Point" }) steps.map { bind(it, shown) } else {
            var app = ""
            steps.mapIndexed { i, step ->
                val expected = app
                if (step.op == "OpenApp") app = step.text() else if (step.op in LEAVES) app = ""
                if (i == 0) bind(step, shown) else if (step.op == "Finish") step.plainDecision() else later(step.copy(app = expected))
            }
        }
        val following = if (call != null) listOf(call) else bound.drop(1)
        return Answer(bound.first().copy(following = following, notes = notes), opens, lacks, notes, steps.mapNotNull { Skills.of(it.op) }, flaw?.reason, search && flaw == null)
    }

    /** The first complete step of an answer still arriving, matched on [shown]. [names]: the skills that stood before it. Null when it cannot be
     * used early. */
    fun first(text: String, shown: ScreenView, names: List<*> = emptyList<Any>(), open: Set<Skill> = Skills.all.toSet(), left: Int = 0, set: SkillSet = SkillSet.NONE): Decision? = runCatching {
        val raw = checkNotNull(EngineJson.read(text, strict = true))
        if (!allowed(raw, open, opens(names, open, left, set), set)) null else bind(step(raw, shown), shown).takeIf { it.act !is Act.Later }
    }.getOrNull()

    private fun later(step: DescribedStep) = Decision(Act.Later(step), step.note, step.effect())

    private fun bind(step: DescribedStep, view: ScreenView): Decision =
        when (val found = DescribedTargets.resolve(view, step)) {
            is DescribedTargets.Result.Found -> found.decision
            is DescribedTargets.Result.Miss -> if (step.op == "Point") throw Unusable(Reason.MARK) else later(step)
        }

    private fun step(raw: Map<*, *>, from: ScreenView): DescribedStep {
        require(raw.keys == setOf("note", "effect", "act"))
        val act = requireNotNull(raw["act"] as? Map<*, *>).entries.associate { (k, v) -> k as String to v }
        require("ref" !in act)
        val note = requireNotNull(raw["note"] as? String).ifBlank { "Working" }.let { if (it.length <= 120) it else it.take(117) + "..." }
        return DescribedStep(requireNotNull(act["op"] as? String), act, note, Effect.valueOf(requireNotNull(raw["effect"] as? String)), from)
            .also { it.checkForm() }
    }

    /** Steps whose result the phone can tell without the planner: the page moved on, the home screen or the named app is in front. */
    private val PROVED = setOf("Scroll", "ScrollBy", "Home", "OpenApp")
    private val ENDS = setOf("Point", "Finish", "Ask", "GiveUp", "ShowAnswer")
    private val LEAVES = setOf("Home", "OpenSettings", "Request", "Back")
    /** A result the planner must read, a gesture whose outcome it must see, or a question. Nothing goes with them, but ReadText may end an answer. */
    private val ALONE = setOf("Lock", "LongPress", "Zoom", "Swipe", "DragDrop", "DragTo", "FindContact", "ReadNotifications",
        "ReplyNotification", "Recall", "Remember", "Forget", "SeePhoto", "ReadFile", "ReadText", "Ask", "GiveUp", "LookCloser", "ShowAnswer", "FindPictures")

    private fun check(steps: List<DescribedStep>) = try { together(steps) } catch (problem: IllegalArgumentException) {
        throw Unusable(Reason.BATCH, problem)
    }

    private fun together(steps: List<DescribedStep>) {
        if (steps.size == 1) return
        // Its place belongs to the picture that was asked about, not to a screen still to come.
        require(steps.drop(1).none { it.op == "TapAt" })
        require(steps.dropLast(1).none { it.op in ALONE })
        // A text may be read at the end, on the page the steps before it lead to. It comes with the next question, as always.
        require(steps.last().op.let { it !in ALONE || it == "ReadText" })
        // What the owner asked to have in the chat, and saying that it is there. The phone says it only once the text is stored.
        if (steps.any { it.op == "PutInChat" }) require(steps.map { it.op } == listOf("PutInChat", "Finish"))
        if (steps.any { it.op == "Draw" }) require(steps.map { it.op } == listOf("Draw", "Finish"))
        if (steps.any { it.op == "ShowPictures" }) require(steps.map { it.op } == listOf("ShowPictures", "Finish"))
        // A final action is announced and carried out from a screen the planner has seen. Never part of a batch, also when
        // it is the phone that makes it final, such as a call or a message sent directly.
        require(steps.none { it.effect() == Effect.COMMIT })
        require(steps.dropLast(1).none { it.op == "Finish" })
        if (steps.any { it.op == "Point" }) {
            val marks = steps.takeWhile { it.op == "Point" }
            require(marks.size <= Pointing.MOST && steps.drop(marks.size).all { it.op == "Finish" } && steps.all { it.effect == Effect.NONE })
        }
        steps.last().takeIf { it.op == "Finish" }?.let { require(it.effect == Effect.NONE) }
    }

    // ---- The Responses request, whole, as it leaves the phone.

    private fun rules(profile: LineProfile, set: SkillSet) = listOf(message("developer", listOf(text(instructions(set, profile.searches), cached = true)) +
        set.library.let { parts -> parts.mapIndexed { i, it -> text(it, cached = i == parts.lastIndex) } }))
    private fun said(view: ScreenView): List<Any?> =
        conversation(view).takeIf { it.isNotEmpty() }?.let { parts -> listOf(message("user", parts.map { text(it) })) }.orEmpty()

    /** What can go out before a request is known: the rules, a picture of the screen, or both. It asks for no answer. */
    fun ahead(profile: LineProfile, picture: Pair<ByteArray, String>?, previous: String?, tier: ServiceTier? = profile.speed,
              effort: String = profile.effort, set: SkillSet): Map<String, Any?> =
        envelope(profile, (if (previous == null) rules(profile, set) else emptyList()) + listOfNotNull(picture?.let { (bytes, mime) ->
            message("user", listOf(text("The screen before the next request."), picture(bytes, mime))) }), previous, tier, effort) + ("generate" to false)

    /** One question. [words] is [opening] or [next]; [picture] the current screen, already through the picture rules, or null
     * when it is on the line already or may not be shown. Each question's words end a cached part, so the next one pays the
     * cached price for everything before it. */
    fun question(profile: LineProfile, view: ScreenView, words: String, picture: ByteArray?, previous: String? = null,
                 tier: ServiceTier? = profile.speed, opening: Boolean = previous == null, mime: String = "image/jpeg",
                 effort: String = profile.effort, closer: Pair<String, ByteArray>? = null, camera: CameraSight.View? = null,
                 saved: MemoryPhoto? = null, sight: FileSight? = null, skills: String? = null, set: SkillSet): Map<String, Any?> {
        val step = message("user", listOfNotNull(text(words, cached = true), picture?.let { picture(it, mime) }) +
            closer?.let { (label, crop) -> listOf(text(label), picture(crop, "image/" + AgentBudget.CLOSER_FORMAT.lowercase(), AgentBudget.CLOSER_DETAIL)) }.orEmpty() +
            camera?.let { listOfNotNull(text(it.words), it.picture?.let { bytes -> picture(bytes, "image/jpeg") }) }.orEmpty() +
            saved?.let { listOf(text(it.label), picture(it.bytes, "image/jpeg")) }.orEmpty() +
            sight?.let { s -> listOfNotNull(s.framed?.let { text(it) }) + s.pictures.flatMap { (label, page) -> listOf(text(label), picture(page, "image/jpeg", AgentBudget.CLOSER_DETAIL)) } }.orEmpty())
        // The app's own words, so they come as its rules do and never among what the user's message carries.
        val more = listOfNotNull(skills?.let { message("developer", listOf(text(it))) })
        return envelope(profile, (if (previous == null) rules(profile, set) else emptyList<Any?>()) + more + (if (opening) said(view) else emptyList()) + step,
            previous, tier, effort)
    }

    private fun message(role: String, content: List<Any?>) = linkedMapOf("role" to role, "content" to content)
    private fun text(words: String, cached: Boolean = false) = linkedMapOf<String, Any?>("type" to "input_text", "text" to words).apply {
        if (cached) put("prompt_cache_breakpoint", mapOf("mode" to "explicit"))
    }
    private fun picture(bytes: ByteArray, mime: String, detail: String = AgentBudget.IMAGE_DETAIL) = linkedMapOf("type" to "input_image", "detail" to detail,
        "image_url" to "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes))

    private fun envelope(profile: LineProfile, input: List<Any?>, previous: String?, tier: ServiceTier?, effort: String): Map<String, Any?> =
        (linkedMapOf<String, Any?>("model" to profile.model, "store" to false, "max_output_tokens" to Sol.MAX_OUTPUT) + (if (!profile.searches) emptyMap() else linkedMapOf(
            "tools" to listOf(mapOf("type" to "web_search", "search_context_size" to "low")),
            "tool_choice" to "auto", "max_tool_calls" to 6, "include" to listOf("web_search_call.action.sources"))) + linkedMapOf(
            "reasoning" to mapOf("effort" to effort),
            "text" to mapOf("format" to linkedMapOf("type" to "json_schema", "name" to "android_step", "strict" to true, "schema" to if (profile.searches) schema else apartSchema)),
            "prompt_cache_key" to "airhand-line-step-v1", "prompt_cache_options" to mapOf("mode" to "explicit"), "input" to input)).toMutableMap().apply {
            tier?.let { put("service_tier", it.wire) }
            previous?.let { put("previous_response_id", it) }
        }
}

/** One step as the planner wrote it. [from] is the screen whose data the planner was given, the only one its numbers belong
 * to. [app] is the app an earlier step of the same answer opened, or empty. */
internal data class DescribedStep(val op: String, val act: Map<String, Any?>, val note: String, val effect: Effect,
                                  val from: ScreenView, val app: String = "") {
    private companion object { const val OTHERS = 3 }
    // Labels and typed text never reach a log through a data class.
    override fun toString() = "DescribedStep($op)"
    fun text() = act["text"] as? String ?: ""

    /** As the phone reads it: a request that reaches a person is final whatever the planner called it. */
    fun effect() = plainDecision().effect

    fun target(key: String = "target"): DescribedTarget? {
        val raw = act[key] ?: return null
        val map = requireNotNull(raw as? Map<*, *>)
        if (map.keys == setOf("ref")) return DescribedTarget("", "", null, requireNotNull(map["ref"] as? Int))
        if (map.keys == setOf("label", "role", "others")) return DescribedTarget(requireNotNull(map["label"] as? String).take(2_000),
            requireNotNull(map["role"] as? String), null,
            others = requireNotNull(map["others"] as? List<*>).map { requireNotNull(it as? String).take(200) }.take(OTHERS))
        require(map.keys == setOf("label", "role", "x", "y"))
        fun at(k: String) = requireNotNull(map[k] as? Int).also { require(it in -1..1000) }
        val x = at("x")
        val y = at("y")
        return DescribedTarget(requireNotNull(map["label"] as? String).take(2_000), requireNotNull(map["role"] as? String),
            if (x < 0 || y < 0) null else DropSpot(x, y))
    }

    fun checkForm() {
        when (op) {
            "Tap", "DoubleTap", "LongPress", "Point", "Type", "Place", "Paste" -> requireNotNull(target())
            "Scroll", "ReadText" -> { require("target" in act); target() }
            "Copy" -> { require(("target" in act) != ("file" in act)); target() }
            "DragDrop" -> { requireNotNull(target("from")); requireNotNull(target("to")) }
            "DragTo" -> requireNotNull(target("from"))
        }
        // The ordinary parser checks the rest, with stand-ins for the controls.
        plainDecision()
    }

    /** As an ordinary step, with [refs] for its controls by key. */
    fun plainDecision(refs: Map<String, Int> = emptyMap()): Decision {
        val fields = act.toMutableMap()
        if (fields.containsKey("target")) { fields.remove("target"); fields["ref"] = refs["target"] ?: if (op == "Scroll" || act["target"] == null) -1 else 1 }
        if (op == "DragDrop") { fields["from"] = refs["from"] ?: 1; fields["to"] = refs["to"] ?: 2 }
        if (op == "DragTo") fields["from"] = refs["from"] ?: 1
        return when (op) {
            // The phone shows the saved answer unchanged. The planner gives no words of its own.
            "ShowAnswer" -> {
                require(effect == Effect.NONE && fields.size == 1)
                Decision(Act.Finish("Here’s the answer.", ""), note, showAnswer = true)
            }
            else -> AgentWire.parseChecked(mapOf("note" to note, "effect" to effect.name, "act" to fields), chat = from.chat)
        }
    }
}
