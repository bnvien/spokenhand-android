package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** What an open call holds, and that nothing of it is left once the call is over, however it ended. */
class OpenCallTest {
    private val events = mutableListOf<String>()
    private val jobs = mutableListOf<() -> Unit>()
    private var stored = mapOf(KeySlot.OPENAI to "sk-openai-key", KeySlot.ANTHROPIC to "sk-ant-key")
    private var locked = false
    private var serviceFails = false
    private val call = OpenCall({ on -> events += "service $on"; if (on && serviceFails) error("not allowed") }, { on -> events += "awake $on" },
        { slot, use -> check(!locked); use(checkNotNull(stored[slot]).toByteArray()) }, { jobs += it })
    private fun run() { while (jobs.isNotEmpty()) jobs.removeAt(0)() }
    private fun key(slot: KeySlot = KeySlot.OPENAI): String? { var got: String? = null; return if (call.key(slot) { got = String(it) }) got else null }

    @Suppress("UNCHECKED_CAST")
    private fun held() = OpenCall::class.java.getDeclaredField("keys").apply { isAccessible = true }.get(call) as Map<KeySlot, ByteArray>

    @Test fun theKeysOfAnOpenCallOutliveALockAndGoWithTheCall() {
        assertNull(key())
        call.begin(setOf(KeySlot.OPENAI, KeySlot.ANTHROPIC))
        assertEquals(listOf("awake true", "service true"), events)
        run()
        locked = true
        assertEquals("sk-openai-key", key())
        assertEquals("sk-ant-key", key(KeySlot.ANTHROPIC))
        val copies = held().values.toList()
        assertEquals(2, copies.size)
        call.close()
        assertFalse(call.open)
        assertNull(key())
        assertTrue(held().isEmpty())
        assertTrue("overwritten, not only let go", copies.all { bytes -> bytes.all { it == 0.toByte() } })
        assertEquals(listOf("service false", "awake false"), events.takeLast(2))
    }

    @Test fun aLentCopyIsOverwrittenAlsoWhenItsUseFails() {
        call.begin(setOf(KeySlot.OPENAI))
        run()
        lateinit var lent: ByteArray
        call.key(KeySlot.OPENAI) { lent = it }
        assertTrue(lent.all { it == 0.toByte() })
        runCatching { call.key(KeySlot.OPENAI) { lent = it; error("network") } }
        assertTrue(lent.all { it == 0.toByte() })
        assertEquals("the call keeps its own", "sk-openai-key", key())
    }

    @Test fun aKeyThatIsOpenedAfterTheEndIsNotKept() {
        call.begin(setOf(KeySlot.OPENAI))
        call.close()
        run()
        assertTrue(held().isEmpty())
        // The next call takes only what was opened for it.
        call.begin(emptySet())
        assertNull(key())
        assertTrue(call.open)
    }

    /** A typed request holds the same copies while it runs, and Setup can remove or replace a key meanwhile. */
    @Test fun aRemovedKeyIsGoneAtOnceAndAReplacedOneIsTheNewOne() {
        call.begin(setOf(KeySlot.OPENAI, KeySlot.ANTHROPIC))
        run()
        val copy = held().getValue(KeySlot.ANTHROPIC)
        stored = stored - KeySlot.ANTHROPIC
        call.changed(KeySlot.ANTHROPIC)
        assertNull(key(KeySlot.ANTHROPIC))
        assertTrue(copy.all { it == 0.toByte() })
        run()
        assertNull("nor does it come back", key(KeySlot.ANTHROPIC))
        assertEquals("the other company's stays", "sk-openai-key", key())
        stored = stored + (KeySlot.OPENAI to "sk-second-key")
        call.changed(KeySlot.OPENAI)
        assertNull(key())
        run()
        locked = true
        assertEquals("also on a phone that is locked then", "sk-second-key", key())
    }

    @Test fun aKeyThatChangesWhileItIsReadIsNotKept() {
        lateinit var slow: OpenCall
        slow = OpenCall({}, {}, { slot, use -> slow.changed(slot); use("sk-old-key".toByteArray()) }, { it() })
        slow.begin(setOf(KeySlot.OPENAI))
        assertFalse(slow.holds(KeySlot.OPENAI))
        // Without a request nothing is read for a key that changes.
        call.changed(KeySlot.OPENAI)
        call.begin(emptySet()); call.changed(KeySlot.OPENAI)
        assertTrue(jobs.size == 1 && held().isEmpty())
        run()
        assertTrue(held().isEmpty())
    }

    @Test fun onlyAnOpenCallKeepsThePhoneAwakeForLonger() {
        call.stay()
        assertTrue(events.isEmpty())
        call.begin(emptySet()); call.stay()
        assertEquals(listOf("awake true", "service true", "awake true"), events)
        call.close(); call.stay()
        assertEquals("awake false", events.last())
    }

    private val wakes = mutableListOf<Boolean>()
    private val after = SummaryKey { wakes += it }
    private fun lent(slot: KeySlot = KeySlot.OPENAI): String? { var got: String? = null; return if (after.lend(slot) { got = String(it) }) got else null }
    private fun kept() = SummaryKey::class.java.getDeclaredField("key").apply { isAccessible = true }.get(after) as ByteArray

    /** The summary of an ended call, on a phone that is locked by then. */
    @Test fun theSummaryKeepsTheHelpersKeyAloneAndOnlyUntilItIsMade() {
        call.begin(setOf(KeySlot.OPENAI, KeySlot.ANTHROPIC))
        run()
        locked = true
        after.take(KeySlot.OPENAI, call)
        call.close()
        assertNull("the call lends nothing any more", key())
        assertEquals("sk-openai-key", lent())
        assertEquals("a request of several parts asks again", "sk-openai-key", lent())
        assertNull("no other company's", lent(KeySlot.ANTHROPIC))
        assertNull("nor the subscription's in its place", lent(KeySlot.CHATGPT))
        assertFalse("sk-openai" in after.toString())
        val copy = kept()
        after.done()
        assertNull(lent())
        assertTrue(copy.all { it == 0.toByte() })
        assertEquals(listOf(true, false), wakes)
    }

    @Test fun ofASubscriptionOnlyTheAccessTokenIsKept() {
        stored = mapOf(KeySlot.CHATGPT to ChatGptSession("client", "the-access", "the-refresh", 9L).bytes().decodeToString(), KeySlot.OPENAI to "sk-openai-key")
        call.begin(stored.keys)
        run()
        locked = true
        after.take(KeySlot.CHATGPT, call)
        call.close()
        assertEquals("the-access", lent(KeySlot.CHATGPT))
        assertNull("never the API key by itself", lent())
        assertFalse("the-access" in after.toString())
        var given = ByteArray(0)
        runCatching { after.lend(KeySlot.CHATGPT) { given = it; error("network") } }
        assertTrue(given.isNotEmpty() && given.all { it == 0.toByte() })
        after.done()
        assertNull(lent(KeySlot.CHATGPT))
    }

    @Test fun aSecondCallKeepsTheKeyForItsOwnSummaryToo() {
        repeat(2) { call.begin(setOf(KeySlot.OPENAI)); run(); after.take(KeySlot.OPENAI, call); call.close() }
        after.done()
        assertEquals("sk-openai-key", lent())
        after.done()
        assertNull(lent())
        assertEquals(listOf(true, true, false), wakes)
    }

    @Test fun aRemovedKeyIsGoneForTheSummaryTooAndACallWithoutOneLendsNone() {
        call.begin(setOf(KeySlot.OPENAI))
        run()
        after.take(KeySlot.OPENAI, call)
        val copy = kept()
        after.changed(KeySlot.ANTHROPIC)
        assertEquals("sk-openai-key", lent())
        after.changed(KeySlot.OPENAI)
        assertNull(lent())
        assertTrue(copy.all { it == 0.toByte() })
        after.done()
        call.begin(emptySet())
        after.take(KeySlot.OPENAI, call)
        assertNull(lent())
        after.done()
        assertFalse(wakes.last())
    }

    /** Only the summary is given it, and each end of a call lets go of it. */
    @Test fun nothingElseAsksForTheKeyOfTheSummary() {
        assertEquals(listOf("OpenAI", "OpenCall", "PhoneApp", "VoiceSession"), AppSource.shipped.filter { "ummaryKey" in it.readText() }.map { it.nameWithoutExtension }.sorted())
        val service = AppSource.text("OpenAI")
        assertEquals(1, Regex("lent = lent\\)").findAll(service).count())
        assertTrue("lent = lent)" in service.substringAfter("fun summarise(").substringBefore("private fun refused"))
        assertEquals(1, Regex("own\\.lend\\(").findAll(service).count())
        assertTrue("company = company(helper.model.slot)," in service.substringBefore("own.lend(").takeLast(200))
        assertTrue("phone.callEnded(" in AppSource.text("PhoneService"))
    }

    @Test fun aPhoneThatLocksAtOnceLeavesACallWithoutAKeyAndNoError() {
        call.begin(setOf(KeySlot.OPENAI))
        locked = true
        run()
        assertTrue(call.open)
        assertFalse(call.holds(KeySlot.OPENAI))
    }

    @Test fun aRefusedServiceStillLeavesACallThatCanBeClosed() {
        serviceFails = true
        call.begin(setOf(KeySlot.OPENAI))
        run()
        assertTrue(call.open)
        call.close()
        call.close()
        assertEquals(2, events.count { it == "awake false" })
        assertFalse(call.open)
    }

    @Test fun theServiceIsPrivateAndOnlyForTheMicrophoneAndItsLineHasNoButton() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".CallService\"").substringBefore("/>")
        assertTrue("android:exported=\"false\"" in service)
        assertTrue("android:foregroundServiceType=\"microphone\"" in service)
        // A spoken goodbye ends a locked call, and a call asks for no notification. Only the chat does, for the
        // answer to a typed question that takes long.
        assertEquals(listOf("ChatActivity", "TypingService"), AppSource.where("permission.POST_NOTIFICATIONS"))
        assertEquals(1, Regex("requestPermissions\\(arrayOf\\(Manifest.permission.POST_NOTIFICATIONS").findAll(AppSource.text("ChatActivity")).count())
        val typing = manifest.substringAfter("android:name=\".TypingService\"").substringBefore("/>")
        assertTrue("android:exported=\"false\"" in typing && "android:foregroundServiceType=\"shortService\"" in typing)
        val code = AppSource.files.first { it.name == "CallService.kt" }.readText()
        for (word in listOf("addAction", "setContentIntent", "setContentText", "requestPermissions")) assertFalse(word, word in code)
    }
}
