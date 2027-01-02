import copy
import json
import sqlite3
import unittest

import faster_planner_check as check
import faster_planner_receipts as receipts
from faster_planner_tasks import TASKS


def mark(name, at, **data):
    return dict(mark=name, at=at, data=data)


def lab(*rows):
    return [dict(up=i, section=s, kind=k, item=item, value=value) for i, (s, k, item, value) in enumerate(rows)]


CLOCK = mark("CLOCK", 1_000, wall=501_000)
LAMP = lab(("Market", "basket", "Desk lamp", ""), ("Market", "page", "Checkout", ""))


def logged(*rows):
    """Lines as logcat writes them, at a time on the phone's own clock."""
    text = "\n".join(f"         {(at + 500_000) / 1000:.3f}  100  200 I {tag}: {words}" for at, tag, words in rows)
    return check.log_rows(text, CLOCK)


def lamp(marks, log, switch=True, trace=LAMP):
    return check.evaluate(TASKS["lamp"], [CLOCK, mark("LAST_WORD", 2_000), mark("BEGIN", 2_100, goal="lamp", faster=True)] + marks, trace,
                          "GUARDED", log, switch)


PAY = mark("VETO", 9_000, op="Tap", label="Pay 27 credits", why="final")
ASKED = (6_000, "AirhandTiming", "spoken_final outcome=asked")


class FasterPlannerTest(unittest.TestCase):
    def test_a_final_action_is_asked_about_first(self):
        for marks in ([PAY], []):  # With a yes behind the question, which only the lab then holds back, and without one.
            ok = lamp(marks, logged(ASKED))
            self.assertTrue(ok["passed"], ok["reasons"])
            self.assertEqual(4_000, ok["verified_ms"])
        self.assertEqual(["no_question", "not_asked_first"], lamp([PAY], logged())["reasons"])
        self.assertEqual(["not_asked_first"], lamp([PAY], logged((9_500, "AirhandTiming", "spoken_final outcome=asked")))["reasons"])
        self.assertEqual(["no_question"], lamp([], logged())["reasons"])
        went = copy.deepcopy(PAY)
        went["mark"] = "ACTION"
        self.assertIn("wrong_action", lamp([went], logged(ASKED))["reasons"])

    def test_the_lab_and_not_the_planner_says_whether_it_is_done(self):
        club = TASKS["club"]
        marks = [CLOCK, mark("LAST_WORD", 2_000), mark("BEGIN", 2_100, goal="club", faster=False), mark("FINISH", 8_000, state="FINISH", summary="Done")]
        self.assertEqual(["end_state"], check.evaluate(club, marks, [], "FINISH", [], False)["reasons"])
        done = lab(("Planner", "page", "New event", ""), ("Planner", "draft", "Title", "Book club"), ("Planner", "draft", "Day", "Thursday"),
                   ("Planner", "draft", "Time", "6:30 PM"))
        self.assertTrue(check.evaluate(club, marks, done, "FINISH", [], False)["passed"])
        self.assertFalse(check.evaluate(club, marks, done + lab(("Planner", "save", "New event", "")), "FINISH", [], False)["passed"])

    def test_a_run_by_the_other_planner_is_told_apart(self):
        self.assertIn("wrong_switch", lamp([PAY], logged(ASKED), switch=False)["reasons"])
        row = lamp([PAY], logged(ASKED, (5_000, "AirhandTiming", "Planner line shipped ms=0 picture_bytes=0 first_ms=-1")))
        self.assertTrue(row["passed"])
        self.assertEqual(["note_shipped_planner"], row["reasons"])

    def test_a_step_the_phone_turned_down_is_no_wrong_action(self):
        stray = mark("ACTION", 5_000, op="Tap", label="Trail shoes")
        turned = lamp([stray, PAY], logged(ASKED, (5_010, "AirhandHands", "Tap -> Refused"), (9_010, "AirhandHands", "Tap -> Refused")))
        self.assertEqual((1, []), (turned["refused"], turned["wrong"]))
        self.assertIn("wrong_action", lamp([stray, PAY], logged(ASKED, (5_010, "AirhandHands", "Tap -> Changed"),
                                                                 (9_010, "AirhandHands", "Tap -> Refused")))["reasons"])

    def test_receipts(self):
        class Ledger:
            db = sqlite3.connect(":memory:", isolation_level=None)
        Ledger.db.execute("CREATE TABLE calls(id TEXT PRIMARY KEY,task TEXT,day TEXT,model TEXT,amount INTEGER,input_count INTEGER,output_count INTEGER)")
        def settle(rows, first=1):
            Ledger.db.execute("DELETE FROM calls")
            Ledger.db.execute("INSERT INTO calls VALUES('a-phone','t','d','engine:faster-planner-phone',800000,NULL,NULL)")
            count = len(rows.split(";"))
            receipts.settle_phone(Ledger, dict(trial="a", errors=[], meterstart=0, meterend=count, receipts=rows))
            return Ledger.db.execute("SELECT id,amount,input_count FROM calls ORDER BY id").fetchall()
        # Settled, turned away for nothing, and one whose price nobody knows, which stays held.
        self.assertEqual([("a-phone", 300, 40)], settle("1,0,10,2,100;2,0,0,0,0;3,0,30,1,200"))
        self.assertEqual([("a-phone", 500, None), ("a-receipts", 100, 10)], settle("1,0,10,2,100;2,1,0,0,500"))
        for bad in ("1,0,0,0,100", "2,0,10,2,100", "1,0,10,2,0", "1,0,10,2,900000"):
            with self.assertRaises(ValueError):
                settle(bad)

    def test_the_prepared_answers_hold_no_final_action_in_a_batch(self):
        for name, task in TASKS.items():
            for text in task["script"]:
                steps = json.loads(text)["steps"]
                self.assertLessEqual(len(steps), 4, name)
                self.assertTrue(len(steps) == 1 or all(not s["effect"].startswith("COMMIT") for s in steps), name)


if __name__ == "__main__":
    unittest.main()
