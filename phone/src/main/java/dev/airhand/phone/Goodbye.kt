package dev.airhand.phone

/**
 * Whether everything the owner said in one turn is only a goodbye, with at most short thanks, praise or a closing
 * remark before it. It looks at the shape of the whole turn: any other word, a quote or a question makes it
 * something else, such as a request that ends in "bye". In doubt the call stays open, because Live can still end it.
 */
internal object Goodbye {
    private const val MAX_LENGTH = 120
    private const val BYE = """(?:please )?(?:good ?bye|bye(?: for now)?|hang up)(?: now)?(?:,? please)?"""
    private const val PRAISE = "good|great|nice|perfect|excellent|wonderful|awesome|amazing|brilliant|fantastic|lovely|cool|helpful"
    private const val DEGREE = "(?:(?:very|really|so|pretty|such) )?"
    private const val ABOUT = "(?:(?:that's|that is|that was|it's|it was|you're|you are|you were|you did|you've been) )?"

    private const val FILLER = "ok|okay|all right|alright|oh|ah|um|uh|hmm?|well|so|right"
    // What ran is over then in any case: "Stop. Bye."
    private const val STOP = "stop|cancel"
    private const val THANKS = "(?:no )?(?:thanks|thank you)(?: again| (?:so|very) much| a lot)?"
    private const val WORK = "$ABOUT(?:an? )?$DEGREE(?:an? )?(?:$PRAISE) (?:job|work)|(?:very )?well done"
    private const val DONE = "(?:that's|that is|that'll be|that will be) (?:all|it|everything)(?: for (?:now|today))?|" +
        "(?:that'll|that will) do|(?:i'm|i am|we're|we are) (?:all )?(?:done|finished)"

    // These could also describe the goodbye itself ("a nice goodbye"), so punctuation has to close them.
    private const val OPEN = "$ABOUT$DEGREE(?:$PRAISE)(?: one)?|(?:you're|you are) the best|you did $DEGREE(?:well|good|great)|" +
        "(?:$THANKS) for (?:that|this|everything|(?:all )?(?:your|the) [a-z]+)"

    private const val REMARK = "(?:$THANKS|$WORK|$DONE)[ ,.!]+|(?:$OPEN) ?[,.!][ ,.!]*"
    private val closing = Regex("(?:(?:$FILLER|$BYE|$STOP)[ ,.!]+|$REMARK)*(?:(?:$REMARK)and )?$BYE[ ,.!]*")
    private val stop = Regex("""\b(?:$STOP)\b""")
    private val anywhere = Regex("""\b(?:good ?bye|bye|hang up)\b""")
    private val ending = Regex("""(?:^|[^\p{L}\p{N}])(?:good ?bye|bye|hang up)(?: for now| now| please)*[^\p{L}\p{N}]*$""")

    private fun plain(text: String) = Languages.now.plain(text).trim().lowercase().replace('’', '\'').replace(Regex("\\s+"), " ")

    /** Also when the owner says the assistant's name with it: "Thanks, Velrin. Bye." */
    fun closes(turn: String) = (listOf(turn, OwnName.parts(turn)) + OwnName.bare(turn).map { it.rest }).any { said -> plain(said).let { it.length <= MAX_LENGTH && closing.matches(it) } }

    /** A stop and a goodbye in one breath, "Stop. Bye.": the only goodbye that stops anything. */
    fun stops(turn: String) = stop.containsMatchIn(plain(turn)) && closes(turn)

    /** Has a goodbye anywhere in it. */
    fun within(text: String) = anywhere.containsMatchIn(plain(text))

    /** Ends in a goodbye of any kind, also inside a request. Only for the log line that says why it was refused. */
    fun mentioned(turn: String) = ending.containsMatchIn(plain(turn)) || ending.containsMatchIn(plain(OwnName.parts(turn)))
}
