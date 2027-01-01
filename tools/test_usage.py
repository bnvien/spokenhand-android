import datetime
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from usage import AGENT_HOLDS, MICROS_PER_CENT, BASELINE, PROFILES, Usage, LimitReached, RESERVE, approved_limits


class LedgerTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.file = Path(directory.name) / "ledger.sqlite"
        self.usage = Usage(self.file)
        self.addCleanup(self.usage.db.close)
        self.date = datetime.date(2026, 12, 16)
        self.limits = dict(task=2, day=3, month=4, total=5)

    def reserve(self, number, task="first", day=None):
        self.usage.reserve(str(number), task, self.limits, day or self.date)

    def test_failed_calls_keep_reservation_and_limit_persists(self):
        self.reserve(1)
        self.reserve(2)
        second = Usage(self.file)
        self.addCleanup(second.db.close)
        with self.assertRaisesRegex(LimitReached, "task"):
            second.reserve("3", "first", self.limits, self.date)
        self.assertEqual(second.totals("first", self.date.isoformat())["task"], 2 * RESERVE)

    def test_legacy_ledger_retains_charges_and_outstanding_reservations(self):
        old = self.file.with_name("old.sqlite")
        connection = sqlite3.connect(old)
        with connection:
            connection.execute("""CREATE TABLE calls (id TEXT PRIMARY KEY, task TEXT NOT NULL,
                day TEXT NOT NULL, amount INTEGER NOT NULL, input_count INTEGER, output_count INTEGER)""")
            connection.execute("INSERT INTO calls VALUES ('a','first','2026-12-16',10000,NULL,NULL)")
            connection.execute("INSERT INTO calls VALUES ('b','first','2026-12-16',533,1153,44)")
        connection.close()
        ledger = Usage(old)
        self.addCleanup(ledger.db.close)
        self.assertEqual(ledger.totals("first", self.date.isoformat())["total"], 10533)
        self.assertEqual(ledger.settle("a", {"input_tokens": 1000, "output_tokens": 100}), 560)
        self.assertEqual(ledger.totals("first", self.date.isoformat())["total"], 1093)

    def test_model_pricing_and_cache_writes(self):
        rates = {BASELINE: 560, "gpt-6.1-terra": 1550, "gpt-6.2-sol": 3100, "gpt-6.3-astra": 12400}
        for model, expected in rates.items():
            profile = PROFILES[model]
            upper = profile.max_bytes + 1024
            self.assertLess(profile.estimate(upper, profile.max_output, upper),
                            profile.reserve_cents * MICROS_PER_CENT)
            self.usage.reserve(model, "first", dict.fromkeys(self.limits, 30), self.date, model=model)
            self.assertEqual(self.usage.settle(model, dict(input_tokens=1000, output_tokens=100,
                input_tokens_details=dict(cache_write_tokens=200, cached_tokens=500))), expected)

    def test_budget_uses_model_before_send_and_rejects_invalid_cache_writes(self):
        with self.assertRaisesRegex(LimitReached, "task"):
            self.usage.reserve("a", "first", self.limits, self.date, model="gpt-6.3-astra")
        self.assertEqual(self.usage.totals("first", self.date.isoformat())["total"], 0)
        self.usage.reserve("a", "first", self.limits, self.date, model="gpt-6.1-terra")
        with self.assertRaises(ValueError):
            self.usage.settle("a", dict(input_tokens=40, output_tokens=10,
                                       input_tokens_details=dict(cache_write_tokens=41)))
        self.assertEqual(self.usage.totals("first", self.date.isoformat())["total"], 20000)

    def test_agent_holds_include_image_and_reasoning_before_ledger_settlement(self):
        for model, hold in AGENT_HOLDS.items():
            profile = PROFILES[model]
            self.assertLess(profile.estimate(12800, 768, writes=12800), hold)
            limits = dict.fromkeys(self.limits, 50)
            with self.assertRaisesRegex(LimitReached, "task"):
                self.usage.reserve("blocked", model, dict(limits, task=hold // 10000 - 1),
                                   self.date, model=model, agent=True)
            self.usage.reserve(model, model, limits, self.date, model=model, agent=True)
            self.assertEqual(self.usage.totals(model, self.date.isoformat())["task"], hold)
            self.assertLess(self.usage.settle(model, dict(input_tokens=12800, output_tokens=768,
                input_tokens_details=dict(cache_write_tokens=12800))), hold)
        with self.assertRaises(ValueError):
            self.usage.reserve("unpriced", "other", self.limits, self.date, model=BASELINE, agent=True)

    def test_tiers_hold_and_settle_at_their_price(self):
        from usage import tier_chain, tier_times
        self.assertEqual([3, 2, 1], tier_chain("ultrafast", datetime.date(2027, 2, 28)))
        self.assertEqual([6, 2, 1], tier_chain("ultrafast", datetime.date(2027, 3, 1)))
        self.assertEqual([1], tier_chain("default"))
        with self.assertRaises(ValueError):
            tier_times("flex")
        limits = dict.fromkeys(self.limits, 50)
        self.usage.reserve("u", "tiered", limits, self.date, model="gpt-6.2-sol", agent=True, tier="ultrafast")
        hold = AGENT_HOLDS["gpt-6.2-sol"] * tier_times("ultrafast")
        self.assertEqual(hold, self.usage.totals("tiered", self.date.isoformat())["task"])
        usage = dict(input_tokens=12800, output_tokens=768, input_tokens_details=dict(cache_write_tokens=12800))
        cost = self.usage.settle("u", usage, tier="fast")
        self.assertEqual(PROFILES["gpt-6.2-sol"].estimate(12800, 768, 12800) * 2, cost)
        self.assertLess(PROFILES["gpt-6.2-sol"].estimate(12800, 768, 12800) * tier_times("ultrafast"), hold)
        with self.assertRaises(ValueError):
            self.usage.reserve("t", "tiered", limits, self.date, model=BASELINE, tier="fast")

    def test_period_rollover(self):
        self.reserve(1)
        self.reserve(2)
        self.reserve(3, "second")
        with self.assertRaisesRegex(LimitReached, "day"):
            self.reserve(4, "second")
        tomorrow = self.date + datetime.timedelta(days=1)
        self.reserve(4, "second", tomorrow)
        with self.assertRaisesRegex(LimitReached, "month"):
            self.reserve(5, "third", tomorrow)
        self.reserve(5, "third", datetime.date(2027, 1, 1))

    def test_settle_only_once(self):
        self.reserve(1)
        tokens = {"input_tokens": 1001, "output_tokens": 100}
        self.assertEqual(self.usage.settle("1", tokens), 561)
        with self.assertRaises(ValueError):
            self.usage.settle("1", tokens)
        with self.assertRaises(sqlite3.IntegrityError):
            self.reserve(1)

    def test_malformed_usage_cannot_release_a_reservation(self):
        self.reserve(1)
        with self.assertRaises(ValueError):
            self.usage.settle("1", {"input_tokens": -1, "output_tokens": 0})
        self.assertEqual(self.usage.totals("first", self.date.isoformat())["day"], RESERVE)

    def test_total_cap_survives_new_task_new_month_and_restart(self):
        limits = dict(task=2, day=3, month=4, total=1)
        self.usage.reserve("first", "first", limits, self.date)
        second = Usage(self.file)
        self.addCleanup(second.db.close)
        next_year = datetime.date(2027, 1, 1)
        with self.assertRaisesRegex(LimitReached, "total"):
            second.reserve("next", "another", limits, next_year)
        totals = second.totals("another", next_year.isoformat())
        self.assertEqual(totals, dict(task=0, day=0, month=0, total=RESERVE))

    def test_total_cap_includes_settled_and_unresolved_requests(self):
        limits = dict(task=10, day=10, month=10, total=2)
        self.usage.reserve("a", "first", limits, self.date)
        self.usage.settle("a", dict(input_tokens=1000, output_tokens=100))
        self.usage.reserve("b", "second", limits, self.date)
        self.assertEqual(self.usage.totals("", self.date.isoformat())["total"], RESERVE + 560)
        with self.assertRaisesRegex(LimitReached, "total"):
            self.usage.reserve("c", "third", limits, self.date)

    def test_local_limit_configuration_requires_explicit_whole_cents(self):
        config = self.file.with_suffix(".json")
        for data in ({}, dict(self.limits, day=True), dict(self.limits, total=0),
                     dict(self.limits, task=0.5), dict(self.limits, extra=5)):
            config.write_text(json.dumps(data))
            with self.assertRaises(ValueError):
                approved_limits(config)
        config.write_text(json.dumps(self.limits))
        self.assertEqual(approved_limits(config), self.limits)
