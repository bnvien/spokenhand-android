package dev.airhand.phone

import android.view.accessibility.AccessibilityNodeInfo.RangeInfo
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** A slider is set to a value in one step, with the checks of a tap, and only what the phone read back is reported.
 * All screens are invented. */
class SliderLevelTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val int = RangeInfo.RANGE_TYPE_INT
    private val float = RangeInfo.RANGE_TYPE_FLOAT

    private fun slider(ref: Int, text: String, value: String = "50%", settable: Boolean = true, secret: Boolean = false) =
        ScreenItem(ref, "slider", text, value = value, settable = settable, secret = secret, area = listOf(0, ref * 100, 1000, ref * 100 + 60), id = "id_$ref")
    private fun page(vararg items: ScreenItem, window: String = "w") = ScreenView("lab", "Lab", items.toList(), window = window)
    private fun step(label: String, text: String, from: ScreenView, effect: Effect = Effect.CHANGE, ref: Int? = null) = DescribedStep("Type",
        mapOf("op" to "Type", "target" to (if (ref != null) mapOf("ref" to ref) else mapOf("label" to label, "role" to "icon", "others" to emptyList<String>())),
            "text" to text, "submit" to false), "Working", effect, from)
    private fun act(view: ScreenView, step: DescribedStep) = (DescribedTargets.resolve(view, step) as? DescribedTargets.Result.Found)?.decision?.act

    @Test fun aPercentOrANumberInTheRangeIsUnderstood() {
        assertEquals(10f, SliderLevel.wanted("40%", int, 0f, 25f))
        assertEquals(13f, SliderLevel.wanted("50 %", int, 0f, 25f))
        assertEquals(12.5f, SliderLevel.wanted("50%", float, 0f, 25f))
        assertEquals(20f, SliderLevel.wanted("20", int, 0f, 25f))
        assertEquals(-5f, SliderLevel.wanted("25%", float, -10f, 10f))
        assertEquals(1.5f, SliderLevel.wanted("1,5", float, 0f, 2f))
        for (bad in listOf("", "half", "120%", "-1%", "26", "40% or so", "4 0")) assertNull(bad, SliderLevel.wanted(bad, int, 0f, 25f))
        assertNull(SliderLevel.wanted("40%", int, 5f, 5f))
    }

    @Test fun aValueTypedAtASliderSetsIt() {
        val view = page(slider(1, "Lamp"), slider(2, ""))
        assertEquals(Act.Tap(1, level = "40%"), act(view, step("", "40%", view, ref = 1)))
        // On a page still to come, by its name. A name in front of it is no typed text that could be lost.
        assertEquals(Act.Tap(1, level = "40%"), act(view, step("Lamp", "40%", page())))
        // One without a name, by its number.
        assertEquals(Act.Tap(2, level = "7"), act(view, step("", "7", view, ref = 2)))
        // One the app does not let Android set, by its name.
        assertNull(act(page(slider(1, "Lamp", settable = false)), step("Lamp", "40%", page())))
    }

    @Test fun aFieldIsStillTypedInto() {
        val field = page(ScreenItem(1, "field", "", "Amount", editable = true, area = listOf(0, 0, 1000, 80)))
        assertEquals(Act.Type(1, "40%"), act(field, step("Amount", "40%", page())))
    }

    @Test fun theScreenDataSaysThatItCanBeSetAndWhereItStands() {
        val bar = RawNode("android.widget.SeekBar", value = "30%", bounds = listOf(0, 100, 900, 160), settable = true)
        val named = RawNode("SeekBar", desc = "Lamp", value = "50%", bounds = listOf(0, 200, 900, 260), settable = true)
        val progress = RawNode("ProgressBar", desc = "Loading", value = "10%", bounds = listOf(0, 300, 900, 360))
        val row = RawNode("LinearLayout", clickable = true, bounds = listOf(0, 0, 1000, 400), children = listOf(
            RawNode("TextView", text = "Light", bounds = listOf(0, 0, 900, 60)), bar, named, progress))
        val view = checkNotNull(ScreenReader.summarizeWindow(listOf(RawWindow("app", "lab", "", row, true, listOf(0, 0, 1000, 2000), id = 1)), 1000, 2000, emptyMap(), { it }).first).view
        val sliders = view.items.filter { it.settable }
        assertEquals(listOf("" to "30%", "Lamp" to "50%"), sliders.map { it.text to it.value })
        for (item in sliders) assertTrue(ScreenJson.item(item).contains("\"set\":true"))
        assertTrue(view.items.filter { !it.settable }.none { ScreenJson.item(it).contains("\"set\"") })
    }

    /** The value of a slider is a tap on that control for every check, so nothing about it can be weaker. */
    @Test fun aSliderThatCommitsMeetsTheChecksOfATap() {
        for (label in listOf("Slide to pay", "Slide to confirm", "Pay 12 credits", "Slide to call", "Delete everything", "Lamp")) {
            val view = page(slider(1, label).copy(tappable = true))
            val set = Act.Tap(1, level = "100%")
            assertEquals(label, AgentGate.looksFinal(view, Act.Tap(1)), AgentGate.looksFinal(view, set))
            for (effect in Effect.entries) assertEquals(label, AgentGate.classify(view, emptyList(), Decision(Act.Tap(1), "Working", effect)),
                AgentGate.classify(view, emptyList(), Decision(set, "Working", effect)))
            assertEquals(label, AgentGate.finalAction(view, emptyList(), Decision(Act.Tap(1), "Working", Effect.COMMIT)),
                AgentGate.finalAction(view, emptyList(), Decision(set, "Working", Effect.COMMIT)))
            assertFalse(AgentGate.early(view, emptyList(), Decision(set, "Working", Effect.NONE)))
        }
        val pay = page(slider(1, "Slide to pay"))
        assertTrue(AgentGate.looksFinal(pay, Act.Tap(1, level = "100%")))
        assertTrue(AgentGate.classify(pay, emptyList(), Decision(Act.Tap(1, level = "100%"), "Working", Effect.COMMIT)) is AgentGate.Check.Review)
        // What the phone does not treat as a navigation step can end no request quietly.
        assertFalse(AgentWire.navigation(Act.Tap(1, level = "100%")))
    }

    @Test fun onlyASliderTakesAValue() {
        fun check(item: ScreenItem) = AgentGate.classify(page(item), emptyList(), Decision(Act.Tap(1, level = "40%"), "Working", Effect.CHANGE))
        assertEquals(AgentGate.Check.Allow, check(slider(1, "Lamp")))
        assertEquals(AgentGate.Check.Retry(SliderLevel.NOT_OFFERED), check(slider(1, "Lamp", settable = false)))
        assertEquals(AgentGate.Check.Retry(SliderLevel.NOT_OFFERED), check(ScreenItem(1, "button", "Save", tappable = true)))
        assertEquals(AgentGate.Check.HandOver(AgentGate.HANDOVER), check(slider(1, "Lamp", secret = true)))
    }

    // ---- In the loop.

    private fun json(label: String, text: String, effect: String = "CHANGE") =
        """{"note":"Setting it","effect":"$effect","act":{"op":"Type","target":{"label":"$label","role":"icon","others":[]},"text":"$text","submit":false}}"""
    private val open = """{"note":"Opening","effect":"NONE","act":{"op":"OpenApp","text":"Lab Light"}}"""
    private fun finish(text: String, evidence: String) =
        """{"note":"Done","effect":"NONE","act":{"op":"Finish","text":"$text","evidence":"$evidence","announce":true}}"""
    private fun answer(vararg steps: String) = """{"steps":[${steps.joinToString(",")}],"notes":""}"""

    /** [follows]: where the app lets its slider stand after being asked for a value. */
    private inner class Lab(val label: String, val follows: (String) -> String) : Hands {
        var screen = "Home"
        var value = "80%"
        var id = 0L
        val acts = mutableListOf<Act>()
        override fun apps() = listOf("Lab Light")
        override fun observe() = ScreenView("lab", screen, if (screen == "Home") listOf(ScreenItem(1, "text", "Home", area = listOf(0, 0, 1000, 80)))
            else listOf(slider(1, label, value)), image = "PIXELS-$screen$value".toByteArray(), id = ++id, window = screen)
        override fun perform(act: Act, view: ScreenView): Done {
            acts += act
            if (act is Act.OpenApp) { screen = act.name; return Done.Changed(observe()) }
            val asked = checkNotNull((act as Act.Tap).level)
            val before = value
            value = follows(asked)
            return if (value == asked) Done.Changed(observe(), SliderLevel.stands(value)) else Done.Refused(SliderLevel.missed(value, value != before))
        }
    }
    private class Planner(vararg val answers: String) : Brain {
        override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
        val histories = mutableListOf<List<Turn>>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            histories += history
            return LineWire.decode(answers[histories.lastIndex], view)
        }
    }
    private fun run(planner: Brain, lab: Hands) = AgentLoop(planner, lab, AccessWindow.agent({ 0L }) { true }).start("Set the lamp to 40 percent", "run")

    @Test fun oneAnswerOpensThePageSetsTheSliderAndEnds() {
        val lab = Lab("Lamp") { it }
        val planner = Planner(answer(open, json("Lamp", "40%"), finish("The lamp is at 40%.", "40%")))
        val result = run(planner, lab)
        assertEquals(AgentState.FINISH to "The lamp is at 40%.", result.state to result.summary)
        assertEquals(1, planner.histories.size)
        assertEquals(listOf(Act.OpenApp("Lab Light"), Act.Tap(1, level = "40%")), lab.acts)
    }

    @Test fun anAppThatDoesNotFollowIsNeverReportedAsSet() {
        for ((stands, told) in listOf("80%" to "did not follow", "50%" to "went to 50%")) {
            val lab = Lab("Lamp") { stands }
            // The ending names a text that is there in any case. It may still not be said.
            val planner = Planner(answer(open, json("Lamp", "40%"), finish("The lamp is at 40%.", "Lamp")),
                """{"steps":[{"note":"Stopping","effect":"NONE","act":{"op":"GiveUp","text":"The lamp stays where it is."}}],"notes":""}""")
            val result = run(planner, lab)
            assertNotEquals("The lamp is at 40%.", result.summary)
            val heard = planner.histories[1].last().result
            assertTrue(heard, told in heard && stands in heard && "Nothing was done" !in heard && "Try another control" !in heard)
        }
    }

    @Test fun thePlannerHearsWhereItStands() {
        val lab = Lab("Lamp") { it }.apply { screen = "Lab Light" }
        val planner = Planner(answer(json("Lamp", "40%")), answer(finish("The lamp is at 40%.", "40%")))
        assertEquals(AgentState.FINISH, run(planner, lab).state)
        assertEquals(SliderLevel.stands("40%"), planner.histories[1].last().result)
    }

    /** As for a button that looks final: on a page the planner has not seen it does not run, whatever the step was called. */
    @Test fun aSliderThatLooksFinalIsNotSetOnAPageStillToCome() {
        val lab = Lab("Slide to pay") { it }
        val planner = Planner(answer(open, json("Slide to pay", "100%", "NONE")),
            """{"steps":[{"note":"Stopping","effect":"NONE","act":{"op":"GiveUp","text":"Not paid."}}],"notes":""}""")
        run(planner, lab)
        assertEquals(listOf<Act>(Act.OpenApp("Lab Light")), lab.acts)
        assertTrue(planner.histories[1].last().result, "looks final" in planner.histories[1].last().result)
    }
}
