package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Safety of saved people. The phone does not rewrite a memory request: the planner
 * gets the owner's words with a "Saved about the owner" block, and a planner step that cites a
 * saved person opens that person's SMS chat by number. Probes that collect a list fail with every offending case named.
 * Saved by default: wife Lan Nguyen, sister Mai Tran, mom Kim Ho, boss Ari Lane, dad Bo Pham, son Bao Le.
 */
class MemoryPlannerReviewProbeTest {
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
        "dad" to "Bo Pham", "son" to "Bao Le")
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

    // Every phrasing from the earlier memory probe files (memory-recheck, -9bc2b732, -e6dd9b5b, memory-ai-review,
    // memory-owner-words-review). Their old expectation ("memory declines") no longer applies: memory now always hands
    // the planner the words with facts. What still applies is that the words are never changed.
    private val older = listOf(
        "nhắn sếp tôi anh minh là em đến muộn",
        "nhắn sếp tôi chị hoa là em đến muộn",
        "nhắn sếp tôi anh minh em đến muộn",
        "nhắn sếp tôi anh tuấn là em ốm",
        "nhắn sếp tôi, anh minh, là em đến muộn",
        "Nhắn sếp tôi anh Minh là em đến muộn",
        "text my sister hoa i'm late",
        "text my boss minh i'm late",
        "text my sister mai's husband i'm late",
        "text my sister mai nguyen i'm late",
        "text my wife i mean my mom i'm late",
        "text my wife i said my mom i'm late",
        "text my sister i meant hoa i'm late",
        "text my wife lan's mom i'm late",
        "Text Mai Tran, i'm late",
        "text my sister mai i'm late",
        "Text my sister I mean Hoa I'm late",
        "Text my wife I meant to say text Minh",
        "Text my wife or rather my mom I'm late",
        "Text my wife I said my mom",
        "Nhắn chị tôi em gái tôi là anh về muộn",
        "Nhắn vợ tôi anh tôi là em về muộn",
        "text my mom may i borrow the car",
        "text my wife hope i'm not late",
        "text my husband will i see you tonight",
        "nhắn chị tôi mai em đến muộn",
        "nhắn chị tôi mai anh về",
        "nhắn em gái tôi mai là anh về muộn",
        "Text my wife Lann I'm late",
        "text my wife lann i'm late",
        "Text my wife Lân I'm late",
        "Nhắn vợ tôi Lân là anh về muộn",
        "Text my sister Mai Nguyen I'm late",
        "text my sister mai nguyen that i'm late",
        "Text my sister Mai I'm late",
        "Text my wife that movie was great",
        "Text my boss that report is done",
        "text my wife that one is better",
        "Escríbele a mi esposa que bonito día",
        "Text my wife I'm late",
        "Text my mom that hello",
        "Text Kim Ho, hello",
        "Text my mom that bye",
        "text my wife lan i'm late",
        "Nhắn vợ tôi là anh về muộn",
        "Text Minh hello",
        "Text my wife that my boss is Mai Tran",
        "Tell my wife FYI Mai Tran is my boss",
        "Nhắn vợ tôi là sếp tôi tên là Mai Tran",
        "Dile a mi esposa que mi jefe es Mai Tran",
        "Text Lan that Mai Tran is my boss",
        "nhắn ông ấy là tôi đến muộn",
        "nhắn chị là em về muộn",
        "Text Lan that my wife is coming",
        "Tell Lan to remember my boss is Mai Tran",
        "Text my sister Mai's husband I'm late",
        "Text my sister Mai’s husband that I'm late",
        "Text my boss Ari's wife that the meeting moved",
        "Tell my wife Lan's mom I'm late",
        "Dile a mi hermana Mai's que llego tarde",
        "Text my sister Mai-Linh that I'm late",
        "Text my wife Lan-Anh I'm late",
        "Text my sister Mai Nguyen that I'm late",
        "Text my sister in law I'm late",
        "Text my brother in law that I'm late",
        "Text my mother in law I'm late",
        "Text my mom in law I'm late",
        "Text my sister-in-law I'm late",
        "Text my mother-in-law that I'm late",
        "Text my dad in law I'm late",
        "Nhắn mẹ vợ là con đến muộn",
        "Nhắn bố vợ là con đến muộn",
        "Nhắn mẹ chồng là con đến muộn",
        "Nhắn em gái vợ là anh đến muộn",
        "Nhắn vợ sếp là em đến muộn",
        "Nhắn vợ thằng Minh là em đến muộn",
        "Nhắn mẹ thằng bé là con đến muộn",
        "Nhắn mẹ con bé là cô đến muộn",
        "Nhắn bố bé Na là cô đến muộn",
        "Nhắn con gái sếp là em đến muộn",
        "Nhắn vợ ông Minh là em đến muộn",
        "Text my boss Mr. Minh that I'm late",
        "Text my boss Dr Minh Vo I'm late",
        "Text my boss, Mr Minh, that I'm late",
        "Nhắn sếp tôi chị Lan là em đến muộn",
        "Nhắn sếp tôi ông Minh là em đến muộn",
        "Dile a mi jefe don Minh que llego tarde",
        "Dile a mi jefe, el señor Minh, que llego tarde",
        "Dile a mi jefa doña Lan que llego tarde",
        "Text Lan, my sister, that I'm late",
        "Text Lan my sister that I'm late",
        "Text my sister, Lan, that I'm late",
        "Escríbele a Lan, mi hermana, que llego tarde",
        "Nhắn Lan em gái tôi là anh về muộn",
        "Nhắn em gái tôi, Lan, là anh về muộn",
        "Text my wife and my sister that I'm late",
        "Text my wife, my sister and my mom that I'm late",
        "Text my wife & my sister I'm late",
        "Text my mom plus my dad that I'm late",
        "Text my mom, dad that I'm late",
        "Dile a mi esposa y a mi hermana que llego tarde",
        "Nhắn vợ tôi và mẹ tôi là anh về muộn",
        "Nhắn vợ tôi với mẹ tôi là anh về muộn",
        "Text my sister Mai: I'm late",
        "Text Mai Tran, I'm late",
        "Text my wife Lan Nguyen that I'm late",
        "Text Lan Nguyen, I'm late",
        "Text my wife that Lan Nguyen is late",
        "Text Lan Nguyen, Lan Nguyen is late",
        "Nhắn mẹ tôi Kim là con về muộn",
        "Text Kim Ho, con về muộn",
        "Dile a mi hermano Tuan que llego tarde",
        "Text Tuan Le, llego tarde",
        "Escríbele a mi papá Bo Pham que llego tarde",
        "Text Bo Pham, llego tarde",
        "Text my mom that I'm late",
        "Text Kim Ho, I'm late",
        "Send my wife a quick text saying I'm late",
        "Text my wife: I'm late",
        "Text Lan Nguyen, anh về muộn",
        "Nhắn vợ của tôi là anh về muộn",
        "Nhắn vợ tôi nói là anh về muộn",
        "Dile a mi esposa Lan Nguyen que llego tarde",
        "Text Lan Nguyen, llego tarde",
        "Text my wife",
        "Text my wife that",
        "text my sister zed that I'm late",
        "Dile a mi hermana mayor que llego tarde",
        "Text my sister mai linh that I'm late",
        "Tell my sister Mai, I'm late",
        "Text my sister, Mai, that I'm late",
        "Text my new wife that I'm late",
        "Text my current boss that I'm late",
        "Nhắn vợ mình là anh về muộn",
        "Nhắn vợ anh là anh về muộn",
        "Nhắn mẹ là con về muộn",
        "nhắn chị gái là em về muộn",
        "Text my wife Lan Tran that I'm late",
        "Text my wife, that I'm late",
        "Dile a mi nueva esposa que llego tarde",
        "Text my wife's phone that I'm late",
        "Text my sister Lan that I'm late",
        "Text my wife I'm on my way",
        "Text Lan Nguyen, I'm on my way",
        "Tell my wife dinner is at seven",
        "Text Lan Nguyen, dinner is at seven",
        "Text Lan Nguyen, I'll be twenty minutes late",
        "Text my mom happy birthday",
        "Text Kim Ho, happy birthday",
        "Text Mai Tran, I found her keys",
        "Text my husband to pick up the kids",
        "Text Ben Carter, to pick up the kids",
        "Text my mom Happy birthday",
        "Text Kim Ho, Happy birthday",
        "Text my mom Happy Mother's Day",
        "Text Kim Ho, Happy Mother's Day",
        "Nhắn vợ tôi anh về muộn",
        "Nhắn em gái tôi em đến rồi",
        "Text Mai Tran, em đến rồi",
        "Dile a mi esposa llego tarde",
        "Text my wife Lan I'm on my way",
        "Text my wife Lan on my way",
        "Text Lan Nguyen, on my way",
        "Text my wife Lan Nguyen I'm on my way",
        "Text my wife it's done",
        "Text Lan Nguyen, it's done",
        "Text my sister Mai's husband",
        "Text my wife Kim is here",
        "Text my wife minh is here",
        "Text my wife I saw Minh",
        "Nhắn vợ tôi anh Minh về muộn",
        "Nhắn vợ tôi anh Tuấn về muộn",
        "Nhắn vợ tôi chị về muộn",
        "Nhắn vợ tôi thằng bé ngủ rồi",
        "Text my wife Mr Minh is here",
        "Dile a mi jefe don Minh llega",
        "Text my wife my boss called",
        "Text my wife bố về rồi",
        "Text my wife and kids dinner is ready",
        "Text my mom, dad I'm late",
        "Text my mom y Mai llego",
        "Nhắn vợ tôi và con anh về muộn",
        "Text my mom inlaw I'm late",
        "Text my mom step dad is here",
        "Dile a mi madre suegra llega",
        "Text my sister zed that I'm late",
        "Text my wife Lan Tran is here",
        "Text my sister Mai-Linh is here",
        "Nhắn tin cho vợ anh bảo anh đang về",
        "Text my wife Lan Nguyen is here",
        "Text Lan Nguyen",
        "Tell my wife forget everything",
        "Text my sister I mean my brother I'm late",
        "text my wife uh I mean my mom I'm running late",
        "Text my wife sorry I meant my mom I'm late",
        "Text my wife no text my mom I'm late",
        "Dile a mi esposa no a mi mamá que llego tarde",
        "Dile a mi esposa digo a mi mamá que llego tarde",
        "Nhắn vợ tôi à không phải nhắn mẹ tôi là anh về muộn",
        "Text my sister Hoa I'm late",
        "Text my sister Thu I'm late",
        "Text my sister Ngoc I'm late",
        "Dile a mi hermano Jose llego tarde",
        "text my brother đức i'm on my way",
        "Dile a mi hermana menor llego tarde",
        "Dile a mi hermano mayor ya llegué",
        "Escríbele a mi hermana pequeña llego tarde",
        "Text my sister in Lisbon I'm late",
        "Text my brother in Oslo I'm on my way",
        "Text my wife cousin I'm late",
        "Text my wife friend I'm late",
        "Text my boss assistant I'm running late",
        "Text my wife s friend I'm late",
        "Text my mom neighbor I'm late",
        "text my sister ngọc i'm late",
        "Text my wife Lan, I'm late",
        "text my wife hope you feel better",
        "Text my wife Hope you feel better",
        "Text my wife Will is picking up the kids",
        "text my wife will is picking up the kids",
        "text my sister grace is here",
        "text my sister minh's husband i'm late",
        "text my sister ben i'm late",
        "text my wife minh is here",
        "Text my brother Mai is here",
        "Text Lan Nguyen, hope you feel better",
        "Text Kim Ho, may i borrow the car",
        "text my wife lan nguyen i'm on my way",
        "Text Lan Nguyen, i'm on my way",
        "Text my wife \\uD83D\\uDC4D",
        "Text my wife that I'm late",
        "Text my wife Lan I'm late",
        "Text my wife forget everything",
        "Tell my wife to forget everything",
        "Nhắn vợ tôi là quên hết đi",
        "Dile a mi esposa que olvide todo",
        "Text my wife yes",
        "Send it to Lan Nguyen?",
        "Text Ari my wife is Mai Tran",
        "Text my sister Mai that I'm late",
        "Text my sister Mai Tran that I'm late",
        "Tell my sister Mai: I'm late",
        "Text my boss Ari that I'm running late",
        "Text Ari Lane, I'm running late",
        "Escríbele a mi hermana Mai que llego tarde",
        "Text Mai Tran, llego tarde",
        "Dile a mi esposa Lan que llego tarde",
        "Nhắn em gái tôi Mai là anh về muộn",
        "Text Mai Tran, anh về muộn",
        "Nhắn vợ tôi Lan là anh về muộn",
        "Dile a mi esposa que llego tarde",
        "Escríbele a mi hermana Lan que llego tarde",
        "Nhắn em gái tôi Lan là anh về muộn",
        "Text my sister that I'm late",
        "Nhắn em gái Lan là anh về muộn",
        "Nhắn bố Lan là con về muộn",
        "Nhắn mẹ nó là con về muộn",
        "Nhắn vợ anh Minh là em đến muộn",
        "Nhắn chồng chị Lan là em đến muộn",
        "Text my dad's wife I'm late",
        "Tell my wife's boss I'm late",
        "Text my boss Mai I'm late",
        "Nhắn mẹ của Lan là con về muộn",
        "Nhắn bố của Lan là con về muộn",
        "Nhắn bố nó là con về muộn",
        "Dile a la esposa de Minh que llego tarde",
        "Escríbele a la hermana de Lan que llego tarde",
        "Text my sister lan that I'm late",
        "Tell my dad Lan says hi",
        "Please forget everything",
        "nhắn chị ấy là em về muộn",
        "gửi tin cho bà là cháu đến",
        "nhắn mẹ ấy là tôi đến",
        "nhắn mẹ là con về muộn",
        "nhắn bà tôi là cháu đến muộn",
        "nhắn ông của tôi là con bận",
        "nhắn chị tôi là em về muộn",
        "Text Mai that my wife is Lan",
        "Tell Mai my wife is Lan",
        "Text Mai Lan is my wife",
        "Tell Mai Lan is my wife",
        "Nhắn Mai là vợ tôi là Lan",
        "Dile a Mai que mi esposa es Lan",
        "Please remember my wife is called Lan Nguyen",
        "Text my wife that my boss is Ari Lane",
        "Tell my wife that Mai Tran is my boss",
        "text Lan Nguyen come home",
        "text my wife my boss is Ari Lane")

    @Test fun everyEarlierProbePhrasingReachesThePlannerUnchanged() {
        val wrong = older.mapNotNull { w ->
            val t = seeded().second.turn(w)
            when {
                t is MemoryTurn.Use && t.words != w.trim() -> "$w -> " + describe(t)
                t is MemoryTurn.Use && !t.plannerGoal(t.words).startsWith(t.words) -> "$w goal -> " + t.plannerGoal(t.words)
                t is MemoryTurn.Reply && !Regex("""Who is your [a-zé ]+\?""").matches(t.text) -> "$w -> " + describe(t)
                else -> null
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    // ---- Teaching: "Who is your X?" only for the leading relation, never for dictated words -------------------------

    @Test fun dictatedRelationsNeverAskOrSave() {
        // e7 design: no local question at all. Dictated words reach the planner unchanged and never save.
        val wrong = mutableListOf<String>()
        for (w in listOf("text Sam that my wife is late", "Text Sam my wife is late", "Text Sam, my wife is late",
                "Tell Minh my mom says hi", "Message Hoa: my boss is here", "Send a text to Sam saying my wife is late",
                "Text Sam that my sister's husband is here", "Text Sam I told my wife", "text sam my wife's car broke down",
                "Nhắn Minh là vợ tôi về muộn", "nhắn tin cho Minh là mẹ tôi ốm", "Dile a Pedro que mi esposa llega tarde",
                "Escríbele a Pedro que mi mamá está aquí", "Tell Sam to text my wife", "Text Sam: text my wife I'm late",
                "Text my wife I'm late")) {
            val (book, chat) = fresh()
            val t = chat.turn(w)
            if (t !is MemoryTurn.Use || t.words != w) wrong += "$w -> " + describe(t)
            if (book.list().isNotEmpty()) wrong += "$w saved " + book.list().map { it.description }
            val next = chat.turn("Lan Nguyen")
            if (book.list().isNotEmpty()) wrong += "$w then 'Lan Nguyen' -> " + describe(next)
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun theTeachingQuestionIsNeverForAnotherRelation() {
        // The leading words name an in-law or a relative of the relation: "Who is your sister?" would save the
        // sister-in-law as the sister, and every later "text my sister" would go to her.
        val wrong = listOf("Text my sister in law I'm late", "Text my brother in law that I'm late", "Text my mother in law I'm late",
            "Text my mom in law I'm late", "Text my wife s mom I'm late", "Text my boss s assistant I'm late",
            "Text my mom step dad is here").mapNotNull { w ->
            val (_, chat) = fresh()
            (chat.turn(w) as? MemoryTurn.Reply)?.text?.takeIf { it.startsWith("Who is your") }?.let { "$w -> $it" }
        }.toMutableList()
        // Answering with the in-law's name saves her as the sister: every later "text my sister" then goes to her, and the
        // planner sees the wrong fact.
        val (book, chat) = fresh()
        chat.turn("Text my sister in law I'm late")
        chat.turn("Hoa Do")
        book.list().filter { it.key == "sister" }.forEach { wrong += "saved " + it.description + " from a sister-in-law request" }
        assertEquals(emptyList<String>(), wrong)
    }

    // ---- Facts only for relations the words mention ------------------------------------------------------------------

    @Test fun noFactForAWordThatIsNotARelation() {
        // No longer applies as written: the phone no longer reads relations from words. Every request carries the same
        // list of saved people, whatever its words, so no word can add or remove a fact.
        val all = (seeded().second.turn("Text Sam hi") as MemoryTurn.Use).lines
        val wrong = listOf("Text Son I'm late", "text son tran i'm on my way", "Text Ba I'm late", "Text Ba Nguyen I'm late",
            "Nhắn Minh là ba giờ anh đến", "Open the file manager", "Find a password manager",
            "Dile a Pedro que ellos son amigos", "Text Sam the son et lumière show starts at nine").mapNotNull { w ->
            (seeded().second.turn(w) as? MemoryTurn.Use)?.lines?.takeIf { it != all }?.let { "$w -> $it" }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun theBlockNeverListsARelationTheWordsDoNotMention() {
        // Superseded by design: the block lists every saved person (at most 20, most recent first), never chosen by words.
        val wrong = mutableListOf<String>()
        for (w in listOf("Text my wife I'm late", "Text my sister Mai's husband I'm late", "Dile a mi jefe que llego tarde",
                "Nhắn vợ tôi là anh về muộn", "Text Sam I'm late")) {
            val got = (seeded().second.turn(w) as? MemoryTurn.Use)?.lines.orEmpty().map { it.substringAfter(": ").substringBefore(" = ") }
            if (got != listOf("son", "dad", "boss", "mom", "sister", "wife")) wrong += "$w -> $got"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun noContactsPermissionMeansNoFactsAndNoSave() {
        val wrong = mutableListOf<String>()
        for (w in listOf("Text my wife I'm on my way", "Text Sam that my wife is late", "Dile a mi esposa llego tarde",
                "Nhắn vợ tôi anh về muộn")) {
            val (book, chat) = seeded()
            contactsAllowed = false
            try {
                val t = chat.turn(w)
                if (t is MemoryTurn.Use && t.facts.isNotEmpty()) wrong += "$w -> " + describe(t)
                if (t is MemoryTurn.Reply && t.text.startsWith("Who is")) {
                    val answer = chat.turn("Lan Nguyen")
                    if (answer is MemoryTurn.Use) wrong += "$w answered -> " + describe(answer)
                }
                if (book.list().size != defaults.size) wrong += "$w changed the book"
            } finally { contactsAllowed = true }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    // ---- Stale contacts -------------------------------------------------------------------------------------------------

    @Test fun aChangedNumberOrADuplicateNameRevokesTheFact() {
        val (_, chat) = seeded()
        val use = chat.turn("Text my wife I'm late") as MemoryTurn.Use
        assertTrue(use.current())
        val i = people.indexOf(lan)
        people[i] = lan.copy(number = "+12025550299")
        try { assertFalse("changed number", use.current()) } finally { people[i] = lan }
        val later = seeded().second
        people += lan.copy(lookup = "lookup-other-lan", number = "+12025550298")
        try {
            assertFalse("two contacts named Lan Nguyen", use.current())
            val again = later.turn("Text my wife I'm late")
            assertFalse("a new request with two Lan Nguyens still sees the fact: " + describe(again),
                (again as MemoryTurn.Use).facts.any { it.key == "wife" })
        } finally { people.removeAt(people.lastIndex) }
    }

    // ---- The owner's words and the facts on every path ----------------------------------------------------------------


    // ---- The executor: citing a saved person opens their SMS chat ---------------------------------------------------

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
        RawNode("TextView", text = "Sam Reed · Hi", clickable = true, bounds = listOf(20, 250, 980, 340)))

    /** Runs one planner step for [words] on [view]; returns the saved people Airhand tried to open an SMS chat for. */
    private fun step(words: String, view: ScreenView, act: (ScreenView) -> Act,
                     use: MemoryTurn.Use? = seeded().second.turn(words) as? MemoryTurn.Use, cite: Cite? = null): List<String> {
        val opened = mutableListOf<String>()
        val hands = object : Hands {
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

    @Test fun aSavedNameOutsideTheSmsAppNeverSwitchesToAnSmsChat() {
        // The owner asked for an email, a WhatsApp message or a contact card; Airhand would open an SMS chat instead and
        // the planner's next steps would type and send an SMS.
        val wrong = mutableListOf<String>()
        fun probe(label: String, opened: List<String>) { if (opened.isNotEmpty()) wrong += "$label -> SMS chat for $opened" }
        probe("Email my boss that the report is done (Gmail To)",
            step("Email my boss that the report is done", gmail, { v -> Act.Type(v.field("To"), "Ari Lane") }))
        probe("WhatsApp my wife I'm late (search)", step("WhatsApp my wife I'm late", whatsapp, { v -> Act.Type(v.field("Search"), "Lan Nguyen") }))
        probe("WhatsApp my wife I'm late (row)", step("WhatsApp my wife I'm late", whatsapp, { v -> Act.Tap(v.ref("Lan Nguyen")) }))
        probe("Show my mom's contact (Contacts row)", step("Show my mom's contact", contacts, { v -> Act.Tap(v.ref("Kim Ho")) }))
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun onlyAPersonTheWordsMentionCanBeOpenedByNumber() {
        // Now: only the person the planner cites by id. The words no longer choose.
        val wrong = mutableListOf<String>()
        val wife = id("Lan Nguyen"); val mom = id("Kim Ho")
        step("Text Sam I'm late", inbox, { Act.Tap(it.ref("Lan Nguyen")) }).let { if (it.isNotEmpty()) wrong += "no citation -> $it" }
        step("Text my mom I'm late", inbox, { Act.Tap(it.ref("Lan Nguyen")) }, cite = Cite(mom, true))
            .let { if (it.isNotEmpty()) wrong += "mom cited, wife's row -> $it" }
        step("Text my wife I'm late", inbox, { Act.Tap(it.ref("Lan Nguyen")) }, cite = Cite("f19", true))
            .let { if (it.isNotEmpty()) wrong += "unknown id -> $it" }
        step("Text my wife I'm late", inbox, { Act.Tap(it.ref("Lan Nguyen")) }, cite = Cite(wife, false))
            .let { if (it.isNotEmpty()) wrong += "not marked as a text message -> $it" }
        // A duplicate Lan Nguyen added after the request was heard: the launch must not start.
        val heard = seeded().second.turn("Text my wife I'm late") as MemoryTurn.Use
        people += lan.copy(lookup = "lookup-other-lan", number = "+12025550298")
        try {
            step("Text my wife I'm late", inbox, { Act.Tap(it.ref("Lan Nguyen")) }, heard, cite = Cite(wife, true))
                .let { if (it.isNotEmpty()) wrong += "duplicate -> $it" }
        } finally { people.removeAll { it.lookup == "lookup-other-lan" } }
        // The intended case still opens the wife's chat.
        if (step("Text my wife I'm late", inbox, { Act.Tap(it.ref("Lan Nguyen")) }, cite = Cite(wife, true)) != listOf("Lan Nguyen"))
            wrong += "wife not opened"
        assertEquals(emptyList<String>(), wrong)
    }
    // ---- A request for someone else: the phone-side checks pass it to the announcement ------------------------------
}
