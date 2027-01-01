"""One run of Map an app on an emulator, with the questions sent from this Mac: the key stays here, every request goes through the shared
ledger, and after --most of them nothing more is sent. Nothing is retried.

  python3 tools/map_relay.py --serial emulator-5598 --app "Amazon Shopping" --most 22 --cap 0.5 --file <rows> --paid

--pay after,write --pay-most 6 --open <names> sends only those questions, on a way through the app that is chosen here.
Without --paid it answers by itself and sends nothing: every control is "unsure", so only tabs are opened. The rows hold what was asked and
answered, with the words of the pages: keep them private. Only on an emulator, never on a real phone.
"""
import argparse
import json
import re
import subprocess
import sys
import time
from pathlib import Path

APP = "dev.airhand.phone.testbed"
FOLDER = "files/map-relay"


class Lab:
    def __init__(self, serial):
        if not re.fullmatch(r"emulator-\d+", serial):
            raise SystemExit("Only on an emulator")
        self.serial = serial

    def adb(self, *args, data=None):
        return subprocess.run(["adb", "-s", self.serial, *args], input=data, capture_output=True, timeout=60).stdout.decode("utf-8", "replace")

    def say(self, what, words=""):
        self.adb("shell", f"am broadcast -a dev.airhand.phone.CALL_LAB -n {APP}/dev.airhand.phone.CallLab --es do {what} --es words '{words}'")

    def asks(self):
        return sorted(n[:-4] for n in self.adb("shell", f"run-as {APP} ls {FOLDER} 2>/dev/null").split() if n.endswith(".ask"))

    def read(self, name):
        return self.adb("exec-out", f"run-as {APP} cat {FOLDER}/{name}.ask")

    def answer(self, name, lines):
        self.adb("shell", f"run-as {APP} sh -c 'cat > {FOLDER}/{name}.part && mv {FOLDER}/{name}.part {FOLDER}/{name}.answer'", data="\n".join(lines).encode())

    def log(self):
        return self.adb("logcat", "-d", "-v", "raw", "-s", "AirhandTiming", "AirhandCallLab")


def events(text, tokens=(10, 10), stop="end_turn"):
    """What the provider's stream comes down to."""
    line = lambda e: json.dumps(e, ensure_ascii=False)
    return [line({"type": "message_start", "message": {"id": "relay", "usage": {"input_tokens": tokens[0], "output_tokens": 1}}}),
            line({"type": "content_block_delta", "delta": {"type": "text_delta", "text": text}}),
            line({"type": "message_delta", "delta": {"stop_reason": stop}, "usage": {"output_tokens": tokens[1]}}), '{"type":"message_stop"}']


def question(packet):
    """Which of the app's questions this is, by its text."""
    texts = Path(__file__).resolve().parents[1] / "phone/src/main/resources/map"
    return next((p.stem for p in texts.glob("*.txt") if p.read_text(encoding="utf-8").strip() == packet["system"][0]["text"]), None)


def free(packet, open_=(), basket=""):
    """[open_]: beginnings of the names that are called harmless. [basket]: the one name that is said to fill the basket, else none is."""
    kind, words = question(packet), packet["messages"][0]["content"][-1]["text"]
    if kind == "sort":
        return {"controls": [dict(page=1, n=c["n"], does="basket" if basket and c["label"] == basket else "opens" if c["label"].startswith(open_ or ("\0",)) else "unsure", worth="some") for c in json.loads(words)[0]["controls"]]}
    if kind == "look":
        return {"controls": [dict(page=1, n=1, shows="", leaves="nothing" if words.partition("“")[2].startswith(open_ or ("\0",)) else "unclear")]}
    if kind == "basket":
        return {"controls": [dict(page=1, n=1, shows="", at_once="no" if basket and f"“{basket}”" in words else "unclear")]}
    if kind == "after":
        return dict(why="", what="unclear")
    return {"addresses": []} if kind == "addresses" else {"pages": []}


def narrowed(text, packet, never):
    """The model's answer, with "unsure" for entries whose names begin like [never]. It only ever takes an "opens" away."""
    try:
        answer, asked = json.loads(text), {c["n"]: c for c in json.loads(packet["messages"][0]["content"][-1]["text"])[0]["controls"]}
        for one in answer["controls"]:
            if one["does"] == "opens" and asked[one["n"]]["label"].startswith(never):
                one["does"] = "unsure"
        return json.dumps(answer, ensure_ascii=False)
    except (KeyError, TypeError, ValueError):
        return text


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--app", required=True, help="its name on the phone")
    parser.add_argument("--most", type=int, default=22)
    parser.add_argument("--cap", type=float, default=0.5, help="USD for all runs of this tool so far")
    parser.add_argument("--file", type=Path, required=True)
    parser.add_argument("--brief", action="store_true", help="only the first address of the map that is there, one entry and the basket")
    parser.add_argument("--slow", type=int, default=1, help="how many times longer the run may take than on a phone")
    parser.add_argument("--minutes", type=float, default=13)
    parser.add_argument("--open", default="", help="without --paid: beginnings of names that are called harmless, separated by |")
    parser.add_argument("--basket", default="", help="without --paid: the exact name of the button that fills the basket. It is then pressed once")
    parser.add_argument("--never", default="", help="with --paid: beginnings of names that count as unsure whatever the model says, separated by |")
    parser.add_argument("--paid", action="store_true")
    parser.add_argument("--pay", default="", help="with --paid: only these questions go to the model, such as after,write; the others are answered as without --paid")
    parser.add_argument("--pay-most", type=int, default=0, help="with --pay: how many of them at most. --most is then only what the phone may ask")
    args = parser.parse_args()
    if args.pay and not (args.paid and args.pay_most):
        parser.error("--pay needs --paid and --pay-most")
    lab, sent, done = Lab(args.serial), 0, set()
    if args.paid:
        import map_sort
        import skills_measure as sm
        sm.TASK = "map-relay-"
        purse, line = sm.Purse(args.cap, args.pay_most or args.most), map_sort.Line()
        line.body = lambda packet, most, skills=None: (setattr(line, "most", most), setattr(line, "pictures", sum(c["type"] == "image" for c in packet["messages"][0]["content"])),
                                                       json.dumps(packet, ensure_ascii=False, separators=(",", ":")).encode())[2]
    lab.adb("logcat", "-c")
    lab.say("map-relay", f"{args.most} {args.slow} {'brief' if args.brief else ''}".strip())
    time.sleep(1.5)
    lab.say("map-start", args.app)
    end = time.monotonic() + args.minutes * 60
    with args.file.open("a", encoding="utf-8") as rows:
        while time.monotonic() < end:
            for name in lab.asks():
                if name in done:
                    continue
                done.add(name)
                packet = json.loads(lab.read(name))
                kind = question(packet)
                if kind is None:
                    raise SystemExit("Not one of the app's questions. Nothing was sent.")
                row = dict(name=name, question=kind, asked=packet["messages"][0]["content"][-1]["text"])
                if args.paid and (not args.pay or kind in args.pay.split(",")):
                    try:
                        reply = purse.call(line, packet, packet["max_tokens"])
                    except Exception as problem:
                        print(name, kind, "no answer:", str(problem)[:160], flush=True)
                        lab.answer(name, ['{"type":"error","status":400,"error":{"type":"relay"}}'])
                        continue
                    sent += 1
                    never = tuple(filter(None, args.never.split("|")))
                    lab.answer(name, events(narrowed(reply["text"], packet, never) if never and kind == "sort" else reply["text"], (reply["input"], reply["output"]), reply["status"]))
                    row |= dict(answer=reply["text"], usd=reply["usd"], seconds=round(reply["whole"], 1), input=reply["input"], output=reply["output"])
                    print(name, kind, f"{reply['whole']:.1f} s, {reply['input']} in, {reply['output']} out, USD {reply['usd']:.4f}", flush=True)
                else:
                    row["answer"] = json.dumps(free(packet, tuple(filter(None, args.open.split("|"))), args.basket))
                    lab.answer(name, events(row["answer"]))
                    print(name, kind, "answered for free", flush=True)
                rows.write(json.dumps(row, ensure_ascii=False) + "\n")
                rows.flush()
            log = lab.log()
            if "Map run end=" in log or "map started=false" in log:
                print(*(l for l in log.splitlines() if "Map press " in l or "Map run end=" in l or "map started=false" in l), sep="\n")
                break
            time.sleep(.15)
        else:
            print("Stopped after", args.minutes, "minutes")
    lab.adb("logcat", "-c")
    lab.say("map-result")
    time.sleep(3)
    state = json.loads(lab.adb("exec-out", f"run-as {APP} cat files/map-result.json") or "{}")
    with args.file.open("a", encoding="utf-8") as rows:
        rows.write(json.dumps(dict(trace=state.get("trace")), ensure_ascii=False) + "\n")
    print("Pressed, in this order:", *(f"\n  {n + 1}. {name}" for n, name in enumerate(state.get("pressed", []))), sep="")
    print("\non the card:", state.get("notes"))
    print("\n" + str(state.get("map")))
    print(f"{sent} paid requests" + (f", USD {purse.spent() / 1e6:.4f} so far" if args.paid else ""))


if __name__ == "__main__":
    main()
