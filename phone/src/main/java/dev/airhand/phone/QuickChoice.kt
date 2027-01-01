package dev.airhand.phone

import java.util.Locale

/**
 * A small online model chooses beside the planner: which skills and app maps a request needs, and whether it is one simple move.
 * One request to the Decisions API of OpenAI or Google ([QuickModel]) for each request of the owner, sent as soon as it
 * is there. Nothing waits for it but the choice of the planner's line ([Asked.web]), and that only a moment. What is not in when the planner's first question is written does not count for skills, and any failure
 * leaves everything as it is without it.
 *
 * It selects from the app's own lists and from the names of the phone's apps, and from nothing else. A skill opened wrongly costs tokens, and
 * a move still has to pass every check of [LocalMoves.choose].
 */
internal class QuickChoice(private val skills: List<Skill>, /** The owner's own lie in a sealed file, so they are read on the request's own thread. */ maps: () -> List<AppMap>, private val moves: Boolean,
                           /** The names of the phone's apps, asked there too. Only a request that may be a move has them with it. */ private val apps: () -> List<String> = { emptyList() },
                           private val model: QuickModel = QuickModel.LUNA,
                           /** Asked too whether the web comes first: where the planner has a connection of its own for that. */ private val web: Boolean = false,
                           private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
                           private val ask: (Map<String, Any?>, AccessWindow) -> Map<String, Any?>) {
    private val maps by lazy { runCatching(maps).getOrDefault(emptyList()) }

    /** What it answered. [sure]: for each skill by its name. [move]: the likeliest of all, also "none".
     * [app]: the one to open, as the phone's list names it, if the move is [OPEN]. [usable]: the move, if it is sure enough for the phone to try it.
     * [map]: of the app the request names. [noMap]: it is as sure as for a move that the request names none of them. */
    class Answer(val sure: Map<String, Double>, val move: String, val moveSure: Double, val app: String? = null, limit: Double = 0.0, val map: AppMap? = null, val noMap: Boolean = false,
                 /** Null: it was not asked. */ val web: Boolean? = null) {
        val usable = move.takeIf { it != NONE && moveSure >= limit }
    }

    /** One request on its way. */
    inner class Asked(private val window: AccessWindow) : AutoCloseable {
        @Volatile var answer: Answer? = null
            private set
        /** Called once the answer is there, on its own thread. It leaves before the loop exists, so the loop sets this and also looks by itself. */
        @Volatile var arrived: () -> Unit = {}
        private var written = false
        private val began = clock()
        private val over = java.util.concurrent.CountDownLatch(1)
        private val webTold = java.util.concurrent.atomic.AtomicBoolean()

        /** For the planner's first question: whether the web comes first. Waits while that is out, but never past [WEB_MS] after the request began.
         * Said once, because later questions of the request are about something else. Null: not known. */
        fun web(): Boolean? {
            if (!web || webTold.getAndSet(true)) return null
            over.await(began + WEB_MS - clock(), java.util.concurrent.TimeUnit.MILLISECONDS)
            return answer?.web
        }

        /** For the planner's first question, when it is written. */
        @Synchronized fun needs(): Needs? { written = true; return answer?.let(::Needs) }
        @Synchronized private fun came(found: Answer): Boolean { answer = found; return !written }

        internal fun run(facts: () -> Map<String, Any?>, withMove: Boolean) = try { find(facts, withMove) } finally { over.countDown() }
        private fun find(facts: () -> Map<String, Any?>, withMove: Boolean) {
            if (skills.isEmpty() && maps.isEmpty() && !withMove && !web) return
            val said = facts()
            val names = if (withMove) offered(runCatching(apps).getOrDefault(emptyList()), said["request"] as String) else emptyList()
            val found = try { read(ask(body(said, skills, maps, withMove, names, model, web), window), skills, maps, withMove, names, model, web) } catch (_: Exception) { null }
            val inTime = found != null && came(found)
            val opened = found?.let { Needs(it).names }.orEmpty().ifEmpty { listOf(NONE) }
            runCatching { TimingLog.i("AirhandTiming", "Quick choice ms=${clock() - began} in_time=$inTime skills=${opened.joinToString("+")} " +
                "move=${found?.move ?: if (window.active()) "failed" else "ended"} sure=${String.format(Locale.ROOT, "%.2f", found?.moveSure ?: 0.0)} model=${model.name.lowercase()}") }
            if (found != null && window.active()) arrived()
        }
        override fun close() = window.close()
    }

    /** What a request needs, the surest first. */
    inner class Needs(private val answer: Answer) {
        private val chosen get() = skills.filter { (answer.sure[it.name] ?: 0.0) >= SKILL }.sortedByDescending { answer.sure[it.name] }
        val names get() = chosen.map { it.name } + listOfNotNull(answer.map?.name)
        /** The screen can go dark after the request was made. */
        fun skills(view: ScreenView) = chosen.filter { !view.dark || it.name in DARK }.take(Skills.MOST)
        fun map(view: ScreenView, apps: List<String>) = answer.map?.takeIf { !view.dark && it.there(apps) }
        val noMap get() = answer.noMap
    }

    /** The same for a request as it is handed over: [goal], and the owner's own [words] of it. [last]: the move made before it. */
    fun begin(goal: String, words: List<String>, front: () -> String, last: LastMove, window: AccessWindow, before: List<SaidBefore> = emptyList()) =
        begin(words.joinToString("\n") { OwnName.apart(it.substringBefore(LocalMoves.EARLIER)) }, front, last.get()?.takeIf { LocalMoves.follows(goal, it.words) }?.say?.ifEmpty { null },
            words == listOf(goal) && !LocalMoves.onlyMore(goal) && LocalMoves.plain(LocalMoves.said(goal)), window, before)

    /** Null without words. [words]: the owner's own. [front]: the title of the app in front, asked off the caller's thread. */
    fun begin(words: String, front: () -> String, last: String?, withMove: Boolean, window: AccessWindow, before: List<SaidBefore> = emptyList()): Asked? {
        val move = withMove && moves
        if (words.isBlank()) return null
        val asked = Asked(window)
        Thread({ asked.run({ facts(words, runCatching(front).getOrDefault(""), last, before) }, move) }, "airhand-quick").apply { isDaemon = true }.start()
        return asked
    }

    companion object {
        /** Switches all of it off. */
        const val ON = true
        /** What the page AI Models says of it. The owner's own words. */
        const val ABOUT = "A very small AI that answers through the Decisions API of OpenAI or Google. It reads each request, the name of the open app and the names of your apps. In a call it reads your words as you speak. " +
            "It picks the skills the planner needs and recognizes simple requests, which your phone then does right away."
        /** Asked before another model is used. */
        fun receives(model: QuickModel) = "${model.slot.provider} receives your requests, in a call your words as you speak, the name of the open app and the names of your apps."
        /** Lab only: the same requests without it, to compare. */
        @Volatile internal var testOff = false
            get() = BuildConfig.DEBUG && field
        /** From here on a skill is opened: 22 of 22 found, 3 too many, and a wrong one only costs tokens. */
        const val SKILL = 0.5
        /** Later than this nobody needs the answer any more. */
        const val MOST_MS = 4_000L
        /** The planner's first question waits for [Answer.web] until then. Nine of ten answers were in by 0.37 s. */
        const val WEB_MS = 400L
        private const val NONE = "none"
        /** The owner's words, at most. What a request is for stands in its first ones. */
        private const val WORDS = 2_000
        const val OPEN = "open_app"
        /** In the question each app is an answer of its own, behind this. */
        private const val APP = "open "
        private const val MAPPED = "app "
        /** The answers a question may have, at both companies. */
        private const val OPTIONS = 255
        /** What still works on a dark or locked phone: lookups, and what is shown in the chat. */
        private val DARK = setOf("chat", "choosing", "pictures", "answer", "shopping")

        private val texts by lazy { checkNotNull(EngineJson.read(checkNotNull(QuickChoice::class.java.getResourceAsStream("/quick-choice.json")).bufferedReader().use { it.readText() })) }
        private val choices by lazy { (texts.getValue("moves") as Map<*, *>).entries.associate { (kind, what) -> kind as String to what as String } }
        /** One of the texts of the questions. */
        internal fun text(name: String) = texts.getValue(name) as String
        /** All it can choose but an app, also "none". */
        internal val moveNames get() = choices.keys

        /** Asked when a call begins, with nothing of the owner's in it. OpenAI answers the first question after a pause up to a second later
         * than the next ones, and only the same questions as in a real request help against that. Google closes a line that rests, and this opens a new one. */
        internal fun ready(set: SkillSet, model: QuickModel, web: Boolean = false) = body(facts("Ready", "", null), open(set, dark = false), emptyList(), true, listOf("Settings"), model, web)

        /** For a request that begins now. [set]: what its planner has ahead. What the phone knows for certain it opens itself. */
        fun create(api: OpenAI, model: QuickModel, set: SkillSet, dark: Boolean, moves: Boolean, web: Boolean, apps: () -> List<String>) =
            QuickChoice(open(set, dark), { if (dark) emptyList() else AppMaps.known }, moves && !dark, apps, model, web, ask = api::choose).takeIf { ON && !testOff }
        /** A message typed in the chat is asked only about the web. */
        fun web(api: OpenAI, model: QuickModel) = QuickChoice(emptyList(), ::emptyList, false, model = model, web = true, ask = api::choose).takeIf { ON && !testOff }
        internal fun open(set: SkillSet, dark: Boolean) = Skills.all.filter { !set.stands(it) && it.adds == null && (!dark || it.name in DARK) }

        internal fun facts(words: String, front: String, last: String?, before: List<SaidBefore> = emptyList()) = linkedMapOf<String, Any?>("request" to words.take(WORDS), "front_app" to front, "last_move" to last)
            .apply { if (before.isNotEmpty()) put(BEFORE, before.map { mapOf("seconds" to it.seconds, "words" to it.words.take(WORDS)) }) }
        private const val BEFORE = "said_before"

        /** Google refuses the whole request for a name with a space at its edge or a control character. */
        private fun fits(name: String) = name.isNotEmpty() && name == name.trim() && name.none(Char::isISOControl)

        /** One question for all maps, whatever their number: with one for each, twenty made the answer slower and got a yes for apps nobody named. */
        private fun mapped(maps: List<AppMap>) = maps.filter { fits(it.title) }.take(OPTIONS - 1).associateBy { MAPPED + it.title }

        /** The apps it can choose from. On a phone with more
         * apps than a question has room for, those that the words may name come first; the others are the planner's. */
        internal fun offered(apps: List<String>, words: String): List<String> {
            val names = apps.filter(::fits).distinct()
            val room = OPTIONS - choices.size
            return if (names.size <= room) names else names.sortedByDescending { name -> name.split(' ').any { words.contains(it, ignoreCase = true) } }.take(room)
        }

        internal fun body(facts: Map<String, Any?>, skills: List<Skill>, maps: List<AppMap>, move: Boolean, apps: List<String> = emptyList(), model: QuickModel = QuickModel.LUNA, web: Boolean = false): Map<String, Any?> {
            fun need(name: String, what: String) = QuickModel.Question(name, "${texts["needs"]} $what")
            val also = texts.getValue("also") as Map<*, *>
            return model.body(facts, skills.map { need(it.name, listOfNotNull(it.needed, also[it.name]).joinToString(" ")) } +
                (if (maps.isEmpty()) emptyList() else listOf(QuickModel.Question("map", text("map"), mapped(maps).mapValues { it.value.called.joinToString(" or ") } + (NONE to text("map_none"))))) +
                (if (!move) emptyList() else listOf(QuickModel.Question("move", if (BEFORE in facts) text("move") + "\n" + text(BEFORE) else text("move"),
                    choices - NONE + apps.associate { APP + it to (texts.getValue("app") as String).replace("{app}", it) } + (NONE to choices.getValue(NONE))))) +
                if (web) listOf(QuickModel.Question("web", text("web"))) else emptyList())
        }

        /** Only what was asked counts, and only a whole number between 0 and 1. A question it refused is a no. */
        internal fun read(reply: Map<String, Any?>, skills: List<Skill>, maps: List<AppMap>, move: Boolean, apps: List<String> = emptyList(), model: QuickModel = QuickModel.LUNA, web: Boolean = false): Answer {
            val answers = model.answers(reply)
            fun number(from: Any?) = (from as? Number)?.toDouble()?.takeIf { it in 0.0..1.0 } ?: 0.0
            val sure = skills.associate { it.name to number(model.yes(answers[it.name])) }
            val named = answers["map"]?.takeIf { it["type"] == "choice" }
            val title = named?.get("choice")
            val certain = number(named?.get("confidence"))
            val chosen = answers["move"]?.takeIf { move && it["type"] == "choice" }
            val choice = chosen?.get("choice") as? String ?: NONE
            val app = choice.removePrefix(APP).takeIf { choice.startsWith(APP) && it in apps }
            val kind = if (app != null) OPEN else choice.takeIf { it in moveNames }
            return Answer(sure, kind ?: NONE, if (kind == null) 0.0 else number(chosen?.get("confidence")), app, model.sure, mapped(maps)[title].takeIf { certain >= SKILL }, maps.isNotEmpty() && title == NONE && certain >= model.sure,
                answers["web"]?.takeIf { web }?.let { number(model.yes(it)) >= SKILL })
        }
    }
}
