package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A lookup whose connection was lost is asked once more on the network that is there then. */
class NextNetworkTest {
    private var open = true
    private var time = 0L
    private val task = AccessWindow.agent({ time }) { open }
    private val permit = task.child()
    private var watching = 0
    private val asked = mutableListOf<Boolean>()
    private val lost = Blocked("The internet connection failed.", FeedbackKind.NETWORK, lost = true)

    /** [says]: what Android reports, each after so many milliseconds, "+" for a network that is there and "-" for one that went. */
    private fun network(vararg says: Pair<Long, String>, settle: Long = 60, wait: Long = 400) = NextNetwork(settle, wait) { up, gone ->
        watching++
        val teller = thread(isDaemon = true) {
            var at = 0L
            try { for ((ms, what) in says) { Thread.sleep(ms - at); at = ms; if (what[0] == '+') up(what.drop(1)) else gone(what.drop(1)) } }
            catch (_: InterruptedException) { }
        };
        { watching--; teller.interrupt() }
    }
    private fun ask(network: NextNetwork, ready: () -> Boolean = { true }, first: () -> String = { throw lost }, second: () -> String = { "new" }) =
        SecondTry.ask(permit, network, {}, ready) { again -> asked += again; if (again) second() else first() }
    private fun failure(work: () -> Unit) = checkNotNull(runCatching(work).exceptionOrNull())

    @Test fun theSameQuestionGoesOnceMoreOverTheNextNetwork() {
        assertEquals("new", ask(network(0L to "+wifi", 10L to "-wifi", 150L to "+mobile")))
        assertEquals(listOf(false, true), asked)
        assertEquals(0, watching)
        // Nothing is left bound to the permit.
        permit.bind {}
    }

    @Test fun aNetworkThatIsAboutToGoDoesNotCount() {
        val began = System.nanoTime()
        assertTrue(network(0L to "+wifi", 30L to "-wifi", 200L to "+mobile").await(permit))
        assertTrue((System.nanoTime() - began) / 1_000_000 >= 190)
        // One that stays does, after the short moment: only the connection broke, or a VPN hides the change.
        assertTrue(network(0L to "+wifi").await(permit))
        assertTrue(network(0L to "+wifi", 0L to "+mobile", 20L to "-wifi").await(permit))
    }

    @Test fun withoutANetworkItEndsAsBefore() {
        assertSame(lost, failure { ask(network(0L to "+wifi", 20L to "-wifi")) })
        assertSame(lost, failure { ask(network()) })
        assertSame(lost, failure { ask(NextNetwork(10, 20) { _, _ -> throw SecurityException() }) })
        assertSame(lost, failure { ask(network(0L to "+wifi"), ready = { false }) })
        assertTrue(asked.none { it })
        assertEquals(0, watching)
    }

    @Test fun onlyALostConnectionIsAskedAgainAndOnlyOnce() {
        for (other in listOf(Blocked("Refused", FeedbackKind.SETUP), Blocked("Limit", FeedbackKind.LIMIT), Blocked(ResponseStream.OVERLOAD, retryable = true),
            Blocked("OpenAI timed out.", FeedbackKind.NETWORK, timedOut = true)))
            assertSame(other, failure { ask(network(0L to "+wifi"), first = { throw other }) })
        assertTrue(asked.none { it })
        asked.clear()
        val later = Blocked("The internet connection failed.", FeedbackKind.NETWORK, lost = true)
        assertSame(later, failure { ask(network(0L to "+wifi"), second = { throw later }) })
        assertEquals(listOf(false, true), asked)
    }

    @Test fun stopHangUpAndANewRequestEndTheWaitAtOnce() {
        for (close in listOf(permit::close)) {
            thread { Thread.sleep(50); close() }
            val began = System.nanoTime()
            assertSame(lost, failure { ask(network(wait = 5_000)) })
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 1_000)
        }
        assertEquals(listOf(false), asked)
        assertEquals(0, watching)
        // Closed before the wait, or locked during it: no second question either.
        assertFalse(network(0L to "+wifi").await(permit))
        val other = task.child()
        assertSame(lost, failure { SecondTry.ask(other, network(0L to "+wifi"), { open = false }, { true }) { if (it) fail("Asked"); throw lost } })
    }

    @Test fun aSecondTryRenewsTheWholeTaskButNeverRevivesIt() {
        time = 70_000
        assertTrue(permit.renewTask())
        time = 180_000
        assertTrue(permit.active() && task.active())
        assertTrue(permit.renewTask())
        open = false
        assertFalse(permit.renewTask())
        open = true
        assertFalse(task.active())
    }

    @Test fun aStreamThatEndsEarlyIsALostConnection() {
        val cut = "data: {\"type\":\"response.created\"}\n\n".byteInputStream()
        assertTrue((failure { ResponseStream.read(cut) {} } as Blocked).lost)
        val refused = "data: {\"type\":\"error\",\"error\":{\"code\":\"server_error\"}}\n\n".byteInputStream()
        assertFalse((failure { ResponseStream.read(refused) {} } as Blocked).lost)
    }

    @Test fun theSecondTryHasATimeOfItsOwn() {
        // Research gets its full time again, the quick search what is left of its own.
        assertEquals(ResearchSettings.deepResearcher.timeoutMs, ResearchSettings.deepResearcher.againMs)
        assertEquals(0L, ResearchSettings.lightResearcher.againMs)
        assertTrue(ResearchSettings.deepResearcher.againMs < AccessWindow.LIFETIME)
        // Without a word from the search in between, the wait alone must not look like a stuck task.
        assertTrue(NextNetwork.WAIT_MS < STUCK_MS)
    }

    @Test fun itsSocketsNeverMatchAnEarlierConnection() {
        val shared = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
        assertNotEquals(OwnSockets(shared), OwnSockets(shared))
        assertNotEquals(shared, OwnSockets(shared))
    }
}
