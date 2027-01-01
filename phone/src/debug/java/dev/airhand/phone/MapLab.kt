package dev.airhand.phone

import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/** Lab only: a run through an app with prepared answers instead of a model's, and what stands on its pages. Through [CallLab]. */
internal object MapLab {
    /** The names that are called harmless. "*": all. */
    @Volatile var opens = setOf<String>()
    /** The names that are said to fill the basket. */
    @Volatile var baskets = setOf<String>()
    /** What a press did, by the name of the control: "Follow" to "changed". Nothing prepared: "unclear". */
    @Volatile var after = mapOf<String, String>()
    @Volatile var worth = mapOf<String, String>()
    /** Labels that are only what the app shows today. */
    @Volatile var passing = setOf<String>()
    @Volatile var second = "nothing"
    @Volatile var addresses = emptyList<Pair<String, String>>()
    @Volatile var lateMs = 0L
    val pressed = java.util.Collections.synchronizedList(mutableListOf<String>())
    val trace = java.util.Collections.synchronizedList(mutableListOf<String>())
    val asked = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Volatile private var folder: java.io.File? = null

    class Link : ModelLink {
        override val lastReceived = 0L
        private val waiting = ArrayDeque<String>()
        @Volatile private var shut = false
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() { shut = true }
        override fun send(text: String) {
            val packet = checkNotNull(EngineJson.read(text))
            val rules = ((packet["system"] as List<*>).single() as Map<*, *>)["text"]
            val words = (((packet["messages"] as List<*>).single() as Map<*, *>)["content"] as List<*>).map { it as Map<*, *> }.last()["text"] as String
            val answer: Map<String, Any?> = when (rules) {
                MapQuestions.text("sort") -> {
                    val page = (EngineJson.read("{\"x\":$words}")!!["x"] as List<*>).single() as Map<*, *>
                    mapOf("controls" to (page["controls"] as List<*>).map { it as Map<*, *> }.map { c ->
                        asked += "sort " + c["label"]
                        mapOf("page" to 1, "n" to c["n"], "does" to if (baskets.any { (c["label"] as String).startsWith(it) }) "basket" else if ("*" in opens || opens.any { (c["label"] as String).startsWith(it) }) "opens" else "unsure", "worth" to (worth.entries.firstOrNull { (c["label"] as String).startsWith(it.key) }?.value ?: "some")) })
                }
                MapQuestions.text("basket") -> { asked += "basket " + words.substringAfter('“').substringBefore('”'); mapOf("controls" to listOf(mapOf("page" to 1, "n" to 1, "shows" to "a cart", "at_once" to if (second == "nothing") "no" else "unclear"))) }
                MapQuestions.text("look") -> { asked += "look " + words.substringAfter('“').substringBefore('”'); Thread.sleep(lateMs); mapOf("controls" to listOf(mapOf("page" to 1, "n" to 1, "shows" to "a page", "leaves" to second))) }
                MapQuestions.text("after") -> {
                    val name = EngineJson.read(words)!!["pressed"] as String
                    asked += "after $name"
                    // The packet as it would leave the phone, for whoever looks at its pictures or puts it to a model from the Mac.
                    java.io.File(checkNotNull(folder), "%02d.json".format(asked.count { it.startsWith("after ") })).writeText(text)
                    mapOf("why" to "it looks different now", "what" to (after.entries.firstOrNull { name.startsWith(it.key) }?.value ?: "unclear"))
                }
                MapQuestions.text("write") -> mapOf("pages" to (EngineJson.read(words)!!["pages"] as List<*>).map { it as Map<*, *> }.map { p -> mapOf("page" to p["page"], "name" to "", "labels" to emptyList<Int>(),
                    "passing" to (p["labels"] as List<*>).map { it as Map<*, *> }.filter { l -> passing.any { (l["label"] as String).startsWith(it) } }.map { it["n"] }) })
                MapQuestions.text("addresses") -> mapOf("addresses" to addresses.map { mapOf("kind" to it.first, "address" to it.second) })
                else -> mapOf("pages" to emptyList<Any>())
            }
            waiting += EngineJson.write(mapOf("type" to "message_start", "message" to mapOf("id" to "m", "usage" to mapOf("input_tokens" to 10, "output_tokens" to 1))))
            waiting += EngineJson.write(mapOf("type" to "content_block_delta", "delta" to mapOf("type" to "text_delta", "text" to EngineJson.write(answer))))
            waiting += EngineJson.write(mapOf("type" to "message_delta", "delta" to mapOf("stop_reason" to "end_turn"), "usage" to mapOf("output_tokens" to 10)))
            waiting += """{"type":"message_stop"}"""
        }
        override fun receive(): String = if (shut) throw java.io.EOFException() else waiting.removeFirstOrNull() ?: throw java.io.EOFException()
    }

    /** Hands each question to the Mac (tools/map_relay.py), which has the key and the ledger. No key is on the phone. */
    class Relay(private val folder: java.io.File) : ModelLink {
        override val lastReceived = 0L
        private var waiting: ArrayDeque<String>? = null
        private var name = ""
        @Volatile private var shut = false
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() { shut = true }
        override fun send(text: String) {
            name = "%04d".format(count.incrementAndGet())
            folder.mkdirs()
            java.io.File(folder, "$name.new").writeText(text)
            java.io.File(folder, "$name.new").renameTo(java.io.File(folder, "$name.ask"))
        }
        override fun receive(): String {
            val lines = waiting ?: run {
                val answer = java.io.File(folder, "$name.answer")
                while (!answer.exists()) { if (shut) throw java.io.EOFException(); Thread.sleep(40) }
                ArrayDeque(answer.readLines().filter { it.isNotBlank() }).also { waiting = it }
            }
            return lines.removeFirstOrNull() ?: throw java.io.EOFException()
        }
        private companion object { val count = java.util.concurrent.atomic.AtomicInteger() }
    }

    fun run(phone: PhoneApp, what: String, words: String) {
        when (what) {
            // How many questions the run may ask.
            "map-relay" -> {
                val folder = java.io.File(phone.filesDir, "map-relay")
                folder.deleteRecursively()
                phone.plannerChoice = ClaudeProfile.SONNET.id
                PhoneService.active?.testMapQuestions = words.substringBefore(' ').toInt()
                words.split(' ').let { w -> PhoneService.active?.testMapSlow = w.getOrNull(1)?.toInt() ?: 1; PhoneService.active?.testMapBrief = w.getOrNull(2) == "brief" }
                FasterPlanner.testLink = { Relay(folder) }
                CallLab.log("map ready")
            }
            "map-open" -> phone.startActivity(android.content.Intent(phone, MapAppActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP))
            // "Filters|Help": these are harmless, nothing else is. "|second=something", "|late=3000", "|address=results https://…", "|after=Follow:changed", "|worth=Help:much", "|passing=Best lamps"
            "map-answers" -> {
                val parts = words.split('|').filter { it.isNotEmpty() }
                opens = parts.filter { '=' !in it.substringBefore(' ') }.toSet()
                baskets = parts.filter { it.startsWith("basket=") }.map { it.substringAfter('=') }.toSet()
                second = parts.firstOrNull { it.startsWith("second=") }?.substringAfter('=') ?: "nothing"
                lateMs = parts.firstOrNull { it.startsWith("late=") }?.substringAfter('=')?.toLong() ?: 0
                addresses = parts.filter { it.startsWith("address=") }.map { it.substringAfter('=').split(' ', limit = 2).let { a -> a[0] to a[1] } }
                fun pairs(of: String) = parts.filter { it.startsWith("$of=") }.associate { it.substringAfter('=').let { p -> p.substringBeforeLast(':') to p.substringAfterLast(':') } }
                after = pairs("after")
                worth = pairs("worth")
                passing = parts.filter { it.startsWith("passing=") }.map { it.substringAfter('=') }.toSet()
                folder = java.io.File(phone.filesDir, "map-after").apply { deleteRecursively(); mkdirs() }
                asked.clear()
                phone.plannerChoice = ClaudeProfile.SONNET.id
                FasterPlanner.testLink = { Link() }
                CallLab.log("map ready")
            }
            "map-start" -> kotlin.concurrent.thread {
                pressed.clear()
                trace.clear()
                PhoneService.active?.testMapTrace = { trace += it }
                PhoneService.active?.testMapPressed = { pressed += it }
                val there = MapPages.installed(phone)
                // "Lab Orchard|Lab Grove": one after the other.
                val apps = words.split('|').mapNotNull { name -> there.firstOrNull { it.label == name } }.map { choice -> choice to AppMaps.kept.firstOrNull { it.app == choice.app } }
                phone.mainExecutor.execute { CallLab.log("map started=" + (PhoneService.active?.beginMap(apps) == true)) }
            }
            "map-find" -> (LabPage.front?.findViewById<TextView>(R.id.map_find))?.text = words
            "map-icon" -> android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { it.findViewById<View>(R.id.live_stop) }.let { CallLab.log("map icon=" + it?.performClick()) }
            "map-share" -> phone.shareScreen = words != "off"
            "map-off" -> { FasterPlanner.testLink = null; PhoneService.active?.testMapQuestions = null; PhoneService.active?.testMapSlow = null; PhoneService.active?.testMapBrief = false }
            // The page as after some weeks, with apps of the lab: two of an older version, one from use alone. "notes": and with the card of a run.
            "map-shelf" -> kotlin.concurrent.thread {
                val there = MapPages.installed(phone).associateBy { it.label }
                fun page(id: Int, name: String, version: String, byRun: Boolean, vararg names: String) = OwnPage(id, name, if (id == 1) OwnPage.Kind.START else OwnPage.Kind.PAGE, names.map { PageName(it, if (id == 1) MapLabel.Kind.BUTTON else MapLabel.Kind.ENTRY) },
                    if (id == 1) listOf("Menu" to 2) else if (id == 2) listOf("Settings" to 3) else emptyList(), version = version, at = System.currentTimeMillis(), byRun = byRun)
                fun map(label: String, count: Int, old: Boolean, byRun: Boolean = true, days: Int = 0) = there.getValue(label).let { app ->
                    val now = MapFacts.version(phone, app.entry.packageName)
                    phone.maps.save(OwnMap(label, app.app, label, (1..count).map { n -> when (n) {
                        1 -> page(1, "START", now, byRun, "Create", "Search", "Today", "Menu")
                        2 -> page(2, "MENU", now, byRun, "Day", "Week", "Month", "Settings")
                        else -> page(n, if (n == 3) "SETTINGS" else "PAGE ${'A' + n - 4}", if (old) "0.9" else now, byRun, "General", "Events", "Help")
                    } }, ran = if (byRun) System.currentTimeMillis() - days * 86_400_000L else 0))
                }
                phone.maps.clear()
                map("Calendar", 9, old = true); map("Lab Heath", 6, old = true, days = 400); map("Lab Orchard", 14, old = false, days = 1); map("Clock", 3, old = false, byRun = false)
                if (words == "notes") {
                    fun note(label: String, vararg lines: Pair<String, Boolean>) = there.getValue(label).app.let { phone.maps.ran(it, null, MapNote(it, label, lines.toList())) }
                    note("Lab Orchard", *MapPages.notes(MapSurprise("Follow", "it looks different now"), setOf("Save for later"), true).toTypedArray())
                    note("Lab Heath", "${MapPages.NOTHING} The old map stays." to false)
                }
                CallLab.log("map ready")
            }
            // What the phone decides about each control of the page in front, into a file: it holds the words of the page.
            "map-look" -> kotlin.concurrent.thread {
                val service = checkNotNull(PhoneService.active)
                val m = phone.resources.displayMetrics
                val size = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") service.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(0).getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
                val touch = MapTouch(service, words, "", { size }) { null }
                val texts = AppOwnWords.texts(phone, words)
                val tabs = MapFacts.tabWords(phone, words)
                val labels = MapLabels(texts, MapFacts.people(phone), tabs)
                val sight = touch.look()
                val out = mutableListOf<Any?>("state " + sight.state(words, texts, MapAddress.WORD), "tabs " + MapDoors.tabs(sight, tabs).map { it.label }, "list " + MapDoors.list(sight)?.role, "density " + m.density)
                val could = MapControl.of(sight, labels, tabs).associateBy { it.node }
                val summary = ScreenReader.summarize(sight.windows, sight.width, sight.height, { it }).first
                sight.root?.let { root -> ScreenReader.walk(root).filter { it.visible && (it.clickable || it.field || it.checkable) }.forEach { n ->
                    val at = summary?.sources?.indexOfFirst { it === n } ?: -1
                    out += listOf(could[n]?.let { if (it.entry) "ENTRY" else "could" } ?: "-", if (at < 0) "unlisted" else if (touch.final(sight, n)) "final" else "", n.role, "web=" + n.web, "id=" + n.id, "asks=" + n.asks, n.bounds, MapLabels.name(n).take(80)).joinToString(" ")
                } }
                fun tree(n: RawNode): Map<String, Any?> = linkedMapOf<String, Any?>("r" to n.role, "b" to n.bounds).apply {
                    if (n.id.isNotEmpty()) put("i", n.id); if (n.text.isNotEmpty()) put("t", n.text); if (n.desc.isNotEmpty()) put("d", n.desc); if (n.web.isNotEmpty()) put("w", n.web); if (n.hint.isNotEmpty()) put("h", n.hint)
                    put("f", (if (n.visible) "v" else "") + (if (n.enabled) "e" else "") + (if (n.clickable) "c" else "") + (if (n.selected) "s" else "") + (if (n.checkable) "k" else "") + (if (n.editable) "x" else "") + (if (n.scrollable) "l" else "") + if (n.heading) "g" else "")
                    n.scrollActions?.let { put("a", it.toList()) }; n.collection?.let { put("n", listOf(it.first, it.second)) }
                    if (n.children.isNotEmpty()) put("c", n.children.map(::tree))
                }
                sight.root?.let { java.io.File(phone.filesDir, "map-tree.json").writeText(EngineJson.write(tree(it))) }
                java.io.File(phone.filesDir, "map-look.txt").writeText(out.joinToString("\n"))
                CallLab.log("map ready")
            }
            // How often a picture comes of the page in front, and how long it takes.
            "map-photo" -> kotlin.concurrent.thread {
                val eyes = PhoneHands(checkNotNull(PhoneService.active), { true }, patient = true)
                CallLab.log("map photos " + (1..5).joinToString(" ") { val t = android.os.SystemClock.uptimeMillis(); val b = eyes.still()?.size ?: 0; "$b/${android.os.SystemClock.uptimeMillis() - t}ms" })
            }
            // A map of each of these apps that was made three days ago, with a line that was not seen again.
            "map-old" -> kotlin.concurrent.thread {
                val there = MapPages.installed(phone)
                for (name in words.split('|')) there.first { it.label == name }.let { choice -> phone.maps.save(OwnMap.read(choice.label, choice.app, choice.entry.label, System.currentTimeMillis() - 3 * 86_400_000L, "0.9", "HOME\n“Old button”\n“Older button”")) }
                CallLab.log("map ready")
            }
            "map-forget" -> { phone.maps.clear(); CallLab.log("map ready") }
            // The same as below without the words on the screen, into a file: too long for a line of the log.
            "map-result" -> { java.io.File(phone.filesDir, "map-result.json").writeText(EngineJson.write(mapOf("trace" to trace.toList(), "pressed" to pressed.toList(), "map" to AppMaps.kept.mapNotNull { it.own }.maxByOrNull { it.at }?.text, "notes" to notes(phone).flatMap { it.value }))); CallLab.log("map ready") }
            // Into a file: the maps are too long for a line of the log.
            "map-state" -> { java.io.File(phone.filesDir, "map-state.json").writeText(EngineJson.write(mapOf("running" to (PhoneService.active?.busy == true), "maps" to own(),
                "ticks" to ticks(), "told" to told(), "notes" to notes(phone), "kept" to AppMaps.kept.map { listOf(it.title, it.own != null) }, "asked" to asked.toList(), "pressed" to pressed.toList(), "words" to shown()))); CallLab.log("map state ready") }
        }
    }

    /** The owner's own maps, and what the card says, each by the name of its app. */
    private fun own() = AppMaps.kept.filter { it.own != null }.associate { it.title to it.text }
    private fun notes(phone: PhoneApp) = phone.maps.shelf()?.notes.orEmpty().associate { note -> note.title to note.lines.map { it.first } }

    /** What a screen reader is told of the apps to tick, and of everything else on the page that has a name of its own. */
    private fun ticks() = named(R.id.map_app).map { n -> @Suppress("DEPRECATION") listOf(n.className?.toString()?.substringAfterLast('.'), n.contentDescription?.toString(), n.isCheckable, n.isChecked) }
    private fun told() = named(R.id.map_open, R.id.map_updated, R.id.map_ok, R.id.map_start).map { n -> listOf(n.className?.toString()?.substringAfterLast('.'), (n.contentDescription ?: n.text)?.toString(), n.isEnabled) }
    private fun named(vararg ids: Int): List<android.view.accessibility.AccessibilityNodeInfo> {
        val out = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
        fun walk(v: View) { if (v.id in ids && v.isShown) out += v.createAccessibilityNodeInfo(); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        LabPage.front?.window?.decorView?.let(::walk)
        return out
    }

    private fun shown(): List<List<Any?>> {
        val out = mutableListOf<List<Any?>>()
        fun walk(v: View) {
            if (v is TextView && v.isShown && !v.text.isNullOrEmpty()) out += IntArray(2).also(v::getLocationOnScreen).let { listOf(v.text.toString(), it[0] + v.width / 2, it[1] + v.height / 2) }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        android.view.inspector.WindowInspector.getGlobalWindowViews().filter { it.isShown }.forEach(::walk)
        return out
    }
}
