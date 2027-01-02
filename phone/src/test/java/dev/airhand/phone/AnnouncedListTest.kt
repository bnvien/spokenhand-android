package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Synthetic tree, through the same summary as Android. The check that the screen did not change between the
 * announcement and the tap was removed: the tap finds its control like any other tap. */
class AnnouncedListTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val name = "Alex Example"
    private val number = "202-555-0111"
    private val box = listOf(0, 0, 1000, 1000)
    private val step = Decision(Act.Tap(6), "Call", Effect.COMMIT, kind = AgentGate.Kind.CALL, recipient = name)

    private fun list(keyboard: Boolean = true, notice: Boolean = false, dialog: Boolean = false,
                     extra: Boolean = false, count: Int = 1, shift: Int = 0, insert: Boolean = false,
                     other: String = "Alexandra", secondary: String = "", person: String = name,
                     digits: String = number, secondButton: Boolean = false, samePerson: Boolean = false,
                     call: Boolean = true): ScreenView {
        fun row(y: Int, text: String) = RawNode("View", text = text, clickable = true,
            bounds = listOf(5, y, 990, y + 40))
        fun button(x: Int, y: Int, text: String) = RawNode("Button", text = text, clickable = true,
            bounds = listOf(x, y, x + 210, y + 40))
        val first = RawNode("View", bounds = listOf(5, 160 + shift, 990, 320 + shift), children = buildList {
            add(row(160 + shift, "$person · $digits$secondary"))
            add(row(210 + shift, "Mobile $digits View more Button"))
            if (call) add(button(20, 270 + shift, "Call, Button"))
            add(button(260, 270 + shift, "Message, Button"))
            add(button(500, 270 + shift, "Meet video call, Button"))
            add(button(740, 270 + shift, "Details, Button"))
        })
        val second = RawNode("View", bounds = listOf(5, 650, 990, 850), children = buildList {
            add(row(650, if (samePerson) "$person · $digits" else "$other · 202-555-0122"))
            if (secondButton) add(button(20, 715, "Call, Button"))
        })
        val results = RawNode("RecyclerView", scrollable = true, bounds = box, children = buildList {
            add(button(30, 10, "Navigate up"))
            if (insert) add(row(55, "Another row"))
            add(row(100, "Favorites · $count found · Collapse Button"))
            add(first)
            add(row(590, "Contacts · $count found · Collapse Button"))
            add(second)
            if (extra) add(row(855, "Another result"))
        })
        val windows = buildList {
            if (keyboard) add(RawWindow("keyboard", "keyboard", "", null, bounds = listOf(0, 900, 1000, 1000)))
            if (notice) add(RawWindow("overlay", "own", "", row(20, "Notice"), bounds = box, id = 8))
            if (dialog) add(RawWindow("dialog", "example", "", row(20, "Dialog"), bounds = box, id = 9))
            add(RawWindow("app", "example", "Example", results, true, box, id = 7))
        }
        return ScreenReader.summarize(windows, 1000, 1000, { "Example" }).first!!.view
    }

    private inner class Phone(val before: ScreenView, val after: ScreenView) : Hands {
        var clock = 0L
        var spokenAt = -1L
        var screen = before
        val calls = mutableListOf<Act>()
        val words = mutableListOf<String>()
        val marks = mutableListOf<String>()
        override val spokenFinal = SpokenFinal(ReadbackWindow(), { clock }, { clock += it }, { true }, { text, _, valid ->
            words += text
            screen = after
            clock += 900
            spokenAt = clock
            valid()
        }, timing = { marks += it })
        override fun apps() = listOf(before.appName)
        override fun observe() = screen
        override fun perform(act: Act, view: ScreenView): Done {
            assertSame(after, view)
            assertTrue(clock - spokenAt >= 1500)
            calls += act
            return Done.Changed(view)
        }
        val executor = AgentExecutor(this, AccessWindow.agent({ 0L }) { true })
        fun call(): Done {
            val goal = "Call $name"
            return executor.execute(goal, before, apps(), step, listOf(goal))
        }
    }

    @Test fun everyChangeTheOldCheckLookedAtStillGetsOneTapAfterTheWindow() {
        val view = list()
        assertEquals(11, view.items.size)
        assertEquals(4, view.items.single { it.ref == 6 }.within)
        val active = Pane(view.app, view.appName, "top", true, box)
        val changes = mapOf(
            "keyboard" to list(keyboard = false),
            "second section" to list(extra = true),
            "counters" to list(count = 2),
            "moved card" to list(shift = 100),
            "expanded entry moves 230 thousandths" to list(shift = 230),
            "full-screen reflow with renumbered refs" to list(keyboard = false, shift = 230, insert = true, extra = true, count = 2),
            "refs and parent" to list(insert = true),
            "other rows" to list(other = "Alexander"),
            "recipient row secondary text" to list(secondary = " · Online"),
            "partial" to view.copy(partial = true),
            "other cut" to view.copy(cut = setOf(11)),
            "overlay" to list(notice = true),
            "identifiers" to view.copy(identifiers = true),
            "active pane" to view.copy(panes = listOf(active)),
            "combined" to list(keyboard = false, shift = 230, notice = true, extra = true, count = 2, insert = true, other = "Another",
                secondButton = true, secondary = " · Online").copy(partial = true, identifiers = true)
        )
        for ((change, fresh) in changes) with(Phone(view, fresh)) {
            val result = call()
            assertTrue("$change $marks $result", result is Done.Changed)
            assertEquals(change, listOf(Act.Tap(fresh.items.first { it.text == "Call, Button" && it.within != null &&
                fresh.items.single { row -> row.ref == it.within }.text.startsWith(name) }.ref)), calls)
            assertEquals(listOf("Calling $name."), words)
            assertEquals("outcome=acted", marks.last())
        }
    }

    @Test fun twoIdenticalButtonsInDifferentRowsTapTheOriginalRowsEvenWhenTheOtherHasItsOldSpotAndRef() {
        val view = list()
        val changed = list(secondButton = true, shift = 230, insert = true)
        val other = changed.items.single { it.text == "Call, Button" && changed.items.single { r -> r.ref == it.within }.text.startsWith("Alexandra") }
        val mine = changed.items.single { it.text == "Call, Button" && it !== other }
        val fresh = changed.copy(items = changed.items.map {
            when (it.ref) {
                other.ref -> it.copy(ref = 6, area = view.items.single { old -> old.ref == 6 }.area)
                6 -> it.copy(ref = other.ref)
                else -> it
            }
        })
        val expected = if (mine.ref == 6) other.ref else mine.ref
        with(Phone(view, fresh)) {
            assertTrue(call() is Done.Changed)
            assertEquals(listOf(Act.Tap(expected)), calls)
            assertEquals("outcome=acted", marks.last())
        }
    }

    @Test fun identicalRowsFallBackToTheButtonNearestTheOriginalPosition() {
        val view = list()
        val fresh = list(secondButton = true, samePerson = true)
        val nearest = fresh.items.filter { it.text == "Call, Button" }.minBy { it.area[1] }
        with(Phone(view, fresh)) {
            assertTrue(call() is Done.Changed)
            assertEquals(listOf(Act.Tap(nearest.ref)), calls)
        }
    }

    @Test fun aGoneControlIsTargetMissingWithNoTap() {
        val view = list()
        for (fresh in listOf(list(call = false), list(call = false, shift = 230, insert = true))) with(Phone(view, fresh)) {
            val result = call()
            assertEquals(Hands.MISSING, (result as Done.Refused).reason)
            assertTrue(result.untouched)
            assertTrue(calls.isEmpty())
            assertEquals("outcome=target_missing", marks.last())
            // The loop keeps it as declined: the planner decides, and the same tap on the same screen is not announced again.
            assertTrue(executor.declined)
            assertFalse(executor.attempted)
        }
    }

    @Test fun theAnnouncementNamesTheSelectedRowNotThePlannerField() {
        val view = list()
        assertEquals("Calling $name.", SpokenFinal.words(AgentGate.finalAction(view, emptyList(), step)!!,
            view, step.copy(recipient = "Someone else")))
    }
}
