package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What goes out comes in again as it was, once, and a file that is not whole changes nothing. */
class DataCopyTest {
    @get:Rule val temp = TemporaryFolder()
    private val day = 86_400_000L
    private val noon = 1_798_286_400_000 // December 26, 2026, 12:00 UTC
    private fun picture(n: Int, size: Int = 60) = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()) + ByteArray(size) { (it * 7 + n).toByte() }

    @Before fun disk() { DurableFile.folder = {} }
    @Before @After fun noShortcuts() { Shortcuts.remove(Shortcuts.custom) }

    /** One phone with stores of its own. */
    private inner class Phone(name: String) {
        val folder: File = File(temp.root, name).apply { mkdirs() }
        var locked = false
        var on = true
        var sealing: (ByteArray) -> Unit = {}
        /** Throws for what cannot be read, on a phone that is not locked. */
        var opening: (ByteArray) -> Unit = {}
        val seal = object : Sealer {
            override fun seal(plain: ByteArray): ByteArray { check(!locked); sealing(plain); return byteArrayOf(9) + plain }
            override fun open(sealed: ByteArray): ByteArray { check(!locked); return sealed.copyOfRange(1, sealed.size).also(opening) }
        }
        val disk = FakeArchiveStore()
        var opened: (ByteArray) -> Boolean = { true }
        var running = emptySet<String>()
        var open: String? = null
        val photos = ChatPhotos(File(folder, "photos"), seal)
        val files = ChatFiles(File(folder, "files"), seal)
        lateinit var archive: ConversationArchive
        lateinit var chat: ChatStore
        lateinit var book: PersonalMemory
        lateinit var copy: DataCopy
        init { restart() }
        fun restart() {
            archive = ConversationArchive({ if (locked) ArchiveOpen.Unavailable("locked", true) else ArchiveOpen.Ready(disk, MemoryKey(ByteArray(MemoryKey.SIZE) { (it + folder.name.length).toByte() })) }, { true }, null, { it() },
                zone = { ZoneOffset.UTC }, log = {}, lock = object : PhoneLock { override fun locked() = locked; override fun keep() = !locked })
            chat = ChatStore(archive, ChatOutbox(File(folder, "outbox"), seal), photos, files = files)
            book = PersonalMemory(File(folder, "memory"), seal, { on }, { noon }) { name -> if (name == "Mai Tran") listOf(SavedContact("k-" + folder.name, "Mai Tran", "+14155550134")) else emptyList() }
            copy = DataCopy(archive, chat, photos, files, book, live = { open }, known = { running }, opens = { opened(it) }, zone = { ZoneOffset.UTC }, now = { noon + 3 * day },
                limits = DataFile.Limits(file = 5_000_000, whole = 3_000_000, entries = 60, picture = 200_000, piece = 400_000))
        }

        fun item(at: Long, kind: ChatItem.Kind, text: String, change: (ChatItem) -> ChatItem = { it }) = change(ChatItem(ChatItem.fresh(), at, kind, text)).also { assertTrue(chat.add(it)) }
        fun call(at: Long, vararg said: String, summary: String? = null): String {
            var t = 0L
            val talk = SessionTranscript({ at }, { t })
            said.forEachIndexed { i, words -> if (i % 2 == 0) talk.owner(words) else talk.airhand(words); t += 4_000 }
            archive.save(talk.snapshot(), summary?.let { SessionTranscript.Summary(it, listOf(SessionTranscript.Carried("The lamp costs $31.25", 2)), said.size) })
            return talk.storeKey()
        }

        fun out(without: Map<DataKind, Set<String>> = emptyMap(), alive: () -> Boolean = { true }) = ByteArrayOutputStream().also { copy.write(it, copy.own(), without, alive) {} }.toByteArray()
        fun check(file: ByteArray, alive: () -> Boolean = { true }) = copy.check(ByteArrayInputStream(file), alive)
        fun bring(file: ByteArray, without: Map<DataKind, Set<String>> = emptyMap(), alive: () -> Boolean = { true }): DataCopy.Found =
            check(file).also { copy.bring({ ByteArrayInputStream(file) }, it, without, alive) {} }

        /** All that is on the disk, and the shortcuts. */
        fun state() = listOf(disk.sessions.values.map { it.key to it.entries }, disk.rows.size, disk.chat.keys.toList(), disk.entryIndex.size, disk.summaryIndex.size, Shortcuts.custom,
            folder.walkTopDown().filter { it.isFile }.map { it.path to it.readBytes().toList() }.toList().sortedBy { it.first })
        /** What the owner sees. */
        fun seen() = listOf(chat.page(count = 1_000)!!.map { b -> b.item?.let { it.copy(private = false, quote = it.quote?.copy(private = null)) } ?: b.call!!.let { Triple(it.key, it.seconds, it.text) } },
            archive.list()!!.map { listOf(it.key, it.started, it.ended, it.firstLine, archive.read(it.id) { at -> "$at" }) },
            book.list().map { listOf(it.description, it.short, it.at, it.person?.name, book.photo(it)?.bytes?.toList()) })
    }

    /** Every kind of thing once. */
    private fun full(name: String = "old") = Phone(name).apply {
        noShortcuts()
        call(noon - day, "What does the harbor blue lamp cost? “Quoted” & <b>marked</b> 🏮", "It costs $31.25.\nSee https://example.org/lamps?a=1&b=2.", summary = "Compared lamps. The blue one costs $31.25.")
        call(noon - 9 * day, "Good night")
        val photo = photos.add(picture(1)); val second = photos.add(picture(2)); val web = photos.add(picture(3)); val lost = photos.add(picture(4))
        val asked = item(noon, ChatItem.Kind.TYPED, "Does it come in blue? 👩‍🚀 \"yes\" \\ 'no'\n\tTab") { it.copy(photo = photo, photos = listOf(second, lost)) }
        photos.remove(lost)
        item(noon + 1_000, ChatItem.Kind.ANSWER, "**Yes**, see [the guide](https://example.org/guide) or https://example.org/x.\n- one\n  - two") { it.copy(to = asked.key, pictures = listOf(ChatItem.Picture(web, "https://shop.example/a?b=1&c=<2>", "A lamp", 3, 2)), webAnswer = true) }
        // Three things of one moment keep their order.
        for (words in listOf("first", "second", "third")) item(noon + 2_000, ChatItem.Kind.FROM_CALL, words)
        val taken = item(noon + 3_000, ChatItem.Kind.TYPED, "And the bulb?") { it.copy(quote = ChatItem.Quote("SpokenHand", "Yes", asked.key)) }
        assertTrue(chat.add(ChatItem.cancelled(taken, noon + 4_000)))
        item(noon + 2 * day, ChatItem.Kind.TYPED, "x".repeat(20_000) + " 🏮 end")
        item(noon + 2 * day + 5, ChatItem.Kind.FAILED, "The connection was lost.")
        book.remember(PersonalFact("wife", "Mai Tran", SavedContact("k-old", "Mai Tran", "+14155550134"), at = noon - day))
        book.remember(PersonalFact("fact", "Parked on level 3 🚗", short = true), picture = picture(5))
        book.remember(PersonalFact("preference", "black coffee"))
        assertNull(Shortcuts.add("Lights out", Shortcuts.Action.HOME)); assertNull(Shortcuts.add("Mail", Shortcuts.Action.OPEN_APP, "Gmail"))
    }

    @Test fun everyKindOfThingComesBackAsItWas() {
        val old = full()
        val before = old.seen()
        val words = Shortcuts.custom
        val file = old.out()
        assertEquals(listOf(4, 3, 2), DataKind.entries.map { old.copy.own().rows(it)!!.size })
        noShortcuts()
        val new = Phone("another")
        val found = new.bring(file)
        assertTrue(DataKind.entries.all { kind -> found.rows(kind).all { it.free } })
        assertEquals("the same lists there and here", DataKind.entries.map { k -> old.copy.own().rows(k)?.map { it.title to it.detail }.takeIf { k != DataKind.WORDS } }, DataKind.entries.map { k -> found.rows(k).map { it.title to it.detail }.takeIf { k != DataKind.WORDS } })
        before.zip(new.seen()).forEachIndexed { part, (was, now) -> (was as List<*>).zip(now as List<*>).forEach { (a, b) -> assertEquals("$part", a, b); assertEquals((a as? ChatItem)?.write(), (b as? ChatItem)?.write()) } }
        assertEquals(before, new.seen())
        assertEquals(words, Shortcuts.custom)
        for (q in listOf("harbor blue", "bulb", "first", "lamp")) assertEquals(q, old.chat.find(q)!!.map { Triple(it.at, it.who, it.text) }, new.chat.find(q)!!.map { Triple(it.at, it.who, it.text) })
        val asked = new.chat.page()!!.first { it.item?.photos?.isNotEmpty() == true }
        assertArrayEquals(picture(1), new.photos.read(asked.item!!.photo))
        assertEquals("what was deleted before stays a deleted photo", setOf(asked.item.photos[1]), asked.gone)
        // The link is made anew from this phone's own contacts.
        assertEquals("k-another", new.book.list().single { it.key == "wife" }.person!!.lookup)
        // After a restart nothing of it is swept away.
        new.restart(); new.chat.sweepPhotos()
        assertEquals(before, new.seen())
        assertEquals(3, File(new.folder, "photos").list()!!.size)
    }

    @Test fun theSameFileTwiceAddsNothing() {
        val old = full()
        val file = old.out()
        assertTrue("on the phone it comes from, too", DataKind.entries.all { k -> old.check(file).rows(k).none { it.free } })
        val new = Phone("another")
        new.bring(file)
        val once = new.state()
        val again = new.bring(file)
        assertTrue(DataKind.entries.all { k -> again.rows(k).all { it.state == DataRow.State.HERE } })
        assertEquals(once, new.state())
    }

    @Test fun whatIsPartlyThereIsCompletedAndTheRestStays() {
        val old = Phone("old")
        val first = old.item(noon, ChatItem.Kind.TYPED, "Which lamp?")
        val answer = old.item(noon + 1, ChatItem.Kind.ANSWER, "The blue one.") { it.copy(to = first.key) }
        old.call(noon - day, "One"); old.call(noon - 2 * day, "Two")
        old.book.remember(PersonalFact("fact", "Nora likes tulips")); old.book.remember(PersonalFact("home", "1 Old Road")); old.book.remember(PersonalFact("fact", "I can't eat walnuts"))
        val file = old.out()
        val new = Phone("new")
        val mine = first.copy(text = "Which lamp? As it is here.")
        assertTrue(new.chat.add(mine))
        new.book.remember(PersonalFact("home", "2 New Road")); new.book.remember(PersonalFact("fact", "Nora likes tulips", short = true))
        val here = new.book.list()
        val found = new.check(file)
        assertEquals(listOf("Different on this phone", "Already here", "Long term").sorted(), found.rows(DataKind.FACTS).map { it.detail }.sorted())
        val two = found.rows(DataKind.TALKS).single { it.title == "Two" }.id
        new.bring(file, mapOf(DataKind.TALKS to setOf(two)))
        val mark = Phone("mark").apply { assertTrue(chat.add(first) && chat.add(ChatItem.cancelled(first, noon + 9))) }.out()
        assertFalse("nor taken back", new.check(mark).rows(DataKind.TALKS).single().free)
        assertEquals("never replaced", listOf(mine, answer), new.chat.page()!!.mapNotNull { it.item })
        assertEquals("what was unticked is not there", listOf("One"), new.archive.list()!!.map { it.firstLine })
        assertEquals(listOf("I can't eat walnuts") + here.map { it.value }, new.book.list().map { it.value })
    }

    @Test fun whatTheOwnerUnticksIsNotInTheFileAndNothingElseIsEither() {
        val old = full()
        val own = old.copy.own()
        val lamp = own.rows(DataKind.TALKS)!!.single { it.title.startsWith("Compared") }
        val file = old.out(mapOf(DataKind.TALKS to setOf(lamp.id), DataKind.FACTS to own.rows(DataKind.FACTS)!!.map { it.id }.toSet(), DataKind.WORDS to setOf("Mail")))
        val parts = parts(file)
        val data = String(parts.getValue("data.json"))
        assertFalse("Compared" in data || "level 3" in data || "Gmail" in data)
        assertTrue("Lights out" in data)
        assertEquals("the photo of a memory stays out with it", 3, parts.keys.count { it.startsWith("pictures/") })
        assertEquals(setOf("app", "format", "made", "pictures", "conversations", "memories", "own_shortcuts"), EngineJson.read(data)!!.keys)
        // A contact's number and key stay on the phone.
        assertFalse("5550134" in String(full("other").out(), Charsets.ISO_8859_1))
    }

    @Test fun aCallThatIsNotOverIsNoConversationYet() {
        val old = Phone("old")
        old.open = old.call(noon, "Still talking")
        old.call(noon - day, "Over")
        assertEquals(listOf("Over"), old.copy.own().rows(DataKind.TALKS)!!.map { it.title })
        val file = Phone("two").apply { call(noon, "Hello") }.let { it.running = it.disk.sessions.values.map { s -> s.key }.toSet(); it.out() to it.running }
        val new = Phone("new").apply { running = file.second }
        assertFalse("the app still knows it", new.check(file.first).rows(DataKind.TALKS).single().free)
    }

    /** What is held back from the models and the logs is so after the import, also when what it rests on is not there. */
    @Test fun privateMessagesAndTheirRepliesStayPrivateAfterImport() {
        val old = Phone("old")
        val file = ChatItem.FileRef(ChatItem.fresh(), "Budget.xlsx", FileKind.XLS, 2_000, 3)
        val asked = old.item(noon - day, ChatItem.Kind.TYPED, "What do we spend?") { it.copy(files = listOf(file)) }
        val answer = old.item(noon - day + 1, ChatItem.Kind.ANSWER, "On rent.") { it.copy(to = asked.key) }
        val saved = old.item(noon, ChatItem.Kind.ANSWER, "Nora’s number is in Contacts.") { it.copy(private = true) }
        val reply = old.item(noon + 1, ChatItem.Kind.TYPED, "And why?") { it.copy(quote = ChatItem.Quote("SpokenHand", "On rent.", answer.key)) }
        val open = old.item(noon + 2, ChatItem.Kind.TYPED, "How tall is the lamp?")
        assertEquals(listOf(true, true, true, true, false), listOf(asked, answer, saved, reply, open).map { ChatScreen.private(it, of = old.chat::item) })
        // Only the second day: the message with the file, on which the reply rests, is not in the file.
        val rent = old.copy.own().rows(DataKind.TALKS)!!.single { it.title.startsWith("What do") }.id
        val new = Phone("new")
        new.bring(old.out(mapOf(DataKind.TALKS to setOf(rent))))
        assertNull(new.chat.item(answer.key))
        assertEquals(listOf(true, true, false), listOf(saved, reply, open).map { ChatScreen.private(new.chat.item(it.key)!!, of = new.chat::item) })
        val all = Phone("all").apply { bring(old.out()) }
        assertEquals(listOf(true, true, true, true, false), listOf(asked, answer, saved, reply, open).map { ChatScreen.private(all.chat.item(it.key)!!, of = all.chat::item) })
        assertTrue("\"private\":true" in String(parts(old.out()).getValue("data.json")))
    }

    /** The second one: a file that is not in the export keeps its name in both pages. */
    @Test fun aFileThatIsNotInTheExportKeepsItsName() {
        val old = Phone("old")
        val id = old.files.add(ByteArrayInputStream(ByteArray(10)), java.io.OutputStream.nullOutputStream()).first
        val there = ChatItem.FileRef(id, "Budget <2027>.xlsx", FileKind.XLS, 2_000, 3)
        old.files.about(there); old.files.sent(id)
        val gone = ChatItem.FileRef(ChatItem.fresh(), "Lease.pdf", FileKind.PDF, 2_000, 12)
        val asked = old.item(noon, ChatItem.Kind.TYPED, "") { it.copy(files = listOf(there, gone)) }
        assertEquals("Budget <2027>.xlsx, Lease.pdf", old.copy.own().rows(DataKind.TALKS)!!.single().title)
        val file = old.out()
        val page = String(parts(file).getValue("SpokenHand.html"))
        assertTrue("Budget &lt;2027&gt;.xlsx<small>3 sheets · The file itself is not in this export</small>" in page)
        assertTrue("Lease.pdf<small>Deleted</small>" in page)
        val new = Phone("new").apply { bring(file) }
        val bubble = new.chat.page()!!.single()
        assertEquals(asked.files, bubble.item!!.files)
        assertEquals(setOf(there.id, gone.id), bubble.gone)
    }

    // ---- After the review

    @Test fun aReplyDoesNotCarryOutWhatTheOwnerLeftOut() {
        val old = Phone("old")
        val sheet = ChatItem.FileRef(ChatItem.fresh(), "Budget.xlsx", FileKind.XLS, 2_000, 3)
        val asked = old.item(noon - day, ChatItem.Kind.TYPED, "The gate code is tulip") { it.copy(files = listOf(sheet)) }
        val call = old.call(noon - 3 * day, "Hello", "The ferry leaves at nine")
        val reply = old.item(noon, ChatItem.Kind.TYPED, "And tomorrow?") { it.copy(quote = ChatItem.Quote("You", asked.text, asked.key, files = asked.files)) }
        val other = old.item(noon + 1, ChatItem.Kind.TYPED, "When?") { it.copy(quote = ChatItem.Quote("Call", "The ferry leaves at nine", "call:$call")) }
        fun quotes(file: ByteArray) = Phone("new" + old.disk.chat.size + file.size).apply { bring(file) }.let { new -> listOf(reply, other).map { new.chat.item(it.key)!! } to new }
        fun left(title: String) = mapOf(DataKind.TALKS to setOf(old.copy.own().rows(DataKind.TALKS)!!.single { it.title == title }.id))
        assertEquals("in another conversation of the file they stay", listOf(asked.text, "The ferry leaves at nine"), quotes(old.out()).first.map { it.quote?.text })

        fun without(file: ByteArray) {
            for (part in listOf("data.json", "SpokenHand.html")) String(parts(file).getValue(part)).let { assertFalse(part, "tulip" in it || "Budget" in it || sheet.id in it); assertTrue("And tomorrow?" in it) }
            val (now, new) = quotes(file)
            assertEquals(listOf(null, "The ferry leaves at nine"), now.map { it.quote?.text })
            assertEquals("still held back", listOf(true, false), now.map { ChatScreen.private(it, of = new.chat::item) })
        }
        without(old.out(left(asked.text)))
        assertFalse("ferry" in String(parts(old.out(left("Hello"))).getValue("data.json")))
        // Deleted since the page was opened, and before.
        val own = old.copy.own()
        assertTrue(old.chat.delete(asked))
        without(ByteArrayOutputStream().also { old.copy.write(it, own, emptyMap(), { true }) {} }.toByteArray())
        without(old.out())
    }

    @Test fun nothingGoesMissingInSilence() {
        val old = full()
        old.locked = true
        val seen = old.copy.own()
        old.locked = false
        val whole = parts(old.out())
        val again = ByteArrayOutputStream()
        assertEquals("a photo the owner deleted is not missing", 0, old.copy.write(again, seen, emptyMap(), { true }) {})
        assertEquals("what could not be read is read again", whole.keys, parts(again.toByteArray()).keys)
        assertTrue("black coffee" in String(parts(again.toByteArray()).getValue("data.json")))
        old.opening = { if ("coffee" in String(it)) throw java.io.IOException() }
        assertThrows(DataClosed::class.java) { old.copy.write(ByteArrayOutputStream(), seen, emptyMap(), { true }) {} }

        old.opening = { if (it.contentEquals(picture(1)) || it.contentEquals(picture(5))) throw java.io.IOException() }
        val less = ByteArrayOutputStream()
        assertEquals("one of the chat and one of Memory", 2, old.copy.write(less, old.copy.own(), emptyMap(), { true }) {})
        assertEquals(2, Regex("It couldn’t be read").findAll(String(parts(less.toByteArray()).getValue("SpokenHand.html"))).count())
        noShortcuts()
        assertEquals("the file is finished", listOf(4, 3, 2), Phone("new").bring(less.toByteArray()).let { found -> DataKind.entries.map { found.rows(it).size } })
        fun note(missing: Int) = DataDesk.exported("a.zip", missing).let { listOf(it.title, it.words, it.good) }
        assertEquals(listOf("Exported", "a.zip is where you saved it.", true), note(0))
        assertEquals(listOf("Exported, but 1 picture is missing", "It couldn’t be read.", false), note(1))
        assertEquals(listOf("Exported, but 2 pictures are missing", "They couldn’t be read.", false), note(2))
        assertTrue("missing = copy.write(" in AppSource.text("DataDesk") && "exported(name, missing)" in AppSource.text("DataDesk"))
    }

    @Test fun thePageHasTheWholeAnswerFromAnOlderVersion() {
        val old = Phone("old")
        val talk = SessionTranscript({ noon }, { 0L })
        talk.owner("Which lamp?")
        old.archive.save(talk.snapshot())
        val id = old.disk.sessions.keys.single()
        fun put(n: Int, said: String, full: String) = MemoryKey(ByteArray(MemoryKey.SIZE) { (it + 3).toByte() }).let { key -> old.disk.putEntries(id, listOf(NewEntry(n, noon + n, false, "RESEARCH", false, "", key.seal(said), key.seal(full), key.entryDoc(said, full)))) }
        put(2, "The blue one.", "**The blue one** is best, see [the test](https://example.org/test).\n- <b>31</b> dollars")
        put(3, "Only this.", "Only this.\n")
        val page = String(parts(old.out()).getValue("SpokenHand.html"))
        assertTrue(page, "<div class=\"t\" dir=\"auto\">The blue one.</div><div class=\"t\" dir=\"auto\"><b>The blue one</b> is best, see <a rel=\"noreferrer\" href=\"https://example.org/test\">the test</a>.\n• &lt;b&gt;31&lt;/b&gt; dollars</div>" in page)
        assertEquals("the same is not said twice", 1, Regex("Only this").findAll(page).count())
    }

    @Test fun anImportedThingThatIsDeletedStaysDeleted() {
        val file = full().out()
        noShortcuts()
        val new = Phone("new").apply { bring(file) }
        new.chat.page(count = 1_000)!!.forEach { b -> assertTrue(if (b.item != null) new.chat.delete(b.item) else new.archive.delete(b.call!!.row)) }
        new.book.eraseAll()
        new.restart(); new.chat.sweepPhotos(); new.chat.collect()
        assertTrue(new.chat.page()!!.isEmpty() && new.archive.list()!!.isEmpty() && new.book.list().isEmpty())
        assertEquals(0, File(new.folder, "photos").list()!!.size + File(new.folder, "memory-photos").list().orEmpty().size)
        assertEquals("only the mark of a message that was taken back was never a bubble", 0, new.disk.chat.size)
    }

    /** The app was called AirHands until December 30, 2026: then the page in the file and the one who is quoted had that name. */
    @Test fun aFileWithTheFormerNameIsTakenWhole() {
        val file = full().out()
        noShortcuts()
        val former = zip(*parts(file).map { (name, bytes) -> if (name.startsWith("pictures/")) name to bytes else name.replace("SpokenHand", "AirHands") to String(bytes).replace("SpokenHand", "AirHands").toByteArray() }.toTypedArray())
        assertTrue("AirHands.html" in parts(former) && "SpokenHand.html" !in parts(former) && "\"app\":\"AirHands\"" in String(parts(former).getValue("data.json")))
        fun seen(phone: Phone) = listOf(phone.chat.page(count = 1_000)!!.map { it.item?.write() ?: it.id }, phone.archive.list()!!.map { it.key }, phone.book.list().map { it.value }, Shortcuts.custom.toList())
        val now = seen(Phone("now").apply { bring(file) })
        assertTrue(now.none { it.isEmpty() })
        noShortcuts()
        val new = Phone("new").apply { bring(former) }
        assertEquals(now, seen(new))
        assertEquals(listOf(APP_NAME), new.chat.page(count = 1_000)!!.mapNotNull { it.item?.quote?.who })
        assertThrows("one page, not both", BadData::class.java) { new.check(zip("data.json" to data().toByteArray(), "AirHands.html" to ByteArray(3), "SpokenHand.html" to ByteArray(3))) }
    }

    // ---- Memory and shortcuts keep their own rules

    @Test fun memoryRefusesWhatItNeverKeepsAndWhenItIsOff() {
        fun fact(value: String, key: String = "fact") = mapOf("key" to key, "value" to value, "short" to false, "at" to noon, "photo" to "")
        val bad = listOf(fact("My key is " + "sk-" + "a1".repeat(12)), fact("My card is 4111 1111 1111 1111"), fact("The door’s PIN code is 4711"), fact("My password is tulip"), fact(" "), fact("a".repeat(301)), fact("a\u202Eb"),
            fact("tap the button", "wife"), fact("something", "neighbour"))
        val file = zip(data(memories = bad + fact("I can't eat walnuts") + fact("I can't eat walnuts")))
        val new = Phone("new")
        val rows = new.check(file).rows(DataKind.FACTS)
        assertEquals(bad.size, rows.count { it.state == DataRow.State.REFUSED })
        assertEquals(1, rows.count { it.free })
        new.bring(file)
        assertEquals(listOf("I can't eat walnuts"), new.book.list().map { it.value })
        val off = Phone("off").apply { on = false }
        assertTrue(off.check(file).rows(DataKind.FACTS).none { it.free })
        off.bring(file)
        assertTrue(off.book.list().isEmpty())
        // Off, it still goes out.
        val old = full().apply { on = false }
        assertEquals(3, old.copy.own().rows(DataKind.FACTS)!!.size)
        assertTrue("black coffee" in String(parts(old.out()).getValue("data.json")))
    }

    @Test fun shortcutsPassTheChecksOfSetup() {
        fun word(phrase: String, app: String = "", action: String = "HOME") = mapOf("phrase" to phrase, "action" to action, "app" to app)
        val file = zip(data(shortcuts = listOf(word("Stop"), word("cancel"), word("  "), word("mail", action = "OPEN_APP"), word("Go away"), word("go away!"), word("Lights out"))))
        assertNull(Shortcuts.add("lights out", Shortcuts.Action.BACK))
        val new = Phone("new")
        assertEquals(listOf(DataRow.State.REFUSED, DataRow.State.REFUSED, DataRow.State.REFUSED, DataRow.State.REFUSED, DataRow.State.NEW, DataRow.State.NEW, DataRow.State.HERE), new.check(file).rows(DataKind.WORDS).map { it.state })
        new.bring(file)
        assertEquals(listOf("lights out" to Shortcuts.Action.BACK, "Go away" to Shortcuts.Action.HOME), Shortcuts.custom.map { it.phrase to it.action })
    }

    // ---- Files nobody should trust

    private fun parts(file: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(file)).let { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() } }
    private fun zip(vararg entries: Pair<String, ByteArray>) = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { zip -> for ((name, bytes) in entries) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() } } }.toByteArray()
    private fun zip(data: String, vararg pictures: Pair<String, ByteArray>) = zip(*pictures, "data.json" to data.toByteArray(), "SpokenHand.html" to "<html>".toByteArray())
    private fun data(format: Any = 1, pictures: List<String> = emptyList(), conversations: List<Any?> = emptyList(), memories: List<Any?> = emptyList(), shortcuts: List<Any?> = emptyList()) =
        EngineJson.write(linkedMapOf("app" to "SpokenHand", "format" to format, "pictures" to pictures, "conversations" to conversations, "memories" to memories, "own_shortcuts" to shortcuts))
    private val key get() = ChatItem.fresh()
    private fun message(at: Any = noon, id: String = key, more: Map<String, Any?> = emptyMap()) = mapOf("key" to id, "at" to at, "kind" to "TYPED", "text" to "Hi") + more
    private fun talk(vararg messages: Map<String, Any?>) = mapOf("kind" to "chat", "messages" to messages.toList())
    private fun call(entries: List<Any?> = listOf(line(1)), more: Map<String, Any?> = emptyMap()) = mapOf("kind" to "call", "key" to "$key:0", "started" to noon, "ended" to noon + 5, "seconds" to 5, "summary" to null, "entries" to entries) + more
    private fun line(n: Int, more: Map<String, Any?> = emptyMap()) = mapOf("n" to n, "at" to noon, "owner" to true, "kind" to "CONVERSATION", "typed" to false, "text" to "Hello") + more

    @Test fun whatIsNotWholeIsRefusedAndChangesNothing() {
        val new = full("here")
        val good = full("old").out()
        noShortcuts()
        val before = new.state()
        fun refused(what: String, file: ByteArray, why: BadData.Why? = null) {
            val problem = runCatching { new.check(file) }.exceptionOrNull()
            assertTrue("$what: $problem", problem is BadData)
            if (why != null) assertEquals(what, why, (problem as BadData).why)
            assertEquals(what, before, new.state())
        }
        assertTrue(new.check(zip(data(conversations = listOf(talk(message()), call())))).rows(DataKind.TALKS).all { it.free })
        refused("nothing", ByteArray(0)); refused("no zip", "Hello".toByteArray()); refused("an empty zip", zip())
        for (cut in listOf(.1, .3, .5, .7, .9)) refused("cut at $cut", good.copyOf((good.size * cut).toInt()))
        refused("only its last bytes are missing", good.copyOf(good.size - 5), BadData.Why.MISSING)
        var changed = 0
        for (at in good.indices step 97) {
            val other = good.copyOf().also { it[at] = (it[at] + 1).toByte() }
            val problem = runCatching { new.check(other) }.exceptionOrNull()
            if (problem != null) { assertTrue("$at $problem", problem is BadData); changed++ }
        }
        assertTrue("$changed", changed > 20)
        assertEquals(before, new.state())

        val zeros = ByteArray(4_000_000)
        refused("a picture that unpacks to more than one may have", zip(data(), "pictures/$key.jpg" to picture(1) + zeros), BadData.Why.SIZE)
        refused("words without end", zip(data(shortcuts = listOf(mapOf("phrase" to " ".repeat(500_000), "action" to "HOME", "app" to "")))), BadData.Why.SIZE)
        refused("a page that never ends", zip("data.json" to data().toByteArray(), "SpokenHand.html" to zeros), BadData.Why.SIZE)
        refused("blanks without end", zip(" ".repeat(3_500_000) + data()), BadData.Why.SIZE)
        refused("too many", zip(data(), *Array(61) { "pictures/$key.jpg" to picture(1) }), BadData.Why.ENTRIES)
        for (name in listOf("../data.json", "/data.json", "pictures/../../x.jpg", "pictures/$key.svg", "pictures/$key", "pictures/", "keys.json", "x/data.json", "DATA.JSON")) refused(name, zip(data(), name to picture(1)))
        refused("a page as a picture", zip(data(pictures = listOf(ChatItem.cancelledKey("a"))), "pictures/${ChatItem.cancelledKey("a")}.jpg" to "<svg onload=x>".toByteArray()), BadData.Why.PICTURE)
        refused("a PNG that says JPG", zip(data(), "pictures/$key.jpg" to byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 1)), BadData.Why.PICTURE)
        val one = key
        new.opened = { false }
        refused("a picture that does not open", zip(data(pictures = listOf(one)), "pictures/$one.jpg" to picture(1)), BadData.Why.PICTURE)
        new.opened = { true }
        refused("one that is listed and not there", zip(data(pictures = listOf(one))), BadData.Why.MISSING)
        refused("one that is there and not listed", zip(data(), "pictures/$one.jpg" to picture(1)), BadData.Why.MISSING)
        refused("no data", zip("SpokenHand.html" to ByteArray(3))); refused("no page", zip("data.json" to data().toByteArray()), BadData.Why.MISSING)
        refused("pictures behind it", zip("data.json" to data().toByteArray(), "pictures/$one.jpg" to picture(1), "SpokenHand.html" to ByteArray(3)), BadData.Why.MISSING)
        for (format in listOf(2, 0, -1, 99_999_999_999)) refused("format $format", zip(data(format)), BadData.Why.FORMAT)
        refused("format in words", zip(data("1"))); refused("none", zip("{\"pictures\":[],\"conversations\":[],\"memories\":[],\"own_shortcuts\":[]}"), null)
        refused("a list is missing", zip("{\"format\":1,\"pictures\":[],\"conversations\":[],\"memories\":[]}"), BadData.Why.MISSING)
        refused("one comes twice", zip("{\"format\":1,\"pictures\":[],\"pictures\":[],\"conversations\":[],\"memories\":[],\"own_shortcuts\":[]}"), BadData.Why.TWICE)
        for (broken in listOf("", "[]", "{", "null", data().dropLast(1), data() + "x", data().replace("[]", "[,]"), data().replace("[]", "[1 2]"), data().replaceFirst("[]", "{}"), "{\"format\":1,\"x\":" + "[".repeat(50_000) + "]".repeat(50_000) + "}")) refused(broken.take(80), zip(broken))
        refused("no UTF-8", zip("data.json" to data(shortcuts = listOf(mapOf("phrase" to "~", "action" to "HOME", "app" to ""))).toByteArray().map { if (it == '~'.code.toByte()) 0xff.toByte() else it }.toByteArray(), "SpokenHand.html" to ByteArray(3)), BadData.Why.BROKEN)
        for (talk in listOf(talk(), talk(message("now")), talk(message(-5)), talk(message(Long.MAX_VALUE)), talk(message(id = "../../x")), talk(message(id = "../../../elsewhere-000000000000000000")), talk(message(more = mapOf("kind" to "ORDER"))), talk(message(id = one), message(id = one)),
            talk(message(more = mapOf("photo" to "../../options.xml"))), talk(message(more = mapOf("text" to 5))), talk(message(more = mapOf("pictures" to listOf(mapOf("photo" to key, "page" to "x", "about" to "", "width" to -1, "height" to 5))))),
            talk(message(more = mapOf("photo" to one)), message(more = mapOf("photo" to one))), call(emptyList()), call(listOf(line(2), line(1))), call(listOf(line(0))), call(listOf(line(1, mapOf("kind" to "TAP")))), call(more = mapOf("ended" to noon - 1)),
            call(more = mapOf("key" to "k")), call(more = mapOf("seconds" to -1)), call(more = mapOf("summary" to mapOf("narrative" to 1))), mapOf("kind" to "order"), "Hi", null)) refused("$talk", zip(data(conversations = listOf(talk))))
        for (fact in listOf(mapOf("key" to "fact"), mapOf("key" to "fact", "value" to "a", "short" to false, "at" to 0, "photo" to "../x"), "a")) refused("$fact", zip(data(memories = listOf(fact))))
        for (word in listOf(mapOf("phrase" to "a", "action" to "BUY", "app" to ""), mapOf("phrase" to "a"))) refused("$word", zip(data(shortcuts = listOf(word))))
        // A message that says a picture of another one is its own.
        val theirs = new.chat.page()!!.firstNotNullOf { it.item?.photo?.ifEmpty { null } }
        refused("somebody else's picture", zip(data(conversations = listOf(talk(message(more = mapOf("photo" to theirs)))))), BadData.Why.TWICE)
    }

    // ---- In the middle

    @Test fun whateverStopsAnImportLeavesNothing() {
        val file = full().out()
        noShortcuts()
        val new = Phone("new")
        new.item(noon, ChatItem.Kind.TYPED, "Mine"); new.book.remember(PersonalFact("fact", "Mine too"))
        val found = new.check(file)
        val before = new.state()
        fun fails(what: String, alive: () -> Boolean = { true }): Throwable? = runCatching { new.copy.bring({ ByteArrayInputStream(file) }, found, emptyMap(), alive) {} }.exceptionOrNull().also { if (it != null) assertEquals(what, before, new.state()) }
        // Cancelled at every moment that asks.
        var after = 0
        while (true) {
            var left = after++
            val problem = fails("cancelled after $after") { left-- > 0 } ?: break
            assertTrue("$problem", problem is DataStopped)
        }
        assertTrue("$after", after > 10)
        assertNotEquals(before, new.state())
        new.chat.page(count = 1_000)!!.filter { it.item?.text != "Mine" }.forEach { b -> if (b.item != null) new.chat.delete(b.item) else new.archive.delete(b.call!!.row) }
        new.book.remove(new.book.list().filter { it.value != "Mine too" }); noShortcuts()
        assertEquals(before, new.state())
        // The storage is full, or the phone was locked, at every write.
        after = 0
        while (true) {
            var left = after++
            new.sealing = { if (left-- <= 0) throw java.io.IOException("full") }
            fails("sealed $after") ?: break
        }
        assertTrue("$after", after > 4)
        new.sealing = {}
    }

    @Test fun whatHasNoRoomIsNotBroughtInPart() {
        val file = full().out()
        noShortcuts()
        val new = Phone("new")
        repeat(17) { new.book.remember(PersonalFact("fact", "$it " + "a".repeat(if (it == 16) 220 else 290))) }
        val before = new.state()
        assertThrows(PersonalMemory.Full::class.java) { new.bring(file) }
        assertEquals(before, new.state())
        // Without the memories the rest goes in.
        new.bring(file, mapOf(DataKind.FACTS to new.check(file).rows(DataKind.FACTS).map { it.id }.toSet()))
        assertEquals(2, new.archive.list()!!.size)
        val small = ChatPhotos(File(new.folder, "small"), new.seal, most = 100)
        assertThrows(ChatPhotos.Full::class.java) { small.room(101) }
        small.room(100)
    }

    @Test fun anExportThatIsStoppedIsNoWholeFile() {
        val old = full()
        val before = old.state()
        val whole = old.out()
        val own = old.copy.own()
        var after = 0
        while (true) {
            var left = after++
            val out = ByteArrayOutputStream()
            val problem = runCatching { old.copy.write(out, own, emptyMap(), { left-- > 0 }) {} }.exceptionOrNull() ?: break
            assertTrue("$problem", problem is DataStopped)
            assertTrue(runCatching { Phone("x").check(out.toByteArray()) }.exceptionOrNull() is BadData)
        }
        assertTrue(after > 10)
        val full = object : java.io.OutputStream() { var n = 0; override fun write(b: Int) { if (++n > whole.size / 2) throw java.io.IOException("full") } }
        assertThrows(java.io.IOException::class.java) { old.copy.write(full, own, emptyMap(), { true }) {} }
        old.locked = true
        assertThrows(DataClosed::class.java) { old.copy.write(ByteArrayOutputStream(), own, emptyMap(), { true }) {} }
        assertNull(old.copy.own().rows(DataKind.TALKS)); assertNull(old.copy.own().rows(DataKind.FACTS))
        assertThrows(DataClosed::class.java) { Phone("y").apply { locked = true }.check(whole) }
        old.locked = false
        assertEquals("an export changes nothing", before, old.state())
    }

    @Test fun aFileOnItsWayInHasNoNameOnTheDisk() {
        val folder = temp.newFolder("cache")
        File(folder, "import1.tmp").writeBytes(ByteArray(5)); File(folder, "other").writeBytes(ByteArray(5))
        val held = DataHeld.take(ByteArrayInputStream(ByteArray(200_000) { it.toByte() }), folder, 200_000) { true }
        assertEquals(listOf("other"), folder.list()!!.toList())
        repeat(2) { assertEquals(200_000, held.open().readBytes().size) }
        held.close()
        assertThrows(BadData::class.java) { DataHeld.take(ByteArrayInputStream(ByteArray(200_001)), folder, 200_000) { true } }
        assertThrows(DataStopped::class.java) { DataHeld.take(ByteArrayInputStream(ByteArray(5)), folder, 200_000) { false } }
        assertEquals(listOf("other"), folder.list()!!.toList())
    }

    // ---- The page

    @Test fun thePageLoadsNothingAndRunsNothing() {
        val old = full()
        old.item(noon + 9_000, ChatItem.Kind.ANSWER, "<script>alert(1)</script> [x](https://a.example/\"onclick=alert(1)) [y](javascript:alert(1)) **<img src=x onerror=alert(1)>** https://b.example/'x & <b>")
        old.book.remember(PersonalFact("fact", "\"><script>x</script>"))
        Shortcuts.add("<i>a</i>", Shortcuts.Action.OPEN_APP, "<u>b</u>")
        val parts = parts(old.out())
        val page = String(parts.getValue("SpokenHand.html"))
        val tags = Regex("<(/?[a-zA-Z!][^\\s>]*)").findAll(page).map { it.groupValues[1].lowercase().removePrefix("/") }.toSet()
        assertEquals(setOf("!doctype", "html", "head", "meta", "title", "style", "body", "h1", "h2", "p", "details", "summary", "small", "div", "blockquote", "img", "a", "b"), tags)
        val sources = Regex("src=\"([^\"]*)\"").findAll(page).map { it.groupValues[1] }.toList()
        assertTrue(sources.isNotEmpty() && sources.all { it in parts })
        val links = Regex("href=\"([^\"]*)\"").findAll(page).map { it.groupValues[1] }.toList()
        assertTrue(links.toString(), links.all { it.startsWith("https://") } && "https://example.org/guide" in links && "https://example.org/x" in links && "https://example.org/lamps?a=1&amp;b=2" in links)
        val open = page.substringAfter("</head>")
        assertFalse("only text is left of it", Regex("<[^>]*\\son\\w+=").containsMatchIn(open) || "url(" in page || "@import" in page || "<link" in page)
        assertTrue("default-src 'none'" in page)
        assertTrue("<b>Yes</b>, see <a rel=\"noreferrer\" href=\"https://example.org/guide\">the guide</a>" in page)
        assertTrue("• one\n  • two" in page && "You · Cancelled" in page && "👩‍🚀 &quot;yes&quot;" in page && "Short term · December 26, 2026" in page)
        assertTrue("the newest first", page.indexOf("Does it come in blue") < page.indexOf("Compared lamps") && page.indexOf("Compared lamps") < page.indexOf("Good night"))
    }

    /** Off the page: what the desk says and does. */
    @Test fun theDeskLeavesNoHalfFile() {
        val desk = AppSource.text("DataDesk")
        val export = AppSource.body(desk, "export")
        assertTrue(export.indexOf("mark(to)") < export.indexOf("openOutputStream(to, \"wt\")") && export.indexOf("if (problem != null) remove(to)") < export.indexOf("mark(null)"))
        assertTrue("runCatching { data.tidy() }" in AppSource.text("PhoneApp"))
        // The chat below this page, empty on a new phone, would read everything that was imported at once.
        assertTrue("if (problem == null) phone.chatPage?.get()?.anew()" in desk && "chat.changed()" !in AppSource.text("DataCopy"))
        assertEquals("nothing but the file in the owner's hands is written", listOf("DataDesk"), AppSource.where("phone.cacheDir, DataFile"))
        for (name in listOf("DataCopy", "DataFile", "DataPage")) assertFalse(name, Regex("\\bLog\\.|PhoneService|\\bdesk\\b").containsMatchIn(AppSource.text(name)))
    }
}
