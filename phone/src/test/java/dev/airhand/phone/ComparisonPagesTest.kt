package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The same listing can appear on both pages. Row refs have no meaning across observations. */
class ComparisonPagesTest {
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val first = "Suite [S1]"
    private val similar = "Suite [S2]"
    private var pages = listOf(listOf(first, similar), listOf(similar, "Double [D1]"))
    private var page = 0
    private var detail: String? = null
    private val opened = mutableListOf<String>()
    private val scrolls = mutableListOf<Direction>()
    private var search = true
    private var fee: String? = "Mandatory fee USD 5"
    private var freeze = false
    private var replace = false
    private var calls = 0
    private var cancelOnReturn = false
    private var missingCode = false
    private var doubleFee = false
    private var reprice = false
    private var premature = false
    private var card: (String, Int) -> String = { _, _ -> "" }
    private val criteria = ListingCriteria(0..110, listOf("Breakfast"), "beds")

    private val shop = object : Hands {
        override fun apps() = listOf("Test")
        override fun observe(): ScreenView {
            val current = detail
            val items = buildList {
                when {
                    search -> add(ScreenItem(1, "field", hint = "Search", editable = true, id = "search"))
                    current != null -> {
                        add(ScreenItem(1, "text", if (missingCode) "Suite" else current, id = "variant"))
                        add(ScreenItem(2, "text", "USD 99", id = "terms"))
                        fee?.let { add(ScreenItem(3, "text", it, id = "fee")) }
                        if (doubleFee) add(ScreenItem(4, "text", "Extra fee", id = "fee"))
                    }
                    else -> {
                        add(ScreenItem(1, "button", "Book now", tappable = true, id = "book"))
                        add(ScreenItem(2, "list", id = "results", scrollable = true))
                        add(ScreenItem(3, "text", "${page + 1} of 2", id = "page"))
                        val labels = if (replace && page == 0 && scrolls.size == 2)
                            listOf("Another [A1]", similar) else pages[page]
                        labels.forEachIndexed { i, title ->
                            add(ScreenItem(10 + opened.size * 3 + i, "row", title, hint = card(title, page), tappable = true, id = "listing"))
                        }
                    }
                }
            }
            return ScreenView(Comparison.APP, "Test", items)
        }
        override fun perform(act: Act, view: ScreenView): Done {
            when (act) {
                is Act.Type -> search = false
                is Act.Tap -> {
                    val row = view.items.single { it.ref == act.ref }
                    assertEquals("listing", row.id)
                    detail = row.text
                    opened += row.text
                }
                is Act.Scroll -> {
                    assertEquals(2, act.ref)
                    scrolls.add(act.direction)
                    if (!freeze) page += if (act.direction == Direction.DOWN) 1 else -1
                    if (cancelOnReturn && page == 0) permit.close()
                }
                Act.Back -> detail = null
                else -> fail("Unexpected action $act")
            }
            return Done.Changed(observe())
        }
    }

    private fun compare(filter: ListingCriteria? = null,
                        order: (Int) -> List<String> = { listOf(first, similar, "Double [D1]") }): AgentResult {
        val planner = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "offline", "Offline", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                calls++
                val c = checkNotNull(view.comparison)
                assertEquals(order(calls), c.options.map { it.variant })
                if (c.rechecked == null) {
                    assertTrue(view.items.all { it.id == "candidate" })
                    assertEquals(order(calls), view.items.map { it.text })
                    if (premature) return Decision(Act.Scroll(null, Direction.UP), "Move")
                    return Decision(Act.Tap(view.items.single { it.text == first }.ref), "Select room")
                }
                assertEquals(first, c.rechecked)
                if (reprice) fee = "Mandatory fee USD 50"
                return Decision(Act.Finish("$first at USD 104", "USD 99 | Mandatory fee USD 5"), "Answer")
            }
        }
        return Comparison(planner, shop, permit).start("Compare rooms with total cost under USD 110", "rooms", "test", filter)
    }

    @Test fun allExcludedDoesNotOpenARowOrAskThePlanner() {
        card = { _, _ -> "$99 | Mandatory fee $20" }
        assertEquals(AgentState.GIVEUP, compare(criteria).state)
        assertEquals(listOf(Direction.DOWN), scrolls)
        assertTrue(opened.isEmpty())
        assertEquals(0, calls)
    }

    @Test fun disabledFilterStillScansAllCards() {
        card = { _, _ -> "$99 | Mandatory fee $20" }
        assertEquals(AgentState.FINISH, compare().state)
        assertEquals(listOf(first, similar, "Double [D1]", first), opened)
    }

    @Test fun conflictingExcludedCardRequiresDetailsBeforeRanking() {
        card = { title, page -> when {
            title != similar -> ""
            page == 0 -> "$99 | Mandatory fee $20"
            else -> "$99 | Breakfast | 2 beds | Mandatory fee $5"
        } }
        assertEquals(AgentState.FINISH, compare(criteria).state)
        assertEquals(listOf(first, similar, "Double [D1]", first), opened)
    }

    @Test fun newInformationOnReturnInvalidatesPendingChoice() {
        card = { title, _ -> when {
            title != similar -> ""
            scrolls.size < 2 -> "$99 | Breakfast | 2 beds | Mandatory fee $5"
            else -> "$99 | Mandatory fee $20"
        } }
        val result = compare(criteria) { call ->
            if (call == 1) listOf(similar, first, "Double [D1]") else listOf(first, "Double [D1]", similar)
        }
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf(first, "Double [D1]", similar, first), opened)
        assertEquals(3, calls)
    }

    @Test fun provisionalWinnerWithDifferentDetailMustBeRankedAgain() {
        card = { title, _ -> if (title == first) "$89 | Breakfast | 2 beds | Mandatory fee $5" else "" }
        assertEquals(AgentState.FINISH, compare(criteria).state)
        assertEquals(listOf(similar, "Double [D1]", first, first), opened)
        assertEquals(3, calls)
    }

    @Test fun logicalRowOneNeverTapsTheBookingButtonAtRefOne() {
        assertEquals(AgentState.FINISH, compare().state)
        assertEquals(listOf(first, similar, "Double [D1]", first), opened)
        assertEquals(listOf(Direction.DOWN, Direction.UP), scrolls)
        assertEquals(2, calls)
    }

    @Test fun conflictingNamesForOneCodeStopBeforeRanking() {
        pages = listOf(pages.first(), listOf("Other [S1]", "Double [D1]"))
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(0, calls)
        assertEquals(listOf(first, similar), opened)
    }

    @Test fun missingFeeIsNotFree() {
        fee = null
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(0, calls)
    }

    @Test fun ambiguousFeesDoNotPickOneArbitrarily() {
        doubleFee = true
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(0, calls)
    }

    @Test fun unverifiedDetailIdentityStopsImmediately() {
        missingCode = true
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(listOf(first), opened)
    }

    @Test fun unchangedPageAfterScrollCannotCountAsCoverage() {
        freeze = true
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(listOf(Direction.DOWN), scrolls)
        assertEquals(0, calls)
    }

    @Test fun missingWinnerOnReturnDoesNotFallBackToTheSameName() {
        replace = true
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(3, opened.size)
    }

    @Test fun cancellationWhileReturningPreventsRecheck() {
        cancelOnReturn = true
        assertEquals(AgentState.STOPPED, compare().state)
        assertEquals(3, opened.size)
    }

    @Test fun risingFeeDuringFinalAnswerVoidsThatAnswer() {
        reprice = true
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(2, calls)
    }

    @Test fun plannerCannotScrollFromTheSyntheticShortlist() {
        premature = true
        assertEquals(AgentState.FAILED, compare().state)
        assertEquals(listOf(Direction.DOWN), scrolls)
    }
}
