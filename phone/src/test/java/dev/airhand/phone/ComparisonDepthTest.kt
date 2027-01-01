package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ComparisonDepthTest {
    private val criteria = ListingCriteria(60..100, listOf("ANC"), "hours")

    private fun rows(page: Int, hours: List<Int>, showFee: Boolean = true) = hours.mapIndexed { i, time ->
        val price = 70 + 4 * page + i
        val fee = if (showFee) " | Mandatory fee $3" else ""
        ScreenItem(i + 1, "row", "Model $page-$i", hint = "$$price | ANC | $time hours$fee")
    }

    @Test fun firstPageNeedsAtLeastThreeCloseCandidates() {
        fun first(hours: List<Int>): String? {
            val review = ComparisonReview(criteria)
            review.observe(rows(1, hours), 1)
            return review.survey(1, 4, 45, 2)
        }
        assertNull(first(listOf(9, 10)))
        assertNull(first(listOf(8, 10, 10, 10)))
        assertNotNull(first(listOf(9, 10, 9, 10)))
    }

    @Test fun clearListingsStaySelectiveAndConflictingDetailsAddBoundedChecks() {
        fun sample(changed: Boolean, showFee: Boolean = true): List<String> {
            val review = ComparisonReview(criteria)
            val cards = (1..4).flatMap { page ->
                val rows = rows(page, listOf(7, 9, 11, 14), showFee)
                review.observe(rows, page)
                assertNull(review.survey(page, 4, 45, page + 1))
                rows
            }
            review.schedule(4, 26)
            val visited = mutableListOf<String>()
            var position = 4
            while (true) {
                val name = review.next(position, 4, 26) ?: break
                assertFalse(name in visited)
                val card = cards.single { it.text == name }
                val page = cards.indexOf(card) / 4 + 1
                assertTrue(page <= position)
                position = page
                visited += name
                val detail = if (!showFee) card.hint + " | Mandatory fee $3" else card.hint
                review.inspected(name, if (changed) detail.replace("fee $3", "fee $20") else detail)
                review.adapt(page)
            }
            return visited
        }
        val original = sample(false)
        val changed = sample(true)
        assertTrue(original.size < 8)
        assertTrue(changed.containsAll(original))
        assertEquals(original.size + 2, changed.size)
        assertTrue(sample(false, showFee = false).size <= 7)
    }
}
