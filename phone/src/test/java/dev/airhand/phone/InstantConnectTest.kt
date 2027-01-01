package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** The line prepared before Start: when there is one, what throws it away, and every way back to today's start. */
class InstantConnectTest {
    private var now = 100_000L
    private val due = mutableListOf<Pair<Long, () -> Unit>>()
    private fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            val next = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
            due -= next
            now = next.first
            next.second()
        }
        now = end
    }

    private inner class Line(private val name: String) : HeldLine {
        override var camera: CallCamera? = null
        var asked: String? = null
        var answer: ((Long?, Boolean) -> Unit)? = null
        var gone: () -> Unit = {}
        var closed = false
        var connected: String? = null
        lateinit var receive: (String) -> Unit
        lateinit var failed: (String) -> Unit
        var hear: (ShortArray) -> Unit = {}
        val sent = mutableListOf<String>()
        override fun prepare(first: String, gone: () -> Unit, done: (Long?, Boolean) -> Unit) {
            asked = first; this.gone = gone; answer = done
            if (holds != null) done(holds, false)
        }
        override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) { connected = first; this.receive = receive; this.failed = failed }
        override fun hear(sound: (ShortArray) -> Unit) { hear = sound }
        override fun microphone(samples: ShortArray) = true.also { sent += "sound" }
        override fun send(text: String) { sent += text }
        override fun finish() { sent += "finish" }
        override fun close() { closed = true }
        override fun toString() = name
    }

    private var holds: Long? = HOURS
    private var opening = "opening"
    private var allowed = true
    private var network: Any? = "wifi"
    private val lines = mutableListOf<Line>()
    private val counted = mutableListOf<String>()
    private fun instant() = InstantConnect({ Line("held${lines.size}").also { lines += it } }, { opening }, { allowed }, { network },
        { ms, job -> due += now + ms to job }, { now }, { counted += it.name })

    @Test fun oneLineIsPreparedAndUsedOnce() {
        val instant = instant()
        assertNull(instant.take("opening"))
        instant.look()
        pass(5_000)
        assertEquals("opening", lines.single().asked)
        pass(60_000)
        val taken = checkNotNull(instant.take("opening"))
        assertSame(lines.single(), taken.line)
        assertFalse(lines.single().closed)
        assertNull("Never twice", instant.take("opening"))
        pass(3 * HOURS)
        assertEquals("Nothing is prepared while the call runs", 1, lines.size)
        instant.look()
        pass(5_000)
        assertEquals(2, lines.size)
        assertEquals(listOf("PREPARED", "USED", "PREPARED"), counted)
    }

    @Test fun unlockingAgainPreparesNothingWhileOneIsValid() {
        val instant = instant()
        repeat(40) { instant.look(); pass(60_000) }
        assertEquals(1, lines.size)
        pass(HOURS)
        assertEquals("Renewed ten minutes before its end", listOf("PREPARED", "EXPIRED", "PREPARED"), counted)
        assertTrue(lines.first().closed)
        assertNotNull(instant.take("opening"))
    }

    @Test fun nothingIsPreparedOnALockedPhoneWithoutANetworkOrAKey() {
        val instant = instant()
        allowed = false
        instant.look(); pass(5_000)
        allowed = true; network = null
        instant.look(); pass(5_000)
        assertTrue(lines.isEmpty())
        network = "wifi"
        instant.look(); pass(5_000)
        assertEquals(1, lines.size)
    }

    @Test fun aLineThatIsTooOldIsNotUsed() {
        val instant = instant()
        instant.look(); pass(3_000)
        // The phone slept: its timers stood still and the clock went on.
        due.clear()
        now += HOURS - 20_000
        assertNull(instant.take("opening"))
        assertTrue(lines.single().closed)
        assertEquals(listOf("PREPARED", "EXPIRED"), counted)
    }

    @Test fun whatChangesTheOpeningThrowsItAwayAtOnceAndANewOneHoldsTheNewOpening() {
        val instant = instant()
        instant.look(); pass(5_000)
        opening = "without the deleted item"
        instant.changed()
        assertTrue("At once", lines.single().closed)
        assertNull(instant.take(opening))
        instant.changed(); instant.changed()
        pass(5_000)
        assertEquals("Once for several changes", 2, lines.size)
        assertEquals(opening, lines[1].asked)
        assertSame(lines[1], instant.take(opening)?.line)
    }

    @Test fun aDeletionRightBeforeStartNeverComesBack() {
        val instant = instant()
        instant.look(); pass(5_000)
        // The call was composed after the deletion, and nobody has told us yet.
        opening = "without"
        assertNull(instant.take(opening))
        assertTrue(lines.single().closed)
        assertEquals(listOf("PREPARED", "MISMATCH"), counted)
    }

    @Test fun aDeletionWhileTheLineIsAskedForIsNotMissed() {
        holds = null
        val instant = instant()
        instant.look(); pass(3_000)
        val old = lines.single()
        opening = "without"
        instant.changed()
        assertTrue(old.closed)
        // Its answer comes late.
        old.answer!!(HOURS, false)
        assertNull(instant.take("opening"))
        holds = HOURS
        instant.look(); pass(3_000)
        assertEquals("without", lines.last().asked)
    }

    @Test fun aDeletionWhileTheOpeningIsReadIsNotMissed() {
        lateinit var instant: InstantConnect
        var reads = 0
        instant = InstantConnect({ Line("held").also { lines += it } }, { (if (reads++ == 0) "with" else "without").also { if (it == "with") instant.changed() } },
            { true }, { "wifi" }, { ms, job -> due += now + ms to job }, { now })
        instant.look()
        pass(20_000)
        assertEquals(listOf(null, "without"), lines.map { it.asked })
        assertTrue(lines.first().closed)
    }

    @Test fun aDeletionDuringACallIsNotInTheNextLine() {
        val instant = instant()
        instant.look(); pass(5_000)
        assertNotNull(instant.take("opening"))
        allowed = false
        opening = "without"
        instant.changed(); pass(60_000)
        assertEquals(1, lines.size)
        allowed = true
        instant.look(); pass(5_000)
        assertEquals("without", lines.last().asked)
    }

    @Test fun everyWriteOfMemoryIsReported() {
        val folder = kotlin.io.path.createTempDirectory("instant").toFile()
        try {
            var changes = 0
            val same = object : Sealer { override fun seal(plain: ByteArray) = plain; override fun open(sealed: ByteArray) = sealed }
            var on = true
            val book = PersonalMemory(File(folder, "memory"), same, { on }) { emptyList() }
            book.changed = { changes++ }
            val item = book.remember(PersonalFact("tea", "I like green tea."))
            assertEquals(1, changes)
            val wire = LiveVoiceWire(24_000)
            assertTrue("green tea" in LiveVoiceAgent.opening(wire, "marin", book, "low"))
            var told = 0
            // A deletion reaches this before anything else that hears of it.
            book.forgotten = { told = changes }
            book.delete(item)
            assertEquals(2, told)
            assertFalse("green tea" in LiveVoiceAgent.opening(wire, "marin", book, "low"))
            book.remember(PersonalFact("tea", "I like green tea.")); book.eraseAll()
            assertEquals(4, changes)
            book.remember(PersonalFact("tea", "I like green tea."))
            on = false
            assertFalse("With Memory off nothing of it goes out", "green tea" in LiveVoiceAgent.opening(wire, "marin", book, "low"))
        } finally { folder.deleteRecursively() }
    }

    @Test fun anotherNetworkMustStayAndCountsOnlyAFewTimesAnHour() {
        val instant = instant()
        instant.look(); pass(5_000)
        // A signal's strength changes all the time.
        repeat(50) { instant.networkChanged(); pass(1_000) }
        assertEquals(1, lines.size)
        network = "mobile"; instant.networkChanged()
        assertTrue(lines.single().closed)
        pass(5_000)
        network = "wifi"; instant.networkChanged()
        pass(7_000)
        assertEquals("Not before it has been quiet", 1, lines.size)
        pass(2_000)
        assertEquals(2, lines.size)
        repeat(20) { network = "n$it"; instant.networkChanged(); pass(20_000) }
        assertEquals("Four an hour because of the network", 5, lines.size)
        pass(InstantConnect.HOUR_MS)
        assertEquals(6, lines.size)
    }

    @Test fun theFirstWordAboutTheNetworkDelaysNothing() {
        val instant = instant()
        instant.look()
        pass(1_000)
        instant.networkChanged()
        pass(2_000)
        assertEquals(1, lines.size)
        // Without a network at first, the first one that comes counts.
        lines.clear(); network = null
        val other = instant()
        other.look(); other.networkChanged()
        pass(60_000)
        assertTrue(lines.isEmpty())
        network = "wifi"; other.networkChanged()
        pass(InstantConnect.QUIET_MS)
        assertEquals(1, lines.size)
    }

    @Test fun aLostNetworkEndsTheLineAndNoneIsPreparedWithoutOne() {
        val instant = instant()
        instant.look(); pass(5_000)
        lines.single().gone()
        assertNull(instant.take("opening"))
        assertTrue(lines.single().closed)
        assertEquals(listOf("PREPARED", "BROKE"), counted)
    }

    @Test fun aFailureWaitsLongerEachTimeAndARefusalUntilSomethingChanges() {
        holds = null
        val instant = instant()
        instant.look(); pass(3_000)
        lines[0].answer!!(null, false)
        pass(59_000); assertEquals(1, lines.size)
        pass(1_000); assertEquals(2, lines.size)
        lines[1].answer!!(null, false)
        pass(119_000); assertEquals(2, lines.size)
        pass(1_000)
        lines[2].answer!!(null, true)
        repeat(5) { instant.look(); pass(HOURS) }
        assertEquals("A refused key is not asked about again", 3, lines.size)
        instant.changed(); pass(5_000)
        assertEquals(4, lines.size)
        assertEquals(List(3) { "FAILED" }, counted)
    }

    @Test fun neverMoreThanAFewAnHourWhateverHappens() {
        val instant = instant()
        repeat(100) { instant.changed(); pass(5_000) }
        assertEquals(InstantConnect.MOST, lines.size)
    }

    @Test fun theCountsAreKeptForTodayAndTheDayBefore() {
        var kept: String? = null
        var day = "2026-12-26"
        fun count() = InstantCount({ kept }, { kept = it }, { day })
        assertEquals("none", count().line())
        count().add(InstantConnect.Event.PREPARED); count().add(InstantConnect.Event.PREPARED); count().add(InstantConnect.Event.USED)
        assertEquals("2026-12-26 prepared=2 used=1", count().line())
        day = "2026-12-28"
        count().add(InstantConnect.Event.NETWORK); count().add(InstantConnect.Event.NETWORK)
        assertEquals("2026-12-28 network=2 | 2026-12-26 prepared=2 used=1", count().line())
        day = "2026-12-29"
        count().add(InstantConnect.Event.USED)
        assertEquals("2026-12-29 used=1 | 2026-12-28 network=2", count().line())
    }

    // ---- The call's own line

    private val started = """{"type":"session.started"}"""
    private val got = mutableListOf<String>()
    private val today = mutableListOf<Line>()
    private fun call(held: Line?, camera: CallCamera? = null): InstantLine {
        got.clear(); today.clear()
        return InstantLine({ held?.let { InstantConnect.Taken(it, 5, HOURS) } }, { Line("today").also { today += it } }, camera,
            { ms, job -> due += now + ms to job }, { now }).also { it.connect("opening", { text -> got += text }, { why -> got += "failed $why" }) }
    }

    @Test fun withoutAPreparedLineTheCallStartsAsAlwaysAtOnce() {
        val line = call(null)
        assertEquals("opening", today.single().connected)
        today.single().receive(started); today.single().receive("more")
        assertEquals(listOf(started, "more"), got)
        line.send("text"); line.microphone(ShortArray(1)); line.finish(); line.close()
        assertEquals(listOf("text", "sound", "finish"), today.single().sent)
        assertTrue(today.single().closed)
        call(null)
        today.single().failed("Check your key")
        assertEquals(listOf("failed Check your key"), got)
    }

    @Test fun aPreparedLineIsTheCall() {
        val held = Line("held")
        val line = call(held)
        val heard = mutableListOf<Int>()
        line.hear { heard += it.size }
        held.receive(started)
        held.hear(ShortArray(3))
        pass(10_000)
        assertTrue(today.isEmpty())
        assertEquals(listOf(started), got)
        assertEquals(listOf(3), heard)
        held.failed("Lost")
        assertEquals("failed Lost", got.last())
        assertTrue("A call that was connected never starts again", today.isEmpty())
    }

    @Test fun aDeadPreparedLineGetsTodaysStartBesideItOnceAfterTwoSeconds() {
        val held = Line("held")
        call(held)
        pass(1_999); assertTrue(today.isEmpty())
        pass(1); assertEquals("opening", today.single().connected)
        assertFalse("It may still come", held.closed)
        today.single().receive(started)
        assertTrue(held.closed)
        held.receive(started); held.failed("Lost")
        pass(20_000)
        assertEquals(listOf(started), got)
        assertEquals(1, today.size)
    }

    /** The line that loses ended the camera for the whole call. */
    @Test fun onlyTheLineOfTheCallGetsItsCamera() {
        // Never used here, and it needs a phone to be made.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val camera = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, CallCamera::class.java) as CallCamera
        val held = Line("held")
        call(held, camera)
        pass(2_000)
        assertNull(held.camera); assertNull(today.single().camera)
        today.single().receive(started)
        assertTrue(held.closed)
        assertNull(held.camera)
        assertSame(camera, today.single().camera)
        val other = Line("held")
        call(other, camera)
        other.receive(started)
        assertSame(camera, other.camera)
        call(null, camera)
        today.single().receive(started)
        assertSame(camera, today.single().camera)
    }

    @Test fun thePreparedLineCanStillWin() {
        val held = Line("held")
        call(held)
        pass(2_500)
        held.receive(started)
        assertTrue(today.single().closed)
        today.single().receive(started)
        assertEquals(listOf(started), got)
    }

    @Test fun aRefusedOrBrokenPreparedLineGoesToTodaysStartAtOnce() {
        for (refused in listOf(true, false)) {
            val held = Line("held")
            call(held)
            if (refused) held.receive("""{"type":"error"}""") else held.failed("connect")
            assertTrue(held.closed)
            assertEquals("No wait", "opening", today.single().connected)
            assertTrue(got.isEmpty())
            pass(5_000)
            assertEquals("Once", 1, today.size)
            today.single().failed("No connection")
            assertEquals(listOf("failed No connection"), got)
        }
    }

    @Test fun bothDeadFailsOnceAndAnEndedCallStartsNothing() {
        val held = Line("held")
        call(held)
        pass(2_000)
        today.single().failed("No connection")
        assertTrue("The other one may still come", got.isEmpty())
        held.failed("connect")
        assertEquals(listOf("failed connect"), got)
        val other = Line("held")
        call(other).close()
        assertTrue(other.closed)
        pass(5_000)
        assertTrue(today.isEmpty())
    }

    // ---- OpenAI's answer

    @Test fun howLongItHoldsComesFromOpenAIsClock() {
        fun reply(head: String, body: String) = LiveCallRequest.reply("HTTP/1.1 201 Created\r\n${head}Content-Length: ${body.length}\r\n\r\n$body".byteInputStream())
        val body = """{"id":"c","expires_at":1798269198,"transport":{"type":"webrtc","sdp":"v=0\r\n"}}"""
        assertEquals(5 * InstantConnect.HOUR_MS, reply("Date: Sat, 26 Dec 2026 02:13:18 GMT\r\n", body).holdsMs)
        assertNull(reply("", """{"transport":{"sdp":"v=0"}}""").holdsMs)
        assertTrue("/v1/live/connections HTTP/1.1" in LiveCallRequest.head(5, LiveCallRequest.HELD).decodeToString())
        assertTrue("/v1/live/sessions HTTP/1.1" in LiveCallRequest.head(5).decodeToString())
        fun why(status: String) = runCatching { LiveCallRequest.reply("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".byteInputStream()) }.exceptionOrNull()
        assertTrue(why("401 Unauthorized") is LiveCallRequest.Refused)
        assertFalse("Later perhaps", why("429 Too Many Requests") is LiveCallRequest.Refused)
        assertFalse(why("503 Service Unavailable") is LiveCallRequest.Refused)
    }

    private companion object { const val HOURS = 5 * 3_600_000L }
}
