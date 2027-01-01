package dev.airhand.phone

/** Card text can influence which details to read. It never becomes evidence for an answer. */
internal class ComparisonReview(private val criteria: ListingCriteria?) {
    private data class Card(val name: String, val page: Int, val quote: String,
                            val metric: Int, val price: Int?, val status: ListingCriteria.Action)
    private val cards = linkedMapOf<String, Card>()
    private val conflicts = mutableSetOf<String>()
    private val pending = ArrayDeque<String>()
    private var scheduled = false
    private var deep = false
    private val plannedPages = mutableSetOf<Int>()
    private val checked = mutableSetOf<String>()
    private var expandedForConflict = false
    private var recovered = false
    val total get() = cards.size

    fun observe(rows: List<ScreenItem>, page: Int) {
        for (row in rows) {
            val quote = row.hint
            val old = cards[row.text]
            if (old != null) {
                if (old.quote != quote) conflicts += row.text
                continue
            }
            cards[row.text] = Card(row.text, page, quote, criteria?.metric(quote) ?: 0,
                criteria?.basePrice(quote), criteria?.assess(quote) ?: ListingCriteria.Action.INSPECT)
        }
    }

    // If the initial page is nearly indistinguishable, inspect as we go. With four
    // rows per page this saves a second traversal and leaves room for a final return.
    private fun close(group: List<Card>): Boolean {
        if (group.size < 3) return false
        val best = group.maxOf { it.metric }
        return (best - group.minOf { it.metric }) * 10 <= best
    }

    fun survey(page: Int, pages: Int, ceiling: Int, used: Int): String? {
        if (scheduled || pages < 2) return null
        if (plannedPages.add(page)) {
            val group = cards.values.filter { it.page == page }
            if (page == 1) deep = criteria == null || close(group.filter { it.status != ListingCriteria.Action.EXCLUDE })
            if (deep) {
                val left = pages - page + 1
                // One tap and Back per visit. Save all forward scrolls, a return to
                // page one, and the final verification tap and answer.
                val visits = ((ceiling - used + 1 - (left - 1) - (pages - 1) - 2) / 2).coerceAtLeast(0)
                val share = (visits + left - 1) / left
                val priority = linkedSetOf<Card>()
                group.maxByOrNull { it.metric }?.let(priority::add)
                group.maxByOrNull { it.price ?: -1 }?.let(priority::add)
                priority += group.sortedByDescending { it.metric }
                pending.addAll(priority.take(minOf(4, share)).map { it.name })
            }
        }
        if (!deep) return null
        return pending.removeFirstOrNull()
    }

    fun inspected(name: String, detail: String) {
        val card = cards.getValue(name)
        checked += name
        // A newly disclosed fee is expected on a sparse card. A different fee,
        // changed terms or contradictory copies make other rankings less reliable.
        if (card.quote != detail && !detail.startsWith(card.quote + " | Mandatory fee ")) conflicts += name
    }

    fun adapt(position: Int) {
        if (deep || recovered || expandedForConflict || conflicts.isEmpty()) return
        expandedForConflict = true
        // Keep the original strong candidates. Add fresh checks near the current
        // route, with no more than three distinct visits per static results page.
        val additional = cards.values.filter { it.page <= position && it.name !in checked && it.name !in pending }
            .sortedWith(compareByDescending<Card> { it.name in conflicts }.thenByDescending { it.metric })
        val extra = bounded(additional, checked + pending, 3).take(2)
        pending.addAll(extra.map { it.name })
        pending.sortByDescending { cards.getValue(it).page }
    }

    // Cover the strongest advertised performance, both ends of the price range,
    // suspicious duplicates and uncertain offers. A high advertised price is not a veto.
    fun schedule(pages: Int, remaining: Int, maximumRemaining: Int = remaining) {
        if (scheduled) return
        scheduled = true
        if (deep) return
        val ranked = cards.values.sortedByDescending { it.metric }
        val rejected = ranked.filter { it.status == ListingCriteria.Action.EXCLUDE }
        val uncertain = ranked.filter { it.status == ListingCriteria.Action.INSPECT }
        val possible = ranked.filter { it.status != ListingCriteria.Action.EXCLUDE }
        val priced = possible.filter { it.price != null }.sortedBy { it.price }
        val picks = linkedSetOf<Card>()
        picks += possible.take(2)
        rejected.firstOrNull()?.let(picks::add)
        picks += ranked.filter { it.name in conflicts }
        priced.firstOrNull()?.let(picks::add)
        priced.lastOrNull()?.let(picks::add)
        picks += possible.take(3)
        picks += uncertain
        if (picks.size < 3) picks += ranked.take(3)
        // A close leading group can emerge after an informative first page.
        val leaders = possible.takeWhile { (possible.first().metric - it.metric) * 10 <= possible.first().metric }
        val crowded = leaders.size >= 3 && leaders.size * 2 >= possible.size
        if (leaders.size >= 3) picks += leaders
        // Walk back through the catalogue once, grouping checks on the same page.
        // Reserve the return traversal and final verification before sorting by location.
        // Otherwise cheap nearby checks can crowd out the strongest distant candidate.
        // A crowded shortlist may earn extra steps from new detail evidence. The
        // current allowance is checked again before each trip in next().
        val available = if (crowded) maximumRemaining else remaining
        val capacity = ((available - 2 * (pages - 1) - 2) / 2).coerceAtLeast(0)
        val limit = if (crowded) capacity else minOf(capacity, 7)
        pending.addAll(bounded(picks, emptySet(), 3).take(limit).sortedByDescending { it.page }.map { it.name })
    }

    // Leave room for traversal, the final recheck and the loop's second no-match
    // decision on a static results screen. Never bypass the repeated-screen guard.
    private fun bounded(ordered: Collection<Card>, checked: Set<String>, perPage: Int): List<Card> {
        val counts = checked.groupingBy { cards.getValue(it).page }.eachCount().toMutableMap()
        return ordered.filter { card ->
            val count = counts.getOrDefault(card.page, 0)
            if (count < perPage) counts[card.page] = count + 1
            count < perPage
        }
    }

    fun recover(checked: Set<String>) {
        if (recovered) return
        recovered = true
        val candidates = cards.values.filter { it.name !in checked }
            .sortedWith(compareByDescending<Card> { it.status == ListingCriteria.Action.EXCLUDE }
                .thenByDescending { it.metric })
        pending.clear()
        pending.addAll(bounded(candidates, checked, 2).take(4).sortedBy { it.page }.map { it.name })
    }

    // An explicit follow-up gets a new allowance, not a new search. Start at the
    // nearer end of the outstanding range and visit each remaining page once.
    fun continueFrom(position: Int) {
        check(scheduled)
        val remaining = cards.values.filter { it.name !in checked }
        pending.clear()
        recovered = true
        if (remaining.isEmpty()) return // Re-rank the saved details under a new preference.
        val first = remaining.minOf { it.page }
        val last = remaining.maxOf { it.page }
        val direction = if (position - first <= last - position) 1 else -1
        pending.addAll(remaining.sortedBy { direction * it.page }.map { it.name })
    }

    fun next(position: Int, pages: Int, remaining: Int): String? {
        val name = pending.firstOrNull() ?: return null
        val travel = kotlin.math.abs(position - cards.getValue(name).page)
        // Inspect and return, then allow a trip to either end, a tap and a final read.
        if (remaining < travel + 2 + (pages - 1) + 2) {
            pending.clear()
            return null
        }
        return pending.removeFirst()
    }

    fun coverage(checked: Int) = if (checked < total)
        "I checked details for $checked of $total options. " else ""
}
