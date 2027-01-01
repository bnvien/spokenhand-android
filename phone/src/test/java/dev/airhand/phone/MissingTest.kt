package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** First steps: one count of what is missing, for the bubble on the chat's Setup button and for the two lines in Setup. */
class MissingTest {
    /** Add for one company, a key typed, then Add for another. The first field stays in sight, as Save takes it too. */
    @Test fun aFieldWithSomethingInItStaysInSight() {
        assertTrue(SettingsActivity.asks(KeyState.OPTIONAL, adding = false, filled = true))
        assertTrue("as before", SettingsActivity.asks(KeyState.OPTIONAL, adding = true, filled = false) && SettingsActivity.asks(KeyState.MISSING, adding = false, filled = false))
        assertFalse("an empty one closes when another is added", SettingsActivity.asks(KeyState.OPTIONAL, adding = false, filled = false))
        assertFalse("a saved key needs none", SettingsActivity.asks(KeyState.SAVED, adding = true, filled = true))
    }

    private val both = listOf(KeySlot.OPENAI, KeySlot.ANTHROPIC)
    private fun missing(slots: List<KeySlot> = both, saved: Set<KeySlot> = emptySet(), off: Set<Grant> = emptySet(), quick: QuickModel = QuickModel.LUNA) =
        Missing.of(slots, quick, { it in saved }, { it !in off })

    @Test fun theBubbleIsTheSumOfBothLines() {
        val four = missing(off = setOf(Grant.CONTROLS, Grant.MICROPHONE))
        assertEquals(4, four.count)
        assertEquals("2 API keys missing", four.keyLine)
        assertEquals("2 needed permissions missing", four.grantLine)
        assertEquals("4 things missing", four.spoken)
        val all = missing(off = Grant.entries.toSet())
        assertEquals(5, all.count)
        assertEquals("3 needed permissions missing", all.grantLine)
    }

    @Test fun itCountsDownWithEachOneAndEndsWithNothing() {
        assertEquals(3, missing(saved = setOf(KeySlot.OPENAI), off = setOf(Grant.CONTROLS, Grant.SCREEN)).count)
        val last = missing(saved = both.toSet(), off = setOf(Grant.MICROPHONE))
        assertEquals(1, last.count)
        assertEquals("", last.keyLine)
        assertEquals("a single one is named", "Microphone missing", last.grantLine)
        assertEquals("1 thing missing", last.spoken)
        assertEquals("1 API key missing", missing(saved = setOf(KeySlot.ANTHROPIC)).keyLine)
        val none = missing(saved = both.toSet())
        assertEquals(0, none.count)
        assertEquals("", none.keyLine + none.grantLine)
        assertNull(none.spoken)
    }

    @Test fun onlyWhatIsNeededCounts() {
        assertEquals(listOf(Grant.CONTROLS, Grant.MICROPHONE, Grant.SCREEN), Grant.entries.filter { it.needed })
        val optional = Grant.entries.filterNot { it.needed }.toSet()
        assertEquals(8, optional.size)
        assertEquals("an optional permission has no line and no number", Missing(emptyList(), emptyList()), missing(saved = both.toSet(), off = optional))
        // A key that no chosen model needs is not missing either.
        assertEquals(0, missing(slots = listOf(KeySlot.OPENAI), saved = setOf(KeySlot.OPENAI)).count)
    }

    @Test fun aModelOfAnotherCompanyNeedsItsKeyAtOnce() {
        val choice = Engines.choice(Engines.FIRST_TRY, null)
        assertEquals(emptyList<KeySlot>(), missing(EngineCopy.slots(choice, SearchModel.SOL), setOf(KeySlot.OPENAI)).keys)
        assertEquals(listOf(KeySlot.ANTHROPIC), missing(EngineCopy.slots(choice, SearchModel.OPUS), setOf(KeySlot.OPENAI)).keys)
    }

    /** One rule for every key: needed while a chosen model is of that company, whichever job it has. OpenAI's always is, for the voice. */
    @Test fun aKeyIsMissingWhileAChosenModelNeedsItAndElseOptional() {
        var seen = 0
        for (planner in listOf(null, "claude-opus-low")) for (researcher in listOf(SearchModel.SOL, SearchModel.OPUS)) for (quick in QuickModel.entries) for (n in 0..7) {
            val saved = KeySlot.entries.filterIndexed { i, _ -> n shr i and 1 == 1 }.toSet()
            val needed = setOfNotNull(KeySlot.OPENAI, KeySlot.ANTHROPIC.takeIf { planner != null || researcher == SearchModel.OPUS }, KeySlot.GOOGLE.takeIf { quick == QuickModel.GEMINI })
            val found = missing(EngineCopy.slots(Engines.choice(Engines.FIRST_TRY, planner), researcher), saved, quick = quick)
            val why = "$planner $researcher $quick $saved"
            assertEquals(why, (needed - saved).size, found.count)
            for (slot in KeySlot.entries) assertEquals("$why $slot", if (slot in saved) "Saved" else if (slot in needed) "Missing" else "Optional", found.stands(slot, slot in saved).word)
            seen++
        }
        assertEquals(64, seen)
        // An updated phone with everything of OpenAI: nothing red. Then a model of each other company, one after the other.
        val own = setOf(KeySlot.OPENAI)
        val sol = EngineCopy.slots(Engines.choice(Engines.FIRST_TRY, null), SearchModel.SOL)
        val opus = EngineCopy.slots(Engines.choice(Engines.FIRST_TRY, "claude-opus-low"), SearchModel.SOL)
        assertEquals("", missing(sol, own).keyLine)
        assertEquals("1 API key missing", missing(opus, own).keyLine)
        assertEquals("1 API key missing", missing(sol, own, quick = QuickModel.GEMINI).keyLine)
        assertEquals("2 API keys missing", missing(opus, own, quick = QuickModel.GEMINI).keyLine)
        // A call starts without the decision model's: the planner does it all.
        assertNull(liveSetupIssue(controls = true, mic = true, mode = Engines.FIRST_TRY, share = true) { it != KeySlot.GOOGLE })
    }

    /** Right after an update or a restart the service is not bound yet, though it is allowed. */
    @Test fun theControlsAreNotMissingWhileAndroidIsStillBindingThem() {
        assertTrue(Controls.on(bound = true, goneFor = 0) { fail("not asked"); false })
        assertTrue(Controls.on(bound = false, goneFor = 300) { true })
        assertFalse("switched off", Controls.on(bound = false, goneFor = 300) { false })
        assertFalse("Android left it unbound", Controls.on(bound = false, goneFor = Controls.PATIENCE_MS) { true })
        assertEquals(Controls.PATIENCE_MS - 300, Controls.lookAgain(bound = false, goneFor = 300))
        assertNull(Controls.lookAgain(bound = true, goneFor = 300))
        assertNull(Controls.lookAgain(bound = false, goneFor = Controls.PATIENCE_MS))
    }

    @Test fun nobodyElseCounts() {
        val setup = AppSource.text("SettingsActivity")
        val chat = AppSource.text("ChatActivity")
        assertTrue("bubble.count = missing.count" in chat)
        assertTrue("keysSummary.missing(it.keyLine)" in setup && "permissionsSummary.missing(it.grantLine)" in setup)
        assertEquals(listOf("Missing"), AppSource.where("Missing.of("))
        assertEquals(listOf("Missing"), AppSource.where("Grant.entries.filter {"))
        // The planner reads the texts of a page. The number is drawn, and a screen reader gets it as the button's state.
        assertTrue("class CountBubble(context: Context, private val around: Int) : View(context) {" in AppSource.text("Missing"))
        assertTrue("setupButton.stateDescription = missing.spoken" in chat)
        assertFalse("stateDescription" in AppSource.text("LiveScreen"))
    }
}
