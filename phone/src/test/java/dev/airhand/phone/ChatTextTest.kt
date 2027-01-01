package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ChatTextTest {
    @Test fun listsBoldAndNamedLinksAreShownTogether() {
        val shown = ChatText.of("**Three** lamps\n\n- **Pebble lamp**: 4 inches\n  * nested\n # inline\n1. one\n[Guide](https://example.org/a) 3 * 4 * 5 ** x")
        assertEquals("Three lamps\n\nPebble lamp: 4 inches\nnested\n # inline\n1. one\nGuide 3 * 4 * 5 ** x", shown.text)
        assertEquals(listOf("Three", "Pebble lamp"), shown.bold.map { shown.text.substring(it) })
        assertEquals(listOf("Pebble lamp: 4 inches" to 0, "nested" to 1, "1. one" to 0), shown.items.map { (at, depth) -> shown.text.substring(at) to depth })
        assertEquals(listOf("Guide" to "https://example.org/a"), shown.links.map { (at, url) -> shown.text.substring(at) to url })
    }

    @Test fun plainNamesStayAsTheyWereWritten() {
        val names = "Pebble lamp\nMeadow lantern\nHarbor Blue folding lamp"
        assertEquals(names, ChatText.of(names).text)
        assertEquals(names, ChatText.plain(names))
        assertEquals("- a\nGuide (https://example.org/$1)", ChatText.plain("- **a**\n[Guide](https://example.org/$1)"))
        assertEquals("", ChatText.of("").text)
    }

    @Test fun lengthsAndAddresses() {
        assertEquals(listOf("1 s", "45 s", "1 min", "7 min", "1 h", "1 h 5 min"), listOf(0L, 45, 62, 420, 3600, 3900).map(ChatText::length))
        fun found(text: String) = ChatText.address.findAll(text).map { it.value }.toList()
        assertEquals(listOf("120 Example Road, Springfield, CA 90000"), found("Lab Lighting, 120 Example Road, Springfield, CA 90000, has three."))
        assertEquals(listOf("9 Elm St, Suite 4, San Example, TX 70000-1234"), found("At 9 Elm St, Suite 4, San Example, TX 70000-1234."))
        assertTrue(found("In 2026, 14 lamps, at 6.50, CA").isEmpty())
    }

    @Test fun aFindShowsTheWordsThatWereSearched() {
        val long = "Three lamps suit a small desk and all of them stay under two feet. " + "Then comes the meadow lantern, folded flat."
        assertTrue(ChatText.around(long, "Lanterns").startsWith("… ") && "meadow lantern" in ChatText.around(long, "Lanterns"))
        assertEquals("Meadow lantern", ChatText.around("Meadow lantern", "lantern"))
    }

    @Test fun headingLevelsUseTwoSizesAndOnlyAtTheStart() {
        val shown = ChatText.of((1..6).joinToString("\n") { "#".repeat(it) + " Kit $it" })
        assertEquals((1..6).map { "Kit $it" }, shown.text.lines())
        assertEquals(shown.text.lines(), shown.bold.map { shown.text.substring(it) })
        assertEquals(shown.bold, shown.headings.map { it.first })
        assertEquals(listOf(1.2f, 1.2f, 1.1f, 1.1f, 1.1f, 1.1f), shown.headings.map { it.second })
    }

    @Test fun numberedRowsKeepTheirNumbersAndStartAtTheRightDepth() {
        val raw = "10. **Check** the cord\n  3) *Twist* the clip\n    - *Clip*\n  4. Tie"
        val shown = ChatText.of(raw)
        assertEquals("10. Check the cord\n3) Twist the clip\nClip\n4. Tie", shown.text)
        assertEquals(listOf(0, 1, 2, 1), shown.items.map { it.second })
        assertEquals(listOf("10. ", "3) ", null, "4. "), shown.items.map { shown.numbers[it.first.first] })
        assertEquals("10. Check the cord\n  3) Twist the clip\n    - Clip\n  4. Tie", ChatText.plain(raw))
    }

    @Test fun nestedEmphasisLinksAndQuotesUseVisibleOffsets() {
        val raw = "> **Tie _two knots_** (*tight*).\n---\n**[Notes](https://kite.test/a_(b))** and ***extra***"
        val shown = ChatText.of(raw)
        assertEquals("Tie two knots (tight).\n\nNotes and extra", shown.text)
        assertEquals(listOf("two knots", "tight", "extra"), shown.italic.map { shown.text.substring(it) })
        assertEquals(listOf("Tie two knots", "Notes", "extra"), shown.bold.map { shown.text.substring(it) })
        assertEquals("Notes", shown.text.substring(shown.links.single().first))
        assertEquals("Tie two knots (tight).\n\nNotes (https://kite.test/a_(b)) and extra", ChatText.plain(raw))
        assertEquals(raw, ChatText.plain(raw, typed = true))
    }

    @Test fun ordinaryPunctuationFilenamesAndIncompleteMarksStay() {
        for (line in listOf("2 * 3 * 4 = 24, 5*", "2*3*4", "12.50, $5.00, #1, #outdoors", "####### Range",
            "snake_case_name file_name_.txt _file_.kt folder/*name*/", "_team_@kite.test a_b_c@kite.test",
            "https://kite.test/_blue_?id=12&x=*a* https://kite.test/*one* https://kite.test/(*red*) www.kite.test/(_red_)", "a*b*c /_test_/",
            "No **end", "No *end", "_edge", "`not closed", "[Plan](https://kite.test", "###", "1)", "5 > 3", ">no space")) {
            assertEquals(line, line, ChatText.of(line).text)
            assertEquals(line, line, ChatText.plain(line))
        }
        val linked = ChatText.of("[_notes_](https://kite.test/*page*)")
        assertEquals("_notes_", linked.text)
        assertTrue(linked.italic.isEmpty())
        assertEquals("https://kite.test/*page*", linked.links.single().second)
    }

    @Test fun rowsBecomeSmallBlocksWithEmptyValuesOmitted() {
        val raw = "| Name | **Cost** | Note |\n| :--- | ---: | :---: |\n| Sky | $18.50 | |\n| Coral | | _small_ |\nEnd"
        val shown = ChatText.of(raw)
        assertEquals("Sky\nCost: $18.50\n\nCoral\nNote: small\nEnd", shown.text)
        assertEquals(shown.text, ChatText.plain(raw))
        assertEquals(listOf("Sky", "Cost", "Coral"), shown.bold.map { shown.text.substring(it) })
        assertEquals("small", shown.text.substring(shown.italic.single()))
        assertEquals("Sky\nTag: A|B", ChatText.plain("Kit | Tag\n--- | ---\nSky | `A|B`"))
        for (odd in listOf("Wind | rain", "a | b\n--- | ---", "| Kit | Size |\n| --- | more |\n| Red | L |",
            "a | b\n--- | --- | ---\nx | y", "a | b\n--- | ---\nx | y | z")) assertEquals(odd, ChatText.plain(odd))
    }

    @Test fun codeKeepsWhitespaceAndEverythingBetweenTheMarks() {
        val block = "  # Header\n\n  - **text** _x_ `test`\n[Plan](https://kite.test)\n---\n  > space  "
        val raw = "`**no**`\n```text\n$block\n```\n# End"
        val shown = ChatText.of(raw)
        assertEquals("**no**\n$block\nEnd", shown.text)
        assertEquals(shown.text, ChatText.plain(raw))
        assertEquals(listOf("**no**", block), shown.code.map { shown.text.substring(it) })
        assertEquals("End", shown.text.substring(shown.bold.single()))
        assertTrue(shown.italic.isEmpty() && shown.items.isEmpty() && shown.links.isEmpty())
        assertEquals("```\n$block", ChatText.plain("```\n$block"))
        assertEquals("  **no**", ChatText.plain("```\n  **no**\n```"))
    }

    @Test fun htmlAndSpeechUseTheSameText() {
        val raw = "## Kite <kit>\n  12) *Try* [it](https://kite.test/)\n`https://kite.test/code`"
        val html = DataPage.styled(raw, false)
        assertTrue(html, "font-size:1.2em" in html && "<b>Kite &lt;kit&gt;</b>" in html)
        assertTrue(html, "padding-left:1em" in html && "<span>12) </span><span><i>Try</i>" in html)
        assertTrue(html, "href=\"https://kite.test/\"" in html && "href=\"https://kite.test/code\"" !in html)
        assertTrue("## Kite &lt;kit&gt;" in DataPage.styled(raw, true))
        assertEquals("Fly the green kite.", SpokenAnswer.words("# Fly the **green** [kite](https://kite.test/)."))
        assertEquals("Sky Cost: $12", ChatText.around("Kit|Cost\n---|---\nSky|$12", "cost"))
    }

    @Test fun onlyNewResearchLosesCitationsAndKeepsFormatting() {
        val link = "https://kite.test/a_(b)"
        val raw = "# Flight\n**[Article]($link)** *today* ([kite.test]($link))"
        val answer = ChatText.of(ChatText.withoutCitations(raw))
        assertEquals("Flight\nArticle today", answer.text)
        assertEquals("today", answer.text.substring(answer.italic.single()))
        assertTrue(answer.links.isEmpty())
        // A saved answer and an explicitly requested link still open as written.
        assertEquals(listOf(link, link), ChatText.of(raw).links.map { it.second })
        assertEquals(link, ChatText.of("[Article]($link)").links.single().second)
    }

    @Test fun rollingCaptionsWaitForClosingMarks() {
        for (partial in listOf("*Ja", "_Ja", "**Ja", "`Ja", "[Jade](https://kite.test")) {
            assertEquals("Pick ", ChatText.of("Pick $partial", pending = true).text)
            assertEquals("Pick $partial", ChatText.plain("Pick $partial"))
        }
    }

    @Test fun hostileInputsTakeLinearPasses() {
        val inputs = listOf("[".repeat(20_000), "**x ".repeat(5_000), "*".repeat(20_000),
            "a_".repeat(10_000), "|".repeat(20_000), "`".repeat(20_000), "[a](https://x" + "(a)".repeat(6_662) + ")",
            "a".repeat(20_000), "  ".repeat(10_000), "`x` ".repeat(5_000))
        for (s in inputs) {
            val shown = ChatText.of(s)
            assertTrue(shown.text.length <= s.length)
            assertTrue(ChatText.plain(s).length <= s.length + 3)
            val samples = List(7) { kotlin.system.measureNanoTime { ChatText.of(s) } }.sorted()
            println("20k prefix " + s.take(4) + " median " + samples[3] / 1_000_000.0 + " ms")
            assertTrue("20k median below 50 ms", samples[3] < 50_000_000)
        }
    }
}
