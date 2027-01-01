package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class LaunchCheckTest {
    private val target = LaunchCheck("Player", "example.player")
    private val page = ScreenView("example.player", "Player", emptyList(), window = "example.player#4")
    private fun window(pkg: String = page.app, id: Int = 4, focused: Boolean = true) =
        RawWindow("app", pkg, "", RawNode("root"), focused, id = id)
    private fun look(view: ScreenView = page, windows: List<RawWindow> = listOf(window())) =
        PhoneHands.Look(Summary(view, emptyList()), emptyMap(), windows)
    private var time = 0L
    private var reads = 0
    private fun waitFor(current: () -> Boolean = { true }, read: () -> PhoneHands.Look?) =
        target.await(0L, { time }, { time += it }, current) { reads++; read() }

    @Test fun staleHomeThenMissingWindowThenFocusInTheSameBudget() {
        val home = look(page.copy(app = "home", appName = "Home"), listOf(window("home")))
        val player = look()
        val result = waitFor { when {
            time < 160 -> home
            time < 224 -> null
            else -> player
        } }
        assertSame(player, result)
        assertEquals(240L, time)
        assertEquals(4, reads)
    }

    @Test fun firstMatchingReadEndsTheWait() {
        assertNotNull(waitFor { look() })
        assertEquals(TaskFrames.AFTER_INPUT, time)
        assertEquals(1, reads)
    }

    @Test fun noFocusWrongPackageAmbiguousOrCoveredNeverCount() {
        for (stale in listOf(look(page.copy(app = "other")), look(page.copy(appName = "Other")),
            look(page.copy(foreign = true)), look(page.copy(unreadable = true)),
            look(windows = listOf(window(focused = false))), look(windows = listOf(window(id = 8))),
            look(windows = listOf(window("other"))), look(windows = listOf(window(), window("other"))))) {
            time = 0
            assertNull(waitFor { stale })
            assertTrue(time in LaunchCheck.LIMIT..LaunchCheck.LIMIT + 100)
        }
    }

    @Test fun theHomeScreenCountsOnlyInFrontWithItsPageRead() {
        val home = page.copy(app = "example.home", appName = "Home", window = "example.home#4")
        val own = listOf(window("example.home"))
        assertEquals(emptyList<String>(), LaunchCheck.home(look(home, own), "example.home"))
        assertTrue("Another home app", "app" in LaunchCheck.home(look(home, own), "example.other"))
        assertTrue("No default: Android's chooser", "app" in LaunchCheck.home(look(home, own), "android"))
        for (bad in listOf(home.copy(dialog = true), home.copy(foreign = true), home.copy(unreadable = true), home.copy(window = "example.home#9")))
            assertEquals(1, LaunchCheck.home(look(bad, own), "example.home").size)
        assertTrue("The app before it still has the focus", "focus_app" in LaunchCheck.home(look(home, listOf(window("example.home", focused = false), window())), "example.home"))
        assertEquals(listOf("no_focus"), LaunchCheck.home(look(home, emptyList()), "example.home"))
    }

    @Test fun stopOrRevocationDuringAReadWinsEvenIfItMatches() {
        assertNull(waitFor({ reads == 0 }) { look() })
        assertEquals(1, reads)
        time = 0
        assertNull(waitFor({ reads < 2 }) { look(page.copy(app = "home")) })
        assertEquals(2, reads)
        assertTrue(time < TaskFrames.WAIT_LIMIT)
    }

    // An app needed more than 0.75 s, and was reported as failed while it opened.
    @Test fun aSlowAppIsWaitedForAndToldAsSoonAsItIsThere() {
        val home = look(page.copy(app = "home", appName = "Home"), listOf(window("home")))
        for (arrives in listOf(900L, 2_400L, 6_000L)) {
            time = 0
            assertNotNull(waitFor { if (time < arrives) home else look() })
            assertTrue("$arrives $time", time in arrives..arrives + 100)
        }
    }

    @Test fun theLastLookDecidesNotTheClock() {
        // A single slow read passes the limit, and the app is in front in it.
        assertNotNull(waitFor { time += LaunchCheck.LIMIT; look() })
        assertEquals(1, reads)
    }

    // ---- Seen on the phone: the app had the focus after 0.25 s, and no read of its windows matched.

    private val missed = mutableListOf<String>()
    private fun withEvent(at: Long = 90, app: String = page.app, since: Long = 0, read: () -> PhoneHands.Look?): Pair<LaunchCheck, PhoneHands.Look?> {
        time = 0; reads = 0; missed.clear()
        val check = LaunchCheck("Player", "example.player", since) { (app to at).takeIf { time >= at } }
        return check to check.await(0L, { time }, { time += it }, { true }, missed::add) { reads++; read() }
    }

    @Test fun focusFirstAndTheTreeLater() {
        val noTree = look(windows = listOf(RawWindow("app", page.app, "", null, true, id = 4)))
        val (check, found) = withEvent { if (time < 700) noTree else look() }
        assertNotNull(found)
        assertFalse(check.inFront)
        assertTrue("$time", time in 700..740)
        assertEquals(setOf("no_root"), missed.toSet())
    }

    @Test fun theSplashWindowAboveTheAppIsWaitedOut() {
        val splash = RawWindow("dialog", "", "", null, false, id = 3)
        val both = look(page.copy(foreign = true), listOf(splash, window()))
        val (check, found) = withEvent { if (time < 353) both else look() }
        assertNotNull(found)
        assertFalse(check.inFront)
        assertEquals(setOf("foreign"), missed.toSet())
        // Both marked as focused, and never the app alone: Android's own event ends it.
        val (never, none) = withEvent { look(windows = listOf(window(id = 3), window())) }
        assertNull(none)
        assertTrue(never.inFront)
        assertEquals(setOf("two_focus"), missed.toSet())
    }

    @Test fun ourOwnWindowAboveCostsNoEightSeconds() {
        // Airhand's icon is no app window. Where a window above cannot be told, the page stays "foreign".
        assertNotNull(withEvent { look(windows = listOf(RawWindow("overlay", "dev.airhand.phone", "", RawNode("root"), false, id = 9), window())) }.second)
        for (page in listOf(look(page.copy(foreign = true)), look(page.copy(unreadable = true)), look(windows = listOf(window(focused = false))),
            look(windows = listOf(window(id = 8))), null)) {
            val (check, found) = withEvent { page }
            assertNull(found)
            assertTrue(check.inFront)
            assertTrue("$time", time in 90 + LaunchCheck.SETTLED..90 + LaunchCheck.SETTLED + 100)
        }
        assertEquals(setOf("no_page"), missed.toSet())
    }

    @Test fun anEventAloneNeverBeatsAnotherAppOrAnOldOne() {
        val other = look(page.copy(app = "home", appName = "Home"), listOf(window("home")))
        assertFalse("Another app has the focus", withEvent { other }.first.inFront)
        assertEquals(LaunchCheck.LIMIT, time)
        assertFalse("Another app was told", withEvent(app = "home") { look(page.copy(foreign = true)) }.first.inFront)
        assertFalse("From before the launch", withEvent(at = 90, since = 100) { look(page.copy(foreign = true)) }.first.inFront)
        assertFalse(LaunchCheck("Player", "example.player").told(look(page.copy(foreign = true)), 99_999))
    }

    /** The owner's request comes while the app is still on its way. The wait ends without it, but the app was opened. */
    @Test fun aLaunchWhoseWordsEndedBeforeTheFocusStillCounts() {
        assertNull(waitFor(current = { time < 100 }) { null })
        assertTrue("$time", time < 200)
        val unseen = Done.Refused(LaunchCheck.UNCONFIRMED)
        assertTrue(LaunchCheck.cutShort(unseen, current = false))
        assertFalse("It never came in the whole time", LaunchCheck.cutShort(unseen, current = true))
        for (never in listOf(null, Done.Refused("Android did not accept that action."), Done.Refused(Hands.CHANGED, untouched = true)))
            assertFalse(LaunchCheck.cutShort(never, current = false))
    }

    @Test fun reasonsAreFixedWords() {
        val names = setOf("app", "name", "foreign", "unreadable", "no_focus", "two_focus", "focus_app", "no_root", "window_id", "no_page")
        for (seen in listOf(null, look(page.copy(app = "secret app", appName = "Secret page", foreign = true, unreadable = true), listOf(window("secret app"))),
            look(windows = emptyList()), look(windows = listOf(window(), window("secret app", 9))))) assertTrue(names.containsAll(target.miss(seen)))
        assertEquals(emptyList<String>(), target.miss(look()))
        assertEquals("dialog", LaunchCheck.home(look(page.copy(dialog = true)), page.app).single())
    }
}
