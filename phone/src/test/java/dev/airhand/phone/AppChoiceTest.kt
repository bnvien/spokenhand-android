package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class AppChoiceTest {
    private val clock = "com.sec.android.app.clockpackage"
    private val names = listOf("Clock (Google)", "Clock (Samsung)")
    private val permit = AccessWindow.agent({ 10L }) { true }
    private class Device(var page: ScreenView, val installed: List<String>) : Hands {
        val operations = mutableListOf<Act>()
        override fun apps() = installed
        override fun observe() = page
        override fun perform(act: Act, view: ScreenView): Done {
            operations += act
            if (act is Act.OpenApp) page = ScreenView("clock", act.name, emptyList())
            return Done.Changed(page)
        }
    }
    private val home = ScreenView("launcher", "Home", emptyList())

    @Test fun sameLabelAndActivitySuffixNeverSilentlyLoseAnIcon() {
        val entries = listOf(clock, "com.google.android.deskclock").map { AppNames.Entry("Clock", it, "$it.Main") }
        val apps = AppNames.names(entries) { "Clock" }
        assertEquals(names.toSet(), apps.keys)
        assertEquals(clock, apps.getValue("Clock (Samsung)").packageName)
        assertNull(AppNames.match("Clock", names))
        assertEquals("Clock (Google)", AppNames.match("Google Clock", names))
        val other = listOf("a.app", "b.app").map { AppNames.Entry("Mail", it, "$it.Main") }
        assertEquals(other.toSet(), AppNames.names(other) { "Mail" }.values.toSet())
    }

    @Test fun plannerChoosesBetweenMessagesApps() {
        val apps = listOf("Messages (Samsung)", "Messages (Google)")
        val phone = Device(home, apps)
        val goal = "In Messages draft hi to Pat"
        val step = Decision(Act.OpenApp(apps.first()), "Opening")
        val executor = AgentExecutor(phone, permit)
        executor.execute(goal, home, apps, step, listOf(goal))
        assertEquals(listOf(step.act), phone.operations)
    }

    @Test fun ambiguousNamesSkipShortcutsButAllowThePlannerChoice() {
        val phone = Device(home.copy(items = listOf(ScreenItem(1, "button", "Clock", tappable = true))), names)
        assertNull(Reflexes.decide("Open Clock", phone.page, names))
        assertNull(AppNames.match("the Clock app", names))
        assertEquals(Act.OpenApp(names.last()), Reflexes.launch("Open Samsung Clock", names)?.act)
        assertNull(AppNames.choice("Clock", names, listOf("Google Clock or Samsung Clock"))?.selected)
        assertNull(AppNames.choice("Clock", names, listOf("Open Google Clock", "No, the other one"))?.selected)
        assertNull(AppNames.choice("Clock", names, listOf("Open Clock", "Do not open Google Clock"))?.selected)
        assertNull(AppNames.choice("Clock", names, listOf("Text Sam I like Samsung Clock"))?.selected)
        val executor = AgentExecutor(phone, permit)
        executor.execute("Open Clock", phone.page, names, Decision(Act.Tap(1), "Opening"), listOf("Open Clock"))
        assertEquals(listOf(Act.Tap(1)), phone.operations)
    }

    /** A short name can pick a launcher when only one app matches. */
    @Test fun aPartOfANameOpensTheOneAppThatFits() {
        val apps = listOf("Folio Notes", "Samsung Notes", "Clock (Google)", "Clock (Samsung)", "Camera", "Maps", "Maps Go")
        fun opened(name: String) = (AppNames.chosen(Act.OpenApp(name), apps, listOf("Open it")) as Act.OpenApp).name
        assertEquals("Folio Notes", opened("Folio"))
        assertEquals("Folio Notes", opened("Google Folio"))
        assertEquals("its own name first", "Maps", opened("Maps"))
        for (open in listOf("Notes", "Clock", "Cam", "Photos", "Google")) assertEquals("two fit, or none", open, opened(open))
        val phone = Device(home, apps); AgentExecutor(phone, permit).execute("Open Folio", phone.page, apps, Decision(Act.OpenApp("Folio"), "Opening"), listOf("Open Folio"))
        assertEquals(listOf(Act.OpenApp("Folio Notes")), phone.operations)
    }
}
