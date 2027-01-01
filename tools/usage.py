"""Conservative local estimates in millionths of a US dollar. No user content."""
import datetime
from dataclasses import dataclass
import json
from pathlib import Path
import sqlite3

PERIODS = ("task", "day", "month", "total")
MICROS_PER_CENT = 10_000
BASELINE = "gpt-4.1-mini-2025-04-14"
DEFAULT_PLANNER = "gpt-6.2-sol"


@dataclass(frozen=True)
class Profile:
    # USD cents per million short-context tokens, standard service tier.
    input_rate: int
    output_rate: int
    write_rate: int
    max_bytes: int
    max_output: int
    reserve_cents: int
    effort: str = ""

    def estimate(self, inputs, outputs, writes=0):
        if type(writes) is not int or not 0 <= writes <= inputs:
            raise ValueError("Invalid cache write count")
        # Count reads at full price. Include the default 30-minute write rate.
        total = (inputs - writes) * self.input_rate + writes * self.write_rate + outputs * self.output_rate
        return (total + 99) // 100


# No hosted tools. Reserve for the whole UTF-8 body, protocol
# overhead and the output cap (including any reasoning) before each request.
PROFILES = {
    BASELINE: Profile(40, 160, 40, 10000, 200, 1),
    "gpt-6.1-terra": Profile(100, 500, 125, 4000, 768, 2, "low"),
    "gpt-6.2-sol": Profile(200, 1000, 250, 4000, 768, 4, "low"),
    "gpt-6.3-astra": Profile(800, 4000, 1000, 4000, 768, 10, "low"),
}
# Cached input, US cents per million, standard tier. The phone settles tiered calls at these real prices.
CACHED_RATES = {"gpt-6.2-sol": 10, "gpt-6.3-astra": 40}


def real_range(model, inputs, outputs):
    """The least and most a call with these counts can cost at the standard tier: all input cached, or all written."""
    p = PROFILES[model]
    return ((inputs * CACHED_RATES[model] + outputs * p.output_rate + 99) // 100,
            (inputs * p.write_rate + outputs * p.output_rate + 99) // 100)


# Same low-detail screenshot and UTF-8 envelope as AgentBudget on the phone.
AGENT_HOLDS = {"gpt-6.2-sol": 100_000, "gpt-6.3-astra": 400_000}  # TrialMeter.holdCents in the lab's test code
# OpenAI service tiers as a multiple of the standard price, checked December 16, 2026.
# The lab's TrialMeter and the app's Prices have the same numbers. Ultrafast falls back to fast, then default.
TIERS = {"default": 1, "fast": 2, "ultrafast": 3}
TIER_ORDER = ("ultrafast", "fast", "default")
ULTRAFAST_OFFER_ENDS = datetime.date(2027, 2, 28)  # then 6 times the standard price


def tier_times(tier, today=None):
    if tier not in TIERS:
        raise ValueError("Unpriced tier")
    if tier == "ultrafast" and (today or datetime.date.today()) > ULTRAFAST_OFFER_ENDS:
        return 6
    return TIERS[tier]


def tier_chain(tier, today=None):
    """Price multiples of a tier and every cheaper tier it can fall back to, most expensive first."""
    return [tier_times(t, today) for t in TIER_ORDER[TIER_ORDER.index(tier):]]
RESERVE = PROFILES[BASELINE].reserve_cents * MICROS_PER_CENT
# Prices in millionths of a dollar per minute. Only short, synthetic
# emulator utterances use this route. The text planner cannot select it.
TRANSCRIBE = "gpt-transcribe"
LIVE = "gpt-live-1.1"
AUDIO_RATES = {TRANSCRIBE: 4500, LIVE: 50000}
AUDIO_RESERVES = {TRANSCRIBE: MICROS_PER_CENT, LIVE: 10 * MICROS_PER_CENT}
DEFAULT_PATH = Path(__file__).resolve().parents[1] / ".local" / "usage.sqlite3"


BUDGET_PATH = DEFAULT_PATH.with_name("approved-cents.json")
# Spending at Anthropic has limits of its own. Neither provider may spend the other's budget.
ANTHROPIC_BUDGET_PATH = DEFAULT_PATH.with_name("approved-cents-anthropic.json")
PROVIDERS = ("openai", "anthropic")
# Ledger rows that belong to Anthropic: Claude evaluator calls and compare_engines' Anthropic engines.
ANTHROPIC_ROWS = "(model LIKE 'claude-%' OR model LIKE 'engine:anthropic-%')"


def provider_of(model):
    """Whose budget a ledger row spends. Everything that is not Anthropic stays on the original OpenAI budget."""
    return "anthropic" if model.startswith(("claude-", "engine:anthropic-")) else "openai"


class ProviderLimits(dict):
    """Approved whole cents per period, for one provider's calls only."""

    def __init__(self, data, provider):
        if provider not in PROVIDERS:
            raise ValueError("Unknown provider")
        super().__init__(data)
        self.provider = provider


def approved_limits(path=BUDGET_PATH, provider="openai"):
    data = json.loads(path.read_text())
    if not isinstance(data, dict) or set(data) != set(PERIODS) or any(
        type(amount) is not int or amount < 1 for amount in data.values()
    ):
        raise ValueError("Invalid local limits. Enter positive whole cents for each period.")
    return ProviderLimits(data, provider)


# Claude prices in thousandths of a US dollar per million tokens: base input, 5-minute cache write, cache read and
# output. Read from https://platform.claude.com/docs/en/about-claude/pricing on December 17, 2026. The 5.6 models cost the same;
# as ClaudeProfile in ClaudeLine.kt.
@dataclass(frozen=True)
class ClaudePrice:
    input_rate: int
    write_rate: int
    read_rate: int
    output_rate: int

    def cost(self, fresh, written, read, outputs):
        """Millionths of a US dollar, rounded up. Anthropic counts uncached, written and read input separately."""
        total = (fresh * self.input_rate + written * self.write_rate + read * self.read_rate +
                 outputs * self.output_rate)
        return (total + 999) // 1000

    def bound(self, inputs, outputs):
        """The most a call can cost: all input written to the cache, and every output token used."""
        return self.cost(0, inputs, 0, outputs)


CLAUDE = {
    "claude-opus-5-5": ClaudePrice(4_000, 5_000, 200, 20_000),
    "claude-sonnet-5-5": ClaudePrice(2_000, 2_500, 100, 10_000),
    "claude-opus-5-6": ClaudePrice(4_000, 5_000, 200, 20_000),
    "claude-sonnet-5-6": ClaudePrice(2_000, 2_500, 100, 10_000),
}
# OpenAI's Decisions API in the same unit, from https://developers.openai.com/api/docs/guides/decisions on December 25, 2026:
# input, cache write and cache read cost what they cost for the model elsewhere, and output is free. Google's, which has no cache, from
# https://ai.google.dev/gemini-api/docs/pricing on December 26, 2026. As QuickModel.kt.
DECISIONS = {"gpt-6-luna": ClaudePrice(100, 125, 10, 0), "gemini-decision-2": ClaudePrice(100, 100, 100, 0)}
# Largest Claude evaluator call in tokens, including a lab screenshot and adaptive thinking at low effort.
CLAUDE_MAX_INPUT = 16_000
CLAUDE_MAX_OUTPUT = 2_048
CLAUDE_HOLDS = {model: price.bound(CLAUDE_MAX_INPUT, CLAUDE_MAX_OUTPUT) for model, price in CLAUDE.items()}


class LimitReached(Exception):
    pass


class Usage:
    def __init__(self, path=DEFAULT_PATH):
        path.parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(path, timeout=3)
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            self.db.execute("""CREATE TABLE IF NOT EXISTS calls (
                id TEXT PRIMARY KEY, task TEXT NOT NULL, day TEXT NOT NULL,
                amount INTEGER NOT NULL, input_count INTEGER, output_count INTEGER,
                model TEXT NOT NULL, audio_seconds INTEGER
            )""")
            # Before model selection every row used the same dated mini model.
            columns = {row[1] for row in self.db.execute("PRAGMA table_info(calls)")}
            if "model" not in columns:
                self.db.execute(f"ALTER TABLE calls ADD COLUMN model TEXT NOT NULL DEFAULT '{BASELINE}'")
            if "audio_seconds" not in columns:
                self.db.execute("ALTER TABLE calls ADD COLUMN audio_seconds INTEGER")

    def totals(self, task, day, provider=None):
        """All rows, or only one provider's rows when its own budget is checked."""
        where = "" if provider is None else " WHERE " + ("" if provider == "anthropic" else "NOT ") + ANTHROPIC_ROWS
        result = self.db.execute("""SELECT
            COALESCE(SUM(CASE WHEN task=? THEN amount ELSE 0 END),0),
            COALESCE(SUM(CASE WHEN day=? THEN amount ELSE 0 END),0),
            COALESCE(SUM(CASE WHEN substr(day,1,7)=? THEN amount ELSE 0 END),0),
            COALESCE(SUM(amount),0)
            FROM calls""" + where, (task, day, day[:7])).fetchone()
        return dict(zip(PERIODS, result))

    def reserve(self, identity, task, limits, now=None, model=BASELINE, icons=False, *, agent=False, tier=None):
        reservation = (AUDIO_RESERVES[model] if model in AUDIO_RESERVES
                       else PROFILES[model].reserve_cents * MICROS_PER_CENT)
        if agent:
            if icons or model not in ("gpt-6.2-sol", "gpt-6.3-astra"):
                raise ValueError("Unpriced agent model")
            reservation = AGENT_HOLDS[model] * (tier_times(tier) if tier else 1)
        elif tier:
            raise ValueError("Tiers apply to agent calls only")
        if icons:
            if model != "gpt-6.1-terra":
                raise ValueError("Unpriced visual model")
            # Additional headroom for two low-detail 64 x 64 images on the first turn.
            reservation += 4 * MICROS_PER_CENT
        self._reserve(identity, task, limits, reservation, model, now)

    def reserve_engine(self, identity, task, limits, engine, reservation):
        """One call to a model priced by compare_engines. The caller computes the settled estimate."""
        if not engine.startswith("engine:") or type(reservation) is not int or reservation < 0:
            raise ValueError("Unpriced engine")
        self._reserve(identity, task, limits, reservation, engine, None)

    def settle_engine(self, identity, inputs, outputs, amount):
        if any(type(n) is not int or n < 0 for n in (inputs, outputs, amount)) or not inputs:
            raise ValueError("Invalid engine usage")
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            row = self.db.execute("""SELECT amount FROM calls WHERE id=? AND input_count IS NULL
                AND model LIKE 'engine:%'""", (identity,)).fetchone()
            if row is None:
                raise ValueError("Missing or previously settled reservation")
            self.db.execute("UPDATE calls SET amount=?, input_count=?, output_count=? WHERE id=?",
                            (amount, inputs, outputs, identity))
        if amount > row[0]:
            raise LimitReached("Price estimate exceeded reservation")

    def reserve_claude(self, identity, task, limits, model, now=None):
        """One Claude evaluator call, held at its largest possible cost against the Anthropic budget."""
        if model not in CLAUDE:
            raise ValueError("Unpriced Claude model")
        self._reserve(identity, task, limits, CLAUDE_HOLDS[model], model, now)

    def settle_claude(self, identity, usage):
        """Settle from Anthropic's own usage counts. Returns the estimate in millionths of a US dollar."""
        counts = [usage.get(k) or 0 for k in ("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens")]
        outputs = usage.get("output_tokens")
        if any(type(n) is not int or n < 0 for n in counts + [outputs]) or not sum(counts):
            raise ValueError("Invalid token counts")
        if sum(counts) > CLAUDE_MAX_INPUT or outputs > CLAUDE_MAX_OUTPUT:
            raise ValueError("Implausible usage")
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            row = self.db.execute("SELECT model, amount FROM calls WHERE id=? AND input_count IS NULL",
                                  (identity,)).fetchone()
            if row is None or row[0] not in CLAUDE:
                raise ValueError("Missing or previously settled reservation")
            model, reservation = row
            estimated = CLAUDE[model].cost(*counts, outputs)
            self.db.execute("UPDATE calls SET amount=?, input_count=?, output_count=? WHERE id=?",
                            (estimated, sum(counts), outputs, identity))
        if estimated > reservation:
            raise LimitReached("Price estimate exceeded reservation")
        return estimated

    def _reserve(self, identity, task, limits, reservation, model, now):
        # A plain dict is the original OpenAI budget. Each provider's calls count only against its own limits.
        provider = provider_of(model)
        if getattr(limits, "provider", "openai") != provider:
            raise ValueError("These limits belong to another provider")
        day = (now or datetime.date.today()).isoformat()
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            amounts = self.totals(task, day, provider)
            for period, spent in amounts.items():
                cents = limits.get(period)
                if type(cents) is not int or cents <= 0:
                    raise ValueError("Supply positive whole cents for each period")
                ceiling = cents * MICROS_PER_CENT
                if spent + reservation > ceiling:
                    raise LimitReached(period)
                if (spent + reservation) * 5 >= ceiling * 4:
                    print(f"Warning: {period} usage including this reservation reaches 80% of its limit.")
            self.db.execute("INSERT INTO calls (id,task,day,amount,model) VALUES (?,?,?,?,?)",
                            (identity, task, day, reservation, model))

    def settle(self, identity, usage, tier=None):
        """Settle at the tier that served the call. None is the standard price."""
        counts = usage["input_tokens"], usage["output_tokens"]
        if any(type(n) is not int or n < 0 for n in counts) or not counts[0]:
            raise ValueError("Invalid token counts")
        writes = usage.get("input_tokens_details", {}).get("cache_write_tokens", 0)
        return self._settle(identity, counts, writes, None, tier_times(tier) if tier else 1)

    def settle_audio(self, identity, seconds):
        if type(seconds) is not int or seconds <= 0:
            raise ValueError("Invalid audio duration")
        return self._settle(identity, (0, 0), 0, seconds)

    def _settle(self, identity, counts, writes, seconds, times=1):
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            row = self.db.execute("SELECT model, amount FROM calls WHERE id=? AND input_count IS NULL",
                                  (identity,)).fetchone()
            if row is None:
                raise ValueError("Missing or previously settled reservation")
            model, reservation = row
            if (seconds is None) != (model in PROFILES):
                raise ValueError("Usage type does not match reservation")
            if seconds is None:
                estimated = PROFILES[model].estimate(*counts, writes) * times
            else:
                estimated = (AUDIO_RATES[model] * seconds + 59) // 60
            self.db.execute("""UPDATE calls SET amount=?, input_count=?, output_count=?, audio_seconds=?
                WHERE id=?""", (estimated, *counts, seconds, identity))
        if estimated > reservation:
            raise LimitReached("Price estimate exceeded reservation")
        return estimated

    def summary(self):
        today = datetime.date.today().isoformat()
        totals = self.totals("", today)
        count, uncertain, tokens_in, tokens_out = self.db.execute(
            """SELECT count(*), count(*)-count(input_count), coalesce(sum(input_count),0),
               coalesce(sum(output_count),0) FROM calls WHERE day=?""", (today,)).fetchone()
        print(f"{today} local time · {count} attempts · {uncertain} unresolved reservations")
        print(f"Today’s reported tokens · {tokens_in} input · {tokens_out} output")
        for model, calls, amount, seconds in self.db.execute("""SELECT model, count(*), sum(amount),
                sum(audio_seconds) FROM calls
                WHERE day=? AND input_count IS NOT NULL GROUP BY model ORDER BY model""", (today,)):
            duration = f" · {seconds}s audio" if seconds else ""
            print(f"{model} · {calls} settled calls today{duration} · estimated USD {amount/1e6:.6f}")
        print("Estimated USD including reservations · " + " · ".join(
            f"{p} {totals[p]/1e6:.6f}" for p in PERIODS if p != "task"
        ))
        for provider in PROVIDERS:
            own = self.totals("", today, provider)
            print(f"{provider} budget · " + " · ".join(f"{p} {own[p]/1e6:.6f}" for p in PERIODS if p != "task"))
