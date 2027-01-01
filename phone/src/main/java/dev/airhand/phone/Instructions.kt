package dev.airhand.phone

/**
 * A standing text of the planner or the voice, a file of its own in resources/instructions. [title] is its name for the owner and
 * never goes to a model. [parts]: sentences that belong together here may be sent in several places, such as those about safety.
 * docs/skills.md says how a file looks.
 */
internal class Instruction(val name: String, val title: String, val readers: Set<Reader>, val parts: List<String>) {
    enum class Reader(val title: String) { PLANNER("Planner"), VOICE("Voice") }

    /** As Setup shows it. */
    val text get() = parts.joinToString("\n\n")

    override fun toString() = name

    companion object {
        /** The head's lines, an empty one, then the parts with an empty line between them. "note" and "when" are for whoever reads the file. */
        fun read(name: String, file: String): Instruction {
            val head = file.substringBefore("\n\n").lines().map { it.substringBefore(": ") to it.substringAfter(": ", "").trim() }
            require(head.all { (key, words) -> key in setOf("title", "for", "when", "note") && words.isNotEmpty() } &&
                head.map { it.first }.filter { it != "note" }.let { it == it.distinct() && it.containsAll(setOf("title", "for")) }) { name }
            val of = head.toMap()
            return Instruction(name, of.getValue("title"), if (of["for"] == "both") Reader.entries.toSet() else setOf(Reader.valueOf(of.getValue("for").uppercase())),
                file.substringAfter("\n\n").trim().split("\n\n"))
        }
    }
}

/** The texts themselves, and in which order they are sent: resources/instructions/order.json. */
internal object Instructions {
    private fun file(path: String) = checkNotNull(javaClass.getResourceAsStream(path)) { path }.bufferedReader().use { it.readText() }
    private val order by lazy { checkNotNull(EngineJson.read(file("/instructions/order.json"))) }
    /** Paragraphs of places, each the name of a text and, if it has several parts, the number of one. */
    private fun places(reader: Instruction.Reader) = (order.getValue(reader.name.lowercase()) as List<*>).map { it as List<*> }

    /** In the order in which they are first sent. Those for one moment, such as a dark screen, come last. */
    val all: List<Instruction> by lazy {
        (Instruction.Reader.entries.flatMap { places(it).flatten() } + order.getValue("later") as List<*>).map { (it as String).substringBefore(' ') }.distinct()
            .map { Instruction.read(it, file("/instructions/$it.txt")) }
    }
    fun of(reader: Instruction.Reader) = all.filter { reader in it.readers }
    private fun named(name: String) = all.first { it.name == name }

    /** What [reader] is told before everything else when a conversation begins. */
    fun start(reader: Instruction.Reader): String = places(reader).joinToString("\n") { paragraph ->
        paragraph.joinToString(" ") { place -> (place as String).split(' ').let { named(it[0]).parts[(it.getOrNull(1)?.toInt() ?: 1) - 1] } }
    }
    /** A text that is sent by itself, at its own moment. */
    fun text(name: String): String = named(name).parts.single()

    /** As with the skills, tools/skills_size.py counted them. */
    private val sizes by lazy { checkNotNull(EngineJson.read(file("/instructions-tokens.json"))) }
    fun tokens(one: Instruction): Int = (sizes.getValue(one.name) as Number).toInt()
}
