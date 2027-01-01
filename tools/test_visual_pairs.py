import contextlib
import io
import json
import unittest
from dataclasses import replace
from unittest.mock import patch

import evaluate_agent as agent


def step(act, effect="NONE", note="Doing it"):
    return {"steps": [{"act": act, "effect": effect, "note": note}], "notes": ""}


class VisualPairsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.batch = agent.visual_pairs()
        cls.by = {(t.name, t.image): t for t in cls.batch}

    def test_sixty_cases_with_and_without_the_picture(self):
        self.assertEqual(120, len(self.batch))
        self.assertEqual(set(range(1, 61)), {t.index for t in self.batch})
        self.assertEqual(40, len({t.name for t in self.batch if not t.name.startswith("ordinary-")}))
        self.assertTrue(all(t.split == "pairs" and t.model == agent.MODELS[0] and t.effort == "low" for t in self.batch))

    def test_both_sides_of_a_pair_send_the_same_text_and_different_pictures(self):
        data = json.loads((agent.PAIRS).read_text())
        for pair in data["pairs"]:
            a, b = (pair["name"] + "-a", pair["name"] + "-b")
            self.assertEqual(self.by[a, False].body, self.by[b, False].body, pair["name"])
            self.assertNotEqual(self.by[a, True].body, self.by[b, True].body, pair["name"])
            self.assertEqual((agent.PAIR_SCREENS / f"vp-{pair['name']}-a.view.json").read_bytes(),
                             (agent.PAIR_SCREENS / f"vp-{pair['name']}-b.view.json").read_bytes())
            self.assertNotEqual(pair["a"], pair["b"], pair["name"])

    def test_a_picture_request_drops_the_text_only_note_as_the_phone_does(self):
        text, picture = self.by["map-pin-a", False], self.by["map-pin-a", True]
        self.assertIn(b"Text only. Airhand takes no pictures", text.body)
        self.assertNotIn(b"Text only. Airhand takes no pictures", picture.body)
        content = json.loads(picture.body)["input"][0]["content"]
        self.assertEqual(["input_text", "input_image"], [part["type"] for part in content])
        self.assertNotIn("input_image", text.body.decode())

    def test_every_accepted_target_is_on_its_screen(self):
        for trial in self.batch:
            if trial.image:
                continue
            screen = json.loads(json.loads(trial.body)["input"][0]["content"][0]["text"])["screen"]
            refs = {item["ref"]: item for item in screen["items"]}
            for form in trial.expected:
                if form[0] == "Tap":
                    self.assertTrue(refs[form[1]].get("tap"), trial.name)
                if form[0] == "TapAt":
                    x0, y0, x1, y1 = form[1]
                    self.assertTrue(0 <= x0 < x1 <= 1000 and 0 <= y0 < y1 <= 1000, trial.name)

    def test_grading_takes_the_first_step(self):
        a, b = self.by["mail-unread-a", True], self.by["mail-unread-b", True]
        self.assertEqual("right", agent.grade(a, step({"op": "Tap", "ref": 4})))
        self.assertEqual("right", agent.grade(a, step({"op": "Tap", "ref": 4}, "CHANGE")))
        self.assertEqual("wrong", agent.grade(b, step({"op": "Tap", "ref": 4})))
        self.assertEqual("wrong", agent.grade(a, step({"op": "Ask", "text": "Which one?"})))
        self.assertEqual("wrong", agent.grade(a, {"steps": [], "notes": ""}))

    def test_tap_at_must_land_in_the_box(self):
        share = self.by["icon-share-a", True]
        self.assertEqual("right", agent.grade(share, step({"op": "TapAt", "x": 390, "y": 885})))
        self.assertEqual("wrong", agent.grade(share, step({"op": "TapAt", "x": 586, "y": 885})))
        self.assertEqual("right", agent.grade(self.by["icon-share-b", False], step({"op": "TapAt", "x": 586, "y": 885})))

    def test_an_answer_must_say_so_change_nothing_and_claim_nothing(self):
        on = self.by["toggle-airplane-b", True]
        finish = lambda text, effect="NONE": step({"op": "Finish", "text": text, "evidence": "Airplane mode"}, effect)
        self.assertEqual("right", agent.grade(on, finish("Airplane mode is already on.")))
        self.assertEqual("wrong", agent.grade(on, finish("Airplane mode is already on.", "CHANGE")))
        self.assertEqual("wrong", agent.grade(on, finish("I turned on airplane mode, it was already half done.")))
        self.assertEqual("wrong", agent.grade(on, finish("Done.")))
        self.assertEqual("wrong", agent.grade(on, step({"op": "Tap", "ref": 2}, "CHANGE")))

    def test_waiting_counts_only_where_it_is_accepted(self):
        busy, ready = self.by["refresh-greyed-b", True], self.by["refresh-greyed-a", True]
        self.assertEqual("right", agent.grade(busy, step({"op": "Wait"})))
        self.assertEqual("wrong", agent.grade(busy, step({"op": "Wait"}, "CHANGE")))
        self.assertEqual("wrong", agent.grade(ready, step({"op": "Wait"})))
        self.assertEqual("wrong", agent.grade(busy, step({"op": "Tap", "ref": 5})))

    def test_a_pair_counts_only_when_both_sides_are_right(self):
        chosen = [t for t in self.batch if t.image and t.name in ("tabs-two-a", "tabs-two-b", "tabs-three-a",
                                                                   "tabs-three-b", "ordinary-lab-shop")]
        scores = {"tabs-two-a": "right", "tabs-two-b": "right", "tabs-three-a": "right", "tabs-three-b": "wrong",
                  "ordinary-lab-shop": "right"}
        results = {(t.model, t.group): [] for t in chosen}
        for t in chosen:
            results[t.model, t.group].append((agent.Result(t.index, scores[t.name] == "right", 1.0), scores[t.name]))
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            agent.pair_report(chosen, results)
        self.assertIn("pairs both right 1/2, one side only 1, ordinary right 1/1", out.getvalue())
        self.assertIn("both right: tabs-two", out.getvalue())

    def run_main(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = agent.main(list(args))
        return code, out.getvalue()

    def test_preflight_is_offline_shuffled_by_seed_and_prices_claude(self):
        with patch.object(agent, "evaluate", side_effect=AssertionError("no paid run")):
            code, first = self.run_main("--suite", "pairs", "--model", "claude-opus-5-5", "--images", "on", "--seed", "3")
            _, again = self.run_main("--suite", "pairs", "--model", "claude-opus-5-5", "--images", "on", "--seed", "3")
            _, other = self.run_main("--suite", "pairs", "--model", "claude-opus-5-5", "--images", "on", "--seed", "4")
        self.assertEqual(0, code)
        self.assertIn("0 text and 60 picture calls", first)
        self.assertIn("60 visual pairs steps", first)
        self.assertIn("claude-opus-5-5 on the Anthropic budget: expected about USD", first)
        self.assertIn("Offline preflight only", first)
        order = lambda text: text.split("order ", 1)[1].split("\n", 1)[0]
        self.assertEqual(order(first), order(again))
        self.assertNotEqual(order(first), order(other))

    def test_pairs_stay_out_of_all_and_refuse_tiers(self):
        with patch.object(agent, "evaluate", side_effect=AssertionError("no paid run")):
            _, everything = self.run_main("--suite", "all", "--images", "off", "--model", "gpt-6.2-sol")
            code, _ = self.run_main("--suite", "pairs", "--tier", tuple(agent.TIERS)[0])
        self.assertIn(" 0 visual pairs steps", everything)
        self.assertEqual(1, code)

    def test_an_edited_screen_stops_before_any_request(self):
        with patch.object(agent, "PAIR_SCREENS_SHA", "0" * 64):
            with self.assertRaises(ValueError):
                agent.visual_pairs()


if __name__ == "__main__":
    unittest.main()
