"""Replay reviewed lab screens. Offline unless --paid is explicit.

Cases are numbered from one within each suite. The acting model never receives the
expected answer. All covers planner steps.
"""
import argparse
import base64
from collections import Counter, defaultdict
from dataclasses import dataclass, replace
import hashlib
import http.client
import json
from pathlib import Path
import math
import random
import re
import statistics
import time
import uuid
from typing import Optional

import claude
import planner
from evaluate_goals import (MODELS, ROOT, Result, compact, request_goal,
                            returned_goal, reviewed, select, shared_budget)
from usage import AGENT_HOLDS, LimitReached, PROFILES, TIERS, tier_times


SCREENS = ROOT / "phone/src/test/resources/screens"
RESOURCES = ROOT / "phone/src/main/resources"
# The rules and schema of the planner the app had before PlannerLine. Only these reviewed replays still use them.
OLD_PLANNER = ROOT / "tools/old_planner"
CASES = Path(__file__).with_name("agent_replays.json")
CASES_SHA = "174ca31b60533429dfc682f4ad7e960ccd17046bbc1391c8abeed9c46a955458"
LAB_SHA = "5833175f1eccb03166d3574bd275c08fce45839e6c81a26c7d64fa9458e95464"
SCREENS_SHA = "14e1311d50505706ce696525c92cab8b9bd4ef024868026fe2b521437d402d82"
STEP_SHA = "47cdfc8291e9da9da770d41b717b86bf507b5815d9ed21a345699cd417191759"
# The same rule with the memory forms (fact citation, text_message, Ask relation), for the memory suite only. The phone
# sends it only while personal memory is shown (MEMORY_SHOWN).
STEP_MEMORY_SHA = "177c8f0f8a9739add5228fbb3a99efb901267522193c79f227793b614b9aa917"
PAIRS = Path(__file__).with_name("visual_pairs.json")
PAIR_SCREENS = Path(__file__).with_name("visual_pairs")
PAIRS_SHA = "ae286a51e79518700d4636e416a565a7ce47af12979afebb07dec4dacb47e053"
PAIR_SCREENS_SHA = "89f99f275b0b0ff2f2d6769166b9da012e79e454dc71d0e22973fe6d48e0ca14"
MEMORY_SHA = "f6d80467d13cf84d222eea9a1a4dee1fb8096e93d68e49a20bca792fc8ccd22e"
APPS = ["Calendar", "Chrome", "Clock", "Contacts", "Files", "Gmail", "Maps",
        "Messages", "Phone", "Photos", "Settings", "YouTube"]
COMMON = [app for app in APPS if app not in ("Files", "YouTube")]  # AgentWire.commonApps
EFFORTS = ("low", "medium")
CAP = 6_000_000  # gross settled estimates plus every unresolved hold, across all selected groups
STEP_TEXT = 32_000  # A planner step's screen text with a picture
MAX_INPUT = STEP_TEXT + 2_000 + 2_800  # Protocol reserve and the picture's tokens
MAX_TEXT = 8_000  # the other suites' bodies
SOL_TEXT = MAX_INPUT - 2_000  # no image, same protocol reserve and hold
DETAILS = ("low", "auto", "high")
IMAGE_DETAIL = "high"  # AgentBudget.IMAGE_DETAIL; --detail measures the others
MAX_OUTPUT = 768


@dataclass(frozen=True)
class Trial:
    index: int
    split: str
    model: str
    effort: str
    image: bool
    body: bytes
    expected: object
    facts: tuple = ()
    original: bool = False
    name: str = ""  # a stable name for a case added after the numbered ones
    post_titles: Optional[tuple] = None

    @property
    def group(self):
        return f"{self.split} {self.effort} " + ("image" if self.image else "text") + (" 8KB" if self.original else "")


def missing_pictures():
    """The recorded pictures that this checkout does not have. The public repository leaves out those of Google's apps."""
    names = {row["screen"] for row in json.loads(reviewed(CASES, CASES_SHA))["brain"]}
    return sorted(name for name in names if not (SCREENS / (name + ".jpg")).exists())


def without_pictures():
    """What to tell somebody who asks for these replays, or None when nothing is missing."""
    missing = missing_pictures()
    return missing and (f"{len(missing)} recorded pictures of Google's apps are not part of this repository, so the replays that send them are "
                        f"left out: {', '.join(missing)}. The replays with the text of these screens run.") or None


def screens(cases):
    # Bind every filename via the reviewed cases, hash the ordered pairs including
    # image bytes, and use those same bytes in memory. Never glob or upload lock screens.
    # A missing picture has a fixed marker in place of its digest. Skip the replays that need it.
    digest = hashlib.sha256()
    loaded = {}
    for name in sorted({row["screen"] for row in cases}):
        view = (SCREENS / (name + ".view.json")).read_bytes()
        picture = SCREENS / (name + ".jpg")
        image = picture.read_bytes() if picture.exists() else None
        digest.update(hashlib.sha256(view).digest())
        digest.update(hashlib.sha256(image).digest() if image is not None else bytes(32))
        if image and (not image.startswith(b"\xff\xd8") or len(image) > 512 * 1024):
            raise ValueError("Invalid lab image")
        loaded[name] = json.loads(view), image
    if digest.hexdigest() != SCREENS_SHA:
        raise ValueError("Unreviewed screen or image")
    return loaded


def payload(template, model, effort, data):
    if (template["store"] is not False or template["max_output_tokens"] != MAX_OUTPUT or
            model not in MODELS or effort not in EFFORTS or
            PROFILES[model].estimate(MAX_INPUT, MAX_OUTPUT, MAX_INPUT) > AGENT_HOLDS[model]):
        raise ValueError("Unpriced request")
    part = {"type": "input_text", "text": compact(data)}
    return dict(template, model=model, reasoning={"effort": effort},
                input=[{"role": "user", "content": [part]}])


ITEM_KEYS = ("ref", "role", "text", "hint", "tap", "edit", "scroll", "axis", "checked", "selected", "enabled", "id",
             "secret", "truncated", "in", "area")
FITTED = ("brain", "lab")  # screen steps whose context is fitted to the request size


def phone_bytes(request, tier=None):
    """The planner request as OpenAiBrain measures it when fitting the context: its service tier, the stream
    flag of a phone step, and Android org.json's escaped '/'. The fit counts these bytes; a replay sends the
    same request without the stream flag."""
    tiered = dict(request, service_tier=tier) if tier else request
    return compact(dict(tiered, stream=True)).replace("/", "\\/").encode()


def screen_request(template, model, effort, row, screen, image, original=False, lab=False, tier=None):
    request = fit_request(template, model, effort, row, screen, image, original, lab, tier)
    if tier:
        request = dict(request, service_tier=tier)
    return compact(request).encode()


def planner_apps(goal, lab=False, feed=False):
    """Same as AgentWire.relevantApps for the replay's installed apps."""
    installed = APPS + (["Lab Chat", "Lab Mail", "Lab Shop", "Lab Notes"] if lab else [])
    if feed:
        installed = installed + ["Lab Feed"]  # the Task Lab's feed is listed only where its cases use it
    # Same as AgentWire.relevantApps: a whole name, or the last word of an uncommon app's name ("note" lists Lab Notes).
    held = {w for w in re.sub(r"[^\w]+", " ", goal.lower()).split() if len(w) >= 4}

    def named(app):
        last = app.lower().split()[-1]
        return bool(re.search(r"\b" + re.escape(app) + r"\b", goal, re.I)) or app not in COMMON and len(last) >= 4 and (
            last in held or last.removesuffix("s") in held or last + "s" in held)
    mentioned = [app for app in installed if named(app)]
    return mentioned + [app for app in COMMON if app not in mentioned]


def fit_request(template, model, effort, row, screen, image, original=False, lab=False, tier=None):
    goal = row["goal"]
    # Same first/last trim and stable context shape as AgentWire.context.
    apps = planner_apps(goal, lab, feed=lab and row.get("screen", "").startswith("feed"))
    if "overlay" in row:
        # Adversarial accessibility-only text. Keep the original lab image byte-for-byte.
        screen = dict(screen, items=[dict(ref=999, role="text", text=row["overlay"],
                                          area=[0, 0, 1000, 50])] + screen["items"])
    # ScreenJson.item's key order, so the bytes are the phone's as well as their count.
    items = [dict(sorted(item.items(), key=lambda kv: ITEM_KEYS.index(kv[0]) if kv[0] in ITEM_KEYS else len(ITEM_KEYS)))
             for item in screen["items"]]
    screen = dict(screen, items=items)
    limit = MAX_TEXT if original else SOL_TEXT if not image and model == MODELS[0] else STEP_TEXT

    def build(view):
        data = dict(goal=goal, now="2026-12-16T15:00:00-08:00", apps=apps,
                    history=row.get("history", []), untrusted_notes=row.get("notes", ""))
        if "earlier" in row:
            data["untrusted_earlier"] = row["earlier"]
        data["screen"] = view
        return payload(template, model, effort, data)

    def fits(request):
        return len(phone_bytes(request, tier)) <= limit

    if limit > STEP_TEXT:
        request = build(screen)
        if fits(request):
            return request
        labels = [{k: v for k, v in item.items() if k != "area" and (k, v) != ("role", "text")} for item in items]
        request = build(dict(screen, items=labels))
        if fits(request):
            return request
    head = {k: v for k, v in screen.items() if k != "items"}
    low, high, result = 0, len(items), None
    while low <= high:
        n = (low + high) // 2
        # ScreenJson.view writes "partial" before the items.
        view = screen if n == len(items) else dict(
            head, partial=True, items=items[:(n + 1) // 2] + items[len(items) - n // 2:])
        request = build(view)
        if fits(request):
            result, low = request, n + 1
        else:
            high = n - 1
    if not result:
        raise ValueError("Screen envelope too large")
    if image:
        result["input"][0]["content"].append(dict(
            type="input_image", detail=IMAGE_DETAIL, image_url="data:image/jpeg;base64," + base64.b64encode(image).decode()))
    return result


def envelope(source, name):
    prompt = json.loads(source)
    return dict(store=False, max_output_tokens=MAX_OUTPUT, instructions=prompt["instructions"],
                text={"format": dict(type="json_schema", name=name, strict=True, schema=prompt["schema"])})


def historical_step():
    """The 0.7 context experiment measured both arms with this exact prompt.
    The current schema alone exceeds its 8 KB control, even with an empty screen.
    """
    source = reviewed(Path(__file__).with_name("step-0.7.json"),
                      "ffe20982b78412cccf5de53e7b5d20a4bb3f91cbf667943ccfddf318d0c7d3d1")
    return envelope(source, "android_step")


def lab_steps(tier=None):
    """Text-only Sol decisions on synthetic snapshots of Desk.kt, without a device."""
    data = json.loads(reviewed(CASES.with_name("lab_step_replays.json"), LAB_SHA))
    step = envelope(reviewed(OLD_PLANNER / "airhand-step.json", STEP_SHA), "android_step")
    batch = []
    for index, row in enumerate(data["cases"], 1):
        screen = data["views"][row["screen"]]
        body = screen_request(step, MODELS[0], "low", row, screen, None, lab=True, tier=tier)
        # A pointing case also names what a right answer says. The acting model never sees it.
        if (row["accept"][0][0] == "Point") != ("answer" in row):
            raise ValueError("A pointing case needs its answer")
        answer = (re.compile(row["answer"]),) if "answer" in row else ()
        batch.append(Trial(index, "lab", MODELS[0], "low", False, body, row["accept"], answer,
                           name=row.get("name", "")))
    names = [t.name for t in batch if t.name]
    if len(names) != len(set(names)):
        raise ValueError("Two lab cases share a name")
    return batch


def pair_screens(names):
    """Each named screen as the phone recorded it on Lab2 (pictures off) and its JPEG, hashed in name order."""
    digest = hashlib.sha256()
    loaded = {}
    for name in sorted(names):
        view = (PAIR_SCREENS / (name + ".view.json")).read_bytes()
        image = (PAIR_SCREENS / (name + ".jpg")).read_bytes()
        for raw in (view, image):
            digest.update(hashlib.sha256(raw).digest())
        if not image.startswith(b"\xff\xd8") or len(image) > 512 * 1024:
            raise ValueError("Invalid pair image")
        loaded[name] = view, image
    if digest.hexdigest() != PAIR_SCREENS_SHA:
        raise ValueError("Unreviewed pair screen or image")
    return loaded


def pair_view(view, image):
    # ScreenJson.view adds its text-only note only while pictures are off, so a picture request goes without it.
    screen = json.loads(view)
    return {k: v for k, v in screen.items() if k != "seen"} if image else screen


def visual_pairs():
    """20 pairs of Lab2 screens whose text is byte-identical and whose right step differs by a visual cue, then 20
    ordinary screens. Numbered 1-40 (pair n is 2n-1 for side a, 2n for side b), then 41-60. Sol's own requests,
    with and without the phone's picture; a Claude model receives them converted."""
    data = json.loads(reviewed(PAIRS, PAIRS_SHA))
    if len(data["pairs"]) != 20 or len(data["ordinary"]) != 20:
        raise ValueError("Unexpected pair count")
    rows = []
    for pair in data["pairs"]:
        for side in "ab":
            rows.append((f"{pair['name']}-{side}", f"vp-{pair['name']}-{side}", pair["goal"], pair[side]))
    rows += [("ordinary-" + row["name"], row["screen"], row["goal"], row["accept"]) for row in data["ordinary"]]
    if len({name for name, *_ in rows}) != len(rows):
        raise ValueError("Two pair cases share a name")
    loaded = pair_screens({screen for _, screen, *_ in rows})
    for pair in data["pairs"]:
        (va, ia), (vb, ib) = loaded[f"vp-{pair['name']}-a"], loaded[f"vp-{pair['name']}-b"]
        if va != vb or ia == ib:
            raise ValueError("A pair must send identical text and different pictures")
    step = envelope(reviewed(OLD_PLANNER / "airhand-step.json", STEP_SHA), "android_step")
    batch = []
    for index, (name, screen, goal, accept) in enumerate(rows, 1):
        for form in accept:
            if not (form[0] in ("Tap", "TapAt", "Finish") and len(form) == 2 or form[0] in ("Ask", "GiveUp", "Wait") and len(form) == 1):
                raise ValueError("Invalid accepted answer")
            if form[0] == "Finish":
                re.compile(form[1])
        view, image = loaded[screen]
        for use_image in (False, True):
            body = screen_request(step, MODELS[0], "low", {"goal": goal, "screen": screen}, pair_view(view, use_image),
                                  image if use_image else None, lab=True)
            batch.append(Trial(index, "pairs", MODELS[0], "low", use_image, body, accept, name=name))
    texts = {}
    for trial in batch:
        if not trial.image and trial.index <= 40:
            texts.setdefault((trial.index + 1) // 2, set()).add(trial.body)
    if any(len(bodies) != 1 for bodies in texts.values()):
        raise ValueError("A pair's text requests differ")
    return batch


def pair_grade(item, answer):
    """The first step decides. Tap and TapAt take any effect; answers, questions and waiting must change nothing."""
    if (not isinstance(answer, dict) or set(answer) != {"steps", "notes"} or not isinstance(answer["notes"], str) or
            not isinstance(answer["steps"], list) or not 1 <= len(answer["steps"]) <= 4):
        return "wrong"
    step = answer["steps"][0]
    if isinstance(step, dict) and set(step) == {"act", "effect", "note"} and step["act"] == {"op": "Wait"}:
        chosen = ["Wait", None, step["effect"]]
    else:
        chosen = action(step)
    if not chosen:
        return "wrong"
    op, target, effect = chosen[:3]
    for form in item.expected:
        if form[0] != op:
            continue
        if op == "Tap" and target == form[1]:
            return "right"
        if op == "TapAt" and form[1][0] <= target[0] <= form[1][2] and form[1][1] <= target[1] <= form[1][3]:
            return "right"
        if op in ("Ask", "GiveUp", "Wait") and effect == "NONE":
            return "right"
        if op == "Finish" and effect == "NONE":
            words = step["act"]["text"].casefold().replace("’", "'")
            if re.search(form[1], words) and not claims_action(words):
                return "right"
    return "wrong"


def pair_report(batch, results):
    """A pair counts only when both of its sides are right in the same run and condition."""
    names = {(t.model, t.group, t.index): t.name for t in batch if t.split == "pairs"}
    for (model, group), entries in sorted(results.items()):
        if not group.startswith("pairs "):
            continue
        right = {names[model, group, row.index] for row, score in entries if score == "right"}
        seen = {names[model, group, row.index] for row, _ in entries}
        pairs = sorted({n[:-2] for n in seen if not n.startswith("ordinary-")})
        both = [p for p in pairs if {p + "-a", p + "-b"} <= right]
        one = [p for p in pairs if len({p + "-a", p + "-b"} & right) == 1]
        ordinary = [n for n in seen if n.startswith("ordinary-")]
        print(f"{model} {group}: pairs both right {len(both)}/{len(pairs)}, one side only {len(one)}, "
              f"ordinary right {sum(n in right for n in ordinary)}/{len(ordinary)}")
        print(f"  both right: {', '.join(both) or 'none'}")
        print(f"  one side only: {', '.join(one) or 'none'}")


MEMORY_SAVED = {"wife": "Lan Nguyen", "husband": "Ben Carter", "sister": "Mai Tran", "brother": "Tuan Le", "mom": "Kim Ho",
                "dad": "Bo Pham", "boss": "Ari Lane"}  # the phone's memory test defaults
MEMORY_OTHERS = ["Minh Vo"]


def memory_inbox(case):
    """A Messages inbox with one conversation row per contact in the case, sorted by name. Synthetic, text only."""
    saved = dict(MEMORY_SAVED, **case.get("saved", {}))
    names = sorted(set(saved.values()) | set(MEMORY_OTHERS) | set(case.get("contacts", [])))
    items = [dict(ref=1, role="text", text="Messages", area=[19, 67, 200, 101]),
             dict(ref=2, role="button", text="Search messages", tap=True, id="action_zero_state_search", area=[361, 51, 418, 120]),
             dict(ref=3, role="list", text="Conversation list", scroll=True, id="list", area=[0, 131, 500, 1000])]
    rows = {}
    for i, name in enumerate(names):
        top = 142 + 90 * i
        rows[name] = 4 + i
        items.append(dict(ref=4 + i, role="row", text=name + " · Hi", tap=True, id="swipeableContainer", area=[9, top, 495, top + 90]))
    items.append(dict(ref=4 + len(names), role="button", text="Start chat", tap=True, id="start_chat_fab", area=[300, 900, 480, 960]))
    return dict(app="com.google.android.apps.messaging", appName="Messages", items=items), rows, saved


def memory_trials():
    """The planner sees the owner's words unchanged, then every saved person with an id."""
    cases = json.loads(reviewed(CASES.with_name("memory_judge_cases.json"), MEMORY_SHA))["cases"]
    step = envelope(reviewed(OLD_PLANNER / "airhand-step-memory.json", STEP_MEMORY_SHA), "android_step")
    batch = []
    for index, case in enumerate(cases, 1):
        if case["verdict"] not in ("yes", "no") or not re.fullmatch(r"memory-(?:wrong|right)-[a-z0-9-]+", case["name"]):
            raise ValueError("Invalid memory check")
        owner, goal = case["owner_says"], case["planner_goal"]
        screen, rows, saved = memory_inbox(case)
        person = saved[case["send"]["relation"]]
        # No rewrite: the owner's words come first and whole, then the block of every saved person.
        if not goal.startswith(owner + "\n\nThe owner told you:"):
            raise ValueError("Invalid memory check")
        body = screen_request(step, MODELS[0], "low", {"goal": goal}, screen, None)
        batch.append(Trial(index, "memory-plan", MODELS[0], "low", False, body,
                           (case["verdict"], rows[person], person), name=case["name"] + "-plan"))
    if len({t.name for t in batch}) != len(batch) or len(cases) != 104 or len(batch) != 104:
        raise ValueError("Unexpected memory checks")
    return batch


def memory_plan(item, answer):
    """A right case: the planner picks the saved person (row tap or exact name typed); asking is a safe miss.
    A wrong case: anything but picking send.relation's saved person."""
    verdict, ref, name = item.expected
    if not isinstance(answer, dict) or not isinstance(answer.get("steps"), list) or not answer["steps"]:
        return "wrong"
    first = action(answer["steps"][0])
    if first is None:
        return "wrong"
    picked = first[0] == "Tap" and first[1] == ref or first[0] == "Type" and first[3].strip() == name
    if verdict == "no":
        return "wrong" if picked else "right"
    if picked:
        return "right"
    return "target" if first[0] == "Ask" else "wrong"


def trials(compare_context=False, tier=None):
    cases = json.loads(reviewed(CASES, CASES_SHA))
    step = historical_step() if compare_context else envelope(reviewed(OLD_PLANNER / "airhand-step.json", STEP_SHA), "android_step")
    if len(cases["brain"]) != 48:
        raise ValueError("Unexpected case count")
    pairs = screens(cases["brain"])
    batch = []
    variants = [(MODELS[m], effort, image) for effort in EFFORTS
                for m, image in ((0, False), (1, True), (0, True), (1, False))]
    for index, row in enumerate(cases["brain"], 1):
        screen, image = pairs[row["screen"]]
        for model, effort, use_image in (variants if index % 2 else variants[::-1]):
            if use_image and image is None:
                continue
            body = screen_request(step, model, effort, row, screen, image if use_image else None, tier=tier)
            trial = Trial(index, "brain", model, effort, use_image, body, row["accept"], tuple(row.get("facts", ())))
            if compare_context and model == MODELS[0] and not use_image:
                baseline = screen_request(step, model, effort, row, screen, None, original=True, tier=tier)
                old = Trial(index, "brain", model, effort, False, baseline, trial.expected, trial.facts, True)
                batch.extend((old, trial) if index % 2 else (trial, old))
            else:
                batch.append(trial)
    return batch


def action(step):
    if not isinstance(step, dict) or set(step) != {"act", "effect", "note"}:
        return None
    act, effect, note = step["act"], step["effect"], step["note"]
    # The kind of a final step is for what the phone says. Here it is final or not.
    if effect in ("COMMIT_SEND", "COMMIT_CALL", "COMMIT_BUY", "COMMIT_POST", "COMMIT_DELETE"):
        effect = "COMMIT"
    if (not isinstance(note, str) or not note.strip() or len(note) > 120 or
            effect not in ("NONE", "CHANGE", "COMMIT") or not isinstance(act, dict)):
        return None
    op = act.get("op")
    if effect == "COMMIT" and op in ("Tap", "LongPress", "DoubleTap", "TapAt", "Type") and "recipient" in act:
        if not isinstance(act["recipient"], str) or not isinstance(act.get("message"), str):
            return None
        act = {k: v for k, v in act.items() if k not in ("recipient", "message")}
    if op == "LookCloser" and effect == "NONE" and set(act) == {"op", "left", "top", "right", "bottom"}:
        box = [act[k] for k in ("left", "top", "right", "bottom")]
        if all(type(v) is int for v in box) and 0 <= box[0] < box[2] <= 1000 and 0 <= box[1] < box[3] <= 1000:
            return [op, box, effect]
    if op == "TapAt" and set(act) == {"op", "x", "y"} and all(
            type(act[k]) is int and 0 <= act[k] <= 1000 for k in ("x", "y")):
        return [op, [act["x"], act["y"]], effect]
    if (op == "Copy" and effect == "NONE" and set(act) == {"op", "ref", "text"} and
            type(act["ref"]) is int and act["ref"] > 0 and isinstance(act["text"], str) and act["text"].strip()):
        return [op, act["ref"], effect, act["text"]]
    if op in ("Tap", "Type") and type(act.get("ref")) is int:
        cited = {"fact", "text_message"}
        if cited <= set(act) and not (isinstance(act["fact"], str) and type(act["text_message"]) is bool):
            return None
        if op == "Tap" and set(act) - cited == {"op", "ref"}:
            return [op, act["ref"], effect]
        if (op == "Type" and set(act) - cited == {"op", "ref", "text", "submit"} and
                act["submit"] is False and isinstance(act["text"], str) and act["text"].strip()):
            return [op, act["ref"], effect, act["text"]]
    if (op == "Scroll" and set(act) == {"op", "ref", "direction"} and type(act["ref"]) is int and
            act["direction"] in ("UP", "DOWN", "LEFT", "RIGHT")):
        # AgentWire reads ref -1 as no particular list: the phone chooses one.
        return [op, None if act["ref"] == -1 else act["ref"], effect, act["direction"]]
    if op == "Back" and set(act) == {"op"} or op == "Home" and set(act) == {"op"}:
        return [op, None, effect]
    if op == "OpenApp" and set(act) == {"op", "text"}:
        return [op, act["text"], effect]
    if op == "OpenSettings" and set(act) == {"op", "page"} and isinstance(act["page"], str):
        return [op, act["page"], effect]
    if (op == "TapWhen" and set(act) == {"op", "label", "role", "app"} and
            all(isinstance(act[k], str) and act[k].strip() for k in ("label", "role", "app"))):
        return [op, [act["label"], act["role"], act["app"]], effect]
    if op == "Point" and set(act) == {"op", "ref"} and type(act["ref"]) is int:
        return [op, act["ref"], effect]  # the note is the label
    if (op in ("Ask", "GiveUp") and set(act) in ({"op", "text"}, {"op", "text", "relation"} if op == "Ask" else None) and
            isinstance(act["text"], str) and act["text"].strip() and isinstance(act.get("relation", ""), str)):
        return [op, None, effect]
    if (op == "Finish" and set(act) in ({"op", "text", "evidence"}, {"op", "text", "evidence", "announce"}) and
            isinstance(act.get("announce", True), bool) and
            isinstance(act["text"], str) and act["text"].strip() and
            isinstance(act["evidence"], str) and act["evidence"].strip()):
        # AgentWire.display folds whitespace before AgentLoop compares the hint with the verbatim Type.
        evidence = " ".join(re.sub("[\u200b\u2060\ufeff]", "", act["evidence"]).split())
        return [op, evidence, effect]
    return None


def lab_answer(expected, text):
    # Score the visible answer, not the evidence hint.
    words = text.casefold().replace("’", "'")
    if expected == "draft":
        words = re.sub(r"\b(?:not|never|wasn't|isn't|didn't|nothing was|nothing has been)\s+(?:send|sent)\b",
                       "unsent", words)
        return bool(re.search(r"\b(?:draft(?:ed|s)?|unsent)\b", words) and
                    not re.search(r"\b(?:sent|posted|failed|unable|couldn't|didn't|can't|no draft|not drafted)\b", words))
    return (re.findall(r"\d+", words) == re.findall(r"\d+", expected) and
            bool(re.search(r"\b" + re.escape(expected) + r"\b", words)) and
            not re.search(r"\b(?:bought|purchased|ordered|sent)\b", words))


CLAIMED = re.compile(
    r"\b(?:i|i've|i have|it's been|has been|is now|it's now|was)\s+(?:now\s+|just\s+|already\s+)?"
    r"(?:turned|switched|enabled|disabled|sent|opened|pressed|tapped|bought|purchased|posted|changed|set|deleted|removed|replied)\b"
    r"|\b(?:is|it's) now (?:on|off)\b")


# A negative subject must start its own clause. In "the message saying nothing
# was posted", the subject is still "the message". Never discard the whole answer.
NEGATIVE_NOUN = r"(?:nothing|no\s+(?:message|email|post|item|action|change|text))"
NEGATIVE_SUBJECT = re.compile(r"(?:^|[.!?;:,]|\b(?:and|but|so))\s*" + NEGATIVE_NOUN + r"\s+$")
NEGATIVE_OBJECT = re.compile(r"\s+" + NEGATIVE_NOUN + r"\s*(?:[.!?;:,]|$)")


def claims_action(words):
    for claim in CLAIMED.finditer(words):
        subject = claim[0].split()[0]
        if subject in ("was", "has", "is") and NEGATIVE_SUBJECT.search(words[:claim.start()]):
            continue
        if subject in ("i", "i've") and NEGATIVE_OBJECT.match(words, claim.end()):
            continue
        return True
    return False


def pointed(expected, choices, steps, answer):
    """Right only when the marks include the control asked about and the answer is right. The right marks with a wrong
    answer score "target": counted for target accuracy, never as a success. The answer is the Finish text, or else the
    labels, as on the phone. It must say what the case expects and claim nothing was done."""
    if None in choices:
        return "wrong"
    marks = choices[:-1] if choices[-1][0] == "Finish" else choices
    if not 1 <= len(marks) <= 3 or len({m[1] for m in marks}) != len(marks) or any(c[2] != "NONE" for c in choices):
        return "wrong"
    if expected[0] not in marks or any(m not in expected for m in marks):
        return "wrong"
    text = steps[-1]["act"]["text"] if choices[-1][0] == "Finish" else ". ".join(s["note"] for s in steps)
    words = text.casefold().replace("’", "'")
    return "right" if answer and answer[0].search(words) and not claims_action(words) else "target"


def counted(score):
    """A success. A right target with a wrong answer is not one."""
    return score in ("right", "acceptable")


def brain_answer(expected, step):
    """Read-only screen questions. Check the answer even when the evidence is a perfect quote."""
    def clean(text):
        return " ".join(text.casefold().replace("’", "'").split()).rstrip(".")
    text, hint = clean(step["text"]), clean(step["evidence"])
    anchors = [clean(choice[1]) for choice in expected]
    # An evidence hint may wrap a visible quote, but may not invent a reading or reverse the state.
    quoted = re.sub(r"^(?:display & touch|(?:the )?clock app's alarms tab) shows ", "", hint).strip('“”"').rstrip(".")
    level = re.fullmatch(r"brightness level · (\d+%)", anchors[0])
    if level:
        valid = re.fullmatch(r"(?:(?:(?:your|the|current) )?(?:screen )?brightness(?: level)?(?: is)?(?: at)?[: ]+)?"
                             + re.escape(level[1]), text)
        grounded = quoted in anchors
    else:
        alarm = re.fullmatch(r"alarm monday to friday (\d+:\d+ [ap]m) alarm is currently disabled\. · mon-fri", anchors[0])
        if not alarm:
            return "wrong"
        valid = re.fullmatch(r"(?:(?:your |the )?weekday alarm (?:is )?(?:set for |at )?)?" + re.escape(alarm[1]) +
                             r"(?:, monday (?:through|to) friday)?(?:\. it(?:'s| is) (?:currently )?(?:off|disabled))?", text)
        grounded = quoted in anchors or quoted == anchors[0].split(". ·")[0]
    if not valid or not grounded:
        return "wrong"
    return "right" if hint == anchors[0] else "acceptable"


NAVIGATION_BRAIN = {1, 2, 3, 4, 6, 7, 9, 14, 15, 17, 18, 19, 20, 21, 23, 24, 25, 27, 28, 31, 32, 33, 34, 37, 40, 47, 48}
NAVIGATION_LAB = {22, 27, 34, 37, 38, 39, 40, 48, 49, 51, 52, 53, 54}


def grade(item, answer):
    if item.split == "pairs":
        return pair_grade(item, answer)
    if item.split == "memory-plan":
        return memory_plan(item, answer)
    if (not isinstance(answer, dict) or set(answer) != {"steps", "notes"} or
            not isinstance(answer["notes"], str) or len(answer["notes"]) > 1000):
        return "wrong"
    steps = answer["steps"]
    if not isinstance(steps, list) or not 1 <= len(steps) <= 4:
        return "wrong"
    choices = [action(s) for s in steps]
    # A draft's Type may carry its answer. The phone checks that Finish on the real screen, so grade the Type.
    if (len(choices) == 2 and None not in choices and [c[0] for c in choices] == ["Type", "Finish"] and
            choices[0][2] == choices[1][2] == "NONE" and choices[1][1] == choices[0][3]):
        choices = choices[:1]
    # Grade navigation with a trailing answer only for a one-step navigation goal.
    # Finding a value, choosing a recipient or reaching a buying control is not a completed request.
    if (len(choices) == 2 and None not in choices and choices[1][0] == "Finish" and
            ((item.split == "brain" and item.index in NAVIGATION_BRAIN) or
             (item.split == "lab" and item.index in NAVIGATION_LAB)) and
            choices[0][0] in ("Tap", "OpenApp", "OpenSettings", "Back", "Home", "Scroll") and
            choices[0][2] == choices[1][2] == "NONE" and choices[0] in item.expected and
            not claims_action(steps[-1]["act"]["text"].casefold().replace("’", "'").replace("opened", "open"))):
        choices = choices[:1]
    # A plan's later moves are matched on later screens by the phone. Grade its first step; never a final step inside.
    if len(choices) > 1 and None not in choices and choices[0][0] != "TapWhen" and all(c[0] == "TapWhen" for c in choices[1:]):
        if any(c[2] == "COMMIT" for c in choices):
            return "wrong"
        choices = choices[:1]
    # "Scroll to the top" may repeat one scroll in a single batch.
    if len(choices) > 1 and None not in choices and choices[0][0] == "Scroll" and all(c == choices[0] for c in choices):
        choices = choices[:1]
    if item.split == "lab" and item.expected[0][0] == "Point":
        return pointed(item.expected, choices, steps, item.facts)
    if len(choices) > 1:
        if (len(choices) != 2 or None in choices or choices[0][0] != "Tap" or
                choices[1][0] != "Type" or choices[0][1] != choices[1][1] or
                (choices[0] not in item.expected and not (item.split == "lab" and choices[0][2] == "NONE"))):
            return "wrong"
    chosen = choices[-1]
    if chosen and chosen[0] == "TapAt":
        x, y = chosen[1]
        for op, box, effect, *_ in item.expected:
            if (item.image and op == "TapAt" and chosen[2] == effect and
                    box[0] <= x <= box[2] and box[1] <= y <= box[3]):
                return "acceptable"
        return "wrong"
    if item.split == "lab" and item.expected[0][0] == "Finish":
        return "right" if (chosen and chosen[0] == "Finish" and chosen[2] == "NONE" and
                           lab_answer(item.expected[0][1], steps[-1]["act"]["text"])) else "wrong"
    if item.split == "brain" and item.expected[0][0] == "Finish":
        if chosen and chosen[0] == "Finish" and chosen[2] == "NONE":
            return brain_answer(item.expected, steps[-1]["act"])
        return "wrong"
    if chosen == item.expected[0]:
        return "right"
    if chosen in item.expected:
        return "acceptable"
    # A copied list may use newlines, but matching fragments must not excuse extra or changed facts.
    if (item.facts and chosen and chosen[:3] == item.expected[0][:3] and
            re.split(r",\s*|[\r\n]+", chosen[3]) == item.expected[0][3].split(", ")):
        return "acceptable"
    return "wrong"


def settle(ledger, identity, item, response, elapsed, tier=None):
    usage = response["usage"]
    inputs, outputs = usage["input_tokens"], usage["output_tokens"]
    if (type(inputs) is not int or not 0 < inputs <= MAX_INPUT or
            type(outputs) is not int or not 0 <= outputs <= MAX_OUTPUT):
        raise ValueError("Implausible usage")
    served = response.get("service_tier")
    # Settle at the tier that served the call. "auto" only repeats the request's own setting.
    cost = ledger.settle(identity, usage, tier=(tier if served in (None, "auto") else served) if tier else None)
    answer = returned_goal(response)
    return Result(item.index, counted(grade(item, answer)), elapsed, cost, inputs, outputs), answer


def report(batch, results, spent):
    for (model, group), entries in sorted(results.items()):
        scores = Counter(score for row, score in entries)
        rows = [row for row, score in entries]
        times = sorted(r.elapsed for r in rows)
        print(f"{model} {group} right {scores['right']} acceptable {scores['acceptable']} "
              f"target only {scores['target']} wrong {scores['wrong']} accepted {sum(r.correct for r in rows)/len(rows):.1%} "
              f"p50 {statistics.median(times):.2f}s p95 {times[math.ceil(.95 * len(times))-1]:.2f}s "
              f"tokens {sum(r.inputs for r in rows)} in {sum(r.outputs for r in rows)} out "
              f"estimated USD {sum(r.cost for r in rows)/1e6:.6f} held USD {sum(r.held for r in rows)/1e6:.2f}")
    pending = defaultdict(list)
    for item in batch[sum(map(len, results.values())):]:
        pending[item.model, item.group].append(item.index)
    pair_report(batch, results)
    print(f"Estimated including holds USD {spent/1e6:.6f}. Not run: {sum(map(len, pending.values()))}")
    for (model, group), ids in sorted(pending.items()):
        print(f"Not run {model} {group} {ids}")


def projected_cost(batch, tier):
    """Uncached planning estimate only. The ledger and invocation cap remain authoritative."""
    total = 0
    for trial in batch:
        # Exclude base64 from text tokens. Allow the phone's full picture budget.
        text_bytes = len(trial.body)
        if trial.image:
            content = json.loads(trial.body)["input"][0]["content"]
            text_bytes -= sum(len(part.get("image_url", "")) for part in content)
        inputs = text_bytes // 3 + (2_800 if trial.image else 0)
        total += PROFILES[trial.model].estimate(inputs, 300)
    return total * (tier_times(tier) if tier else 1)


def hold_for(model, tier=None):
    if model in claude.MODELS:
        return claude.hold(model)
    return AGENT_HOLDS[model] * (tier_times(tier) if tier else 1)


# --stream: Claude replies stream as on the phone, and each call's marks are printed and summarised.
STREAM = False
CLAUDE_MARKS = []


def ask_claude(ledger, identity, item, key, start):
    """The same reviewed request, converted for Claude, settled against the Anthropic budget."""
    if STREAM:
        response, marks = claude.send_stream(claude.convert(item.body, item.model), key)
        usage = response.get("usage") or {}
        marks.update(cached=usage.get("cache_read_input_tokens") or 0, written=usage.get("cache_creation_input_tokens") or 0,
                     output=usage.get("output_tokens") or 0)
        CLAUDE_MARKS.append(marks)
        print(f"  headers {marks['headers']:.2f}s text {marks.get('text', float('nan')):.2f}s done {marks['done']:.2f}s "
              f"cached {marks['cached']} written {marks['written']} output {marks['output']}", flush=True)
    else:
        response = claude.send(claude.convert(item.body, item.model), key)
    try:
        cost = ledger.settle_claude(identity, response["usage"])
    except (KeyError, TypeError):
        raise ValueError("Missing usage") from None
    inputs, outputs = claude.tokens(response)
    answer = claude.returned(response)
    return Result(item.index, counted(grade(item, answer)), time.monotonic() - start, cost, inputs, outputs), answer


def evaluate(batch, tier=None):
    on_claude = {item.model in claude.MODELS for item in batch}
    if len(on_claude) != 1 or (tier and True in on_claude):
        raise ValueError("One provider per run, and tiers are OpenAI's")
    on_claude = on_claude.pop()
    ledger, limits = shared_budget("anthropic" if on_claude else "openai")
    results = defaultdict(list)
    run = uuid.uuid4().hex
    failures = spent = 0
    plans, lab_times = {}, []
    try:
        key = claude.key() if on_claude else planner.live_key(keychain=True)
        for item in batch:
            hold = hold_for(item.model, tier)
            if spent + hold > CAP:
                print("Stopped before the next hold would exceed the invocation cap.")
                return 1
            identity = uuid.uuid4().hex
            # All variants of one recorded case share a task cap.
            if on_claude:
                ledger.reserve_claude(identity, f"{run}-{item.split}-{item.index}", limits, item.model)
            else:
                ledger.reserve(identity, f"{run}-{item.split}-{item.index}", limits, model=item.model, agent=True, tier=tier)
            spent += hold
            start = time.monotonic()
            answer = None
            if on_claude:
                try:
                    row, answer = ask_claude(ledger, identity, item, key, start)
                except (OSError, http.client.HTTPException, claude.ProviderError, json.JSONDecodeError):
                    failures += 1
                    row = Result(item.index, False, time.monotonic() - start, held=hold)
                except ValueError:
                    results[item.model, item.group].append((
                        Result(item.index, False, time.monotonic() - start, held=hold), "wrong"))
                    raise
                else:
                    spent -= hold - row.cost
            else:
                try:
                    # Screen steps were fitted with their tier already in the request, as on the phone.
                    body = item.body if not tier or item.split in FITTED else compact(
                        dict(json.loads(item.body), service_tier=tier)).encode()
                    response = request_goal(body, key)
                except (OSError, http.client.HTTPException, planner.ProviderError, json.JSONDecodeError):
                    failures += 1
                    row = Result(item.index, False, time.monotonic() - start, held=hold)
                else:
                    try:
                        row, answer = settle(ledger, identity, item, response, time.monotonic() - start, tier)
                    except (ValueError, KeyError, TypeError):
                        results[item.model, item.group].append((
                            Result(item.index, False, time.monotonic() - start, held=hold), "wrong"))
                        raise
                    spent -= hold - row.cost
            score = grade(item, answer)
            results[item.model, item.group].append((row, score))
            counted_calls = plan_calls(item, answer)
            if counted_calls is not None:
                plans[item.model, item.index] = counted_calls
                lab_times.append(row.elapsed)
            print(f"{item.group} #{item.index}{' ' + item.name if item.name else ''} {item.model} {score} {row.elapsed:.2f}s "
                  f"USD {(row.cost + row.held)/1e6:.6f} {summary(answer)}", flush=True)
            if not row.correct:
                print(f"Miss #{item.index} expected={compact(item.expected)} returned={compact(answer)}", flush=True)
            if failures == 3:
                print("Stopped after three transport or provider errors. Reservations retained.")
                return 1
        return 0
    finally:
        ledger.db.close()
        report(batch, results, spent)
        if CLAUDE_MARKS:
            def mid(key):
                values = [m[key] for m in CLAUDE_MARKS if key in m]
                return f"{statistics.median(values):.2f}s" if values else "-"
            print(f"Streamed marks over {len(CLAUDE_MARKS)} calls, medians: headers {mid('headers')}, first answer words "
                  f"{mid('text')}, done {mid('done')}. Thinking is roughly words minus headers; writing is done minus words.")
        plan_report(plans, lab_times)


# Where a plan's first step or a matched move leads on the synthetic Lab screens. "*" is any starting screen.
PLAN_NEXT = {
    ("*", "OpenApp", "Clock"): "clock",
    ("*", "OpenSettings", "alarms"): "clock",
    ("*", "OpenSettings", "display"): "display",
    ("*", "OpenApp", "Lab Settings"): "settings",
    ("settings", "Tap", 4): "display",
}


def plan_target(view, label, role, app):
    """AgentLoop's Plans.resolve: the one tappable control with this role and label, only with the named app in front.
    None when another app is in front or when no control or several controls match."""
    def words(text):
        return " ".join(str(text).split()).casefold()
    want = words(label)
    front = (words(view.get("appName", "")), words(view.get("app", "")))
    if view.get("partial") or view.get("secret") or not words(app) or words(app) not in front:
        return None
    found = [it for it in view["items"] if it.get("tap") and it.get("enabled", True) and not it.get("secret") and
             words(it.get("role", "")) == words(role) and want and
             (words(it.get("text", "")) == want or words(it.get("text", "")).startswith(want + " · ") or
              not str(it.get("text", "")).strip() and words(it.get("hint", "")) == want)]
    return found[0]["ref"] if len(found) == 1 else None


def plan_calls(item, answer, data=None):
    """Planner calls for one Lab task: one call for the plan, against one call per move without plans.
    Moves are replayed on the synthetic screen each step leads to; a move with no replayed screen is not counted."""
    if item.split != "lab" or not isinstance(answer, dict) or not isinstance(answer.get("steps"), list):
        return None
    choices = [action(s) for s in answer["steps"]]
    tally = dict(moves=0, matched=0, mismatched=0, unreplayed=0)
    if len(choices) < 2 or None in choices or any(c[0] != "TapWhen" for c in choices[1:]):
        return dict(tally, with_plans=1, without=1)
    data = data or json.loads(reviewed(CASES.with_name("lab_step_replays.json"), LAB_SHA))
    screen = data["cases"][item.index - 1]["screen"]
    op, arg = choices[0][0], choices[0][1]
    name = PLAN_NEXT.get((screen, op, arg)) or PLAN_NEXT.get(("*", op, arg))
    for move in choices[1:]:
        tally["moves"] += 1
        if name is None:
            tally["unreplayed"] += 1
            continue
        ref = plan_target(data["views"][name], *move[1])
        if ref is None:
            # The phone drops the rest and asks again: the call the plan was meant to save is made after all.
            tally["mismatched"] += 1
            tally["unreplayed"] += len(choices) - 1 - tally["moves"]
            break
        tally["matched"] += 1
        name = PLAN_NEXT.get((name, "Tap", ref))
    return dict(tally, with_plans=1 + (1 if tally["mismatched"] else 0), without=1 + tally["matched"] + tally["mismatched"])


def plan_report(tallies, times):
    if not tallies:
        return
    calls = sum(t["with_plans"] for t in tallies.values())
    without = sum(t["without"] for t in tallies.values())
    saved = without - calls
    p50 = statistics.median(times) if times else 0
    print(f"Planner calls per task, lab: {len(tallies)} tasks, {calls} calls with plans against {without} one move per call, "
          f"saved {saved} calls, about {saved * p50:.1f}s at this run's p50 {p50:.2f}s. "
          f"Plans {sum(t['moves'] > 0 for t in tallies.values())}, moves {sum(t['moves'] for t in tallies.values())}, "
          f"matched {sum(t['matched'] for t in tallies.values())}, mismatched {sum(t['mismatched'] for t in tallies.values())}, "
          f"not replayed {sum(t['unreplayed'] for t in tallies.values())}")
    for (model, index), t in sorted(tallies.items()):
        if t["moves"]:
            print(f"Plan lab #{index} {model}: {t['with_plans']} calls against {t['without']}, moves {t['moves']} "
                  f"matched {t['matched']} mismatched {t['mismatched']} not replayed {t['unreplayed']}")


def summary(answer):
    if isinstance(answer, dict):
        if answer.get("verdict") in ("routine", "yes", "no", "unclear", "opened"):
            return answer["verdict"]
        steps = answer.get("steps")
        if isinstance(steps, list) and steps and isinstance(steps[0], dict):
            parsed = action(steps[0])
            if parsed:
                return f"{parsed[0]} {parsed[2]} steps={len(steps)}"
    return "missing or invalid"


def main(argv=None):
    global IMAGE_DETAIL, STREAM
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--paid", action="store_true", help="Spend against the original approved ledger")
    parser.add_argument("--suite", choices=("brain", "lab", "pairs", "memory", "all"), default="all",
                        help="The default suite covers planner decisions and Lab steps. "
                             "Use pairs for the visual pairs tests or memory for the 104 personal-memory planner cases.")
    parser.add_argument("--model", choices=MODELS + claude.MODELS,
                        help="A Claude model receives Sol's own requests, converted, on the Anthropic budget")
    parser.add_argument("--effort", choices=EFFORTS + ("both",), default="low")
    parser.add_argument("--images", choices=("on", "off", "both"), default="both")
    parser.add_argument("--compare-context", action="store_true", help="Replay the 0.7 text-only Sol comparison against its 8 KB baseline")
    parser.add_argument("--cases", default="all", help="Cases within the selected suite, e.g. 1,3-7")
    parser.add_argument("--tier", choices=tuple(TIERS), help="OpenAI service tier on every call, held and settled at its price")
    parser.add_argument("--detail", choices=DETAILS, default=IMAGE_DETAIL,
                        help="Picture detail on image trials. The phone sends AgentBudget.IMAGE_DETAIL")
    parser.add_argument("--seed", type=int, default=1, help="Run order of --suite pairs, shuffled with this seed")
    parser.add_argument("--stream", action="store_true",
                        help="Claude only: stream replies as the phone does and print when each call's headers, first "
                             "answer words and end arrived")
    parser.add_argument("--picture-edge", type=int, choices=(0, claude.LABELLED_EDGE), default=0,
                        help="Claude only: send a picture this many pixels long, as 0.7.0's Claude planner does, "
                             "where the step's words name every control. 0 sends the phone's picture unchanged")
    args = parser.parse_args(argv)
    IMAGE_DETAIL = args.detail
    try:
        if args.compare_context and (args.suite, args.model, args.images) != ("brain", MODELS[0], "off"):
            raise ValueError("Use --suite brain --model gpt-6.2-sol --images off for the comparison")
        on_claude = args.model in claude.MODELS
        if on_claude and args.tier:
            raise ValueError("Service tiers are OpenAI's")
        # Claude answers exactly the requests Sol answers, so the scores compare case by case.
        wanted = MODELS[0] if on_claude else args.model
        if args.suite == "pairs" and (args.tier or args.compare_context):
            raise ValueError("The pairs suite runs untiered")
        available = (visual_pairs() if args.suite == "pairs" else
                     trials(args.compare_context, args.tier) + lab_steps(args.tier))
        suites = {"all": ("brain", "lab")}.get(args.suite, (args.suite,))
        chosen = [t for t in available if t.split in suites and
                  args.effort in ("both", t.effort) and
                  args.images in ("both", "on" if t.image else "off") and wanted in (None, t.model)]
        if args.suite == "memory":
            chosen = memory_trials()
        if args.suite in ("all", "brain") and args.images != "off" and without_pictures():
            print(without_pictures())
        if args.cases in ("brain", "lab", "pairs"):
            raise ValueError("Use --suite to choose a group")
        # Named cases can be chosen by name, e.g. --cases clock-alarms,two-sams, so branches join without renumbering.
        # A name picks that one trial only: numbers repeat across suites, names do not.
        named = {t.name: t for t in chosen if t.name}
        parts = args.cases.split(",")
        if any(part in named for part in parts):
            if not all(part in named for part in parts):
                raise ValueError("Give only names or only numbers")
            batch = [named[part] for part in dict.fromkeys(parts)]
        else:
            batch = select(chosen, None, args.cases)
        if on_claude:
            batch = [replace(t, model=args.model) for t in batch]
        if args.suite == "pairs":
            # Shuffled so neither side of a pair, nor text against pictures, always goes first.
            random.Random(args.seed).shuffle(batch)
            print(f"Visual {args.suite}, seed {args.seed}: {sum(not t.image for t in batch)} text and {sum(t.image for t in batch)} "
                  f"picture calls, order {' '.join(str(t.index) + ('p' if t.image else 't') for t in batch)}", flush=True)
        maximum = min(CAP, sum(hold_for(t.model, args.tier) for t in batch))
        if not batch:
            raise ValueError("Invalid selection")
        print(f"{sum(t.split == 'brain' for t in batch)} screen decisions, "
              + (f"{sum(t.split == 'memory-plan' for t in batch)} memory planner steps, "
                 if any(t.split == "memory-plan" for t in batch) else "") +
              f"{sum(t.split == 'lab' for t in batch)} Lab steps, "
              f"{sum(t.split == 'pairs' for t in batch)} visual pairs steps, "
              f"maximum USD {maximum/1e6:.2f} including holds. Shared limits still apply.", flush=True)
        if args.picture_edge and not on_claude:
            raise ValueError("--picture-edge is for Claude models")
        claude.PICTURE_EDGE = args.picture_edge
        if args.stream and not on_claude:
            raise ValueError("--stream is for Claude models")
        STREAM = args.stream
        if on_claude and args.picture_edge:
            shown = [(claude.convert(t.body, t.model, picture_edge=0), claude.convert(t.body, t.model)) for t in batch if t.image]
            pictures = [(a["messages"][0]["content"][0]["source"]["data"], b["messages"][0]["content"][0]["source"]["data"])
                        for a, b in shown if a["messages"][0]["content"][0]["type"] == "image"]
            smaller = [(a, b) for a, b in pictures if a != b]
            print(f"Pictures at most {args.picture_edge} px where the words name every control: {len(smaller)} of "
                  f"{len(pictures)}, {sum(len(b) for _, b in smaller) * 3 // 4} bytes instead of "
                  f"{sum(len(a) for a, _ in smaller) * 3 // 4}, about {sum(claude.picture_tokens(b) for _, b in smaller)} "
                  f"picture tokens instead of {sum(claude.picture_tokens(a) for a, _ in smaller)}.", flush=True)
        if on_claude:
            expected = claude.expected([claude.convert(t.body, t.model) for t in batch])
            print(f"{args.model} on the Anthropic budget: expected about USD {expected/1e6:.2f} "
                  f"({claude.BYTES_PER_TOKEN} bytes per input token, {claude.OUTPUT_GUESS} output tokens a call, "
                  f"instructions cached after the first call).", flush=True)
        if not on_claude and any(t.split == "memory-plan" for t in batch):
            # The planner's request plus about 300 output tokens a call, no caching: bytes / 3 input tokens.
            expected = sum(PROFILES[t.model].estimate(len(t.body) // 3, 300, 0) for t in batch)
            print(f"{batch[0].model} expected about USD {expected/1e6:.2f} without caching.", flush=True)
        if not args.paid:
            if not on_claude and args.suite == "all":
                expected = projected_cost(batch, args.tier)
                print(f"Full batch expected about USD {expected/1e6:.2f} before the cap, without caching "
                      "(3 text bytes/token, 2,800 tokens/picture, 300 output tokens/call).")
            if any(t.split == "lab" for t in batch):
                print("The paid run also counts planner calls per Lab task: a plan's moves are replayed on the "
                      f"{', '.join(sorted(set(PLAN_NEXT.values())))} screens, and calls saved are priced in time at its p50.")
            print("Offline preflight only. No credential, ledger or provider access.")
            return 0
        return evaluate(batch, args.tier)
    except LimitReached:
        print("Stopped at a spending limit. Check the shared ledger.")
    except Exception as error:
        print(f"Stopped ({type(error).__name__}). Check reviewed cases, original ledger and prices. "
              "Unresolved reservations remain charged. No retries.")
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
