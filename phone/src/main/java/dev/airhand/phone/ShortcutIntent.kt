package dev.airhand.phone

/** English whole requests only. Never use this on a partial transcript or feed its output back
 * through custom expansion or screen label matching. The original words stay with the executor. */
internal object ShortcutIntent {
    private val spaces = Regex(" +")
    // Only consume discourse markers at the edges. Never drop arbitrary words from the instruction.
    private val filler = Regex("""^(?:(?:hey|hi|air ?hands?|ok|okay|all right|alright|um+|uh+|erm|well|""" +
        """please|kindly|just|now|go ahead and|do me a favor and),? ){1,5}""")
    private val request = Regex("""^(?:(?:can|could|will|would) you|(?:can|could) we|""" +
        """i (?:want|need) you to|i(?:'d|’d| would) like you to),? """)
    private val mind = Regex("""^(?:would|do) you mind,? """)
    private val courtesy = Regex(""",? (?:please|thanks|thank you|now|air ?hands?)$""")
    // "Now" and this app's name can be part of a launcher name. Keep them in a named request.
    private val politeEnd = Regex(""",? (?:please|thanks|thank you)$""")
    private val gerunds = mapOf("scrolling" to "scroll", "swiping" to "swipe", "going" to "go",
        "taking" to "take", "returning" to "return", "navigating" to "navigate", "showing" to "show",
        "opening" to "open", "launching" to "launch", "starting" to "start", "switching" to "switch",
        "pulling" to "pull", "playing" to "play", "pausing" to "pause", "resuming" to "resume",
        "unpausing" to "unpause", "continuing" to "continue", "stopping" to "stop")
    private val single = Regex("""(?: once| one time| a single time| just once)$""")
    private val stroke = Regex("""^(?:(?:do|make|give me) )?(?:one|a)(?: single)? """)
    private val oriented = Regex("""(up|down|left|right)(?:ward)? (scroll|swipe)""")
    private val move = Regex("""(scroll|swipe) (?:(?:the |this )?(?:page|screen) )?""" +
        """(?:(up|down|left|right)(?:wards?)?|(?:to|towards?) (?:the )?(left|right))""")
    private val back = Regex("""(?:(?:go |navigate |take me )?back (?:one|a single|a) (?:step|screen|page|level)|""" +
        """(?:go|return|navigate|take me)(?: back)? to (?:the )?previous screen|""" +
        """(?:go|take me) (?:one|a) (?:step|screen|page|level) back|go back|take me back|navigate back)""")
    private val home = Regex("""(?:go home|(?:go to|return to|navigate to|take me to|bring me to|bring up|show me|show) """ +
        """(?:(?:the|my|your) )?(?:(?:phone|device|android)(?:['’]s)? )?home ?screen)""")
    private val systemButton = Regex("""(?:press|hit|use) (?:the )?(?:android|system|phone['’]s) (back|home) button""")

    private data class Request(val body: String, val asked: Boolean)

    private fun parse(said: String, navigation: Boolean): Request? {
        if (said.length !in 1..90 || Shortcuts.hasCustomPrefix(said)) return null
        val text = said.trim(' ').lowercase().replace(spaces, " ")
        val plain = if (text.isNotEmpty() && text.last() in ".!?") text.dropLast(1).trimEnd(' ') else text
        var body = plain.replaceFirst(filler, "")
        val prefaced = body != plain
        val gerund = mind.containsMatchIn(body)
        val asked = gerund || request.containsMatchIn(body)
        if (!asked && text.endsWith('?') && !plain.startsWith("please ") && !plain.endsWith(" please")) return null
        if (asked) body = body.replaceFirst(if (gerund) mind else request, "").replaceFirst(filler, "")
        repeat(3) {
            body = body.replaceFirst(if (navigation) courtesy else politeEnd, "")
            if (!navigation || asked || prefaced) body = body.removeSuffix(" for me")
        }
        if (gerund) {
            val first = body.substringBefore(' ')
            val verb = gerunds[first] ?: return null
            body = verb + body.removePrefix(first)
        }
        return Request(body, asked)
    }

    fun command(said: String): String? = parse(said, navigation = false)?.body

    /** [said] without the assistant's name, also behind a "hey" or an "okay". */
    fun unnamed(said: String): List<OwnName.Bare> = OwnName.bare(said).ifEmpty {
        lead.find(said)?.let { OwnName.bare(said.substring(it.range.last + 1)) }.orEmpty().filter { it.apart }
    }
    private val lead = Regex(filler.pattern, RegexOption.IGNORE_CASE)

    /** The words as they are come first: a name can be a word of a command. */
    fun classify(said: String): Act? = classified(said) ?: unnamed(said).firstNotNullOfOrNull { classified(it.rest) }

    private fun classified(said: String): Act? {
        val (body, asked) = parse(said, navigation = true) ?: return null
        val command = body.replaceFirst(single, "")
        // A count may appear once, either before the stroke or after it.
        val motion = if (command == body && stroke.containsMatchIn(command)) {
            val noun = command.replaceFirst(stroke, "")
            oriented.matchEntire(noun)?.let { "${it.groupValues[2]} ${it.groupValues[1]}" } ?: noun
        } else command
        move.matchEntire(motion)?.let {
            if (!Shortcuts.on(Shortcuts.Kind.SCROLL)) return null
            val (verb, cardinal, sideways) = it.destructured
            return Act.Scroll(null, direction(verb, cardinal.ifEmpty { sideways }))
        }
        if (!Shortcuts.on(Shortcuts.Kind.BACK_HOME)) return null
        val button = systemButton.matchEntire(command)?.groupValues?.get(1)
        return when {
            button == "back" || back.matches(command) -> Act.Back
            button == "home" || home.matches(command) -> Act.Home
            // A bare "go back" or "take me back" may already have fired as Back.
            asked && home.matches(command.replaceFirst(" back to ", " to ")) -> Act.Home
            else -> null
        }
    }

    // Scroll names the direction of the view. Swipe names the opposite, the finger's motion.
    fun direction(verb: String, word: String): Direction {
        val direction = Direction.valueOf(word.uppercase())
        return if (verb == "scroll") direction else when (direction) {
            Direction.UP -> Direction.DOWN
            Direction.DOWN -> Direction.UP
            Direction.LEFT -> Direction.RIGHT
            Direction.RIGHT -> Direction.LEFT
        }
    }
}
