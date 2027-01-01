package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Move the true winner to every position. The ranking stub can see only the evidence
 * supplied by Comparison. Scoring knows the actual details and runs after navigation. */
class ComparisonScaleTest {
    private enum class Cards { CURRENT, PRICE_HIGH, HOURS_LOW, FEE_MISSING, FULL_SCAN, IDENTICAL, NEAR_TIE }
    private class Shop(val inventorySize: Int, val best: Int, val cards: Cards, val rejected: Boolean = false,
                       val variedPage: Int? = null) : Hands {
        val opened = mutableListOf<Int>()
        var searches = 0
        var window = "original"
        var changedCard = false
        var priceChanged = false
        var ancWinner: Int? = null
        var withdrawn = false
        var afterTap: (() -> Unit)? = null
        private var page = -1
        var detail: Int? = null
        private val fee = "Mandatory fee $5"
        fun title(i: Int) = "Model [M$i]"
        fun terms(i: Int) = when {
            priceChanged && i == best -> "$120 | ANC | IPX4 | 14 hours"
            i / 4 == variedPage -> "$75 | ANC | IPX4 | ${listOf(5, 7, 8, 10)[i % 4]} hours"
            rejected && i != best -> "$115 | ANC | IPX4 | 9 hours"
            i == best && cards in setOf(Cards.IDENTICAL, Cards.NEAR_TIE) -> "$75 | ANC | IPX4 | 14 hours"
            i == best -> "$80 | ANC | IPX4 | 14 hours"
            else -> "$75 | ANC | IPX4 | 9 hours"
        }
        private fun listing(i: Int): String {
            if (changedCard) return "$99 | ANC | IPX4 | 8 hours | $fee"
            if (rejected) return "$115 | ANC | IPX4 | 9 hours | $fee"
            if (cards == Cards.NEAR_TIE) return "$75 | ANC | IPX4 | ${9 + i % 2} hours | $fee"
            if (i == best) when (cards) {
                Cards.IDENTICAL -> return "$75 | ANC | IPX4 | 9 hours | $fee"
                Cards.PRICE_HIGH -> return "$119 | ANC | IPX4 | 14 hours | $fee"
                Cards.HOURS_LOW -> return "$80 | ANC | IPX4 | 6 hours | $fee"
                Cards.FEE_MISSING -> return terms(i)
                else -> Unit
            }
            return "${terms(i)} | $fee"
        }
        override fun apps() = listOf("Shop")
        override fun observe(): ScreenView {
            val selected = detail
            val rows = buildList {
                when {
                    page < 0 -> add(ScreenItem(1, "field", editable = true, id = "search"))
                    selected != null -> {
                        add(ScreenItem(1, "text", title(selected), id = "variant"))
                        val reduction = ancWinner?.let {
                            val db = if (it == selected && !withdrawn) 40 else if (selected == 2) 35 else 20
                            " | ANC reduction $db dB"
                        }.orEmpty()
                        add(ScreenItem(2, "text", terms(selected) + reduction, id = "terms"))
                        add(ScreenItem(3, "text", fee, id = "fee"))
                    }
                    else -> {
                        add(ScreenItem(1, "list", id = "results", scrollable = true))
                        add(ScreenItem(2, "text", "${page + 1} of ${inventorySize / 4}", id = "page"))
                        repeat(4) { offset ->
                            val index = page * 4 + offset
                            add(ScreenItem(3 + offset, "row", title(index), hint = listing(index),
                                tappable = true, id = "listing"))
                        }
                    }
                }
            }
            return ScreenView(Comparison.APP, "Shop", rows, window = window)
        }
        override fun perform(act: Act, view: ScreenView): Done {
            when (act) {
                is Act.Type -> { searches++; page = 0 }
                is Act.Scroll -> page += if (act.direction == Direction.DOWN) 1 else -1
                is Act.Tap -> {
                    detail = (page * 4 + act.ref - 3).also(opened::add)
                    afterTap?.invoke()
                }
                Act.Back -> detail = null
                else -> error("Unexpected action")
            }
            return Done.Changed(observe())
        }
    }

    private val requests = mutableListOf<String>()
    private val ownerTurns = mutableListOf<List<String>>()
    private var forceSelection: String? = null
    private var tail: ((Act.Finish) -> Decision)? = null
    private var declineScope = false
    private val planner = object : Brain {
        override val info = EngineInfo(Part.BRAIN, "offline", "Offline", Runs.PHONE)
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            val context = checkNotNull(view.comparison)
            ownerTurns += context.updates
            val update = context.updates.lastOrNull().orEmpty()
            requests += "$goal $update"
            if (context.phase == "scope") {
                assertTrue(context.options.isEmpty())
                return Decision(if (declineScope) Act.GiveUp("Unrelated") else Act.Tap(1), "Scope")
            }
            val strength = "noise cancellation" in update || "ANC" in update
            if (strength && context.options.none { "ANC reduction" in it.quote })
                return Decision(Act.GiveUp("No comparable measurement"), "Unknown")
            if (context.total != null) assertTrue(context.options.none { it.fromListing })
            val pick = forceSelection?.let { id -> context.options.single { it.variant == id } } ?: context.options.filter {
                it.quote.substringBefore(" ").drop(1).toInt() + it.quote.substringAfterLast("$").toInt() in 60..100
            }.maxByOrNull {
                if (strength) it.quote.substringAfter("ANC reduction ").substringBefore(" ").toInt()
                else it.quote.split(" | ")[3].substringBefore(" ").toInt()
            }
                ?: return Decision(Act.GiveUp("Nothing qualifies"), "No match")
            val act = if (context.rechecked == null) {
                Act.Tap(view.items.single { it.text == pick.variant }.ref)
            } else Act.Finish("Choose ${pick.variant}", pick.quote)
            val answer = Act.Finish("Choose ${pick.variant}", pick.quote)
            val next = if (context.phase == "propose")
                listOf(tail?.invoke(answer) ?: Decision(answer, "Answer")) else emptyList()
            return Decision(act, "Compare", following = next)
        }
    }

    private fun compare(shop: Shop, large: Boolean = true): AgentResult {
        val criteria = if (shop.cards == Cards.FULL_SCAN) null else ListingCriteria(60..100, listOf("ANC", "IPX4"), "hours")
        return Comparison(planner, shop, AccessWindow.agent({ 0L }) { true }).start(
            "Compare earbuds from USD 60 to 100. Prefer longest battery.", "earbuds", "scale", criteria, largeTrial = large)
    }

    private var now = 0L
    private fun access() = AccessWindow.agent({ now }) { true }

    private fun begin(shop: Shop): Comparison {
        val session = Comparison(planner, shop, access())
        val result = session.start("Compare earbuds from USD 60 to 100. Prefer longest battery.", "earbuds",
            "first", ListingCriteria(60..100, listOf("ANC", "IPX4"), "hours"), largeTrial = true)
        assertTrue(result.summary, result.state == AgentState.FINISH || result.state == AgentState.GIVEUP)
        return session
    }

    @Test fun continueEveryHiddenPlacementUntilExhaustion() {
        for (cards in listOf(Cards.IDENTICAL, Cards.NEAR_TIE)) for (size in listOf(12, 16, 24)) {
            for (best in 0 until size) {
                val shop = Shop(size, best, cards)
                val session = begin(shop)
                val prior = shop.opened.toList()
                val more = checkNotNull(session.followUp("Keep looking, please!", "second", access()))
                assertEquals(more.summary, AgentState.FINISH, more.state)
                if (size == 24) {
                    val next = shop.opened.drop(prior.size)
                    assertEquals((0 until size).toSet() - prior.toSet(), next.dropLast(1).toSet())
                    assertEquals(9, next.size)
                    assertEquals(best, next.last())
                    assertTrue(more.steps in 1..45)
                    assertTrue(more.summary.contains("all 24"))
                } else {
                    assertEquals(0, more.steps)
                    assertEquals(prior, shop.opened)
                }
                assertEquals(more.summary, more.spoken)
                assertEquals(best, shop.detail)
                assertEquals(1, shop.searches)
            }
        }
    }

    @Test fun changedWindowProductAndCardsAbortWithoutOpeningAnotherProduct() {
        for (change in 0..2) {
            val shop = Shop(24, 23, Cards.IDENTICAL)
            val session = begin(shop)
            val prior = shop.opened.toList()
            when (change) {
                0 -> shop.window = "different"
                1 -> shop.detail = 19
                2 -> shop.changedCard = true
            }
            val result = checkNotNull(session.followUp("keep looking", "next", access()))
            assertTrue(result.state in setOf(AgentState.FAILED, AgentState.UNVERIFIED))
            assertEquals(prior, shop.opened)
            assertNull(session.followUp("keep looking", "again", access()))
        }
    }

    @Test fun refreshedWinnerPriceCanChangeTheRecommendation() {
        val shop = Shop(24, 0, Cards.IDENTICAL)
        val session = begin(shop)
        assertEquals(0, shop.detail)
        shop.priceChanged = true
        val result = checkNotNull(session.followUp("Keep looking.", "next", access()))
        assertEquals(result.summary, AgentState.FINISH, result.state)
        assertNotEquals(0, shop.detail)
    }

    @Test fun duplicateCorrectionAndExpiredRequestsNeverMove() {
        val shop = Shop(24, 23, Cards.IDENTICAL)
        val session = begin(shop)
        val prior = shop.opened.toList()
        assertNull(session.followUp("keep looking", "first", access()))
        declineScope = true
        assertEquals(AgentState.GIVEUP, session.followUp("keep looking but only under 70", "second", access())?.state)
        assertEquals(shop.detail, prior.last())
        assertNull(session.followUp("keep looking", "third", access()))
        assertEquals(prior, shop.opened)
        val other = Shop(24, 23, Cards.IDENTICAL)
        val expired = begin(other)
        now += AccessWindow.LIFETIME
        val result = checkNotNull(expired.followUp("keep looking", "second", access()))
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(0, result.steps)
    }

    @Test fun differentWindowAfterATapStopsBeforeBack() {
        val shop = Shop(24, 23, Cards.IDENTICAL)
        val session = begin(shop)
        val prior = shop.opened.size
        shop.afterTap = { shop.window = "different" }
        val result = checkNotNull(session.followUp("keep looking", "second", access()))
        assertTrue(result.summary, result.state in setOf(AgentState.FAILED, AgentState.UNVERIFIED))
        assertEquals(prior + 1, shop.opened.size)
        assertNotNull(shop.detail)
    }

    @Test fun cancellationCannotResumeOldWork() {
        val shop = Shop(24, 23, Cards.IDENTICAL)
        val session = begin(shop)
        val fresh = access()
        shop.afterTap = fresh::close
        val result = checkNotNull(session.followUp("keep looking", "second", fresh))
        assertEquals(AgentState.STOPPED, result.state)
        assertNull(session.followUp("keep looking", "third", access()))
    }

    @Test fun earlierNoMatchCanRecoverAHiddenProduct() {
        val shop = Shop(16, 15, Cards.CURRENT, rejected = true)
        val session = begin(shop)
        assertFalse(15 in shop.opened)
        val result = checkNotNull(session.followUp("please keep looking", "second", access()))
        assertEquals(result.summary, AgentState.FINISH, result.state)
        assertEquals(15, shop.detail)
        assertEquals(1, shop.searches)
    }

    @Test fun moreThanOneContinuationWithNewDeadlinesAndNoRepeatSearch() {
        val shop = Shop(24, 23, Cards.CURRENT, rejected = true)
        val session = begin(shop)
        val first = shop.opened.distinct().size
        now += 110_000
        val second = checkNotNull(session.followUp("Keep looking", "second", access()))
        val checked = shop.opened.distinct().size
        assertTrue("${second.summary} ${shop.opened}", checked in (first + 1)..23)
        assertTrue(second.summary, "${checked} of 24" in second.summary)
        assertTrue(second.steps in 1..45)
        now += 110_000
        val third = checkNotNull(session.followUp("Keep looking", "third", access()))
        assertEquals(third.summary, AgentState.FINISH, third.state)
        assertTrue(third.steps in 1..45)
        assertEquals(24, shop.opened.distinct().size)
        assertEquals(23, shop.detail)
        assertEquals(1, shop.searches)
    }

    @Test fun changePriorityThenReconsiderTheEntireCatalogue() {
        for (winner in 0 until 24) {
            val shop = Shop(24, 0, Cards.IDENTICAL).apply { ancWinner = winner }
            val session = begin(shop)
            assertEquals(0, shop.detail)
            val prior = shop.opened.toList()
            val result = checkNotNull(session.followUp("Keep looking, but prioritize better noise cancellation this time.",
                "anc", access()))
            assertEquals(result.summary, AgentState.FINISH, result.state)
            assertEquals(winner, shop.detail)
            val added = shop.opened.drop(prior.size)
            assertEquals(9, added.size)
            assertTrue(added.dropLast(1).none { it in prior })
            assertTrue(requests.takeLast(2).all { "noise cancellation" in it && "60 to 100" in it })
            assertEquals(0, checkNotNull(session.followUp("Keep looking", "complete", access())).steps)
            val back = checkNotNull(session.followUp("Actually, focus on battery life", "battery", access()))
            assertEquals(back.summary, AgentState.FINISH, back.state)
            assertEquals(0, shop.detail)
            assertEquals(prior.size + 10, shop.opened.size)
            assertEquals(1, shop.searches)
            assertTrue(requests.last().endsWith("Actually, focus on battery life"))
            assertEquals(listOf("Keep looking, but prioritize better noise cancellation this time.",
                "Actually, focus on battery life"), ownerTurns.last())
            assertEquals(4, requests.size)
            requests.clear()
        }
    }

    @Test fun missingStrengthNeverBecomesAnInventedComparison() {
        val shop = Shop(16, 8, Cards.IDENTICAL)
        val session = begin(shop)
        val count = requests.size
        val before = shop.opened.toList()
        val result = checkNotNull(session.followUp("Prioritize ANC", "anc", access()))
        assertEquals(result.summary, AgentState.GIVEUP, result.state)
        assertTrue(result.summary, "couldn’t verify" in result.summary)
        assertEquals(count + 1, requests.size)
        assertEquals(8, shop.detail)
        assertEquals(before, shop.opened)
        assertEquals(AgentState.FINISH, session.followUp("Focus on battery", "switch", access())?.state)
        assertEquals(listOf("Focus on battery"), ownerTurns.last())
        assertEquals(8, shop.detail)
    }

    @Test fun staleMeasurementOnReopenedWinnerForcesAnotherRanking() {
        val shop = Shop(16, 0, Cards.IDENTICAL).apply { ancWinner = 5 }
        val session = begin(shop)
        shop.withdrawn = true
        val result = checkNotNull(session.followUp("Focus on noise cancellation", "anc", access()))
        assertEquals(result.summary, AgentState.FINISH, result.state)
        assertEquals(listOf(5, 2), shop.opened.takeLast(2))
        assertEquals(1, shop.searches)
    }

    @Test fun wrongPlannerSelectionCannotOverrideTheOriginalBudget() {
        val shop = Shop(16, 0, Cards.IDENTICAL)
        val session = begin(shop)
        val before = shop.opened.size
        shop.priceChanged = true
        forceSelection = shop.title(0)
        val result = checkNotNull(session.followUp("Prioritize lower cost", "price", access()))
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(before, shop.opened.size)
    }

    @Test fun declinedChangesDoNotKeepOldFactsAlive() {
        val shop = Shop(12, 0, Cards.IDENTICAL)
        val session = begin(shop)
        now += AccessWindow.LIFETIME - 1
        assertEquals(AgentState.GIVEUP, session.followUp("Focus on ANC", "anc", access())?.state)
        now++
        assertEquals(AgentState.FAILED, session.followUp("Focus on battery", "new", access())?.state)
        assertEquals(2, requests.size)
        assertEquals(13, shop.opened.size)
    }

    @Test fun rejectsMalformedProposalsBeforeReopeningAnything() {
        val corrupt: List<(Act.Finish) -> Decision> = listOf(
            { Decision(it.copy(summary = "Other item"), "Wrong name") },
            { Decision(it.copy(evidence = "Different terms"), "Wrong quote") },
            { Decision(it.copy(announce = false), "Silent") },
            { Decision(it, "Side effect", Effect.CHANGE) },
            { Decision(Act.Tap(1), "Unexpected action") })
        for (invalid in corrupt) {
            val shop = Shop(12, 0, Cards.IDENTICAL)
            tail = invalid
            val result = compare(shop)
            assertEquals(AgentState.FAILED, result.state)
            assertEquals(12, shop.opened.size)
            assertNull(result.spoken)
        }
    }

    @Test fun catalogueBoundsRemainOptIn() {
        for (size in listOf(12, 16)) assertEquals(AgentState.FAILED, compare(Shop(size, 0, Cards.CURRENT), false).state)
        assertEquals(AgentState.FAILED, compare(Shop(28, 0, Cards.CURRENT)).state)
    }

    @Test fun rejectionTriggersAnotherPassAndARealFinalRecheck() {
        val shop = Shop(16, 5, Cards.CURRENT, rejected = true)
        val result = compare(shop)
        assertEquals(result.summary, AgentState.FINISH, result.state)
        assertEquals(5, shop.detail)
        assertEquals(2, shop.opened.count { it == 5 })
        assertTrue(result.summary.startsWith("I checked details for 7 of 16 options. "))
        assertEquals(result.summary, result.spoken)
    }

    @Test fun noVerifiedMatchIsScopedToActualCoverage() {
        val shop = Shop(16, -1, Cards.CURRENT, rejected = true)
        val result = compare(shop)
        assertEquals(result.summary, AgentState.GIVEUP, result.state)
        assertEquals(7, shop.opened.distinct().size)
        assertTrue(result.summary.contains("7 of 16 options"))
        assertTrue(result.summary.contains("among the checked options"))
    }

    @Test fun leavesStepsToVerifyEvenWhenTheQueueIsLonger() {
        fun review() = ComparisonReview(ListingCriteria(60..100, listOf("ANC"), "hours")).apply {
            observe((1..4).map { ScreenItem(it, "row", "M$it", hint = "$76 | ANC | 7 hours") }, 1)
            schedule(6, 25)
        }
        assertNull(review().next(6, 6, 13))
        assertNotNull(review().next(6, 6, 14))
    }

    @Test fun mixedCatalogueChangesOnlyThePositionOfTheInformativePage() {
        for (variedPage in listOf(0, 5)) {
            var winners = 0
            var inspected = 0
            for (slot in 0 until 20) {
                val best = if (variedPage == 0) slot + 4 else slot
                val shop = Shop(24, best, Cards.IDENTICAL, variedPage = variedPage)
                val result = compare(shop)
                assertEquals(result.summary, AgentState.FINISH, result.state)
                assertTrue(result.steps <= 45)
                assertEquals(shop.opened.contains(best), shop.detail == best)
                assertTrue(result.summary.contains("of 24 options"))
                inspected += shop.opened.distinct().size
                if (shop.detail == best) winners++
            }
            println("variedPage=$variedPage best=$winners visits=$inspected trials=20")
            assertTrue("Later ties must trigger a wider search", winners >= 11)
            assertTrue(inspected >= 13 * 20)
        }
    }

    @Test fun scoreAcrossEveryWinnerPosition() {
        for (size in listOf(12, 16, 24)) for (cards in Cards.entries) {
            var found = 0
            var stopped = 0
            for (best in 0 until size) {
                val shop = Shop(size, best, cards)
                val result = compare(shop)
                assertTrue(result.steps <= 45)
                if (result.state == AgentState.FAILED) {
                    assertTrue("$size $cards $best ${shop.opened} ${result.summary}", "Reached 45 decisions" in result.summary)
                    stopped++
                } else {
                    assertEquals(result.summary, AgentState.FINISH, result.state)
                    assertTrue(shop.title(checkNotNull(shop.detail)) in result.summary)
                    val verified = shop.opened.distinct().size
                    if (cards == Cards.IDENTICAL || cards == Cards.NEAR_TIE) {
                        assertEquals(minOf(size, 16), verified)
                        assertEquals(verified + 1, shop.opened.size)
                        assertEquals((0 until size / 4).toSet(), shop.opened.map { it / 4 }.toSet())
                        assertEquals(shop.opened.contains(best), shop.detail == best)
                        assertEquals(result.summary, result.spoken)
                    }
                    if (verified < size) assertTrue(result.summary.contains("$verified of $size options"))
                    if (shop.detail == best) found++
                }
            }
            println("size=$size cards=$cards best=$found runnerUp=${size - found - stopped} stopped=$stopped")
            if (cards == Cards.IDENTICAL || cards == Cards.NEAR_TIE) {
                // Every placement should win precisely when the budget allowed a visit.
                assertEquals(minOf(size, 16), found)
                assertEquals(0, stopped)
            } else if (cards != Cards.FULL_SCAN || size <= 16) assertEquals(size, found)
        }
    }
}
