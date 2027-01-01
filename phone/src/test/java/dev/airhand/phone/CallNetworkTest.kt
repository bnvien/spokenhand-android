package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A call whose network goes away ends in about a second, and goes on when another one carries it. */
class CallNetworkTest {
    private var time = 0L
    private val jobs = mutableListOf<Pair<Long, () -> Unit>>()
    private var pair = "wifi"
    private var count = 10L
    private var lostAt: Long? = null
    private val hurried = mutableListOf<Boolean>()
    private val network = CallNetwork({ ms, work -> jobs += time + ms to work }, { it(mapOf(pair to count)) }, { hurried += it }, { if (lostAt == null) lostAt = time })
    private fun run(ms: Long) {
        val end = time + ms
        while (true) {
            val next = jobs.filter { it.first <= end }.minByOrNull { it.first } ?: break
            jobs -= next
            time = next.first
            next.second()
        }
        time = end
    }

    @Test fun nothingLeftEndsTheCallWithinASecond() {
        network.available("wifi")
        run(5_000)
        network.gone("wifi")
        run(5_000)
        assertTrue("$lostAt", lostAt!! in 5_001L..6_000L)
    }

    @Test fun anotherNetworkThatCarriesTheCallKeepsIt() {
        network.available("wifi"); network.available("mobile")
        network.gone("wifi")
        run(1_500)
        pair = "mobile"; count = 1
        run(1_000)
        count++
        run(10_000)
        assertNull(lostAt)
        assertEquals(listOf(true, false), hurried)
    }

    @Test fun aNetworkThatComesJustAfterCountsToo() {
        network.available("wifi")
        network.gone("wifi")
        run(400)
        network.available("mobile")
        run(1_000)
        count++
        run(10_000)
        assertNull(lostAt)
    }

    @Test fun anotherNetworkThatCarriesNothingEndsItInThreeSeconds() {
        network.available("wifi"); network.available("mobile")
        network.gone("wifi")
        run(10_000)
        assertTrue("$lostAt", lostAt!! in 2_800L..3_200L)
    }

    /** The library may first try another path of the network that went. Its old count is no sign of life. */
    @Test fun aSecondDeadPathDoesNotCount() {
        network.available("wifi"); network.available("mobile")
        network.gone("wifi")
        run(1_500)
        pair = "wifi, second"; count = 50
        run(10_000)
        assertTrue("$lostAt", lostAt!! in 2_800L..3_200L)
    }

    @Test fun losingANetworkTheCallDoesNotUseChangesNothing() {
        network.available("wifi"); network.available("mobile")
        network.gone("mobile")
        repeat(20) { count++; run(500) }
        assertNull(lostAt)
    }

    // The look asked for by the first dropout ended the call within a moment of the second.
    @Test fun eachDropoutHasItsOwnTimeToComeBack() {
        val dropout = Dropout({ ms, work -> jobs += time + ms to work }) { if (lostAt == null) lostAt = time }
        dropout.state(down = true)
        run(1_000)
        dropout.state(down = false)
        run(2_600)
        dropout.state(down = true)
        run(1_000)
        assertNull(lostAt)
        dropout.state(down = false)
        run(20_000)
        assertNull(lostAt)
        dropout.state(down = true)
        run(20_000)
        assertEquals(24_600 + Dropout.BACK_MS, lostAt)
    }
}
