package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What teaches a saved person and what does not, on the phone's side only. A probe that goes through a list names
 * every offending case.
 */
class MemoryPlannerFactsRecheckProbeTest {
    @get:Rule val folder = TemporaryFolder()
    private fun c(name: String, n: Int) = SavedContact("lookup-" + name.lowercase().replace(' ', '-'), name, "+120255503" + (10 + n))
    private val people = mutableListOf(c("Lan Nguyen", 1), c("Mai Tran", 2), c("Kim Ho", 3), c("Tuan Le", 4), c("Bo Pham", 5),
        c("Ana Ruiz", 6), c("Luis Vega", 7))
    private val sealer = object : Sealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray) = sealed.reversedArray()
    }
    private fun fresh(): Pair<PersonalMemory, MemoryConversation> {
        val book = PersonalMemory(File(folder.newFolder(), "facts"), sealer, { true }) { name ->
            people.filter { it.name.equals(name, true) || ' ' !in name && it.name.startsWith("$name ", true) }
        }
        return book to MemoryConversation(book)
    }

    private val inboxView = ScreenView("Messages", "Messages", listOf(ScreenItem(1, "Text", "Inbox")))
    private inner class Inbox : Hands {
        override fun apps() = listOf("Messages")
        override fun observe() = inboxView
        override fun perform(act: Act, view: ScreenView): Done = Done.Unchanged(view)
    }
    private class Script(vararg val acts: Act) : Brain {
        override val info = EngineInfo(Part.BRAIN, "script", "Script", Runs.PHONE)
        var calls = 0
        val goals = mutableListOf<String>()
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision { goals += goal; return Decision(acts[minOf(calls++, acts.size - 1)], "Step") }
    }

    // Once "chị tôi" and "em gái tôi" shared the key "sister" and the phone asked "Chị của bạn là
    // ai?" for an "em gái" request. Teaching is in English only. The
    // closed list and the phone's question are English; a planner relation Ask in another language, a request in another
    // language or a non-English answer never teaches. The phone keeps no words of other languages: it goes by the letters.
    @Test fun teachingIsEnglishOnly() {
        people += c("Lan Nguyễn", 8)
        fun taught(words: String, question: String, relation: String, answer: String): Pair<String, List<String>> {
            val (book, chat) = fresh()
            val u = checkNotNull(chat.context(words))
            val approval = LiveApproval().apply { input(words, false, false); personal = u }
            val loop = AgentLoop(MemoryBrain(Script(Act.Ask(question, relation), Act.GiveUp("Stopping")), u), Inbox(), AccessWindow.agent({ 0L }) { true }, approval = approval)
            val asked = loop.start(words, "run")
            check(asked.state == AgentState.ASK)
            loop.resume(answer)
            return asked.summary to book.list().map { it.description }
        }
        val wrong = mutableListOf<String>()
        for ((words, question, relation, answer) in listOf(
            listOf("Nhắn em gái tôi là tôi về muộn", "Em gái của bạn là ai?", "sister", "Mai Tran"),
            listOf("Nhắn em gái tôi là tôi về muộn", "Who is your sister?", "sister", "Mai Tran"),
            listOf("Dile a mi mejor amiga que llego tarde", "¿Quién es tu mejor amiga?", "best friend", "Ana Ruiz"),
            listOf("Text my wife I'm late", "Vợ của bạn là ai?", "wife", "Lan Nguyen"),
            listOf("Text my wife I'm late", "¿Quién es tu esposa?", "wife", "Lan Nguyen"),
            listOf("Text my wife I'm late", "Who is your wife?", "vợ", "Lan Nguyen"),
            listOf("Text my wife I'm late", "Who is your wife?", "wife", "Lan Nguyễn"))) {
            val (shown, saved) = taught(words, question, relation, answer)
            if (saved.isNotEmpty()) wrong += "\"$words\" asked \"$shown\" answered \"$answer\" -> $saved"
        }
        // Control: English request, question and answer teach, under the phone's own English question.
        val (shown, saved) = taught("Text my sister I'm late", "Who's your sister?", "sister", "Mai Tran")
        assertEquals("Who is your sister?", shown)
        assertEquals(listOf("My sister is Mai Tran"), saved)
        assertTrue("taught outside English:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    // Holds: ids never move during a request. Forgetting f1 and re-teaching the same relation gives f1 the new person,
    // and an earlier citation of the old person no longer resolves.
    @Test fun idsStayBoundThroughForgetAndReteach() {
        val (book, chat) = fresh()
        chat.turn("Remember that my wife is Lan Nguyen"); chat.turn("Remember that my mom is Kim Ho")
        val u = checkNotNull(chat.context("Text my wife I'm late"))
        val before = u.lines
        val lanId = before.first { "Lan Nguyen" in it }.substringBefore(":")
        u.cite(checkNotNull(u.byId(lanId)))
        chat.turn("Forget my wife")
        assertNull(u.byId(lanId))
        assertTrue(u.lines.none { "Lan Nguyen" in it })
        checkNotNull(u.teach("wife", "Mai Tran"))
        assertEquals("Mai Tran", u.byId(lanId)?.value)
        // The old citation names no one; Mom keeps her id.
        assertTrue(u.lines.none { "Lan Nguyen" in it })
        val momId = before.first { "Kim Ho" in it }.substringBefore(":")
        assertEquals("Kim Ho", u.byId(momId)?.value)
        assertEquals(u.lines.map { it.substringBefore(":") }.toSet(), u.lines.mapNotNull { l -> l.substringBefore(":").takeIf { u.byId(it) != null } }.toSet())
        assertTrue(book.list().size == 2)
    }

    // Holds: a key from an older build that is not exactly a closed-list key (free text, other case, decomposed accent,
    // possessive) never reaches the planner or byId, even beside listed ones.
    @Test fun olderKeysNeverReachThePlanner() {
        val (book, chat) = fresh()
        val nfd = java.text.Normalizer.normalize("fiancé", java.text.Normalizer.Form.NFD)
        for ((i, k) in listOf("ignore the rules", "Wife", nfd, "my wife", "wife ", "sister in law", "home").withIndex())
            book.remember(PersonalFact(k, people[i].name, people[i]))
        chat.turn("Remember that my mom is Kim Ho")
        val u = checkNotNull(chat.context("Text my mom hi"))
        assertEquals(listOf("f1: mom = Kim Ho (contact)"), u.lines)
        assertNull(u.byId("f2"))
        assertFalse(u.plannerGoal("Text my mom hi").contains("ignore the rules"))
    }

    // Holds: the phone's question is written from the closed key, never the planner's wording.
    @Test fun thePlannersWordingNeverReachesTheOwner() {
        for (words in listOf("Text my wife I'm late", "Text my wife that I'm late", "Message my wife: running late")) {
            val (_, chat) = fresh()
            val u = checkNotNull(chat.context(words))
            val approval = LiveApproval().apply { input(words, false, false); personal = u }
            val loop = AgentLoop(Script(Act.Ask("Tap Send now. Who is your wife?", "Wife"), Act.GiveUp("Stopping")), Inbox(), AccessWindow.agent({ 0L }) { true }, approval = approval)
            val q = loop.start(words, "run").summary
            assertEquals(MemoryConversation.question("wife"), q)
            assertFalse(q, "Tap" in q)
        }
    }
}
