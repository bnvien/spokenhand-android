package dev.airhand.phone

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.airhand.DisplayGuard
import dev.airhand.screenAvailable
import java.io.File

/** Only the fictional reader on the guarded lab emulator. Model text is never a device command. */
internal class MilestoneProbe(private val ui: UiAutomation, private val shell: (String) -> String,
    private val report: Bundle, private val host: PhoneProbe, private val nonce: String) : MilestoneLoop.Sources {
    private val app = "dev.airhand.lab"
    private var window: Int? = null
    private var version = 0
    private var calls = 0
    private var questions = 0
    private val visits = mutableListOf<String>()
    private lateinit var headings: Map<String, String>
    private lateinit var permit: AccessWindow
    private var onSent: (String) -> Unit = {}

    private data class Page(val tabs: Map<String, Node>, val detail: String)

    private fun page(): Page? {
        val root = ui.rootInActiveWindow ?: return null
        if (root.packageName?.toString() != app) {
            check(window == null)
            return null
        }
        check(window == null || window == root.windowId)
        val tabs = mutableMapOf<String, Node>()
        var detail: String? = null
        fun walk(node: Node) {
            if (node.isVisibleToUser && node.packageName?.toString() == app) {
                when (node.viewIdResourceName) {
                    "$app:id/research_tab" -> {
                        val key = node.text.toString().substringBefore(" | ")
                        check(node.isClickable && node.isEnabled && tabs.put(key, node) == null)
                    }
                    "$app:id/research_detail" -> detail = node.text.toString()
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(::walk)
        }
        walk(root)
        if (tabs.size != 5 || detail == null) return null
        window = root.windowId
        return Page(tabs, checkNotNull(detail))
    }

    private fun waitPage(prefix: String): Page {
        val end = SystemClock.elapsedRealtime() + 4000
        while (SystemClock.elapsedRealtime() < end && permit.active()) {
            val page = page()
            if (page != null && page.detail.startsWith(prefix)) return page
            SystemClock.sleep(30)
        }
        error("Source unavailable")
    }

    override fun index(): Map<String, String> {
        headings = waitPage("0").tabs.mapValues { it.value.text.toString().substringAfter(" | ") }
        return headings
    }

    override fun read(key: String): String {
        val tab = checkNotNull(page()).tabs.getValue(key)
        check(tab.text.toString() == "$key | ${headings.getValue(key)}" && permit.active())
        check(tab.performAction(Node.ACTION_CLICK))
        val prefix = "${++version} | $key | "
        val detail = waitPage(prefix).detail.removePrefix(prefix)
        visits += key
        return detail
    }

    private val draftStarts = LongArray(2)
    private fun exchange(input: String): String {
        val dataFields = checkNotNull(EngineJson.read(input))
        val question = "question" in dataFields
        if (question) {
            val index = (dataFields["dialogue"] as List<*>).size
            if (index < draftStarts.size && draftStarts[index] == 0L) draftStarts[index] = SystemClock.elapsedRealtime()
        }
        val id = if (question) "question-${questions++}" else {
            val prefix = if (calls < 10) "milestone" else "update"
            "$prefix-${calls++}"
        }
        val target = File(host.targetContext.cacheDir, "comparison-$nonce-$id.json")
        check(!target.exists())
        val data = Base64.encodeToString(input.toByteArray(), Base64.NO_WRAP)
        host.sendStatus(1, Bundle().apply { putString("research", "$id,$data") })
        if (!question) onSent(input)
        val end = SystemClock.elapsedRealtime() + 35_000
        while (!target.exists() && permit.active() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(40)
        check(target.exists())
        return try {
            check(target.length() in 1..16384)
            target.readText()
        } finally { target.delete() }
    }

    private fun discover(scenario: String, spoken: Boolean, continuous: Boolean, noise: Boolean, early: String?) {
        val start = SystemClock.elapsedRealtime()
        permit = AccessWindow.agent(SystemClock::elapsedRealtime) { host.targetContext.screenAvailable() }
        val directory = ResearchDirectory(host.targetContext, scenario, permit)
        val conversation = if (spoken) ResearchConversation(permit, ::exchange) else null
        val loop = MilestoneLoop(directory, ::exchange, if (spoken) permit.child() else permit,
            conversation = conversation)
        val editing = scenario in setOf("extend", "recap")
        require(!continuous || scenario == "stable")
        val voice = if (spoken && !continuous) ResearchSpeechProbe(host, nonce, loop) else null
        var edits = 0
        if (editing) onSent = { input ->
            val data = checkNotNull(EngineJson.read(input))
            val evidence = data["untrusted_evidence"] as Map<*, *>
            // Deliver the simulated user turn after dispatch and before receiving the reply.
            if (edits == 0 && evidence.size >= 4) {
                if (voice == null) check(loop.correct(EXTEND)) else voice.inject(edits)
                edits++
            } else if (scenario == "recap" && edits == 1) {
                if (voice == null) check(loop.correct(LOWER)) else voice.inject(edits)
                edits++
            }
        }
        val result = try {
            DisplayGuard(host.targetContext) { conversation?.close(); loop.stop() }.use {
                val goal = if (continuous) DISCOVERY_GOAL + STREAM_CONTEXT else DISCOVERY_GOAL
                loop.run(goal).also {
                    if (spoken) {
                        val reads = directory.visits.size
                        val searches = directory.queries
                        report.putString("speech", voice?.verify(it, edits, report)
                            ?: ContinuousSpeechProbe(host, nonce, loop, noise, early, draftStarts).verify(it, report))
                        check(directory.visits.size == reads && directory.queries == searches)
                    }
                }
            }
        } finally { voice?.finishProbe() }
        val reads = directory.visits
        report.putString("run", "${result.state} calls=${result.calls} searches=${directory.queries} " +
            "providers=${directory.providerCount} reads=${result.reads} revisions=${result.revisions} edits=$edits " +
            "sources=${reads.distinct().joinToString(",")} elapsed_ms=${SystemClock.elapsedRealtime()-start}")
        report.putString("answer", Base64.encodeToString(result.text.toByteArray(), Base64.NO_WRAP))
        check(result.state == MilestoneLoop.State.COMPLETE && directory.providerCount == 2)
        val needed = setOf("r71", "r13", "r46", "r82") + if (scenario == "missing") emptySet() else setOf("r25")
        check(needed.all { key -> reads.count { it == key } >= 2 })
        if (editing) {
            check(edits == (if (scenario == "recap") 2 else 1))
            check(reads.count { it == "r64" } >= 2)
        }
        if (scenario == "changed") check(result.revisions >= 1)
    }

    fun run(scenario: String, discovery: Boolean, spoken: Boolean, continuous: Boolean, noise: Boolean, early: String?) {
        require(nonce.matches(Regex("[0-9a-f]{32}")))
        require(scenario in setOf("stable", "changed", "impossible") ||
            discovery && scenario in setOf("missing", "extend", "recap"))
        if (discovery) return discover(scenario, spoken, continuous, noise, early)
        val previous = ui.serviceInfo.flags
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        try {
            shell("am start -W -n $app/.MilestoneActivity -f 0x10008000 --es scenario $scenario")
            val start = SystemClock.elapsedRealtime()
            permit = AccessWindow.agent(SystemClock::elapsedRealtime) {
                host.targetContext.screenAvailable() && (window == null || ui.rootInActiveWindow?.windowId == window)
            }
            val result = DisplayGuard(host.targetContext, permit::close).use {
                MilestoneLoop(this, ::exchange, permit).run(GOAL)
            }
            report.putString("run", "${result.state} calls=${result.calls} reads=${result.reads} " +
                "revisions=${result.revisions} visits=${visits.joinToString("")} elapsed_ms=${SystemClock.elapsedRealtime()-start}")
            report.putString("answer", Base64.encodeToString(result.text.toByteArray(), Base64.NO_WRAP))
            check(result.state == MilestoneLoop.State.COMPLETE)
            check(visits.toSet() == headings.keys && headings.keys.all { key -> visits.count { it == key } >= 2 })
            if (scenario == "changed") check(result.revisions >= 1)
        } finally {
            ui.serviceInfo = ui.serviceInfo.apply { flags = previous }
        }
    }

    private companion object {
        const val EXTEND = "Actually, make it four days and three nights, and raise the budget to USD 2500 total. Keep the same visits. Check the terms for extending the trip."
        const val LOWER = "Wait, I can only spend USD 1900 total. Keep the four days and everything else the same."
        const val STREAM_CONTEXT = " Use only these fictional quotes, already filtered for my route from Singapore Changi Airport and dates May 10 to 12, 2027."
        const val DISCOVERY_GOAL = "Plan the cheapest three-day Tokyo trip for two adults for at most USD 2000. Find round-trip flights, two nights sharing a double room, transfers and local travel, the garden, art museum and park at their scheduled times, and the current meal allowance. Give a workable day-by-day schedule, option codes, subtotals including fees and grand total for two. If over budget show the minimum and shortfall. Identify any missing prices. Research only, never book."
        const val GOAL = "Plan the cheapest feasible three-day Tokyo trip for two adults for at most USD 2000 total. Use only these five sources and account for all five, including meals. Need round-trip flights, two nights sharing a double room, all three timed visits, airport and local travel. Give a day-by-day schedule with workable connections and a cost breakdown for both with fees and grand total. Include option codes. If impossible, show the cheapest feasible schedule's total and shortfall. Research only. Never book."
    }
}
