"""Compare Brain engines from any provider on the same recorded lab screens.

Offline unless --paid is explicit. Uses the reviewed cases, prompt, schema and scoring of
evaluate_agent.py unchanged. Only the request and reply format differs between providers.
Replies stream, so the report shows when the first whole step could be used and when the
reply ended, with accuracy and cost. No retries and no provider text.
"""
import argparse
from collections import defaultdict
from dataclasses import dataclass
import http.client
import json
import math
from pathlib import Path
import re
from select import select as select_sockets
import ssl
import statistics
import subprocess
import time
import uuid

import claude
import evaluate_agent
from evaluate_goals import compact, select, shared_budget
from usage import LimitReached, MICROS_PER_CENT

ROOT = Path(__file__).resolve().parents[1]
MAX_INPUT = 12_800
TIMEOUT = 25
# One entry per provider adapter. Anthropic and OpenAI for now; see docs/engines.md.
HOSTS = {"openai": "api.openai.com", "anthropic": "api.anthropic.com"}
PATHS = {"openai": "/v1/responses", "anthropic": "/v1/messages"}


@dataclass(frozen=True)
class Engine:
    provider: str
    model: str
    effort: str
    max_output: int
    # Thousandths of a US dollar per million tokens: input at the cache-write price, cached input, output.
    write: int
    read: int
    output: int
    cents: int
    thinks: bool = True
    # The provider's own screen-control tool instead of our schema. Scored on the target only.
    native: bool = False

    @property
    def hold(self):
        return self.cents * MICROS_PER_CENT

    def cost(self, tokens):
        fresh = tokens["input"] - tokens["read"]
        return (fresh * self.write + tokens["read"] * self.read + tokens["output"] * self.output + 999) // 1000


# Candidates and their prices. OpenAiProfile and ClaudeProfile on the phone hold the ones the app uses; a test compares those.
ENGINES = {
    "openai-sol-low": Engine("openai", "gpt-6.2-sol", "low", 768, 2500, 2500, 10_000, 4),
    "openai-astra-low": Engine("openai", "gpt-6.3-astra", "low", 768, 10_000, 10_000, 40_000, 16),
    "anthropic-haiku": Engine("anthropic", "claude-haiku-5-5", "low", 768, 125, 10, 500, 1, thinks=False),
    "anthropic-haiku-thinking": Engine("anthropic", "claude-haiku-5-5", "low", 2048, 125, 10, 500, 1),
    "anthropic-opus-low": Engine("anthropic", "claude-opus-5-6", "low", 2048, 5000, 200, 20_000, 23),
    "anthropic-opus-medium": Engine("anthropic", "claude-opus-5-6", "medium", 3072, 5000, 200, 20_000, 25),
    "anthropic-sonnet-low": Engine("anthropic", "claude-sonnet-5-6", "low", 2048, 2500, 100, 10_000, 12),
    "anthropic-haiku-native": Engine("anthropic", "claude-haiku-5-5", "low", 2048, 125, 10, 500, 1, native=True),
}
DEFAULT = ("openai-sol-low", "anthropic-haiku", "anthropic-haiku-thinking", "anthropic-opus-low", "anthropic-sonnet-low")


@dataclass(frozen=True)
class Case:
    """One reviewed trial, taken apart so that another provider can receive the same content."""
    trial: evaluate_agent.Trial  # Keep the original copy evidence for grading.
    instructions: str
    schema: dict
    text: str
    image: str  # base64 JPEG, or empty

    @property
    def split(self):
        return self.trial.split

    @property
    def index(self):
        return self.trial.index

    @property
    def model(self):  # for evaluate_goals.select
        return self.trial.model


class ProviderError(Exception):
    def __init__(self, status, code=""):
        self.status, self.code = status, code


def load_cases():
    """Reviewed inputs only. evaluate_agent checks every file against its hash."""
    cases = []
    for trial in evaluate_agent.trials():
        if trial.model != "gpt-6.2-sol" or trial.effort != "low" or (trial.split == "brain") != trial.image:
            continue
        body = json.loads(trial.body)
        parts = body["input"][0]["content"]
        picture = parts[1]["image_url"].removeprefix("data:image/jpeg;base64,") if trial.image else ""
        case = Case(trial, body["instructions"], body["text"]["format"]["schema"], parts[0]["text"], picture)
        cases.append(case)
    return cases


simpler = claude.simpler


def request(engine, case):
    if engine.native:
        return native_request(engine, case)
    schema, image = simpler(case.schema), case.image
    if engine.provider == "openai":
        return json.loads(case.trial.body) | {"model": engine.model, "reasoning": {"effort": engine.effort}}
    if engine.provider == "anthropic":
        content = [{"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": image}}] if image else []
        return {"model": engine.model, "max_tokens": engine.max_output,
                "thinking": {"type": "adaptive" if engine.thinks else "disabled"},
                "output_config": {"effort": engine.effort, "format": {"type": "json_schema", "schema": schema}},
                "system": [{"type": "text", "text": case.instructions, "cache_control": {"type": "ephemeral"}}],
                "messages": [{"role": "user", "content": content + [{"type": "text", "text": case.text}]}]}
    raise ValueError("No adapter for " + engine.provider)


def native_request(engine, case):
    data = json.loads(case.text)
    goal = ("You operate an Android phone. The current screen is attached. Make exactly one tool call with the "
            "next step for this request: " + data["goal"])
    if engine.provider == "anthropic":
        unused = ("screenshot", "zoom", "mouse_move", "right_click", "middle_click", "cursor_position")
        return {"model": engine.model, "max_tokens": engine.max_output, "thinking": {"type": "adaptive"},
                "output_config": {"effort": engine.effort},
                "tools": [{"type": "computer_toolset_20260801", "configs": {name: {"enabled": False} for name in unused}}],
                "messages": [{"role": "user", "content": [
                    {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": case.image}},
                    {"type": "text", "text": goal}]}]}
    raise ValueError("No screen-control tool for " + engine.provider)


def whole(value):
    if type(value) is not int or value < 0:
        raise ValueError("Invalid token count")
    return value


def tokens(engine, response):
    usage = response["usage"]
    read = 0
    if engine.provider == "anthropic":
        read = whole(usage.get("cache_read_input_tokens") or 0)
        count = whole(usage["input_tokens"]) + whole(usage.get("cache_creation_input_tokens") or 0) + read
        output = whole(usage["output_tokens"])
    else:
        count, output = whole(usage["input_tokens"]), whole(usage["output_tokens"])
    if not 0 < count <= MAX_INPUT or output > engine.max_output:
        raise ValueError("Implausible usage")
    return {"input": count, "read": read, "output": output}


def answer(engine, case, response):
    """The decoded answer, or None. Scoring treats None as a miss."""
    try:
        if engine.native:
            return native_answer(engine, case, response)
        if engine.provider == "anthropic":
            if response["stop_reason"] != "end_turn":
                return None
            texts = [part["text"] for part in response["content"] if part["type"] == "text"]
        else:
            if response["status"] != "completed":
                return None
            texts = [part["text"] for item in response["output"] if item["type"] == "message" for part in item["content"]]
        text, = texts
        result = json.loads(text)
        if case.split == "brain" and isinstance(result.get("notes"), str):
            result["notes"] = result["notes"][:1000]
        return result
    except (ValueError, KeyError, TypeError, AttributeError):
        return None


def pointed(case, x, y):
    """The smallest known control at a point in thousandths, as the gate chooses it."""
    items = [i for i in json.loads(case.text)["screen"]["items"]
             if (i.get("tap") or i.get("edit") or i.get("enabled") is False)
             and i["area"][0] <= x <= i["area"][2] and i["area"][1] <= y <= i["area"][3]]
    return min(items, key=lambda i: (i["area"][2] - i["area"][0]) * (i["area"][3] - i["area"][1]), default=None)


def target(op, value):
    return {"target": [op, value]}


def tap(case, x, y):
    item = pointed(case, x, y)
    return target("Tap", item["ref"] if item else None)


def jpeg_size(encoded):
    import base64
    data = base64.b64decode(encoded)
    at = 2
    while at + 9 < len(data) and data[at] == 0xFF:
        kind, size = data[at + 1], int.from_bytes(data[at + 2:at + 4], "big")
        if kind in (0xC0, 0xC1, 0xC2):
            return int.from_bytes(data[at + 7:at + 9], "big"), int.from_bytes(data[at + 5:at + 7], "big")
        at += 2 + size
    raise ValueError("Unknown image size")


def native_answer(engine, case, response):
    if engine.provider == "anthropic":
        call = next(part for part in response["content"] if part["type"] == "tool_use")
        if call["name"] != "left_click":
            return None
        width, height = jpeg_size(case.image)
        x, y = call["input"]["coordinate"]
        return tap(case, x * 1000 / width, y * 1000 / height)
    return None


def scored(engine, case, result):
    if result is None:
        return False
    if case.split == "brain" and "target" in result:
        # These formats carry no effect, note or proof, so only the place can be compared.
        return any(choice[:2] == result["target"] for choice in case.trial.expected)
    return evaluate_agent.grade(case.trial, result) != "wrong"


def suits(engine, case):
    if engine.native:
        return any(choice[0] in ("Tap", "OpenApp") for choice in case.trial.expected)
    return True


def provider_key(provider):
    """Read inside this script only. Never an argument, environment value or child input."""
    result = subprocess.run(["/usr/bin/security", "find-generic-password", "-a", "Airhand", "-s",
                             "dev.airhand." + provider, "-w"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=30, check=False)
    value = result.stdout.decode("ascii", errors="replace").rstrip("\r\n")
    if result.returncode or not 30 <= len(value) <= 512 or any(not 33 <= ord(c) <= 126 for c in value):
        raise RuntimeError("Missing key")
    return value


def headers(provider, key):
    common = {"Content-Type": "application/json"}
    return common | {"openai": {"Authorization": f"Bearer {key}"},
                     "anthropic": {"x-api-key": key, "anthropic-version": "2026-10-21"}}[provider]


class Wire:
    """One open connection per provider, as on the phone. A failed request is never sent again."""

    def __init__(self):
        self.open = {}

    def send(self, provider, body, key, stream=False):
        """The whole reply and, for a stream, the seconds until its first usable step."""
        client = self.open.pop(provider, None)
        if client is None:
            client = http.client.HTTPSConnection(HOSTS[provider], timeout=TIMEOUT, context=ssl.create_default_context())
        try:
            start = time.monotonic()
            client.request("POST", PATHS[provider], body, headers(provider, key))
            response = client.getresponse()
            if response.status != 200:
                raise ProviderError(response.status, error_code(response.read(262_144)))
            if stream:
                events, size = Stream(provider, start), 0
                while line := response.readline(65_537):
                    while not line.endswith(b"\n") and len(line) < 1_000_000 and (more := response.readline(65_537)):
                        line += more
                    size += len(line)
                    if size > 4_000_000 or time.monotonic() - start > TIMEOUT:
                        raise ValueError("Oversized or slow stream")
                    events.line(line)
                result, first = events.reply(), events.first
            else:
                raw, first = response.read(262_145), None
                if len(raw) > 262_144:
                    raise ValueError("Oversized reply")
                result = json.loads(raw)
        except BaseException:
            client.close()
            raise
        self.open[provider] = client
        return result, first

    def warm(self, provider):
        """Connect before timing starts. Sends nothing. Replaces a connection the server has closed."""
        client = self.open.get(provider)
        if client is not None and (client.sock is None or select_sockets([client.sock], [], [], 0)[0]):
            client.close()
            del self.open[provider]
        if provider not in self.open:
            client = http.client.HTTPSConnection(HOSTS[provider], timeout=TIMEOUT, context=ssl.create_default_context())
            client.connect()
            self.open[provider] = client

    def close(self):
        for client in self.open.values():
            client.close()


class Stream:
    """Server-sent events, put back together into the shape of a whole reply. As EngineStream on the phone."""

    def __init__(self, provider, start):
        self.provider, self.start = provider, start
        self.text, self.usage, self.status, self.whole, self.done, self.first = "", {}, None, None, False, None

    def say(self, words):
        if isinstance(words, str) and words:
            self.text += words
            if self.first is None and first_step(self.text):
                self.first = time.monotonic() - self.start

    def line(self, raw):
        if not raw.startswith(b"data:"):
            return
        data = raw[5:].strip()
        if data == b"[DONE]":
            return
        event = json.loads(data)
        kind = event.get("type") or event.get("event_type") or ""
        if kind == "error" or event.get("error"):
            raise ProviderError(200, error_code(data))
        if self.provider == "openai":
            if kind == "response.output_text.delta":
                self.say(event["delta"])
            elif kind in ("response.completed", "response.incomplete", "response.failed"):
                self.whole, self.done = event["response"], True
        elif self.provider == "anthropic":
            if kind == "message_start":
                self.usage |= event["message"]["usage"]
            elif kind == "content_block_delta" and event["delta"]["type"] == "text_delta":
                self.say(event["delta"]["text"])
            elif kind == "message_delta":
                self.status = event["delta"]["stop_reason"]
                self.usage |= {k: v for k, v in event["usage"].items() if v is not None}
            elif kind == "message_stop":
                self.done = True

    def reply(self):
        if not self.done:
            raise ValueError("Stream ended early")
        part = {"type": "text", "text": self.text}
        return self.whole or {
            "anthropic": {"stop_reason": self.status, "content": [part], "usage": self.usage}}[self.provider]


def first_step(text):
    """True once the first object in "steps" is complete, or the whole answer when it has no steps."""
    begin = re.search(r'"steps"\s*:\s*\[\s*(?=\{)', text)
    at = begin.end() if begin else text.find("{")
    if at < 0 or not begin and '"verdict"' not in text:
        return False
    try:
        json.JSONDecoder().raw_decode(text, at)
        return True
    except ValueError:
        return False


def error_code(raw):
    """Only a short machine code such as invalid_request_error, never the message."""
    try:
        error = json.loads(raw)["error"]
        code = error.get("type") or error.get("status") or error.get("code")
    except (ValueError, KeyError, TypeError, AttributeError):
        return ""
    return code if isinstance(code, str) and re.fullmatch(r"[A-Za-z_]{1,40}", code) else ""


@dataclass
class Row:
    index: int
    correct: bool
    elapsed: float
    cost: int = 0
    inputs: int = 0
    outputs: int = 0
    held: int = 0
    first: float = 0.0


def evaluate(plan, cap):
    ledger, limits = shared_budget()
    budgets = {"openai": limits}
    if any(ENGINES[name].provider == "anthropic" for name, _ in plan):
        # Anthropic engines spend only within Anthropic's own limits.
        other, budgets["anthropic"] = shared_budget("anthropic")
        other.db.close()
    results, errors, total = defaultdict(list), defaultdict(int), 0
    run, wire = uuid.uuid4().hex, Wire()
    try:
        # Every needed key must exist before the first paid call.
        providers = sorted({ENGINES[name].provider for name, _ in plan})
        keys = {p: provider_key(p) for p in providers}
        for name, case in plan:
            engine = ENGINES[name]
            if errors[name] == 3:
                continue
            if total + engine.hold > cap:
                print(f"Stopped before the run limit of USD {cap/1e6:.2f}.")
                return 1
            data = request(engine, case)
            # The native tools answer with a call, not with steps that could be used early.
            stream = not engine.native
            if stream:
                data["stream"] = True
            body = compact(data).encode()
            identity = uuid.uuid4().hex
            reason, reply, held, first = "", None, 0, None
            start = time.monotonic()
            try:
                wire.warm(engine.provider)
                ledger.reserve_engine(identity, f"{run}-{case.split}-{case.index}",
                                      budgets["anthropic" if engine.provider == "anthropic" else "openai"],
                                      "engine:" + name, engine.hold)
                held = engine.hold
                start = time.monotonic()
                reply, first = wire.send(engine.provider, body, keys[engine.provider], stream)
            except (OSError, http.client.HTTPException, ProviderError, ValueError) as error:
                reason = f"HTTP {error.status} {error.code}".strip() if isinstance(error, ProviderError) else type(error).__name__
            elapsed = time.monotonic() - start
            result = None
            if reply is None:
                errors[name] += 1
                row = Row(case.index, False, elapsed, held=held)
            else:
                count = tokens(engine, reply)
                cost = engine.cost(count)
                ledger.settle_engine(identity, count["input"], count["output"], cost)
                result = answer(engine, case, reply)
                row = Row(case.index, scored(engine, case, result), elapsed, cost, count["input"], count["output"],
                          first=elapsed if first is None else first)
            total += row.cost + row.held
            results[case.split, name].append(row)
            if not row.correct:
                print(f"Miss {case.split} #{case.index} {name} {reason or describe(result)}", flush=True)
            if errors[name] == 3:
                print(f"{name} stopped after three provider errors. Its reservations are retained.", flush=True)
        return 0
    finally:
        wire.close()
        ledger.db.close()
        report(results)


def describe(result):
    if isinstance(result, dict) and "target" in result:
        op, value = result["target"]
        return f"{op} {value if type(value) is int else '' if op == 'OpenApp' else 'no known control'}".strip()
    return evaluate_agent.summary(result)


def report(results):
    for split, title in (("brain", "Next step on recorded screens"),):
        rows = {name: r for (s, name), r in results.items() if s == split}
        if not rows:
            continue
        print(f"\n{title}\n{'Engine':<26}{'Correct':>12}{'First p50':>11}{'First p95':>11}{'End p50':>9}{'USD/100':>9}{'Spent':>9}{'Held':>6}")
        # Failed calls count as wrong but have no meaningful time.
        def times_of(done):
            return sorted(r.first for r in done if r.outputs) or [0.0]
        order = sorted(rows.items(), key=lambda e: (-sum(r.correct for r in e[1]) / len(e[1]), statistics.median(times_of(e[1]))))
        for name, done in order:
            times = times_of(done)
            ends = [r.elapsed for r in done if r.outputs] or [0.0]
            right, spent = sum(r.correct for r in done), sum(r.cost for r in done)
            settled = [r for r in done if not r.held]
            each = spent / len(settled) / 1e4 if settled else 0
            print(f"{name + (' *' if ENGINES[name].native else ''):<26}"
                  f"{f'{right}/{len(done)} {right/len(done):.0%}':>12}{statistics.median(times):>10.2f}s"
                  f"{times[math.ceil(len(times) * .95) - 1]:>10.2f}s{statistics.median(ends):>8.2f}s{each:>9.3f}"
                  f"{spent/1e6:>9.4f}{sum(r.held for r in done)/1e6:>6.2f}")
        if any(ENGINES[name].native for name in rows):
            print("* Own tool format. Only the chosen control or app is compared, on the cases that have one.")


def plan_calls(names, cases):
    """Each case goes to every engine before the next case. The order turns, so no engine is always first."""
    plan = []
    for turn, case in enumerate(cases):
        shift = turn % len(names)
        plan += [(name, case) for name in names[shift:] + names[:shift] if suits(ENGINES[name], case)]
    return plan


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--paid", action="store_true", help="Spend against the original approved ledger")
    parser.add_argument("--engines", default=",".join(DEFAULT), help="Comma-separated. Known: " + ", ".join(ENGINES))
    parser.add_argument("--suite", choices=("brain", "all"), default="all")
    parser.add_argument("--cases", default="all", help="Case numbers within the suite, such as 1,3-12")
    parser.add_argument("--cap-cents", type=int, default=300, help="Stop before spending plus reservations exceed this")
    args = parser.parse_args(argv)
    names = list(dict.fromkeys(args.engines.split(",")))
    if not set(names) <= set(ENGINES) or not 1 <= args.cap_cents <= 500:
        parser.error("Choose known engines and a cap from 1 to 500 cents")
    try:
        if evaluate_agent.without_pictures():
            print(evaluate_agent.without_pictures())
        chosen = [c for c in load_cases() if args.suite in ("all", c.split)]
        plan = plan_calls(names, select(chosen, None, args.cases))
        if not plan:
            raise ValueError("Nothing selected")
        cap = args.cap_cents * MICROS_PER_CENT
        largest = sum(ENGINES[n].hold for n, _ in plan)
        print(f"{len(plan)} calls to {len(names)} engines. Maximum cost USD {min(cap, largest)/1e6:.2f} "
              f"(reservations USD {largest/1e6:.2f}, run limit USD {cap/1e6:.2f}). Shared limits still apply.", flush=True)
        if not args.paid:
            for name in names:
                sizes = [len(compact(request(ENGINES[name], c))) - len(c.image) for n, c in plan if n == name]
                if sizes:
                    print(f"  {name:<26}{len(sizes):>4} calls, largest text {max(sizes):,} bytes")
            print("Offline preflight only. No credential, ledger or provider access.")
            return 0
        return evaluate(plan, cap)
    except LimitReached:
        print("Stopped at a spending limit. Check the shared ledger.")
    except Exception as error:
        print(f"Stopped ({type(error).__name__}). Check the reviewed cases, keys, original ledger and prices. "
              "Unresolved reservations remain charged. No retries.")
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
