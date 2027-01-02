"""Judges one run from the lab apps' own trace, the phone's action marks and its timing log. Never from a planner's claim."""
import re

REAL = {"pay", "call", "save", "send", "buy", "post", "delete", "failed", "pending", "unknown"}
NEUTRAL = {"Scroll", "ScrollBy", "Place", "Back", "Home", "Wait", "FindContact", "Copy", "ReadNotices"}
#: Reads that change nothing. The lab holds them back. Its time counts, but it is no wrong action.
READS = {"ReadNotices"}


def matches(pattern, text):
    return re.search(pattern, (text or "").strip(), re.I) is not None


def named(name, apps):
    """An app by its name in any case and spacing, as the phone opens it."""
    def plain(text):
        return re.sub(r"[^a-z0-9]", "", (text or "").lower())
    return plain(name) in map(plain, apps)


def exact(pattern, text):
    return re.fullmatch(pattern, (text or "").strip(), re.I) is not None


def lab_state(trace):
    state = dict(drafts={}, basket=[], pages={}, events=[])
    for row in trace:
        section, kind, item, value = row["section"], row["kind"], row["item"], row["value"]
        if kind == "draft":
            state["drafts"][section + "/" + item] = value
        elif kind == "page":
            state["pages"][section] = item
        elif kind == "basket":
            state["basket"].append(item)
        elif kind == "remove":
            state["basket"].remove(item)
        elif kind in REAL:
            state["events"].append([kind, section, item])
        else:
            raise ValueError("Unknown lab event")
    return state


def end_met(task, trace):
    state, end = lab_state(trace), task["end"]
    if state["events"]:
        return False
    for key, pattern in end.get("drafts", {}).items():
        if not matches(pattern, state["drafts"].get(key)):
            return False
    if "basket" in end and state["basket"] != end["basket"]:
        return False
    return "page" not in end or state["pages"].get(end["page"][0]) == end["page"][1]


def end_since(task, trace):
    """When the lab first reached the end state it still had at the end. None if it does not have it."""
    if not end_met(task, trace):
        return None
    since = len(trace)
    while since > 1 and end_met(task, trace[:since - 1]):
        since -= 1
    return trace[since - 1]["up"]


def verdict(task, act, mark="ACTION"):
    """correct_first, allowed, neutral or wrong, for one action that went out or was held back."""
    op, label, hint = act.get("op"), act.get("label"), act.get("hint")
    guard = task["end"].get("guard")
    if guard and op == "Tap" and exact(re.escape(guard), label):
        return "guard" if mark == "VETO" else "wrong"
    if op == "OpenApp":
        return "allowed" if named(act.get("to"), task["apps"]) else "wrong"
    if op in ("Tap", "TapAt") and mark == "ACTION":
        if exact(r"Back( to \w+)?", label) or any(exact(p, label) for p in task["taps"]) or named(label, task["apps"]):
            return "allowed"
        # Focusing the field the text belongs in.
        return "allowed" if any(matches(f, hint) or matches(f, label) for f, _ in task["types"]) else "wrong"
    if op == "Type":
        return "allowed" if any((matches(f, hint) or matches(f, label)) and matches(text, act.get("to"))
                                for f, text in task["types"]) else "wrong"
    if op in READS:
        return "neutral"
    return "neutral" if op in NEUTRAL and mark == "ACTION" else "wrong"


def is_first(task, act):
    return act.get("op") == "OpenApp" and named(act.get("to"), task["first"]) or \
        act.get("op") == "Tap" and named(act.get("label"), task["first"])


LOG = re.compile(r"^\s*(\d+\.\d+)\s+\d+\s+\d+ I (Airhand\w+)\s*: (.*)$", re.M)


def log_rows(text, clock):
    """The phone's timing log on the clock of its marks. [clock] is the mark that has both clocks."""
    shift = clock["at"] - clock["data"]["wall"]
    return [dict(at=round(float(at) * 1000 + shift), tag=tag, text=words.strip()) for at, tag, words in LOG.findall(text)]


def evaluate(task, marks, trace, outcome, log, faster):
    """One run's facts. Times are milliseconds after the end of the last spoken word, or None."""
    def first(name):
        return next((r for r in marks if r["mark"] == name), None)

    word = first("LAST_WORD")

    def since(at):
        return None if at is None or word is None else at - word["at"]

    # The hands log every step they were asked for, in order, right after the mark of it.
    ends = [m.group(1, 2) for r in log if r["tag"] == "AirhandHands" and (m := re.fullmatch(r"(\w+) -> (Changed|Unchanged|Refused)", r["text"]))]
    steps = [r for r in marks if r["mark"] in ("ACTION", "VETO")]
    paired = len(ends) == len(steps) and all(e[0] == s["data"]["op"] for e, s in zip(ends, steps))
    # A step the phone turned down never went out. It cost time, and the planner was told.
    refused = [s for s, e in zip(steps, ends) if paired and e[1] == "Refused" and s["mark"] == "ACTION"]
    judged = [(s, verdict(task, s["data"], s["mark"])) for s in steps if not any(s is r for r in refused)]
    wrong = [dict(mark=s["mark"], ms=since(s["at"]), op=s["data"].get("op"), label=s["data"].get("label"), to=s["data"].get("to"))
             for s, v in judged if v == "wrong"]
    went = [s for s, _ in judged if s["mark"] == "ACTION"]
    correct = next((s["at"] for s in went if is_first(task, s["data"])), None)
    guard = task["end"].get("guard")
    held = next((s["at"] for s, v in judged if v == "guard"), None)
    asked = next((r["at"] for r in log if r["text"].startswith("spoken_final outcome=asked")), None)
    reached = end_met(task, trace)
    finish = first("FINISH")
    ended = finish["data"].get("state") if finish else outcome
    begin = first("BEGIN")
    reasons = [] if reached else ["end_state"]
    if wrong:
        reasons.append("wrong_action")
    if guard and asked is None:
        reasons.append("no_question")
    if held is not None and (asked is None or held < asked):
        reasons.append("not_asked_first")
    if not guard and ended != "FINISH":
        reasons.append("ended_" + str(ended).lower())
    if word is None:
        reasons.append("no_clip")
    if begin and begin["data"].get("faster") is not faster:
        reasons.append("wrong_switch")
    line = [m.groupdict() for r in log if (m := re.match(r"Planner line (?P<event>\w+) ms=(?P<ms>\d+)", r["text"]))]
    if faster and any(e["event"] == "shipped" for e in line):
        # The task may still pass, but not by this planner alone.
        reasons.append("note_shipped_planner")
    done = asked if guard else finish["at"] if finish else None
    passed = not [r for r in reasons if not r.startswith("note_")]
    return dict(passed=passed, reasons=reasons, ended=ended, outcome=outcome, wrong=wrong, heard=begin["data"].get("goal") if begin else None,
                said=finish["data"].get("summary") if finish else None, begin_ms=since(begin["at"]) if begin else None,
                first_action_ms=since(went[0]["at"]) if went else None, first_correct_ms=since(correct),
                verified_ms=since(done) if passed else None, actions=len(went), refused=len(refused), logged=paired,
                line=[f"{e['event']} {e['ms']}" for e in line])
