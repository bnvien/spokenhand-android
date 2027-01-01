package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.time.ZoneOffset

/** The chat's store. Written at once on a locked phone, read only on an unlocked one, never lost, doubled or half deleted. */
class ChatStoreTest {
    @org.junit.Ignore("known: an unreadable outbox answer is mistaken for a lost reply")
    @Test fun reviewPendingAnswerNotReadableAtFirstOpen() {
        val first = item("Which lamp?", ChatItem.Kind.TYPED)
        val answer = item("Blue.", ChatItem.Kind.ANSWER, to = first.key)
        val entry = ChatTurns.entry(listOf(first))
        assertTrue(chat.add(first))
        var ready = false
        // The archive opens, but the separate outbox key temporarily cannot open the sealed answer.
        val delayed = object : Sealer by seal {
            override fun open(sealed: ByteArray): ByteArray { check(ready); return seal.open(sealed) }
        }
        val after = ChatStore(archive(), ChatOutbox(File(folder, "outbox"), delayed), photos)
        assertTrue(after.add(answer))
        assertTrue(after.waits())
        // Process ended with the request still pending. Follow ChatDesk.orphans on reopening.
        val left = ChatTurns.keys(entry).mapNotNull(after::item)
        val since = after.since(left.minOf { it.at }, Long.MAX_VALUE)!!
        if (!after.cancelled(first.key) && !ChatTurns.replied(entry, since.mapNotNull { it.item }))
            assertTrue(after.add(item("Closed.", ChatItem.Kind.FAILED, to = first.key)))
        ready = true
        val replies = after.page()!!.mapNotNull { it.item }.filter { it.to == first.key }
        assertEquals(listOf(ChatItem.Kind.ANSWER), replies.map { it.kind })
    }

    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private var locked = false
    /** As the phone's key store: the private half refuses while locked. */
    private val seal = PairSeal({ pair.public }, { check(!locked) { "locked" }; pair.private }, "test".toByteArray())
    private val folder = kotlin.io.path.createTempDirectory("chat").toFile().also { it.deleteOnExit() }
    private val disk = FakeArchiveStore()
    private val raw = ByteArray(MemoryKey.SIZE) { (it * 7 + 3).toByte() }
    private val forgotten = mutableListOf<String>()
    private var remember = true
    private var open: String? = null
    private val lock = object : PhoneLock { override fun locked() = locked; override fun keep() = !locked }
    private val photos = ChatPhotos(File(folder, "photos"), seal)
    private var clock = 1_797_000_000_000L

    private fun archive(jobs: MutableList<() -> Unit> = mutableListOf()) = ConversationArchive({ if (locked) ArchiveOpen.Unavailable("locked", true)
        else ArchiveOpen.Ready(disk, MemoryKey(raw)) }, { remember }, null, { jobs += it }, zone = { ZoneOffset.UTC }, log = {},
        lock = lock, deleted = { forgotten += it })
    private fun process(): Pair<ConversationArchive, ChatStore> = archive().let { it to ChatStore(it, ChatOutbox(File(folder, "outbox"), seal), photos, live = { open }) }
    private var now = process()
    private val chat get() = now.second

    @Before fun disk() { DurableFile.folder = {} }

    private fun item(text: String, kind: ChatItem.Kind = ChatItem.Kind.FROM_CALL, to: String = "", photo: String = "", quote: ChatItem.Quote? = null) =
        ChatItem(ChatItem.fresh(), ++clock, kind, text, quote, photo, to)
    private fun call(minutes: Long, vararg said: Pair<Boolean, String>, summary: String? = null): SessionTranscript {
        var t = 0L
        val talk = SessionTranscript({ clock }, { t }).apply { saves = { remember } }
        for ((owner, words) in said) { if (owner) talk.owner(words) else talk.airhand(words); t += minutes * 60_000 / said.size }
        now.first.save(talk.snapshot(), summary?.let { SessionTranscript.Summary(it, emptyList(), said.size) })
        clock += minutes * 60_000
        return talk
    }
    private fun files() = File(folder, "outbox").list().orEmpty().toList()

    @Test fun savedAnswersCanStillMentionBothFormerNames() {
        val previous = item("AskLightResearcher and AskDeepResearcher", ChatItem.Kind.ANSWER).copy(research = true)
        assertTrue(chat.add(previous))
        now = process()
        assertEquals(previous, chat.item(previous.key))
    }

    @Test fun aTextWrittenOnALockedPhoneOutlivesTheAppAndIsReadAfterTheUnlock() {
        locked = true
        val names = item("Pebble lamp\nMeadow lantern\nHarbor Blue folding lamp")
        assertTrue(chat.add(names))
        assertEquals(1, files().size)
        assertFalse("sealed", File(folder, "outbox").listFiles()!!.single().readBytes().toString(Charsets.ISO_8859_1).contains("lantern"))
        assertNull("nothing can be read", chat.page())
        assertThrows(IllegalStateException::class.java) { seal.open(File(folder, "outbox").listFiles()!!.single().readBytes()) }
        // The app is gone and starts again, still locked, then unlocked.
        now = process()
        chat.collect()
        assertEquals(1, files().size)
        locked = false
        assertEquals(listOf(names), chat.page()!!.map { it.item })
        assertTrue(files().isEmpty())
    }

    /** The app was closed after the answer was stored and before the list of open messages was. As ChatDesk.orphans looks for it. */
    @Test fun anAnswerThatIsThereIsNoLostMessage() {
        val first = item("How tall is it?", ChatItem.Kind.TYPED)
        val change = item("In feet.", ChatItem.Kind.TYPED)
        val entry = ChatTurns.entry(listOf(first, change))
        fun replied() = ChatTurns.replied(entry, chat.since(first.at, Long.MAX_VALUE)!!.mapNotNull { it.item })
        chat.add(item("Before", ChatItem.Kind.ANSWER, to = ChatItem.fresh())); chat.add(first); chat.add(change)
        chat.add(item("Another", ChatItem.Kind.ANSWER, to = ChatItem.fresh())); chat.add(item("From a call"))
        assertFalse("without one it is told as before", replied())
        for (kind in listOf(ChatItem.Kind.ANSWER, ChatItem.Kind.FAILED)) {
            val reply = item("Six feet.", kind, to = change.key)
            chat.add(reply)
            assertTrue(kind.name, replied())
            chat.delete(reply)
            assertFalse("Try again deletes it first", replied())
        }
    }

    @Test fun aMessageTakenBackKeepsItsMarkOnALockedPhoneInMemoryAndUntilItIsDeleted() {
        val asked = item("Which lamps are easy to clean?", ChatItem.Kind.TYPED)
        chat.add(asked)
        locked = true
        val mark = ChatItem.cancelled(asked, ++clock)
        assertTrue(chat.add(mark) && chat.add(mark))
        now = process()
        locked = false
        assertEquals(listOf(asked, mark), chat.page()!!.map { it.item })
        assertTrue(chat.cancelled(asked.key) && !chat.cancelled(mark.key))
        assertEquals("found once, by the message", listOf(asked.key), chat.find("lamps")!!.map { it.item })
        // Memory tells the planner that it was taken back, and only of that one.
        chat.add(item("Which lamps are tall?", ChatItem.Kind.TYPED))
        val told = now.first.recall(listOf("lamps"), "", "", null).block!!
        assertEquals(2, told.split("Which lamps are").size - 1)
        assertEquals(1, told.split("took this back").size - 1)
        // All conversations deleted: the chat stays, with its mark. The message deleted: its mark goes too, and a conversation that knows it.
        now.first.deleteAll()
        assertTrue(chat.cancelled(asked.key))
        assertTrue(chat.delete(asked))
        assertFalse(chat.cancelled(asked.key))
        assertEquals(1, chat.page()!!.size)
        assertTrue(mark.key in forgotten)
    }

    @Test fun aSavedResearchAnswerKeepsItsOriginalLinks() {
        val old = item("Noon.\n\n[example.org](https://example.org/hours)", ChatItem.Kind.ANSWER)
        assertTrue(chat.add(old))
        val saved = checkNotNull(process().second.item(old.key))
        assertEquals(old.text, saved.text)
        assertEquals("https://example.org/hours", ChatText.of(saved.text).links.single().second)
    }

    @Test fun anAnswerRemembersTheMessagesItTookIn() {
        val answer = item("Both", ChatItem.Kind.ANSWER, to = ChatItem.fresh()).copy(also = listOf(ChatItem.fresh(), ChatItem.fresh()))
        assertEquals(answer, ChatItem.read(answer.write()))
        assertFalse("also" in item("One").write())
    }

    @Test fun whatCannotBeStoredIsNotInTheChat() {
        File(folder, "outbox").writeText("a file where the folder should be")
        assertFalse(chat.add(item("Names")))
    }

    @Test fun aCrashBetweenTheStoreAndTheOutboxDoublesNothing() {
        val one = item("Once")
        locked = true
        chat.add(one)
        val left = File(folder, "outbox").listFiles()!!.single().readBytes()
        locked = false
        chat.collect()
        File(folder, "outbox/${one.key}.sealed").writeBytes(left)
        now = process()
        assertEquals(1, chat.page()!!.size)
        assertTrue(files().isEmpty())
    }

    @Test fun aBrokenFileHoldsUpNothingAndStaysForLater() {
        locked = true
        chat.add(item("Good"))
        File(folder, "outbox/broken.sealed").writeBytes(ByteArray(40) { 1 })
        locked = false
        assertEquals(listOf("Good"), chat.page()!!.map { it.item!!.text })
        assertEquals(listOf("broken.sealed"), files())
    }

    @Test fun callsAndItemsStandInOneOrderWithLengthAndSummary() {
        call(7, true to "Reading lamps for a desk", false to "Two of them", summary = "You asked for lamps. We settled on two.")
        val typed = item("How tall?", ChatItem.Kind.TYPED)
        chat.add(typed)
        call(2, true to "What is the weather?\nTomorrow", false to "Dry")
        val page = chat.page()!!
        assertEquals(listOf("You asked for lamps. We settled on two.", null, "What is the weather?\nTomorrow"), page.map { it.call?.text })
        assertEquals(typed, page[1].item)
        // Older conversations have no length of their own: from their first to their last word.
        assertEquals(210L, page[0].call!!.seconds)
    }

    @Test fun anEndedCallBringsItsRealLengthAndASilentOneNoBubble() {
        val jobs = mutableListOf<() -> Unit>()
        val archive = archive(jobs)
        now = archive to ChatStore(archive, ChatOutbox(File(folder, "outbox"), seal), photos, live = { open })
        var t = 0L
        val talk = SessionTranscript({ clock }, { t }).apply { saves = { remember } }
        talk.owner("Hello")
        open = talk.storeKey()
        archive.save(talk.snapshot())
        assertTrue("not while the call is open", chat.page()!!.isEmpty())
        archive.ended(talk, 95)
        while (jobs.isNotEmpty()) jobs.removeAt(0)()
        open = null
        assertEquals(95L, chat.page()!!.single().call!!.seconds)
        val silent = SessionTranscript({ clock + 5_000 }, { t })
        silent.airhand("Hi, how can I help?")
        archive.ended(silent, 20)
        while (jobs.isNotEmpty()) jobs.removeAt(0)()
        assertEquals(1, chat.page()!!.size)
    }

    @Test fun aLongChatLoadsInParts() {
        val all = List(95) { item("Message $it") }.onEach { chat.add(it) }
        var page = chat.page()!!
        val seen = ArrayDeque(page)
        while (page.size == ChatStore.PAGE) { page = chat.page(page.first().at)!!; page.asReversed().forEach(seen::addFirst) }
        assertEquals(all, seen.map { it.item })
        assertEquals(all, chat.since(all.first().at, Long.MAX_VALUE)!!.map { it.item })
    }

    @Test fun thePageDoesNotGrowWithEveryLook() {
        val all = List(130) { item("Message $it") }.onEach { chat.add(it) }.toMutableList()
        var shown = chat.page()!!
        repeat(3) { shown = chat.onward(shown.first().at)!! }
        assertEquals("nothing is new", all.takeLast(ChatStore.PAGE), shown.map { it.item })
        repeat(3) { all += item("New $it").also { new -> chat.add(new) }; shown = chat.onward(shown.first().at)!! }
        assertEquals("only what is new", all.takeLast(ChatStore.PAGE + 3), shown.map { it.item })
        val late = ChatItem(ChatItem.fresh(), all.first().at - 1, ChatItem.Kind.FROM_CALL, "Late").also { chat.add(it) }
        assertEquals("a page that has all of it", listOf(late) + all, chat.onward(Long.MIN_VALUE)!!.map { it.item })
    }

    @Test fun anOldMessageIsFoundHoweverManyNewerOnesShareAWord() {
        val old = item("The orchid stands by the window")
        chat.add(old)
        call(1, true to "Where does the tulip stand?", false to "In the hall")
        repeat(120) { chat.add(item("The lamp number $it")) }
        val talk = SessionTranscript({ ++clock }, { 0 })
        repeat(120) { talk.owner("The chair number $it") }
        now.first.save(talk.snapshot(), null)
        assertEquals(listOf(old.key), chat.find("the orchid")!!.map { it.item })
        assertEquals(listOf("Call"), chat.find("the tulip")!!.map { it.who })
    }

    @Test fun deletingRemovesItEverywhere() {
        val name = photos.add(byteArrayOf(1, 2, 3))
        val gone = item("The workshop on Example Road", ChatItem.Kind.TYPED, photo = name)
        val stays = item("Another workshop")
        chat.add(gone); chat.add(stays)
        assertEquals(2, chat.find("workshop")!!.size)
        assertTrue(chat.delete(gone))
        assertEquals(listOf(stays), chat.page()!!.map { it.item })
        assertEquals(listOf(stays.key), chat.find("workshop")!!.map { it.item })
        assertNull(photos.read(name))
        assertEquals("the live conversation hears of it", listOf(gone.key), forgotten)
        assertNull(now.first.recall(listOf("example", "road"), "", "", null).block?.takeIf { "Example Road" in it })
        locked = true
        assertFalse("not on a locked phone", chat.delete(stays))
    }

    @Test fun deletedOnItsWayIntoTheStoreItDoesNotComeBack() {
        val gone = item("Sent just before", ChatItem.Kind.TYPED)
        locked = true
        chat.add(gone)
        locked = false
        var eraser: Thread? = null
        val slow = object : Sealer by seal {
            // The outbox has read it, and the store does not have it yet.
            override fun open(sealed: ByteArray) = seal.open(sealed).also { if (eraser == null) { eraser = kotlin.concurrent.thread { chat.delete(gone) }; Thread.sleep(200) } }
        }
        val archive = now.first
        now = archive to ChatStore(archive, ChatOutbox(File(folder, "outbox"), slow), photos, live = { open })
        chat.collect()
        eraser!!.join(5_000)
        assertEquals(emptyList<ChatItem?>(), chat.page()!!.map { it.item })
        assertTrue(files().isEmpty())
    }

    @Test fun whatIsMissingIsKnownOnlyWhileTheChatCanBeRead() {
        val there = item("Here", ChatItem.Kind.TYPED)
        val other = item("Never stored", ChatItem.Kind.TYPED)
        chat.add(there)
        assertEquals(setOf(other.key), chat.missing(listOf(there.key, other.key)))
        locked = true
        assertEquals(emptySet<String>(), chat.missing(listOf(there.key, other.key)))
    }

    @Test fun searchAndHistoryShowCleanAnswersAndKeepTypedMarksAndStoredText() {
        val input = item("**Twine**", ChatItem.Kind.TYPED)
        val output = item("# Steps\n1) Buy *twine* and `_cord_`", ChatItem.Kind.ANSWER)
        assertTrue(chat.add(input) && chat.add(output))
        assertEquals(listOf("Steps\n1) Buy twine and _cord_", "**Twine**"), chat.find("twine")!!.map { it.text })
        assertEquals(output, chat.item(output.key))
        assertEquals(input, chat.item(input.key))
        assertEquals("**Twine**", Talk.title(listOf(input, output)))
        assertEquals("Steps", Talk.title(listOf(output)))
        call(1, true to "*Cord*", false to "## Red", summary = "# Colours")
        val saved = now.first.list()!!.single()
        assertEquals("Colours", saved.firstLine)
        val history = now.first.read(saved.id)!!
        assertTrue(history[1].endsWith("*Cord*"))
        assertTrue(history[2].endsWith("Red") && '#' !in history[2])
    }

    @Test fun searchFindsItemsQuotesTranscriptsAndSummariesWithEveryWord() {
        chat.add(item("How tall?", ChatItem.Kind.TYPED, quote = ChatItem.Quote("Airhand", "Meadow lantern")))
        chat.add(item("Lantern alone"))
        call(1, true to "Is meadow lantern foldable?", false to "Yes")
        call(1, true to "Something else", false to "Sure", summary = "We spoke of meadow lantern.")
        assertEquals(listOf("Call", "Call", "You"), chat.find("meadow lantern")!!.map { it.who })
        assertTrue(chat.find("orchid")!!.isEmpty())
        assertTrue(chat.find(" ")!!.isEmpty())
    }

    @Test fun thePlannerCanRecallWhatStandsInTheChatUnlessItKnowsIt() {
        val names = item("Pebble lamp, meadow lantern")
        chat.add(names)
        val found = now.first.recall(listOf("pebble"), "", "", null)
        assertTrue(found.block!!.contains("written_in_chat") && found.block!!.contains("meadow lantern"))
        val live = SessionTranscript({ clock }, { 0 }).apply { chat(names.key, false, names.text) }
        assertFalse(now.first.recall(listOf("pebble"), "", "", live).block!!.contains("written_in_chat"))
    }

    @Test fun withoutRememberedConversationsTheChatKeepsWhatWasTyped() {
        remember = false
        call(3, true to "Hello", false to "Hi")
        chat.add(item("Typed", ChatItem.Kind.TYPED))
        assertEquals(listOf("Typed"), chat.page()!!.map { it.item?.text })
    }

    @Test fun anItemComesBackAsItWas() {
        val full = ChatItem(ChatItem.fresh(), 5, ChatItem.Kind.ANSWER, "Line \"one\"\n- **two** \u00e9\ud83c\udf31", ChatItem.Quote("Call", "a\nb", "call:x:0", ChatItem.fresh()),
            ChatItem.fresh(), ChatItem.fresh(), research = true)
        assertEquals(full, ChatItem.read(full.write()))
        assertEquals("ChatItem(ANSWER)", full.toString())
        assertThrows(Exception::class.java) { ChatItem.read(full.write().replace(full.key, "../../elsewhere")) }
    }

    @Test fun aSavedDrawingMayBeLargerAndHasALimitToo() {
        val most = ChatPhotos.DRAWING_BYTES
        assertEquals(most, photos.read(photos.add(ByteArray(most), most))!!.size)
        assertThrows(IllegalArgumentException::class.java) { photos.add(ByteArray(most + 1), most) }
        // Less quality before less size.
        val tried = mutableListOf<Pair<Float, Int>>()
        fun fitted(size: (Float, Int) -> Int) = ChatPictures.fitting(most, listOf(1f, .5f)) { part, quality -> tried += part to quality; ByteArray(size(part, quality)) }.size
        assertEquals(1_000, fitted { _, _ -> 1_000 })
        assertEquals(listOf(1f to 88), tried)
        tried.clear()
        assertTrue(fitted { part, quality -> (most * part * quality / 30).toInt() } <= most)
        assertEquals(listOf(1f to 88, 1f to 75, 1f to 60, 1f to 40, .5f to 88, .5f to 75, .5f to 60), tried)
        assertThrows(IllegalStateException::class.java) { fitted { _, _ -> most + 1 } }
        // A planner's copy begins with less, so that it is no heavier than the picture of a page.
        assertEquals(75, ChatPictures.fitting(most, listOf(1f), best = 75) { _, quality -> ByteArray(quality) }.size)
    }

    @Test fun aPlannerGetsAPhotoAsItIsUnlessItIsLargerThanAQuestionMayCarry() {
        // The owner's photos and those from the web are at most this large.
        assertTrue(ChatPictures.fits(AgentBudget.IMAGE_EDGE, 768, PersonalMemory.PHOTO_BYTES))
        assertFalse(ChatPictures.fits(2208, 1840, 1_000))
        assertFalse(ChatPictures.fits(1080, 2520, 1_000))
        assertFalse(ChatPictures.fits(1000, 800, AgentBudget.IMAGE_BYTES + 1))
        // The desk is the only place that lends one, and never as it is stored.
        assertEquals(1, Regex("chat\\.photo\\(").findAll(AppSource.text("ChatDesk")).count())
        assertTrue("chat.photo(name)?.let(ChatPictures::lent)" in AppSource.text("ChatDesk"))
    }

    @Test fun aPhotoIsAsLargeAsOneInMemoryAndAllHaveTheRoomOfTheFiles() {
        assertThrows(IllegalArgumentException::class.java) { photos.add(ByteArray(PersonalMemory.PHOTO_BYTES + 1)) }
        val one = photos.add(ByteArray(PersonalMemory.PHOTO_BYTES))
        assertEquals(PersonalMemory.PHOTO_BYTES, photos.read(one)!!.size)
        // Past the 20 MB that Memory has.
        repeat(45) { photos.add(ByteArray(PersonalMemory.PHOTO_BYTES)) }
        assertTrue(File(folder, "photos").listFiles()!!.sumOf { it.length() } > PersonalMemory.PHOTOS_BYTES)
        assertEquals(500_000_000L to 20_000_000L, ChatPhotos.PHOTOS_BYTES to PersonalMemory.PHOTOS_BYTES)
        // It is still a limit, and what is there stays.
        val small = ChatPhotos(File(folder, "photos"), seal, most = 47L * PersonalMemory.PHOTO_BYTES)
        assertThrows(ChatPhotos.Full::class.java) { repeat(3) { small.add(ByteArray(PersonalMemory.PHOTO_BYTES)) } }
        assertNotNull(photos.read(one))
        photos.sweep(setOf(one))
        assertEquals(listOf(one), File(folder, "photos").list()!!.toList())
    }

    @Test fun aPhotoWithoutAMessageIsRemovedAtTheNextStartButNeverOneThatWaits() {
        val kept = photos.add(byteArrayOf(1)); photos.add(byteArrayOf(2)); val waits = photos.add(byteArrayOf(3))
        chat.add(item("With", ChatItem.Kind.TYPED, photo = kept))
        File(folder, "outbox/unreadable.sealed").writeBytes(ByteArray(40))
        chat.sweepPhotos()
        assertEquals("something waits, so nothing is removed", 3, File(folder, "photos").list()!!.size)
        File(folder, "outbox/unreadable.sealed").delete()
        locked = true
        chat.add(item("Later", ChatItem.Kind.TYPED, photo = waits))
        locked = false
        now = process()
        chat.sweepPhotos()
        assertEquals(setOf(kept, waits), File(folder, "photos").list()!!.toSet())
    }

    @Test fun bubblesOfOneMomentAreNotLostAtTheEdgeOfAPart() {
        val at = ++clock
        val same = List(3) { ChatItem(ChatItem.fresh(), at, ChatItem.Kind.FROM_CALL, "Same $it") }.onEach { chat.add(it) }
        val later = List(ChatStore.PAGE - 1) { item("Later $it") }.onEach { chat.add(it) }
        val first = chat.page()!!
        val rest = chat.page(first.first().at)!!
        assertEquals((same + later).toSet(), (rest + first).map { it.item }.toSet())
        assertEquals(42, first.size + rest.size)
    }

    // ---- Found pictures
    private fun picture(byte: Byte) = ChatItem.Picture(photos.add(byteArrayOf(byte)), "https://shop.example/$byte", "Lamp $byte", 300, 200)

    @Test fun foundPicturesGoWithTheirAnswerAndAreFoundByItsSentence() {
        val three = item("Three pebble lamps", ChatItem.Kind.ANSWER).copy(pictures = listOf(picture(1), picture(2), picture(3)))
        chat.add(three)
        assertEquals(listOf(three.key), chat.find("pebble")!!.map { it.item })
        assertTrue("their pages' words are not the chat's", chat.find("shop")!!.isEmpty())
        chat.sweepPhotos()
        assertEquals(three.pictures.map { it.photo }.toSet(), File(folder, "photos").list()!!.toSet())
        // One of a row. The rest stays at its place.
        val later = item("Later").also { chat.add(it) }
        assertTrue(chat.delete(three, three.pictures[1]))
        val rest = three.copy(pictures = listOf(three.pictures[0], three.pictures[2]))
        assertEquals(listOf(rest, later), chat.page()!!.map { it.item })
        assertNull(photos.read(three.pictures[1].photo))
        assertEquals(listOf(three.key), chat.find("pebble")!!.map { it.item })
        assertTrue("a conversation that knew it hears of it", three.key in forgotten)
        assertTrue(chat.delete(rest))
        assertTrue(File(folder, "photos").list()!!.isEmpty())
        assertTrue(chat.find("pebble")!!.isEmpty())
    }

    @Test fun aPictureThatComesOnALockedPhoneIsSealedAndOpensAfterTheUnlock() {
        val usual = object : Sealer {
            override fun seal(plain: ByteArray): ByteArray { check(!locked); return byteArrayOf(1) + plain }
            override fun open(sealed: ByteArray): ByteArray { check(!locked); return sealed.copyOfRange(1, sealed.size) }
        }
        val both = ChatPhotos(File(folder, "photos"), usual, seal)
        val before = both.add("before".toByteArray())
        locked = true
        val meanwhile = both.add("meanwhile".toByteArray())
        assertFalse("sealed", "meanwhile" in String(File(folder, "photos/$meanwhile").readBytes(), Charsets.ISO_8859_1))
        assertNull(both.read(meanwhile))
        assertThrows(Exception::class.java) { ChatPhotos(File(folder, "photos"), usual).add(byteArrayOf(1)) }
        locked = false
        assertEquals(listOf("before", "meanwhile"), listOf(before, meanwhile).map { String(both.read(it)!!) })
    }

    @Test fun aChangedSealOpensNothing() {
        val sealed = seal.seal("names".toByteArray())
        assertEquals("names", String(seal.open(sealed)))
        assertFalse(sealed.contentEquals(seal.seal("names".toByteArray())))
        for (at in listOf(5, sealed.size - 1)) assertThrows(Exception::class.java) { seal.open(sealed.clone().also { it[at] = (it[at] + 1).toByte() }) }
        assertThrows(Exception::class.java) { PairSeal({ pair.public }, { pair.private }, "other".toByteArray()).open(sealed) }
    }

    @org.junit.Ignore("known: old file answers without a private flag still enter research after update")
    @Test fun reviewAnOlderFileAnswerIsStillPrivateAfterUpdating() {
        // v4.16.4, Memory off. The file was already in chat, neither attached nor quoted
        // in this question. FileStepTest reproduced the missing private flag on the answer.
        val question = item("What flower did I list in my garden notes?", ChatItem.Kind.TYPED)
        val old = item("You wrote marigold.", ChatItem.Kind.ANSWER, to = question.key)
        val marked = item("You wrote hyacinth.", ChatItem.Kind.ANSWER, to = question.key).copy(private = true)
        for (entry in listOf(question, old, marked)) assertTrue(chat.add(entry))
        now = process()
        // Fresh ChatDesk.seed on the first typed question after updating. Both answers
        // are short and have no pictures. A newly marked answer is the control.
        val t = SessionTranscript()
        for (bubble in chat.recent()) {
            val row = checkNotNull(bubble.item)
            t.chat(row.key, row.owner, row.text, private = ChatScreen.private(row, of = chat::item))
        }
        assertEquals(3, t.size())
        val packet = HostedSearch.request(Act.Research("What is a kite?"), conversation = t.researchBlock())
        assertFalse("hyacinth" in packet)
        assertFalse("Old answer included in the research request", "marigold" in packet)
    }

    @Test fun aFreshChatMustNotSeedItsPlannerWithCallsWhenHistoryIsOff() {
        call(3, true to "What colour is the orchard gate?", summary = "We discussed a blue gate.")
        assertEquals("We discussed a blue gate.", chat.recent().single().call?.text)
        remember = false
        now = process()
        assertNull(now.first.recall(listOf("gate"), "", "", null).block)
        assertTrue("Still seeded: ${chat.recent().map { it.call?.text }}", chat.recent().none { it.call != null })
        // What stands in the chat itself is still known, the page shows the call as before, and so does the planner once the switch is on again.
        val typed = item("Is the gate still blue?", ChatItem.Kind.TYPED)
        chat.add(typed)
        assertEquals(listOf(typed), chat.recent().map { it.item })
        assertEquals("We discussed a blue gate.", chat.page()!!.first().call?.text)
        remember = true
        assertEquals("We discussed a blue gate.", chat.recent().first().call?.text)
    }
}
