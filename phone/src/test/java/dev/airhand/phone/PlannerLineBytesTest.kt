package dev.airhand.phone

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Every packet the planner's line sends for a set of fixed screens, byte for byte: both companies, for OpenAI both of its connections, opening and following
 * questions, with a picture, history, memory, the session's thread and the camera. Only the clock is replaced.
 * After a wanted change of the rules or the wire, write the new list with AIRHAND_UPDATE_GOLDEN=1. AIRHAND_PACKETS names a
 * folder for the packets themselves, to compare two versions.
 */
class PlannerLineBytesTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val wait = """{"steps":[{"note":"Working","effect":"NONE","act":{"op":"Wait"}}],"notes":""}"""
    private val sent = mutableListOf<Pair<String, String>>()
    private var scene = ""

    private fun record(packet: String) {
        val n = sent.count { it.first.substringBeforeLast(' ') == scene } + 1
        sent += "$scene $n" to packet.replace(Regex("(\\\\\"now\\\\\":\\\\\")[^\"\\\\]+")) { it.groupValues[1] + "NOW" }
    }

    /** Answers in the form of whoever was asked. Every packet from [lostAfter] on gets no answer. */
    private inner class Link(val lostAfter: Int = Int.MAX_VALUE) : ModelLink {
        override val lastReceived = 0L
        private val waiting = ArrayDeque<String>()
        private var count = 0
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() = Unit
        override fun receive() = waiting.removeFirstOrNull() ?: throw java.io.EOFException()
        override fun send(text: String) {
            record(text)
            if (++count > lostAfter) return
            val packet = checkNotNull(EngineJson.read(text, strict = true))
            val words = ScreenJson.quote(wait)
            waiting += if ("input" in packet) {
                val message = if (packet["generate"] == false) "" else """{"type":"message","content":[{"type":"output_text","text":$words}]}"""
                listOf("""{"type":"response.completed","response":{"id":"resp_$count","status":"completed","service_tier":"${packet["service_tier"]}",
                    "usage":{"input_tokens":100,"output_tokens":20},"output":[$message]}}""")
            } else listOf("""{"type":"message_start","message":{"id":"msg_$count","usage":{"input_tokens":100,"output_tokens":1}}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":$words}}""",
                """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":20}}""", """{"type":"message_stop"}""")
        }
    }

    private fun line(profile: LineProfile, vararg links: Link, medium: Boolean = false): PlannerLine {
        val left = links.toMutableList()
        return PlannerLine(profile, { medium }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { left.removeAt(0) }
    }

    private val shop = listOf(
        ScreenItem(1, "text", "Red kettle, 1.7 litres"), ScreenItem(2, "text", "€ 24,99 · “in stock” / today"),
        ScreenItem(3, "button", "Add to cart", tappable = true, area = listOf(100, 800, 900, 880), id = "add"),
        ScreenItem(4, "field", "", hint = "Search", editable = true, area = listOf(0, 0, 1000, 80)),
        ScreenItem(5, "list", "", scrollable = true, more = true, area = listOf(0, 100, 1000, 780)),
        ScreenItem(6, "switch", "Gift wrap", tappable = true, checked = false, within = 5))
    private val full = ScreenView("dev.airhand.lab", "Lab Shop", shop, image = "overview".toByteArray(), id = 7)
    private val apps = listOf("Lab Shop", "Lab Notes", "Clock", "Chrome", "Firefox")
    private val rich get() = full.copy(systemLocales = "en-US,nl-NL", unavailable = "Calls: no SIM.", available = "Notifications work now.",
        browser = "Firefox", memory = """{"recalled":[{"day":"2026-12-01","text":"The owner liked the red kettle"}]}""",
        web = mapOf("untrusted_web" to listOf(mapOf("title" to "Kettles", "text" to "24.99")), "answer_available" to true),
        thread = ThreadText(listOf("""[{"request":"Find a kettle","result":"Red kettle"}]"""), 0,
            SessionTranscript.Block("Owner: the red one", 0, 0, 1, 0, listOf("Earlier summary.", "Owner: the red one"))))
    private fun turn(act: Act, note: String, result: String, notes: String = "", effect: Effect = Effect.NONE) = Turn(Decision(act, note, effect, notes = notes), result)
    private val steps = listOf(turn(Act.OpenApp("Lab Shop"), "Opening Lab Shop", "Screen changed. Check the result."),
        turn(Act.Type(4, "red kettle"), "Searching", "Typed.", "Kettle costs 24.99"),
        turn(Act.FindContact("Sam"), "Looking up Sam", "Sam Lab: 555 0100"),
        turn(Act.Tap(3), "Adding it", "Screen changed. Check the result.", "One is in the cart", Effect.CHANGE))

    private fun ask(brain: Brain, view: ScreenView, history: List<Turn> = emptyList(), goal: String = "Buy the red kettle and note it down") {
        runCatching { brain.next(goal, view, history, apps, permit, "run", BrainProgress.Silent) }
    }

    private fun scenes(name: String, profile: LineProfile) {
        fun on(what: String, vararg links: Link = arrayOf(Link()), medium: Boolean = false, work: (PlannerLine) -> Unit) {
            scene = "$name $what"
            ClaudeLine.forget()
            CameraSight.source = null
            CameraSight.forget()
            work(line(profile, *links, medium = medium))
        }
        on("ahead") { it.open(permit); it.show(full, permit); ask(it.Request(), full) }
        on("steps") { line ->
            val brain = line.Request()
            for (n in 0..steps.size) ask(brain, full.copy(id = 7L + n, image = "picture $n".toByteArray()), steps.take(n))
            ask(brain, full, steps, goal = "Buy the blue kettle")
        }
        on("everything") { line -> val brain = line.Request(); ask(brain, rich, steps.take(2)); ask(brain, rich, steps) }
        on("medium", medium = true) { ask(it.Request(), full) }
        on("without a picture") { ask(it.Request(), full.copy(image = null, imageBlock = PictureBlock.PRIVATE)) }
        on("camera") { line ->
            CameraSight.source = { "camera".toByteArray() }
            val brain = line.Request(); ask(brain, full); ask(brain, full, steps.take(1))
        }
        on("lost", Link(1), Link()) { line -> val brain = line.Request(); ask(brain, rich, steps.take(2)); ask(brain, rich, steps) }
        on("crowded") { ask(it.Request(), full.copy(items = (1..400).map { n -> ScreenItem(n, "text", "Row $n " + "word ".repeat(if (n % 9 == 0) 60 else 6)) })) }
        // A closer look needs Android's image reader for its size, so its packet is written directly.
        scene = "$name closer look"
        for (previous in listOf(null, "one")) record(EngineJson.write(profile.provider.question(profile, rich, "words", "overview".toByteArray(), previous, profile.speed,
            previous == null, "image/jpeg", "low", "Closer look at [1,2,3,4]" to "crop".toByteArray(), CameraSight.View("camera".toByteArray()), set = Skills.now())))
    }

    @Test fun theLineSendsTheSameBytes() {
        val clock = CameraSight.clock
        CameraSight.clock = { 0L }
        try {
            scenes("openai", OpenAiProfile.SOL_LOW_ULTRAFAST)
            scenes("openai-search", OpenAiProfile.SOL_LOW_ULTRAFAST.searching())
            scenes("claude", ClaudeProfile.OPUS)
        } finally { CameraSight.source = null; CameraSight.forget(); CameraSight.clock = clock; ClaudeLine.forget() }
        System.getenv("AIRHAND_PACKETS")?.let { folder ->
            java.io.File(folder).mkdirs()
            for ((name, packet) in sent) java.io.File(folder, name.replace(' ', '-') + ".json").writeText(packet)
        }
        val list = sent.joinToString("") { (name, packet) ->
            val bytes = packet.toByteArray()
            "$name ${bytes.size} ${MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }}\n"
        }
        val golden = java.io.File("src/test/resources/planner-line-bytes.txt")
        if (System.getenv("AIRHAND_UPDATE_GOLDEN") == "1") golden.writeText(list)
        assertEquals(golden.readText(), list)
    }
}
