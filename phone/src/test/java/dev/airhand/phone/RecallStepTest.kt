package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecallStepTest {
    private val page = ScreenView("lab", "Home", listOf(ScreenItem(1, "Clock")), window = "lab#1")
    private val recall = Decision(Act.Recall(listOf("museum", "gallery"), "2026-12-14", "2026-12-20"), "Remembering")
    private val finish = Decision(Act.Finish("It was the Harbor Museum", "untrusted_memory"), "Done")

    @Test fun strictWireWordsAndOptionalDatesWithNoEffect() {
        val data = mapOf("op" to "Recall", "words" to listOf("museum", " gallery "), "from" to "2026-12-14", "to" to "2026-12-20")
        val fields = mapOf("act" to data, "effect" to "NONE", "note" to recall.note)
        assertEquals(recall, AgentWire.batch(listOf(fields)))
        assertEquals(Act.Recall(listOf("museum"), "", ""),
            AgentWire.parse(fields + ("act" to data + mapOf("words" to listOf("museum", ""), "from" to "", "to" to ""))).act)
        for (bad in listOf("words" to emptyList<String>(), "words" to List(13) { "w$it" }, "from" to "last week",
            "to" to "2026-12", "extra" to 1, "words" to listOf("x".repeat(61)))) assertThrows(IllegalArgumentException::class.java) {
            AgentWire.parse(fields + ("act" to (data + bad)))
        }
        for (effect in listOf("CHANGE", "COMMIT")) assertThrows(IllegalArgumentException::class.java) {
            AgentWire.parse(fields + ("effect" to effect))
        }
        assertTrue("Recall" in LineWire.schema.toString())
        assertTrue("untrusted_memory (recalled past conversations)" in LineWire.instructions)
    }

    @Test fun anOrdinaryStepCarriesNoMemory() {
        val text = asked("Open Clock", "now", page, emptyList(), emptyList())
        assertFalse("untrusted_memory" in text)
        val with = page.copy(memory = "{\"found\":\"nothing\"}")
        val sent = asked("Open Clock", "now", with, emptyList(), emptyList())
        assertTrue(",\"untrusted_memory\":{\"found\":\"nothing\"}" in sent)
    }

    private class Script(val steps: List<Decision>, val found: ConversationArchive.Recalled?) : Brain, Hands {
        override val info = OpenAiProfile.info("openai-sol-low")
        val memory = mutableListOf<String?>()
        val turns = mutableListOf<String>()
        val asked = mutableListOf<Act.Recall>()
        override fun apps() = emptyList<String>()
        override fun observe() = ScreenView("lab", "Home", listOf(ScreenItem(1, "Clock")), window = "lab#1")
        override fun perform(act: Act, view: ScreenView): Done = error("Unexpected gesture")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision = error("Unexpected speculative call")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String, progress: BrainProgress): Decision {
            memory += view.memory
            turns += history.lastOrNull()?.result.orEmpty()
            return steps[memory.lastIndex]
        }
        fun run() {
            AgentLoop(this, this, AccessWindow.agent({ 1L }) { true },
                recallMemory = found?.let { f -> { act -> asked += act; f } }).start("What was that museum?", "fixture")
        }
    }

    @Test fun theResultReachesTheNextCallOnlyAndIsLimitedPerRequest() {
        val block = "{\"found\":[{\"when\":\"2026-12-15 Mon 09:00-09:10\"}]}"
        val run = Script(listOf(recall, recall, recall, finish), ConversationArchive.Recalled("Recall found 1 conversation(s).", block, 1, 2))
        run.run()
        assertEquals(listOf(null, block, block, null), run.memory)
        assertEquals(2, run.asked.size)
        assertTrue("Recall limit reached" in run.turns[3])
        val none = Script(listOf(recall, finish), null).apply { run() }
        assertEquals(listOf(null, null), none.memory)
        assertTrue("unavailable" in none.turns[1])
    }
}
