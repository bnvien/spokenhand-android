package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Why a call could not start or ended shows under the icon, not in a toast Android hides. */
class IconMessageTest {
    private var now = 1_000L
    private var unlocked = true
    private var refused = false
    private var shown: String? = null
    private var tap: () -> Unit = {}
    private val toasts = mutableListOf<String>()
    private var fits = 0
    private val waiting = mutableListOf<Pair<Long, Runnable>>()
    private val message = IconMessage(object : IconMessage.Screen {
        override fun show(words: String, tapped: () -> Unit): Boolean {
            if (refused) return false
            shown = words
            tap = tapped
            return true
        }
        override fun fit() { fits++ }
        override fun remove() { shown = null }
        override fun toast(words: String) { toasts += words }
    }, { unlocked }, { now }, later = { ms, step -> waiting += now + ms to step }, cancel = { step -> waiting.removeAll { it.second === step } })

    private fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            val next = waiting.filter { it.first <= end }.minByOrNull { it.first } ?: break
            waiting -= next
            now = next.first
            next.second.run()
        }
        now = end
    }

    @Test fun staysAboutSixSecondsThenGoes() {
        message.say("Add your OpenAI key in Setup.")
        pass(5_900)
        assertEquals("Add your OpenAI key in Setup.", shown)
        assertTrue(fits > 0)
        pass(200)
        assertNull(shown)
        assertFalse(message.showing)
        assertTrue(waiting.isEmpty())
    }

    @Test fun aLongTextStaysLonger() {
        val long = "Couldn’t connect to GPT Live. Check your connection, key and model access."
        assertTrue(IconMessage.time(long) > IconMessage.LEAST_MS)
        message.say(long)
        pass(6_300)
        assertEquals(long, shown)
        pass(IconMessage.time(long) - 6_300)
        assertNull(shown)
    }

    @Test fun goesAtATap() {
        message.say("Gone")
        tap()
        assertNull(shown)
        assertTrue(waiting.isEmpty())
    }

    @Test fun goesWhenThePhoneLocksAndNeverShowsLocked() {
        message.say("Gone")
        unlocked = false
        pass(IconMessage.LOOK_MS)
        assertNull(shown)
        unlocked = true
        pass(10_000)
        assertNull(shown)
        unlocked = false
        message.say("Locked")
        assertNull(shown)
        assertTrue(toasts.isEmpty())
    }

    @Test fun aNewMessageReplacesTheOldAndItsTime() {
        message.say("One")
        pass(5_000)
        message.say("Two")
        pass(5_000)
        assertEquals("Two", shown)
        pass(1_100)
        assertNull(shown)
    }

    @Test fun aToastOnlyWhenThereIsNoOverlay() {
        message.say("One")
        assertTrue(toasts.isEmpty())
        refused = true
        message.say("Two")
        assertEquals(listOf("Two"), toasts)
        assertNull(shown)
        assertFalse(message.showing)
    }

    @Test fun standsWhereTheCaptionsBeginBelowTheIcon() {
        val cover = Box(21, 150, 1059, 2050)
        val orb = Box(453, 150, 627, 324)
        val spot = LivePlacement.underIcon(cover, orb, 1046, 174, 37, 600, 120)
        assertEquals(Box(240, 361, 840, 481), spot)
        // The hidden icon keeps no place. The words stand where it would be.
        assertEquals(spot, LivePlacement.underIcon(cover, null, 1046, 174, 37, 600, 120))
    }

    private fun source(name: String) = AppSource.text(name)

    @Test fun everyMessageOutsideSetupTakesThisPath() {
        assertEquals(Allowed.TOASTS, AppSource.where("Toast.makeText"))
        val service = source("PhoneService")
        assertTrue("tell(note)" in service.substringAfter("private fun sessionFailed(").substringBefore("private val sessionListener"))
        assertTrue("tell(ScreenChange.NOTE)" in service.substringAfter("private fun checkScreen()").substringBefore("override fun onServiceConnected"))
        assertTrue("alert = phone::tell," in source("VoiceSession"))
    }

    @Test fun aNewCallAndTheScreenGoingOffClearIt() {
        val service = source("PhoneService")
        val start = service.substringAfter("internal fun startSession()").substringBefore("live.show()")
        assertTrue(start.indexOf("message.clear()") > start.indexOf("session != null || !screenAvailable()) return"))
        assertTrue("message.clear()" in service.substringAfter("display = DisplayGuard(this) {").substringBefore("screenSize = displaySize()"))
        assertTrue("message.clear()" in service.substringAfter("override fun onDestroy()").substringBefore("super.onDestroy()"))
    }

    @Test fun neverOverAFinalTapOnItsWay() {
        val tell = source("PhoneService").substringAfter("internal fun tell(").substringBefore("override fun onServiceConnected")
        assertTrue(tell.indexOf("open.finalGate.active -> handler.postDelayed") in 0 until tell.indexOf("open.tell(words)"))
    }
}
