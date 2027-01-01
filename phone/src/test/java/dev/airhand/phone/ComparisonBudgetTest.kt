package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ComparisonBudgetTest {
    private val budget = ComparisonBudget(true)

    @Test fun repeatVisitsAndUnseenNominationsEarnNothing() {
        budget.page(setOf("A", "B"), 2)
        budget.page(setOf("B", "A"), 26)
        budget.verifying("C", 27)
        assertEquals(30, budget.limit)
        budget.verifying("B", 28)
        assertEquals(38, budget.limit)
        budget.verifying("B", 37)
        assertEquals(38, budget.limit)
    }

    @Test fun newEvidenceRestoresTenWithoutBankingOrExceedingTheAbsoluteStop() {
        budget.page(setOf("A"), 25)
        assertEquals(35, budget.limit)
        budget.page(setOf("A", "B"), 26)
        assertEquals(36, budget.limit)
        budget.verifying("A", 35)
        assertEquals(45, budget.limit)
        budget.verifying("B", 44)
        assertEquals(45, budget.limit)
    }

    @Test fun plannerAllowanceIsIndependentOfNavigation() {
        repeat(30) { assertTrue(budget.allowPlannerCall()) }
        budget.page(setOf("A"), 30)
        budget.verifying("A", 31)
        assertFalse(budget.allowPlannerCall())
        assertTrue(budget.limit > 30)
    }

    @Test fun onlyNewInspectedVariantsCanEarnMoreSteps() {
        budget.page(setOf("A", "B"), 2)
        budget.inspected("C", 27)
        assertEquals(30, budget.limit)
        budget.inspected("A", 28)
        assertEquals(38, budget.limit)
        budget.inspected("A", 35)
        assertEquals(38, budget.limit)
        budget.inspected("B", 37)
        assertEquals(45, budget.limit)
    }

    @Test fun fixedControlDoesNotExtend() {
        val fixed = ComparisonBudget(false)
        fixed.page(setOf("A"), 27)
        fixed.verifying("A", 28)
        fixed.inspected("A", 29)
        assertEquals(30, fixed.ceiling)
        assertEquals(30, fixed.limit)
    }
}
