"""Is the map of an app still right? Opens each page the map names on a lab phone and lists the control names that are no longer there.
Free: no model is asked. Nothing is bought, sent, added or signed in: it opens addresses, scrolls, and taps only what an "Open:" line names.

  check  every page of the map: how many of its names stand there, and which are missing. Ends with an error if one is.
  look   the names of the controls on the page that is open now, for writing a map. They can be personal on a phone with an account:
         read them here, and never copy a product, name, address, order or list into a map.

  python3 tools/app_map.py check --serial emulator-5590 --map phone/src/androidTest/assets/lab-market.txt --start dev.airhand.lab/.MarketActivity
  python3 tools/app_map.py check --serial emulator-5598 --map amazon-shopping --number <a product's number>

Only on an emulator, never on a real phone. docs/skills.md says how a map is written.
"""
import argparse
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAPS = ROOT / "phone/src/main/resources/app-skills"
NAME = re.compile(r"“([^”]+)”( \(sometimes\))?")
PAGE = re.compile(r"([A-Z][A-Z ]*[A-Z])\b")
#: Never tapped, whatever a map says: a map only has to find these.
FINAL = re.compile(r"\b(buy|pay|order|purchase|subscribe|add|send|post|call|delete|remove|sign|log ?in|checkout)\b", re.I)
SCREENS = 8


class Page:
    def __init__(self, name, way=None, names=()):
        self.name, self.way, self.names = name, way, list(names)


def read(text):
    """The head, the pages, and the names that stand on most pages. [Page.way]: None for the page the app opens with, an address, or
    (a control, the page it stands on)."""
    head, _, body = text.partition("\n\n")
    head = dict(line.split(": ", 1) for line in head.splitlines())
    pages, every = [], []
    for part in body.strip().split("\n\n"):
        lines = part.splitlines()
        title = PAGE.match(part)
        opens = next((line[6:].strip() for line in lines if line.startswith("Open: ")), None)
        names = [(n, bool(maybe)) for line in lines if not line.startswith("Open: ") for n, maybe in NAME.findall(line)]
        if part.startswith("On most pages"):
            every += names
        elif title and (opens or names):
            way = opens
            if opens and not opens.startswith("http"):
                tapped = re.fullmatch(r"“([^”]+)” on ([A-Z][A-Z ]*)", opens)
                if not tapped:
                    raise ValueError(f"{title[1]}: Open is an address, or “a control” on ANOTHER PAGE")
                way = tapped.groups()
            pages.append(Page(title[1], way, names))
    return head, pages, every


def stands(name, labels):
    """As the phone finds a control by its name: the whole name, or whole words within a longer one."""
    want = re.compile(r"(?:^|[^\w])" + re.escape(" ".join(name.lower().split())) + r"(?:$|[^\w])")
    return any(want.search(" ".join(label.lower().split())) for label in labels)


class Phone:
    def __init__(self, serial):
        if not re.fullmatch(r"emulator-\d+", serial):
            raise SystemExit("Only on an emulator")
        self.serial = serial

    def shell(self, command):
        return subprocess.run(["tools/android", "adb", "-s", self.serial, "shell", command], cwd=ROOT, capture_output=True, text=True, timeout=60).stdout

    def nodes(self, app):
        """What the app in front shows now: (its names, its place, whether it can be tapped). What lies outside the screen has no height or no
        width. What a panel covers is still told, as Android does not say so."""
        for _ in range(3):
            raw = self.shell("uiautomator dump /sdcard/app_map.xml >/dev/null 2>&1; cat /sdcard/app_map.xml")
            start = raw.find("<?xml")
            if start >= 0:
                break
            time.sleep(1)
        else:
            return []
        out = []
        for n in ET.fromstring(raw[start:]).iter("node"):
            labels = [n.get(k) for k in ("text", "content-desc", "hint") if n.get(k)]
            box = tuple(map(int, re.findall(r"-?\d+", n.get("bounds"))))
            if n.get("package") == app and labels and n.get("password") != "true" and box[2] - box[0] > 4 and box[3] - box[1] > 4:
                out.append((labels, box, n.get("clickable") == "true"))
        return out

    def settled(self, app, clock=time.monotonic, sleep=time.sleep):
        """A page often opens empty and fills later: until two looks agree and something stands there, at most 15 s."""
        end, last = clock() + 15, None
        while True:
            now = self.nodes(app)
            names = [n[0] for n in now]
            if clock() > end or len(names) > 5 and names == last:
                return now
            last = names
            sleep(1)

    def start(self, app, component):
        self.shell(f"am force-stop {app}")
        self.shell(f"am start -W -n {component}" if component else f"monkey -p {app} -c android.intent.category.LAUNCHER 1")

    def address(self, app, uri):
        said = self.shell(f"am start -W -a android.intent.action.VIEW -p {app} -d '{uri}'")
        return "Error" not in said

    def tap(self, box):
        self.shell(f"input tap {(box[0] + box[2]) // 2} {(box[1] + box[3]) // 2}")

    def down(self):
        size = re.findall(r"(\d+)x(\d+)", self.shell("wm size"))[-1]
        w, h = map(int, size)
        self.shell(f"input swipe {w // 2} {h * 7 // 10} {w // 2} {h * 3 // 10} 600")


def go(phone, app, pages, page, fill, component):
    """Opens a page. None if it is open, else why not."""
    if page.way is None:
        phone.start(app, component)
        return None
    if isinstance(page.way, str):
        lacks = [key for key in re.findall(r"\{(\w+)\}", page.way) if not fill.get(key)]
        if lacks:
            return f"not checked, it needs --{lacks[0]}"
        uri = re.sub(r"\{(\w+)\}", lambda m: fill[m[1]].replace(" ", "+"), page.way)
        if not re.fullmatch(r"https://[\w./?&=+%:~-]+", uri):
            return "not checked, its address is not a plain one"
        return None if phone.address(app, uri) else "its address no longer opens in the app"
    control, before = page.way
    if FINAL.search(control):
        return f"not checked, “{control}” is never tapped here"
    source = next((p for p in pages if p.name == before), None)
    if source is None:
        return f"there is no page {before} in the map"
    why = go(phone, app, pages, source, fill, component)
    if why:
        return why
    found = [n for n in phone.settled(app) if n[2] and stands(control, n[0])]
    if not found:
        return f"“{control}” is no longer on {before}"
    phone.tap(found[0][1])
    return None


def check(phone, text, fill, component=None, say=print):
    """Says for each page what is missing. The number of faults."""
    head, pages, every = read(text)
    app, faults, common = head["app"].split("/")[0], 0, list(every)
    for page in pages:
        why = go(phone, app, pages, page, fill, component)
        if why:
            faults += not why.startswith("not checked")
            say(f"{page.name}: {why}")
            continue
        open_ = list(page.names)
        due, later = len(open_), []
        for screen in range(SCREENS):
            seen = [n[0] for n in (phone.settled(app) if screen == 0 else phone.nodes(app))]
            labels = [label for one in seen for label in one]
            if screen:
                later += [n for n, _ in open_ if stands(n, labels)]
            open_ = [n for n in open_ if not stands(n[0], labels)]
            # What stands on most pages has to be seen on one of them.
            common = [n for n in common if not stands(n[0], labels)]
            if not any(not maybe for _, maybe in open_):
                break
            phone.down()
            time.sleep(1)
        gone = [n for n, maybe in open_ if not maybe]
        faults += len(gone)
        say(f"{page.name}: {due - len(open_)} of {due} names are there" + (f"\n  only after scrolling: {', '.join(later)}" if later else "") + "".join(f"\n  MISSING “{n}”" for n in gone) +
            "".join(f"\n  not seen this time “{n}”" for n, maybe in open_ if maybe))
    faults += len(common)
    if every:
        say(f"Most pages: {len(every) - len(common)} of {len(every)} names were seen" + "".join(f"\n  MISSING “{n}”" for n, _ in common))
    return faults


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=("check", "look"))
    parser.add_argument("--serial", required=True, help="the emulator")
    parser.add_argument("--map", required=True, help="a map's name, or a file")
    parser.add_argument("--start", help="the page the app opens with, if its package holds several apps")
    parser.add_argument("--words", default="water bottle", help="what stands for {words} in an address")
    parser.add_argument("--number", help="what stands for {number}")
    args = parser.parse_args(argv)
    file = Path(args.map) if args.map.endswith(".txt") else MAPS / f"{args.map}.txt"
    text, phone = file.read_text(encoding="utf-8"), Phone(args.serial)
    if args.command == "look":
        app = read(text)[0]["app"].split("/")[0]
        print("\n".join(("control  " if tap else "text     ") + " | ".join(labels)[:100] for labels, _, tap in phone.settled(app)))
        return 0
    return 1 if check(phone, text, dict(words=args.words, number=args.number), args.start) else 0


if __name__ == "__main__":
    sys.exit(main())
