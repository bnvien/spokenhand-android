package dev.airhand.phone

import java.security.MessageDigest

/** Lab only: the chat, driven from the shell through [CallLab], so that a locked phone, a killed app and a restart are real. */
internal object ChatLab {
    private const val DAY = 86_400_000L
    const val RECORDED = "Here is the Lodge 10.25 inch cast iron skillet (model L8SK3), with its helper handle and, in two shots, the store label."
    const val NONE = "I found no fitting picture of that lamp."
    const val NAMES = "Pebble lamp\nMeadow lantern\nHarbor Blue folding lamp"
    /** What a search for something to buy leaves in the chat. */
    private const val OFFERS = "Harlow Arc 5, Nordlicht: 49 credits with delivery, December 30, free returns\nHarlow Arc 5, Harlow Store: 52 credits, December 29\n" +
        "Harlow Arc 5, Brightside Deals: 56 credits, only on January 6\nPim Fold 2, Nordlicht: 35 credits, about half the light\nLeft out: a renewed Arc 5 for 34, a copy by Harlo for 24"
    const val REPORT = "**Three lamps suit a small desk.** All stay under 2 feet and use an ordinary bulb.\n\n" +
        "- **Pebble lamp**: 8 to 12 inches, warm light, $18.50 each\n- **Meadow lantern**: 1 to 2 feet, folds flat, $24.00\n" +
        "- **Harbor Blue folding lamp**: 1 to 2 feet, dims by touch, $31.25\n\nLab Lighting, 120 Example Road, Springfield, CA 90000, has all three. " +
        "Call (415) 555-0134 before you go, or see https://example.org/lamps. [Lamp guide](https://example.org/guide)"

    fun run(phone: PhoneApp, what: String, words: String) {
        when (what) {
            "chat-seed" -> kotlin.concurrent.thread { seed(phone, words.toIntOrNull() ?: 1) }
            // Every kind of bubble once, for the menu and the swipe.
            "chat-kinds" -> kotlin.concurrent.thread { kinds(phone) }
            // A file as the readable copies write it, by its name.
            "chat-copy" -> kotlin.concurrent.thread { CallLab.log("chat copy " + phone.exports.write(words, picture()) { true }) }
            "chat-type" -> phone.desk.send(words) { log(phone, "typed problem=$it") }
            "chat-remember" -> phone.rememberConversations = words == "on"
            // Past every check of the app's own: what the key store itself says to the private half.
            "chat-break" -> kotlin.concurrent.thread {
                val guard = phone.getSystemService(android.app.KeyguardManager::class.java)
                CallLab.log("chat break locked=${guard.isDeviceLocked} waiting=${phone.chatOutbox.waiting()} opened=${phone.chatOutbox.let { box -> var n = 0; box.take { n = it.size; false }; n }}")
            }
            // As in CallLab: the provider's refusal of a made-up key proves that the key was at hand and the network works.
            "chat-net" -> kotlin.concurrent.thread {
                val permit = AccessWindow.agent(android.os.SystemClock::elapsedRealtime) { phone.typing.open }
                val said = runCatching { phone.model.search(Act.Research("What is the capital of France?", kind = ResearchKind.QUICK, answer = false), permit, {}, null) }
                    .fold({ "answer" }, { (it as? Blocked)?.explanation ?: it.javaClass.simpleName })
                CallLab.log("chat net held=${phone.typing.holds(KeySlot.OPENAI)}: $said")
            }
            // A search "until told" has found what it looked for.
            "chat-found" -> found = true
            // One case each: an answer after another question, a message taken back.
            "chat-cases" -> kotlin.concurrent.thread { cases(phone) }
            // As if an answer were on its way: "dots", or what is looked up. Nothing: it is over.
            "chat-wait" -> wait(phone, words)
            // Says the words into the recognizer, in the place of the microphone. Then silence.
            "chat-hear" -> LabSpeech.play(phone, words)
            // Which of the newest answer's pictures to delete, from 1.
            "chat-picture-gone" -> kotlin.concurrent.thread {
                val item = phone.chat.page()?.lastOrNull { it.item?.pictures?.isNotEmpty() == true }?.item
                CallLab.log("chat picture gone=${item != null && phone.chat.delete(item, item.pictures[words.toInt() - 1])}")
            }
            // Files that the tool has laid in the app's cache, by their names, as if the owner had picked them.
            "chat-take" -> page?.take(words.split('|').map { android.net.Uri.fromFile(java.io.File(phone.cacheDir, "lab-files/$it")) }) { log(phone, "taken") }
            // An entry of an open menu: Android's own dump does not know where a menu stands.
            "chat-press" -> page?.let { it.findViewById<android.view.View>(it.resources.getIdentifier(words, "id", phone.packageName))?.performClick() }
            // Puts them on a message without the page: a name for each, then the words.
            "chat-file" -> kotlin.concurrent.thread {
                val (names, text) = words.split("::")
                val refs = names.split('|').map { phone.fileDesk.take(android.net.Uri.fromFile(java.io.File(phone.cacheDir, "lab-files/$it"))) }
                phone.desk.send(text, files = refs) { log(phone, "typed problem=$it") }
            }
            // What a counter of Setup says: numbers and fixed words only.
            "chat-says" -> CallLab.log("chat says $words=" + LabPage.front?.let { it.findViewById<android.widget.TextView>(it.resources.getIdentifier(words, "id", phone.packageName))?.text })
            // The bubble on the Setup button, and what a screen reader hears with it.
            "chat-missing" -> page?.let {
                val button = it.findViewById<android.view.View>(R.id.chat_setup).createAccessibilityNodeInfo()
                val bubble = it.findViewById<CountBubble>(R.id.chat_missing)
                CallLab.log("chat missing=${bubble.count} shown=${bubble.isShown} most=${LabPage.most} name=${button.contentDescription} says=${button.stateDescription ?: ""}")
            }
            // Everything kept, counted, or with a sort's name: deletes the kept ones of that sort. Their messages stay.
            "chat-kept" -> kotlin.concurrent.thread {
                val sort = ChatStore.Sort.entries.firstOrNull { it.name == words }
                if (sort != null) phone.chat.deleteKept(phone.chat.kept().orEmpty().filter { it.sort == sort }.map { it.id })
                val all = phone.chat.kept().orEmpty()
                CallLab.log("chat kept " + ChatStore.Sort.entries.joinToString(" ") { s -> "${s.name}=${all.count { it.sort == s }}" } + " bytes=${all.sumOf { it.size }}")
            }
            // Presses the row or button with exactly these words.
            "chat-tap" -> LabPage.front?.let { page ->
                var it = texts(page.window.decorView).firstOrNull { v -> v.isShown && v.text.toString() == words } as android.view.View?
                while (it != null && !it.isClickable) it = it.parent as? android.view.View
                CallLab.log("chat tap $words=" + it?.performClick())
            }
            // The assistant's name, wherever the page in front shows it. Only invented ones are used here.
            "chat-name" -> LabPage.front?.let { page ->
                val seen = texts(page.window.decorView).filter { it.isShown }
                val field = page.findViewById<android.widget.TextView>(R.id.setup_name)
                CallLab.log("chat name given=${OwnName.given}|field=${field?.text}|hint=${field?.hint}|bar=${page.findViewById<android.widget.TextView>(R.id.chat_box)?.hint}" +
                    "|asks=${seen.map { it.text.toString() }.firstOrNull { it.startsWith("Message ") }}|speaks=${seen.count { it.text.toString() == OwnName.speaker }}" +
                    "|app=${seen.count { it.text.toString() == APP_NAME }}|")
            }
            // Nothing is stored for so many seconds, as while the phone is busy at the app's start.
            "chat-hold" -> phone.io.execute { CallLab.log("chat holds"); Thread.sleep(words.toLong() * 1_000); CallLab.log("chat goes on") }
            // Words in the message bar, not sent.
            "chat-write" -> page?.findViewById<android.widget.TextView>(R.id.chat_box)?.text = words
            // What the page holds itself: how many bubbles are loaded, and the hash of the words in its bar.
            "chat-holds" -> page?.let { it.findViewById<android.widget.TextView>(R.id.chat_box).text.toString().let { said ->
                val loaded = ChatActivity::class.java.getDeclaredField("shown").apply { isAccessible = true }.get(it) as List<*>?
                                val draft = ChatActivity::class.java.getDeclaredField("draft").apply { isAccessible = true }.get(it) as ChatActivity.Draft
                val quote = ChatActivity::class.java.getDeclaredField("quote").apply { isAccessible = true }.get(it) as ChatItem.Quote?
                val line = it.findViewById<android.widget.TextView>(R.id.chat_cut)
                CallLab.log("chat page loaded=${loaded?.size} box=${if (said.isEmpty()) "empty" else hash(said)} send=${it.findViewById<android.view.View>(R.id.chat_send).isShown} long=${said.length} " +
                    "photos=${draft.things.count { t -> t is ChatActivity.Thing.Photo }} files=${draft.things.count { t -> t is ChatActivity.Thing.Doc }} quote=${quote?.let { q -> hash(q.key).takeIf { q.key.isNotEmpty() } }} cut=${if (line.isShown) hash(line.text.toString()) else "no"}") } }
            // Where the chat and its search stand: hashes and numbers only. Android's dump knows no scrolling.
            "chat-where" -> page?.let { it.window.decorView.post { CallLab.log("chat where " + where(it)) } }
            // A text of long ago, and how many places the search finds.
            "chat-old" -> kotlin.concurrent.thread { item(phone, System.currentTimeMillis() - 400 * DAY, ChatItem.Kind.FROM_CALL, words); log(phone, "old") }
            "chat-find" -> kotlin.concurrent.thread { CallLab.log("chat found=${phone.chat.find(words)?.size}") }
            // A message with a photo alone.
            "chat-photo" -> kotlin.concurrent.thread { check(phone.chat.add(ChatItem(ChatItem.fresh(), System.currentTimeMillis(), ChatItem.Kind.TYPED, "", photo = phone.chatPhotos.add(picture())))); log(phone, "photo") }
            // The newest typed message, or those with these numbers from 1, as if the owner had deleted them.
            "chat-delete" -> kotlin.concurrent.thread {
                val typed = phone.chat.page().orEmpty().mapNotNull { it.item }.filter { it.owner }
                val gone = if (words.isEmpty()) typed.takeLast(1) else words.split(',').mapNotNull { typed.getOrNull(it.toInt() - 1) }
                CallLab.log("chat deleted ${gone.isNotEmpty() && phone.desk.delete(gone)}")
            }
            // Sends the words after "::" as a reply to the typed message with the number before it.
            "chat-reply" -> kotlin.concurrent.thread {
                val (n, text) = words.split("::")
                val to = phone.chat.page().orEmpty().mapNotNull { it.item }.filter { it.owner }[n.toInt() - 1]
                phone.desk.send(text, ChatItem.Quote("You", to.text, to.key)) { log(phone, "typed problem=$it") }
            }
            // What the scripted planner was asked since the last "chat-asked", each request once.
            "chat-asked" -> { CallLab.log("chat asked=" + synchronized(asked) { asked.joinToString("|").also { asked.clear() } } + ".") }
            // In how many places the conversation that a planner is told of has these words.
            "chat-knows" -> CallLab.log("chat knows=${phone.thread.transcript.all().count { words in it.text } + if (phone.thread.text()?.levels.orEmpty().any { words in it }) 1 else 0}")
            // Out of the clipboard, as the keyboard's own Paste does it: so many letters, or these words.
            "chat-paste" -> page?.findViewById<android.widget.EditText>(R.id.chat_box)?.let { box ->
                CopiedText.put(phone, words.toIntOrNull()?.let { "lamp ".repeat(it / 5 + 1).take(it) } ?: words)
                box.requestFocus()
                box.onTextContextMenuItem(android.R.id.paste)
            }
            // A photo as if it had been picked.
            "chat-take-photo" -> java.io.File(phone.cacheDir, "lab-photo.jpg").let { file -> file.writeBytes(picture()); page?.take(listOf(android.net.Uri.fromFile(file)), photos = true) { file.delete(); log(phone, "taken") } }
            // What holding the power button does.
            "chat-power" -> PhoneService.active?.floating?.startLive()
            "chat-hang-up" -> PhoneService.active?.endSession()
            // Try again on the newest failure, or with "twice" as a finger that taps twice.
            "chat-again" -> kotlin.concurrent.thread { phone.chat.page()?.lastOrNull { it.item?.kind == ChatItem.Kind.FAILED }?.item?.let { lost -> repeat(if (words == "twice") 2 else 1) { phone.desk.again(lost) } } }
            "chat-state" -> kotlin.concurrent.thread { log(phone, "state") }
            "chat-clear" -> kotlin.concurrent.thread {
                while (true) { val page = phone.chat.page() ?: break; if (page.isEmpty()) break
                    phone.desk.delete(page.mapNotNull { it.item })
                    page.forEach { b -> if (b.call != null) phone.conversations.delete(b.call.row) } }
                phone.askedForNotices = false
                java.io.File(phone.noBackupFilesDir, "chat/files/drafts").listFiles().orEmpty().forEach { it.delete() }
                log(phone, "cleared")
            }
        }
    }

    /** The scripted planner's requests: of a changed one its messages, with " / " between them. */
    val asked = mutableListOf<String>()
    private fun where(page: ChatActivity): String {
        fun <T : android.view.View> view(id: Int) = page.findViewById<T>(id)
        fun part(name: String) = ChatActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(page)
        fun all(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
        val chat = view<android.widget.ScrollView>(R.id.chat_page)
        val list = part("list") as android.view.ViewGroup
        val found = view<android.widget.ScrollView>(R.id.chat_found)
        val middle = (list.paddingTop + chat.height - list.paddingBottom) / 2 + chat.scrollY - list.top
        val near = texts(list).filter { it.isShown || chat.visibility != android.view.View.VISIBLE }.minByOrNull { t ->
            val box = android.graphics.Rect(0, 0, t.width, t.height).also { list.offsetDescendantRectToMyCoords(t, it) }
            if (middle in box.top..box.bottom) 0 else minOf(kotlin.math.abs(box.top - middle), kotlin.math.abs(box.bottom - middle)) }
        val hits = all(found).filter { it.id == R.id.chat_hit }
        val low = found.getChildAt(0).height + found.paddingTop + found.paddingBottom - found.height
        return "scroll=${chat.scrollY} back=${chat.getChildAt(0).height - chat.height - chat.scrollY} middle=${near?.text?.toString()?.let(::hash)} open=${part("searching")} " +
            "still=${part("clock") == null && part("risen") == 1f} hits=${hits.size} best=${hits.lastOrNull()?.let { texts(it).last().text.toString() }?.let(::hash)} last=${found.scrollY >= low} " +
            "glow=${all(list).count { it.foreground is FoundGlow }} words=${view<android.widget.TextView>(R.id.chat_words).length()} focus=${view<android.view.View>(R.id.chat_words).isFocused} timed=${part("timed") != null}"
    }

    private val page get() = LabPage.shown
    private fun texts(view: android.view.View): List<android.widget.TextView> = if (view is android.widget.TextView) listOf(view)
        else (view as? android.view.ViewGroup)?.let { group -> (0 until group.childCount).flatMap { texts(group.getChildAt(it)) } }.orEmpty()

    /** Counts and the hash of the newest item only. */
    fun log(phone: PhoneApp, what: String) {
        val bubbles = phone.chat.page()
        val last = bubbles?.lastOrNull { it.item != null }?.item
        val hash = last?.let { hash(it.text) }
        CallLab.log("chat $what bubbles=${bubbles?.size} calls=${bubbles?.count { it.call != null }} outbox=${if (phone.chat.waits()) "waiting" else "empty"} last=${last?.kind} hash=$hash " +
            "pictures=${last?.pictures?.size ?: 0} files=${java.io.File(phone.noBackupFilesDir, "chat/photos").list().orEmpty().size} docs=${phone.fileDesk.files.newest(99).size} notice=${page?.findViewById<android.widget.TextView>(R.id.chat_notice)?.text?.toString()?.takeIf { it.isNotEmpty() }?.let(::hash)} drafts=${java.io.File(phone.noBackupFilesDir, "chat/files/drafts").list().orEmpty().count { '.' !in it }} on=${last?.let { it.files.size + it.allPhotos.size } ?: 0} typing=${phone.typing.open} work=${phone.desk.work?.note} front=${phone.chatInFront} ${line(phone, bubbles.orEmpty().mapNotNull { it.item })}")
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(6).joinToString("") { b -> "%02x".format(b) }

    /** What became of the typed messages, the oldest first: A answered, F failed, C cancelled, - nothing. */
    private fun line(phone: PhoneApp, items: List<ChatItem>): String {
        val typed = items.filter { it.owner }
        return "typed=" + typed.joinToString("") { t -> items.filter { it.to == t.key }.joinToString("") { it.kind.name.take(1) }.ifEmpty { "-" } } +
            " at=${typed.indexOfFirst { it.key == phone.desk.work?.key } + 1} looking=${phone.desk.work?.looking} left=${phone.unanswered.size}"
    }

    private fun item(phone: PhoneApp, at: Long, kind: ChatItem.Kind, text: String, quote: ChatItem.Quote? = null, to: String = "") =
        ChatItem(ChatItem.fresh(), at, kind, text, quote, to = to).also { check(phone.chat.add(it)) }

    private fun call(phone: PhoneApp, at: Long, minutes: Int, summary: String?, vararg said: Pair<Boolean, String>) {
        var clock = 0L
        val talk = SessionTranscript({ at }, { clock })
        for ((owner, words) in said) { if (owner) talk.owner(words) else talk.airhand(words); clock += minutes * 60_000L / said.size }
        phone.conversations.save(talk.snapshot(), summary?.let { SessionTranscript.Summary(it, emptyList(), said.size) })
    }

    private fun seed(phone: PhoneApp, rounds: Int) {
        val now = System.currentTimeMillis()
        for (n in rounds downTo 1) {
            val day = now - n * DAY
            call(phone, day, 7, "You asked for reading lamps for a small desk. We settled on two, and I started a list in Lab Notes.",
                true to "Which lamps suit a small desk for reading?", false to "Pebble lamp and meadow lantern are good choices.")
            val asked = item(phone, day + 1_000_000, ChatItem.Kind.TYPED, "What suits a small desk?")
            item(phone, day + 1_020_000, ChatItem.Kind.ANSWER, REPORT, to = asked.key)
        }
        call(phone, now - 5_000_000, 2, null, true to "What is the weather in Springfield tomorrow?", false to "Fourteen degrees and dry.")
        val names = item(phone, now - 4_000_000, ChatItem.Kind.FROM_CALL, NAMES)
        call(phone, now - 4_300_000, 7, "You asked for reading lamps for a small desk. We settled on two, and I started a list in Lab Notes.",
            true to "Which lamps suit a small desk for reading?", false to "Pebble lamp and meadow lantern are good choices.")
        val how = item(phone, now - 600_000, ChatItem.Kind.TYPED, "How tall is this one?", ChatItem.Quote("Airhand", "Meadow lantern", names.key))
        item(phone, now - 590_000, ChatItem.Kind.ANSWER, "About 1 to 2 feet, and it folds flat.", to = how.key)
        log(phone, "seeded")
    }

    private fun picture(): ByteArray {
        val plain = android.graphics.Bitmap.createBitmap(640, 480, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(120, 160, 130)) }
        return java.io.ByteArrayOutputStream().also { plain.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    private fun kinds(phone: PhoneApp) {
        val now = System.currentTimeMillis()
        fun add(back: Int, kind: ChatItem.Kind, text: String, photo: Boolean = false, to: String = "") =
            ChatItem(ChatItem.fresh(), now - back * 60_000L, kind, text, photo = if (photo) phone.chatPhotos.add(picture()) else "", to = to).also { check(phone.chat.add(it)) }
        call(phone, now - 3_600_000, 7, "You asked for reading lamps for a small desk. We settled on two.",
            true to "Which lamps suit a small desk for reading?", false to "Pebble lamp and meadow lantern are good choices.")
        add(50, ChatItem.Kind.FROM_CALL, NAMES)
        add(45, ChatItem.Kind.TYPED, "", photo = true)
        add(40, ChatItem.Kind.ANSWER, REPORT)
        val asked = add(30, ChatItem.Kind.TYPED, "Which one stays the smallest?")
        add(29, ChatItem.Kind.ANSWER, "Pebble lamp. It is 8 to 12 inches tall and gives a warm light.", to = asked.key)
        val lost = add(20, ChatItem.Kind.TYPED, "And on the shelf by the window, with the door open, would it still stand well there?")
        add(19, ChatItem.Kind.FAILED, "The connection to the AI was lost twice, so I stopped.", to = lost.key)
        add(10, ChatItem.Kind.TYPED, "Thanks")
        log(phone, "kinds")
    }

    private fun cases(phone: PhoneApp) {
        val now = System.currentTimeMillis()
        fun add(back: Int, kind: ChatItem.Kind, text: String, to: String = "") = item(phone, now - back * 1_000L, kind, text, to = to)
        val blue = add(300, ChatItem.Kind.TYPED, "Does it come in blue?")
        add(290, ChatItem.Kind.ANSWER, "Yes, in Harbor Blue and in white. The blue one costs $31.25 and dims by touch.", blue.key)
        val clean = add(100, ChatItem.Kind.TYPED, "Which one is easier to clean?")
        val heavy = add(90, ChatItem.Kind.TYPED, "And how heavy is it?")
        add(80, ChatItem.Kind.ANSWER, "The Pebble lamp. Its shade comes off and can be wiped with a damp cloth.", clean.key)
        add(70, ChatItem.Kind.ANSWER, "About 2 pounds.", heavy.key)
        val bulb = add(60, ChatItem.Kind.TYPED, "And the bulb?")
        add(50, ChatItem.Kind.CANCELLED, "", bulb.key)
        val tall = add(49, ChatItem.Kind.TYPED, "Never mind. How tall is it?")
        add(40, ChatItem.Kind.ANSWER, "8 to 12 inches.", tall.key)
        log(phone, "cases")
    }

    /** The desk keeps its work to itself, and a scripted planner is too quick to look at. */
    private fun wait(phone: PhoneApp, words: String) {
        val work = if (words.isEmpty()) null else ChatDesk.Work("lab", words, android.os.SystemClock.elapsedRealtime(), looking = words != "dots")
        ChatDesk::class.java.getDeclaredField("work").apply { isAccessible = true }.set(phone.desk, work)
        phone.desk.changed()
    }

    @Volatile private var found = false
    val research: ResearchTransport = { step, permit, _ ->
        CallLab.log("search begins"); found = false
        // "until told": as long as the scene needs, which then says "chat-found". A slow phone gets the time it takes.
        val end = android.os.SystemClock.elapsedRealtime() + if ("until told" in step.query) 120_000 else if ("slow" in step.query) 25_000 else if (step is Act.FindPictures) 2_500 else 6_000
        while (permit.active() && !found && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(100); CallLab.log("search ends")
        if (step is Act.FindPictures) finds(step)
        else if (step.detailed) WebEvidence(REPORT, emptyMap(), draft = DeepResearcherDraft("Three lamps suit your desk. The whole answer is longer.", REPORT, false, emptyList()), searched = false)
        else WebEvidence(if (step.answer) "Paris, according to the lab atlas." else "The capital of France is Paris.", mapOf(java.net.URI("https://example.org/atlas") to "Lab atlas"))
    }

    // ---- Pictures from the web. The search is scripted. An address of 93.184.215.14 is answered here, any other by the web.
    private const val WEB = "https://93.184.215.14"
    private fun finds(step: Act.FindPictures): WebEvidence {
        fun one(name: String, site: String) = FoundPicture(java.net.URI("$WEB/$name.png"), java.net.URI("$WEB/small-$name.png"), java.net.URI("https://${site}/lamps/$name"), "The $name lamp")
        val words = step.query
        return WebEvidence("", emptyMap(), inline = false, pages = if ("page" in words) listOf(java.net.URI("$WEB/page")) else emptyList(), pictures = when {
            "none" in words || "page" in words -> emptyList()
            // Transparent, behind the web's own servers and its real connection.
            "real" in words -> listOf(FoundPicture(java.net.URI("https://www.gstatic.com/webp/gallery3/1.png"), null, java.net.URI("https://developers.google.com/speed/webp/gallery2"), "A rose"))
            else -> listOf(one("wide", "www.lab-lighting.example"), one("tall", "meadow.example"), one("square", "the-harbor-blue-lamp-company.example"), one("broken", "example.org"))
        })
    }

    val web = WebFetch.Dial { url, picture, limitMs, began ->
        fun reply(bytes: ByteArray) = WebFetch.Reply(200, null, bytes.size.toLong(), java.io.ByteArrayInputStream(bytes)) {}
        val name = url.path.substringAfterLast('/').removePrefix("small-").removeSuffix(".png")
        val part = if ("small-" in url.path) 1 else 3
        when {
            url.host != "93.184.215.14" -> WebFetch.android.open(url, picture, limitMs, began)
            name == "page" -> reply("<html><head><meta property=\"og:image\" content=\"/tall.png\"></head></html>".toByteArray())
            name == "wide" -> reply(lamp(300 * part, 200 * part, android.graphics.Color.rgb(196, 84, 60)))
            name == "tall" -> reply(lamp(200 * part, 320 * part, android.graphics.Color.rgb(60, 110, 180)))
            name == "square" -> reply(lamp(260 * part, 260 * part, android.graphics.Color.rgb(214, 160, 40)))
            else -> reply("<html>Not a picture</html>".toByteArray())
        }
    }

    /** An invented lamp without a background, as many shops have their pictures. */
    private fun lamp(width: Int, height: Int, tone: Int): ByteArray {
        val all = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = tone }
        val (w, h) = width / 10f to height / 10f
        android.graphics.Canvas(all).apply {
            drawPath(android.graphics.Path().apply { moveTo(3.5f * w, h); lineTo(6.5f * w, h); lineTo(8 * w, 4.5f * h); lineTo(2 * w, 4.5f * h); close() }, ink)
            ink.color = android.graphics.Color.DKGRAY
            drawRect(4.8f * w, 4.5f * h, 5.2f * w, 8.5f * h, ink)
            drawRoundRect(3 * w, 8.4f * h, 7 * w, 9.2f * h, w / 3, w / 3, ink)
        }
        return java.io.ByteArrayOutputStream().also { all.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** The check of a message that comes while others wait, by its first word. */
    val words = ChatFollowUp { open, incoming, permit ->
        val newest = listOf(open.size)
        when (incoming.text.substringBefore(' ').lowercase()) {
            "only" -> ChatFollowUp.Verdict(ChatFollowUp.Kind.CHANGE, newest)
            "never" -> ChatFollowUp.Verdict(ChatFollowUp.Kind.TAKE_BACK, newest)
            "forget" -> ChatFollowUp.Verdict(ChatFollowUp.Kind.TAKE_BACK, open.indices.map { it + 1 })
            "instead" -> ChatFollowUp.Verdict(ChatFollowUp.Kind.TAKE_BACK_AND_ASK, newest)
            // Longer than anybody waits for it.
            "stuck" -> { while (permit.active()) Thread.sleep(50); ChatFollowUp.Verdict(ChatFollowUp.Kind.TAKE_BACK, newest) }
            else -> ChatFollowUp.NEXT
        }
    }

    /** The chat's part of the scripted planner. Null: not one of its words. */
    fun plan(asked: String, n: Int, view: ScreenView, history: List<Turn>, photo: MemoryPhoto?, sight: FileSight? = null): Decision? {
        fun say(text: String) = Decision(Act.Finish(text, ""), "Answering")
        if (n == 1) synchronized(this.asked) { this.asked += asked.replace("\n", " / ") }
        val stored = Decision(Act.Finish("It’s in the chat.", ""), "Answering")
        return when (asked.substringBefore(' ').lowercase()) {
            // The words of the agreed sketch, for a picture beside it.
            "when" -> if (asked == "When can I leave?") say("With 60 days’ notice, from June 1 on. It is in section 4, on page 3.") else null
            "what" -> if (asked == "What did we spend most on?") { Thread.sleep(20_000); say("On rent.") } else null
            "shop" -> if (n == 1) Decision(Act.OpenApp("Lab Bazaar"), "Opening the store") else Decision(Act.PutInChat(OFFERS), "Writing the comparison",
                following = listOf(Decision(Act.Finish("I’d take the Harlow Arc 5 from Nordlicht, 49 credits with delivery.", ""), "Answering")))
            "put" -> Decision(Act.PutInChat(NAMES), "Writing", following = listOf(stored))
            "whole" -> Decision(Act.PutInChat("", whole = true), "Writing", following = listOf(stored))
            "atlas-link" -> say((view.research?.get("untrusted_links") as? List<*>)?.singleOrNull().toString())
            "redisplay" -> LineWire.decode("""{"steps":[{"note":"Showing the answer","effect":"NONE","act":{"op":"ShowAnswer"}}],"notes":""}""", view)
            "atlas" -> {
                val end = Goodbye.mentioned(asked)
                if (n == 1) LineWire.decode("""{"skills":[],"steps":[{"note":"Checking the atlas","effect":"NONE","act":{"op":"Research","query":"look up the capital of France","facts":"","picture":"none","kind":"quick","answer":${!end}}}],"notes":""}""", view)
                else if (end && "Paris" in view.research.toString()) Decision(Act.Finish("Paris, says the atlas.", "", endCall = true), "Answering")
                else say("No result")
            }
            "deep" -> if (n == 1) Decision(Act.Research(asked, ""), "Looking it up", research = PhoneResearch.Selection("collect", "", emptyList())) else say("Done")
            "wish" -> if (history.isEmpty()) Decision(Act.OpenApp("Clock"), "Opening Clock") else say("I can open Clock for you in a call.")
            "insist" -> Decision(Act.OpenApp("Clock"), "Opening Clock")
            "fail" -> throw Blocked("The connection to the AI was lost twice, so I stopped.")
            "quote" -> say(view.items.getOrNull(1)?.text ?: "No quote")
            // Searches first, then says what it was asked, the messages that changed it included.
            "look" -> if (n == 1) Decision(Act.Research(asked, kind = ResearchKind.QUICK, answer = false), "Comparing how easy the lamps are to clean", research = PhoneResearch.Selection("collect", "", emptyList()))
                else say("You asked: " + asked.replace("\n", " / ")).copy(research = PhoneResearch.Selection("collect", "", emptyList()))
            "photo" -> say("Photo bytes: ${photo?.bytes?.size}")
            // What a planner is given of a file: whether it "has" these words, how many "pages" it sees, or what it "finds" by a step of its own.
            "file" -> (asked.lines().last().split(' ', limit = 3) + "").let { (_, what, more) ->
                val given = sight?.text.orEmpty()
                sight?.pictures?.forEachIndexed { i, (_, bytes) -> runCatching { java.io.File(PhoneService.active!!.cacheDir, "lab-page$i.jpg").writeBytes(bytes) } }
                when (what) {
                    // Reads one that the owner has deleted, and says what the phone tells a planner then.
                    "again" -> if (n > 1) say(history.last().result) else (PhoneService.active!!.application as PhoneApp).chat.let { chat ->
                        val lost = chat.page().orEmpty().flatMap { it.item?.files.orEmpty() }.first { chat.gone(it.id) }
                        Decision(Act.ReadFile(lost.id), "Reading it again")
                    }
                    // Copies from the third part what stands between two words, and says what the phone tells a planner then.
                    "copies" -> if (n > 1) say(history.last().result) else more.split('+').let { (from, to) ->
                        Decision(Act.Copy(null, from, to, view.files.firstOrNull()?.substringAfterLast("id ").orEmpty(), 3), "Copying from the file") }
                    "has" -> say(if (more.split('+').all { it in given }) "It is there." else "It is not there.")
                    "pages" -> say("Pages seen: ${sight?.pictures?.size}")
                    "slow" -> { Thread.sleep(6_000); say("That took a while.") }
                    else -> if (n > 1) say(if ("Found, the best" in given) "Found it. It is on page 3." else "Not found.") else
                        Decision(Act.ReadFile(view.files.firstOrNull()?.substringAfterLast("id ").orEmpty(), find = more.split('+')), "Looking in the file")
                }
            }
            // One picture, or several with "pictures". The scripted planner shows whatever it is given to see.
            "picture", "pictures" -> if (n == 1) Decision(Act.FindPictures(asked, several = asked.startsWith("pictures")), "Looking for pictures of the lamp", research = PhoneResearch.Selection("collect", "", emptyList()))
                else if (photo != null) {
                    // For the tool: what a planner sees.
                    runCatching { java.io.File(PhoneService.active!!.cacheDir, "lab-sheet.jpg").writeBytes(photo.bytes) }
                    // "recorded": the choice and the sentence of a real planner that was asked for one picture and chose three.
                    val show = if ("recorded" in asked) Act.ShowPictures(RECORDED, listOf(1, 2, 3)) else if (asked.startsWith("pictures")) Act.ShowPictures("Here are three.", listOf(1, 2, 3)) else Act.ShowPictures("The Pebble lamp in red, 12 inches tall.", listOf(1))
                    Decision(show, "Showing it", Effect.CHANGE, following = if (view.chat) emptyList() else listOf(Decision(Act.Finish("The picture is in the chat.", ""), "Answering")))
                } else say(NONE).copy(research = PhoneResearch.Selection("collect", "", emptyList()))
            else -> null
        }
    }
}