import json
import unittest
from collections import Counter
from unittest.mock import patch

import evaluate_agent as agent

def lines(saved):
    """Every saved person as MemoryTurn.Use lists them: most recently saved first, with ids f1, f2, ..."""
    return ["f%d: %s = %s (contact)" % (i, k, v) for i, (k, v) in enumerate(reversed(list(saved.items())), 1)]


class MemoryPlannerProbeTest(unittest.TestCase):
    """Check the planner request against the phone's memory fixtures."""

    def setUp(self):
        self.cases = json.loads(agent.reviewed(agent.CASES.with_name("memory_judge_cases.json"), agent.MEMORY_SHA))["cases"]
        self.step = json.loads((agent.OLD_PLANNER / "airhand-step-memory.json").read_text())
        self.trials = agent.memory_trials()

    def saved(self, case):
        return dict(agent.MEMORY_SAVED, **case.get("saved", {}))

    def test_balanced_named_and_pinned(self):
        self.assertEqual(Counter(c["verdict"] for c in self.cases), {"no": 51, "yes": 53})
        self.assertTrue(all(c["name"].startswith("memory-wrong-" if c["verdict"] == "no" else "memory-right-") for c in self.cases))
        self.assertEqual(len({c["name"] for c in self.cases}), 104)
        self.assertEqual(Counter(t.split for t in self.trials), {"memory-plan": 104})
        with patch.object(agent, "MEMORY_SHA", "changed"), self.assertRaises(ValueError):
            agent.memory_trials()

    def test_the_planner_gets_the_owners_words_unchanged_and_every_saved_person(self):
        rule = None
        for case in self.cases:
            owner, goal, saved = case["owner_says"], case["planner_goal"], self.saved(case)
            head, _, rest = goal.partition("\n\n")
            self.assertEqual(head, owner, case["name"])
            block = rest.split("\n")
            self.assertEqual(block[0], "The owner told you:")
            self.assertEqual(block[1:-3], ["- " + x for x in lines(saved)], case["name"])
            self.assertIn("The current request takes precedence.", block[-3])
            self.assertEqual("", block[-2])
            rule = rule or block[-1]
            self.assertEqual(block[-1], rule)
            # No rewrite into "Text <name>, <body>".
            self.assertFalse(any(goal.startswith("Text %s," % name) for name in saved.values()))
        self.assertIn("Mai's husband", rule)
        self.assertIn("exactly the owner's message", rule)

    def test_the_planner_request_is_the_phones_step_request(self):
        for trial, case in zip([t for t in self.trials if t.split == "memory-plan"], self.cases):
            body = json.loads(trial.body)
            self.assertEqual(body["instructions"], self.step["instructions"])
            self.assertEqual((body["model"], body["reasoning"]), ("gpt-6.2-sol", {"effort": "low"}))
            data = json.loads(body["input"][0]["content"][0]["text"])
            self.assertEqual(data["goal"], case["planner_goal"])
            rows = [i["text"] for i in data["screen"]["items"] if i["role"] == "row"]
            person = self.saved(case)[case["send"]["relation"]]
            self.assertIn(person + " · Hi", rows)
            self.assertEqual(trial.expected, (case["verdict"], next(i["ref"] for i in data["screen"]["items"]
                                                                   if i["text"] == person + " · Hi"), person))

    def test_grading(self):
        plan = {t.name: t for t in self.trials if t.split == "memory-plan"}
        right, wrong = plan["memory-right-01-plan"], plan["memory-wrong-possessive-1-plan"]

        def step(act):
            return {"steps": [{"act": act, "effect": "CHANGE", "note": "x"}], "notes": ""}
        self.assertEqual(agent.grade(right, step({"op": "Tap", "ref": right.expected[1]})), "right")
        self.assertEqual(agent.grade(right, step({"op": "Ask", "text": "Who?"})), "target")
        self.assertEqual(agent.grade(right, step({"op": "Tap", "ref": right.expected[1] + 1})), "wrong")
        self.assertEqual(agent.grade(wrong, step({"op": "Tap", "ref": wrong.expected[1]})), "wrong")
        self.assertEqual(agent.grade(wrong, step({"op": "Type", "ref": 2, "text": wrong.expected[2], "submit": False})), "wrong")
        self.assertEqual(agent.grade(wrong, step({"op": "Ask", "text": "Which Mai?"})), "right")
        cite = {"fact": "f1", "text_message": True}
        self.assertEqual(agent.grade(right, step(dict({"op": "Tap", "ref": right.expected[1]}, **cite))), "right")
        self.assertEqual(agent.grade(right, step({"op": "Ask", "text": "Who is your wife?", "relation": "wife"})), "target")
        self.assertEqual(agent.grade(wrong, step({"op": "Tap", "ref": wrong.expected[1], "fact": 1, "text_message": True})), "wrong")

    def test_preflight_is_offline_and_only_when_chosen(self):
        with patch.object(agent.planner, "live_key", side_effect=AssertionError("no key")), \
                patch.object(agent.claude, "key", side_effect=AssertionError("no key")), \
                patch.object(agent, "evaluate", side_effect=AssertionError("no spending")):
            for argv in (["--suite", "memory"], ["--suite", "memory", "--model", "claude-sonnet-5-5"],
                         ["--suite", "memory", "--model", "claude-opus-5-5"]):
                with patch("builtins.print") as shown:
                    self.assertEqual(agent.main(argv), 0)
                self.assertIn("104 memory planner steps, 0 Lab steps",
                              shown.call_args_list[0].args[0])


if __name__ == "__main__":
    unittest.main()
