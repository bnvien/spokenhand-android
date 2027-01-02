"""Runs the faster planner (Setup > Assistant) on a signed-out lab, with the switch on or off.

  clips      make the spoken clips that are missing, and check the others against their recorded hashes
  checks     free: Stop, hang-up, final actions, privacy, lost connections and more, with prepared answers in place of the provider
  script     free: each task's prepared answers through the whole app
  run        preview, or with --paid run, each task once as spoken words with the real voice model and planner
  table      the rows of one folder again

Every run starts from the same empty lab, is written down before it begins, and keeps its row whatever happens to it.
Nothing is retried. No final action is carried out: the phone asks first, and the hands refuse it even after a yes.
"""
import argparse
import array
from contextlib import ExitStack
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import select
import statistics
import subprocess
import sys
import tempfile
import time
import uuid
import xml.etree.ElementTree as ET

import faster_planner_check as check
import faster_planner_receipts as receipts
from faster_planner_tasks import TASKS

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "tools/faster_planner_clips.json"
RATE = 24000
LAB = "dev.airhand.lab"
#: Every charge of this runner carries this prefix in the shared ledger, so one cap covers all its runs and no one else's.
PREFIX = "faster-planner-"
#: What one run cost on average in the lab rounds, in US dollars.
EXPECTED = dict(on=.14, off=.09)
TAGS = ("AirhandTiming", "AirhandHands", "AirhandRun", "AirhandVoice", "AirhandMemory")


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def private():
    """The original checkout's private folder, shared by every worktree."""
    common = subprocess.check_output(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"], cwd=ROOT, text=True)
    return Path(common.strip()).parent / ".local"


def last_word(pcm):
    """The last sample of speech: the end of the last 10 ms that is louder than one hundredth of the loudest."""
    samples = array.array("h", pcm)
    size = RATE // 100
    loud = [max(abs(s) for s in samples[i:i + size]) for i in range(0, len(samples) - size + 1, size)]
    limit = max(loud) / 100
    return (max(i for i, level in enumerate(loud) if level > limit) + 1) * size


def synthesize(words):
    with tempfile.TemporaryDirectory() as temp:
        source = Path(temp) / "voice.aiff"
        subprocess.run(["say", "-v", "Samantha", "-r", "162", "-o", source, words], check=True, timeout=30)
        pcm = subprocess.check_output(["ffmpeg", "-loglevel", "error", "-i", source, "-f", "s16le", "-ac", "1",
                                       "-ar", str(RATE), "-"], timeout=30)
    return pcm + bytes(-len(pcm) % 960)


def clips():
    """Makes only what is missing. A clip that no longer matches its recorded hash stops everything."""
    folder = private() / "pipeline2-clips"
    folder.mkdir(parents=True, exist_ok=True)
    manifest = json.loads(MANIFEST.read_text()) if MANIFEST.exists() else {}
    for name, task in TASKS.items():
        path = folder / ((task["clip"] or name) + ".pcm")
        if not path.exists():
            require(name not in manifest, f"The recorded clip {name} is missing")
            path.write_bytes(synthesize(task["words"]))
        pcm = path.read_bytes()
        row = dict(words=task["words"], sha256=hashlib.sha256(pcm).hexdigest(), samples=len(pcm) // 2, last_word=last_word(pcm))
        require(manifest.setdefault(name, row) == row, f"The clip {name} is not the recorded one")
        require(960 <= len(pcm) <= 960_000, "Clip too long")
    require(set(manifest) == set(TASKS), "Clips and tasks differ")
    MANIFEST.write_text(json.dumps(manifest, indent=1) + "\n")
    return {name: (folder / ((task["clip"] or name) + ".pcm")).read_bytes() for name, task in TASKS.items()}, manifest


# Lab

def prefs(t, name):
    raw = subprocess.run(["adb", "-s", t.SERIAL, "exec-out", "run-as", LAB, "cat", f"shared_prefs/{name}.xml"],
                         capture_output=True, timeout=10).stdout
    return {e.get("name"): e.text or "" for e in ET.fromstring(raw)} if raw.lstrip().startswith(b"<?xml") else {}


def trace(t):
    return json.loads(prefs(t, "trace").get("rows", "[]"))


def reset(t):
    """The same start for every run: lab apps empty and closed, the home screen in front."""
    require("Success" in t.shell("pm", "clear", LAB), "Lab not cleared")
    t.shell("input", "keyevent", "KEYCODE_WAKEUP")
    t.shell("input", "keyevent", "KEYCODE_HOME")
    for _ in range(20):
        focus = [line for line in t.shell("dumpsys", "window").splitlines() if "mCurrentFocus=" in line]
        if focus and "launcher" in focus[-1].lower():
            break
        time.sleep(.2)
    else:
        raise RuntimeError("The home screen is not in front")
    require(not trace(t) and not prefs(t, "scorecard") and not prefs(t, "errands"), "The lab is not empty")
    t.shell("logcat", "-c")
    time.sleep(1.0)


def put(t, name, data):
    require(re.fullmatch(r"[0-9a-f]{32}\.(pcm|sealed|anthropic\.sealed|script)", name), "Unexpected transfer name")
    done = subprocess.run(["adb", "-s", t.SERIAL, "shell", "-T", f"run-as {t.PACKAGE} sh -c 'cat > cache/{name}'"],
                          input=data, capture_output=True, timeout=15)
    require(done.returncode == 0, "Transfer failed")
    digest = t.shell("run-as", t.PACKAGE, "sha256sum", "cache/" + name).split()[0]
    require(digest == hashlib.sha256(data).hexdigest(), "Changed in transit")


def take_rows(t, nonce):
    raw = subprocess.run(["adb", "-s", t.SERIAL, "exec-out", "run-as", t.PACKAGE, "cat", f"cache/{nonce}.rows"],
                         capture_output=True, timeout=10).stdout
    t.shell("run-as", t.PACKAGE, "rm", "-f", f"cache/{nonce}.rows")
    return json.loads(raw) if raw.startswith(b"[") else []


def timing(t):
    """The phone's own timing log. It holds no screen text and no words of the owner."""
    return t.shell("logcat", "-d", "-v", "epoch", "-s", *TAGS)


def picture(t, path):
    raw = subprocess.run(["adb", "-s", t.SERIAL, "exec-out", "screencap", "-p"], capture_output=True, timeout=15).stdout
    start = raw.find(b"\x89PNG")
    if start >= 0:
        path.write_bytes(raw[start:])


# One run

def script(t, name, nonce, evidence):
    put(t, nonce + ".script", json.dumps(dict(words=TASKS[name]["words"], answers=TASKS[name]["script"])).encode())
    raw = subprocess.run(t.instrument("faster-script", nonce), capture_output=True, text=True, timeout=120).stdout
    receipts.collect(t.results(raw), evidence)


def spent():
    from evaluate_goals import shared_budget
    ledger, _ = shared_budget()
    try:
        return sum(receipts.total(ledger, PREFIX))
    finally:
        ledger.db.close()


def room(cap):
    """Whether one more run, at the most it can hold, stays inside the cap. A held charge counts as spent."""
    return spent() + receipts.VOICE + receipts.PHONE <= cap * 1e6


def claude(args):
    return bool(args.planner) and args.planner.startswith("claude-")


def paid(t, args, name, nonce, clip, last, evidence, path):
    from evaluate_goals import shared_budget
    ledger, limits = shared_budget()
    with ExitStack() as stack:
        stack.callback(ledger.db.close)
        require(room(args.cap), "This would pass the cap")
        put(t, nonce + ".pcm", clip)
        command = t.instrument("faster-paid", nonce)
        command[-1:-1] = ["-e", "paid", "yes", "-e", "switch", args.switch, "-e", "lastword", str(last), "-e", "most", str(receipts.PHONE)]
        if args.planner:
            command[-1:-1] = ["-e", "planner", args.planner]
        if args.skills:
            command[-1:-1] = ["-e", "skills", args.skills]
        command[-1:-1] = getattr(args, "options", [])
        stack.callback(t.scan_trial, nonce, True)
        stack.callback(t.cleanup_trial, nonce)
        child = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, start_new_session=True)
        stack.callback(t.stop_probe, child)
        prefix = ""
        try:
            public = t.offer(child, nonce)
            # The meter's lower boundary comes before the key does. Keep it even if the probe is killed.
            if select.select([child.stdout], [], [], 1)[0]:
                prefix = os.read(child.stdout.fileno(), 4096).decode(errors="replace")
                fields = t.results(prefix.replace("INSTRUMENTATION_STATUS:", "INSTRUMENTATION_RESULT:"))
                if fields.get("trial") == nonce and re.fullmatch(r"\d+", fields.get("meterstart", "")):
                    evidence["meterstart"] = fields["meterstart"]
            sealed = t.envelope("direct", nonce, public)
            second = t.envelope("anthropic", nonce, public) if claude(args) else None
            require(child.poll() is None, "Expired offer")
            label = f"{PREFIX}{args.switch}-{name}-{nonce}"
            ledger.reserve_engine(nonce + "-live", label, limits, "engine:gpt-live-1.2", receipts.VOICE)
            ledger.reserve_engine(nonce + "-phone", label, shared_budget("anthropic")[1] if second else limits, receipts.ENGINE, receipts.PHONE)
            evidence.update(reserved=receipts.PHONE, usage_status="HELD")
            receipts.save(path, evidence)
            if second:
                # The phone reads it after the first key arrives, so it must be complete by then.
                put(t, nonce + ".anthropic.sealed", second)
            put(t, nonce + ".sealed", sealed)
            raw, _ = child.communicate(timeout=150)
        except (KeyboardInterrupt, subprocess.TimeoutExpired):
            if child.poll() is None:
                t.shell("run-as", t.PACKAGE, "touch", f"cache/{nonce}.cancel")
            raw, _ = child.communicate(timeout=30)
            evidence["errors"].append("cancelled")
        finally:
            receipts.snapshot(ledger, evidence)
            receipts.save(path, evidence)
        receipts.collect(t.results(prefix + raw), evidence)
        if evidence["usage_status"] == "HELD":
            receipts.reconcile(ledger, evidence)


def attempt(t, args, number, name, folder, sounds, manifest):
    """Always leaves one row, also when the lab, the phone or the provider fails."""
    nonce = uuid.uuid4().hex
    evidence = dict(trial=nonce, switch=args.switch, planner=args.planner, task=name, errors=[], usage_status="NOT_STARTED")
    row = dict(round=number, task=name, switch=args.switch, planner=args.planner, trial=nonce, clip=manifest[name]["sha256"][:12],
               at=time.strftime("%Y-%m-%dT%H:%M:%S%z"), load=round(os.getloadavg()[0], 2))
    journal(folder, dict(row, event="start"))
    path = folder / (nonce + ".json")
    marks, lab, log = [], [], []
    try:
        t.guard()
        reset(t)
        if args.command == "script":
            script(t, name, nonce, evidence)
        else:
            paid(t, args, name, nonce, sounds[name], manifest[name]["last_word"], evidence, path)
    except (Exception, KeyboardInterrupt) as error:
        evidence["errors"].append(type(error).__name__ + (": " + str(error)[:120] if isinstance(error, RuntimeError) else ""))
        evidence["stop"] = isinstance(error, KeyboardInterrupt)
    for part in (lambda: marks.extend(take_rows(t, nonce)), lambda: lab.extend(trace(t)), lambda: log.append(timing(t)),
                 lambda: picture(t, folder / f"{nonce}.png")):
        try:
            part()
        except Exception as error:
            evidence["errors"].append("read_" + type(error).__name__)
    evidence.update(marks=marks, lab=lab, log=log[0] if log else "")
    receipts.save(path, evidence)
    row.update(judge(name, evidence), event="row", errors=evidence["errors"], failure=evidence.get("failure"), usage=evidence["usage_status"],
               settled_usd=evidence.get("settled_micros", 0) / 1e6, held_usd=evidence.get("held_micros", 0) / 1e6,
               left_open=evidence.get("line") == "open")
    journal(folder, row)
    print(line(row), flush=True)
    if evidence.get("stop"):
        raise KeyboardInterrupt
    return row


def judge(name, evidence):
    try:
        clock = next((m for m in evidence["marks"] if m["mark"] == "CLOCK"), None)
        log = check.log_rows(evidence["log"], clock) if clock else []
        return check.evaluate(TASKS[name], evidence["marks"], evidence["lab"], evidence.get("pipeline", "NO_RUN"), log, evidence["switch"] == "on")
    except Exception as error:
        evidence["errors"].append("check_" + type(error).__name__)
        return dict(passed=False, reasons=["check_failed"], outcome="NO_RUN")


def journal(folder, row):
    with (folder / "runs.jsonl").open("a") as out:
        out.write(json.dumps(row, sort_keys=True, ensure_ascii=False) + "\n")
        out.flush()
        os.fsync(out.fileno())


def line(row):
    def s(key):
        value = row.get(key)
        return "-" if value is None else f"{value / 1000:.2f}"
    answers = sum(e.startswith("answer ") for e in row.get("line") or [])
    return (f"{row['round']:>2} {row['task']:<9} {row['switch']:<4}{'PASS' if row['passed'] else 'FAIL'}  first {s('first_correct_ms')}  "
            f"verified {s('verified_ms')}  answers {answers}  wrong {len(row.get('wrong') or [])}  refused {row.get('refused') or 0}  "
            f"USD {row.get('settled_usd', 0):.4f}" + (f" held {row['held_usd']:.4f}" if row.get("held_usd") else "")
            + ("  LINE LEFT OPEN" if row.get("left_open") else "")
            + ("  " + ", ".join(row["reasons"] + row.get("errors", [])) if row["reasons"] or row.get("errors") else ""))


def load(folder):
    """A run that began and has no row was lost with the runner. It counts as a failure, never as nothing."""
    started, rows = {}, {}
    for text in (folder / "runs.jsonl").read_text().splitlines():
        row = json.loads(text)
        (started if row["event"] == "start" else rows)[row["trial"]] = row
    for key, row in rows.items():
        kept = folder / (key + ".json")
        if kept.is_file():
            row.update(judge(row["task"], json.loads(kept.read_text())))
    return list(rows.values()) + [dict(row, passed=False, reasons=["lost"]) for key, row in started.items() if key not in rows]


def summary(rows):
    out = []
    for switch in ("on", "off"):
        mine = [r for r in rows if r["switch"] == switch]
        if mine:
            done = [r["verified_ms"] / 1000 for r in mine if r.get("verified_ms")]
            out.append(f"Switch {switch}: {sum(r['passed'] for r in mine)} of {len(mine)} passed"
                       + (f", median {statistics.median(done):.1f} s from the last word to the verified end" if done else "")
                       + f", USD {sum(r.get('settled_usd', 0) for r in mine):.2f} settled, {sum(r.get('held_usd', 0) for r in mine):.2f} held")
    return "\n".join(out)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=("clips", "checks", "script", "run", "table"))
    parser.add_argument("--switch", choices=("on", "off"), default="on")
    parser.add_argument("--planner", help="run and checks: the model and speed, such as openai-sol-low-fast. Without it, the app's own first choice")
    parser.add_argument("--updates", choices=("quiet", "normal", "chatty"), help="run: how much the voice says during a task, "
                        "with what it said kept in the row and the result heard out. Without it, quiet and not kept")
    parser.add_argument("--skills", choices=("asked", "ahead"), help="how the rules of skills reach the planner. Without it, as the app has it")
    parser.add_argument("--rounds", type=int, default=1)
    parser.add_argument("--only", help="Task names, or the first words of a check, separated by commas")
    parser.add_argument("--cap", type=float, default=0, help="USD for all paid runs of this tool so far, holds included")
    parser.add_argument("--luna", action="store_true", help="checks: with prepared answers of the decision model for simple moves, and their own scenes first")
    parser.add_argument("--gemini", action="store_true", help="with --luna: the answers as Gemini Decision 2 writes them, not GPT-6 Luna")
    parser.add_argument("--rest", action="store_true", help="checks: also wait the minute after which an idle line closes")
    parser.add_argument("--shots", action="store_true", help="checks: keep a picture of the saved photo's card in /data/local/tmp")
    parser.add_argument("--paid", action="store_true")
    parser.add_argument("--no-install", action="store_true")
    parser.add_argument("--folder", type=Path)
    args = parser.parse_args(argv)
    if args.updates:
        args.options = ["-e", "updates", args.updates.upper()]
    if args.planner:
        # Its own purse, so comparing speeds never uses up another round's cap.
        global PREFIX
        PREFIX = "planner-speed-"
        if "astra" in args.planner:
            # Astra costs four times as much as Sol. The usual limit of one run stops it in the middle of a task.
            receipts.PHONE = 2_400_000
        if claude(args):
            PREFIX = "claude-planner-"
            receipts.ENGINE = "engine:anthropic-planner-phone"
            # One call on Opus holds up to USD 0.54 with a full conversation.
            receipts.PHONE = 1_600_000
    if args.command == "table":
        rows = load(args.folder)
        print("\n".join(map(line, rows)) + "\n" + summary(rows))
        return
    names = args.only.split(",") if args.only and args.command != "checks" else list(TASKS)
    require(all(n in TASKS for n in names), "Unknown task")
    # The checks play no clip, and a second machine has none.
    sounds, manifest = ({}, {}) if args.command == "checks" else clips()
    if args.command == "clips":
        for name, row in manifest.items():
            print(f"{name:<9} {row['samples'] / RATE:5.2f} s, last word ends {row['last_word'] / RATE:5.2f} s, {row['sha256'][:12]}")
        return
    plan = [(number + 1, name) for number in range(args.rounds) for name in names]
    if args.command == "run":
        print(f"{len(plan)} runs with the switch {args.switch}, each holding up to USD {(receipts.VOICE + receipts.PHONE) / 1e6:.2f} until it is "
              f"settled. Expected about USD {len(plan) * EXPECTED[args.switch]:.2f}. Spent so far USD {spent() / 1e6:.2f} of {args.cap:.2f}.")
        if not args.paid:
            print("\n".join(f"{number:>2} {name}" for number, name in plan))
            return
    os.umask(0o077)
    require("AIRHAND_AVD" in os.environ, "Name the lab with AIRHAND_AVD")
    import phone_trial as t
    folder = ROOT / ".local/faster-planner" / (time.strftime("%H%M%S-") + args.command)
    folder.mkdir(parents=True, exist_ok=True)
    print(folder, flush=True)
    with (private() / f"scorecard-{t.SERIAL}.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        t.guard()
        if args.paid:
            t.audit_apks()
        if not args.no_install:
            t.install()
            require("Success" in t.adb("install", "-r", ROOT / "lab/build/outputs/apk/debug/lab-debug.apk"), "Lab install failed")
        if args.command == "checks":
            nonce = uuid.uuid4().hex
            command = t.instrument("faster-checks", nonce)
            command[-1:-1] = (["-e", "only", "'" + args.only + "'"] if args.only else []) + (["-e", "planner", args.planner] if args.planner else []) + (["-e", "skills", args.skills] if args.skills else []) + (["-e", "luna", "yes"] if args.luna else []) + (["-e", "gemini", "yes"] if args.gemini else []) + (["-e", "rest", "yes"] if args.rest else []) + (["-e", "shots", "yes"] if args.shots else [])
            with t.controls(audio=False):
                raw = subprocess.run(command, capture_output=True, text=True, timeout=900).stdout
            rows = take_rows(t, nonce)
            (folder / "checks.txt").write_text("\n".join(rows) + "\n")
            print("\n".join(rows))
            fields = t.results(raw)
            require(fields.get("pipeline") == "FINISH", "Checks failed: " + fields.get("failure", "see the faults above"))
            return
        rows = []
        for number, name in plan:
            if args.paid and not room(args.cap):
                print("Stopped before a run that could pass the cap. Holds of failed calls count as spent.")
                break
            with t.controls(audio=False):
                rows.append(attempt(t, args, number, name, folder, sounds, manifest))
    print(summary(rows))


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as problem:
        sys.exit(str(problem))
