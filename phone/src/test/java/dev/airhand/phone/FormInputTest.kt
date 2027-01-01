package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only verified Clock controls qualify; anything that reaches a person, deletes, pays, posts or calls
 * stays a final action. Clock screens are recorded from the signed-out lab (Airhand_Lab, Google Clock). */
class FormInputTest {
    private fun read(name: String) =
        ScreenJson.readView(checkNotNull(javaClass.getResourceAsStream("/screens/$name.view.json")).bufferedReader().readText())
    private val apps = listOf("Clock", "Calendar", "Messages", "Settings")
    private fun check(view: ScreenView, ref: Int, owner: String, effect: Effect = Effect.NONE) =
        AgentGate.classify(view, apps, Decision(Act.Tap(ref), "x", effect))
    private fun ref(view: ScreenView, text: String) = view.items.single { it.text == text }.ref
    private val alarm = "Set an alarm for 6:30 AM."
    private val timer = "Set a 5-minute timer."

    @Test fun openingTheAlarmFormIsOrdinary() {
        val alarms = read("clock-alarms")
        assertEquals(AgentGate.Check.Allow, check(alarms, ref(alarms, "Add alarm"), alarm))
    }

    private fun clock(vararg extra: ScreenItem, shown: String = "00h 00m 00s") = ScreenView("com.google.android.deskclock", "Clock",
        listOf(ScreenItem(1, "text", "Timers", id = "action_bar_title", area = listOf(28, 62, 110, 108)),
            ScreenItem(2, "text", shown, id = "timer_setup_time", area = listOf(60, 450, 380, 520))) +
            keypad() + extra.toList())

    // Synthetic lookalike with an unlabelled delete key.
    private fun keypad(deleteLabel: String = "") = listOf(
        "1" to listOf(420, 330, 500, 410), "2" to listOf(540, 330, 620, 410), "3" to listOf(660, 330, 740, 410),
        "4" to listOf(420, 430, 500, 510), "5" to listOf(540, 430, 620, 510), "6" to listOf(660, 430, 740, 510),
        "7" to listOf(420, 530, 500, 610), "8" to listOf(540, 530, 620, 610), "9" to listOf(660, 530, 740, 610),
        "00" to listOf(420, 640, 500, 720), "0" to listOf(540, 640, 620, 720)
    ).mapIndexed { i, (d, area) -> ScreenItem(10 + i, "button", d, tappable = true, id = "timer_setup_digit_$d", area = area) } +
        ScreenItem(30, "button", deleteLabel, hint = if (deleteLabel.isEmpty()) "Delete" else "", tappable = true,
            id = "timer_setup_delete", area = listOf(660, 640, 740, 720))
}
