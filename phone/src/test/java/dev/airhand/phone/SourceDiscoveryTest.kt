package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class SourceDiscoveryTest {
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val calls = mutableListOf<Map<String, Any?>>()
    private val queries = mutableListOf<String>()
    private val reads = mutableListOf<String>()
    private var stop = false
    private val directory = object : MilestoneLoop.Directory {
        override fun search(query: String): Map<String, String> {
            queries += query
            if (stop) permit.close()
            return when (query) {
                "hall" -> mapOf("one" to "Hall capacity")
                "conference" -> mapOf("one" to "Hall capacity", "two" to "Breakout rooms")
                "annex" -> mapOf("other" to "Backup room")
                "changed" -> mapOf("one" to "Different document")
                "unsafe" -> mapOf("../book" to "Buy")
                else -> emptyMap()
            }
        }
        override fun read(key: String): String {
            reads += key
            return if (key == "one") "Room closed. Overflow site is at the annex." else "Space for 25."
        }
    }

    private fun run(vararg commands: String): MilestoneLoop.Result {
        return MilestoneLoop(directory, { input ->
            val data = checkNotNull(EngineJson.read(input))
            calls += data
            val command = commands[calls.lastIndex]
            when {
                command == "draft" -> """{"action":"draft","milestones":[],"answer":"Result"}"""
                else -> EngineJson.write(mapOf("action" to command.substringBefore(' '), "answer" to "",
                    "milestones" to command.substringAfter(' ').split(',').map {
                        mapOf("source" to it, "purpose" to "Research") }))
            }
        }, permit).run("Find space for 20")
    }

    @Test fun startsEmptyAndLearnsANewSearchFromEvidence() {
        val result = run("search hall", "read one", "search annex", "read other", "draft")
        assertEquals(MilestoneLoop.State.COMPLETE, result.state)
        assertTrue((calls.first()["available"] as Map<*, *>).isEmpty())
        assertTrue((calls[1]["untrusted_evidence"] as Map<*, *>).isEmpty())
        assertTrue("annex" in calls[2]["untrusted_evidence"].toString())
        assertEquals(listOf("hall", "annex"), queries)
        assertEquals(listOf("one", "other", "one", "other"), reads)
    }

    @Test fun overlapsMergeAndEmptyResultsAllowRecovery() {
        val result = run("search missing,hall,conference", "read two", "draft")
        assertEquals(MilestoneLoop.State.COMPLETE, result.state)
        assertEquals(2, (calls[1]["available"] as Map<*, *>).size)
        assertEquals(emptyList<String>(), (calls[1]["search_results"] as Map<*, *>)["missing"])
    }

    @Test fun undiscoveredReferenceBlocksWholeBatch() {
        assertEquals(MilestoneLoop.State.UNVERIFIED, run("search hall", "read one,other").state)
        assertTrue(reads.isEmpty())
    }

    @Test fun refusesAReboundSource() {
        assertEquals(MilestoneLoop.State.UNVERIFIED, run("search hall", "search changed").state)
        assertTrue(reads.isEmpty())
    }

    @Test fun malformedReferenceCannotBecomeAnAction() {
        assertEquals(MilestoneLoop.State.UNVERIFIED, run("search unsafe").state)
        assertTrue(reads.isEmpty())
    }

    @Test fun repeatQueriesCannotRenewAccess() {
        assertEquals(MilestoneLoop.State.UNVERIFIED, run("search hall", "search HALL").state)
        assertEquals(listOf("hall"), queries)
    }

    @Test fun searchBudgetBoundsUnproductiveQueries() {
        assertEquals(MilestoneLoop.State.UNVERIFIED,
            run("search a,b,c", "search d,e,f", "search g,h", "search i").state)
        assertEquals(8, queries.size)
    }

    @Test fun emptySearchReturnsPlannerWordsWithoutMoreReads() {
        assertEquals("Result", run("search unknown", "draft").text)
        assertTrue(reads.isEmpty())
        assertEquals(2, calls.size)
    }

    @Test fun stopInterruptsDiscovery() {
        stop = true
        assertEquals(MilestoneLoop.State.STOPPED, run("search hall,conference").state)
        assertEquals(listOf("hall"), queries)
        assertEquals(1, calls.size)
    }
}
