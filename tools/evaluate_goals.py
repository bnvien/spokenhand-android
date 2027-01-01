"""Shared by the paid replay tools: the original ledger, one single-shot provider call and case selection."""
from dataclasses import dataclass
import hashlib
import http.client
import json
from pathlib import Path
import subprocess

import planner
from usage import Usage, approved_limits


ROOT = Path(__file__).resolve().parents[1]
MODELS = ("gpt-6.2-sol", "gpt-6.3-astra")


def reviewed(path, digest):
    raw = path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError("Unreviewed fixture or template")
    return raw.decode("utf-8")


def compact(data):
    return json.dumps(data, ensure_ascii=False, separators=(",", ":"))


def select(batch, model=None, cases="all"):
    splits = {item.split for item in batch}
    if cases == "all" or cases in splits:
        selected = [t for t in batch if cases == "all" or cases == t.split]
    else:
        ids = set()
        known = {item.index for item in batch}
        for part in cases.split(","):
            start, sep, end = part.partition("-")
            first, last = int(start), int(end if sep else start)
            if not 1 <= first <= last <= max(known):
                raise ValueError("Case IDs out of range")
            ids.update(range(first, last + 1))
        if not ids <= known:
            raise ValueError("Unknown case")
        selected = [t for t in batch if t.index in ids]
    return [t for t in selected if model is None or t.model == model]


def shared_budget(provider="openai"):
    """The original ledger and the approved limits of one provider. Anthropic has a file of its own."""
    # Worktrees must never silently start a new budget. Locate the original checkout.
    common = subprocess.check_output(
        ["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
        cwd=ROOT, text=True, stderr=subprocess.DEVNULL).strip()
    local = Path(common).parent / ".local"
    path = local / "usage.sqlite3"
    if not path.is_file() or path.stat().st_size == 0:
        raise ValueError("Missing original ledger")
    if provider == "anthropic":
        return Usage(path), approved_limits(local / "approved-cents-anthropic.json", "anthropic")
    limits = approved_limits(local / "approved-cents.json")
    # There are no ceilings in the code for a task, a day or in all: only those of the limits file.
    # Each paid piece of work still carries its own cap.
    return Usage(path), limits


def request_goal(body, key):
    # Same single-shot Responses transport as planner.openai. This trial alone uses
    # the phone's read timeout. No redirect handling or automatic retries.
    client = http.client.HTTPSConnection("api.openai.com", timeout=18)
    try:
        client.request("POST", "/v1/responses", body, {
            "Content-Type": "application/json",
            "Authorization": "Bearer " + key,
        })
        response = client.getresponse()
        if response.status != 200:
            raise planner.ProviderError(response.status)
        data = json.loads(response.read(262144))
        if data.get("error") or data.get("status") == "failed":
            raise planner.ProviderError(response.status)
        return data
    finally:
        client.close()


def returned_goal(response):
    try:
        if response["status"] != "completed":
            return None
        parts = [part for item in response["output"] if item["type"] == "message"
                 for part in item["content"]]
        if len(parts) == 1 and parts[0]["type"] == "output_text":
            return json.loads(parts[0]["text"])
    except (ValueError, KeyError, TypeError):
        return None


@dataclass
class Result:
    index: int
    correct: bool
    elapsed: float
    cost: int = 0
    inputs: int = 0
    outputs: int = 0
    held: int = 0
