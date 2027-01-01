package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Setup › Skills: what the page says. */
class SkillsPageTest {
    @After fun back() = Skills.load(emptySet()) {}

    @Test fun theGroupsTheirSumsAndTheRowInSetup() {
        val ahead = Skills.all.filter { it.ahead }
        assertEquals(ahead to Skills.all - ahead.toSet(), SkillGroup.AHEAD.skills to SkillGroup.NEEDED.skills)
        val moved = ahead.first()
        val before = ahead.sumOf(Skills::tokens)
        assertEquals(SkillGroup.number(before) + " tokens", SkillGroup.AHEAD.sum)
        Skills.move(moved, false)
        assertEquals(SkillGroup.NEEDED, SkillGroup.of(moved))
        assertEquals(SkillGroup.number(before - Skills.tokens(moved)) + " tokens", SkillGroup.AHEAD.sum)
        // The order never changes, whichever went first.
        assertEquals(Skills.all.filter { it in SkillGroup.NEEDED.skills }, SkillGroup.NEEDED.skills)
        for (skill in Skills.all) Skills.move(skill, false)
        assertEquals("0 tokens" to emptyList<Skill>(), SkillGroup.AHEAD.let { it.sum to it.skills })
        assertEquals("1,428", SkillGroup.number(1_428))
    }

    /** tools/skills_size.py counts, because the app cannot. A changed text needs a new count. */
    @Test fun everySizeBelongsToTheTextAsItIsNow() {
        val each = (EngineJson.read(java.io.File("../tools/skills_limits.json").readText())!!["characters_per_token"] as Number).toDouble()
        for (skill in Skills.all) assertEquals("${skill.name}: run python3 tools/skills_size.py --write", Math.ceil(Skills.told(skill).length / each).toInt(), Skills.tokens(skill))
        val written = EngineJson.read(java.io.File("src/main/resources/skills-tokens.json").readText())!!
        assertEquals("Run python3 tools/skills_size.py --write", Skills.all.map { it.name }.toSet(), written.keys)
    }

    /** Choose a skill on its own page so a stray drag cannot move skills in the list. */
    @Test fun nothingOnThePageCanBeHeldOrDragged() {
        val page = java.io.File("src/main/java/dev/airhand/phone/SkillsActivity.kt").readText()
        for (gone in listOf("setOnTouchListener", "OnLongClick", "MotionEvent", "startDrag")) assertFalse(gone, gone in page)
        assertEquals("one place to choose", 1, Regex("Skills\\.move\\(").findAll(page).count())
    }
}
