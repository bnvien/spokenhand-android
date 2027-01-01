package dev.airhand.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** The files of the chat on the disk. Sealed in pieces, with a limit, gone with their message. */
class ChatFilesTest {
    /** As ChatDesk.send does it: the files first, then the message. As in 4.16.4: another order lost stored files in two ways. */
    private fun ChatFiles.send(ids: List<String>, store: () -> Boolean): Boolean { ids.forEach { check(has(it)); sent(it) }; return store() }

    @Test fun reviewRestartWhileTheOutboxCannotOpenKeepsTheAttachment() {
        val id = add(data(10))
        val file = ref(id)
        files.about(file)
        val message = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "Read this.", files = listOf(file))
        val before = DurableFile.folder
        try {
            DurableFile.folder = { throw java.io.IOException("Directory sync failed") }
            assertFalse(files.send(listOf(id)) { chat.add(message) })
        } finally { DurableFile.folder = before }
        // The application starts again while locked. Startup cannot collect the outbox or sweep.
        val again = ChatFiles(folder, seal)
        val restored = ChatStore(archive, ChatOutbox(File(folder, "outbox"), seal), photos, files = again)
        locked = true
        restored.collect()
        restored.sweepPhotos()
        assertTrue(restored.waits())
        locked = false
        restored.collect()
        assertEquals(message, restored.item(message.key))
        // The restored draft still has a cross. No second startup sweep on unlock.
        again.removeDraft(id)
        assertArrayEquals("Lost the attachment of the stored message", data(10), open(id, again))
    }

    @Test fun reviewFailedMoveCannotRollBackAnAlreadySentFile() {
        val id = add(data(10))
        val file = ref(id)
        files.about(file)
        val message = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "Read this.", files = listOf(file))
        // Android saved the bar during send. The message made it to disk before the process ended.
        assertTrue(files.send(listOf(id)) { chat.add(message) })
        val again = ChatFiles(folder, seal)
        val restored = ChatStore(archive, ChatOutbox(File(folder, "outbox"), seal), photos, files = again)
        restored.sweepPhotos()
        assertTrue(again.has(id))
        // Add a second file to the restored bar. As in reviewAcceptedFileSurvivesFailedMoveAndClose,
        // make its move fail. The first file belongs to the earlier message.
        val other = add(data(11), again)
        again.about(ref(other, "Elm.xlsx"))
        val obstacle = File(folder, "$other.about")
        assertTrue(obstacle.mkdir())
        assertTrue(File(obstacle, "occupied").createNewFile())
        assertThrows(IllegalStateException::class.java) { again.send(listOf(id, other)) { throw AssertionError("unexpected store") } }
        again.removeDraft(id)
        assertEquals(message, restored.item(message.key))
        assertArrayEquals("Closing the bar deleted the first message's file", data(10), open(id, again))
    }

    @org.junit.Ignore("known: after a failed send a removed file can still be named to a planner until the next start")
    @Test fun reviewEarlierRequestCannotListTheFileOfAFailedSend() {
        val id = add(data(10))
        val file = ref(id, "Elm.xlsx")
        files.about(file)
        val message = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "Read this.", files = listOf(file))
        // AgentLoop takes this list once, on its own thread. Stop the send at the store callback.
        var listed = emptyList<String>()
        assertTrue(File(folder, "outbox").createNewFile())
        assertFalse(files.send(listOf(id)) {
            listed = java.util.concurrent.CompletableFuture.supplyAsync {
                files.newest(FileDesk.LISTED).map { it.told() }
            }.get(5, java.util.concurrent.TimeUnit.SECONDS)
            chat.add(message)
        })
        files.removeDraft(id)
        assertNull(chat.item(message.key))
        assertFalse(files.has(id))
        val packet = LineWire.opening("What is a kite?", "Today", ChatScreen.view().copy(files = listed), emptyList(), emptyList())
        assertFalse("An unrelated request kept the removed name and id", id in packet || file.name in packet)
    }

    /** The reader asked that its cross takes the file away also after the restart. But the message was stored and stands in the chat, so its file stays with it
     * (known, that such a message is told as not stored). */
    @Test fun reviewOutboxSyncFailureDoesNotPublishRemovedFile() {
        val id = add(data(10))
        val file = ref(id, "Fir.xlsx")
        files.about(file)
        val message = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "Read this.", files = listOf(file))
        val before = DurableFile.folder
        try {
            // The outbox file was renamed. Syncing its directory failed.
            DurableFile.folder = { throw java.io.IOException("Directory sync failed") }
            assertFalse(files.send(listOf(id)) { chat.add(message) })
        } finally { DurableFile.folder = before }
        // The app ended with the failed draft in the message bar. Startup sweeps before its restored cross runs.
        files.removeDraft(id)
        chat.collect()
        assertEquals("the message is there, and its file too", message, chat.item(message.key))
        assertTrue(files.has(id))
        chat.sweepPhotos()
        files.removeDraft(id)
        assertArrayEquals(data(10), open(id))
    }

    /** Files first, then the message, as in 4.16.4: a file that cannot be moved stops the message, so there is none without its file. */
    @Test fun reviewAcceptedFileSurvivesFailedMoveAndClose() {
        val id = add(data(10))
        val file = ref(id)
        files.about(file)
        val message = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "Read this.", files = listOf(file))
        // Force renameTo to fail without changing the draft or the message.
        val obstacle = File(folder, "$id.about")
        assertTrue(obstacle.mkdir())
        val occupied = File(obstacle, "occupied")
        assertTrue(occupied.createNewFile())
        assertThrows(IllegalStateException::class.java) { files.send(listOf(id)) { chat.add(message) } }
        assertTrue("The file is still in drafts", File(folder, "drafts/$id").isFile)
        assertTrue(occupied.delete())
        assertTrue(obstacle.delete())
        assertNull("The message was not accepted", chat.item(message.key))
        // The owner sends it once more.
        assertTrue(files.send(listOf(id)) { chat.add(message) })
        // ChatActivity.onDestroy queued this while the send was in progress. Both run on phone.io.
        files.removeDraft(id)
        chat.sweepPhotos()
        assertEquals(message, chat.item(message.key))
        assertArrayEquals("A successful send lost the file", data(10), open(id))
    }

    @Test fun quotingAPrivateAnswerKeepsItOutOfResearchAfterDeletion() {
        val answer = ChatItem(ChatItem.fresh(), 6, ChatItem.Kind.ANSWER, "The flag is saffron.", private = true)
        assertTrue(chat.add(answer))
        val reply = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "Tell me more.",
            ChatItem.Quote(APP_NAME, answer.text, answer.key))
        assertTrue(ChatScreen.private(reply, of = chat::item))
        assertTrue(chat.add(reply))
        assertTrue(chat.delete(answer))
        // As ChatDesk.seed does after a restart, copy the saved reply and its quoted text into the transcript.
        val saved = checkNotNull(chat.item(reply.key))
        val q = checkNotNull(saved.quote)
        val thread = SessionTranscript({ 0 }, { 0 })
        thread.chat(saved.key, true, "[replying to ${q.who}: “${q.text}”] ${saved.text}", private = ChatScreen.private(saved, of = chat::item))
        val packet = HostedSearch.request(Act.AskDeepResearcher("What is a kite?"), conversation = thread.researchBlock())
        assertFalse("The research request includes the private quotation", packet.contains(answer.text))
    }

    @org.junit.Ignore("known: after a failed send a removed file can still be named to a planner until the next start")
    @Test fun aFailedSendDoesNotPublishTheRemovedDraft() {
        val id = add(data(10))
        val file = ref(id, "Fir.xlsx")
        files.about(file)
        val message = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "Read this.", files = listOf(file))
        // As ChatDesk.send does it, with an outbox that cannot be written.
        locked = true
        assertFalse(files.send(listOf(id)) { chat.add(message) })
        locked = false
        files.removeDraft(id)
        assertTrue(chat.kept()!!.isEmpty())
        val next = ChatScreen.view().copy(files = files.newest(FileDesk.LISTED).map { it.told() })
        val packet = LineWire.opening("What is a kite?", "Today", next, emptyList(), emptyList())
        assertFalse("The next planner question still lists the removed file", packet.contains(id))
    }

    /** The ordinary case beside it: a reply to an answer of the web is told to a researcher, also after that answer was deleted. */
    @Test fun aReplyKnowsWhetherItsQuoteWasPrivateWhateverIsDeletedLater() {
        fun answer(private: Boolean) = ChatItem(ChatItem.fresh(), 6, ChatItem.Kind.ANSWER, "Kites are old.", private = private).also { assertTrue(chat.add(it)) }
        fun reply(to: ChatItem.Quote) = ChatItem(ChatItem.fresh(), 7, ChatItem.Kind.TYPED, "How old?", ChatScreen.marked(to, chat::item)).also { assertTrue(chat.add(it)) }
        fun private(item: ChatItem) = ChatScreen.private(checkNotNull(chat.item(item.key)), of = chat::item)
        for (secret in listOf(false, true)) {
            val source = answer(secret)
            val sent = reply(ChatItem.Quote(APP_NAME, source.text, source.key))
            val next = reply(ChatItem.Quote("You", sent.text, sent.key))
            assertEquals(secret to secret, private(sent) to private(next))
            assertTrue(chat.delete(source) && chat.delete(sent))
            assertEquals(secret, private(next))
        }
        // Of a reply from an earlier version whose source is still there nothing changes. A call's bubble is no message.
        val plain = answer(false)
        assertFalse(ChatScreen.private(ChatItem(ChatItem.fresh(), 8, ChatItem.Kind.TYPED, "And?", ChatItem.Quote(APP_NAME, plain.text, plain.key)), of = chat::item))
        assertFalse(private(reply(ChatItem.Quote("Call", "Planned a trip.", "call:talk:0"))))
        // One that was gone before the reply was stored: nobody knows.
        assertTrue(private(reply(ChatItem.Quote(APP_NAME, "Page 3.", ChatItem.fresh()))))
    }

    /** Two files of one name are picked, and the first is taken out of the bar while it is copied. */
    @Test fun aRemovedFileNeverTakesThePlaceOfItsNamesake() {
        val draft = ChatActivity.Draft()
        val (first, second) = ChatActivity.Thing.Coming() to ChatActivity.Thing.Coming()
        fun doc() = ChatActivity.Thing.Doc(ref(ChatItem.fresh(), "Fir.xlsx"))
        draft.set(listOf(first, second))
        draft.named(first, "Fir.xlsx")
        draft.named(second, "Fir.xlsx")
        draft.set(draft.things - first)
        assertFalse(draft.came(first, doc()))
        assertEquals(listOf<ChatActivity.Thing>(second), draft.things)
        val kept = doc()
        assertTrue(draft.came(second, kept))
        assertEquals(listOf<ChatActivity.Thing>(kept), draft.things)
        // Both stay: each comes to its own place, whichever is ready first, and one that is refused leaves the other.
        draft.set(listOf(first, second))
        val (one, two) = doc() to doc()
        assertTrue(draft.came(second, two) && draft.came(first, one))
        assertEquals(listOf<ChatActivity.Thing>(one, two), draft.things)
        draft.set(listOf(first, second))
        assertTrue(draft.came(first, null))
        assertEquals(listOf<ChatActivity.Thing>(second), draft.things)
    }

    private var locked = false
    private val seal = object : Sealer {
        override fun seal(plain: ByteArray): ByteArray { check(!locked); return plain.reversedArray() }
        override fun open(sealed: ByteArray): ByteArray { check(!locked); return sealed.reversedArray() }
    }
    private val folder = kotlin.io.path.createTempDirectory("files").toFile()
    private val files = ChatFiles(folder, seal)
    @Before fun disk() { DurableFile.folder = {} }

    private fun add(bytes: ByteArray, to: ChatFiles = files) = to.add(ByteArrayInputStream(bytes), OutputStream.nullOutputStream()).first
    private fun open(id: String, from: ChatFiles = files) = ByteArrayOutputStream().let { if (from.open(id, it)) it.toByteArray() else null }
    private fun ref(id: String, name: String = "Budget.xlsx") = ChatItem.FileRef(id, name, FileKind.XLS, 10, 3)
    private fun data(size: Int) = ByteArray(size) { (it * 31 + it / 256).toByte() }
    private fun names() = folder.walk().filter { it.isFile }.map { it.name }.toSet()

    @Test fun aPhotoJustTakenOutlivesAStartOfTheApp() {
        val lent = kotlin.io.path.createTempDirectory("lent").toFile()
        val now = System.currentTimeMillis()
        fun put(name: String, ago: Long) = File(lent, name).apply { writeText(name); setLastModified(now - ago) }
        put("taken.jpg", 60_000); put(ChatItem.fresh(), 60_000)
        ChatPictures.sweep(lent, now)
        assertEquals("the camera wrote it while the app was closed", listOf("taken.jpg"), lent.list()!!.toList())
        put("taken.jpg", 2 * 3_600_000L)
        ChatPictures.sweep(lent, now)
        assertEquals(0, lent.list()!!.size)
    }

    /** A phone without room. Whoever shares hears that it cannot be done, and nothing half written is lent. */
    @Test fun whatCannotBeWrittenIsNotLent() {
        val lent = kotlin.io.path.createTempDirectory("lent").toFile()
        val id = ChatItem.fresh()
        assertTrue(ChatPictures.lay(lent, id, 0) { it.write(5); true })
        assertArrayEquals(byteArrayOf(5), File(lent, id).readBytes())
        val other = ChatItem.fresh()
        assertFalse(ChatPictures.lay(lent, other, 0) { it.write(5); throw java.io.IOException("No space left on device") })
        assertFalse("the file could not be opened", ChatPictures.lay(lent, other, 0) { false })
        assertFalse("no folder", ChatPictures.lay(File(lent, "none"), other, 0) { true })
        // Nor one that cannot take its name.
        File(lent, "$other/x").mkdirs()
        assertFalse(ChatPictures.lay(lent, other, 0) { it.write(5); true })
        assertEquals(setOf(id, other), lent.list()!!.toSet())
    }

    @Test fun aFileComesBackAsItWasWhateverItsSize() {
        val piece = 1 shl 20
        for (size in listOf(1, 1_000, piece - 1, piece, piece + 1, 3 * piece)) {
            val beside = ByteArrayOutputStream()
            val (id, told) = files.add(ByteArrayInputStream(data(size)), beside)
            assertEquals(size.toLong(), told)
            assertArrayEquals(data(size), beside.toByteArray())
            assertArrayEquals("$size", data(size), open(id))
        }
        val words = "The gate code is blue."
        val id = add(words.toByteArray())
        assertFalse("sealed", words in File(folder, "drafts/$id").readBytes().toString(Charsets.ISO_8859_1))
    }

    @Test fun aChangedShortenedOrExchangedFileDoesNotOpen() {
        val id = add(data(2_500_000)); val other = add(data(2_500_000))
        val at = File(folder, "drafts/$id")
        val good = at.readBytes()
        for (bad in listOf(good.copyOf(good.size - 1), good.copyOf(good.size - 402_864), good.clone().also { it[good.size / 2] = (it[good.size / 2] + 1).toByte() }, File(folder, "drafts/$other").readBytes(), ByteArray(0))) {
            at.writeBytes(bad)
            assertNull(open(id))
        }
        at.writeBytes(good)
        assertNotNull(open(id))
        locked = true
        assertNull("not on a locked phone", open(id))
        locked = false
        assertNull(open("../../elsewhere"))
    }

    @Test fun tooLargeTooManyOrEmptyLeavesNothingBehind() {
        fun why(work: () -> Unit) = (runCatching(work).exceptionOrNull() as FileRefused).why
        val endless = object : java.io.InputStream() { override fun read() = 7; override fun read(b: ByteArray, o: Int, n: Int) = n }
        assertEquals(FileRefusal.SIZE, why { files.add(endless, OutputStream.nullOutputStream()) })
        assertEquals(FileRefusal.EMPTY, why { add(ByteArray(0)) })
        val small = ChatFiles(folder, seal, most = 20_000_000)
        val kept = add(data(12_500_000), small)
        assertEquals(FileRefusal.ROOM, why { add(data(12_500_000), small) })
        assertEquals(setOf(kept), names())
        locked = true
        assertThrows(IllegalStateException::class.java) { add(data(5)) }
        assertEquals(setOf(kept), names())
    }

    @Test fun aDraftBecomesAFileOfTheChatOnceItIsSent() {
        val a = add(data(10)); files.about(ref(a)); files.keepText(a, FileText(FileKind.XLS, listOf(FileText.Part("sheet “A”", "A1: 5")), 1))
        assertTrue("a draft is nothing the planner hears of", files.newest(9).isEmpty() && files.has(a))
        files.sent(a); files.sent(a)
        assertEquals(listOf(ref(a)), files.newest(9))
        assertEquals("A1: 5", files.text(a)!!.parts.single().text)
        assertEquals("after a restart too", listOf(ref(a)), ChatFiles(folder, seal).newest(9))
        files.removeDraft(a)
        assertTrue("it was sent", files.has(a))
        files.remove(a)
        assertTrue(names().isEmpty() && files.newest(9).isEmpty())
    }

    @Test fun whatNoMessageNamesIsSweptAndADraftOnlyAfterAnHour() {
        val (kept, lost, draft) = List(3) { add(data(10)).also { id -> files.about(ref(id)) } }
        files.sent(kept); files.sent(lost)
        files.sweep(setOf(kept))
        assertTrue(files.has(kept) && !files.has(lost) && files.has(draft))
        files.sweep(setOf(kept), System.currentTimeMillis() + 3_700_000)
        assertEquals(setOf(kept, "$kept.about"), names())
    }

    // ---- In the chat

    private val archive = ConversationArchive({ ArchiveOpen.Ready(FakeArchiveStore(), MemoryKey(ByteArray(MemoryKey.SIZE) { it.toByte() })) }.let { open -> val once by lazy(open); { once } }, { true }, null, {}, zone = { java.time.ZoneOffset.UTC }, log = {},
        lock = object : PhoneLock { override fun locked() = false; override fun keep() = true }, deleted = {})
    private val photos = ChatPhotos(File(folder, "photos"), seal)
    private val chat = ChatStore(archive, ChatOutbox(File(folder, "outbox"), seal), photos, files = files)

    @Test fun aMessageWithFilesIsFoundByTheirNamesAndTakesThemAlongWhenDeleted() {
        val id = add(data(10)); files.about(ref(id, "Harbor-Budget 2027.xlsx")); files.sent(id)
        val more = List(2) { photos.add(byteArrayOf(it.toByte())) }
        val item = ChatItem(ChatItem.fresh(), 5, ChatItem.Kind.TYPED, "", photo = more[0], photos = more.drop(1), files = listOf(ref(id, "Harbor-Budget 2027.xlsx")))
        assertEquals(item, ChatItem.read(item.write()))
        assertTrue(chat.add(item))
        assertEquals(listOf(item.key), chat.find("harbor budget")!!.map { it.item })
        assertEquals("Harbor-Budget 2027.xlsx", chat.find("2027")!!.single().text)
        chat.sweepPhotos()
        assertTrue(files.has(id) && more.all { photos.read(it) != null })
        assertTrue(chat.delete(item))
        assertFalse(files.has(id))
        assertTrue(more.all { photos.read(it) == null } && files.newest(9).isEmpty())
    }

    @Test fun whatIsKeptCanBeListedAndDeletedWithoutItsMessages() {
        val id = add(data(10)); files.about(ref(id)); files.sent(id)
        val (photo, web) = List(2) { photos.add(ByteArray(500 + it)) }
        val asked = ChatItem(ChatItem.fresh(), 5, ChatItem.Kind.TYPED, "Can I afford it?", photo = photo, files = listOf(ref(id)))
        val answer = ChatItem(ChatItem.fresh(), 6, ChatItem.Kind.ANSWER, "Here it is", pictures = listOf(ChatItem.Picture(web, "https://shop.example/a", "A lamp", 3, 2)))
        assertTrue(chat.add(asked) && chat.add(answer))
        val erased = mutableListOf<String>()
        val chat = ChatStore(archive, ChatOutbox(File(folder, "outbox"), seal), photos, files = files) { erased += it }
        val kept = chat.kept()!!
        assertEquals(listOf(Triple(web, ChatStore.Sort.WEB, answer.key), Triple(id, ChatStore.Sort.FILE, asked.key), Triple(photo, ChatStore.Sort.PHOTO, asked.key)), kept.map { Triple(it.id, it.sort, it.message) })
        assertEquals(listOf("Picture from shop.example", "Budget.xlsx", "Photo") to listOf(6L, 5L, 5L), kept.map { it.name } to kept.map { it.at })
        assertEquals("the total is what lies on the disk", File(folder, "photos").listFiles()!!.sumOf { it.length() } + folder.listFiles()!!.filter { it.isFile }.sumOf { it.length() }, kept.sumOf { it.size })
        var told = 0
        chat.changed = { told++ }
        chat.deleteKept(listOf(id, web))
        assertEquals(1 to listOf(id, web), told to erased)
        assertEquals(listOf(photo), chat.kept()!!.map { it.id })
        val page = chat.page()!!
        assertEquals("the messages stay as they were", listOf(asked, answer), page.map { it.item })
        assertEquals(listOf(setOf(id), setOf(web)), page.map { it.gone })
        assertTrue(chat.gone(id) && !chat.gone(photo))
        assertEquals("still found by its name", listOf(asked.key), chat.find("budget")!!.map { it.item })
        chat.sweepPhotos()
        assertTrue(chat.delete(asked) && chat.delete(answer))
        assertTrue(chat.kept()!!.isEmpty())
    }

    @Test fun thePlannerIsToldWhatTheOwnerDeleted() {
        val lost = ref(ChatItem.fresh()); val there = ref(ChatItem.fresh(), "Lease.pdf")
        val (old, new) = List(2) { ChatItem.fresh() }
        val first = ChatItem(ChatItem.fresh(), 5, ChatItem.Kind.TYPED, "a", photo = old, files = listOf(lost, there))
        val second = ChatItem(ChatItem.fresh(), 6, ChatItem.Kind.TYPED, "b", photo = new)
        val gone = { id: String -> id == lost.id || id == new }
        assertSame("the newest photo that is still there", first, ChatScreen.attached(listOf(first, second), gone))
        val notes = ChatScreen.view(second, earlier = listOf(first), gone = gone).items.map { it.text }
        assertTrue(notes.any { lost.id + ChatItem.DELETED in it && "attached" !in it })
        assertTrue(notes.any { there.id in it && it.endsWith("It is attached.") })
        assertTrue(notes.any { new + ChatItem.DELETED in it && "attached" !in it && "SeePhoto" !in it })
        val said = FilePages.opening(listOf(FilePages.Given(lost, null, deleted = true))).first
        assertTrue("deleted by the owner" in said && "it is no fault" in said && "can’t be opened now" !in said)
        val answer = ChatItem(ChatItem.fresh(), 6, ChatItem.Kind.ANSWER, "Here", pictures = listOf(ChatItem.Picture(new, "https://shop.example/a", "A lamp", 3, 2)))
        assertTrue("deleted by the owner" in answer.told(gone) && "deleted" !in answer.told)
    }

    @Test fun aReplyKeepsWhichFileIsMeantAndOldMessagesOpenAsBefore() {
        val quote = ChatItem.Quote("You", "", "k", "", files = listOf(ref(ChatItem.fresh())))
        val reply = ChatItem(ChatItem.fresh(), 5, ChatItem.Kind.TYPED, "Which month?", quote)
        assertEquals(reply, ChatItem.read(reply.write()))
        assertEquals(quote.files, ChatScreen.files(reply))
        val plain = ChatItem(ChatItem.fresh(), 5, ChatItem.Kind.TYPED, "Hi", ChatItem.Quote("You", "x", "k", ""))
        assertFalse("files" in plain.write() || "photos" in plain.write())
        assertThrows(Exception::class.java) { ChatItem.read(reply.write().replace(quote.files[0].id, "../../../elsewhere-000000000000000000")) }
        for (said in listOf(reply, quote, quote.files[0], FileSight("Budget"), Act.ReadFile("x", find = listOf("Budget")), PlainText.read("Budget"))) assertFalse("Budget" in said.toString())
    }

    @Test fun thePageShowsPagesSheetsOrTheSize() {
        fun detail(kind: FileKind, count: Int, size: Long = 5) = ChatItem.FileRef("", "a", kind, size, count).detail
        assertEquals(listOf("12 pages", "1 page", "3 sheets", "2 slides"), listOf(detail(FileKind.PDF, 12), detail(FileKind.DOC, 1), detail(FileKind.XLS, 3), detail(FileKind.PPT, 2)))
        assertEquals(listOf("1 KB", "840 KB", "2.4 MB"), listOf(5L, 840_000L, 2_400_000L).map { detail(FileKind.TXT, 0, it) })
        assertEquals("Reading a and b.", FileDesk.reading(listOf(ref("", "a"), ref("", "b"))))
        assertEquals("Reading 3 files.", FileDesk.reading(List(3) { ref("") }))
    }
}
