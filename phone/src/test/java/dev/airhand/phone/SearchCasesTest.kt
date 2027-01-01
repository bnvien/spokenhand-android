package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Export and replay synthetic cases only. No network, phone data or gesture execution. */
class SearchCasesTest {
    private val comparison = "Compare NASA and ESA descriptions of the James Webb Space Telescope. Explain how its orbit and sunshield work together to keep it cold. Check and cite both agencies separately."
    private val math = "Compute exactly with the code tool. If I pack 137 boxes of 48 pencils and set aside 19 percent of all the pencils, rounding that reserve up to a whole pencil, how many remain?"
    private val fact = "Who is the current United Nations Secretary-General? Check the official UN website."
    private val screen = ScreenView("lab.home", "Home", listOf(ScreenItem(1, "text", "Home")))
    private val apps = listOf("Calculator")

    /** A synthetic label for the standalone offline export. No Android or device capture. */
    private fun label(): ByteArray {
        val image = java.awt.image.BufferedImage(380, 180, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val pen = image.createGraphics()
        try {
            pen.color = java.awt.Color.WHITE
            pen.fillRect(0, 0, image.width, image.height)
            pen.color = java.awt.Color.BLACK
            pen.font = java.awt.Font("SansSerif", java.awt.Font.BOLD, 32)
            pen.drawString("12 cartons", 36, 78)
            pen.drawString("37 units each", 36, 128)
        } finally { pen.dispose() }
        return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "jpeg", it) }.toByteArray()
    }

    @Test fun exportCurrentResearchWire() {
        val book = PhoneResearch()
        val spec = checkNotNull(EngineJson.read(liveTemplate()))
        val cases = mutableMapOf<String, Any>()
        fun planner(name: String, goal: String, item: ScreenItem? = null) {
            val view = if (item == null) screen else ScreenView("lab.list", "List", listOf(item))
            val text = asked(goal, "2026-12-20T13:00:00-08:00", view.copy(research = book.context(1)),
                emptyList(), apps)
            val row = mapOf("text" to text, "spec" to spec, "output" to Sol.MAX_OUTPUT,
                "effort" to OpenAiProfile.SOL_LOW_ULTRAFAST.effort)
            if (name.startsWith("phone-")) cases["$name-plain"] = row
            cases[name] = row + ("options" to PlannerSearch.options)
        }
        planner("phone-open", "Open Calculator.")
        planner("phone-tap", "Tap the Archived tab.", ScreenItem(2, "tab", "Archived", tappable = true))
        planner("phone-scroll", "Scroll down one page.", ScreenItem(3, "list", "Items", scrollable = true))
        planner("phone-type", "Type violet in the search field without submitting.",
            ScreenItem(4, "edit", hint = "Search", tappable = true, editable = true))
        planner("phone-row", "Tap the Saved row.", ScreenItem(5, "row", "Saved", tappable = true))
        planner("delegate", comparison)
        planner("fact", fact)
        for ((name, question) in mapOf("math" to math, "comparison" to comparison)) {
            val step = Act.AskDeepResearcher(question)
            cases[name] = mapOf("body" to checkNotNull(EngineJson.read(HostedSearch.request(step))),
                "timeout_ms" to step.engine.timeoutMs)
        }
        cases["separate"] = (cases["fact"] as Map<*, *>) - "options"
        val picture = Act.AskDeepResearcher("Calculate the total units from the attached label using the shell.",
            picture = ResearchPicture())
        cases["picture"] = mapOf("body" to checkNotNull(EngineJson.read(HostedSearch.request(picture, picture = label()))),
            "timeout_ms" to picture.engine.timeoutMs)
        assertEquals(16, cases.size)
        assertTrue("AskDeepResearcher" in spec.toString() && "AskLightResearcher" in spec.toString())
        System.getenv("AIRHAND_SEARCH_REPLAY")?.let { folder ->
            File(folder).listFiles()!!.filter { it.extension == "sse" }.forEach { file ->
                val name = file.nameWithoutExtension
                val trace = file.readText()
                if (name in setOf("math", "comparison", "picture") || name.startsWith("deep-")) {
                    val stream = DeepResearcher.Stream()
                    val terminal = ResponseStream.read(trace.byteInputStream(), deepResearcher = stream) { fail("preview") }
                    val result = stream.parse(response(terminal))
                    assertNotNull(result?.draft)
                } else {
                    val (step, ready, evidence) = replay(trace)
                    if (name.startsWith("plan-")) {
                        val deep = step.act as Act.AskDeepResearcher
                        val jpeg = File(folder, "$name.jpg").takeIf { it.exists() }?.readBytes()
                        val now = AgentWire.now()
                        fun export(name: String, act: Act.AskDeepResearcher, bytes: ByteArray?) {
                            val body = HostedSearch.request(act, picture = bytes, now = now)
                            cases[name] = mapOf("body" to checkNotNull(EngineJson.read(body)), "timeout_ms" to act.engine.timeoutMs)
                        }
                        if (jpeg != null) export("deep-$name", deep, jpeg)
                        export("deep-$name-text", deep.copy(picture = null), null)
                    }
                    if (name.startsWith("phone-")) assertTrue("missing first step", ready)
                    if (name == "separate") {
                        val lookup = step.act as Act.AskLightResearcher
                        cases["lookup"] = mapOf("body" to checkNotNull(EngineJson.read(HostedSearch.request(lookup))),
                            "timeout_ms" to lookup.engine.timeoutMs)
                        val reply = File(folder, "lookup.json")
                        if (reply.exists()) {
                            val findings = checkNotNull(LightResearcher.evidence(checkNotNull(EngineJson.read(reply.readText()))))
                            val study = PhoneResearch(search = { _, _, _ -> findings })
                            study.observe(screen, checkNotNull(step.research), 1, act = lookup)
                            val status = study.lookup(lookup, 1, AccessWindow.agent({ 0L }) { true }) { true }
                            val text = asked(fact, "2026-12-20T13:00:00-08:00",
                                screen.copy(research = study.context(2)), listOf(Turn(step, status)), apps)
                            cases["answer"] = (cases["separate"] as Map<*, *>) + ("text" to text)
                        }
                    }
                    if (name == "fact") {
                        assertTrue(step.act is Act.Finish)
                        assertTrue(checkNotNull(evidence).links.isNotEmpty())
                    }
                }
            }
        }
        System.getenv("AIRHAND_SEARCH_CASES")?.let { File(it).writeText(EngineJson.write(cases)) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun response(raw: String) = EngineJson.read(raw)!!["response"] as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    private fun replay(trace: String): Triple<Decision, Boolean, WebEvidence?> {
        var ready = false
        val web = PlannerSearch()
        val stream = StepStream(object : BrainProgress {
            override fun note(note: String) = Unit
            override fun first(step: Decision) { ready = true }
        }, screen, apps)
        val terminal = ResponseStream.read(trace.byteInputStream(), previewEvent = web::event, delta = stream::feed)
        val batch = LineWire.decode(web.finalText(response(terminal)), screen)
        return Triple(batch, ready, web.evidence)
    }
}
