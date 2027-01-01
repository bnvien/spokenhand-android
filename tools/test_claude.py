import io
import json
import os
from contextlib import redirect_stdout
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

import claude
import claude_parity
import compare_engines
import evaluate_agent as agent
import usage
from usage import LimitReached, ProviderLimits, Usage

LIMITS = dict(task=100, day=1000, month=1000, total=1000)


def all_trials():
    return agent.trials() + agent.lab_steps()


def reply(text, stop="end_turn", **counts):
    usage_counts = dict(input_tokens=1200, cache_creation_input_tokens=0, cache_read_input_tokens=0,
                        output_tokens=300) | counts
    return {"stop_reason": stop, "content": [{"type": "thinking", "thinking": ""}, {"type": "text", "text": text}],
            "usage": usage_counts}


class StreamTests(unittest.TestCase):
    def sse(self, *events):
        return [f"event: x\ndata: {json.dumps(e)}\n\n".encode() for e in events]

    def run_stream(self, lines, status=200):
        class Response:
            def __init__(self):
                self.status = status
            def __iter__(self):
                for chunk in lines:
                    yield from (l + b"\n" for l in chunk.split(b"\n") if l)
            def read(self, n):
                return b'{"error":{"type":"overloaded_error"}}'
        class Connection:
            sent = None
            def __init__(self, *a, **k):
                pass
            def request(self, method, path, body, headers):
                Connection.sent = json.loads(body), headers
            def getresponse(self):
                return Response()
            def close(self):
                pass
        ticks = iter(range(100))
        with patch("claude.http.client.HTTPSConnection", Connection):
            result = claude.send_stream({"model": "claude-opus-5-5"}, "sk-test", clock=lambda: next(ticks) / 10)
        return result, Connection.sent

    def test_a_streamed_reply_matches_a_whole_one(self):
        step = '{"steps":[],"notes":""}'
        lines = self.sse(
            {"type": "message_start", "message": {"usage": {"input_tokens": 700, "cache_creation_input_tokens": 0,
                                                            "cache_read_input_tokens": 1200, "output_tokens": 1}}},
            {"type": "content_block_start", "index": 0, "content_block": {"type": "thinking", "thinking": ""}},
            {"type": "content_block_delta", "index": 0, "delta": {"type": "thinking_delta", "thinking": "hmm"}},
            {"type": "content_block_start", "index": 1, "content_block": {"type": "text", "text": ""}},
            {"type": "content_block_delta", "index": 1, "delta": {"type": "text_delta", "text": step[:10]}},
            {"type": "content_block_delta", "index": 1, "delta": {"type": "text_delta", "text": step[10:]}},
            {"type": "message_delta", "delta": {"stop_reason": "end_turn"}, "usage": {"output_tokens": 90}},
            {"type": "message_stop"})
        (response, marks), (sent, headers) = self.run_stream(lines)
        self.assertEqual(True, sent["stream"])
        self.assertEqual("text/event-stream", headers["Accept"])
        self.assertEqual({"steps": [], "notes": ""}, claude.returned(response))
        self.assertEqual((1900, 90), claude.tokens(response))
        self.assertLess(marks["headers"], marks["text"])
        self.assertLess(marks["text"], marks["done"])
        with self.assertRaises(ValueError):
            self.run_stream(lines[:-1])
        with self.assertRaises(claude.ProviderError):
            self.run_stream(self.sse({"type": "error", "error": {"type": "overloaded_error"}}) + lines)
        with self.assertRaises(claude.ProviderError):
            self.run_stream(lines, status=529)


class SmallerPictureTests(unittest.TestCase):
    def test_only_the_picture_of_a_fully_labelled_screen_changes(self):
        changed = kept = 0
        for trial in agent.trials() + agent.visual_pairs():
            if not trial.image:
                continue
            whole = claude.convert(trial.body, "claude-opus-5-5", picture_edge=0)
            small = claude.convert(trial.body, "claude-opus-5-5", picture_edge=claude.LABELLED_EDGE)
            before, after = whole["messages"][0]["content"], small["messages"][0]["content"]
            # Same instructions, schema, settings and words; only the picture's bytes may differ.
            self.assertEqual({k: v for k, v in whole.items() if k != "messages"}, {k: v for k, v in small.items() if k != "messages"})
            self.assertEqual(before[1:], after[1:])
            self.assertEqual(before[0]["type"], "image")
            useful = claude.picture_useful(before[1]["text"])
            if before[0]["source"]["data"] == after[0]["source"]["data"]:
                kept += 1
                continue
            changed += 1
            self.assertFalse(useful)
            from compare_engines import jpeg_size
            self.assertLessEqual(max(jpeg_size(after[0]["source"]["data"])), claude.LABELLED_EDGE)
            self.assertLess(len(after[0]["source"]["data"]), len(before[0]["source"]["data"]))
        self.assertGreater(changed, 0)
        self.assertGreater(kept, 0)

    def test_the_rule_matches_the_phone(self):
        rows = [{"ref": n, "role": "row", "text": t, "tap": True, "area": [0, 0, 1, 1]}
                for n, t in enumerate(["Display", "Sound", "Battery", "Storage"], 1)]
        def context(goal="Open display settings", items=rows, app="com.example.settings", history=()):
            return json.dumps({"goal": goal, "history": list(history), "screen": {"app": app, "appName": "Settings", "items": items}})
        self.assertFalse(claude.picture_useful(context()))
        self.assertTrue(claude.picture_useful(context(items=rows[:3])))
        self.assertTrue(claude.picture_useful(context(items=rows + [{"ref": 5, "role": "button", "tap": True}])))
        self.assertFalse(claude.picture_useful(context(items=rows + [{"ref": 5, "role": "image"}])))
        self.assertTrue(claude.picture_useful(context(goal="What colour is the battery icon")))
        self.assertTrue(claude.picture_useful(context(app="com.google.android.apps.maps")))
        self.assertTrue(claude.picture_useful(context(items=rows + [{"ref": 5, "role": "SurfaceView", "text": "x"}])))
        self.assertTrue(claude.picture_useful(context(history=["Tap(ref=1). No visible change after the tap."])))
        self.assertFalse(claude.picture_useful(context(history=["Tap(ref=1). Opened Display."])))
        self.assertTrue(claude.picture_useful("not json"))


class ParityTests(unittest.TestCase):
    def test_every_reviewed_request_reaches_claude_unchanged(self):
        for trial in all_trials():
            original = json.loads(trial.body)
            for model in claude.MODELS:
                sent = claude.convert(trial.body, model)
                self.assertEqual(sent["model"], model)
                self.assertEqual(sent["system"], [{"type": "text", "text": original["instructions"],
                                                   "cache_control": {"type": "ephemeral"}}])
                self.assertEqual(sent["output_config"], {"effort": original["reasoning"]["effort"], "format": {
                    "type": "json_schema", "schema": compare_engines.simpler(original["text"]["format"]["schema"])}})
                self.assertEqual(sent["thinking"], {"type": "adaptive"})
                self.assertEqual(sent["max_tokens"], usage.CLAUDE_MAX_OUTPUT)
                (turn,) = sent["messages"]
                content = original["input"][0]["content"]
                words = [p["text"] for p in content if p["type"] == "input_text"]
                pictures = [p["image_url"].removeprefix("data:image/jpeg;base64,") for p in content
                            if p["type"] == "input_image"]
                self.assertEqual([p["source"]["data"] for p in turn["content"] if p["type"] == "image"], pictures)
                self.assertEqual([p["text"] for p in turn["content"] if p["type"] == "text"], words)
                self.assertEqual(len(pictures), int(trial.image))
                body = claude.compact(sent)
                self.assertNotIn("maxItems", body)
                self.assertNotIn("service_tier", body)
                self.assertNotIn('"store"', body)

    def test_unknown_fields_are_refused_not_dropped(self):
        trial = agent.lab_steps()[0]
        body = json.loads(trial.body)
        for change in ({"tools": []}, {"store": True}, {"text": {"format": {"type": "text"}}}):
            with self.assertRaises((ValueError, KeyError)):
                claude.convert(dict(body, **change), claude.MODELS[0])
        with self.assertRaises(ValueError):
            claude.convert(body, "gpt-6.2-sol")

    def test_phone_golden_matches_the_reviewed_replays(self):
        # ClaudeParityTest.kt builds the same questions through the phone's planner line and checks these hashes.
        current = claude_parity.entries()
        if os.environ.get("AIRHAND_UPDATE_GOLDEN") == "1":
            claude_parity.GOLDEN.write_text(json.dumps(dict(cases=current), ensure_ascii=False, indent=1) + "\n")
        self.assertEqual(json.loads(claude_parity.GOLDEN.read_text())["cases"], current)
        self.assertEqual(len(current), 9)
        self.assertEqual({row["planner"] for row in current}, set(claude_parity.PLANNERS))

    def test_prices_match_the_phone_and_compare_engines(self):
        for engine, model in {"anthropic-opus-low": "claude-opus-5-6", "anthropic-sonnet-low": "claude-sonnet-5-6"}.items():
            here, price = compare_engines.ENGINES[engine], usage.CLAUDE[model]
            self.assertEqual((here.model, here.write, here.read, here.output, here.max_output),
                             (model, price.write_rate, price.read_rate, price.output_rate, usage.CLAUDE_MAX_OUTPUT))

    def test_answers_and_refusals(self):
        self.assertEqual(claude.returned(reply('{"verdict":"yes"}')), {"verdict": "yes"})
        self.assertIsNone(claude.returned(reply('{"verdict":"yes"}', stop="max_tokens")))
        self.assertIsNone(claude.returned(reply("not json")))
        self.assertIsNone(claude.returned({"stop_reason": "end_turn", "content": []}))


class LedgerTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.path = Path(self.folder.name) / "usage.sqlite3"
        self.ledger = Usage(self.path)
        self.openai = ProviderLimits(LIMITS, "openai")
        self.anthropic = ProviderLimits(LIMITS, "anthropic")

    def tearDown(self):
        self.ledger.db.close()
        self.folder.cleanup()

    def test_each_provider_spends_only_its_own_budget(self):
        with self.assertRaises(ValueError):
            self.ledger.reserve_claude("a", "t", self.openai, "claude-opus-5-5")
        with self.assertRaises(ValueError):
            self.ledger.reserve_claude("a", "t", LIMITS, "claude-opus-5-5")  # a plain dict is the OpenAI budget
        with self.assertRaises(ValueError):
            self.ledger.reserve("b", "t", self.anthropic, model="gpt-6.2-sol", agent=True)
        with self.assertRaises(ValueError):
            self.ledger.reserve_engine("c", "t", self.openai, "engine:anthropic-haiku", 10_000)
        self.ledger.reserve_engine("c", "t", self.anthropic, "engine:anthropic-haiku", 10_000)
        self.ledger.reserve_engine("d", "t", self.openai, "engine:google-flash-lite", 10_000)
        self.assertEqual(self.ledger.db.execute("SELECT count(*) FROM calls").fetchone()[0], 2)

    def test_a_full_budget_does_not_block_the_other_provider(self):
        # Room for one Opus hold and three Sol holds a day, whatever the holds are, with the same day limit for both.
        cents = lambda micros: -(-micros // usage.MICROS_PER_CENT)
        opus, sol = usage.CLAUDE_HOLDS["claude-opus-5-5"], usage.AGENT_HOLDS["gpt-6.2-sol"]
        day = max(cents(opus), cents(3 * sol))
        tight = dict(task=100_000, day=day, month=100_000, total=100_000)
        self.ledger.reserve_claude("a", "t1", ProviderLimits(tight, "anthropic"), "claude-opus-5-5")
        filler = (day * usage.MICROS_PER_CENT - opus) // opus
        for n in range(filler):
            self.ledger.reserve_claude(f"a{n}", f"t1{n}", ProviderLimits(tight, "anthropic"), "claude-opus-5-5")
        with self.assertRaises(LimitReached):
            self.ledger.reserve_claude("b", "t2", ProviderLimits(tight, "anthropic"), "claude-opus-5-5")
        # OpenAI's day still has room, because Claude's holds are not counted against it.
        fits = day * usage.MICROS_PER_CENT // sol
        for n in range(fits):
            self.ledger.reserve(f"c{n}", f"t3{n}", ProviderLimits(tight, "openai"), model="gpt-6.2-sol", agent=True)
        with self.assertRaises(LimitReached):
            self.ledger.reserve("f", "t6", ProviderLimits(tight, "openai"), model="gpt-6.2-sol", agent=True)
        today = self.ledger.db.execute("SELECT day FROM calls LIMIT 1").fetchone()[0]
        self.assertEqual(self.ledger.totals("", today, "anthropic")["day"], (1 + filler) * opus)
        self.assertEqual(self.ledger.totals("", today, "openai")["day"], fits * sol)
        self.assertGreaterEqual(fits, 3)

    def test_settles_at_anthropic_prices_with_cache(self):
        self.ledger.reserve_claude("a", "t", self.anthropic, "claude-sonnet-5-5")
        cost = self.ledger.settle_claude("a", reply("{}", input_tokens=1000, cache_creation_input_tokens=2000,
                                                    cache_read_input_tokens=3000, output_tokens=500)["usage"])
        # $2 fresh, $2.50 written, $0.10 read and $10 out per million tokens.
        self.assertEqual(cost, (1000 * 2000 + 2000 * 2500 + 3000 * 100 + 500 * 10_000 + 999) // 1000)
        self.assertEqual(self.ledger.db.execute("SELECT amount, input_count, output_count, model FROM calls").fetchone(),
                         (cost, 6000, 500, "claude-sonnet-5-5"))
        with self.assertRaises(ValueError):
            self.ledger.settle_claude("a", reply("{}")["usage"])  # settled once only
        self.ledger.reserve_claude("b", "t", self.anthropic, "claude-opus-5-5")
        with self.assertRaises(ValueError):
            self.ledger.settle_claude("b", {"input_tokens": "1", "output_tokens": 1})
        with self.assertRaises(ValueError):
            self.ledger.settle_claude("b", {"input_tokens": usage.CLAUDE_MAX_INPUT + 1, "output_tokens": 1})

    def test_holds_cover_the_largest_call(self):
        for model, price in usage.CLAUDE.items():
            worst = price.cost(0, usage.CLAUDE_MAX_INPUT, 0, usage.CLAUDE_MAX_OUTPUT)
            self.assertLessEqual(worst, usage.CLAUDE_HOLDS[model])
            self.assertLessEqual(price.cost(usage.CLAUDE_MAX_INPUT, 0, 0, usage.CLAUDE_MAX_OUTPUT), worst)

    def test_shared_budget_reads_the_separate_approval(self):
        import evaluate_goals
        folder = Path(self.folder.name)
        (folder / "approved-cents.json").write_text(json.dumps(dict(task=500, day=500, month=500, total=500)))
        (folder / "approved-cents-anthropic.json").write_text(json.dumps(dict(task=100, day=10000, month=10000, total=10000)))
        common = folder / ".git"
        with patch.object(evaluate_goals.subprocess, "check_output", return_value=str(common) + "\n"):
            (folder / ".local").mkdir()
            for name in ("approved-cents.json", "approved-cents-anthropic.json"):
                (folder / ".local" / name).write_text((folder / name).read_text())
            sqlite3.connect(folder / ".local" / "usage.sqlite3").execute("CREATE TABLE x(y)").connection.commit()
            ledger, limits = evaluate_goals.shared_budget("anthropic")
            ledger.db.close()
            self.assertEqual((limits.provider, limits["day"]), ("anthropic", 10000))
            ledger, limits = evaluate_goals.shared_budget()
            ledger.db.close()
            # There is no ceiling in the code: the file's value stands.
            self.assertEqual((limits.provider, limits["task"], limits["day"]), ("openai", 500, 500))


class EvaluatorTests(unittest.TestCase):
    @unittest.skipIf(agent.missing_pictures(), agent.without_pictures() or "")
    def test_offline_preflight_reads_no_key(self):
        with patch.object(claude, "key") as key, patch.object(agent, "shared_budget") as budget, \
                redirect_stdout(io.StringIO()) as out:
            self.assertEqual(agent.main(["--suite", "brain", "--model", "claude-sonnet-5-5", "--images", "on"]), 0)
        key.assert_not_called()
        budget.assert_not_called()
        self.assertIn("48 screen decisions", out.getvalue())
        self.assertIn("claude-sonnet-5-5 on the Anthropic budget: expected about USD", out.getvalue())

    def test_claude_gets_sols_requests_and_the_anthropic_ledger(self):
        with tempfile.TemporaryDirectory() as folder:
            ledger = Usage(Path(folder) / "usage.sqlite3")
            sent = []

            def fake(request, key):
                sent.append(request)
                return reply('{"steps":[],"notes":""}')
            with patch.object(agent, "shared_budget", return_value=(ledger, ProviderLimits(LIMITS, "anthropic"))) as budget, \
                    patch.object(claude, "key", return_value="k"), patch.object(claude, "send", side_effect=fake), \
                    patch.object(agent, "request_goal") as openai, redirect_stdout(io.StringIO()) as out:
                code = agent.main(["--paid", "--suite", "brain", "--images", "off", "--model", "claude-opus-5-5", "--cases", "6-7"])
            self.assertEqual(code, 0, out.getvalue())
            budget.assert_called_once_with("anthropic")
            openai.assert_not_called()
            steps = [t for t in agent.trials() if t.split == "brain" and t.index in (6, 7) and t.model == agent.MODELS[0]
                     and t.effort == "low" and not t.image]
            self.assertEqual(sent, [claude.convert(t.body, "claude-opus-5-5") for t in steps])
            check = Usage(Path(folder) / "usage.sqlite3")
            rows = check.db.execute("SELECT model, input_count, output_count FROM calls").fetchall()
            check.db.close()
            self.assertEqual(rows, [("claude-opus-5-5", 1200, 300)] * 2)

    def test_tiers_stay_openai_only(self):
        with redirect_stdout(io.StringIO()):
            self.assertEqual(agent.main(["--suite", "lab", "--model", "claude-opus-5-5", "--tier", "fast"]), 1)


if __name__ == "__main__":
    unittest.main()
