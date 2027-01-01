package dev.airhand.phone

/**
 * Rules the planner gets only when a request needs them. Each skill is a file of its own in resources/skills;
 * docs/skills.md says how to add one. [title] is its name for the owner and [about] says there what it does: neither goes to the planner. [needed] is its line in the menu,
 * [steps] the operations that belong to it and [adds] what makes the phone open it by itself. [ahead]: its rules go out behind the basics
 * when a line opens, else when it is opened, as long as the owner has not decided otherwise ([Skills.move]).
 *
 * The texts come from the app's own files and go out beside the rules, never among the data. So nothing that stands on a page,
 * in a message or in a file can open, change or add one.
 */
internal class Skill(val name: String, val title: String, val about: String, val needed: String, val steps: Set<String>, val adds: Fact?, val text: String, val ahead: Boolean = false,
                     /** Whether the menu has a line for it. Without one no other request gets longer: the decision model opens it, or the planner does by taking its step. */ val listed: Boolean = true) {
    /** What the phone knows for certain about a request. Never the owner's words. */
    enum class Fact(val holds: (ScreenView) -> Boolean) {
        /** Files stand in the chat, and the planner is told of them. */
        FILES({ it.files.isNotEmpty() }),
        /** A voice call that can be ended. */
        CALL({ it.call })
    }

    override fun toString() = name

    companion object {
        /** The head's lines, an empty one, then the text. */
        fun read(name: String, file: String): Skill {
            val head = file.substringBefore("\n\n").lines().associate { it.substringBefore(": ") to it.substringAfter(": ").trim() }
            require(head.keys.containsAll(setOf("title", "about", "needed")) && (head.keys - setOf("title", "about", "needed", "steps", "adds", "sent", "listed")).isEmpty() &&
                !head["title"].isNullOrBlank() && !head["about"].isNullOrBlank() && head["sent"] in setOf(null, "ahead") && head["listed"] in setOf(null, "no")) { name }
            return Skill(name, head.getValue("title"), head.getValue("about"), head.getValue("needed"), head["steps"]?.split(", ").orEmpty().toSet(),
                head["adds"]?.let { Fact.valueOf(it.uppercase()) }, file.substringAfter("\n\n").trim(), ahead = "sent" in head, listed = "listed" !in head)
        }
    }
}

/**
 * The skills whose rules stand behind the basics, for one conversation. It never changes. Whoever speaks for a conversation takes
 * [Skills.now] once and reads only that, so the menu, the rules that went out, what the planner may do and what is still to be sent to it
 * always belong together, whatever the owner moves in Setup meanwhile.
 */
internal data class SkillSet(val ahead: Set<Skill>) {
    /** The planner has read its rules from the start. */
    fun stands(skill: Skill) = skill in ahead

    val way get() = when (ahead.size) { 0 -> Skills.Way.ASKED; Skills.all.size -> Skills.Way.AHEAD; else -> Skills.Way.MIXED }

    /** Behind the rules: what skills are, and when each is needed. The same for every request of the conversation. */
    val menu: String get() = Skills.menu(way) { stands(it) }

    /** The texts that stand behind the rules, each under its name. */
    val library: List<String> get() = Skills.all.filter(::stands).map(Skills::told)

    /** What [skills] add to a question, or null when there is nothing to say. */
    fun given(skills: Collection<Skill>) = skills.filterNot(::stands).takeIf { it.isNotEmpty() }
        ?.let { "From the phone, open until this request is done:\n\n" + it.joinToString("\n\n", transform = Skills::told) }

    companion object {
        /** For an answer that is read with every skill open. */
        val NONE = SkillSet(emptySet())
    }
}

internal object Skills {
    /** How the texts reach the planner. */
    enum class Way {
        /** Each as the owner chose, or else as its own file says ([Skill.ahead]). The other two send all of them one way. */
        MIXED,
        /** Each when it is opened. The menu alone stands behind the rules. */
        ASKED,
        /** All of them behind the rules, sent when a line opens. The planner follows those that fit and names none. */
        AHEAD
    }
    /** To compare, all of them can go one way. The app leaves it as it is. */
    @Volatile var way = Way.MIXED

    /** What the owner chose, by the skill's name: ahead or not. A skill that is not in here follows its file, also after an update. */
    @Volatile private var chosen: Map<String, Boolean> = emptyMap()
    private var keep: (Set<String>) -> Unit = {}

    /** [saved] as [keep] was given it last. The name of a skill that is gone stays without effect. */
    fun load(saved: Set<String>, keep: (Set<String>) -> Unit) {
        val current = saved.filterNotTo(mutableSetOf()) { it.substringBefore('=') == "research" }
        if (current != saved) keep(current)
        chosen = current.mapNotNull { line -> when (line.substringAfter('=', "")) { FIRST -> true; LATER -> false; else -> null }?.let { line.substringBefore('=') to it } }.toMap()
        this.keep = keep
    }
    private const val FIRST = "ahead"
    private const val LATER = "needed"

    /** The owner's own decision in Setup. It counts from the next conversation. */
    @Synchronized fun move(skill: Skill, ahead: Boolean) {
        chosen = chosen + (skill.name to ahead)
        keep(chosen.map { (name, first) -> "$name=" + if (first) FIRST else LATER }.toSet())
    }

    /** As Setup shows it: what the next conversation gets. */
    fun ahead(skill: Skill) = chosen[skill.name] ?: skill.ahead

    /** For a conversation that begins now. */
    fun now(): SkillSet = SkillSet(when (way) { Way.MIXED -> all.filter(::ahead).toSet(); Way.ASKED -> emptySet(); Way.AHEAD -> all.toSet() })

    /** How many the planner may have sent in one request, and how many it may name in one answer. */
    const val MOST = 4
    const val AT_ONCE = 2
    /** A skill used in the same conversation so short a time ago is open from the start, if it was not sent ahead anyway. */
    const val RECENT_MS = 300_000L
    /** Steps that may go with the names of skills whose rules are still to come: they change nothing, and the planner reads their
     * result together with those rules. */
    val ALONG = setOf("OpenApp", "OpenSettings", "Home", "Back", "Wait", "Tap", "Type", "Scroll", "ScrollBy", "Place", "Request", "FindContact",
        "ReadNotifications", "ReadText", "ReadFile", "LookCloser", "FindPictures", "Recall")

    private val spec by lazy { LineWire.spec.getValue("skills") as Map<*, *> }
    val all: List<Skill> by lazy {
        (spec["order"] as List<*>).map { name ->
            Skill.read(name as String, checkNotNull(javaClass.getResourceAsStream("/skills/$name.txt")).bufferedReader().use { it.readText() })
        }
    }
    private val owners by lazy { all.flatMap { skill -> skill.steps.map { it to skill } }.toMap() }

    fun named(name: Any?) = all.firstOrNull { it.name == name }
    /** The skill an operation belongs to, or null for one of the basics. */
    fun of(op: Any?) = owners[op]
    fun known(view: ScreenView) = all.filter { it.adds?.holds?.invoke(view) == true }

    /** See [SkillSet.menu]. */
    fun menu(way: Way, stands: (Skill) -> Boolean): String = listOf(spec["rules"], spec[way.name.lowercase()]).joinToString("\n", "\n") +
        all.filter { it.listed || way == Way.AHEAD || way == Way.MIXED && stands(it) }.joinToString("") { "\n- ${it.name}${if (way == Way.MIXED && stands(it)) BELOW else ""}: ${it.needed}" }
    private const val BELOW = " (rules below)"

    /** A skill's text as the planner gets it, under its name. */
    fun told(skill: Skill) = "Skill ${skill.name}\n${skill.text}"

    /** How large each is, as tools/skills_size.py counted it. The app cannot count tokens and asks nobody. */
    private val sizes by lazy { checkNotNull(EngineJson.read(checkNotNull(javaClass.getResourceAsStream("/skills-tokens.json")).bufferedReader().use { it.readText() })) }
    fun tokens(skill: Skill): Int = (sizes.getValue(skill.name) as Number).toInt()
}
