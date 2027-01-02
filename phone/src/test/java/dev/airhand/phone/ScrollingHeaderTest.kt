package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ScrollingHeaderTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    // Thousandths of a cover screen. The first bubble starts above its own scrolling list.
    private fun chat(title: String? = "Mira Vale", titleId: String = "top_app_bar_title_row",
                     subtitle: String? = null, top: Int = 52, bottom: Int = 1000,
                     overlap: Boolean = true, twoPanes: Boolean = false, scrollingPage: Boolean = false): ScreenView {
        val screen = listOf(0, 0, 1000, 1000)
        fun x(value: Int) = if (twoPanes) 500 + value / 2 else value
        fun row(text: String, box: List<Int>, id: String = "", role: String = "View") =
            RawNode(role, id, text, bounds = box, clickable = true)
        val history = RawNode("View", bounds = listOf(x(0), top, 1000, bottom), scrollable = true, children = buildList {
            if (overlap) {
                add(row("At the park", listOf(x(19), 32, x(420), 92)))
                add(row("By the gate", listOf(x(19), 92, x(419), 145)))
            }
            add(RawNode("TextView", text = "Found it", bounds = listOf(x(100), 230, x(650), 290)))
            add(RawNode("TextView", text = "Sent", bounds = listOf(x(100), 295, x(200), 320)))
        })
        val root = RawNode("FrameLayout", bounds = screen, children = buildList {
            if (twoPanes) add(RawNode("RecyclerView", scrollable = true, bounds = listOf(0, 45, 500, 1000),
                children = listOf(row("Other chat", listOf(10, 61, 490, 120), "chat_title"))))
            add(history)
            add(row("Back", listOf(x(12), 61, x(128), 123), role = "Button"))
            if (title != null) add(row(title, listOf(x(147), 62, x(559), 122), titleId))
            add(row("Call", listOf(x(757), 63, x(874), 123), role = "Button"))
            add(row("More", listOf(x(874), 63, x(990), 123)))
            if (subtitle != null) add(RawNode("TextView", "chat_subtitle", subtitle, bounds = listOf(x(147), 123, x(559), 151)))
            add(RawNode("RecyclerView", bounds = listOf(x(20), 795, x(980), 860), scrollable = true, scrollActions = setOf("left")))
            add(RawNode("EditText", text = "See you soon", hint = "Text message", editable = true, bounds = listOf(x(136), 873, x(708), 959)))
            add(row("Send message", listOf(x(844), 889, x(980), 959), role = "Button"))
        })
        val page = if (scrollingPage) RawNode("ScrollView", bounds = screen, scrollable = true, children = listOf(root)) else root
        val window = RawWindow("app", "example.chat", "Chat", page, true, screen, id = 1)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Chat" }).first).view
    }

    private fun send(view: ScreenView) = Decision(Act.Tap(view.items.last().ref), "Send", Effect.COMMIT, kind = AgentGate.Kind.SEND)
    private fun facts(view: ScreenView) = (AgentGate.classify(view, emptyList(), send(view)) as AgentGate.Check.Review).action

    @Test fun bubblesBehindTheTitleAreNeverSpokenAsNames() {
        val view = chat()
        assertEquals("Sending a message to Mira Vale. See you soon", SpokenFinal.words(facts(view), view, send(view)))
        assertEquals(AgentGate.Header(listOf("Mira Vale")), AgentGate.confirmationHeader(view))
    }

    @Test fun theListCanEndAboveTheFieldOrStartBelowTheBar() {
        for (view in listOf(chat(bottom = 780), chat(top = 180, bottom = 780, overlap = false),
                chat(overlap = false), chat(titleId = ""), chat(twoPanes = true))) {
            assertEquals(listOf("Mira Vale"), facts(view).recipientOrItem)
            assertEquals(emptyList<String>(), facts(view).recipientDetails)
        }
    }

    @Test fun aScrollingPageAroundTheChatDoesNotHideTheTitle() {
        assertEquals(listOf("Mira Vale"), facts(chat(scrollingPage = true)).recipientOrItem)
    }

    @Test fun theGroupTitleAndItsSubtitleStayTogether() {
        val view = chat("Trail crew", subtitle = "5 members")
        assertEquals(listOf("Trail crew"), facts(view).recipientOrItem)
        assertEquals(listOf("5 members"), facts(view).recipientDetails)
        assertTrue(facts(view).group)
        assertNull(AgentGate.confirmationHeader(view))
    }

    @Test fun theNumberInTheBarStillIdentifiesTheContact() {
        val view = chat(subtitle = "(202) 555-0134")
        assertEquals(AgentGate.Header(listOf("Mira Vale"), listOf("(202) 555-0134")), AgentGate.confirmationHeader(view))
    }

    @Test fun aMissingTitleCannotFallBackToAnOldMessageEvenWhenThePlannerNamesIt() {
        val view = chat(title = null)
        assertEquals("", AnnouncedAction.recipient(facts(view), view, send(view).copy(recipient = "At the park")))
    }

    @Test fun theSameSentMessageIsRecognisedAfterScrolling() {
        val before = AgentGate.notices(chat(overlap = false))
        assertTrue(before.any { it.startsWith("chat:") })
        assertEquals(before, AgentGate.notices(chat()))
        assertNotEquals(before, AgentGate.notices(chat("Jon Reed")))
    }
}
