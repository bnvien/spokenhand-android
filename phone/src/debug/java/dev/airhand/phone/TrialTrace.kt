package dev.airhand.phone

/** Synthetic scorecard only. Store labels and timings, not the underlying screen images. */
internal class TrialTrace(private val clock: () -> Long = { 0L }) {
    private class Step(val operation: String, val target: String, val note: String, val decide: Long,
                       /** Marks within the decision from [CallTiming], for steps that asked a model. */
                       var call: Map<String, Long> = emptyMap()) {
        var result = ""
        var draftTail = false
        var rejection: String? = null
        var act = 0L
        var settle = 0L
        var marks: Map<String, List<Long>> = emptyMap()
        /** Clock times for the scorecard: when this row's own decision began and when its action and settling
         * ended. Rows of a batch tail share the first row's decision. */
        var startAt: Long? = null
        var endAt: Long? = null
        fun fields(begin: Long? = null) = mapOf<String, Any>("operation" to operation,
            "target" to (if (rejection == null) target.take(120) else ""),
            "note" to (if (rejection == null) note.take(160) else ""),
            "result" to (rejection ?: result.take(200)), "decide_ms" to decide, "act_ms" to act, "settle_ms" to settle) +
            (if (call.isEmpty()) emptyMap() else mapOf("call" to call)) +
            (if (marks.isEmpty()) emptyMap() else mapOf("settle_marks" to marks)) +
            (if (begin == null) emptyMap() else listOfNotNull(
                startAt?.let { "start_ms" to maxOf(0L, it - begin) },
                endAt?.let { "end_ms" to maxOf(0L, it - begin) }
            ).toMap())
    }

    private val rows = mutableListOf<Step>()
    private val pending = mutableListOf<Pair<Act, Step>>()

    // The early executor reports timings synchronously, before the complete
    // response is parsed into a second, equal (but distinct) Act.
    private var preview: Pair<Act, Step>? = null

    fun progress(view: ScreenView, downstream: BrainProgress, elapsed: () -> Long,
                 validate: (Decision) -> Unit): BrainProgress {
        if (downstream === BrainProgress.Silent) return downstream
        return object : BrainProgress by downstream {
            override fun first(step: Decision) {
                // Decline an unsafe preview without breaking the response stream.
                // The complete plan is checked again before normal dispatch.
                try { validate(step) } catch (_: IllegalStateException) { return }
                proposal(view, listOf(step), elapsed())
                val candidate = pending.last()
                try {
                    downstream.first(step)
                } finally {
                    // A declined preview can still run after the full response.
                    if (pending.remove(candidate)) rows.remove(candidate.second)
                    else preview = candidate
                }
            }
        }
    }

    private fun label(view: ScreenView, act: Act): String {
        val ref = when (act) {
            is Act.OpenApp -> return act.name
            is Act.TapAt -> return "(${act.x},${act.y})"
            is Act.Tap -> act.ref
            is Act.LongPress -> act.ref
            is Act.Type -> act.ref
            is Act.Scroll -> act.ref ?: return view.appName
            is Act.Point -> act.ref
            is Act.Finish -> return act.evidence
            is Act.Ask -> return act.question
            is Act.GiveUp -> return act.reason
            is Act.OpenSettings -> return "${act.page.app}: ${act.page.wire}"
            else -> return view.appName
        }
        val item = view.items.find { it.ref == ref } ?: return "missing #$ref"
        if (item.secret) return "[private]"
        return item.text.ifBlank { item.hint }.ifBlank { item.id }.ifBlank { "${item.role} #$ref" }
    }

    @Synchronized fun proposal(view: ScreenView, plan: List<Decision>, ms: Long, call: Map<String, Long> = emptyMap()) {
        val early = preview
        preview = null
        if (early != null) early.second.call = call
        val now = clock()
        plan.forEachIndexed { index, decision ->
            if (index == 0 && early != null && early.first == decision.act) return@forEachIndexed
            val act = decision.act
            val op = if (act is Act.Scroll) "Scroll ${act.direction}" else act.javaClass.simpleName
            val step = Step(op, label(view, act), decision.note, if (index == 0 && early == null) ms else 0,
                if (index == 0 && early == null) call else emptyMap())
            if (index == 0 && early == null) step.startAt = now - ms
            step.draftTail = act is Act.Finish && plan.getOrNull(index - 1)?.act is Act.Type
            rows.add(step)
            pending.add(act to step)
        }
    }

    // A proposal can be dropped before the loop has a Turn to put in history.
    // Record that on this batch's draft Finish alone.
    private fun draftRejected(reason: String) {
        val step = pending.lastOrNull()?.second ?: return
        if (step.draftTail && step.rejection == null)
            step.rejection = "draft:$reason"
    }

    @Synchronized fun failed(ms: Long, reason: String, call: Map<String, Long> = emptyMap()) {
        preview = null
        val now = clock()
        rows.add(Step("Decide", "", "", ms, call).apply { result = reason; startAt = now - ms; endAt = now })
    }

    @Synchronized fun performed(act: Act, done: Done, acting: Long, settling: Long,
                                marks: Map<String, List<Long>> = emptyMap()) {
        val index = pending.indexOfFirst { it.first === act }
        if (index < 0) return
        val step = pending.removeAt(index).second
        step.act = acting
        step.settle = settling
        step.marks = marks
        step.endAt = clock()
        step.result = when (done) {
            is Done.Changed -> "Changed in " + done.view.appName
            is Done.Unchanged -> "Unchanged in " + done.view.appName
            is Done.Refused -> "Refused: " + done.reason
        }
    }

    @Synchronized fun closeBatch(history: List<Turn>, reason: String = "Not dispatched") {
        draftRejected("UNKNOWN")
        // The loop can reject an action without ever calling Hands.
        for ((act, step) in pending.asReversed()) {
            val last = history.lastOrNull { it.decision.act === act && it.decision.note == step.note }
            step.result = last?.result ?: reason
        }
        pending.clear()
    }

    @Synchronized fun finish(reason: String, completed: Boolean = true, begin: Long? = null): List<Map<String, Any>> {
        // Only the first undispatched proposal can be terminal. A batch tail never ran.
        if (!completed || pending.size > 1) draftRejected("TERMINAL")
        pending.firstOrNull()?.second?.result = reason
        pending.drop(1).forEach { it.second.result = "Not dispatched" }
        pending.clear()
        return rows.map { it.fields(begin) }
    }
}
