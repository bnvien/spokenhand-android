import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import evaluate_goals as goals


class SharedTest(unittest.TestCase):
    def test_missing_ledger_cannot_create_a_fresh_budget(self):
        with tempfile.TemporaryDirectory() as tmp:
            with patch.object(goals.subprocess, "check_output", return_value=str(Path(tmp) / ".git")):
                with self.assertRaises(ValueError):
                    goals.shared_budget()
                self.assertFalse((Path(tmp) / ".local").exists())

    def test_unreviewed_input_is_refused(self):
        with self.assertRaises(ValueError):
            goals.reviewed(Path(__file__), "invalid")

    def test_selection_is_unique(self):
        sol, astra = goals.MODELS
        batch = [SimpleNamespace(index=i, split="dev", model=m) for i in range(1, 121) for m in goals.MODELS]
        selected = goals.select(batch, sol, "18-20,18,51")
        self.assertEqual([t.index for t in selected], [18, 19, 20, 51])
        self.assertTrue(all(t.model == sol for t in selected))
        self.assertEqual(goals.select(batch, cases="dev"), batch)
        self.assertEqual(17, len(goals.select(batch, astra, "18,25-40")))
        for bad in ("0", "121", "-1", "3-2", "1,3,", "held-out", "1-99999999999"):
            with self.assertRaises(ValueError):
                goals.select(batch, cases=bad)


class TransportTest(unittest.TestCase):
    @patch.object(goals.http.client, "HTTPSConnection")
    def test_timeout_and_no_retries(self, connection):
        client = connection.return_value
        client.getresponse.return_value.status = 503
        with self.assertRaises(goals.planner.ProviderError):
            goals.request_goal(b"{}", "synthetic")
        connection.assert_called_once_with("api.openai.com", timeout=18)
        self.assertEqual(client.request.call_count, 1)
        client.close.assert_called_once()
