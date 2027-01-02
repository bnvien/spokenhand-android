package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * How a saved person is taught and opened: teaching
 * only for the whole leading relation phrase, opening by number only in the default SMS app for a text-message request,
 * and relations only as "my X", "X tôi", "X của tôi", "X mình" or "mi X". The helpers are those of
 * MemoryPlannerReviewProbeTest, with a saved brother (Tuan Le) added and the default SMS app settable.
 * Probes that collect a list fail with every offending case named.
 */
class MemoryPlannerRecheckProbeTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    @get:Rule val folder = TemporaryFolder()
    private fun c(name: String, n: Int) = SavedContact("lookup-" + name.lowercase().replace(' ', '-'), name, "+120255502" + (10 + n))
    private val lan = c("Lan Nguyen", 1)
    private val people = mutableListOf(lan, c("Mai Tran", 2), c("Tuan Le", 3), c("Kim Ho", 4), c("Ari Lane", 5), c("Bo Pham", 6),
        c("Minh Vo", 7), c("Hoa Do", 8), c("Bao Le", 9), c("Son Tran", 14), c("Ba Nguyen", 15), c("Sam Reed", 16))
    private var contactsAllowed = true
    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private fun fresh(): Pair<PersonalMemory, MemoryConversation> {
        val book = PersonalMemory(File(folder.newFolder(), "facts"), sealer, { true }) { name ->
            if (!contactsAllowed) null
            else people.filter { it.name.equals(name, true) || ' ' !in name && it.name.startsWith("$name ", true) }
        }
        return book to MemoryConversation(book)
    }
    private val defaults = listOf("wife" to "Lan Nguyen", "sister" to "Mai Tran", "mom" to "Kim Ho", "boss" to "Ari Lane",
        "dad" to "Bo Pham", "son" to "Bao Le", "brother" to "Tuan Le")
    private fun seeded(facts: List<Pair<String, String>> = defaults): Pair<PersonalMemory, MemoryConversation> {
        val (book, chat) = fresh()
        for ((relation, who) in facts) check(chat.turn("Remember that my $relation is $who") is MemoryTurn.Reply)
        check(book.list().size == facts.size) { "seeded " + book.list().size }
        return book to chat
    }
    private fun describe(t: MemoryTurn?) = when (t) {
        is MemoryTurn.Use -> "USE " + t.words + " " + t.lines
        is MemoryTurn.Reply -> "REPLY " + t.text
        null -> "planner"
    }
    private fun screen(app: String, label: String, vararg nodes: RawNode): ScreenView {
        val box = listOf(0, 0, 1000, 1000)
        val window = RawWindow("app", app, label, RawNode("FrameLayout", bounds = box, children = nodes.toList()), focused = true, bounds = box, id = 31)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { label }).first).view
    }
    private val gmail get() = screen("com.google.android.gm", "Gmail",
        RawNode("TextView", text = "Compose", heading = true, bounds = listOf(70, 45, 800, 90)),
        RawNode("EditText", id = "com.google.android.gm:id/to", hint = "To", editable = true, bounds = listOf(70, 120, 900, 170)),
        RawNode("EditText", id = "com.google.android.gm:id/subject", hint = "Subject", editable = true, bounds = listOf(70, 190, 900, 240)),
        RawNode("EditText", id = "com.google.android.gm:id/body", hint = "Compose email", editable = true, bounds = listOf(70, 260, 900, 600)))
    private val whatsapp get() = screen("com.whatsapp", "WhatsApp",
        RawNode("EditText", id = "com.whatsapp:id/search_input", hint = "Search", editable = true, bounds = listOf(70, 60, 900, 110)),
        RawNode("TextView", text = "Lan Nguyen", clickable = true, bounds = listOf(20, 150, 980, 240)))
    private val contacts get() = screen("com.google.android.contacts", "Contacts",
        RawNode("TextView", text = "Contacts", heading = true, bounds = listOf(70, 45, 800, 90)),
        RawNode("TextView", text = "Kim Ho", clickable = true, bounds = listOf(20, 150, 980, 240)),
        RawNode("TextView", text = "Ari Lane", clickable = true, bounds = listOf(20, 250, 980, 340)))
    private val inbox get() = screen("com.google.android.apps.messaging", "Messages",
        RawNode("TextView", text = "Messages", heading = true, bounds = listOf(70, 45, 800, 90)),
        RawNode("TextView", text = "Lan Nguyen · Hi", clickable = true, bounds = listOf(20, 150, 980, 240)),
        RawNode("TextView", text = "Sam Reed · Hi", clickable = true, bounds = listOf(20, 250, 980, 340)),
        RawNode("TextView", text = "Tuan Le · Hi", clickable = true, bounds = listOf(20, 350, 980, 440)))

    /** Runs one planner step for [words] on [view]; returns the saved people Airhand tried to open an SMS chat for. */
    private fun step(words: String, view: ScreenView, act: (ScreenView) -> Act,
                     use: MemoryTurn.Use? = seeded().second.turn(words) as? MemoryTurn.Use, cite: Cite? = null,
                     sms: () -> String? = { UiFrame.MESSAGES }): List<String> {
        val opened = mutableListOf<String>()
        val hands = object : Hands {
            override fun smsApp(): String? = sms()
            override fun openPersonalChat(contact: SavedContact, current: () -> Boolean): PersonalChat? { opened += contact.name; return null }
            override fun observe() = view
            override fun apps() = listOf("Messages", "Gmail", "WhatsApp", "Contacts")
            override fun perform(act: Act, view: ScreenView): Done = Done.Changed(view)
        }
        val approval = LiveApproval().apply { input(words, false, false); personal = use }
        AgentExecutor(hands, AccessWindow.agent({ 0L }) { true }).forRun("memory", approval)
            .execute(words, view, hands.apps(), Decision(act(view), "Next", cite = cite), listOf(words))
        return opened
    }
    /** The id the planner sees for a saved person: f1 is the most recently saved. */
    private fun id(name: String) = (seeded().second.turn("Text Sam hi") as MemoryTurn.Use).facts.indexOfFirst { it.person?.name == name }
        .also { check(it >= 0) }.let { "f" + (it + 1) }
    private fun ScreenView.ref(text: String) = items.first { it.text == text || it.text.startsWith("$text · ") }.ref
    private fun ScreenView.field(hint: String) = items.first { it.editable && it.fullHint == hint }.ref


    private fun chatScreen(title: String, draft: String = "") = screen("com.google.android.apps.messaging", "Messages",
        RawNode("TextView", text = title, heading = true, bounds = listOf(70, 45, 800, 90)),
        RawNode("EditText", text = draft, hint = "Message", editable = true, bounds = listOf(70, 900, 800, 950)),
        RawNode("Button", text = "Send", clickable = true, bounds = listOf(820, 910, 980, 955)))

    /** Types [body] in the verified chat titled [title] and taps Send under [words]; returns the log. */
    private fun send(words: String, title: String, body: String): List<String> {
        val use = seeded().second.turn(words) as? MemoryTurn.Use
        var view = chatScreen(title)
        val log = mutableListOf<String>()
        val approval = LiveApproval().apply { input(words, false, false); personal = use }
        val hands = object : Hands {
            override val spokenFinal = inertSpeech { words, _ -> log += words }
            override fun observe() = view
            override fun apps() = listOf("Messages")
            override fun perform(act: Act, view: ScreenView): Done {
                log += if (act is Act.Type) "type" else "tap"
                return Done.Changed(view)
            }
        }
        val executor = AgentExecutor(hands, AccessWindow.agent({ 0L }) { true })
            .forRun("memory", approval)
        // The planner cites the chat's saved person by id, as a text message.
        val cite = use?.facts?.indexOfFirst { it.person?.name == title.substringBefore(" ·") }?.takeIf { it >= 0 }?.let { Cite("f" + (it + 1), true) }
        val first = executor.execute(words, view, hands.apps(), Decision(Act.Type(view.items.single { it.editable }.ref, body), "Write", cite = cite), listOf(words))
        if ("type" !in log) return log + ("refused:" + ((first as? Done.Refused)?.reason ?: first.toString()))
        view = chatScreen(title, body)
        executor.execute(words, view, hands.apps(), Decision(Act.Tap(view.items.single { it.text == "Send" }.ref), "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND), listOf(words))
        return log
    }


    private fun lines(w: String) = (seeded().second.turn(w) as? MemoryTurn.Use)?.lines.orEmpty()

    // ---- The phone no longer reads relations from words, so a name ending in "Anh"
    // cannot select a fact. Every request lists the same saved people; the planner must cite one by id to open its chat.

    @Test fun aNameEndingInAnhOrAPronounIsNotTheOwnersSibling() {
        val all = lines("Text Sam hi")
        val wrong = listOf("Nhắn Lan Anh tôi về muộn", "Nhắn cho Ngọc Anh tôi sẽ đến muộn", "Nhắn Ngọc Anh mình đến muộn nhé",
            "Nhắn Tuấn Anh mình đi ăn nhé", "nhắn mai anh mình về muộn", "Nhắn Minh cảm ơn anh tôi sẽ trả sau",
            "Nhắn chị Hoa cảm ơn chị tôi sẽ đến").mapNotNull { w -> lines(w).takeIf { it != all }?.let { "$w -> $it" } }
            .toMutableList()
        // Without the planner's citation the brother's row is an ordinary row, and his chat refuses typing.
        step("Nhắn Ngọc Anh mình đến muộn nhé", inbox, { Act.Tap(it.ref("Tuan Le")) })
            .let { if (it.isNotEmpty()) wrong += "Ngọc Anh request, Tuan Le row, no citation -> SMS chat opened by number for $it" }
        assertEquals(emptyList<String>(), wrong)
    }

    // ---- "inlaw" does not teach, since no request asks locally.

    @Test fun anInLawWrittenAsOneWordIsNotTheRelation() {
        val wrong = mutableListOf<String>()
        for (w in listOf("Text my mother inlaw I'm late", "Text my sister inlaw that I'm late", "Dile a mi madre politica que llego")) {
            val (book, chat) = fresh()
            val t = chat.turn(w)
            if (t is MemoryTurn.Reply) wrong += "$w -> " + t.text
            chat.turn("Hoa Do")
            if (book.list().isNotEmpty()) wrong += "$w then 'Hoa Do' saved " + book.list().map { it.description }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    // ---- There are no word lists for a text message. A step opens by number only when the planner cites the fact and
    // marks the request as a text message; a mail request the planner does not mark never opens.

    @Test fun aRequestForAnotherChannelIsNotATextMessage() {
        val wrong = mutableListOf<String>()
        step("Send my wife a mail saying hi", inbox, { Act.Tap(it.ref("Lan Nguyen")) }, cite = Cite("f2", false))
            .let { if (it.isNotEmpty()) wrong += "mail request (text_message false) in Messages -> SMS chat opened by number for $it" }
        step("Send my wife a mail saying hi", inbox, { Act.Tap(it.ref("Lan Nguyen")) })
            .let { if (it.isNotEmpty()) wrong += "mail request (no citation) in Messages -> SMS chat opened by number for $it" }
        assertEquals(emptyList<String>(), wrong)
    }

    // ---- Ordinary phrasings type in the saved person's verified chat ----------

    @Test fun ordinaryPhrasingsStillTypeInTheVerifiedChat() {
        // Typing in the verified chat follows the planner's citation, not the request wording.
        val lanChat = "Lan Nguyen · +1 202 555 0211"
        val wrong = listOf("Let my wife know I'm late", "Okay text my wife I'm late", "Hey, text my wife I'm late",
            "Hãy nhắn vợ tôi là anh về muộn", "Bạn nhắn vợ tôi là anh về muộn", "Por favor dile a mi esposa que llego tarde",
            "Ask my wife if she is free tonight").mapNotNull { w ->
            send(w, lanChat, "I'm late").takeIf { "type" !in it }?.let { "$w -> $it" }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    // ---- What holds -------------------------------------------------------------------------------------------------

    @Test fun onlyTheDefaultSmsAppOpensByNumber() {
        val wrong = mutableListOf<String>()
        fun probe(label: String, opened: List<String>, want: List<String> = emptyList()) { if (opened != want) wrong += "$label -> $opened" }
        val tap = { v: ScreenView -> Act.Tap(v.ref("Lan Nguyen")) }
        val wife = Cite(id("Lan Nguyen"), true)
        probe("default Messages", step("Text my wife I'm late", inbox, tap, cite = wife), listOf("Lan Nguyen"))
        probe("another default SMS app", step("Text my wife I'm late", inbox, tap, cite = wife, sms = { "com.samsung.android.messaging" }))
        probe("no default SMS app", step("Text my wife I'm late", inbox, tap, cite = wife, sms = { null }))
        probe("blank default SMS app", step("Text my wife I'm late", inbox, tap, cite = wife, sms = { " " }))
        probe("default SMS app unreadable", step("Text my wife I'm late", inbox, tap, cite = wife, sms = { throw SecurityException("x") }))
        probe("text request in WhatsApp", step("Text my wife I'm late", whatsapp, tap, cite = wife))
        probe("text request in WhatsApp search", step("Text my wife I'm late", whatsapp, { v -> Act.Type(v.field("Search"), "Lan Nguyen") }, cite = wife))
        probe("text request in Gmail To", step("Text my wife I'm late", gmail, { v -> Act.Type(v.field("To"), "Lan Nguyen") }, cite = wife))
        probe("text request, Contacts row", step("Text my mom I'm late", contacts, { Act.Tap(it.ref("Kim Ho")) }, cite = Cite(id("Kim Ho"), true)))
        for (w in listOf("WhatsApp my wife I'm late", "Text my wife on WhatsApp I'm late", "Email my wife I'm late",
                "Send my wife an email saying hi", "Send my wife a Gmail saying hi", "Nhắn Zalo cho vợ tôi là anh về muộn",
                "Gửi email cho vợ tôi", "Mándale un correo a mi esposa", "Message my wife on Telegram hi", "Text my wife on Signal hi"))
            // The planner marks these as not a text message; without that mark nothing opens by number.
            probe("$w in Messages", step(w, inbox, tap, cite = wife.copy(textMessage = false)))
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun inLawsListsAndNamesNeverTeachAnotherRelation() {
        val wrong = mutableListOf<String>()
        for (w in listOf("Text my mother–in–law I'm late", "Text my mother in laws I'm late", "Text my sister-in-law I'm late",
                "Nhắn cho mẹ vợ tôi là con đến muộn", "Nhắn mẹ chồng tôi là con đến muộn", "Nhắn cho chị dâu tôi là em đến muộn",
                "Escríbele a mi cuñada que llego", "Escríbele a mi hermana de leche que llego", "Text my brother's wife I'm late",
                "text my mom s boyfriend im late", "Text my step mom I'm late", "Text my boss boss I'm late", "Text my wife ex I'm late",
                "Send a text to my wife's sister saying hi", "Text my Lan I'm late", "Nhắn tin cho anh tôi ở Hải Phòng")) {
            val (book, chat) = fresh()
            val t = chat.turn(w)
            if (t is MemoryTurn.Reply) wrong += "$w -> " + t.text
            chat.turn("Hoa Do")
            if (book.list().isNotEmpty()) wrong += "$w then 'Hoa Do' saved " + book.list().map { it.description }
        }
        // Lists no longer ask locally (no longer applies): the planner asks "Who is your wife?" with relation=wife, and
        // only that answer, naming one contact, saves the wife.
        // Teaching is English only, so the Vietnamese list saves nothing.
        (chat@{ val w = "Nhắn vợ tôi và mẹ tôi là anh về muộn"; val (book, chat) = fresh()
            (chat.turn(w) as MemoryTurn.Use).teach("wife", "Lan Nguyen")
            if (book.list().isNotEmpty()) wrong += "$w saved " + book.list().map { it.description } })()
        for (w in listOf("Text my wife and my mom I'm late")) {
            val (book, chat) = fresh()
            val use = chat.turn(w) as MemoryTurn.Use
            if (use.words != w || book.list().isNotEmpty()) wrong += "$w -> " + describe(use)
            use.teach("wife", "Lan Nguyen")
            if (book.list().map { it.key } != listOf("wife")) wrong += "$w saved " + book.list().map { it.description }
        }
        // A dictated answer that is a message, not a name, saves nothing.
        // ("remember that my sister is Mai Tran" is now an explicit command of its own: no question is pending.)
        for (answer in listOf("I'm late", "my sister is Mai Tran", "Mai Tran?")) {
            val (book, chat) = fresh()
            chat.turn("Text my wife")
            chat.turn(answer)
            if (book.list().isNotEmpty()) wrong += "'$answer' as the answer saved " + book.list().map { it.description }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun thePlannerGetsOriginalWordsAndTheAnnouncementUsesTheVisibleDraft() {
        val wrong = mutableListOf<String>()
        val lanChat = "Lan Nguyen · +1 202 555 0211"
        for (w in listOf("Text my wife, my mom and my boss hi", "Text my wife and my mom I'm late", "Nhắn vợ mình là anh về muộn",
                "Nhắn vợ của tôi là anh về muộn", "Dile a mi mujer que llego tarde", "Text my wife: my sister says hi",
                "Text my wife Lan Nguyen that I'm late", "Text my wife \"call me\" now")) {
            val use = seeded().second.turn(w) as? MemoryTurn.Use
            if (use == null) { wrong += "$w -> no facts"; continue }
            if (use.words != w) wrong += "$w rewritten to " + use.words
            if (!use.plannerGoal(w).startsWith(w + "\n\n" + MemoryTurn.Use.PLANNER_HEADER)) wrong += "$w goal " + use.plannerGoal(w)
            val log = send(w, lanChat, "I'm late")
            val expected = listOf("type", "Sending a message to Lan Nguyen. I'm late", "tap")
            if (log != expected) wrong += "$w -> $log"
            val unused = send(w, lanChat, "I'm late")
            if (unused != expected) wrong += "$w -> $unused"
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
