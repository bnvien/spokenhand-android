import unittest

import skills_size as size


class SkillsSizeTest(unittest.TestCase):
    def found(self, ahead=0, **skills):
        return dict(size.sizes(), skills=skills, all=sum(skills.values()), ahead=ahead)

    def test_todays_skills_are_below_the_stop_line_and_the_table_names_each(self):
        found = size.sizes()
        self.assertEqual([], [words for stop, words in size.findings(found) if stop])
        table = size.report(found)
        for name in found["skills"]:
            self.assertIn(f"skill {name}, ", table)
        self.assertLess(found["usual"], found["largest"])
        self.assertLessEqual(found["largest"], found["everything"])
        self.assertEqual(sum(found["skills"][n] for n in found["early"]), found["ahead"])
        self.assertIn("the skills sent ahead", table)

    def test_setup_shows_the_sizes_of_todays_texts(self):
        self.assertEqual(size.shown(size.sizes()), size.SHOWN.read_text(encoding="utf-8"), "Run python3 tools/skills_size.py --write")

    def test_setup_shows_the_sizes_of_todays_instructions(self):
        self.assertEqual(size.told(), size.TOLD.read_text(encoding="utf-8"), "Run python3 tools/skills_size.py --write")

    def test_the_notice_and_the_stop_line(self):
        self.assertEqual([], size.findings(self.found(a=2_000, b=2_000)))
        self.assertEqual([(False, "NOTICE: The skill a has 2,001 tokens, above 2,000. Tell the owner.")], size.findings(self.found(a=2_001)))
        self.assertTrue(size.findings(self.found(a=3_001))[0][0])
        many = {f"s{i}": 2_000 for i in range(6)}
        self.assertEqual([], size.findings(self.found(**many)))
        self.assertIn("NOTICE: All skills together have 12,001", size.findings(self.found(x=1, **many))[0][1])
        self.assertTrue(size.findings(self.found(**{f"s{i}": 2_000 for i in range(11)}))[0][0])

    def test_the_part_sent_ahead_has_a_notice_and_no_stop(self):
        self.assertEqual([], size.findings(self.found(ahead=3_000)))
        self.assertEqual([(False, "NOTICE: The skills sent ahead have 9,000 tokens, above 3,000. Tell the owner. Or let the rarest of them come on demand.")],
                         size.findings(self.found(ahead=9_000)))

    def test_the_estimate_is_on_the_high_side_of_what_was_measured(self):
        # The rules of the measured version: 14,593 characters and an answer form of 16,525 were 18,141 tokens.
        self.assertGreater(size.tokens("x" * 14_593) + size.tokens("x" * 16_525, form=True), 18_141)


if __name__ == "__main__":
    unittest.main()
