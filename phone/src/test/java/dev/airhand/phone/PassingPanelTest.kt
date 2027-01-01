package dev.airhand.phone

import android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
import android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
import dev.airhand.phone.LiveScreen.Companion.Shape
import org.junit.Assert.*
import org.junit.Test

/** A volume key during a task: the app under the panel stays the screen. Shapes as recorded, all content invented. */
class PassingPanelTest {
    /** One window as Android lists it. [input] is the input focus, [active] only the last window touched or announced. */
    private class Win(val type: Int, val app: String, val bounds: List<Int>, val root: RawNode?, val id: Int,
                      val input: Boolean = false, val active: Boolean = input, val title: String = "")

    /** The same steps as [LiveScreen.read], from the window list to what the planner is given. */
    private fun raw(list: List<Win>, w: Int, h: Int): List<RawWindow> {
        val plan = LiveScreen.classify(list.map { Shape(it.type, it.bounds, it.root != null, it.app, it.input || it.active) }, w, h, "dev.airhand.phone")
        return list.mapIndexed { i, x ->
            val (kind, focused) = plan[i]
            val passing = kind == "dialog" && PassingPanel.passing(x.type == TYPE_SYSTEM, x.input, x.bounds, x.root, w, h)
            val root = if (kind == "app" || kind == "dialog") x.root else RawNode("window")
            RawWindow(kind, x.app, x.title, root, focused && !passing, x.bounds, id = x.id, passing = passing)
        }
    }
    private fun look(vararg list: Win, w: Int = 1080, h: Int = 2520): ScreenView {
        val (summary, why) = ScreenReader.summarizeWindow(raw(list.toList(), w, h), w, h, emptyMap(), { it })
        return checkNotNull(summary) { "No view: $why" }.view
    }

    private fun box(vararg b: Int) = b.toList()
    private fun button(label: String, b: List<Int>) = RawNode("Button", text = label, clickable = true, bounds = b)
    private fun icon(name: String, b: List<Int>) = RawNode("ImageButton", desc = name, clickable = true, bounds = b)
    private fun root(b: List<Int>, vararg inside: RawNode) = RawNode("FrameLayout", bounds = b, children = inside.toList())

    private val whole = box(0, 0, 1080, 2520)
    private val add = button("Add to list", box(60, 1500, 600, 1620))
    private val under = button("Details", box(860, 700, 1060, 800))
    private fun shop(vararg more: RawNode) = Win(TYPE_APPLICATION, "shop", whole, root(whole, add, under, *more), 3, input = true)
    // A tall handle at the right edge, never the input focus, "Expand" alone at first.
    private val side = box(843, 603, 1080, 1362)
    private val expand = icon("Expand", box(900, 620, 1020, 740))
    private val mute = icon("Mute media volume", box(900, 1230, 1020, 1350))
    private fun samsung(vararg inside: RawNode = arrayOf(expand, mute), active: Boolean = false) =
        Win(TYPE_SYSTEM, "com.android.systemui", side, root(side, *inside), 9, active = active)
    private val strip = Win(TYPE_SYSTEM, "com.android.systemui", box(0, 900, 200, 1500), root(box(0, 900, 200, 1500), icon("Tools", box(10, 910, 190, 1100))), 8)

    private fun assertAppStays(plain: ScreenView, now: ScreenView) {
        assertEquals(plain.app, now.app)
        assertEquals(plain.appName, now.appName)
        assertEquals(plain.window, now.window)
        assertFalse(now.dialog)
        // Every control of the app keeps its number, place and label, so a planned step still fits.
        assertEquals(plain.items, ScreenReader.page(now).items)
        for (item in plain.items) assertEquals(item, ScreenReader.match(item, now))
    }

    @Test fun theOwnersPanelLeavesTheAppTheScreenHoweverAndroidListsIt() {
        val plain = look(shop())
        for (now in listOf(look(samsung(), shop()), look(samsung(expand), shop()), look(samsung(active = true), shop()),
            look(samsung(), strip, shop()), look(strip, samsung(active = true), shop()))) {
            assertAppStays(plain, now)
            assertTrue(now.items.any { it.passing && it.text == "Expand" })
            assertTrue(now.panels.isNotEmpty())
        }
    }

    @Test fun theLabsPanelLeavesTheAppTheScreen() {
        val page = box(0, 0, 2208, 1840)
        val app = Win(TYPE_APPLICATION, "com.android.settings", page, root(page, button("Display", box(0, 600, 2208, 800))), 3, input = true)
        val at = box(2029, 434, 2187, 1391)
        // The tree reaches past the window, and the slider is a control without words.
        val panel = Win(TYPE_SYSTEM, "com.android.systemui", at, root(box(1746, 0, 2208, 1840),
            icon("Ring, tap to change ringer mode", box(2045, 450, 2171, 576)),
            RawNode("SeekBar", desc = "Media", value = "40%", bounds = box(2039, 587, 2176, 1254)),
            icon("Sound settings", box(2045, 1265, 2171, 1391))), 6)
        assertAppStays(look(app, w = 2208, h = 1840), look(panel, app, w = 2208, h = 1840))
    }

    @Test fun thePanelItselfCanStillBeUsed() {
        val now = look(samsung(), shop())
        val item = now.items.single { it.text == "Mute media volume" }
        assertTrue(item.tappable && item.overlay && item.passing)
        assertEquals(now.items.size, now.items.map { it.ref }.distinct().size)
        // A touch by position on the panel the planner saw is meant for it. When it has closed, the app is not hit instead.
        val touch = Act.TapAt(890, 380)
        assertNull(PassingPanel.spot(touch, now, now))
        assertTrue(ScreenReader.sameUnder(now, now, touch.x, touch.y))
        assertFalse(ScreenReader.sameUnder(now, look(shop()), touch.x, touch.y))
    }

    @Test fun aTargetUnderThePanelWaitsOrUsesTheControlsOwnAction() {
        val plain = look(shop())
        val now = look(samsung(), shop())
        val hidden = plain.items.single { it.text == "Details" }
        assertTrue(PassingPanel.covers(now, PassingPanel.centre(hidden.area)))
        // Its own action needs no finger. A touch by position or a long press waits.
        assertNull(PassingPanel.spot(Act.Tap(hidden.ref), plain, now))
        val touch = Act.TapAt(890, 298)
        assertTrue(PassingPanel.covers(now, checkNotNull(PassingPanel.spot(touch, plain, now))))
        assertFalse(ScreenReader.sameUnder(plain, now, touch.x, touch.y))
        assertTrue(ScreenReader.sameUnder(plain, look(shop()), touch.x, touch.y))
        assertTrue(PassingPanel.covers(now, checkNotNull(PassingPanel.spot(Act.LongPress(hidden.ref), plain, now))))
        // Android no longer lists a control that lies wholly under the panel: wait for it as well.
        val without = look(samsung(), Win(TYPE_APPLICATION, "shop", whole, root(whole, add), 3, input = true))
        assertTrue(PassingPanel.covers(without, checkNotNull(PassingPanel.spot(Act.Tap(hidden.ref), plain, without))))
        // Beside the panel nothing waits, also on an empty part of the page.
        val open = plain.items.single { it.text == "Add to list" }
        assertFalse(PassingPanel.covers(now, open.area))
        assertTrue(ScreenReader.sameUnder(plain, now, 300, 620) && ScreenReader.sameUnder(now, plain, 300, 620))
        assertTrue(ScreenReader.sameUnder(plain, now, 300, 100) && ScreenReader.sameUnder(now, plain, 300, 100))
    }

    @Test fun theWaitEndsWhenThePanelClosesWhenTimeIsUpAndOnStop() {
        val plain = look(shop()); val now = look(samsung(), shop())
        val spot = listOf(890, 298, 890, 298)
        var clock = 0L
        fun wait(closes: Long, stops: Long = Long.MAX_VALUE, read: Boolean = true) = PassingPanel.await(now, { PassingPanel.covers(it, spot) },
            { if (!read) null else if (clock >= closes) plain else now }, { clock < stops }, { clock }, { clock += it })
        assertSame(plain, wait(1_500)); assertTrue(clock in 1_500..1_700)
        clock = 0; assertNull(wait(Long.MAX_VALUE)); assertTrue(clock in PassingPanel.WAIT..PassingPanel.WAIT + 200)
        clock = 0; assertNull(wait(1_500, stops = 300)); assertTrue(clock <= 400)
        clock = 0; assertNull(wait(1_500, read = false))
        clock = 0; assertSame(now, PassingPanel.await(now, { false }, { null }, { true }, { clock }, { clock += it })); assertEquals(0L, clock)
    }

    @Test fun aSwipeNeverStartsOnThePanel() {
        val panel = listOf(300, 0, 700, 2000)
        val stroke = checkNotNull(Scrolling.stroke(listOf(0, 0, 1000, 2000), listOf(0, 0, 1000, 2000), Direction.DOWN, 60,
            safe = listOf(40, 120, 960, 1840)) { x, y -> x in panel[0]..panel[2] && y in panel[1]..panel[3] })
        assertFalse(stroke[0] in 300..700)
    }

    private fun assertInFront(front: Win, text: String, app: String = front.app) {
        val now = look(front, shop())
        assertTrue(now.panels.isEmpty() && now.items.none { it.passing })
        assertTrue(text, now.foreign)
        assertNotEquals(look(shop()).window, now.window)
        assertTrue(now.items.any { it.text.contains(text) })
        if (now.app != "shop") assertEquals(app, now.app)
    }

    @Test fun whateverAsksOrTakesTheInputIsStillInFront() {
        val mid = box(100, 900, 980, 1500)
        val ask = arrayOf(RawNode("TextView", text = "Allow access to contacts?", bounds = box(140, 940, 940, 1100)),
            button("Allow", box(140, 1300, 500, 1440)), button("Deny", box(560, 1300, 940, 1440)))
        // A permission question is an application window. The system's own dialog takes the input focus.
        assertInFront(Win(TYPE_APPLICATION, "permissions", mid, root(mid, *ask), 20, input = true), "Allow")
        assertInFront(Win(TYPE_SYSTEM, "com.android.systemui", mid, root(mid, *ask), 21, input = true), "Allow")
        // The same dialog without the focus still asks, as does an incoming call shown over the app.
        assertInFront(Win(TYPE_SYSTEM, "com.android.systemui", mid, root(mid, *ask), 22), "Allow")
        val top = box(40, 110, 1040, 400)
        assertInFront(Win(TYPE_SYSTEM, "com.android.systemui", top, root(top, RawNode("TextView", text = "Alex is calling", bounds = box(60, 130, 900, 200)),
            icon("Answer", box(60, 250, 300, 380)), icon("Decline", box(400, 250, 700, 380))), 23), "Alex")
        // Icons alone, but the window waits for input.
        assertInFront(Win(TYPE_SYSTEM, "com.android.systemui", side, root(side, expand, mute), 24, input = true), "Expand")
    }

    @Test fun theShadeThePowerMenuAndTheLockScreenAreStillThePage() {
        for ((title, focus) in listOf("Shade" to true, "Power off" to true, "Unlock" to true, "Shade" to false)) {
            val front = Win(TYPE_SYSTEM, "com.android.systemui", whole, root(whole, icon(title, box(400, 1200, 700, 1400))), 30, input = focus)
            val now = look(front, shop())
            assertEquals("com.android.systemui", now.app)
            assertEquals(listOf(title), now.items.map { it.text })
            // The volume panel over it changes nothing about that.
            val both = look(samsung(), front, shop())
            assertEquals(now.window, both.window)
            assertEquals(now.items, ScreenReader.page(both).items)
            assertTrue(both.foreign)
        }
    }

    @Test fun aPasswordOrAnUnreadPartIsNeverPassing() {
        val secret = RawNode("EditText", editable = true, password = true, bounds = box(860, 800, 1060, 900))
        for (part in listOf(secret, RawNode("View", unread = true, bounds = side), RawNode("EditText", desc = "Search", editable = true, bounds = side))) {
            val raw = raw(listOf(samsung(expand, part), shop()), 1080, 2520)
            assertTrue(raw.none { it.passing })
            if (part === secret) assertTrue(Blackout.of(raw).secret)
        }
        // A window without any content, or with nothing to see, is unknown.
        assertFalse(PassingPanel.passing(true, false, side, null, 1080, 2520))
        assertFalse(PassingPanel.passing(true, false, side, root(side), 1080, 2520))
        // An app's own small window, and one that covers a third of the screen.
        assertFalse(PassingPanel.passing(false, false, side, root(side, expand), 1080, 2520))
        assertFalse(PassingPanel.passing(true, false, box(0, 0, 1080, 840), root(side, expand), 1080, 2520))
    }

    @Test fun aQuestionUnderThePanelIsStillTheQuestion() {
        val mid = box(100, 900, 980, 1500)
        val ask = Win(TYPE_APPLICATION, "permissions", mid, root(mid, button("Allow", box(140, 1300, 500, 1440))), 20, input = true)
        val behind = Win(TYPE_APPLICATION, "shop", whole, root(whole, add), 3)
        val now = look(samsung(), ask, behind)
        assertEquals("permissions", now.app)
        assertTrue(now.dialog && now.foreign)
        assertEquals(listOf("Allow"), ScreenReader.page(now).items.map { it.text })
    }

    /** At first the panel was then taken for the app in front, and so was a handle over a page of this app. */
    @Test fun withNothingReadableUnderItThePanelIsStillNotTheScreen() {
        val closed = Win(TYPE_APPLICATION, "", whole, null, 3, input = true)
        assertEquals(null to Private.NO_APP, ScreenReader.summarizeWindow(raw(listOf(samsung(), closed), 1080, 2520), 1080, 2520, emptyMap(), { it }))
    }

    @Test fun aReviewedFinalActionDoesNotGoOutWithThePanelOverTheApp() {
        val plain = look(shop()); val now = look(samsung(), shop())
        assertFalse(plain.foreign)
        assertTrue(now.foreign)
        assertTrue(Hands.sameApproval(plain, look(shop())))
        assertFalse(Hands.sameApproval(plain, now))
        assertFalse(Hands.sameApproval(now, plain))
        assertFalse(Hands.sameApproval(now, now))
        // An announced control is never exchanged for one on the panel.
        val like = look(samsung(icon("Send", box(900, 620, 1020, 740))), shop())
        assertNull(Hands.locate(ScreenItem(1, "button", "Send", tappable = true, area = listOf(800, 300, 900, 400)), plain, like))
    }

    // ---- A handle at the edge of the screen that is always there, in a window of the home screen's own app.

    private val edge = box(1000, 528, 1080, 918)
    private fun handle(vararg inside: RawNode = arrayOf(icon("Open side tools", edge)), at: List<Int> = edge, input: Boolean = false, active: Boolean = false) =
        Win(TYPE_SYSTEM, "home", at, root(at, *inside), 7, input = input, active = active)
    private val home = Win(TYPE_APPLICATION, "home", whole, root(whole, icon("Clock", box(60, 1900, 300, 2140))), 2, input = true)
    private fun ScreenView.pictured() = copy(frame = FrameStamp(1, intArrayOf(1)))
    private fun read(vararg list: Win): PhoneHands.Look {
        val raw = raw(list.toList(), 1080, 2520)
        return PhoneHands.Look(checkNotNull(ScreenReader.summarizeWindow(raw, 1080, 2520, emptyMap(), { it }).first), emptyMap(), raw)
    }
    private fun direct(view: ScreenView) = listOf(Reflexes.settled("Open Clock", view.pictured(), listOf("Clock")),
        Reflexes.navigationOnly("Go back", view.pictured(), listOf("Clock")),
        Reflexes.navigationOnly("Go to the home screen", view.pictured(), listOf("Clock"))).map { it?.act }

    @Test fun anAlwaysPresentHandleLeavesDirectRequestsDirect() {
        for (page in listOf(home, shop())) for (now in listOf(look(page), look(handle(), page), look(handle(active = true), page), look(samsung(), handle(), page)))
            assertEquals(page.app, listOf(Act.OpenApp("Clock"), Act.Back, Act.Home), direct(now))
    }

    @Test fun anOpenedAppIsConfirmedUnderAHandle() {
        val check = LaunchCheck("shop", "shop")
        for (now in listOf(read(shop()), read(handle(), shop()), read(samsung(), handle(), shop()))) assertEquals(emptyList<String>(), check.miss(now))
        // The app that was asked for is not there, or something is over it.
        assertTrue(check.miss(read(handle(), home)).containsAll(listOf("app", "focus_app")))
        // Its window cannot be read yet, so there is no page at all, and not the handle for one.
        val closed = Win(TYPE_APPLICATION, "shop", whole, null, 3, input = true)
        assertNull(ScreenReader.summarizeWindow(raw(listOf(handle(), closed), 1080, 2520), 1080, 2520, emptyMap(), { it }).first)
        assertTrue(check.miss(null).isNotEmpty())
        val mid = box(100, 900, 980, 1500)
        val ask = root(mid, button("Allow", box(140, 1300, 500, 1440)))
        for (front in listOf(Win(TYPE_APPLICATION, "permissions", mid, ask, 20, input = true), Win(TYPE_SYSTEM, "com.android.systemui", mid, ask, 21)))
            assertTrue(check.miss(read(handle(), front, shop())).contains("foreign"))
    }

    @Test fun aWindowThatIsMoreThanAHandleIsStillInFront() {
        val large = box(0, 0, 1080, 1000)
        for ((what, front) in mapOf("input" to handle(input = true), "words" to handle(button("Reply", edge)),
            "field" to handle(RawNode("EditText", desc = "Search", editable = true, bounds = edge)),
            "password" to handle(RawNode("EditText", editable = true, password = true, bounds = edge)),
            "unread" to handle(RawNode("View", unread = true, bounds = edge)), "large" to handle(icon("Tools", large), at = large))) {
            assertEquals("$what: only home, which throws nothing away", listOf(null, null, Act.Home), direct(look(front, shop())))
            assertTrue(what, LaunchCheck("shop", "shop").miss(read(front, shop())).isNotEmpty())
            assertFalse(what, Playback.hidden(look(front, shop())))
        }
    }

    @Test fun finalActionsStayAsStrictUnderAHandle() {
        val now = look(handle(), shop())
        assertTrue(now.foreign)
        for ((a, b) in listOf(look(shop()) to now, now to look(shop()), now to now)) assertFalse(Hands.sameApproval(a, b))
        // Enter in a search box is only free of a warning in the app's own window with nothing over it.
        val search = RawNode("EditText", id = "search", hint = "Search shop", editable = true, bounds = box(60, 200, 800, 320))
        fun enter(view: ScreenView) = AgentGate.classify(view, emptyList(), Decision(Act.Type(view.items.single { it.editable }.ref, "lamp", submit = true), "Searching"))
        assertEquals(enter(look(shop(search)).copy(foreign = true)), enter(look(handle(), shop(search))))
    }

    @Test fun playbackWorksUnderAHandle() {
        val play = RawNode("Button", id = "play_pause_button", desc = "Play", clickable = true, bounds = box(400, 1000, 640, 1200))
        val now = look(handle(), shop(play))
        assertTrue(Playback.hidden(look(handle(), shop())))
        assertEquals(Act.Tap(now.items.single { it.text == "Play" }.ref, playbackPause = false), Playback.step("Play the video", now, false)?.act)
        // A panel's own button is never taken for the app's player.
        assertNull(Playback.step("Play the video", look(handle(play), shop()), false))
    }

    @Test fun aRepeatedMoveIsKnownUnderAPanelAndThePanelIsNoNewContent() {
        fun list(vararg rows: String) = shop(RawNode("RecyclerView", scrollable = true, bounds = box(0, 200, 1080, 1400), children =
            rows.mapIndexed { i, text -> RawNode("TextView", text = text, bounds = box(40, 220 + 100 * i, 800, 300 + 100 * i)) }))
        val before = list("Lamp", "Chair", "Table"); val after = list("Chair", "Table", "Shelf")
        val move = Act.Scroll(null, Direction.DOWN)
        for (over in listOf(emptyArray(), arrayOf(handle()))) {
            val moves = LastMove()
            moves.made(move, look(*over, before), look(*over, after), listOf("Scroll down"), "one", false, false)
            for (now in listOf(look(*over, after), look(samsung(), *over, after))) assertEquals(move, moves.on(now))
            assertNull(moves.on(look(handle(input = true), after)))
            assertTrue(LastMove.whole(move, look(*over, before), look(samsung(), *over, after)))
            assertFalse("Only the panel is new", LastMove.whole(move, look(*over, before), look(samsung(), *over, before)))
        }
    }

    @Test fun aLongPressWaitsOnlyForThePlaceTheFingerTouches() {
        val row = button("Blue lamp", box(0, 600, 1080, 760))
        val now = look(handle(), shop(row))
        val wide = now.items.single { it.text == "Blue lamp" }
        assertTrue(PassingPanel.covers(now, wide.area))
        assertFalse(PassingPanel.covers(now, checkNotNull(PassingPanel.spot(Act.LongPress(wide.ref), now, now))))
        val small = button("More", box(1010, 700, 1070, 780))
        val hidden = look(handle(), shop(small))
        assertTrue(PassingPanel.covers(hidden, checkNotNull(PassingPanel.spot(Act.LongPress(hidden.items.single { it.text == "More" }.ref), hidden, hidden))))
    }

    /** A thin handle over the end of a wide field cannot be why the field is gone. */
    @Test fun aHandleHidesOnlyWhatLiesWhollyUnderIt() {
        val field = RawNode("EditText", id = "search", hint = "Search notes", editable = true, bounds = box(0, 600, 1080, 760))
        val small = icon("More", box(1010, 700, 1070, 780))
        val planned = look(handle(), shop(field, small))
        val opening = look(handle(), shop())
        val wide = Act.Type(planned.items.single { it.editable }.ref, "lamp", submit = false)
        val covered = Act.Tap(planned.items.single { it.text == "More" }.ref)
        assertTrue(PassingPanel.covers(opening, planned.items.single { it.editable }.area))
        assertNull(PassingPanel.spot(wide, planned, opening))
        assertTrue(PassingPanel.missing(wide, planned, opening))
        assertTrue(PassingPanel.covers(opening, checkNotNull(PassingPanel.spot(covered, planned, opening))))
        // Back again, or never gone: nothing to wait for.
        for (now in listOf(planned, look(shop(field, small)))) for (act in listOf(wide, covered)) {
            assertNull(PassingPanel.spot(act, planned, now))
            assertFalse(PassingPanel.missing(act, planned, now))
        }
        // A volume panel over all of a control beside the handle: only the panel has to close.
        val under = look(handle(), samsung(), Win(TYPE_APPLICATION, "shop", whole, root(whole, add), 3, input = true))
        val before = look(handle(), shop())
        val spot = checkNotNull(PassingPanel.spot(Act.Tap(before.items.single { it.text == "Details" }.ref), before, under))
        assertTrue(PassingPanel.covers(under, spot))
        assertFalse(PassingPanel.covers(look(handle(), Win(TYPE_APPLICATION, "shop", whole, root(whole, add), 3, input = true)), spot))
    }

    @Test fun onlyAControlThatIsGoneFromTheSamePageIsLookedForAgain() {
        val field = RawNode("EditText", id = "search", hint = "Search notes", editable = true, bounds = box(0, 600, 1080, 760))
        val planned = look(shop(field))
        val act = Act.Type(planned.items.single { it.editable }.ref, "lamp", submit = false)
        val gone = look(shop())
        assertTrue(PassingPanel.missing(act, planned, gone))
        assertFalse(PassingPanel.missing(act, planned, look(home)))
        assertFalse(PassingPanel.missing(act, planned, gone.copy(window = "other")))
        assertFalse(PassingPanel.missing(act, planned, gone.copy(dialog = true)))
        // Another field in its place: the control changed, so the planner looks at it.
        assertFalse(PassingPanel.missing(act, planned, look(shop(RawNode("EditText", id = "other", hint = "Search shops", editable = true, bounds = box(0, 600, 1080, 760))))))
        for (other in listOf(Act.TapAt(500, 270), Act.Back, Act.Scroll(null, Direction.DOWN))) assertFalse(PassingPanel.missing(other, planned, gone))
        var clock = 0L
        fun wait(back: Long) = PassingPanel.await(gone, { PassingPanel.missing(act, planned, it) }, { if (clock >= back) planned else gone },
            { true }, { clock }, { clock += it }, PassingPanel.LATE)
        assertSame(planned, wait(600)); assertTrue(clock in 600..800)
        clock = 0; assertNull(wait(Long.MAX_VALUE)); assertTrue(clock in PassingPanel.LATE..PassingPanel.LATE + 200)
    }

    @Test fun onlyTheAppsOwnControlsArePointedAt() {
        val now = look(handle(), shop())
        for (item in now.items) assertEquals(item.text, item.passing, Pointing.problem(item, now) != null)
    }
}
