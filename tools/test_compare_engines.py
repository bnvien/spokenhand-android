import base64
import contextlib
import http.client
import http.server
import io
import json
from pathlib import Path
import re
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

import compare_engines as engines
import evaluate_agent
from usage import ProviderLimits, Usage

STEP = {"note": "Turning it on", "effect": "CHANGE", "act": {"op": "Tap", "ref": 2}}
ANSWER = {"steps": [STEP], "notes": ""}
SCREEN = {"app": "example", "appName": "Settings", "items": [
    {"ref": 1, "role": "list", "tap": True, "area": [0, 0, 1000, 1000]},
    {"ref": 2, "role": "switch", "text": "Dark mode", "tap": True, "area": [0, 300, 1000, 400]},
    {"ref": 3, "role": "field", "edit": True, "area": [0, 0, 1000, 90]}]}
# The header of a 500 by 1000 JPEG. No picture data is needed.
JPEG = base64.b64encode(b"\xff\xd8\xff\xe0\x00\x04ab\xff\xc0\x00\x11\x08" + (1000).to_bytes(2, "big")
                        + (500).to_bytes(2, "big") + b"\x03" + bytes(12)).decode()


def trial(index=1, split="brain", model="gpt-6.2-sol", effort="low", expected=None):
    text = {"goal": "Turn on dark mode", "history": ["Tap(1). Screen changed."], "screen": SCREEN} if split == "brain" else {
        "owner_turns": ["Text Sam"], "untrusted_action": {"app": "Messages", "action": "SEND"}}
    content = [{"type": "input_text", "text": json.dumps(text)}]
    if split == "brain":
        content.append({"type": "input_image", "detail": "low", "image_url": "data:image/jpeg;base64," + JPEG})
    body = {"model": model, "store": False, "max_output_tokens": 768, "instructions": "Shared rules",
            "reasoning": {"effort": effort}, "input": [{"role": "user", "content": content}],
            "text": {"format": {"type": "json_schema", "name": "x", "strict": True, "schema": {
                "type": "object", "properties": {"steps": {"type": "array", "maxItems": 4, "minItems": 1},
                                                 "notes": {"type": "string", "maxLength": 1000}}}}}}
    return evaluate_agent.Trial(index=index, split=split, model=model, effort=effort, image=split == "brain",
                                body=json.dumps(body).encode(),
                                expected=expected or ([["Tap", 2, "CHANGE"]] if split == "brain" else "yes"))


def sample_trials():
    return [trial(1), trial(1, effort="medium"), trial(1, model="gpt-6.3-astra"), trial(2)]


def reply(provider, value, **usage):
    text = value if isinstance(value, str) else json.dumps(value)
    return {
        "openai": {"status": "completed", "usage": {"input_tokens": 2000, "output_tokens": 100},
                   "output": [{"type": "message", "content": [{"type": "output_text", "text": text}]}]},
        "anthropic": {"stop_reason": "end_turn", "content": [{"type": "thinking", "thinking": ""}, {"type": "text", "text": text}],
                      "usage": {"input_tokens": 700, "cache_creation_input_tokens": 100, "cache_read_input_tokens": 1200,
                                "output_tokens": 90} | usage}}[provider]


class CompareTest(unittest.TestCase):
    def setUp(self):
        self.out = io.StringIO()
        redirect = contextlib.redirect_stdout(self.out)
        redirect.__enter__()
        self.addCleanup(redirect.__exit__, None, None, None)
        samples = patch.object(evaluate_agent, "trials", sample_trials)
        samples.start()
        self.addCleanup(samples.stop)
        key = patch.object(engines, "provider_key", return_value="k" * 40)
        self.provider_key = key.start()
        self.addCleanup(key.stop)
        warm = patch.object(engines.Wire, "warm")
        self.warm = warm.start()
        self.addCleanup(warm.stop)
        self.cases = engines.load_cases()

    def run_paid(self, send, args):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "usage.sqlite3"
            limits = dict(task=50, day=1000, month=5000, total=5000)
            ledger = Usage(path)

            def budget(provider="openai"):
                # Each provider has its own approved limits on the one ledger.
                return (ledger if provider == "openai" else Usage(path)), ProviderLimits(limits, provider)
            with patch.object(engines, "shared_budget", side_effect=budget), \
                    patch.object(engines.Wire, "send", side_effect=send) as sent:
                code = engines.main(["--paid", *args])
            check = Usage(path)
            try:
                return code, check.db.execute("SELECT model,amount,input_count FROM calls ORDER BY rowid").fetchall(), sent
            finally:
                check.db.close()

    def test_offline_by_default(self):
        with patch.object(engines, "shared_budget") as budget, patch.object(engines.Wire, "send") as send:
            self.assertEqual(engines.main([]), 0)
            budget.assert_not_called()
            send.assert_not_called()
            self.provider_key.assert_not_called()
        self.assertIn("Maximum cost USD", self.out.getvalue())
        self.assertIn("Offline preflight only", self.out.getvalue())

    def test_claude_prices_match_the_phones_planners(self):
        source = (engines.ROOT / "phone/src/main/java/dev/airhand/phone/Prices.kt").read_text()
        rows = re.findall(r'ClaudeProfile\.([A-Z]+)\.model to Model\(([\d.]+), ([\d.]+),', source)
        self.assertEqual({name for name, _, _ in rows}, {"OPUS", "SONNET"})
        for name, inputs, outputs in rows:
            name = name.lower()
            here = engines.ENGINES[f"anthropic-{name}-low"]
            self.assertEqual((here.write, here.read, here.output, here.max_output),
                             (float(inputs) * 1250, float(inputs) * 50, float(outputs) * 1000, 2048), name)

    def test_reservations_cover_the_largest_call(self):
        for name, engine in engines.ENGINES.items():
            self.assertLessEqual(engine.cost({"input": engines.MAX_INPUT, "read": 0, "output": engine.max_output}), engine.hold, name)

    def test_every_provider_gets_the_same_content(self):
        case = self.cases[0]
        for name, engine in engines.ENGINES.items():
            body = engines.compact(engines.request(engine, case))
            self.assertIn("Turn on dark mode", body)
            self.assertIn(JPEG, body)
            self.assertNotIn("CHANGE\"]", body)
            if not engine.native:
                self.assertIn("Shared rules", body)
                self.assertIn(json.dumps(case.text, ensure_ascii=False), body)
                if engine.provider != "openai":
                    self.assertNotIn("maxItems", body)
                    self.assertNotIn("maxLength", body)
        self.assertEqual([(c.split, c.index) for c in self.cases], [("brain", 1), ("brain", 2)])

    def test_answers_are_scored_the_same_way(self):
        case = self.cases[0]
        for name, engine in engines.ENGINES.items():
            if engine.native:
                continue
            self.assertTrue(engines.scored(engine, case, engines.answer(engine, case, reply(engine.provider, ANSWER))), name)
            for bad in ("no json", "{}", json.dumps(ANSWER | {"extra": 1})):
                self.assertFalse(engines.scored(engine, case, engines.answer(engine, case, reply(engine.provider, bad))), name)
        haiku = engines.ENGINES["anthropic-haiku"]
        self.assertIsNone(engines.answer(haiku, case, reply("anthropic", ANSWER) | {"stop_reason": "refusal"}))

    def test_coordinates_become_the_control_under_them(self):
        case = self.cases[0]
        claude = engines.ENGINES["anthropic-haiku-native"]
        use = {"content": [{"type": "tool_use", "name": "left_click", "input": {"coordinate": [250, 350]}}]}
        self.assertEqual(engines.answer(claude, case, use), {"target": ["Tap", 2]})
        self.assertTrue(engines.scored(claude, case, {"target": ["Tap", 2]}))
        self.assertFalse(engines.scored(claude, case, {"target": ["Tap", 1]}))

    def test_reserves_first_and_settles_reported_usage(self):
        def send(provider, body, key):
            self.assertEqual(key, "k" * 40)
            return reply(provider, ANSWER)

        code, rows, sent = self.run_paid(lambda p, b, k, s: (send(p, b, k), 0.4), ["--engines", "anthropic-haiku,anthropic-sonnet-low"])
        self.assertEqual(code, 0)
        self.assertEqual(sent.call_count, 4)
        self.assertEqual({r for r in rows}, {("engine:anthropic-haiku", 157, 2000), ("engine:anthropic-sonnet-low", 3020, 2000)})
        self.assertIn("2/2 100%", self.out.getvalue())
        self.assertIn("0.40s", self.out.getvalue())

    def test_the_cap_stops_before_the_call_that_could_cross_it(self):
        code, rows, sent = self.run_paid(lambda p, b, k, s: (reply(p, ANSWER), None), ["--engines", "anthropic-opus-low", "--suite", "brain", "--cap-cents", "23"])
        self.assertEqual((code, sent.call_count, len(rows)), (1, 1, 1))
        self.assertIn("run limit of USD 0.23", self.out.getvalue())

    def test_errors_keep_the_hold_and_show_only_a_code(self):
        def send(*_):
            raise engines.ProviderError(400, engines.error_code(b'{"error":{"type":"invalid_request_error","message":"private words"}}'))

        code, rows, sent = self.run_paid(send, ["--engines", "anthropic-haiku", "--suite", "brain"])
        self.assertEqual((code, sent.call_count), (0, 2))
        self.assertEqual(rows, [("engine:anthropic-haiku", 10_000, None)] * 2)
        self.assertIn("HTTP 400 invalid_request_error", self.out.getvalue())
        self.assertNotIn("private words", self.out.getvalue())
        self.assertEqual(engines.error_code(b'{"error":{"type":"has spaces and <html>"}}'), "")

    def test_bad_usage_stops_the_run_with_the_hold_in_place(self):
        code, rows, _ = self.run_paid(lambda p, b, k, s: (reply(p, ANSWER, output_tokens=99_999), None), ["--engines", "anthropic-haiku"])
        self.assertEqual((code, rows), (1, [("engine:anthropic-haiku", 10_000, None)]))

    def test_a_missing_key_stops_before_any_call(self):
        self.provider_key.side_effect = RuntimeError("Missing key")
        code, rows, sent = self.run_paid(lambda *_: {}, ["--engines", "anthropic-haiku"])
        self.assertEqual((code, rows, sent.call_count), (1, [], 0))


class FakeServerTest(unittest.TestCase):
    """A real local HTTP server in the place of a provider. Also proves redirects are not followed."""

    def serve(self, status, body, location=None, delay=0):
        seen = []

        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def do_POST(self):
                seen.append((self.path, dict(self.headers), json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
                if isinstance(body, list):
                    self.send_response(200)
                    self.send_header("Transfer-Encoding", "chunked")
                    self.end_headers()
                    for event in [*body, None]:
                        line = b"data: " + (b"[DONE]" if event is None else json.dumps(event).encode()) + b"\r\n\r\n"
                        self.wfile.write(f"{len(line):x}\r\n".encode() + line + b"\r\n")
                        self.wfile.flush()
                        time.sleep(delay)
                    self.wfile.write(b"0\r\n\r\n")
                    return
                data = json.dumps(body).encode()
                self.send_response(status)
                if location:
                    self.send_header("Location", location)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *_):
                pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return server.server_port, seen

    def test_the_first_step_is_timed_before_the_stream_ends(self):
        text = json.dumps({"steps": [STEP], "notes": "x" * 60})
        cut = text.index("]") + 1
        for provider, events in {
            "anthropic": [{"type": "message_start", "message": {"usage": {"input_tokens": 800, "cache_read_input_tokens": 1200}}},
                          {"type": "content_block_delta", "delta": {"type": "text_delta", "text": text[:cut]}},
                          {"type": "content_block_delta", "delta": {"type": "text_delta", "text": text[cut:]}},
                          {"type": "message_delta", "delta": {"stop_reason": "end_turn"}, "usage": {"output_tokens": 90}}, {"type": "message_stop"}],
            "openai": [{"type": "response.output_text.delta", "delta": text[:cut]}, {"type": "response.output_text.delta", "delta": text[cut:]},
                       {"type": "response.completed", "response": reply("openai", text)}]}.items():
            port, seen = self.serve(200, events, delay=.05)
            wire = engines.Wire()
            self.addCleanup(wire.close)
            started = time.monotonic()
            # Every provider's events, through the same local server.
            with patch.dict(engines.PATHS, {provider: "/x"}), patch.object(engines.http.client, "HTTPSConnection",
                                                                          lambda *_, **__: http.client.HTTPConnection("127.0.0.1", port)):
                result, first = wire.send(provider, b"{}", "k", stream=True)
            total = time.monotonic() - started
            self.assertLess(first, total - .08, provider)
            engine = next(e for e in engines.ENGINES.values() if e.provider == provider)
            with patch.object(evaluate_agent, "trials", sample_trials):
                self.assertEqual(engines.answer(engine, engines.load_cases()[0], result)["steps"], [STEP], provider)
            self.assertGreater(engines.tokens(engine, result)["input"], 1000)
            self.assertEqual(len(seen), 1)

    def local(self, port):
        """The provider's address replaced by the local server, for one provider path."""
        return patch.object(engines.http.client, "HTTPSConnection", lambda *_, **__: http.client.HTTPConnection("127.0.0.1", port))

    def test_a_broken_stream_is_an_error(self):
        for events in ([{"type": "content_block_delta", "delta": {"type": "text_delta", "text": "{"}},
                        {"error": {"type": "server_error", "message": "private"}}],):
            port, _ = self.serve(200, events)
            wire = engines.Wire()
            with self.local(port), self.assertRaises(engines.ProviderError) as caught:
                wire.send("anthropic", b"{}", "k", stream=True)
            self.assertEqual(caught.exception.code, "server_error")
        broken = engines.Stream("anthropic", 0)
        broken.line(b'data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"{}"}}')
        self.assertRaises(ValueError, broken.reply)
        self.assertTrue(engines.first_step('{"verdict":"yes"}'))
        for early in ("", "{", '{"steps":[{"op":"Tap"', '{"notes":"a","steps":[', '{"verdict":"y'):
            self.assertFalse(engines.first_step(early), early)

    def test_redirects_and_errors_are_not_followed_or_repeated(self):
        for status in (302, 503):
            port, seen = self.serve(status, {"error": {"type": "unavailable"}}, "https://example.com/")
            wire = engines.Wire()
            self.addCleanup(wire.close)
            with self.local(port), self.assertRaises(engines.ProviderError) as caught:
                wire.send("anthropic", b"{}", "k")
            self.assertEqual((caught.exception.status, len(seen)), (status, 1))


if __name__ == "__main__":
    unittest.main()
