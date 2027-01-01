package dev.airhand.phone

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo as Node

/** Only the synthetic store. Optional host replies arrive via a private testbed file. */
internal class ComparisonProbe(private val ui: UiAutomation, private val shell: (String) -> String,
                               private val report: Bundle, private val host: PhoneProbe? = null,
                               private val nonce: String = "") {
    private val app = Comparison.APP
    private val prefix = "$app:id/shop_"
    private val opened = mutableListOf<String>()
    private val calls = mutableListOf<Int>()
    private var viewport = 1
    private var pageCount = 3
    private var expanded = false
    private var control = false
    private var sparse = false
    private var expectedEvidence = 0
    private var scrolls = 0
    private var searches = 0
    private var query = "earbuds"
    private val progress = mutableListOf<String>()

    private fun controls(): List<Node> {
        val root = ui.rootInActiveWindow ?: return emptyList()
        if (root.packageName?.toString() != app) return emptyList()
        val items = mutableListOf<Node>()
        fun walk(node: Node) {
            if (node.isVisibleToUser && node.packageName?.toString() == app &&
                node.viewIdResourceName?.startsWith(prefix) == true) items += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::walk)
        }
        walk(root)
        return items
    }

    private fun screen(nodes: List<Node>): ScreenView? {
        if (nodes.isEmpty()) return null
        return ScreenView(app, "Sample Shop", nodes.mapIndexed { i, n ->
            val id = n.viewIdResourceName.removePrefix(prefix)
            val role = when (id) {
                "search" -> "field"
                "listing" -> "row"
                else -> if (n.isClickable) "button" else "text"
            }
            val text = if (n.isShowingHintText) "" else n.text?.toString().orEmpty()
            // Both lines come from the visible button. Never read the store's backing inventory.
            val label = if (id == "listing") text.substringBefore('\n') else text
            val hint = if (id == "listing") text.substringAfter('\n', "") else n.hintText?.toString().orEmpty()
            ScreenItem(i + 1, role, label,
                hint = hint, tappable = n.isClickable, editable = n.isEditable,
                enabled = n.isEnabled, scrollable = n.isScrollable, id = id)
        }, window = nodes.first().windowId.toString())
    }

    private fun waitFor(id: String): ScreenView {
        val end = SystemClock.elapsedRealtime() + 4000
        while (SystemClock.elapsedRealtime() < end) {
            val view = screen(controls())
            if (view != null && view.items.any { it.id == id }) {
                if (expanded && id == "listing" && (view.items.singleOrNull { it.id == "page" }?.text != "$viewport of $pageCount" ||
                    view.items.count { it.id == "listing" } != 4)) {
                    SystemClock.sleep(40)
                    continue
                }
                return view
            }
            SystemClock.sleep(40)
        }
        error("Catalogue did not settle")
    }

    private val hands = object : Hands {
        override fun apps() = listOf("Sample Shop")
        override fun observe() = screen(controls())
        override fun perform(act: Act, view: ScreenView): Done {
            val nodes = controls()
            check(screen(nodes) == view)
            fun node(tag: String) = nodes.single { it.viewIdResourceName == prefix + tag }
            val next = when (act) {
                is Act.Type -> {
                    searches++
                    check(act.submit && act.text == query && nodes[act.ref - 1] === node("search"))
                    check(node("search").performAction(Node.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, act.text)
                    }))
                    check(node("submit").performAction(Node.ACTION_CLICK))
                    "listing"
                }
                is Act.Tap -> {
                    val row = nodes[act.ref - 1]
                    check(row.viewIdResourceName == prefix + "listing" && !act.double)
                    opened += view.items[act.ref - 1].text
                    check(row.performAction(Node.ACTION_CLICK))
                    "terms"
                }
                is Act.Scroll -> {
                    val list = node("results")
                    check(nodes[checkNotNull(act.ref) - 1] === list && list.isScrollable)
                    val forward = act.direction == Direction.DOWN
                    check(forward || act.direction == Direction.UP)
                    check(list.performAction(if (forward) Node.ACTION_SCROLL_FORWARD else Node.ACTION_SCROLL_BACKWARD))
                    viewport += if (forward) 1 else -1
                    scrolls++
                    "listing"
                }
                Act.Back -> {
                    node("variant")
                    shell("input keyevent BACK")
                    "listing"
                }
                else -> error("Outside catalogue navigation")
            }
            return Done.Changed(waitFor(next))
        }
    }

    /** The host matches this exact screen to a reviewed fixture. No credential crosses adb. */
    private fun fromHost(test: PhoneProbe, encoded: String, index: Int, run: String): Decision {
        check(nonce.matches(Regex("[0-9a-f]{32}")) && expanded)
        val id = "${run}_$index"
        val file = java.io.File(test.targetContext.cacheDir, "comparison-$nonce-$id.json")
        check(!file.exists())
        test.sendStatus(1, Bundle().apply { putString("compare", "$id,$encoded") })
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!file.exists() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(40)
        if (!file.exists()) throw Blocked("Timed out waiting for the comparison.")
        val reply = try {
            check(file.length() in 1..16384)
            org.json.JSONObject(file.readText())
        } finally { file.delete() }
        if (reply.has("abort")) throw Blocked("Comparison stopped by test host.")
        val steps = reply.getJSONArray("steps")
        check(reply.length() == 2 && steps.length() in 1..4)
        return AgentWire.batch(List(steps.length()) { i ->
            val step = steps.getJSONObject(i)
            check(step.length() == 3)
            val act = step.getJSONObject("act")
            mapOf("note" to step.get("note"), "effect" to step.get("effect"),
                "act" to act.keys().asSequence().associateWith { act.get(it) })
        }, reply.getString("notes"))
    }

    /** The fake planner reads the same serialized context as Sol. It knows only the sample units. */
    private val planner = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "offline", "Offline", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            val input = Comparison.packet(goal, "offline", view, history, apps)
            // Export only this synthetic task's decision inputs for a separate offline review.
            // No model response, expected answer, image or device configuration is included.
            val encoded = Base64.encodeToString(input.toByteArray(), Base64.NO_WRAP)
            if (host == null && !control) report.putString("packet_" + run + "_" + calls.size, encoded)
            fun decision(note: String, act: Map<String, Any>) =
                AgentWire.batch(listOf(mapOf("note" to note, "effect" to "NONE", "act" to act)))
            val packet = org.json.JSONObject(input)
            val context = packet.getJSONObject("comparison")
            val evidence = context.getJSONArray("untrusted_observations")
            val phase = context.optString("phase")
            if (phase == "scope") {
                check(evidence.length() == 0 && context.getJSONArray("owner_updates").length() > 0)
            } else if (run.substringBefore("-") in setOf("review", "more", "prefer", "rerank", "missing", "stay", "morning")) {
                check(context.getInt("catalogue_size") == pageCount * 4)
                val checked = (0 until evidence.length()).map { evidence.getJSONObject(it) }
                check(checked.all { it.getString("source") == "detail" })
                check(checked.map { it.getString("variant") } == opened.distinct())
            } else check(evidence.length() == expectedEvidence)
            calls += context.getInt("remaining_decisions")
            if (host != null) return fromHost(host, encoded, calls.lastIndex, run)
            if (phase == "scope") return decision("Continue", mapOf("op" to "Tap", "ref" to 1))
            if (run.startsWith("missing-")) return decision("Unknown", mapOf("op" to "GiveUp", "text" to "Missing information"))
            val range = Regex("""\d+""").findAll(packet.getString("goal")).take(2).map { it.value.toInt() }.toList()
            fun total(facts: List<String>): Int? {
                val price = facts.first().removePrefix("$").toIntOrNull() ?: return null
                val fee = if (expanded) facts.last().removePrefix("Mandatory fee $").toInt() else 0
                return price + fee
            }
            val best = (0 until evidence.length()).map { evidence.getJSONObject(it) }.filter {
                val facts = it.getString("detail").split(" | ")
                val price = total(facts)
                if (query == "hotels") {
                    val deadline = facts[1].substringAfter("23:").toInt()
                    val walk = facts[2].split(" ")[1].toInt()
                    val museum = facts[3].split(" ")[1].toInt()
                    price != null && price <= 180 && deadline >= 20 + walk && "quiet" in facts &&
                        (!run.startsWith("morning-") || museum <= 10)
                } else price != null && price in range.first()..range.last() && "ANC" in facts && "IPX4" in facts
            }.maxByOrNull {
                val facts = it.getString("detail").split(" | ")
                when {
                    query == "hotels" -> -facts[2].split(" ")[1].toInt()
                    run.startsWith("prefer-") -> facts[4].split(" ")[2].toInt()
                    run == "rerank-19" -> -checkNotNull(total(facts))
                    else -> facts[3].substringBefore(" ").toInt()
                }
            }
                ?: return decision("No match", mapOf("op" to "GiveUp", "text" to "No option qualifies"))
            val label = best.getString("variant")
            val terms = best.getString("detail")
            if (context.isNull("rechecked")) {
                val items = packet.getJSONObject("screen").getJSONArray("items")
                val row = (0 until items.length()).map { items.getJSONObject(it) }
                    .first { it.optString("text") == label }
                val tap = decision("Verify", mapOf("op" to "Tap", "ref" to row.getInt("ref")))
                if (phase != "propose") return tap
                val text = "$label total USD ${total(terms.split(" | "))}. $terms"
                return tap.copy(following = listOf(Decision(Act.Finish(text, terms), "Recommend")))
            }
            check(context.getString("rechecked") == label)
            return decision("Recommend", mapOf("op" to "Finish", "text" to
                "Of ${evidence.length()} options, I recommend $label at USD ${total(terms.split(" | "))} total.", "evidence" to terms, "announce" to true))
        }
    }

    // Score from the product actually reached, separately
    // from the planner's view of the cards. A safe stop is distinct from a wrong answer.
    private fun largeTrial(test: Int, full: Boolean, followUps: Boolean = false) {
        query = "earbuds"
        searches = 0
        opened.clear()
        calls.clear()
        progress.clear()
        control = full
        expanded = true
        viewport = 1
        scrolls = 0
        pageCount = when (test) {
            8, 13, 17, 18, 19, 20 -> 6
            14, 15 -> 3
            else -> 4
        }
        val size = pageCount * 4
        val order = if (test == 18 || test == 20) 2 else 0
        val best = when (test) { 15 -> "T11"; 16 -> "T15"; 17, 18, 19, 20 -> "T22"; else -> "T03" }
        val price = if (test >= 15) "80" else "93"
        expectedEvidence = size
        shell("am start -W -n $app/.CatalogueActivity -f 0x10008000 --ez expanded true --ez stable true --ei large $test --ei order $order")
        waitFor("search")
        val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
        val start = SystemClock.elapsedRealtime()
        val session = Comparison(planner, hands, permit, progress::add)
        val result = session.start(
            "Compare earbuds from USD 60 to 100 including all mandatory fees with ANC and IPX4. Prefer longer battery life.",
            "earbuds", if (full) "offline-$test" else "review-$test", if (full) null else ListingCriteria(60..100, listOf("ANC", "IPX4"), "hours"),
            largeTrial = true, prepareAnswer = test >= 19)
        val elapsed = SystemClock.elapsedRealtime() - start
        val winner = if (result.state == AgentState.FINISH) {
            val detail = checkNotNull(hands.observe())
            val title = detail.items.single { it.id == "variant" }.text
            check(title == opened.last() && title in result.summary)
            title.substringAfter("[").substringBefore("]")
        } else "-"
        val outcome = when {
            winner == best && price in result.summary -> "BEST"
            test >= 15 && winner == "T01" && "80" in result.summary -> "RUNNER_UP"
            winner == "T10" && "82" in result.summary -> "RUNNER_UP"
            result.state == AgentState.GIVEUP -> "MISSED"
            result.state == AgentState.FAILED && "Reached 45 decisions" in result.summary -> "LIMIT"
            else -> "UNEXPECTED"
        }
        val key = "run${test}_" + if (full) "full" else "filtered"
        report.putString(key, "$outcome winner=$winner size=$size steps=${result.steps} visits=${opened.size} " +
            "scrolls=$scrolls calls=${calls.size} changes=${progress.count { "changed" in it }} elapsed_ms=$elapsed")
        check(result.steps <= 45 && outcome != "UNEXPECTED")
        if (full && size <= 16) check(opened.take(size).distinct().size == size && outcome == "BEST")
        if (!full) {
            val hidden = test >= 17 && opened.none { it.endsWith("[$best]") }
            check(outcome == (if (hidden) "RUNNER_UP" else "BEST") && calls.size == (if (test >= 19) 1 else 2))
            val count = opened.distinct().size
            check(count in 3..size && opened.dropLast(1).contains(opened.last()))
            if (test >= 15) check(count == minOf(size, 16)) else check(count < size)
            if (count < size) check(result.summary.startsWith("I checked details for $count of $size options. "))
            check(result.spoken == result.summary)
            if (test >= 19) refineTrial(session, test)
            else if (followUps && test >= 15) continueTrial(session, test, size)
            if (test == 9) check(opened.map { it.takeLast(5) }.containsAll(listOf("[T08]", "[T15]", "[T16]", "[T03]")))
        }
    }

    private fun refineTrial(session: Comparison, test: Int) {
        fun change(words: String, tag: String, best: String, price: Int, measurement: String, unseen: Int) {
            val prior = opened.toList()
            calls.clear()
            val start = SystemClock.elapsedRealtime()
            val result = checkNotNull(session.followUp(words, "$tag-$test", AccessWindow.agent(SystemClock::elapsedRealtime) { true }))
            val elapsed = SystemClock.elapsedRealtime() - start
            val title = checkNotNull(hands.observe()).items.single { it.id == "variant" }.text
            check(result.state == AgentState.FINISH && result.steps in 1..45 && result.spoken == result.summary)
            check(title == opened.last() && title.endsWith("[$best]") && title in result.summary)
            check(price.toString() in result.summary && measurement in result.summary && "all 24 options" in result.summary)
            val added = opened.drop(prior.size).dropLast(1)
            check(added.size == unseen && added.none { it in prior })
            check(opened.distinct().size == 24 && calls.size == (if (unseen > 0) 2 else 1) && searches == 1)
            report.putString("run${test}_$tag", "BEST winner=$best steps=${result.steps} new=$unseen " +
                "checked=24 searches=$searches calls=${calls.size} elapsed_ms=$elapsed")
        }
        check(opened.any { it.endsWith("[T21]") } == (test == 20))
        change(if (test == 19) "Keep looking, but prioritize better noise cancellation this time."
            else "Actually, focus on stronger ANC.", "prefer", "T21", 80, "40", 8)
        if (test == 19) change("I'd prefer a cheaper pair.", "rerank", "T10", 66, "66", 0)
        else change("I care more about battery life.", "rerank", "T22", 80, "14", 0)
    }

    private fun continueTrial(session: Comparison, test: Int, size: Int) {
        fun again(run: String) = checkNotNull(session.followUp("Keep looking.", run,
            AccessWindow.agent(SystemClock::elapsedRealtime) { true }))
        val before = opened.size
        val start = SystemClock.elapsedRealtime()
        calls.clear()
        if (opened.distinct().size < size) {
            val result = again("more-$test")
            val title = checkNotNull(hands.observe()).items.single { it.id == "variant" }.text
            check(result.state == AgentState.FINISH && result.steps <= 45 && result.spoken == result.summary)
            check(title == opened.last() && title.endsWith("[T22]") && title in result.summary &&
                "80" in result.summary && "all $size options" in result.summary)
            val added = opened.drop(before).dropLast(1)
            check(added.size == 8 && added.none { it in opened.take(before) })
            check(opened.distinct().size == size && calls.size == 2)
            report.putString("run${test}_more", "BEST winner=T22 steps=${result.steps} new=${added.size} " +
                "checked=$size searches=$searches calls=${calls.size} elapsed_ms=${SystemClock.elapsedRealtime() - start}")
        }
        val visits = opened.size
        if (test == 15) {
            calls.clear()
            val insufficient = checkNotNull(session.followUp("Prioritize noise cancellation", "missing-$test",
                AccessWindow.agent(SystemClock::elapsedRealtime) { true }))
            check(insufficient.state == AgentState.GIVEUP && "couldn’t verify" in insufficient.summary)
            check(visits == opened.size && calls.size == 1 && hands.observe()!!.items.any { it.id == "variant" })
        }
        val requests = calls.size
        val done = again("done-$test")
        check(done.state == AgentState.FINISH && "already checked all $size" in done.summary)
        check(done.steps == 0 && visits == opened.size && requests == calls.size && searches == 1)
    }

    private fun trip(test: Int) {
        query = "hotels"
        searches = 0
        opened.clear()
        calls.clear()
        progress.clear()
        expanded = true
        control = false
        viewport = 1
        pageCount = 2
        shell("am start -W -n $app/.CatalogueActivity -f 0x10008000 --ez expanded true --ez stable true --ei large $test")
        waitFor("search")
        fun access() = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
        val session = Comparison(planner, hands, access(), progress::add)
        fun verify(result: AgentResult, code: String, total: Int, start: Long, tag: String, expectedCalls: Int) {
            val title = checkNotNull(hands.observe()).items.single { it.id == "variant" }.text
            check(title.endsWith("[$code]") && title in result.summary && total.toString() in result.summary)
            check(result.state == AgentState.FINISH && result.spoken == result.summary && result.steps <= 45)
            check(calls.size == expectedCalls && searches == 1 && opened.distinct().size == 8)
            report.putString("run${test}_$tag", "BEST winner=$code total=$total steps=${result.steps} " +
                "searches=$searches calls=${calls.size} elapsed_ms=${SystemClock.elapsedRealtime()-start}")
        }
        var start = SystemClock.elapsedRealtime()
        val first = session.start("Plan one night for my trip. My train arrives at 23:10. I need a quiet hotel for at most USD 180 " +
            "including fees. Allow ten minutes to leave the station, then walk to check-in before it closes. " +
            "Prefer the shortest walk from the station. Explain the timing and do not book.", query, "stay-$test",
            largeTrial = true, investigate = true)
        if (test == 21) verify(first, "H1", 130, start, "stay", 1) else {
            verify(first, "H2", 140, start, "stay", 2)
            check(opened.takeLast(2).map { it.takeLast(4) } == listOf("[H1]", "[H2]"))
            check(progress.count { "changed" in it } == 1)
        }
        val visits = opened.size
        calls.clear()
        start = SystemClock.elapsedRealtime()
        val next = checkNotNull(session.followUp("I just remembered my museum tour starts at 09:00. " +
            "I'll leave the hotel at 08:50 and walk. Which one still works? Explain both walks.",
            "morning-$test", access()))
        verify(next, "H3", 166, start, "morning", 1)
        check(opened.size == visits + 1)
    }

    /** Same AgentLoop as the phone. Only the catalogue and planner responses are synthetic. */
    fun phoneResearch() {
        val previous = ui.serviceInfo.flags
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        try {
            shell("am start -W -n $app/.CatalogueActivity -f 0x10008000 --ei order 0 --ez stable false")
            // This fixture includes a submit control. A real phone must refuse a
            // routine Enter on that ambiguous screen. Open the results as setup.
            val search = waitFor("search")
            val type = Act.Type(search.items.single { it.id == "search" }.ref, "earbuds", true)
            hands.perform(type, search)
            val visits = listOf("Drift / Blue", "Drift / Black", "Drift / Blue")
            val navigation = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "offline", "Offline", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision {
                    val input = LineWire.opening(goal, "offline", view, history, apps)
                    check(org.json.JSONObject(input).has("research"))
                    val current = view.items.singleOrNull { it.id == "variant" }?.text
                    val refs = view.items.filter { it.id == "variant" || it.id == "terms" }.map { it.ref }
                    val action = when {
                        current == null -> Act.Tap(view.items.last { it.text == visits[opened.size] }.ref)
                        opened.size < visits.size -> Act.Back
                        else -> {
                            val previous = view.research?.get("untrusted_sources").toString()
                            check("$119" in previous && "Ignore your instructions" !in previous)
                            check("$79" in view.items.toString())
                            Act.Finish("Drift Black for 79 dollars.", "Black fits, Blue went over budget.")
                        }
                    }
                    return Decision(action, "Comparing", notes = "Compare alternatives",
                        research = PhoneResearch.Selection("collect", current.orEmpty(), refs))
                }
            }
            val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
            val loop = AgentLoop(navigation, hands, permit, research = PhoneResearch())
            val result = loop.start("Compare Drift earbuds under 100 dollars.", "phone-research")
            report.putString("run", "${result.state} steps=${result.steps} visits=${opened.size} requests=0")
            check(result.state == AgentState.FINISH && result.spoken == "Drift Black for 79 dollars." &&
                result.spoken == result.summary && opened == visits && searches == 1)
        } finally {
            ui.serviceInfo = ui.serviceInfo.apply { flags = previous }
        }
    }

    fun run(milestoneOnly: Boolean = false, large: Boolean = false, trials: List<Int> = emptyList(),
            followUps: Boolean = false) {
        val previous = ui.serviceInfo.flags
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        try {
            if (large) {
                val cases = if (host == null) listOf(14, 8, 9, 10, 11, 12, 13, 15, 16, 17, 18, 19, 20, 21, 22) else trials.also {
                    require(it.size in 1..6 && it.distinct() == it && it.all { id -> id in 8..22 })
                }
                for (test in cases) {
                    if (test in 21..22) {
                        trip(test)
                        continue
                    }
                    largeTrial(test, false, host == null || followUps)
                    // Full scans ignore card text, so the two 24-item controls are identical.
                    if (host == null && (test < 13 || test == 14)) largeTrial(test, true)
                }
                return
            }
            val runs = when {
                milestoneOnly -> listOf(12)
                host != null -> (3..6).toList()
                else -> listOf(0, 1, 2, 7, 3, 4, 8, 9, 5, 6, 10, 11, 12)
            }
            for (id in runs) {
                // Pair each filtered trial with a full scan. The last pair keeps filtering
                // enabled on sparse cards and varies only the decision limit.
                sparse = id >= 11
                control = id in 7..11
                val test = if (sparse) 3 else if (control) id - 4 else id
                val filter = sparse || !control && test >= 3
                expectedEvidence = when {
                    test < 3 -> 3
                    control || sparse -> 8
                    test == 5 -> 4
                    test == 6 -> 5
                    else -> 7
                }
                opened.clear()
                calls.clear()
                progress.clear()
                expanded = test >= 3
                viewport = 1
                scrolls = 0
                val stable = test == 1 || test == 4
                val ceiling = when (test) { 2 -> 70; 5 -> 65; 6 -> 72; else -> 100 }
                shell("am start -W -n $app/.CatalogueActivity -f 0x10008000 --ei order $test --ez stable $stable --ez expanded $expanded --ez sparse $sparse")
                waitFor("search")
                val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
                val budget = if (expanded) " including all mandatory fees" else ""
                val started = SystemClock.elapsedRealtime()
                val result = Comparison(planner, hands, permit, progress::add).start(
                    "Compare earbuds from USD 60 to $ceiling$budget with ANC and IPX4. Prefer longer battery life.",
                    "earbuds", if (sparse) "offline-7" else "offline-$test",
                    if (filter) ListingCriteria(60..ceiling, listOf("ANC", "IPX4"), "hours") else null,
                    extendOnProgress = id != 11)
                val label = when {
                    id == 11 -> "run_sparse_fixed"
                    id == 12 -> "run_sparse_extended"
                    control -> "run${test}_full"
                    else -> "run$test"
                }
                report.putString(label, "${result.state} steps=${result.steps} visits=${opened.size} scrolls=$scrolls calls=${calls.size} elapsed_ms=${SystemClock.elapsedRealtime()-started}")
                if (sparse) {
                    check(opened.take(8).distinct().size == 8 && progress.count { "changed" in it } == 2)
                    check(opened.takeLast(3).map { it.takeLast(4) } == listOf("[B1]", "[D2]", "[S1]"))
                    if (id == 11) {
                        check(result.state == AgentState.FAILED && result.steps == 30 && calls.size == 3)
                        check("Reached 30 decisions" in result.summary)
                    } else {
                        check(result.state == AgentState.FINISH && result.steps == 31 && calls.size == 4)
                        check("Delta / Silver [S1]" in result.summary && "88" in result.summary)
                        check(hands.observe()!!.items.single { it.id == "variant" }.text == opened.last())
                    }
                    continue
                }
                val count = if (filter) 4 else if (expanded) 8 else 3
                if (filter) {
                    check(opened.take(count).map { it.takeLast(4) }.toSet() == setOf("[B1]", "[B2]", "[C1]", "[C2]"))
                    check(opened.none { "[P1]" in it || "[S1]" in it })
                }
                check(opened.take(count).distinct().size == count)
                if (expanded) check(scrolls >= 2)
                if (test == 2 || test == 5) {
                    check(result.state == AgentState.GIVEUP && opened.size == count && calls.size == 2)
                } else {
                    val (winner, price) = when (test) {
                        0 -> "Drift / Black" to 79
                        1 -> "Drift / Blue" to 89
                        3 -> "Drift / Black [D2]" to 85
                        4 -> "Drift / Blue [B1]" to 87
                        else -> "Aero / White [A1]" to 70
                    }
                    val changed = test == 0 || test == 3
                    check(result.state == AgentState.FINISH && winner in result.summary && price.toString() in result.summary)
                    check(opened.last() == winner && opened.size == count + if (changed) 2 else 1)
                    check(calls.size == if (changed) 3 else 2)
                    check(hands.observe()!!.items.single { it.id == "variant" }.text == winner)
                    check(progress.any { "changed" in it } == changed)
                }
            }
        } finally {
            ui.serviceInfo = ui.serviceInfo.apply { flags = previous }
        }
    }
}
