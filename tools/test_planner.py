import json
import subprocess
import unittest
from unittest.mock import patch
import planner
from usage import BASELINE


class PlannerTests(unittest.TestCase):
    def setUp(self):
        self.req = {"goal": "Create", "title": "Tea", "controls": [
            {"index": 1, "label": "New task", "clickable": True, "editable": False}
        ], "history": [], "session": "private"}

    def test_request_scope(self):
        body = json.loads(planner.body_for(self.req))
        self.assertFalse(body["store"])
        self.assertTrue(body["text"]["format"]["strict"])
        self.assertNotIn("session", json.loads(body["input"]))
        self.req["title"] = "T" * 12000
        with self.assertRaises(ValueError):
            planner.body_for(self.req)

    def test_spoken_mode_requires_opt_in_and_synthetic_controls(self):
        req = dict(self.req, mode="Voice OpenAI", goal="Create one task with the exact supplied title.",
                   kind="create", title="Airhand test", controls=[
                       dict(index=0, label="New task", scrollable=False, clickable=True, editable=False, checked=False)])
        self.assertFalse(json.loads(planner.body_for(req, spoken=True))["store"])
        with self.assertRaises(ValueError):
            planner.body_for(req)
        for update in (dict(mode="OpenAI"), dict(icons=[]), dict(title="Not the test"), dict(goal="Share"),
                       dict(history=[{"operation": "tap", "target": "Other input"}]),
                       dict(controls=[dict(req["controls"][0], label="Personal")]),
                       dict(controls=[dict(req["controls"][0], note="extra")])):
            with self.assertRaises(ValueError):
                planner.body_for(dict(req, **update), spoken=True)

    @patch("planner.live_key", side_effect=AssertionError)
    def test_cannot_run_paid_voice_without_both_turns_and_six_call_cap(self, key):
        for calls, pair in ((6, False), (7, True)):
            with self.assertRaises(ValueError):
                planner.serve(live=True, max_calls=calls, paired=pair, spoken=True, keychain=True)
        key.assert_not_called()

    @patch("planner.shell", return_value="2026-12-31")
    def test_spoken_date_uses_android_calendar_and_stops_at_rollover(self, device):
        req = dict(self.req, mode="Voice OpenAI", kind="tomorrow", title="Airhand test",
                   goal="Set the exact existing task due tomorrow (2027-01-01). Preserve its title.",
                   controls=[dict(index=0, label="Airhand test", scrollable=False, clickable=True,
                                  editable=False, checked=False)])
        planner.validate_spoken(req)
        device.assert_called_once_with("date", "+%Y-%m-%d")
        device.return_value = "2027-01-01"
        with self.assertRaises(ValueError):
            planner.validate_spoken(req)

    @patch("planner.live_key", side_effect=AssertionError)
    def test_only_reviewed_models_and_capped_reasoning(self, key):
        self.assertEqual(json.loads(planner.body_for(self.req))["model"], "gpt-6.2-sol")
        self.assertNotIn("reasoning", json.loads(planner.body_for(self.req, BASELINE)))
        for model in ("gpt-6.1-terra", "gpt-6.2-sol", "gpt-6.3-astra"):
            body = json.loads(planner.body_for(self.req, model))
            self.assertEqual(body["model"], model)
            self.assertEqual(body["reasoning"], {"effort": "low"})
            self.assertEqual(body["max_output_tokens"], 768)
            with self.assertRaises(ValueError):
                planner.body_for(dict(self.req, title="年" * 1400), model)
        with self.assertRaisesRegex(ValueError, "pricing"):
            planner.serve(live=True, model="unknown")
        key.assert_not_called()

    @patch("http.client.HTTPSConnection", side_effect=AssertionError)
    def test_replay_offline(self, unused):
        self.assertEqual(planner.decode(planner.replay(self.req)), {"operation": "tap", "value": "", "index": 1})

    @patch("planner.check_device")
    @patch("planner.paused", return_value=False)
    @patch("planner.write_cache")
    def test_slow_response_does_not_consume_time_between_ui_steps(self, writes, *unused):
        import uuid
        first = dict(self.req, mode="Replay", id=str(uuid.uuid4()), session=str(uuid.uuid4()))
        second = dict(first, id=str(uuid.uuid4()), controls=[dict(index=0, label="", editable=True, clickable=True)])
        # Android unlinks the first request while navigating. There is no request for one poll.
        requests = [{}, first, first, {}, second, second, {}]
        clock = [0.0]
        original = planner.replay

        def delayed(request):
            clock[0] += 4
            return original(request)

        def advance(seconds):
            clock[0] += seconds

        with patch("planner.time.monotonic", side_effect=lambda: clock[0]), \
                patch("planner.time.sleep", side_effect=advance), patch("planner.replay", side_effect=delayed), \
                patch("planner.read_request", side_effect=lambda: requests.pop(0) if requests else {}):
            self.assertEqual(planner.serve(max_calls=2), 2)
        replies = [json.loads(c.args[1])["operation"] for c in writes.call_args_list if c.args[0] == "reply.json"]
        self.assertEqual(replies, ["tap", "type"])

    @patch("planner.subprocess.run")
    def test_read_unlinked_request_without_hiding_adb_errors(self, run):
        run.return_value = subprocess.CompletedProcess([], 1, "", "cat: cache/plan.json: No such file or directory\n")
        self.assertEqual(planner.read_request(), {})
        run.return_value = subprocess.CompletedProcess([], 0, json.dumps(self.req), "")
        self.assertEqual(planner.read_request(), self.req)
        run.return_value = subprocess.CompletedProcess([], 1, "", "permission denied")
        with self.assertRaises(subprocess.CalledProcessError):
            planner.read_request()

    @patch("planner.subprocess.run")
    def test_invalid_cache_name_or_cancel_session_never_reaches_adb(self, run):
        with self.assertRaises(ValueError):
            planner.read_cache("../private")
        with self.assertRaises(ValueError):
            planner.write_cache("cancel-session", "*")
        with self.assertRaises(ValueError):
            planner.write_cache("other", "data")
        run.assert_not_called()

    @patch("planner.write_cache")
    def test_cancel_binds_once_and_never_targets_a_later_session(self, write):
        import uuid
        first = str(uuid.uuid4())
        channel = planner.Cancellation()
        channel.cancel()
        write.assert_not_called()
        channel.bind(first)
        channel.cancel()
        channel.bind(first)
        with self.assertRaises(ValueError):
            channel.bind(str(uuid.uuid4()))
        write.assert_called_once_with("cancel-session", first)

    @patch("planner.check_device")
    @patch("planner.time.sleep")
    @patch("planner.paused", return_value=False)
    @patch("planner.write_cache")
    def test_late_response_after_stop_is_dropped(self, write, *unused):
        import uuid
        request = dict(self.req, session=str(uuid.uuid4()), id=str(uuid.uuid4()), mode="Replay")
        channel = planner.Cancellation()
        response = planner.replay(request)
        def reply(_):
            self.assertTrue(channel.bound.is_set())
            channel.cancel()
            return response
        with patch("planner.read_request", side_effect=[{}, request]), patch("planner.replay", side_effect=reply):
            self.assertEqual(1, planner.serve(cancellation=channel))
        write.assert_any_call("cancel-session", request["session"])
        self.assertNotIn("reply.json", [call.args[0] for call in write.call_args_list])

    def test_refusal_or_partial(self):
        response = planner.replay(self.req)
        response["output"][0]["content"][0]["type"] = "refusal"
        with self.assertRaises(ValueError):
            planner.decode(response)
        with self.assertRaises(ValueError):
            planner.decode({"status": "incomplete"})

    def test_invalid_action(self):
        response = planner.replay(self.req)
        for action in ({"operation": "tap", "index": True, "value": ""},
                       {"operation": "send", "index": 1, "value": ""},
                       {"operation": "scroll", "index": 1, "value": "", "message": "x"}):
            response["output"][0]["content"][0]["text"] = json.dumps(action)
            with self.assertRaises(ValueError):
                planner.decode(response)

    @patch("planner.check_device")
    def test_call_limit(self, unused):
        for value in [0, 9]:
            with self.assertRaises(ValueError):
                planner.serve(max_calls=value)

    @patch("planner.check_device")
    @patch("planner.time.sleep")
    @patch("planner.write_cache")
    @patch("planner.read_request", side_effect=[{}])
    def test_finished_instrumentation_closes_bridge_even_before_first_request(self, reads, writes, *unused):
        import threading
        finished = threading.Event()
        finished.set()
        self.assertEqual(planner.serve(finished=finished), 0)
        reads.assert_called_once()
        self.assertEqual(writes.call_args.args, ("planner-mode", ""))

    @patch("planner.check_device")
    @patch("planner.time.sleep")
    @patch.dict("planner.os.environ", {"OPENAI_API_KEY": "synthetic-fixture"})
    @patch("planner.http.client.HTTPSConnection", side_effect=AssertionError)
    def test_paid_flow_with_local_mock(self, connection, sleep, check_device):
        from pathlib import Path
        import tempfile
        import uuid
        request = dict(self.req, session=str(uuid.uuid4()), id=str(uuid.uuid4()), mode="OpenAI")
        second = dict(request, id=str(uuid.uuid4()))
        # Skip the paused observation. One simulated response then a second attempt beyond the call cap.
        sequence = [{}, request, request, request, second, second]
        response = dict(planner.replay(request), usage={"input_tokens": 121, "output_tokens": 32})
        with tempfile.TemporaryDirectory() as directory:
            store = planner.Usage(Path(directory) / "ledger.sqlite")
            with patch("planner.paused", side_effect=[True, False, False]) as paused, \
                    patch("planner.read_request", side_effect=sequence), \
                    patch("planner.write_cache") as writes, \
                    patch("planner.openai", return_value=response) as provider, patch("planner.Usage", return_value=store):
                total = planner.serve(live=True, max_calls=1, model=BASELINE, limits=dict(task=3, day=3, month=3, total=3))
                self.assertEqual(total, 1)
                self.assertEqual(paused.call_count, 3)
                provider.assert_called_once()
                actions = [json.loads(c.args[1])["operation"] for c in writes.call_args_list if c.args[0] == "reply.json"]
                self.assertEqual(actions, ["tap", "stop"])
                replies = [json.loads(c.args[1]) for c in writes.call_args_list if c.args[0] == "reply.json"]
                self.assertEqual(replies[0]["usage"], dict(input=121, output=32, micros=100, model=BASELINE))
                self.assertEqual(replies[1]["reason"], "calls")
                self.assertNotIn("synthetic-fixture", str(replies))
                connection.assert_not_called()

    @patch.dict("planner.os.environ", {"OPENAI_API_KEY": "other-project"})
    @patch("planner.subprocess.run")
    def test_keychain_is_explicit_and_does_not_export_the_key(self, run):
        run.return_value.returncode = 0
        run.return_value.stdout = b"example-only\n"
        self.assertEqual(planner.live_key(True), "example-only")
        self.assertEqual(planner.live_key(), "other-project")
        run.assert_called_once()
        self.assertEqual(run.call_args.args[0], [
            "/usr/bin/security", "find-generic-password", "-a", "Airhand", "-s", "dev.airhand.openai", "-w"
        ])
        self.assertIs(run.call_args.kwargs["stdout"], planner.subprocess.PIPE)

    @patch.dict("planner.os.environ", {"OPENAI_API_KEY": "other-project"})
    @patch("planner.subprocess.run")
    def test_keychain_errors_never_use_another_projects_key(self, run):
        for code, data in ((44, b"example-only"), (0, b""), (0, b"sk-proj-" + 120*b"x"), (0, b"example-only\nheader"),
                           (0, b"example-only\xff")):
            run.return_value.returncode = code
            run.return_value.stdout = data
            with self.assertRaises(RuntimeError) as caught:
                planner.live_key(True)
            self.assertNotIn("example-only", str(caught.exception))

    @patch("planner.check_device")
    @patch("planner.read_request", return_value={})
    @patch("planner.write_cache")
    @patch("planner.live_key", side_effect=AssertionError)
    def test_replay_and_missing_limits_skip_credentials(self, load_key, writes, reads, device):
        self.assertEqual(planner.serve(timeout=0), 0)
        with self.assertRaises(ValueError):
            planner.serve(live=True, keychain=True, limits={"task": 1, "day": 1, "month": 1})
        load_key.assert_not_called()
