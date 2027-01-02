package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class TapDispatchTest {
    private val row = ScreenItem(1, "row", "Private target", tappable = true, area = listOf(10, 200, 990, 400))
    private val other = ScreenItem(2, "text", "Outside", area = listOf(0, 700, 1000, 800))
    private val page = ScreenView("lab.list", "List", listOf(row, other), window = "a")
    private val opened = page.copy(items = listOf(other))
    private val elsewhere = page.copy(items = listOf(row, other.copy(text = "Updated")))

    private inner class FakeNode {
        var clicks = 0
        var touches = 0
        var reads = 0
        val logs = mutableListOf<String>()
        fun run(before: ScreenView = page, act: Act.Tap = Act.Tap(1), final: Boolean = false,
                accepted: Boolean = true, clickable: Boolean = true, first: ScreenView = before,
                still: ScreenView? = first, after: ScreenView = opened): Done =
            TapDispatch.run(act, before, before.items.first(), final, clickable,
                click = { clicks++; accepted }, touch = { touches++; true },
                observe = { ok ->
                    if (!ok) Done.Refused("Refused") else {
                        reads++
                        val view = if (touches == 0) first else after
                        if (ScreenReader.signature(before) == ScreenReader.signature(view))
                            Done.Unchanged(view) else Done.Changed(view)
                    }
                }, recheck = { still }, log = { logs += it })
    }

    @Test fun reviewTapCannotFollowAnOrdinaryFieldIntoAPasswordField() {
        val bounds = listOf(0, 0, 1000, 1000)
        fun shown(password: Boolean): ScreenView {
            val field = RawNode("EditText", id = if (password) "password" else "account",
                editable = true, clickable = true, password = password, bounds = listOf(50, 400, 950, 510))
            val window = RawWindow("app", "fixture.access", "Access", field, true, bounds, id = 7)
            return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { it }).first).view
        }
        val before = shown(false)
        val fresh = shown(true)
        val step = Decision(Act.Tap(1), "Select field")
        check(AgentGate.classify(before, emptyList(), step) == AgentGate.Check.Allow)
        check(AgentGate.classify(fresh, emptyList(), step) is AgentGate.Check.HandOver)
        check(before.window == fresh.window && before.dialog == fresh.dialog)
        val target = ScreenReader.shifted(before.items.single(), fresh) ?: return
        check(target == fresh.items.single() && target.secret)
        FakeNode().apply {
            run(before = fresh, first = fresh)
            assertEquals("A fresh password field received input", 0, clicks + touches)
        }
    }

    @Test fun acceptedIgnoredClickGetsOneTouchAndTheLastObservation() {
        for (target in listOf(opened, page)) FakeNode().apply {
            val result = run(after = target)
            assertEquals(if (target == opened) Done.Changed(opened) else Done.Unchanged(page), result)
            assertEquals(1, clicks)
            assertEquals(1, touches)
            assertEquals(2, reads)
            assertEquals(listOf("Tap method=click+touch fallback=unchanged_click accepted=true"), logs)
        }
    }

    @Test fun changedOrInvalidatedPageNeverGetsAnotherTouch() {
        FakeNode().apply {
            assertEquals(Done.Changed(opened), run(first = opened))
            assertEquals(0, touches)
            assertEquals(listOf("Tap method=click fallback=none accepted=true"), logs)
        }
        for (now in listOf(null, opened, page.copy(window = "b"), page.copy(secret = true),
                page.copy(items = listOf(row.copy(enabled = false), other)))) FakeNode().apply {
            run(still = now)
            assertEquals(0, touches)
        }
    }

    @Test fun finalAndPlaybackClicksCannotFallBackEvenWhenRefused() {
        for (accepted in listOf(true, false)) {
            FakeNode().apply {
                run(final = true, accepted = accepted)
                assertEquals(1, clicks)
                assertEquals(0, touches)
            }
            FakeNode().apply {
                run(act = Act.Tap(1, playbackPause = true), accepted = accepted)
                assertEquals(0, touches)
            }
        }
    }

    @Test fun aSettingsRowWithAClearCentreCanUseTheSameFallback() {
        for (accepted in listOf(true, false)) {
            for (item in listOf(row.copy(checked = false), row.copy(text = "General management"))) FakeNode().apply {
                run(page.copy(app = "com.android.settings", items = listOf(item)), accepted = accepted)
                assertEquals(1, touches)
            }
        }
    }

    @Test fun onlyTheIntendedClickCanReachARowWithAnotherButtonAtItsCentre() {
        for (area in listOf(row.area, listOf(400, 250, 600, 350))) {
            val child = other.copy(role = "button", text = "Mở ảnh", area = area, tappable = true)
            for (accepted in listOf(true, false)) for (clickable in listOf(true, false)) FakeNode().apply {
                run(page.copy(items = listOf(row, child)), accepted = accepted, clickable = clickable)
                assertEquals(if (clickable) 1 else 0, clicks)
                assertEquals(0, touches)
            }
        }
    }

    @Test fun doubleTapIsOneGestureWithoutAnAccessibilityClickOrRetry() {
        FakeNode().apply {
            run(act = Act.Tap(1, double = true), after = page)
            assertEquals(0, clicks)
            assertEquals(1, touches)
            assertEquals(listOf("Tap method=double_touch fallback=none accepted=true"), logs)
        }
    }

    @Test fun refusedOrUnavailableClickUsesTouchJustOnce() {
        for (clickable in listOf(true, false)) FakeNode().apply {
            assertEquals(Done.Changed(opened), run(accepted = false, clickable = clickable))
            assertEquals(if (clickable) 1 else 0, clicks)
            assertEquals(1, touches)
            assertEquals(1, reads)
            assertTrue(logs.single().contains(if (clickable) "fallback=refused_click" else "fallback=none"))
        }
    }

    @Test fun plannerHearsAboutTheTargetEvenWhenAnotherLabelChanges() {
        fun note(done: Done): String {
            val hands = object : Hands {
                override fun observe() = page
                override fun apps() = listOf("List")
                override fun perform(act: Act, view: ScreenView) = done
            }
            var note = ""
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                                  permit: AccessWindow, run: String): Decision {
                    if (history.isEmpty()) return Decision(Act.Tap(1), "Open row")
                    note = history.last().result
                    return Decision(Act.Ask("Which next?"), "Clarify")
                }
            }
            val loop = AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true })
            assertEquals(AgentState.ASK, loop.start("Inspect the first result then ask", "test").state)
            return note
        }
        assertTrue(note(Done.Unchanged(elsewhere)).contains("No visible change at the target"))
        assertTrue(note(Done.Changed(elsewhere)).contains("No visible change at the target"))
        assertTrue(note(Done.Changed(opened)).contains("Screen changed"))
        assertTrue(TapDispatch.changedNear(1, page, page.copy(items = listOf(row.copy(selected = true), other))))
        assertTrue(TapDispatch.changedNear(1, page, page.copy(dialog = true)))
        assertTrue(TapDispatch.changedNear(1, page, page.copy(keyboard = true)))
    }
}
