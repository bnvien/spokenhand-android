package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock

/**
 * Lab only, paid: the shipped client asks each decision model once about invented words, with the whole request of a call. Then it
 * rests for [restMs], after which Google has closed the line, and asks once more. Each costs about 0.03 cents.
 */
internal class QuickTrial(private val phone: PhoneApp, private val report: Bundle, private val restMs: Long) {
    private fun ask(name: String, model: QuickModel, words: String) {
        val skills = QuickChoice.open(Skills.now(), dark = false)
        val apps = listOf("Settings", "Lab Market")
        val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
        val before = checkNotNull(TrialMeter.active).calls().size
        val began = SystemClock.elapsedRealtime()
        val got = runCatching { QuickChoice.read(phone.model.choose(QuickChoice.body(QuickChoice.facts(words, "Settings", null), skills, AppMaps.all, true, apps, model), permit),
            skills, AppMaps.all, true, apps, model) }
        val answer = got.getOrNull()
        val spent = checkNotNull(TrialMeter.active).calls().drop(before)
        report.putString(name, "${answer?.usable} ${answer?.moveSure} ms=${SystemClock.elapsedRealtime() - began} tokens=${spent.sumOf { it.input }} micros=${spent.sumOf { it.cost }} ${got.exceptionOrNull()?.javaClass?.simpleName}")
        check(answer?.move == "scroll_down" && spent.size == 1 && spent.single().input > 1_000 && spent.single().cost in 100..500)
    }

    fun run() {
        for (model in QuickModel.entries) ask(model.name.lowercase(), model, "a bit further down please")
        if (restMs > 0) {
            SystemClock.sleep(restMs)
            for (model in QuickModel.entries) ask(model.name.lowercase() + "rested", model, "show me what is further down")
        }
        report.putString("verified", "quick")
    }
}
