"""The chat on a lab emulator with a scripted planner, driven from the shell so that locks, a killed app and a restart are real.

  AIRHAND_AVD=Airhand_Lab2 tools/android python3 tools/chat_lab.py [--no-restart] [--page] [--search] [--typed] [--lookup] [--repairs] [--web] [--files] [--models] [--power] [--first] [--name] [--lists] [--shop] [--skills] [--instructions] [--language] [--goodbye]

Free: nothing is sent to a provider. It installs the debug app of this checkout, sets a PIN for its scenes and removes it again, and
deletes the lab chat's bubbles, the lab's saved conversations included. What is read back are counts and a hash, from the app's own log.
"""
import argparse
import fcntl
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

import lab_files
import skills_size

ROOT = Path(__file__).resolve().parents[1]
APP = "dev.airhand.phone.testbed"
SERIALS = {"Airhand_Lab": "emulator-5582", "Airhand_Lab2": "emulator-5586", "Airhand_Lab3": "emulator-5590", "Airhand_Lab4": "emulator-5594"}
SERVICE = APP + "/dev.airhand.phone.PhoneService"
PIN = "1234"
RECORDED = "Here is the Lodge 10.25 inch cast iron skillet (model L8SK3), with its helper handle and, in two shots, the store label."
NONE = "I found no fitting picture of that lamp."
OFFERS = ("Harlow Arc 5, Nordlicht: 49 credits with delivery, December 30, free returns\nHarlow Arc 5, Harlow Store: 52 credits, December 29\n"
          "Harlow Arc 5, Brightside Deals: 56 credits, only on January 6\nPim Fold 2, Nordlicht: 35 credits, about half the light\nLeft out: a renewed Arc 5 for 34, a copy by Harlo for 24")
NAMES = "Pebble lamp\nMeadow lantern\nHarbor Blue folding lamp"
failed = []


def adb(*args, timeout=120):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, timeout=timeout).stdout


def shell(command, timeout=120):
    return adb("shell", command, timeout=timeout)


def lab(what, words=""):
    shell(f"am broadcast -a dev.airhand.phone.CALL_LAB -n {APP}/dev.airhand.phone.CallLab --es do {what} --es words '{words}'")


def log():
    return adb("logcat", "-d", "-v", "raw", "-s", "AirhandCallLab", "AirhandMemory")


def wait(ready, limit=30, every=.1):
    """The one way these scenes wait: for the thing itself. Asks until [ready] says something true and gives that back. After a generous limit it gives the
    last answer, so the check behind it fails and says why. A slow phone waits longer and misses nothing.
    A pause that is itself the check stays a time.sleep and says so: a silence that ends dictation, or "nothing comes", which is only true after a while."""
    end = time.monotonic() + limit
    while True:
        now = ready()
        if now or time.monotonic() > end:
            return now
        time.sleep(every)


#: Goes on from one run to the next, because the answers of the last one can still be in the log.
asked = int(time.time())


def answer(what, line, limit=8, words=""):
    """Asks the lab with a number of its own, so that nothing in the log has to be deleted first, and gives the words behind that number."""
    global asked
    asked += 1
    lab(what, f"{asked}{words}")
    return wait(lambda: (re.findall(rf"^{line} {asked} (.*)$", log(), re.M) or [""])[-1], limit)


def facts():
    """The phone and its call as the app itself sees them: awake, locked, call, session (null without the service), busy, recordings."""
    return dict(re.findall(r"(\w+)=(\S+)", answer("state", "state")))


def still(other="", limit=20):
    """Waits until the app's page in front stands still, and says what it is. The app itself counts that (Still in LabPage.kt): it has Android's focus, and
    every word, place and choice on it was the same for 0.3 s and at least six pictures. [other]: and it looks no longer as it did with that sign."""
    return dict(part.split("=", 1) for part in answer("still", "still", limit + 5, f"|{other}|{limit}").split())


def does(command, limit=10):
    """Something that changes the app's page: waits until the page has changed and stands still again."""
    before = still().get("sign", "")
    shell(command)
    return still(before, limit)


def back():
    return does("input keyevent BACK")


def front():
    return shell("dumpsys activity activities | grep -m1 topResumed")


def focus():
    """The window that gets the keys."""
    return "".join(re.findall(r"mCurrentFocus=(.*)", shell("dumpsys window | grep mCurrentFocus")))


def home_screen():
    shell("input keyevent HOME")
    return wait(lambda: "launcher" in focus().lower(), 15)


def turned(command, limit=40):
    """Another look, fold, turn or size of the letters. Waits until Android has it, the screen is on again, and the app's page, if it is in front, was built for it."""
    shell(command)
    wants, page_wants = [], {}
    for how in re.findall(r"uimode night (yes|no)", command):
        wants.append("-night-" if how == "yes" else "-notnight-")
        page_wants["night"] = "true" if how == "yes" else "false"
    for how in re.findall(r"device_state state ([02])", command):
        wants.append("-sw411dp-" if how == "0" else "-sw701dp-")
    for how in re.findall(r"font_scale ([\d.]+)", command):
        page_wants["font"] = how
    turn = re.findall(r"user-rotation lock (\d)", command)

    def there():
        shell("input keyevent WAKEUP; wm dismiss-keyguard")
        now = shell("cmd activity get-config | head -1; dumpsys power | grep mWakefulness=; dumpsys window displays | grep -m1 mCurrentRotation")
        return all(w in now for w in wants) and "mWakefulness=Awake" in now and (not turn or f"mCurrentRotation=ROTATION_{int(turn[-1]) * 90}" in now)
    # Folding turns the screen off and on: it has to be on twice in a row.
    wait(lambda: there() and (time.sleep(.4) or there()), limit)
    if APP in focus():
        size = re.search(r"-w(\d+)dp-", shell("cmd activity get-config | head -1"))
        wait(lambda: (lambda now: all(now.get(k) == v for k, v in page_wants.items()) and now.get("wide") == size[1] and now.get("ok") == "true")(still()), limit)


def state(limit=8):
    """The chat as the app counts it."""
    adb("logcat", "-c")
    lab("chat-state")
    found = wait(lambda: re.findall(r"^chat state (.*)$", log(), re.M), limit)
    return dict(part.split("=", 1) for part in re.findall(r"\w+=(?:Thinking…|\S+)", found[-1])) if found else {}


def until(words, limit=30):
    return wait(lambda: words in log(), limit)


def done(what, words="", line="", limit=90):
    """Lets the lab do something and waits until it says that it is done, with this line."""
    before = log().count(line)
    lab(what, words)
    return wait(lambda: log().count(line) > before, limit)


def clear():
    """An empty chat, on the page too if it is in front."""
    done("chat-clear", line="chat cleared")
    if "ChatActivity" in front() or "SetupActivity" in front():
        wait(lambda: holds(2).get("loaded", "0") == "0", 15)
        still()


def hang_up():
    """Ends the call and waits until it is over: no session and no microphone."""
    lab("chat-hang-up")
    return over()


def over(limit=20):
    return wait(lambda: (lambda now: now.get("call") == "false" and now.get("session") != "true" and now.get("recordings") == "0")(facts()), limit)


def check(name, ok, detail=""):
    print(("ok    " if ok else "FAILED"), name, "" if ok else detail, flush=True)
    if not ok:
        failed.append(name)


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()[:12]


def outbox():
    """What waits there. A lab that was killed while it wrote one has a part of it beside them, under another ending."""
    return len(re.findall(r"\.sealed\s*$", shell(f"run-as {APP} ls no_backup/chat/outbox"), re.M))


def service():
    """Binds Airhand's service anew. After an install Android can count it as crashed and give it no window."""
    def bound():
        now = shell("dumpsys accessibility")
        return "Crashed services:{}" in now and "Bound services:{Service" in now and facts().get("session") != "null"
    for _ in range(4):
        shell("settings put secure enabled_accessibility_services null")
        wait(lambda: "Bound services:{}" in shell("dumpsys accessibility") and facts().get("session") == "null", 10)
        shell(f"settings put secure enabled_accessibility_services {SERVICE}; settings put secure accessibility_enabled 1")
        # Twice in a row, and the app has its service itself.
        if wait(lambda: bound() and (time.sleep(.5) or bound()), 10):
            return
    raise SystemExit("Airhand's service does not bind on this lab")


def page():
    """Brings the app to the front, on whatever page it was, and waits until that stands still."""
    shell(f"am start -W -n {APP}/dev.airhand.phone.SetupActivity")
    wait(lambda: APP in focus(), 20)
    return still()


def lock():
    # Android locks 5 s after the screen went off. With 0 it locks at once.
    shell(f"settings put secure lock_screen_lock_after_timeout 0; locksettings set-pin {PIN}; input keyevent SLEEP")
    if not wait(lambda: (lambda now: now.get("awake") == "false" and now.get("locked") == "true")(facts()), 30):
        raise SystemExit("The lab does not lock")


def unlock():
    """Types the PIN by hand. After a restart nothing of the app runs before that, so Android says whether it is open."""
    showing = lambda: "isKeyguardShowing=true" in shell("dumpsys window | grep isKeyguardShowing")
    for _ in range(4):
        shell("input keyevent WAKEUP")
        wait(lambda: "mWakefulness=Awake" in shell("dumpsys power | grep mWakefulness="), 10)
        shell("wm dismiss-keyguard; sleep 1")
        shell(f"input text {PIN}; input keyevent ENTER")
        if wait(lambda: not showing() and "deviceLocked=0" in shell("dumpsys trust"), 8):
            break
    shell(f"locksettings clear --old {PIN}")
    wait(lambda: shell("getprop sys.user.0.ce_available").strip() == "true", 30)


def kill():
    old = shell(f"pidof {APP}").strip()
    shell(f"run-as {APP} kill -9 {old}")
    wait(lambda: shell(f"pidof {APP}").strip() != old, 10)


def restart():
    adb("reboot")
    time.sleep(5)
    adb("wait-for-device")
    for _ in range(60):
        if shell("getprop sys.boot_completed").strip() == "1":
            return time.sleep(4)
        time.sleep(2)
    raise SystemExit("The lab did not start again")


def views(app=APP):
    """[seen] of the page as it is now. A page that is busy with its start does not answer Android, and then nothing is there yet: that is no answer either."""
    return wait(lambda: seen(app), 20) or {}


def seen(app):
    """The chat page's named views: where they are on the screen, and whether they are shown and enabled. Android's own dump of the page:
    uiautomator would turn Airhand's service off. A list's scrolling and a moved button do not count in it."""
    found, stack = {}, []
    # This app alone: another one left open, such as Settings or Clock, sleeps and holds up "dumpsys activity top" for 5 s each, until nothing comes of it.
    pages = shell("dumpsys activity " + app).split("ACTIVITY " + app)[1:]
    page = next((one for one in pages if "mResumed=true" in one), pages[-1] if pages else "")
    for line in page.splitlines():
        m = re.match(r"( *)[\w.$]+\{\w+ (\S+) \S+ (-?\d+),(-?\d+)-(-?\d+),(-?\d+)(?:.* app:id/(\w+))?", line)
        if not m:
            continue
        depth, flags = len(m[1]), m[2]
        x, y, right, low = (int(n) for n in m.group(3, 4, 5, 6))
        while stack and stack[-1][0] >= depth:
            stack.pop()
        left, top, shown = stack[-1][1:] if stack else (0, 0, True)
        shown = shown and flags[0] == "V"
        stack.append((depth, left + x, top + y, shown))
        if m[7]:
            found.setdefault(m[7], []).append({"box": (left + x, top + y, left + right, top + low), "shown": shown, "enabled": flags[2] == "E"})
    return found


def shown(name):
    return [v for v in views().get(name, []) if v["shown"]]


def middle(box):
    return (box[0] + box[2]) // 2, (box[1] + box[3]) // 2


def spot(name, n=0):
    """Where the view stands, once it is shown."""
    return middle(wait(lambda: shown(name)[n:n + 1], 15)[0]["box"])


def tap(name):
    shell("input tap {} {}".format(*spot(name)))


def dictate():
    """Taps the microphone. Without a send button it stands 44 dp further right than Android counts."""
    now = views()
    x, y = middle(now["chat_mic"][0]["box"])
    shell(f"input tap {x if now['chat_send'][0]['shown'] else x + dp(44)} {y}")


def dp(n):
    return round(n * int(re.findall(r"(\d+)", shell("wm density"))[-1]) / 160)


def tones(*points):
    """The colours at these places of the screen."""
    size = [int(n) for n in re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1]]
    raw = subprocess.run(["adb", "-s", SERIAL, "exec-out", "screencap"], capture_output=True, timeout=30).stdout[-size[0] * size[1] * 4:]
    return [tuple(raw[(y * size[0] + x) * 4:][:3]) for x, y in points]


def call():
    """Opens a call with the chat's phone button, and waits until it holds the microphone."""
    lab("arm")
    page()
    adb("logcat", "-c")
    tap("chat_call")
    opened = until("line connected", 12)
    wait(lambda: (lambda now: now.get("session") == "true" and now.get("recordings") != "0")(facts()), 10)
    return opened


def red():
    """Whether the phone button is filled red, which means that a call is open."""
    x, y = middle(views()["chat_call"][0]["box"])
    # Left of its icon, still on the button.
    (r, g, _), = tones((x - dp(18), y))
    return r > 120 and g < 80


def near(tone, other):
    return all(abs(a - b) <= 6 for a, b in zip(tone, other))


def newest_in_view():
    """The dots stand right above the message bar. In the dark look, where bubble and page differ most."""
    left, top, *_ = views()["chat_bar"][0]["box"]
    bubble, page = tones((left + dp(9), top - dp(53)), (left + dp(200), top - dp(53)))
    return near(bubble, (25, 40, 37)) and near(page, (12, 22, 20))


def listening():
    """The bar's edge is bright while the microphone is open."""
    left, top, right, _ = views()["chat_bar"][0]["box"]
    (r, g, b), = tones(((left + right) // 2, top + 1))
    return g > 180


def looks():
    """The page itself: what stands beside the words, the message bar and dictation."""
    turned("cmd uimode night yes")
    page()
    clear()
    done("chat-cases", line="chat cases")
    wait(lambda: holds().get("loaded") == "10", 15)
    still()
    check("only the answer behind another question names its own", len(shown("chat_asked")) == 1, shown("chat_asked"))
    check("one message is marked as cancelled", len(shown("chat_cancelled")) == 1, shown("chat_cancelled"))
    check("nothing moves while nothing is asked", not shown("chat_dots") and not shown("chat_looking"))
    lab("chat-wait", "dots")
    check("three dots while an answer is made", wait(lambda: shown("chat_dots") and not shown("chat_looking"), 10))
    lab("chat-wait", "Comparing two lamps.")
    check("what is looked up stands above them", wait(lambda: shown("chat_dots") and shown("chat_looking"), 10))
    still()
    check("the newest is above the bar", wait(newest_in_view, 10))

    bar = lambda: views()["chat_bar"][0]["box"]
    high = lambda box: box[3] - box[1]
    one = bar()
    check("the bar is 56 dp high and has no send button", abs(high(one) - dp(56)) <= 1 and not shown("chat_send"), one)
    keyboard()
    check("the newest stays above the bar with the keyboard", bar()[3] < one[3] - dp(100) and wait(newest_in_view, 10), bar())
    shell("input text Hello")
    check("the send button comes with the first word", wait(lambda: shown("chat_send"), 10) and high(bar()) == high(one))
    # The unfolded screen takes more words in a line.
    wide = -(-(one[2] - one[0]) // dp(380))

    def more(n):
        # In pieces: of one long text the lab drops the end. The keys come in long after the command has ended.
        for _ in range(-(-n * wide // 10)):
            write("%sand%smore%swords" * 10)
        still()

    more(4)
    now = views()
    check("a second line has the whole width", now["chat_box"][0]["box"][2] - now["chat_box"][0]["box"][0] == bar()[2] - bar()[0] - 2 * dp(18)
          and now["chat_mic"][0]["box"][1] >= now["chat_box"][0]["box"][3], now["chat_box"])
    check("the newest stays above a higher bar", wait(newest_in_view, 10))
    more(14)
    six = high(shown("chat_box")[0]["box"])
    more(6)
    check("after six lines it scrolls inside", abs(six - high(shown("chat_box")[0]["box"])) <= dp(4) and abs(six - dp(6 * 22)) <= dp(8), six)
    shell("input keycombination 113 29; input keyevent DEL")
    wait(lambda: holds().get("long") == "0", 10)
    shell("input keyevent BACK")
    check("without text the bar is as before", wait(lambda: bar() == one and not shown("chat_send"), 10), bar())
    check("and the newest is above it again", wait(newest_in_view, 10))

    done("chat-seed", "2", "chat seeded")
    wait(lambda: int(holds().get("loaded", 0)) > 10, 15)
    still()
    shell("input swipe 500 700 500 1500 300")
    check("further back there is an arrow down", wait(lambda: len(shown("chat_down")) == 1, 10))
    still()
    tap("chat_down")
    check("it leads to the newest", wait(lambda: not shown("chat_down") and newest_in_view(), 10))
    lab("chat-wait")

    before = state().get("bubbles")
    adb("logcat", "-c")
    lab("chat-hear", "which lamp is easier to clean")
    check("the lab can speak", until("speech ready"))
    dictate()
    check("spoken words stand in the box", wait(lambda: listening() and len(shown("chat_send")) == 1, 15))
    # The silence that ends it, however long the lab takes for the words. If they were sent, it would be in the 2 s after it.
    ended = wait(lambda: not listening(), 20)
    time.sleep(2)
    check("a pause ends it, and nothing is sent", ended and not listening() and shown("chat_send") and state().get("bubbles") == before)
    dictate()
    during = wait(listening, 10)
    dictate()
    # Not longer: silence ends it too, some seconds later.
    check("a second tap ends it", during and wait(lambda: not listening(), 1.5))
    dictate()
    during = wait(listening, 10)
    home_screen()
    page()
    check("leaving the page ends it", during and not listening())
    shell(f"pm revoke {APP} android.permission.RECORD_AUDIO; pm clear-permission-flags {APP} android.permission.RECORD_AUDIO user-set user-fixed")
    page()
    dictate()
    asks = wait(lambda: "GrantPermissionsActivity" in focus(), 15)
    # The question has the keys now, and takes them a moment later.
    shell("sleep .7; input keyevent TAB; input keyevent TAB; input keyevent TAB; input keyevent ENTER")
    check("the first use asks for the microphone, and a refusal says where to allow it", asks and wait(lambda: shown("chat_notice"), 10), (asks, shown("chat_notice")))
    shell(f"pm grant {APP} android.permission.RECORD_AUDIO")
    turned("cmd uimode night no")


def keyboard():
    """Taps the message bar and waits until the keyboard has pushed it up."""
    low = views()["chat_bar"][0]["box"][3]
    up = "mInputShown=true" in shell("dumpsys input_method | grep mInputShown")
    tap("chat_box")
    wait(lambda: up or views()["chat_bar"][0]["box"][3] < low - dp(100), 15)
    still()


def write(text):
    """Types into the message bar and waits until all of it stands there."""
    before = int(holds().get("long", 0))
    shell(f"input text '{text}'")
    return wait(lambda: int(holds().get("long", 0)) >= before + len(text.replace("%s", " ")), 10)


def where(limit=6):
    """Where the chat and its search stand, as the app says it."""
    adb("logcat", "-c")
    lab("chat-where")
    until("chat where ", limit)
    found = re.findall(r"^chat where (.*)$", log(), re.M)
    return dict(part.split("=", 1) for part in found[-1].split()) if found else {}


def stands(limit=8, **wanted):
    """Where it stands once its movement is over and it is as [wanted], or as it was last."""
    end = time.monotonic() + limit
    while True:
        now = where()
        if now.get("still") == "true" and all(now.get(k) == v for k, v in wanted.items()) or time.monotonic() > end:
            return now


def placed():
    """The middle of the floating icon in pixels: its window is 66 dp wide, and in a call it is the top of a wider one."""
    for block in re.split(r"\n  Window #", shell("dumpsys window windows")):
        if "ty=ACCESSIBILITY_OVERLAY" not in block or "isOnScreen=true" not in block and "isVisible=true" not in block:
            continue
        m = re.search(r"\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", block)
        if not m:
            continue
        left, top, right, low = (int(n) for n in m.groups())
        name = block.splitlines()[0]
        if abs(right - left - dp(66)) <= 1 and abs(low - top - dp(66)) <= 1 or " live" in name and low - top >= dp(66) and right - left < dp(420) and top < dp(120):
            return (left + right) / 2, top + dp(66) / 2
    return None


def icon():
    """Where the floating icon stands, once it is there and rests."""
    return wait(lambda: (lambda one: one if one and not time.sleep(.3) and placed() == one else None)(placed()), 10)


def in_line(what):
    now = views()
    middles = [middle(now[name][0]["box"])[1] for name in ("chat_setup", "chat_call")]
    at = icon()
    check(f"the floating icon and the two round buttons stand on one line, {what}", at and all(abs(at[1] - y) <= 1.5 for y in middles), (at, middles))
    print(f"      middles, {what}: icon {at and at[1]}, buttons {middles}", flush=True)


def search_scenes():
    """Search in the chat: when it comes, the way in, a result, the way back, and what comes in between."""
    old = "An orchid for a small desk"

    def fold(state):
        turned(f"cmd device_state state {state}")
        page()

    def size():
        return views()["chat_page"][0]["box"][2:]

    def swipe(part):
        """Up and down in the middle of the chat, by so many parts of the screen. Slow at its end, so nothing flies on."""
        wide, high = size()
        begin = int(high * (.3 if part > 0 else .7))
        shell(f"input swipe {wide // 2 + dp(30)} {begin} {wide // 2 + dp(30)} {begin + int(high * part)} 500; sleep .6")

    def back_there():
        """Far enough back for Search, from wherever the chat stands."""
        for _ in range(16):
            if shown("chat_find"):
                break
            swipe(.4)
        time.sleep(.6)

    def field():
        now = views()
        return now["chat_find"][0]["box"], now

    def to_newest():
        """The arrow has made way for Search, which Android's dump does not know."""
        now = views()
        x, y = middle(now["chat_down"][0]["box"])
        find = now["chat_find"][0]
        shell(f"input tap {x + (find['box'][2] - find['box'][0] + dp(8)) // 2 if find['shown'] else x} {y}")

    def search(words):
        tap("chat_find")
        stands(open="true")
        shell(f"input text '{words}'")
        wait(lambda: where().get("words") == str(len(words)), 10)
        wait(lambda: where().get("hits") not in (None, "0"), 8)
        time.sleep(1)
        return where()

    shell("input keyevent WAKEUP; wm dismiss-keyguard; cmd uimode night yes; settings put system font_scale 1.0")
    service()
    lab("keys")
    # After its first call the icon stays.
    check("a call opens for the icon", call())
    hang_up()
    for posture, state in (("folded", 0), ("unfolded", 2)):
        fold(state)
        lab("chat-hang-up")
        clear()
        page()
        lab("chat-cases")
        time.sleep(2)
        for _ in range(3):
            swipe(.4)
        now = where()
        check(f"a short chat never has Search, {posture}", not shown("chat_find") and int(now["scroll"]) >= 0, now)
        # Two of long ago: the older one so that the other can stand in the middle.
        for words in ("Long ago. " * 200, old, "Later. " * 200):
            lab("chat-old", words)
            time.sleep(.5)
        lab("chat-seed", "24")
        until("chat seeded", 60)
        time.sleep(2)
        kill()
        page()
        time.sleep(2)
        high = size()[1]
        bar = views()["chat_bar"][0]["box"]
        check(f"at the newest message there is no Search and no arrow, {posture}", not shown("chat_find") and not shown("chat_down"))
        seen = []
        for _ in range(14):
            swipe(.4)
            now, there = where(), views()
            seen.append((int(now["back"]) / high, there["chat_down"][0]["shown"], there["chat_find"][0]["shown"]))
            if seen[-1][2]:
                break
        check(f"the arrow comes first and Search after three screens, {posture}", seen[-1][2] and seen[-1][0] > 3 and all(not s[2] and s[1] for s in seen[:-1] if s[0] < 3 and s[0] > .3), seen)
        time.sleep(.6)
        now = views()
        find, down = now["chat_find"][0]["box"], now["chat_down"][0]["box"]
        # Android's dump does not know that the arrow has made way.
        aside = (find[2] - find[0] + dp(8)) // 2
        check(f"Search stands left of the arrow, together in the middle, {posture}", abs(find[2] + dp(8) - (down[0] + aside)) <= 3 and abs(find[0] + down[2] + aside - now["chat_page"][0]["box"][2]) <= 4
              and abs(middle(find)[1] - middle(down)[1]) <= 1, (find, down, aside))
        picture(f"s1-beside-{posture}")
        for _ in range(4):
            swipe(-.4)
        check(f"on the way back Search leaves and the arrow stays, {posture}", not shown("chat_find") and len(shown("chat_down")) == 1, where())
        back_there()

        # ---- The way in and back
        lab("chat-write", "Half a message")
        before = where()
        tap("chat_find")
        now = stands(open="true")
        time.sleep(1)
        box, there = field()
        # The keyboard's upper edge, as Android tells the page.
        keys = [int(n) for n in re.findall(r"type=ime[^\n]*?frame=\[\d+,(\d+)\]", shell("dumpsys window displays") + shell("dumpsys window windows"))]
        check(f"the button is the field now, as wide as the bar and above the keyboard, {posture}", now.get("focus") == "true" and box[0] == bar[0] and box[2] == bar[2] and box[3] - box[1] == dp(56)
              and any(abs(k - dp(8) - box[3]) <= 1 for k in keys), (box, bar, keys, now))
        check(f"the chat, the bar and the arrow are away, the round buttons stay, {posture}", not any(there[n][0]["shown"] for n in ("chat_page", "chat_bar", "chat_down")) and all(there[n][0]["shown"] for n in ("chat_setup", "chat_call", "chat_back")))
        shell("input keyevent BACK")
        now = stands(open="false")
        time.sleep(.5)
        after = views()
        check(f"one Back, and the chat is where it was, {posture}", (now.get("scroll"), now.get("back"), now.get("middle")) == (before.get("scroll"), before.get("back"), before.get("middle")), (before, now))
        check(f"with its buttons, and with what stood in the bar, {posture}", all(after[n][0]["shown"] for n in ("chat_page", "chat_bar", "chat_down", "chat_find", "chat_send")) and after["chat_bar"][0]["box"] == bar and after["chat_find"][0]["box"] == find, after["chat_find"])
        shell("input tap {} {}; input tap {} {}".format(*middle(find), *middle(find)))
        now = stands(open="true")
        check(f"a quick double tap opens it once, {posture}", now.get("open") == "true" and now.get("still") == "true", now)
        tap("chat_back")
        now = stands(open="false")
        check(f"the arrow in the field leads back too, {posture}", now.get("scroll") == before.get("scroll") and not shown("chat_found"), now)
        shell("input tap {} {}; sleep .1; input keyevent BACK".format(*middle(find)))
        now = stands(open="false")
        time.sleep(1)
        check(f"Back in the middle of the way turns it round, {posture}", now.get("open") == "false" and now.get("scroll") == before.get("scroll") and views()["chat_find"][0]["box"] == find, now)

        # ---- Results
        now = search("lamps")
        picture(f"s2-results-{posture}")
        hits = shown("chat_hit")
        check(f"results stand above the field and begin at the nearest, {posture}", int(now["hits"]) > 5 and now["last"] == "true" and hits, now)
        shell("input keycombination 113 29; input keyevent DEL")
        wait(lambda: where().get("words") == "0", 10)
        shell("input text 'orchid%ssmall'")
        wait(lambda: where().get("words") == "12", 10)
        time.sleep(1.5)
        now = where()
        box, there = field()
        hit = shown("chat_hit")
        check(f"several words find the one that has them all, just above the field, {posture}", now["hits"] == "1" and now["best"] == digest(old) and len(hit) == 1 and hit[0]["box"][2] - hit[0]["box"][0] == bar[2] - bar[0], (now, hit, box))
        shell("input text zzz; sleep 1.5")
        now = where()
        check(f"what is nowhere finds nothing, {posture}", now["hits"] == "0", now)
        picture(f"s3-nothing-{posture}")
        shell("input keyevent DEL; input keyevent DEL; input keyevent DEL; sleep 1.5")
        # Its place on the screen: the only one, right above the field.
        box, _ = field()
        x, y = middle(box)
        shell(f"input tap {x} {box[1] - dp(8 + 34)}")
        glows = []
        end = time.monotonic() + 5
        while time.monotonic() < end:
            now = where()
            glows.append(now.get("glow"))
            if now.get("open") == "false" and now.get("still") == "true" and "1" in glows and glows[-1] == "0":
                break
        time.sleep(.5)
        now = where()
        check(f"a result leads to its message in the chat, which glows once, {posture}", now["open"] == "false" and now["middle"] == digest(old) and now["timed"] == "true" and "1" in glows and now["glow"] == "0", (now, glows))
        check(f"what stood in the bar is still there, {posture}", len(shown("chat_send")) == 1)
        picture(f"s4-found-{posture}")
        to_newest()
        time.sleep(3)
        check(f"the arrow leads to the newest, and both buttons leave, {posture}", not shown("chat_down") and not shown("chat_find"), where())

        # ---- Without Android's animations
        shell("settings put global animator_duration_scale 0; sleep 1")
        kill()
        page()
        time.sleep(2)
        back_there()
        before = where()
        tap("chat_find")
        now = stands(open="true")
        time.sleep(1)
        there = views()
        shell("input keyevent BACK")
        time.sleep(1)
        now = where()
        check(f"without Android's animations it switches there and back, {posture}", there["chat_find"][0]["box"][0] == bar[0] and not there["chat_page"][0]["shown"] and now["open"] == "false" and now["scroll"] == before["scroll"], (now, before))
        shell("settings put global animator_duration_scale 1; sleep 1")

        # ---- A fold and a lock in the middle of the way
        back_there()
        x, y = middle(views()["chat_find"][0]["box"])
        shell(f"input tap {x} {y}; sleep .1; cmd device_state state {2 - state}; sleep 3; input keyevent WAKEUP; wm dismiss-keyguard; sleep 1")
        page()
        now = stands()
        there = views()
        check(f"a fold in the middle of the way leaves a clean chat, {posture}", now.get("still") == "true" and now.get("open") == "false" and there["chat_page"][0]["shown"] and there["chat_bar"][0]["shown"], now)
        fold(state)
        back_there()
        x, y = middle(views()["chat_find"][0]["box"])
        shell(f"input tap {x} {y}; sleep .1; input keyevent SLEEP; sleep 3; input keyevent WAKEUP; wm dismiss-keyguard; sleep 2")
        page()
        now = stands()
        box, there = field()
        check(f"a lock in the middle of the way ends in the open search, {posture}", now.get("still") == "true" and now.get("open") == "true" and box[0] == bar[0] and not there["chat_page"][0]["shown"], (now, box))
        shell("input keyevent BACK")
        check(f"and one Back leads to the chat, {posture}", stands(open="false").get("open") == "false" and len(shown("chat_page")) == 1)

        # ---- During a call. The icon is away while the app is in front without one.
        home_screen()
        idle = icon()
        opened = call()
        live = icon()
        page()
        time.sleep(1)
        in_line(f"in a call, {posture}")
        check(f"the icon has one place before a call, during it and in other apps, {posture}", idle and live and all(abs(a - b) <= 1 for a, b in zip(idle, live)) and icon() == live, (idle, live, icon()))
        back_there()
        now = search("lamps")
        check(f"during a call the search works, and the red button stays, {posture}", opened and int(now["hits"]) > 5 and red(), (opened, now))
        in_line(f"in a call and in the search, {posture}")
        picture(f"s5-in-a-call-{posture}")
        tap("chat_call")
        time.sleep(3)
        now = where()
        check(f"the red button ends the call from within the search, {posture}", not red() and now["open"] == "true" and int(now["hits"]) > 5, now)
        shell("input keyevent BACK; sleep 1; input keyevent HOME; sleep 2")
        check(f"after the call the icon stands where it was, {posture}", icon() == idle, (icon(), idle))
        call()
        page()
        does("input tap {} {}".format(*spot("chat_setup")))
        check(f"the settings button beside the icon can be pressed during a call, {posture}", "SettingsActivity" in shell("dumpsys activity activities | grep -m1 topResumed"))
        back()
        back_there()
        x, y = middle(views()["chat_find"][0]["box"])
        shell(f"input tap {x} {y}")
        lab("chat-hang-up")
        now = stands(open="true")
        time.sleep(1)
        check(f"a call that ends in the middle of the way does not disturb it, {posture}", now.get("open") == "true" and now.get("still") == "true" and not shown("chat_page") and not red(), now)
        back()
    lab("chat-write", "")
    lab("chat-clear")
    turned("cmd uimode night no")


def settled(limit=30, **wanted):
    """The state once it is as [wanted], or as it was last."""
    now = {}

    def fits():
        now.clear()
        now.update(state())
        return all(now.get(k) == v for k, v in wanted.items())
    wait(fits, limit)
    return dict(now)


def picture(name):
    if PICTURES:
        raw = subprocess.run(["adb", "-s", SERIAL, "exec-out", "screencap", "-p"], capture_output=True, timeout=30).stdout
        # A foldable's warning about its two screens comes first.
        (PICTURES / f"{name}.png").write_bytes(raw[raw.index(b"\x89PNG"):])


def lookup_scenes():
    """A scripted lookup through the planner's answer form, chat and the call's voice connection."""
    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    lab("keys")
    lab("arm")
    page()
    clear()
    reply = "Paris."
    lab("chat-type", "atlas capital of France")
    now = settled(20, typed="A", typing="false")
    check("one typed answer without a source list", now.get("hash") == digest(reply) and
          now.get("bubbles") == "2", now)
    still()
    picture("quick-in-chat")
    lab("chat-type", "atlas-link")
    now = settled(20, typed="AA", typing="false")
    check("the requested link alone", now.get("hash") == digest("https://example.org/atlas") and now.get("bubbles") == "4", now)
    picture("requested-link")
    check("the call opens", call())
    for dark in (False, True):
        if dark:
            lock()
        adb("logcat", "-c")
        lab("say", "atlas capital of France")
        until(reply, 45)
        lines = log()
        spoken = [s for s in lines.splitlines() if "to_live session.commentary.append" in s and reply in s]
        check(f"one planner question and one answer, screen off={dark}", len(spoken) == 1 and
              lines.count("planner #") == 1 and f"dark={str(dark).lower()}" in lines and "example.org" not in spoken[0], lines[-1100:])
        check(f"the voice checks in during search, screen off={dark}", any("session.commentary.append" in s and
              "Looking it up on the web" in s for s in lines.splitlines()), lines[-1500:])
        wait(lambda: facts().get("busy") == "false", 10)
        if dark:
            unlock()
    adb("logcat", "-c")
    lab("say", "redisplay the answer")
    until("planner #1", 10)
    wait(lambda: facts().get("busy") == "false", 10)
    picture("quick-shown-again")
    check("showing the answer needs no new search", "planner #1" in log() and "search begins" not in log())
    adb("logcat", "-c")
    lab("say", "atlas capital of France and goodbye")
    closed = over(25)
    lines = log()
    check("the planner gets the fact before signing off", closed and "planner #1" in lines and reply in lines, lines[-1200:])
    if not closed:
        hang_up()

    call()
    lab("say", "atlas capital of France")
    began = until("search begins", 15)
    ended = hang_up() and until("search ends cancelled=true", 5)
    check("hanging up stops the lookup before the voice gets the answer", began and ended and
          not any("session.commentary.append" in line and reply in line for line in log().splitlines()), log()[-800:])


def typed_scenes():
    """Typing while an answer is on its way. typed= has one letter for each message: A answered, F failed, C taken back, - nothing."""
    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    lab("keys")
    lab("arm")
    page()

    def fresh(first="look for lamps"):
        clear()
        lab("chat-type", first)
        return settled(10, looking="true")

    def end(limit=30):
        now = settled(limit, typing="false")
        time.sleep(1)
        return state()

    now = fresh()
    check("a search says that it looks something up", now.get("looking") == "true" and "work=Looking it up." in log(), now)
    picture("1-looking")
    lab("chat-type", "hello there")
    now = settled(10, looking="true", at="1")
    check("another question lets the running answer go on", now.get("at") == "1" and now.get("looking") == "true", now)
    now = end()
    check("both are answered", now.get("typed") == "AA" and now.get("left") == "0", now)
    picture("2-another-question")

    fresh()
    lab("chat-type", "only the blue ones")
    now = settled(10, at="2")
    check("a change starts the work over", now.get("at") == "2" and now.get("typed") == "--", now)
    now = end()
    both = digest("You asked: look for lamps / only the blue ones")
    check("one answer takes in both", now.get("typed") == "-A" and now.get("hash") == both and now.get("left") == "0", now)
    picture("3-change")

    fresh("look slow lamps")
    lab("chat-type", "never mind")
    began = time.monotonic()
    now = settled(10, typing="false")
    check("taken back ends at once", now.get("typed") == "C-" and now.get("typing") == "false" and time.monotonic() - began < 6, now)
    picture("4-taken-back")
    kill()
    page()
    time.sleep(2)
    now = state()
    check("and leaves nothing behind after a restart of the app", now.get("typed") == "C-" and now.get("left") == "0", now)

    lab("arm")
    fresh("look slow lamps")
    lab("chat-type", "instead say hello")
    now = end()
    check("taken back with another question: that one is answered", now.get("typed") == "CA" and now.get("left") == "0", now)
    picture("5-taken-back-and-asked")

    fresh()
    lab("chat-type", "hello there")
    lab("chat-type", "forget all of it")
    now = end()
    check("all of them", now.get("typed") == "CC-" and now.get("left") == "0", now)

    fresh()
    lab("chat-type", "stuck")
    now = end()
    check("a check that takes too long is another question", now.get("typed") == "AA", now)

    fresh("look slow lamps")
    lab("chat-type", "only the blue ones")
    settled(10, at="2")
    kill()
    page()
    time.sleep(2)
    now = state()
    check("closed in the middle of a changed request: one message says so", now.get("typed") == "-F" and now.get("left") == "0", now)
    lab("arm")
    lab("chat-again")
    time.sleep(2)
    now = end(60)
    check("Try again asks for both", now.get("typed") == "-A" and now.get("hash") == digest("You asked: look slow lamps / only the blue ones"), now)

    fresh("look slow lamps")
    home_screen()
    lab("chat-type", "never mind")
    now = settled(10, typing="false")
    time.sleep(1)
    notices = shell(f"dumpsys notification --noredact | grep -A40 'pkg={APP}'")
    check("no notice for what was taken back", now.get("typed") == "C-" and "Your answer" not in notices and "Your question" not in notices, now)
    page()

    opened = call()
    page()
    fresh()
    lab("chat-type", "only the blue ones")
    now = end()
    check("the same while a call is open", opened and now.get("typed") == "-A" and now.get("hash") == both and "line closed" not in log(), now)
    hang_up()


def holds(limit=8):
    """What the page itself holds: the bubbles it has loaded and the words in its bar."""
    adb("logcat", "-c")
    lab("chat-holds")
    until("chat page loaded=", limit)
    found = re.findall(r"^chat page (.*)$", log(), re.M)
    return dict(part.split("=", 1) for part in found[-1].split()) if found else {}


def lent():
    return shell(f"run-as {APP} ls cache/chat").split()


def repair_scenes():
    """What went wrong in the chat when something came in between."""
    turned("cmd device_state state 2; cmd window user-rotation lock 0")
    # Android's question about notifications would stand over the page after the first message.
    shell(f"pm grant {APP} android.permission.POST_NOTIFICATIONS")
    lab("keys")
    lab("arm")
    page()
    clear()

    # ---- A fold and a turn while a message is on its way into the chat
    for how, there, undo in (("turned", "cmd window user-rotation lock 1", "cmd window user-rotation lock 0"), ("folded", "cmd device_state state 0", "cmd device_state state 2")):
        clear()
        lab("chat-write", "hello there")
        time.sleep(1)
        lab("chat-hold", "14")
        time.sleep(1)
        tap("chat_send")
        time.sleep(.5)
        turned(there)
        during = holds()
        check(f"{how} while a message is stored: its words wait in the bar and cannot be sent again", during.get("box") == digest("hello there") and during.get("send") == "false", during)
        until("chat goes on", 20)
        settled(15, typing="false")
        time.sleep(1)
        now, after = state(), holds()
        check(f"{how}: then they stand in the chat once and no longer in the bar", now.get("typed") == "A" and after.get("box") == "empty", (now, after))
        turned(undo)

    lab("chat-write", "hello there")
    time.sleep(1)
    lab("chat-hold", "14")
    time.sleep(1)
    tap("chat_send")
    time.sleep(.5)
    lab("chat-write", "hello there and the bulb?")
    until("chat goes on", 20)
    settled(15, typing="false")
    check("what is typed while a message is stored stays in the bar", holds().get("box") == digest("and the bulb?"), holds())
    lab("chat-write", "")

    # ---- Try again, tapped twice
    clear()
    lab("chat-type", "fail this one")
    settled(15, typing="false")
    lab("chat-again", "twice")
    time.sleep(3)
    settled(30, typing="false")
    now = state()
    check("Try again tapped twice brings one failure, not two", now.get("typed", "").count("F") == 1, now)

    # ---- A long chat
    clear()
    lab("chat-seed", "40")
    until("chat seeded", 60)
    shell(f"am force-stop {APP}")
    service()
    lab("arm")
    page()
    time.sleep(3)
    first = holds()
    for _ in range(3):
        home_screen()
        page()
    same = holds()
    check("a look at a long chat loads no more of it", first.get("loaded") == same.get("loaded") == "40", (first, same))
    lab("chat-type", "hello there")
    settled(15, typing="false")
    time.sleep(1)
    now = holds()
    check("a new message and its answer add themselves alone", now.get("loaded") == "42", now)

    # ---- The search asks for every word at once
    def finds(words):
        adb("logcat", "-c")
        lab("chat-find", words)
        until("chat found=", 15)
        return (re.findall(r"^chat found=(\w+)$", log(), re.M) or [""])[-1]

    lab("chat-old", "An orchid for a small desk")
    lab("chat-seed", "110")
    until("chat seeded", 120)
    found = [finds(words) for words in ("orchid", "small orchid", "small", "orchid blimp")]
    check("the search finds an old message although many newer ones share a word with it", found[:2] == ["1", "1"] and found[2] == "100" and found[3] == "0", found)

    # ---- Photos lent to other apps, and one just taken
    lab("chat-clear")
    settled(90, bubbles="0")
    time.sleep(2)
    shell(f"run-as {APP} sh -c 'rm -f cache/chat/*'")
    for _ in range(2):
        lab("chat-photo")
        time.sleep(2)
    # Android's dump knows no scrolling, and two photos need none.
    for n in range(2):
        x, y = middle(views()["chat_photo"][n]["box"])
        does(f"input swipe {x} {y} {x} {y} 900")
        lab("chat-press", "chat_share")
        time.sleep(3)
        back()
        page()
    names = lent()
    check("each shared photo has an address of its own", len(names) == 2 and all(re.fullmatch(r"[0-9a-f-]{36}", name) for name in names), names)
    lab("chat-kept", "PHOTO")
    time.sleep(2)
    check("deleted, their lent copies go too", lent() == [], lent())
    shell(f"run-as {APP} sh -c 'echo picture > cache/chat/taken.jpg'")
    kill()
    page()
    time.sleep(3)
    check("a photo just taken is there when Android closed the app meanwhile", lent() == ["taken.jpg"], lent())
    shell(f"run-as {APP} sh -c 'rm -f cache/chat/taken.jpg'")
    lab("arm")

    # ---- Something comes late, with a time before all that the page shows
    clear()
    lab("chat-type", "hello there")
    settled(15, typing="false")
    lab("chat-old", "Saved a little later")
    time.sleep(2)
    now = holds()
    check("what comes late with an earlier time stands in the page too", now.get("loaded") == "3", now)
    clear()
    deleted_scenes()
    kept_scenes()
    cut_scenes()


def agree():
    """The app's own sheet: Cancel, then Delete."""
    still()
    does("input keyevent TAB; input keyevent TAB; input keyevent ENTER")


def goals():
    """What the scripted planner was asked since the last look."""
    lab("chat-asked")
    until("chat asked=", 6)
    return [one for one in (re.findall(r"^chat asked=(.*)\.$", log(), re.M) or [""])[-1].split("|") if one]


def knows(words):
    lab("chat-knows", words)
    until("chat knows=", 6)
    return (re.findall(r"^chat knows=(\d+)", log(), re.M) or [""])[-1]


def deleted_scenes():
    """A message that waits is deleted: nothing of it is asked any more."""
    lab("arm")
    page()

    def begin(*messages, kind="chat-type"):
        """The first is being answered, the others wait."""
        lab("chat-clear")
        settled(20, bubbles="0", typing="false")
        goals()
        for n, words in enumerate(messages):
            lab(kind if n else "chat-type", words)
            settled(8, **({"typing": "true"} if n == 0 else {"typed": "-" * (n + 1)}))
            time.sleep(1)

    def end(limit=60):
        settled(limit, typing="false")
        time.sleep(1)
        return state(), goals()

    def delete(which=""):
        adb("logcat", "-c")
        lab("chat-delete", which)
        return until("chat deleted true", 10)

    with tempfile.TemporaryDirectory() as folder:
        lay(lab_files.make(folder, False))
    begin("look for lamps", "Budget.xlsx::hello there", kind="chat-file")
    docs = state().get("docs")
    x, y = middle(shown("chat_file")[-1]["box"])
    does(f"input swipe {x} {y} {x} {y} 900")
    lab("chat-press", "chat_delete")
    agree()
    now, asked = end()
    check("deleted by hand while it waits: it goes with its file and is not asked, and the other is answered",
          docs == "1" and now.get("typed") == "A" and now.get("docs") == "0" and now.get("left") == "0" and "hello there" not in asked, (docs, now, asked))
    check("nor does the conversation know of it", knows("hello there") == "0" and knows("look for lamps") != "0", log()[-200:])

    begin("look slow lamps", "hello there")
    began = time.monotonic()
    gone = delete("1")
    now, asked = end()
    check("the one being answered is deleted: it ends, and the next is answered", gone and time.monotonic() - began < 15 and now.get("typed") == "A" and now.get("left") == "0" and asked == ["look slow lamps", "hello there"], (now, asked))
    check("and the conversation has forgotten it", knows("slow lamps") == "0", log()[-200:])

    begin("look for lamps")
    lab("chat-type", "stuck behind it")
    time.sleep(1)
    gone = delete("2")
    now, asked = end()
    check("deleted while it is sorted", gone and now.get("typed") == "A" and asked == ["look for lamps"], (now, asked))

    for which, left, words in (("1", "only the blue ones", "Paris."), ("2", "look for lamps", "You asked: look for lamps")):
        begin("look for lamps")
        lab("chat-type", "only the blue ones")
        settled(10, at="2", looking="true")
        gone = delete(which)
        now, asked = end()
        check(f"of two joined messages the {'first' if which == '1' else 'second'} is deleted: the other is asked alone", gone and now.get("typed") == "A" and now.get("hash") == digest(words) and asked[-1:] == [left] and now.get("left") == "0", (now, asked))

    begin("fail this one")
    settled(15, typing="false")
    lab("chat-type", "look slow lamps")
    settled(10, looking="true")
    lab("chat-again")
    time.sleep(2)
    goals()
    gone = delete("1")
    now, asked = end()
    check("asked again and deleted: it is not asked", gone and now.get("typed") == "A" and "fail this one" not in asked and now.get("left") == "0", (now, asked))
    check("nor is what the conversation still had of it", knows("fail this one") == "0", log()[-200:])

    begin("fail this one")
    settled(15, typing="false")
    lab("chat-type", "look for lamps")
    settled(10, looking="true")
    lab("chat-reply", "1::quote it")
    time.sleep(2)
    gone = delete("1")
    now, asked = end()
    check("a reply does not carry the deleted words on", gone and now.get("typed") == "AA" and now.get("hash") == digest("No quote"), (now, asked))

    begin("look slow lamps", "hello there")
    lock()
    lab("chat-delete", "2")
    time.sleep(1)
    refused = "chat deleted true" not in log()
    unlock()
    page()
    gone = delete("2")
    now, asked = end()
    check("on a locked phone nothing can be deleted, and after the unlock it is not asked", refused and gone and now.get("typed") == "A" and "hello there" not in asked, (refused, now, asked))

    begin("look slow lamps", "hello there")
    kill()
    lab("arm")
    gone = delete("2")
    page()
    time.sleep(2)
    now, asked = end()
    check("deleted after the app was closed: only the other says that it has no answer", gone and now.get("typed") == "F" and now.get("left") == "0" and asked == [], (now, asked))
    lab("arm")

    begin("look slow lamps", "hello there", "hello again", "hello once more")
    gone = delete("2,3,4")
    now, asked = end()
    check("several deleted at once", gone and now.get("typed") == "A" and asked == ["look slow lamps"], (now, asked))

    begin("look slow lamps", "hello there", "hello again")
    lab("chat-clear")
    now, asked = end(15)
    check("all of the chat deleted: nothing more is asked", now.get("bubbles") == "0" and now.get("typing") == "false" and now.get("left") == "0" and asked == ["look slow lamps"], (now, asked))
    check("and nothing is known", knows("l") == "0", log()[-200:])


def kept_scenes():
    """A call takes the place of the page: what stood in the bar is there afterwards."""
    service()
    lab("keys")
    lab("arm")
    page()
    clear()
    lab("chat-photo")
    time.sleep(2)

    def bar():
        now = holds()
        return {k: now.get(k) for k in ("box", "photos", "files", "quote")}

    def leaves(how):
        """Opens a call from the chat, and says whether it did and the page is gone."""
        adb("logcat", "-c")
        lab("arm")
        tap("chat_call") if how == "button" else lab("chat-power")
        opened = until("line connected", 12)
        time.sleep(1.5)
        return opened and "ChatActivity" not in shell("dumpsys activity activities | grep -m1 topResumed") and "SetupActivity" not in shell("dumpsys activity activities | grep -m1 topResumed")

    x, y = middle(shown("chat_photo")[0]["box"])
    does(f"input swipe {x} {y} {x} {y} 900")
    lab("chat-press", "chat_reply")
    time.sleep(1)
    back()
    lab("chat-write", "Zebra lamp for the desk")
    lab("chat-take", "Budget.xlsx")
    time.sleep(3)
    lab("chat-take-photo")
    time.sleep(3)
    full = bar()
    ready = full["box"] == digest("Zebra lamp for the desk") and full["photos"] == full["files"] == "1" and full["quote"] != "null"
    opened = leaves("button")
    plain = shell(f"run-as {APP} grep -rl 'Zebra' . 2>/dev/null").split()
    page()
    check("a call by the button keeps words, quote, photo and file", ready and opened and bar() == full, (ready, opened, full, bar()))
    check("nothing of it is on the disk in plain text", plain == [], plain)
    turned("cmd device_state state 0")
    page()
    check("folded during the call, all of it is there", bar() == full, bar())
    turned("cmd device_state state 2")
    hang_up()
    page()
    opened = leaves("power")
    turned("cmd device_state state 0")
    hang_up()
    page()
    check("a call by the power button, folded before the chat opens again", opened and bar() == full, (opened, full, bar()))
    turned("cmd device_state state 2")
    page()
    does("input tap {} {}".format(*spot("chat_setup")))
    opened = leaves("power")
    hang_up()
    page()
    check("also when Setup lies over the chat", opened and bar() == full, (opened, full, bar()))
    picture("r1-kept")

    tap("chat_send")
    settled(8, typing="true")
    settled(20, typing="false")
    time.sleep(1)
    empty = {"box": "empty", "photos": "0", "files": "0", "quote": "null"}
    now = bar()
    opened = leaves("button")
    hang_up()
    page()
    check("sent, it does not come back", now == empty and opened and bar() == empty and state().get("typed") == "-A", (now, bar(), state()))
    lab("chat-write", "Zebra")
    time.sleep(1)
    leaves("button")
    hang_up()
    page()
    lab("chat-write", "")
    time.sleep(1)
    opened = leaves("button")
    hang_up()
    page()
    check("nor when it was cleared", opened and bar() == empty, bar())

    # On its way into the chat while the call begins.
    lab("chat-write", "hello there")
    lab("chat-hold", "8")
    time.sleep(1)
    tap("chat_send")
    time.sleep(.3)
    opened = leaves("power")
    until("chat goes on", 15)
    settled(20, typing="false")
    hang_up()
    page()
    check("a message that is being stored as the call begins is sent once and does not stay in the bar", opened and bar() == empty and state().get("typed") == "-AA", (opened, bar(), state()))
    shell(f"run-as {APP} rm -rf cache/lab-files; rm -f '/sdcard/Download/Lease 2027.pdf' /sdcard/Download/Budget.xlsx")


def cut_scenes():
    """Words that no longer fit are not cut in silence."""
    page()
    clear()
    line = digest("Only the first 4,000 characters fit.")
    turned("cmd uimode night no")
    page()
    lab("chat-write", "")
    lab("chat-paste", "4000")
    time.sleep(1)
    now = holds()
    check("4,000 characters fit, and nothing is said", now.get("long") == "4000" and now.get("cut") == "no", now)
    lab("chat-write", "")
    lab("chat-paste", "4300")
    time.sleep(1)
    now = holds()
    check("of 4,300 pasted the line says that not all fit", now.get("long") == "4000" and now.get("cut") == line, now)
    lines = shown("chat_cut")
    check("it stands right above the bar", len(lines) == 1 and 0 < views()["chat_bar"][0]["box"][1] - lines[0]["box"][3] <= dp(12), (lines, views()["chat_bar"]))
    # Android's own preview of the clipboard stands over the bar for so long.
    time.sleep(8)
    picture("r2-cut-light-unfolded")
    turned("cmd uimode night yes")
    page()
    check("it outlives a new look of the page", holds().get("cut") == line, holds())
    picture("r3-cut-dark-unfolded")
    turned("cmd device_state state 0")
    page()
    check("and a fold", holds().get("cut") == line, holds())
    picture("r4-cut-dark-folded")
    turned("cmd uimode night no")
    page()
    picture("r5-cut-light-folded")
    turned("cmd device_state state 2")
    page()
    lab("arm")
    adb("logcat", "-c")
    tap("chat_call")
    until("line connected", 12)
    hang_up()
    page()
    check("and a call", holds().get("cut") == line and holds().get("long") == "4000", holds())
    tap("chat_box")
    time.sleep(1.5)
    shell("input keyevent MOVE_END; input keyevent DEL; sleep 1")
    now = holds()
    check("changed to fit, the line goes", now.get("long") == "3999" and now.get("cut") == "no", now)
    shell("input text ab; sleep 1")
    now = holds()
    check("typed over the end, it comes", now.get("long") == "4000" and now.get("cut") == line, now)
    tap("chat_send")
    settled(8, typing="true")
    settled(20, typing="false")
    time.sleep(1)
    now = holds()
    check("sent, it goes", now.get("box") == "empty" and now.get("cut") == "no", now)
    back()
    clear()


def pictures_scenes():
    """Pictures from the web in an answer. The search is scripted, and so is the web but for one scene."""
    turned("cmd uimode night yes; settings put system font_scale 1.0")
    lab("keys")
    lab("arm")
    page()

    def ask(words, limit=25):
        clear()
        lab("chat-type", words)
        settled(6, typing="true")
        now = settled(limit, typing="false")
        time.sleep(1.5)
        return now if now.get("typing") == "false" else state()

    def size(name, n=0):
        x, y, right, low = shown(name)[n]["box"]
        return right - x, low - y

    def about(found, wide, high):
        return abs(found[0] - dp(wide)) <= 2 and abs(found[1] - dp(high)) <= 2

    one = "The Pebble lamp in red, 12 inches tall."
    clear()
    lab("chat-type", "picture of a lamp")
    now = settled(6, looking="true")
    check("the dots and what is looked for, until the picture is there", now.get("looking") == "true" and shown("chat_dots") and shown("chat_looking") and not shown("chat_web"), now)
    picture("p1-looking")
    now = settled(20, typing="false")
    time.sleep(1.5)
    found = shown("chat_web")
    check("one picture stands in the answer, with its sentence", now.get("last") == "ANSWER" and now.get("pictures") == "1" and now.get("hash") == digest(one) and len(found) == 1, now)
    check("260 dp wide in its own shape, with the website's name", about(size("chat_web"), 260, 173) and shown("chat_site") and not shown("chat_row"), found)
    x, y = middle(found[0]["box"])
    check("white behind a picture without a background", tones((found[0]["box"][0] + dp(20), y))[0] == (255, 255, 255))
    picture("p2-one-dark")
    log_now = log()
    check("nothing of the search in the log", "lab-lighting" not in adb("logcat", "-d", "-v", "raw", "-s", "AirhandTiming") and "Pebble" not in log_now)

    does(f"input swipe {x} {y} {x} {y} 900")
    check("holding it offers reply, share and delete", all(shown(n) for n in ("chat_reply", "chat_share", "chat_delete")))
    picture("p3-held")
    press("Reply")
    write("photo")
    tap("chat_send")
    settled(6, typing="true")
    now = settled(20, typing="false")
    check("a reply to it carries the picture", now.get("last") == "ANSWER" and now.get("hash") != digest("Photo bytes: null"), now)
    # The message bar keeps the keys after a reply, and its keyboard would leave the pictures less room. A new start has neither.
    kill()
    lab("arm")
    page()
    now = ask("picture of a lamp")
    tap("chat_web")
    time.sleep(1.5)
    large = tones((dp(200), dp(45)))
    picture("p4-large")
    check("a tap shows it large", large[0] == (0, 0, 0), large)
    back()
    adb("logcat", "-c")
    tap("chat_site")
    time.sleep(3)
    check("the website's name opens its page", "lab-lighting.example" in shell("dumpsys activity activities | grep -m3 'dat=https'") or APP not in shell("dumpsys activity activities | grep -m1 topResumed"))
    page()

    now = ask("pictures of lamps")
    check("several stand in a row below their sentence", now.get("pictures") == "3" and len(views().get("chat_web", [])) == 3 and shown("chat_row") and now.get("hash") == digest("Here are three."), now)
    check("each 176 dp square", about(size("chat_web"), 176, 176), shown("chat_web"))
    picture("p5-row-dark")
    left, top, right, low = shown("chat_row")[0]["box"]
    before = tones(*[(n, (top + low) // 2) for n in range(left + dp(20), right - dp(20), dp(20))])
    shell(f"input swipe {right - dp(60)} {(top + low) // 2} {left + dp(60)} {(top + low) // 2} 400; sleep 1")
    after = tones(*[(n, (top + low) // 2) for n in range(left + dp(20), right - dp(20), dp(20))])
    wide = int(re.findall(r"(\d+)x", shell("wm size"))[-1]) > dp(3 * 188 + 48)
    check("the row is swiped sideways", wide or before != after)
    shell(f"input swipe {left + dp(60)} {(top + low) // 2} {right - dp(60)} {(top + low) // 2} 400; sleep 1")
    # The bar grows when a message is being replied to.
    box = views()["chat_bar"][0]["box"]
    check("and never begins a reply", abs(box[3] - box[1] - dp(56)) <= 1, box)
    picture("p6-row-swiped")
    first = shown("chat_web")[0]["box"]
    x, y = middle(first)
    does(f"input swipe {x} {y} {x} {y} 900")
    check("one of the row can be held", all(shown(n) for n in ("chat_reply", "chat_share", "chat_delete")) and not shown("chat_copy") and not shown("chat_select"))
    picture("p7-row-held")
    back()
    before = state()
    lab("chat-picture-gone", "2")
    time.sleep(2)
    now = state()
    check("one of the row is deleted, with its file", now.get("pictures") == "2" and int(now.get("files", 0)) == int(before.get("files", 0)) - 1 and len(views().get("chat_web", [])) == 2, (before, now))

    turned("cmd uimode night no")
    page()
    picture("p8-row-light")
    ask("picture of a lamp")
    picture("p9-one-light")
    turned("settings put system font_scale 1.8")
    page()
    check("large letters: the picture keeps its size", about(size("chat_web"), 260, 173) and shown("chat_site"), views().get("chat_web"))
    picture("p10-large-letters")
    turned("settings put system font_scale 1.0; cmd uimode night yes")

    turned("cmd device_state state 0")
    page()
    time.sleep(1)
    folded = shown("chat_web")
    check("folded, it is still there", len(folded) == 1 and abs(folded[0]["box"][2] - folded[0]["box"][0] - dp(260)) <= dp(12), folded)
    picture("p11-folded-one")
    ask("pictures of lamps")
    picture("p12-folded-row")
    left, top, right, low = shown("chat_row")[0]["box"]
    shell(f"input swipe {right - dp(40)} {(top + low) // 2} {left + dp(40)} {(top + low) // 2} 400; sleep 1")
    picture("p13-folded-row-swiped")
    turned("cmd device_state state 2")
    page()

    now = ask("picture as recorded")
    check("asked for one, it shows one, whatever the planner chose", now.get("pictures") == "1" and now.get("hash") == digest(RECORDED) and len(shown("chat_web")) == 1 and not shown("chat_row"), now)
    picture("p18-recorded")
    now = ask("picture of none")
    check("none found is said in words", now.get("last") == "ANSWER" and now.get("pictures") == "0" and now.get("hash") == digest(NONE) and not shown("chat_web"), now)
    picture("p14-none")
    now = ask("picture from its page")
    check("without pictures the page's own is taken", now.get("pictures") == "1", now)
    now = ask("picture that is real")
    check("a real one over the web's own connection", now.get("pictures") == "1", (now, adb("logcat", "-d", "-v", "raw", "-s", "AirhandTiming")[-300:]))
    picture("p15-real")
    shell("svc wifi disable; svc data disable; sleep 4")
    now = ask("picture that is real")
    check("without a network it says that there is none", now.get("last") == "ANSWER" and now.get("pictures") == "0" and now.get("hash") == digest(NONE), now)
    shell("svc wifi enable; svc data enable; sleep 6")

    clear()
    opened = call()
    adb("logcat", "-c")
    lab("say", "picture of a lamp")
    said = until("The picture is in the chat.")
    page()
    time.sleep(2)
    now = state()
    check("in a call it goes into the chat, and the voice says so", opened and said and now.get("last") == "FROM_CALL" and now.get("pictures") == "1" and shown("chat_web"), (opened, said, now))
    picture("p16-from-call")
    hang_up()

    lab("arm")
    page()
    clear()
    lab("chat-type", "picture that is slow")
    time.sleep(2)
    lock()
    settled(40, typing="false")
    check("on a locked phone it waits sealed", outbox() == 1)
    unlock()
    page()
    time.sleep(2)
    now = state()
    check("and opens after the unlock", now.get("last") == "ANSWER" and now.get("pictures") == "1" and shown("chat_web"), now)
    picture("p17-after-unlock")
    kill()
    page()
    time.sleep(2)
    now = state()
    check("it is there after a restart of the app", now.get("pictures") == "1" and shown("chat_web"), now)
    clear()
    check("deleted with its bubble", state().get("files") == "0", state())


def voice_log():
    return adb("logcat", "-d", "-v", "raw", "-s", "AirhandVoice", "AirhandCallLab")


def voice_scenes():
    """The owner speaks up while the voice talks. The sound is a tone; what counts is when the speaker gets it."""
    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    service()
    lab("keys")
    lab("arm")
    call()
    for words, what in (("yeah", "a small word leaves the voice alone"), ("open the clock", "a request ends it with its sentence"), ("stop", "a stop is at once")):
        # Nothing of the scene before is played or done any more.
        wait(lambda: facts().get("busy") != "true", 15)
        time.sleep(2)
        lab("word", "tell me about the lamps")
        time.sleep(1)
        adb("logcat", "-c")
        lab("talk")
        time.sleep(1.2)
        lab("say" if words.startswith("open") else "word", words)
        time.sleep(11)
        text = voice_log()
        ended = re.findall(r"Live voice ended reason=(\w+) .*?after_ms=(\d+)", text)
        heard = sum(int(n) for n in re.findall(r"Live audio submit reason=(?:speech|finishing) ms=(\d+)", text))
        cut = "Track flush" in text
        # The sentence is 2.4 s long, and the word's caption is said to begin 0.9 s before it comes.
        ok = {"yeah": not cut and 7_000 <= heard <= 7_300, "open the clock": not cut and ended and ended[0][0] == "sentence" and int(ended[0][1]) <= 3_300
              and text.find("planner #1") < text.find("Live voice ended"), "stop": cut and ended and ended[0][0] == "at_once"}[words]  # The scripted voice does not hear the stop and talks on.
        check(what, ok, (cut, ended, heard, "spoke_up" in text))
    hang_up()


def player_scenes():
    """A film on a web page in front: its buttons hide, and its media session tells of a change late. Asked for directly and by the planner's step."""
    access = f"{APP}/dev.airhand.phone.PlaybackAccess"
    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    shell(f"cmd notification allow_listener {access}")
    service()
    lab("keys")
    check("a call opens", call())

    def page_log():
        return adb("logcat", "-d", "-v", "raw", "-s", "AirhandLabPage")

    def film(late, players=1):
        wait(lambda: facts().get("busy") != "true", 15)
        adb("logcat", "-c")
        shell(f"am start -W -S -n dev.airhand.lab/.FilmActivity --ei late {late} --ei players {players}")
        wait(lambda: "FilmActivity" in focus() and "film plays" in page_log())
        # The session's own report of the start has to be over.
        time.sleep(max(late, 0) / 1000 + 1)
        picture(f"film-{late}-{players}")

    def asks(words, ready):
        adb("logcat", "-c")
        lab("say", words)
        wait(lambda: ready(log()), 20)
        # Nothing more may come.
        time.sleep(1.5)
        return log(), page_log()

    told = lambda text: "session.commentary" in text or "session.thinking" in text
    try:
        for late in (50, 200, 450, 1300):
            film(late)
            for words, done_, asked_ in (("pause the video", "film paused", "asked pause"), ("play the video", "film plays", "asked play")):
                text, page_ = asks(words, told)
                check(f"{words}, told {late} ms late: done once, without the planner", page_.count(asked_) == 1 and page_.count(done_) == 1
                      and "touched" not in page_ and "planner #" not in text and "confirm" not in text and told(text), (text, page_))
            for value, done_, says_ in (("pause", "film paused", "is paused now"), ("play", "film plays", "is playing now")):
                text, page_ = asks(f"film {value}", lambda now: "planner #2" in now)
                check(f"the planner's {value}, told {late} ms late: done once and confirmed", page_.count(f"asked {value}") == 1 and page_.count(done_) == 1
                      and f"last=The player in this app {says_}" in text, (text, page_))
        film(-1)
        text, page_ = asks("pause the video", lambda now: "confirm" in now)
        check("a player that never tells is asked once, and that is said", page_.count("asked pause") == 1 and "confirm" in text and "planner #" not in text, (text, page_))
        film(-1)
        text, page_ = asks("film pause", lambda now: "planner #2" in now)
        check("the planner hears that it is not confirmed", page_.count("asked pause") == 1 and "has not confirmed it" in text, (text, page_))
        for players in (2, 0):
            film(450, players)
            text, page_ = asks("film pause", lambda now: "planner #2" in now)
            check(f"with {players} players the media key goes out", "last=Sent pause to the media player." in text, (text, page_))
    finally:
        hang_up()
        shell(f"cmd notification disallow_listener {access}; am force-stop dev.airhand.lab")


def next_scenes():
    """Photos that all carry the same words: the next one is noticed by its picture, and "next" turns on without the planner."""
    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    service()
    lab("keys")
    check("a call opens", call())
    lab("repeats")

    def place():
        return float((re.findall(r"^pos (\S+)", adb("logcat", "-d", "-v", "raw", "-s", "LabGallery"), re.M) or ["-1"])[-1])

    def asks(words):
        """How often the lab's planner was asked, where the photos stand, and the log."""
        wait(lambda: facts().get("busy") != "true", 15)
        adb("logcat", "-c")
        lab("say", words)
        wait(lambda: "Scroll ->" in adb("logcat", "-d", "-v", "raw", "-s", "AirhandHands"), 15)
        wait(lambda: facts().get("busy") != "true", 15)
        time.sleep(1.5)
        text = adb("logcat", "-d", "-v", "raw", "-s", "AirhandHands", "AirhandTiming")
        return log().count("planner #"), place(), text

    try:
        for scene in ("alike", "alike-bare", "alike-film", "alike-last", "alike-film-last"):
            adb("logcat", "-c")
            shell(f"am start -W -S -n dev.airhand.lab/.GalleryActivity --es scene {scene}")
            wait(lambda: "GalleryActivity" in focus())
            time.sleep(2)
            picture(scene)
            asked_, at, text = asks("turn the photo")
            if scene.endswith("last"):
                check(f"{scene}: nothing came, and the planner looks", asked_ > 1 and "Scroll -> Unchanged" in text, (asked_, at, text[-1500:]))
                continue
            check(f"{scene}: the next photo is noticed", asked_ == 1 and at == 1 and "Scroll -> Changed" in text, (asked_, at, text[-1500:]))
            for n in (2, 3):
                asked_, at, text = asks("next")
                check(f"{scene}: next, without the planner, photo {n + 1}", asked_ == 0 and at == n, (asked_, at, text[-1500:]))
    finally:
        hang_up()
        shell("am force-stop dev.airhand.lab")


def early_scenes():
    """An app is opened while the owner is still speaking. The speech is made up by the phone itself and goes into the call in the place of
    the microphone. The recognizer that listens along is the real one; the answers of the decision model and of the planner are prepared."""
    shell("input keyevent WAKEUP; wm dismiss-keyguard; setprop log.tag.AirhandHeadStart S")
    service()
    lab("keys")

    def begins():
        lab("arm")
        home_screen()
        adb("logcat", "-c")
        lab("head-call")
        return until("line connected", 12) and wait(lambda: facts().get("recordings") not in (None, "0"), 10)

    def lines():
        return adb("logcat", "-d", "-v", "raw", "-s", "AirhandCallLab", "AirhandTiming", "AirhandHands", "AirhandVoice")

    def seen(word, limit=40):
        return wait(lambda: word in lines(), limit)

    def says(words, certain, app="Clock", late=1600, watched=True, meanwhile=lambda: None):
        # The app of the request before is over, and the phone's own service sees the home screen.
        wait(lambda: facts().get("busy") != "true", 15)
        home_screen()
        time.sleep(1)
        adb("logcat", "-c")
        lab("head-plan", f"{app}|{certain}|700")
        until("head planned", 10)
        adb("logcat", "-c")
        lab("head-say", f"{late}|{words}")
        meanwhile()
        if watched:
            seen("head watched")
        return lines()

    def in_time(certain, before=lambda: None):
        """A sentence whose app has to be open before the request comes, 1.6 s after the last word. When the log says that SpokenHand had decided in time and this lab was
        too slow to open the app by then, that says nothing about SpokenHand, so the sentence comes once more, three times in all. How often it came, and the log of the last."""
        for turn in range(1, 4):
            before()
            text = says(long, certain)
            decided, there, asked_for = (text.find(line) for line in ("app=true fits=true", "OpenApp -> Changed", "head handed_over"))
            if 0 < there < asked_for or not 0 < decided < asked_for:
                break
            print(f"       too slow a lab to open the app in time, #{turn}: {re.findall(r'Head start open done=.*', text)}", flush=True)
        return turn, text

    def opened(text):
        return len(re.findall(r"^OpenApp ->", text, re.M))

    long = "Open the clock and set a timer for ten minutes and thirty seconds"
    check("a call opens", begins())
    text = says(long, "clock and")
    check("switched off nobody listens and all is as today", "Head start" not in text and "head question" not in text and opened(text) == 1 and "told=true" not in text, text)
    hang_up()
    shell("setprop log.tag.AirhandHeadStart I")
    check("a call opens with it", begins())
    _, text = in_time("clock and")
    check("the app is open before the request comes, once", 0 < text.find("OpenApp -> Changed") < text.find("head handed_over") and opened(text) == 1, text)
    check("its request finds it there and is told so", "Head start request opened=true" in text and "planner #1 app=Clock told=true" in text and "head request=over" in text, text)
    check("the voice says nothing of it before the request", "to_live session.commentary" not in text.split("Head start request")[0], text)
    text = says("What do you think of the clock on this phone", "", late=-1)
    check("nothing is opened that is not certain", text.count("head question") > 1 and opened(text) == 0, text)
    text = says(long, "clock and", late=-1)
    check("without a request the app stays and is counted", opened(text) == 1 and "no_request opened=true" in text and "head front=Pixel_Launcher" not in text, text)
    # The voice speaks at the same time: a tone here, which the microphone does not hear, as with a good echo filter.
    # As GPT Live does it: its words, and then silence that is played for as long as the owner speaks. The sentence begins while it still talks.
    over_voice, text = in_time("clock and", lambda: lab("head-over", "12"))
    check("a sentence begins while it speaks, and the app opens", "audio submit reason=speech" in text and 0 < text.find("OpenApp -> Changed") < text.find("head handed_over") and opened(text) == 1
          and "over_voice=true" in text and "Head start request opened=true" in text, text)
    # A phone with a poor filter: SpokenHand's own voice comes back into the microphone, softly and as loud as the owner, and nobody else speaks.
    for softer in (37, 0):
        lab("head-echo", f"{softer}|0|I can open the clock and show you the timer")
        text = says("", "clock", late=-1)
        check(f"SpokenHand's own words open nothing, {softer} dB softer than the owner", "audio submit reason=speech" in text and "head question" not in text and opened(text) == 0, text)
    text = says(long, "clock and", late=-1)
    check("the owner's next sentence opens its app again", opened(text) == 1, text)
    # Both at once on such a phone: the beginning of the owner's sentence may be lost.
    lab("head-echo", "0|900|I can open the clock and show you the timer and the alarm")
    text = says(long, "clock", late=-1)
    check("a sentence with SpokenHand's own words in it opens nothing", "last_word" in text and opened(text) == 0, text)
    # Its sentence takes 2.4 s.
    _, text = in_time("clock and", lambda: (lab("head-talk", "40"), time.sleep(3)))
    check("after SpokenHand has spoken an app opens early all the same", 0 < text.find("OpenApp -> Changed") < text.find("head handed_over") and opened(text) == 1
          and "Head start request opened=true" in text, text)
    # A warning needs the recognizer for a spoken Stop.
    lab("arm")
    time.sleep(1)
    seen("ears open", 5)
    adb("logcat", "-c")
    lab("say", "send Ari that I am running late")
    ready = seen("recognizer_ready", 40) or seen("recognizer_started", 1)
    time.sleep(4)
    text = lines()
    warned = text[text.find("planner #"):]
    check("the log counts who was heard over SpokenHand", re.search(rf"ears let_go=request times=\d+ spoke_ms=[1-9]\d{{3,}} over_voice={'[4-9]' if over_voice == 1 else '[1-9][0-9]?'} opened_over=[1-{over_voice}] own_words=3$", text, re.M), text)
    check("the ears are free before a warning", ready and "ears let_go=request" in text and "android_8" not in text and "ears open" not in text[:text.find("recognizer_started")], text)
    lab("word", "stop")
    seen("Stop requested", 10)
    text = says(long, "clock and", watched=False, late=-1, meanwhile=lambda: (time.sleep(.5), lock()))
    asked = text.count("head question")
    time.sleep(3)
    adb("logcat", "-c")
    lab("head-say", "-1|" + long)
    # Nobody listens: the whole sentence, 5 s, and as long again as a question would take.
    time.sleep(9)
    check("on a locked phone nobody listens", "head question" not in lines() and opened(lines()) == 0, (asked, lines()))
    unlock()
    text = says(long, "clock and", watched=False, late=-1, meanwhile=lambda: (seen("head question", 10), lab("chat-hang-up")))
    time.sleep(4)
    check("when the call ends the question is given up", "OpenApp ->" not in lines(), lines())
    # A recognizer that does not take the sound it is given would listen with a microphone of its own.
    lab("head-deaf", "on")
    adb("logcat", "-c")
    begins()
    gone = seen("ears gone=", 10)
    text = says(long, "clock and")
    lab("state")
    seen("state awake", 8)
    check("ears that do not take the sound are ended, and the call goes on as today", gone and "head question" not in text and opened(text) == 1 and "head request=over" in text
          and "recordings=1" in lines().split("state awake")[-1], lines())
    lab("head-deaf", "off")
    hang_up()
    shell("setprop log.tag.AirhandHeadStart S")


def lay(folder):
    """Lays the invented files into the app's own cache, where the lab picks them, and one where Android's picker finds it."""
    adb("push", str(folder), "/data/local/tmp/lab-files", timeout=300)
    shell(f"run-as {APP} rm -rf cache/lab-files; chmod -R 755 /data/local/tmp/lab-files; run-as {APP} cp -r /data/local/tmp/lab-files cache/lab-files; "
          "mkdir -p /sdcard/Download; cp '/data/local/tmp/lab-files/Lease 2027.pdf' '/data/local/tmp/lab-files/Budget.xlsx' /sdcard/Download/; touch /sdcard/Download/*2027.pdf /sdcard/Download/Budget.xlsx; "
          "content call --uri content://media --method scan_volume --arg external_primary > /dev/null; rm -rf /data/local/tmp/lab-files", 300)


def memory(name=APP):
    """Kilobytes that the process holds in all, and the part of Java."""
    said = shell(f"dumpsys meminfo {name}")
    return tuple(int((re.search(what + r":?\s+(\d+)", said) or [0, 0])[1]) for what in ("TOTAL PSS", "Java Heap"))


def files_scenes(large):
    """Files on a message. They are invented, the planner is scripted, and what it is given is what a real one would get."""
    turned("cmd uimode night yes; settings put system font_scale 1.0; cmd device_state state 2")
    lab("keys")
    lab("arm")
    page()
    clear()
    with tempfile.TemporaryDirectory() as folder:
        lay(lab_files.make(folder, large))
    adb("logcat", "-G", "8M")
    adb("logcat", "-c")

    def take(*names, limit=25):
        adb("logcat", "-c")
        lab("chat-take", "|".join(names))
        until("chat taken", limit)
        time.sleep(1)
        return state()

    def crosses():
        while shown("chat_thing_gone"):
            tap("chat_thing_gone")
            time.sleep(.6)

    def send(words="", limit=25):
        """Typed and sent by hand, then waits for the answer."""
        if words:
            tap("chat_box")
            time.sleep(1)
            shell("input text '" + words.replace(" ", "%s") + "'")
            time.sleep(1)
        tap("chat_send")
        settled(6, typing="true")
        now = settled(limit, typing="false")
        time.sleep(1)
        return now

    def ask(names, words, limit=30):
        lab("chat-file", names + "::" + words)
        settled(8, typing="true")
        now = settled(limit, typing="false")
        time.sleep(1)
        return now

    there = digest("It is there.")
    wide = lambda box: box[2] - box[0]
    high = lambda box: box[3] - box[1]

    # ---- Picking
    crosses()
    left, top, right, low = views()["chat_bar"][0]["box"]
    # As a finger does, which rests a moment: the button gets smaller and back again.
    x, y = left + dp(28), low - dp(28)
    does(f"input swipe {x} {y} {x} {y} 80")
    check("the plus button offers a photo from the camera, one from the phone, and a file", all(shown(n) for n in ("chat_take", "chat_choose", "chat_pick_file"))
          and shown("chat_take")[0]["box"][1] < shown("chat_choose")[0]["box"][1] < shown("chat_pick_file")[0]["box"][1], views().get("chat_pick_file"))
    picture("f1-menu")
    lab("chat-press", "chat_pick_file")
    time.sleep(4)
    top_app = shell("dumpsys activity activities | grep -m1 topResumed")
    check("File opens Android's own picker", "documentsui" in top_app, top_app)
    first, second = [middle(v["box"]) for v in views("com.google.android.documentsui").get("item_root", [])[:2]]
    shell(f"input swipe {first[0]} {first[1]} {first[0]} {first[1]} 900; sleep 1; input tap {second[0]} {second[1]}; sleep 1")
    picture("f2-picker")
    # "Select" stands at the top right while something is marked, left of the three dots.
    width = int(re.findall(r"(\d+)x", shell("wm size"))[-1])
    x, y = width - dp(78), dp(53)
    does(f"input tap {x} {y}")
    now = state()
    check("two files at once come from there", len(shown("chat_thing_gone")) == 2 and now.get("notice") == "null", (now, (x, y)))
    picture("f2-picked")
    crosses()

    now = take("Lease 2027.pdf", "Budget.xlsx")
    tiles = shown("chat_file")
    check("two files stand in the bar, each with its own cross", now.get("drafts") == "2" and len(tiles) == 2 and len(shown("chat_thing_gone")) == 2 and shown("chat_send"), (now, tiles))
    check("a tile is 64 dp high and at least 190 wide", all(abs(high(t["box"]) - dp(64)) <= dp(3) and wide(t["box"]) >= dp(189) for t in tiles), tiles)
    check("the newest bubble stays above the bar", views()["chat_page"][0]["shown"])
    picture("f3-two-files")
    tap("chat_thing_gone")
    time.sleep(1)
    now = state()
    check("its cross takes a file away, from the disk too", now.get("drafts") == "1" and len(shown("chat_file")) == 1, now)
    crosses()

    # ---- What is refused
    lines = {"Locked.pdf": "has a password, so it can’t be read.", "Locked.docx": "has a password, so it can’t be read.", "Old.doc": "is in an older Office format. Save it as .docx, .xlsx or .pptx first.",
             "Empty.txt": "is empty.", "Broken.pdf": "is damaged and can’t be read.", "Broken.docx": "is damaged and can’t be read.", "Archive.zip": "is a kind of file that can’t be read here.", "Film.mp4": "is a kind of file that can’t be read here."}
    for name, why in lines.items():
        now = take(name)
        check(f"refused: {name}", now.get("notice") == digest(f"“{name}” {why}") and now.get("drafts") == "0" and not shown("chat_file"), now)
    now = take("Locked.pdf", "Old.doc", "Budget.xlsx")
    both = "\n".join(f"“{n}” {lines[n]}" for n in ("Locked.pdf", "Old.doc"))
    check("each has its own line, and the good one is taken", now.get("notice") == digest(both) and now.get("drafts") == "1", now)
    picture("f4-refused")
    crosses()

    # ---- Five things
    now = take("Lease 2027.pdf", "Budget.xlsx", "Garden talk.pptx", "Offer Birch.docx", "A very long name for a small file about the garden and its many paths.md", "Club news.txt")
    check("five things and not six", now.get("drafts") == "5" and now.get("notice") == digest("Up to five photos and files go with one message."), now)
    bar = views()["chat_bar"][0]["box"]
    check("the bar scrolls inside and its text row stays", high(bar) < dp(56 + 256 + 20) and shown("chat_box") and shown("chat_send") and bar[1] > 0, bar)
    picture("f5-five")
    x = (bar[0] + bar[2]) // 2
    shell(f"input swipe {x} {bar[1] + dp(220)} {x} {bar[1] + dp(20)} 300; sleep 1")
    picture("f6-five-scrolled")
    tap("chat_box")
    time.sleep(2)
    bar = views()["chat_bar"][0]["box"]
    check("with the keyboard the text row is still in view", high(shown("chat_box")[0]["box"]) >= dp(18) and views()["chat_box"][0]["box"][3] <= bar[3], (bar, views()["chat_box"]))
    picture("f7-five-keyboard")
    back()
    now = send()
    check("a message with files only is sent, and answered", now.get("typed") == "A" and now.get("docs") == "5" and now.get("drafts") == "0", now)
    tiles = [t["box"] for t in views().get("chat_file", [])]
    check("all five stand in the bubble, equally wide", len(tiles) == 5 and not shown("chat_thing_gone") and len({wide(t) for t in tiles}) == 1 and wide(tiles[0]) >= dp(189), tiles)
    names = views()["chat_file_name"]
    check("a long name stays on one line inside the bubble", max(high(n["box"]) for n in names) - min(high(n["box"]) for n in names) <= 2, names)
    picture("f8-five-sent")

    # ---- What the planner is given
    page()
    clear()
    check("deleted with the messages", state().get("docs") == "0" and not shell(f"run-as {APP} find no_backup/chat/files -type f").strip(), state())
    given = {"Lease 2027.pdf": "file has --- 3: page 3+notice in writing, from June 1+Up to four hens", "Budget.xlsx": "file has sheet “Spending”+A4: Garden | B4: 88.6+Rent rises to 1500",
             "Garden talk.pptx": "file has --- 2: slide 2+Sow peas in March", "Offer Birch.docx": "file has # Offer from Birch Painters+Total | $2,790+--- 2: page 2",
             "Grüße.csv": "file has Größe+1,50 m;80 €", "Pump manual.pdf": "file has Outline:+150: Pump manual+Beginning:+--- 1: page 1", "Shed plan.pdf": "file has Two coats of green paint"}
    for name, words in given.items():
        now = ask(name, words)
        check(f"read as it is: {name}", now.get("hash") == there, now)
    now = ask("Harbor receipt.pdf", "file pages")
    check("a scan goes along as pictures", now.get("hash") == digest("Pages seen: 2"), now)
    if PICTURES:
        for n in range(2):
            raw = subprocess.run(["adb", "-s", SERIAL, "exec-out", f"run-as {APP} cat cache/lab-page{n}.jpg"], capture_output=True).stdout
            (PICTURES / f"f9-scan-{n + 1}.jpg").write_bytes(raw)
    now = ask("Pump manual.pdf", "file finds E-47")
    check("the planner finds a word deep in a long file by a step of its own", now.get("hash") == digest("Found it. It is on page 3."), now)
    lab("chat-type", "file finds hens+rooster")
    settled(6, typing="true")
    now = settled(20, typing="false")
    check("a later question without a file hears which files there are", now.get("typed", "").endswith("A") and now.get("hash") == digest("Not found."), now)

    # ---- In the chat
    page()
    clear()
    adb("logcat", "-c")
    lab("chat-file", "Budget.xlsx::file slow")
    now = settled(10, looking="true")
    check("while it reads: the dots with the magnifier and the file's name", now.get("looking") == "true" and "work=Reading Budget.xlsx." in log() and shown("chat_dots") and shown("chat_looking"), now)
    picture("f10-reading")
    settled(20, typing="false")
    time.sleep(1)
    box = shown("chat_file")[0]["box"]
    x, y = middle(box)
    does(f"input tap {x} {y}")
    top_app = shell("dumpsys activity activities | grep -m1 topResumed")
    no_app = digest("No app on this phone can open this file.")
    check("a tap opens it in another app, or says that there is none", APP not in top_app or state().get("notice") == no_app, (top_app, state()))
    picture("f11-opened")
    page()
    ask("Lease 2027.pdf", "file has 60 days")
    x, y = middle(shown("chat_file")[-1]["box"])
    does(f"input tap {x} {y}")
    top_app = shell("dumpsys activity activities | grep -m1 topResumed")
    check("a PDF opens in the phone's own viewer", APP not in top_app, top_app)
    picture("f11-opened-pdf")
    back()
    page()
    lab("chat-type", "file copies 60+writing")
    settled(6, typing="true")
    now = settled(20, typing="false")
    said = "Copied 26 characters to the clipboard. “60 days' notice in writing”. Character for character as it stands there. Do not copy it again."
    check("words of a file are copied by the phone itself", now.get("hash") == digest(said), now)
    lab("chat-type", "file copies tenant+nowhere")
    settled(6, typing="true")
    now = settled(20, typing="false")
    check("and words that stand there often are not", now.get("hash") == digest("The first words stand there 12 times. Nothing was copied. Name more of them, so that they stand there once."), now)
    lab("chat-type", "file copies 60+nowhere")
    settled(6, typing="true")
    now = settled(20, typing="false")
    check("nor is anything whose end is not there", now.get("hash") == digest("The last words do not stand in the text after the first ones. Nothing was copied. "
          "Take them exactly from the text; ReadText shows it."), now)
    clear()
    ask("Budget.xlsx", "file slow")
    # The box may have moved with the line above the bar.
    x, y = middle(shown("chat_file")[0]["box"])
    does(f"input swipe {x} {y} {x} {y} 900")
    check("holding it offers reply, share and delete", all(shown(n) for n in ("chat_reply", "chat_share", "chat_delete")))
    picture("f12-held")
    lab("chat-press", "chat_share")
    time.sleep(3)
    top_app = shell("dumpsys activity activities | grep -m1 topResumed")
    check("it can be shared", APP not in top_app, top_app)
    picture("f13-share")
    back()
    page()
    x, y = middle(shown("chat_file")[0]["box"])
    does(f"input swipe {x} {y} {x} {y} 900")
    lab("chat-press", "chat_reply")
    time.sleep(1.5)
    picture("f14-replying")
    now = send("file has sheet")
    check("a reply says which file is meant", now.get("hash") == there, now)
    back()
    picture("f15-reply-sent")
    kill()
    page()
    time.sleep(2)
    now = state()
    check("after a restart of the app everything is there", now.get("docs") == "1" and shown("chat_file"), now)
    lab("arm")
    lab("chat-type", "file finds Garden")
    settled(6, typing="true")
    now = settled(20, typing="false")
    check("and it can be asked about", now.get("hash") == digest("Found it. It is on page 3."), now)
    adb("logcat", "-c")
    lab("chat-file", "Offer Birch.docx::what is it")
    time.sleep(8)
    # All of the app's own tags but the lab's, which names what the lab asks for.
    own = "\n".join(line for line in adb("logcat", "-d", "-v", "brief").splitlines() if re.match(r"./Airhand", line) and "AirhandCallLab" not in line)
    check("no name and no word of a file in the log", "Chat file taken" in own and "Birch" not in own and "Painters" not in own, own[-300:])
    clear()

    # ---- Deleted, while the message stays
    ask("Budget.xlsx|Lease 2027.pdf", "file has Garden")
    lab("chat-type", "pictures of lamps")
    settled(6, typing="true")
    settled(20, typing="false")
    lab("chat-kinds")
    time.sleep(3)
    before = state()
    adb("logcat", "-c")
    lab("chat-kept")
    check("all that is kept is counted", until("chat kept FILE=2 PHOTO=1 WEB=3", 6), log()[-200:])
    page()
    picture("f21-before-deleting")
    for sort, left in (("FILE", "FILE=0 PHOTO=1 WEB=3"), ("PHOTO", "FILE=0 PHOTO=0 WEB=3"), ("WEB", "FILE=0 PHOTO=0 WEB=0 bytes=0")):
        lab("chat-kept", sort)
        check(f"deleted without their messages: {sort}", until("chat kept " + left, 6), log()[-200:])
    time.sleep(2)
    now = state()
    check("the messages stay", now.get("bubbles") == before.get("bubbles") and now.get("docs") == "0" and now.get("files") == "0", (before, now))
    check("each keeps a tile in its place, and nothing of it opens", len(views().get("chat_file", [])) == 6 and not views().get("chat_photo") and not views().get("chat_web"), views().get("chat_file"))
    picture("f22-deleted")
    shell("input swipe 500 700 500 1500 300; sleep 1")
    picture("f23-deleted-above")
    page()

    # ---- Looks
    clear()
    lab("chat-file", "Budget.xlsx::file slow")
    settled(8, looking="true")
    lab("chat-kept", "FILE")
    now = settled(20, typing="false")
    check("deleted in the middle of an answer is no fault", now.get("last") == "ANSWER", now)
    clear()
    ask("Lease 2027.pdf", "file has 60 days")
    ask("Budget.xlsx|A very long name for a small file about the garden and its many paths.md", "file has Garden")
    take("Lease 2027.pdf", "Offer Cedar.docx")
    picture("f16-dark")
    turned("cmd uimode night no")
    page()
    now = state()
    check("what is not sent yet outlives a new look of the page", now.get("drafts") == "2" and len(shown("chat_thing_gone")) == 2, now)
    picture("f17-light")
    turned("settings put system font_scale 1.8")
    page()
    check("large letters: tiles and text row are there", shown("chat_thing_gone") and shown("chat_box") and shown("chat_file"))
    picture("f18-large-letters")
    turned("settings put system font_scale 1.0; cmd uimode night yes; cmd device_state state 0")
    page()
    time.sleep(1)
    now = state()
    bar = views()["chat_bar"][0]["box"]
    check("folded, all of it is still there", now.get("drafts") == "2" and len(shown("chat_thing_gone")) == 2 and all(t["box"][2] <= bar[2] for t in shown("chat_file")), (now, shown("chat_file")))
    picture("f19-folded")
    take("Pump manual.pdf", "Garden talk.pptx", "Club news.txt")
    tap("chat_box")
    time.sleep(2)
    bar = views()["chat_bar"][0]["box"]
    check("folded with five things and the keyboard the text row is in view", high(shown("chat_box")[0]["box"]) >= dp(18) and shown("chat_box")[0]["box"][3] <= bar[3], (bar, shown("chat_box")))
    picture("f20-folded-five")
    back()
    crosses()
    turned("cmd device_state state 2")
    page()

    # ---- A locked phone, and a call
    clear()
    lab("chat-file", "Lease 2027.pdf::file slow")
    settled(8, looking="true")
    lock()
    settled(30, typing="false")
    check("asked, then locked: the answer waits sealed", outbox() == 1)
    check("sealed on the disk", "notice" not in shell(f"run-as {APP} sh -c 'cat no_backup/chat/files/*' | strings | grep -i -m1 notice"))
    unlock()
    page()
    time.sleep(2)
    now = state()
    check("and is there after the unlock", now.get("hash") == digest("That took a while.") and now.get("docs") == "1", now)
    opened = call()
    adb("logcat", "-c")
    lab("say", "file finds hens")
    check("in a call a file of the chat can be asked about", opened and until("Found it. It is on page 3."), log()[-300:])
    hang_up()
    lab("arm")
    page()

    if large:
        clear()
        before = memory()
        adb("logcat", "-c")
        lab("chat-take", "Large.pdf")
        most = before
        end = time.monotonic() + 60
        while time.monotonic() < end and "chat taken" not in log():
            most = max(most, memory())
        now = state()
        check("50 MB are taken", now.get("drafts") == "1", now)
        until_read = time.monotonic() + 30
        while time.monotonic() < until_read and "Chat file read" not in adb("logcat", "-d", "-v", "raw", "-s", "AirhandTiming"):
            most = max(most, memory())
        now = send("file has copper kettle")
        most = max(most, memory())
        for line in re.findall(r"Chat file .*", adb("logcat", "-d", "-v", "raw", "-s", "AirhandTiming")):
            print("     ", line)
        print(f"      memory in KB, all and Java: before {before}, at most {most}")
        check("and read to the end", now.get("hash") == there, now)
        check("without holding the file in the memory", most[0] - before[0] < 60_000, (before, most))
        now = take("Too large.pdf")
        check("more than 50 MB are refused", now.get("notice") == digest("“Too large.pdf” is larger than 50 MB."), now)
    clear()
    shell(f"run-as {APP} rm -rf cache/lab-files; rm -f '/sdcard/Download/Lease 2027.pdf' /sdcard/Download/Budget.xlsx")
    check("nothing is left behind", not shell(f"run-as {APP} find no_backup/chat/files cache/reading -type f").strip())


def says(name, limit=8):
    """What a counter in Setup shows, once it has counted."""
    def now():
        before = log().count(f"chat says {name}=")
        lab("chat-says", name)
        found = wait(lambda: re.findall(rf"^chat says {name}=(.+)$", log(), re.M)[before:], 5)
        return found and found[-1] not in ("null", " ") and found[-1]
    return wait(now, limit) or ""


KEYS = ["API keys", "SpokenHand works with your own keys. They are protected by Android Keystore."]
SETUP = ("AI Models", "Calls", "Memory", "History", "Skills", "Instructions", "Shortcuts", "Permissions", "Export and import", "Logs")


BOXES = {
    "Planner": "The AI that works out the steps on your phone, does them and looks things up on the web.",
    "Helper": "The AI that finds pictures, sums up long conversations and sorts what you add while a task is running. It uses low effort.",
    "Decision model": "A very small AI that answers through the Decisions API of OpenAI or Google. It reads each request, the name of the open app and the names of your apps. In a call it reads your words as you speak. "
                      "It picks the skills the planner needs and recognizes simple requests, which your phone then does right away. It also reads whom a message, call or purchase is for, what the voice asks you about it, with the words of your message, and what you answer.",
}
#: Its two models in the list.
LUNA, GEMINI = "OpenAI Decisions API\nOpenAI", "Gemini Decision 2\nGoogle"
#: A last box of AI Models, with nothing to choose. Only where final actions are announced.
ON_PHONE = ("On your phone", 'A tiny AI listens for "Stop" while SpokenHand announces a final action. It works without the internet.')
SPEEDS = "Prices per million tokens. If a speed is busy, SpokenHand uses the next slower, cheaper one. Ultrafast costs twice as much after February 28, 2027."
ONE_SPEED = "Prices per million tokens. This model has one speed."


def model_scenes():
    """Setup, AI Models: a box for every AI, what an owner who has chosen nothing gets, and changing helper speed."""
    looks = "cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0"
    turned(looks)
    service()
    lab("forget")
    lab("key")
    lab("models", "reset")

    def models():
        done("models", line="models planner=")
        return dict(part.split("=", 1) for part in re.findall(r"^models (.*)$", log(), re.M)[-1].split())

    def opened():
        to_setup()
        press("AI Models")

    def place(name, words):
        """Where a box begins. The card about key and subscription names some of them before."""
        return words.index(name, words.index("Decision model") + 2 if "Always on API credits" in words else 0)

    def box(name, words=None):
        """The words of one box, from its name to the next one's."""
        words = words or words_on()
        at = place(name, words)
        names = [place(n, words) for n in BOXES if n in words]
        return words[at:min([n for n in names if n > at] or [len(words)])]

    def bring(name, line):
        """Scrolls until the given line of a box stands in the middle part of the screen, and says where."""
        wide, high = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
        was = None
        for _ in range(12):
            all_ = read_out("list-sheet")
            words = [w["text"] for w in all_]
            spot = all_[place(name, words) + box(name, words).index(line)]
            # At the end of the page it goes no further.
            if high * .2 < spot["y"] < high * .55 or spot["y"] == was and 0 < was < high * .95:
                return spot
            was = spot["y"]
            step = max(-high // 3, min(high // 3, high * 2 // 5 - spot["y"]))
            does(f"input swipe {wide // 2} {high // 2} {wide // 2} {high // 2 + step} 700", 3)
        return spot

    def choose(name, now, then):
        spot = bring(name, now)
        does(f"input tap {spot['x']} {spot['y']}")
        said = words_on()
        picture(f"m5-list-{name.lower()}")
        press(then)
        return said

    def seen(name):
        """Every box stands on the page with its words. For the pictures each is brought into sight."""
        words = words_on()
        for one, line in BOXES.items():
            box(one, words).index(line)
            if PICTURES:
                bring(one, line)
                picture(f"{name}-{one.lower()}")

    opened()
    said = words_on()
    order = [w for w in said if w in ("API keys", "Voice", *BOXES) or " · " in w and w.split(" · ")[1] in ("Saved", "Optional") or w == "Missing"]
    check("models: the keys and then a box for each AI, in their order", order == ["API keys", "OpenAI · Saved", "Anthropic · Optional", "Google · Optional", "Voice", "Decision model", "Voice", "Voice", *BOXES], order)
    ultra = "Ultrafast\n$6 in · $0.30 cached · $30 out"
    fast = "Fast\n$4 in · $0.20 cached · $20 out"
    check("models: the helper's words", box("Helper", said) == ["Helper", BOXES["Helper"], "Model", "GPT-6.2 Sol", "Speed", SPEEDS, fast], box("Helper", said))
    check("models: the decision model's words", box("Decision model", said) == ["Decision model", BOXES["Decision model"], "Model", "OpenAI Decisions API"], box("Decision model", said))
    check("models: the planner's words", box("Planner", said)[:3] == ["Planner", BOXES["Planner"], "Model"] and "Effort" in box("Planner", said), box("Planner", said))
    check("models: nothing listens for Stop on the phone", not any(w in said for w in ON_PHONE), said)
    lab("language", "en announced")
    opened()
    check("models: where final actions are announced the listener for Stop is named", words_on()[-2:] == [*ON_PHONE], words_on()[-4:])
    lab("language", "en")
    opened()
    sol = "gpt-6.2-sol"
    now = models()
    check("models: the helper starts at Fast", now["helper"] == f"{sol}/fast", now)
    seen("m1")

    # The decision model: its company is named, its key is asked for, and the screen stays shared.
    lab("models", "reset")
    offered = choose("Decision model", "OpenAI Decisions API", GEMINI)
    check("models: two decision models with their companies", offered == [LUNA, GEMINI], offered)
    asked = [w.lstrip("\ufffc ") for w in words_on()]
    check("models: it is said what Google receives", asked == ["Use Gemini Decision 2?", "Google receives your requests, in a call your words as you speak, the name of the open app, the names of your apps, and whom a final action is for and what you and the voice say about it, also the words of your message.", "Cancel", "Use"], asked)
    picture("d2-confirm")
    press("Cancel")
    check("models: nothing changes on Cancel", models()["quick"] == "gpt-6-luna", models())
    choose("Decision model", "OpenAI Decisions API", GEMINI)
    press("Use")
    now, said = models(), words_on()
    check("models: Gemini is chosen, and the screen stays shared", (now["quick"], now["share"], now["issue"]) == ("gemini-decision-2", "true", "null"), now)
    check("models: its key is missing, the other stays optional", said[said.index("API keys"):][:8] == [*KEYS, "OpenAI · Saved", "Remove", "Anthropic · Optional", "Add", "Google", "Missing"] and "Save on this phone" in said, said)
    picture("d3-key-missing")
    bring("Decision model", BOXES["Decision model"])
    picture("d4-gemini")
    lab("google")
    kill()
    opened()
    said = words_on()
    check("models: with the key nothing is missing, also after a restart", "Google · Saved" in said and "Missing" not in said and models()["quick"] == "gemini-decision-2" and "Gemini Decision 2" in box("Decision model", said), said)
    asked = choose("Decision model", "Gemini Decision 2", LUNA) and words_on()
    check("models: back to OpenAI it asks the same way", asked[:2] == ["Use OpenAI Decisions API?", "OpenAI receives your requests, in a call your words as you speak, the name of the open app, the names of your apps, and whom a final action is for and what you and the voice say about it, also the words of your message."], asked)
    press("Use")
    said = words_on()
    check("models: a key nobody needs stays saved and in sight", "Google · Saved" in said and models()["quick"] == "gpt-6-luna", said)
    lab("forget")
    lab("key")
    opened()

    offered = choose("Helper", fast, ultra)
    check("models: three helper speeds", offered == [ultra, fast, "Regular\n$2 in · $0.10 cached · $10 out"], offered)
    check("models: the helper speed is saved", models()["helper"] == f"{sol}/ultrafast", models())

    lab("models", "reset")
    for name, turn in (("dark", "cmd uimode night yes"), ("unfolded", "cmd uimode night no; cmd device_state state 2"), ("unfolded-dark", "cmd uimode night yes"),
                       ("large", "cmd device_state state 0; cmd uimode night no; settings put system font_scale 2.0")):
        turned(turn)
        opened()
        seen(f"m4-{name}")
        if PICTURES:
            bring("Planner", "Effort")
            picture(f"effort-{name}")
    check("models: large letters lose no words", box("Helper") == ["Helper", BOXES["Helper"], "Model", "GPT-6.2 Sol", "Speed", SPEEDS, fast], box("Helper"))
    check("models: nor of the decision model", box("Decision model") == ["Decision model", BOXES["Decision model"], "Model", "OpenAI Decisions API"], box("Decision model"))
    turned(looks)
    lab("models", "reset")


def shortcut_scenes():
    """Setup, Shortcuts: the list of what the decision model recognizes stands between the fixed commands and the owner's own, word for word."""
    source = (ROOT / "phone/src/main/java/dev/airhand/phone/OwnWords.kt").read_text(encoding="utf-8")
    title, about = (re.search(rf'const val {name} = "(.*)"', source)[1] for name in ("TITLE", "ABOUT"))
    rows = [[head, ", ".join(re.findall(r' to "([^"]+)"', body))] for head, body in re.findall(r'Row\("([^"]+)", (.*?)\)(?:,\n|\))', source, re.S)]
    looks = "cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0"

    def opened():
        to_setup()
        press("Shortcuts")

    def bring(line, share):
        """Scrolls until the line stands at about this share of the screen's height."""
        wide, high = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
        was = None
        for _ in range(14):
            y = next(w["y"] for w in read_out("list-sheet") if w["text"] == line)
            # At the end of the page it goes no further.
            if abs(y - high * share) < high * .12 or y == was and 0 < y < high * .95:
                return
            was = y
            step = max(-high // 3, min(high // 3, int(high * share) - y))
            does(f"input swipe {wide // 2} {high // 2} {wide // 2} {high // 2 + step} 700", 3)

    for name, turn in (("folded", looks), ("dark", "cmd uimode night yes"), ("unfolded", "cmd uimode night no; cmd device_state state 2"), ("unfolded-dark", "cmd uimode night yes"),
                       ("large", "cmd device_state state 0; cmd uimode night no; settings put system font_scale 1.8")):
        turned(turn)
        opened()
        said = words_on()
        at = said.index(title)
        listed = [title, about, *(word for row in rows for word in row)]
        check(f"shortcuts, {name}: the list word for word, between Built in and Yours", len(rows) == 11 and said[at:at + len(listed)] == listed and said.index("Built in") < at < said.index("Yours"), said[at:at + 30])
        if PICTURES:
            bring(title, .2)
            picture(f"s1-{name}-top")
            bring(rows[-1][0], .5)
            picture(f"s2-{name}-end")
    turned(looks)


def missing():
    """The bubble on the Setup button as the chat draws it, and what a screen reader hears with the button."""
    adb("logcat", "-c")
    lab("chat-missing")
    until("chat missing=", 6)
    found = re.findall(r"^chat missing=(\d+) shown=(\w+) most=(\d+) name=(.*) says=(.*)$", log(), re.M)
    return (int(found[-1][0]), found[-1][1] == "true", int(found[-1][2]), found[-1][3], found[-1][4].strip()) if found else None


def controls(on):
    shell(f"settings put secure enabled_accessibility_services {SERVICE if on else 'null'}; settings put secure accessibility_enabled {int(on)}")


def microphone(on):
    """Taking it away ends the app, as Android does."""
    mic = f"{APP} android.permission.RECORD_AUDIO"
    shell(f"pm grant {mic}" if on else f"pm revoke {mic}; pm clear-permission-flags {mic} user-set user-fixed; sleep 1")


def chat():
    """The chat, from whatever page of the app is open."""
    page()
    for _ in range(5):
        if shown("chat_bar"):
            return
        back()


def to_setup():
    """Setup, the way the owner goes."""
    chat()
    does("input tap {} {}".format(*spot("chat_setup")))


def bubble_scenes():
    """The number on the chat's Setup button: it counts down and up while the page is open, and does not flash up after an update."""
    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")
    controls(False)
    microphone(False)
    lab("models", "reset")
    lab("models", "claude")
    lab("forget")
    time.sleep(1)
    chat()
    now = missing()
    check("bubble: two keys and two permissions are four", now and now[:2] == (4, True) and now[3:] == ("Setup", "4 things missing"), now)
    there = views()
    button, bubble = there["chat_setup"][0]["box"], there["chat_missing"][0]["box"]
    check("bubble: the button keeps its size, and the bubble is on its upper right edge", button[2] - button[0] == dp(54) and button[0] + dp(27) < bubble[0] < button[2] < bubble[2]
          and bubble[1] < button[1] < bubble[3] < button[1] + dp(27), (button, bubble))
    controls(True)
    time.sleep(1.5)
    now = missing()
    check("bubble: it follows while the page stays open", now and now[0] == 3, now)
    controls(False)
    time.sleep(1.5)
    now = missing()
    check("bubble: also when something is taken away", now and now[0] == 4, now)
    controls(True)
    microphone(True)
    lab("key")
    time.sleep(1)
    chat()
    now = missing()
    check("bubble: one thing", now and now[0] == 1 and now[4] == "1 thing missing", now)
    x, y = (max(button[0], bubble[0]) + button[2]) // 2, (button[1] + bubble[3]) // 2
    does(f"input tap {x} {y}")
    check("bubble: a touch on it opens Setup", "SettingsActivity" in shell("dumpsys activity activities | grep -m1 topResumed"))
    lab("keys")
    time.sleep(1)
    back()
    now = missing()
    check("bubble: gone at zero, on the way back from Setup, without having been seen", now == (0, False, 0, "Setup", ""), now)
    # The app is closed and comes again, as after an update: Android binds the service anew.
    service()
    apk = ROOT / "phone/build/outputs/apk/debug/phone-debug.apk"
    adb("install", "-r", str(apk), timeout=300)
    shell(f"am start -n {APP}/dev.airhand.phone.SetupActivity")
    seen = []
    for _ in range(6):
        now = missing()
        # The first question can come before the page is there. The number is the highest of all frames since then.
        seen.append(now and now[2])
        time.sleep(.5)
    check("bubble: it does not flash up right after an update", {n for n in seen if n is not None} == {0} and seen.count(None) < 3, seen)
    time.sleep(12)
    bound = "Bound services:{Service" in shell("dumpsys accessibility")
    now = missing()
    check("bubble: afterwards it says what is so", now and now[0] == int(not bound), (bound, now))
    print(f"      after the update the service is bound: {bound}", flush=True)
    service()
    lab("models", "reset")


def first_steps_scenes():
    """Setup's first steps: what is missing stands there in red and in words, the keys come first, and each can be saved alone."""
    looks = "cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0"
    turned(looks)

    def nothing():
        controls(False)
        microphone(False)
        # An earlier scene can have left it allowed.
        shell(f"pm revoke {APP} android.permission.CAMERA; pm clear-permission-flags {APP} android.permission.CAMERA user-set user-fixed")
        lab("models", "reset")
        lab("models", "claude")
        lab("forget")
        wait(lambda: facts().get("session") == "null", 10)

    def opened(*pages):
        to_setup()
        for one in pages:
            press(one)

    def line(name):
        now = words_on()
        after = now[now.index(name) + 1]
        return "" if after in SETUP or after.startswith("Version") else after

    nothing()
    opened()
    check("first steps: both lines", (line("AI Models"), line("Permissions")) == ("2 API keys missing", "2 needed permissions missing"), words_on())
    press("Permissions")
    said = words_on()
    check("first steps: the needed ones say so", (said[said.index("SpokenHand controls") + 1], said[said.index("Microphone") + 1]) == ("Needed · Enable in Accessibility", "Needed · Allow live audio to OpenAI"), said)
    check("first steps: the others are as before", said[said.index("Camera") + 1].startswith("Optional · ") and not any(w.startswith("Needed") for w in said[said.index("Camera"):]), said)
    opened("AI Models")
    said = words_on()
    check("first steps: both keys are asked for, on top, and the third is optional", said[said.index("API keys"):][:9] == [*KEYS, "OpenAI", "Missing", "Anthropic", "Missing", "Google · Optional", "Add", "Save on this phone"], said)
    tap("provider_key")
    # An invented word in the form of a key.
    still()
    does(f"input text sk-lab{'0' * 30}")
    back()
    press("Save on this phone")
    said = words_on()
    check("first steps: one key is saved without the other", said[said.index("API keys"):][:9] == [*KEYS, "OpenAI · Saved", "Remove", "Anthropic", "Missing", "Google · Optional", "Add", "Saved on this phone."], said)
    check("first steps: and can be entered next", "Save on this phone" in said, said)
    press("Save on this phone")
    check("first steps: nothing entered is no key", "Enter a valid key without spaces for Anthropic." in words_on(), words_on())
    back()
    check("first steps: the line counts down", line("AI Models") == "1 API key missing", words_on())
    lab("keys")
    opened("AI Models")
    said = words_on()
    check("first steps: saved keys take a line each, and nothing is left to save", said[said.index("API keys"):][:9] == [*KEYS, "OpenAI · Saved", "Remove", "Anthropic · Saved", "Remove", "Google · Optional", "Add", "AI subscriptions"] and "Save on this phone" not in said, said)
    # A key nobody needs: Add opens its field, without a word in red.
    press("Add")
    said = words_on()
    check("first steps: Add opens the field, and nothing is missing", said[said.index("API keys"):][:8] == [*KEYS, "OpenAI · Saved", "Remove", "Anthropic · Saved", "Remove", "Google", "Save on this phone"], said)
    press("Save on this phone")
    check("first steps: nothing entered is no key there either", "Enter a valid key without spaces for Google." in words_on(), words_on())
    # After a refused key the field has no focus, so it is tapped as a person does. It stands below the company's name.
    x, y = next((w["x"], w["y"]) for w in reversed(read_out("list-sheet")) if w["text"] == "Google")
    does(f"input tap {x + dp(40)} {y + dp(44)}")
    does(f"input text AQ.lab{'0' * 40}")
    back()
    press("Save on this phone")
    said = words_on()
    check("first steps: it is saved", "Google · Saved" in said and "Save on this phone" not in said, said)
    press("Remove")
    asked = words_on()
    check("first steps: removing asks first", any(w.startswith("Remove the saved key for ") for w in asked), asked)
    press("Cancel")
    check("first steps: and does nothing on Cancel", "Anthropic · Saved" in words_on() and "OpenAI · Saved" in words_on())
    controls(True)
    microphone(True)
    opened()
    check("first steps: nothing is missing, so no line, whatever optional permission is off", (line("AI Models"), line("Permissions")) == ("", ""), words_on())
    press("Permissions")
    does("input swipe 500 1500 500 200 200; input swipe 500 1500 500 200 200")
    said = words_on()
    at = said.index("Screen sharing") + 1
    before = said[at]
    press("Screen sharing")
    now = words_on()[at]
    check("first steps: the switch for the screen says at once that it is needed", now == "Needed · " + before, (before, now))
    back()
    check("first steps: and is named", line("Permissions") == "Screen sharing missing", words_on())

    if PICTURES:
        turns = [(f"{fold}-{tone}", f"cmd device_state state {n}; cmd uimode night {night}; settings put system font_scale 1.0")
                 for fold, n in (("folded", 0), ("unfolded", 2)) for tone, night in (("dark", "yes"), ("light", "no"))]
        for name, turn in (*turns, ("folded-dark-large", "cmd device_state state 0; cmd uimode night yes; settings put system font_scale 1.8")):
            turned(turn)
            nothing()
            chat()
            picture(f"1-chat-{name}")
            opened()
            picture(f"2-setup-{name}")
            press("Permissions")
            picture(f"6-permissions-{name}")
            opened("AI Models")
            picture(f"3-models-no-key-{name}")
            for n, what, keys in ((4, "one-key", "key"), (5, "both-keys", "keys")):
                lab(keys)
                opened("AI Models")
                picture(f"{n}-models-{what}-{name}")
    turned(looks)
    microphone(True)
    lab("models", "reset")
    service()


def permission_scenes():
    """Setup, Permissions: the count on the main page, and the camera, which is asked for as the microphone is."""
    camera = f"{APP} android.permission.CAMERA"
    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")
    shell(f"pm revoke {camera}; pm clear-permission-flags {camera} user-set user-fixed")
    service()
    lab("arm")

    def below(name):
        now = words_on()
        return now[now.index(name) + 1]

    to_setup()
    check("permissions: optional ones that are off have no line", below("Permissions") == "Export and import", below("Permissions"))
    press("Permissions")
    rows = [w for w in words_on() if w in ("SpokenHand controls", "Microphone", "Camera", "Contacts")]
    check("permissions: Camera stands below Microphone", rows == ["SpokenHand controls", "Microphone", "Camera", "Contacts"], rows)
    said = []
    for _ in range(2):
        said.append(bool(press("Camera", away=lambda: "GrantPermissionsActivity" in focus())))
        # The last button of Android's question refuses.
        shell("uiautomator dump /sdcard/ask.xml > /dev/null")
        spot = re.search(r'resource-id="[^"]*permission_deny(?:_and_dont_ask_again)?_button"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', shell("cat /sdcard/ask.xml"))
        if spot:
            left, top, right, low = map(int, spot.groups())
            shell(f"input tap {(left + right) // 2} {(top + low) // 2}")
            wait(lambda: APP in focus(), 15)
            still()
        said.append(below("Camera"))
    check("permissions: the camera is asked for twice, then only Android's settings can allow it", said[0] and said[2] and said[1] != said[3] == "Open app settings", said)
    check("permissions: and a tap opens them", press("Camera", away=lambda: "com.android.settings" in front()), front())
    shell(f"am force-stop com.android.settings; pm grant {camera}")
    # The dumps above ended Airhand's service.
    service()
    lab("arm")
    to_setup()
    check("permissions: nor is one named that is allowed", below("Permissions") == "Export and import", below("Permissions"))
    shell(f"pm revoke {APP} android.permission.RECORD_AUDIO; pm clear-permission-flags {APP} android.permission.RECORD_AUDIO user-set user-fixed")
    service()
    lab("arm")
    to_setup()
    check("permissions: what nothing works without is named", below("Permissions") == "Microphone missing", below("Permissions"))
    shell("settings put secure enabled_accessibility_services null")
    wait(lambda: facts().get("session") == "null", 10)
    to_setup()
    check("permissions: two of them are counted", below("Permissions") == "2 needed permissions missing", below("Permissions"))
    shell(f"pm grant {APP} android.permission.RECORD_AUDIO; pm revoke {camera}")
    service()


def power_scenes():
    """Setup, Calls: the card that makes SpokenHand the assistant behind the power button, before and after, and back from Android's settings."""
    role = "android.app.role.ASSISTANT"
    about = "Hold it to start a call, from any app while the phone is unlocked."
    chosen = "SpokenHand is your assistant"
    before = shell(f"cmd role get-role-holders {role}").strip()
    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")

    def assistant(app):
        """Chosen outside the app, as Android's own page does it."""
        shell(f"cmd role {'add' if app else 'remove'}-role-holder {role} {app or APP}")
        wait(lambda: (APP in shell("settings get secure voice_interaction_service")) == (app == APP), 10)

    def card():
        now = words_on()
        at = now.index("Power button") if "Power button" in now else len(now)
        return [w.lstrip("\ufffc ") for w in now[max(at - 1, 0):at + 4]]

    def to_settings(word):
        return press(word, away=lambda: re.search(r"com\.android\.settings|permissioncontroller", focus()))

    try:
        assistant("")
        to_setup()
        rows = [w for w in words_on() if w in SETUP]
        check("power: Calls is the second row of Setup", rows == list(SETUP), rows)
        picture("power-0-main")
        press("Permissions")
        check("power: nothing of it is left in Permissions", "Media controls" in words_on() and not any("assistant" in w.lower() for w in words_on()), words_on())
        back()
        press("Calls")
        now = card()
        check("power: the card stands right below the language", now[1:] == ["Power button", about, "Set up", "What you hear and see"] and [w for w in words_on() if w in ("Assistant's name", "Language", "Power button")] == ["Assistant's name", "Language", "Power button"], words_on())
        told = [t for t in read_out("list-told") if t["id"] == "setup_power"]
        check("power: a screen reader hears what is set up", len(told) == 1 and (told[0]["kind"], told[0]["says"]) == ("Button", "Set up the power button") and told[0]["high"] >= 48, told)
        picture("power-1-set-up")
        check("power: the button opens Android's settings", to_settings("Set up"), front())
        picture("power-2-android")
        assistant(APP)
        back()
        now = card()
        check("power: back from there the card says that it is done", now[1:] == ["Power button", about, chosen, "What you hear and see"], now)
        told = [t for t in read_out("list-told") if t["id"] == "setup_power"]
        check("power: and a screen reader that it can be changed", len(told) == 1 and (told[0]["kind"], told[0]["words"], told[0]["does"]) == ("Button", chosen, "Change") and told[0]["high"] >= 48, told)
        picture("power-3-done")
        check("power: a tap there opens the same settings", to_settings(chosen), front())
        assistant("")
        back()
        check("power: taken away again, the button is back", card()[3:4] == ["Set up"], card())
        for name, command in (("folded-dark", "cmd uimode night yes"), ("unfolded-dark", "cmd device_state state 2"), ("unfolded", "cmd uimode night no"),
                              ("large-letters", "cmd device_state state 0; settings put system font_scale 1.8"), ("large-letters-dark", "cmd uimode night yes")):
            turned(command)
            for app, word in (("", "Set up"), (APP, chosen)):
                assistant(app)
                # Android tells the page nothing while it stays in front.
                back()
                if not app:
                    picture(f"power-{name}-main")
                press("Calls")
                check(f"power: {name}, {word}", card()[1:4] == ["Power button", about, word], card())
                picture(f"power-{name}-{'done' if app else 'set-up'}")
    finally:
        shell("am force-stop com.android.settings")
        assistant(before)
        turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")


def attachment_scenes():
    """Setup, History, and the page where the owner deletes what the chat keeps beside its words."""
    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 2")
    lab("keys")
    lab("arm")
    page()
    clear()
    with tempfile.TemporaryDirectory() as folder:
        lay(lab_files.make(folder))

    def typed(what, *words):
        # Its answer is there, not only the end of one before.
        there = state().get("typed", "")
        lab(what, *words)
        wait(lambda: (lambda now: len(now.get("typed", "")) == len(there) + 1 and now["typed"][-1] != "-" and now.get("typing") == "false")(state()), 35)
        return state()

    to_setup()
    words = words_on()
    check("Setup: the entries in their order, and nothing below those from Calls to Shortcuts", [w for w in words if w in SETUP] == list(SETUP) and words[words.index("Calls"):words.index("Permissions") + 1] == list(SETUP[1:8]), words)
    chat()
    typed("chat-file", "Lease 2027.pdf|Budget.xlsx::file has Garden")
    typed("chat-file", "Pump manual.pdf|Harbor receipt.pdf::file has Outline")
    typed("chat-type", "pictures of lamps")
    done("chat-kinds", line="chat kinds")
    before = state()
    adb("logcat", "-c")
    lab("chat-kept")
    until("chat kept ", 6)
    size = int(re.findall(r"chat kept FILE=4 PHOTO=1 WEB=3 bytes=(\d+)", log())[-1])
    # As the page writes it.
    words = f"{size / 1e6:.1f} MB"
    to_setup()
    said = words_on()
    check("nor when there are attachments", said[said.index("History") + 1] == "Skills", said)
    picture("a1-setup")
    press("History")
    check("the page History has the total and the number", says("setup_chat_total") == f"{words} · 8 items", says("setup_chat_total"))
    picture("a2-chat")

    def manage():
        press("Manage attachments")

    manage()
    rows = shown("kept_row")
    check("all of them stand on the page of attachments", says("kept_total") == f"{words} · 8 items" and len(rows) >= 7 and not shown("kept_delete"), (says("kept_total"), len(rows)))
    picture("a3-attachments")
    for n in (0, 1):
        does("input tap {} {}".format(*middle(shown("kept_mark")[n]["box"])))
    marked = says("kept_delete")
    check("two are marked, and the red button says how much they take", re.fullmatch(r"Delete 2 · [\d.]+ (MB|KB)", marked) is not None, marked)
    picture("a4-marked")
    turned("cmd uimode night yes")
    check("the marks outlive a new look of the page", says("kept_delete") == marked, says("kept_delete"))
    picture("a5-dark")
    turned("cmd device_state state 0")
    check("and folding", says("kept_delete") == marked and shown("kept_row"), says("kept_delete"))
    picture("a6-folded")
    turned("settings put system font_scale 1.8")
    check("large letters", shown("kept_delete") and shown("kept_row"))
    picture("a7-large-letters")
    turned("settings put system font_scale 1.0; cmd device_state state 2")
    does("input tap {} {}".format(*middle(shown("kept_all")[0]["box"])))
    check("Select all marks all", says("kept_delete") == f"Delete 8 · {words}" and says("kept_all") == "Select none", (says("kept_delete"), says("kept_all")))
    does("input tap {} {}".format(*middle(shown("kept_all")[0]["box"])))
    check("Select none marks none", not shown("kept_delete") and says("kept_all") == "Select all")
    for n in (0, 1):
        does("input tap {} {}".format(*middle(shown("kept_mark")[n]["box"])))
    does("input tap {} {}".format(*middle(shown("kept_delete")[0]["box"])))
    picture("a8-asked")
    back()
    check("nothing goes before the owner agrees", says("kept_total").endswith("· 8 items"))
    does("input tap {} {}".format(*middle(shown("kept_delete")[0]["box"])))
    agree()
    check("two are deleted", says("kept_total").endswith("· 6 items") and not shown("kept_delete"), says("kept_total"))
    kill()
    chat()
    now = settled(10, bubbles=before.get("bubbles"))
    adb("logcat", "-c")
    lab("chat-kept")
    check("still gone after a restart, and the messages are there", until("bytes=", 6) and re.search(r"FILE=\d PHOTO=\d WEB=\d", log()) and now.get("bubbles") == before.get("bubbles"), (before, now))
    lab("arm")
    now = typed("chat-type", "file again")
    check("asked about later, the planner hears that the owner deleted it", now.get("hash") == digest("The owner deleted this file, so it can’t be read any more. Say so; it is no fault."), now)

    # Holding a message in the chat. An empty one: the dump does not know how far a list is scrolled.
    clear()
    typed("chat-file", "Budget.xlsx::file has Garden")
    chat()
    docs = int(state().get("docs", -9))
    x, y = middle([v for v in shown("chat_file")][-1]["box"])
    does(f"input swipe {x} {y} {x} {y} 900")
    check("holding it offers Delete file beside Delete", shown("chat_delete_thing") and shown("chat_delete"))
    picture("a9-held")
    lab("chat-press", "chat_delete_thing")
    agree()
    now = settled(10, docs=str(docs - 1))
    check("then only the file goes", now.get("docs") == str(docs - 1), (docs, now))
    picture("a10-only-the-file")
    adb("logcat", "-c")
    for sort in ("FILE", "PHOTO", "WEB"):
        done("chat-kept", sort, "chat kept ")
    to_setup()
    press("History")
    check("nothing kept: the page History says None", says("setup_chat_total") == "None", says("setup_chat_total"))
    manage()
    check("and the page of attachments has one line", not shown("kept_row") and not shown("kept_delete") and not shown("kept_all"))
    picture("a11-none")
    chat()
    clear()
    shell(f"run-as {APP} rm -rf cache/lab-files; rm -f '/sdcard/Download/Lease 2027.pdf' /sdcard/Download/Budget.xlsx")


def named():
    """The assistant's name on the page in front: what is kept, the field and its hint, the message bar, and how often it stands alone."""
    for _ in range(4):
        adb("logcat", "-c")
        lab("chat-name")
        time.sleep(.6)
        found = re.findall(r"^chat name (.+)$", log(), re.M)
        if found:
            return dict(part.split("=", 1) for part in found[-1].split("|") if part)
    return {}


def name_scenes():
    """The owner names the assistant: the field, the chat, a restart, and being spoken to by name in a call."""
    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")
    service()
    lab("keys")
    lab("arm")

    def chat():
        page()
        for _ in range(6):
            # On a busy computer the page of before is still there for a moment.
            if "SetupActivity" in front() and settles(lambda: shown("chat_bar"), 3):
                return time.sleep(1)
            back()

    def settles(there, limit=12):
        end = time.monotonic() + limit
        while time.monotonic() < end:
            if there():
                return True
            time.sleep(.4)
        return False

    def calls_page():
        chat()
        tap("chat_setup")
        settles(lambda: "SettingsActivity" in front())
        time.sleep(1)
        lab("chat-tap", "Calls")
        settles(lambda: shown("setup_name"))
        time.sleep(.5)

    def write(words):
        """Empties the field and types, as a hand does."""
        tap("setup_name")
        shell("sleep 1; input keycombination 113 29; input keyevent DEL; sleep 1")
        if words:
            shell(f"input text {words}; sleep 1")

    def front():
        return shell("dumpsys activity activities | grep -m1 topResumed")

    chat()
    clear()
    lab("chat-seed", "1")
    time.sleep(2)
    calls_page()
    write("")
    shell("input keyevent ENTER; sleep 1")
    now = named()
    check("without a name the field is empty and says SpokenHand", now.get("given") == "" and now.get("field") == "" and now.get("hint") == "SpokenHand", now)
    picture("n1-empty")
    chat()
    now = named()
    check("and the chat asks for a message to SpokenHand", now.get("asks") == now.get("bar") == "Message SpokenHand" and int(now.get("app", 0)) >= 1, now)

    calls_page()
    write("'Velrin!?@'")
    now = named()
    check("other signs are not taken, and nothing is kept while typing", now.get("field") == "Velrin" and now.get("given") == "", now)
    picture("n2-typing")
    shell("input keyevent ENTER; sleep 1")
    check("Done keeps it", named().get("given") == "Velrin", named())
    picture("n3-named")
    chat()
    now = named()
    check("the chat and its old quotes have the name", now.get("asks") == now.get("bar") == "Message Velrin" and int(now.get("speaks", 0)) >= 1 and now.get("app") == "0", now)
    picture("n4-chat")
    turned("cmd uimode night yes")
    check("dark", named().get("asks") == "Message Velrin")
    picture("n5-chat-dark")
    calls_page()
    check("the field in the dark", named().get("field") == "Velrin")
    picture("n6-named-dark")
    turned("cmd uimode night no; cmd device_state state 2")
    calls_page()
    check("unfolded", named().get("field") == "Velrin")
    picture("n7-named-unfolded")
    chat()
    picture("n8-chat-unfolded")
    turned("cmd device_state state 0")

    calls_page()
    write("'Mary%sAnn%sof%sthe%sHarbor%sHouse'")
    shell("input keyevent BACK; sleep 1; input keyevent BACK; sleep 1")
    check("at most 20 characters, kept by leaving the page", named().get("given") .lower() == "mary ann of the harb", named())
    calls_page()
    write("Mia")
    home_screen()
    chat()
    check("kept by leaving the app", named().get("asks") == "Message Mia", named())
    calls_page()
    write("Velrin")
    shell("input keyevent ENTER; sleep 1")
    kill()
    chat()
    check("still there after a restart", named().get("asks") == "Message Velrin", named())

    service()
    lab("arm")
    check("a call opens", call())
    lab("say", "Open Velrin")
    time.sleep(4)
    check("Open Velrin opens the chat", "SetupActivity" in front() or "ChatActivity" in front(), front())
    for words in ("go home", "Velrin, go home", "Go home, Velrin."):
        shell("am start -a android.settings.SETTINGS; sleep 3")
        there = "ettings" in front()
        adb("logcat", "-c")
        lab("say", words)
        time.sleep(4)
        check(f"“{words}” goes home without the planner", there and "ettings" not in front() and "planner #" not in log(), (there, front(), log()[-400:]))
    for words in ("stop", "Velrin, stop", "Cancel, Velrin."):
        adb("logcat", "-c")
        lab("say", "long task please")
        began = until("planner #2", 15)
        lab("word", words)
        time.sleep(1.5)
        adb("logcat", "-c")
        time.sleep(4)
        check(f"a task ends with “{words}”", began and "planner #" not in log(), log()[-400:])
        home_screen()
    for words in ("stop", "Velrin, stop"):
        adb("logcat", "-c")
        lab("say", "long task please")
        began = until("planner #2", 15)
        lab("bye", words)
        time.sleep(6)
        check(f"“{words}” answered with “Bye for now.” stops the task and leaves the call open", began and "to_live session.thinking.append Stop requested" in log()
              and "line finished" not in log(), log()[-400:])
        # Without a task Live's reply is not already dropped by the stop itself.
        adb("logcat", "-c")
        lab("bye", words)
        time.sleep(6)
        said = voice_log()
        check(f"and so without a task, unheard", "line finished" not in said and "Live goodbye refused by=reply reason=stop" in said
              and not re.search(r"Live audio submit reason=speech", said), said[-600:])
        home_screen()
    adb("logcat", "-c")
    lab("word", "Bye Velrin.")
    check("Bye Velrin ends the call", until("line closed", 8), log()[-400:])
    time.sleep(2)

    calls_page()
    write("")
    shell("input keyevent ENTER; sleep 1")
    chat()
    now = named()
    check("an emptied field is SpokenHand again", now.get("given") == "" and now.get("asks") == "Message SpokenHand", now)
    clear()


def listed(what, words=""):
    """Lets the lab fill something in, and waits until it has."""
    adb("logcat", "-c")
    lab(what, words)
    if not until("list ready", 90):
        raise SystemExit(f"{what} did not end")
    return dict(part.split("=", 1) for part in re.findall(r"\w+=\S+", (re.findall(r"^list state (.*)$", log(), re.M) or [""])[-1]))


def sheet(what="list-sheet", limit=6):
    """What the lab reads from the page, with the page's sign for [still]."""
    def told():
        return re.sub(r"^list part (.*)\nlist sheet ", r"list sheet \1", log(), flags=re.M)

    def now():
        before = len(re.findall(r"^list (?:sheet|told) ", told(), re.M))
        lab(what)
        return wait(lambda: re.findall(r"^list (?:sheet|told) (\{.*\})$", told(), re.M)[before:], 3)
    found = wait(now, limit)
    return json.loads(found[-1]) if found else {}


def read_out(what, limit=6):
    """The words of the front window and where they are, or what a screen reader is told."""
    return next(iter(sheet(what, limit).values()), [])


def words_on():
    return [w["text"] for w in read_out("list-sheet")]


def press(word, away=None):
    """Taps a word of the front window by hand, and waits until the page has changed and stands still. [away]: what is true once another app is there instead."""
    # A button has its icon before its words, as a sign of its own.
    here = lambda: [w for w in now["words"] if w["text"].lstrip("\ufffc ") == word]
    still()
    now = sheet()
    end = time.monotonic() + 10
    while not here() and time.monotonic() < end:
        now = sheet()
    # A row further down comes into sight first.
    wide, high = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
    for _ in range(6):
        if here()[-1]["y"] < high * .93:
            break
        does(f"input swipe {wide // 2} {high * 2 // 3} {wide // 2} {high // 3} 700", 3)
        now = sheet()
    spot = here()[-1]
    shell(f"input tap {spot['x']} {spot['y']}")
    if away:
        return wait(away, 15)
    still(now.get("sign") or "", 10)


def list_scenes():
    """The three pages with a list, each with invented rows: marking, opening, deleting some and all, a lock, 200 rows, the looks."""
    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")
    shell(f"input keyevent WAKEUP; wm dismiss-keyguard; pm grant {APP} android.permission.READ_CONTACTS; sleep 1")
    lab("keys")
    lab("arm")
    lab("chat-remember", "on")
    page()

    def home():
        page()
        for _ in range(4):
            if shown("chat_bar"):
                break
            back()

    def to(which):
        home()
        lab("list-open", which)
        time.sleep(2.5)

    def touch(name, n=0):
        does("input tap {} {}".format(*middle(shown(name)[n]["box"])))

    def all_():
        """Above the first row while the list stands at its beginning, else at its top. Android's dump does not know where it was moved to."""
        button, rows = views()["kept_all"][0]["box"], shown("kept_row")
        does(f"input tap {(button[0] + button[2]) // 2} {rows[0]['box'][1] - dp(28)}")

    def looks_of(name, marked):
        """The same page dark, unfolded, with large letters and back, with its marks."""
        turned("cmd uimode night yes")
        dark = says("kept_delete")
        picture(f"{name}-dark")
        turned("cmd device_state state 2")
        wide = says("kept_delete")
        picture(f"{name}-unfolded")
        turned("cmd uimode night no; cmd device_state state 0; settings put system font_scale 1.8")
        large = says("kept_delete")
        fits = shown("kept_row") and all(v["box"][3] - v["box"][1] >= dp(48) for v in shown("kept_mark")[:-1])
        picture(f"{name}-large-letters")
        turned("settings put system font_scale 1.0")
        check(f"{name}: the marks outlive dark, unfolded and large letters", dark == wide == large == says("kept_delete") == marked and fits, (dark, wide, large, says("kept_delete")))

    def ends_above():
        """The list ends above the red button, over its whole width."""
        rows, button = views()["kept_list"][0]["box"], shown("kept_delete")[0]["box"]
        low = button[1] - dp(4)
        return rows[3] <= button[1] and all(near(t, (241, 247, 243)) for t in tones((button[0] + dp(2), low), ((button[0] + button[2]) // 2, low), (button[0] + dp(1), button[1] + dp(1)), (button[2] - dp(2), button[3] - dp(1))))

    # ---- Saved conversations
    listed("list-talks", "8")
    to("talks")
    check("talks: the total stands at the top", says("kept_total") == "8 conversations" and says("kept_all") == "Select all" and not shown("kept_delete"), says("kept_total"))
    told = read_out("list-told")
    check("talks: a screen reader hears what the circle and the row are", [t["kind"] for t in told[:2]] == ["CheckBox", "Button"] and told[0]["says"] == "Select Which desk lamp is best for a small room?"
          and told[1]["says"].startswith("Which desk lamp is best for a small room?, ") and not told[0]["on"], told[:2])
    check("talks: the circle is 48 dp to touch", told and all(t["high"] >= 48 and t["wide"] >= 48 for t in told if t["id"] == "kept_mark"), told[:2])
    touch("kept_mark", 1)
    check("talks: the circle marks", says("kept_delete") == "Delete 1" and read_out("list-told")[2]["on"], says("kept_delete"))
    check("talks: nothing shines through beside or below the button", ends_above())
    picture("l1-talks")
    touch("kept_open", 0)
    time.sleep(1)
    check("talks: the row opens", "Conversation" in words_on() and "Delete this conversation" in words_on() and not shown("kept_row"), words_on())
    picture("l2-talk-open")
    back()
    check("talks: back to the list with its marks", says("kept_delete") == "Delete 1" and len(shown("kept_row")) >= 6, says("kept_delete"))
    touch("kept_open", 2)
    time.sleep(1)
    press("Delete this conversation")
    asked = words_on()
    press("Delete")
    time.sleep(1.5)
    check("talks: its own Delete", asked[:2] == ["Delete this conversation?", "How do I repot a fern?"] and says("kept_total") == "7 conversations" and says("kept_delete") == "Delete 1", (asked, says("kept_total")))
    touch("kept_mark", 2)
    touch("kept_delete")
    asked = words_on()
    picture("l3-talks-asked")
    press("Cancel")
    before = says("kept_total")
    touch("kept_delete")
    press("Delete")
    time.sleep(1.5)
    check("talks: two are deleted after one question", asked[:2] == ["Delete 2 conversations?", "Saved facts in Memory stay unchanged."] and before == "7 conversations"
          and says("kept_total") == "5 conversations" and not shown("kept_delete"), (asked, before, says("kept_total")))
    listed("list-now")
    was = listed("list-state")
    to("talks")
    all_()
    check("talks: all of them", says("kept_delete") == "Delete 6" and says("kept_all") == "Select none", (says("kept_delete"), says("kept_all")))
    all_()
    none = not shown("kept_delete")
    all_()
    touch("kept_delete")
    asked = words_on()
    press("Delete all")
    time.sleep(2)
    now = listed("list-state")
    check("talks: deleting all takes the conversation that goes on too", none and asked[:2] == ["Delete all saved conversations?", "Saved facts in Memory stay unchanged."] and now["talks"] == "0"
          and was["live"] == "1" and now["live"] == "0" and now["key"] != was["key"], (asked, was, now))
    check("talks: none are left, in one line", says("kept_line") == "No conversations saved yet." and not shown("kept_all") and not shown("kept_delete"), says("kept_line"))
    picture("l4-talks-none")

    listed("list-talks", "200")
    to("talks")
    check("200 talks: all are counted", says("kept_total") == "200 conversations", says("kept_total"))
    touch("kept_mark", 0)
    box = views()["kept_list"][0]["box"]
    x = (box[0] + box[2]) // 2
    shell("dumpsys gfxinfo " + APP + " reset > /dev/null")
    for _ in range(4):
        shell(f"input swipe {x} {box[3] - dp(60)} {x} {box[1] + dp(80)} 120; sleep .4")
    time.sleep(1.5)
    frames = shell("dumpsys gfxinfo " + APP)
    print("      frames:", " ".join(re.findall(r"(?:Total frames rendered|Janky frames|50th percentile|90th percentile): [^\n]*", frames)[:4]), flush=True)
    deep = says("kept_name")
    number = int((re.findall(r"Note (\d+) ", deep) or [0])[0])
    check("200 talks: the total stays in view, and few rows are made", number > 20 and shown("kept_all") and shown("kept_delete") and len(views()["kept_row"]) < 25, (deep, len(views()["kept_row"])))
    picture("l5-talks-far-down")
    touch("kept_open", 2)
    time.sleep(1)
    opened = "Conversation" in words_on()
    back()
    check("200 talks: back to the same place", opened and says("kept_name") == deep and says("kept_delete") == "Delete 1", (deep, says("kept_name")))
    lock()
    unlock()
    time.sleep(4)
    check("200 talks: a lock in between changes nothing", says("kept_name") == deep and says("kept_delete") == "Delete 1" and says("kept_total") == "200 conversations", (says("kept_name"), says("kept_delete"), says("kept_total")))
    turned("cmd uimode night yes")
    check("200 talks: nor does a new look", says("kept_name") == deep and says("kept_delete") == "Delete 1", says("kept_name"))
    picture("l6-talks-far-down-dark")
    turned("cmd uimode night no")
    lab("list-all")
    time.sleep(1)
    touch("kept_mark", 1)
    check("200 talks: all but one", says("kept_delete") == "Delete 199", says("kept_delete"))
    touch("kept_delete")
    began = time.monotonic()
    press("Delete")
    while says("kept_total", 2) != "1 conversation" and time.monotonic() - began < 30:
        pass
    check("200 talks: 199 go in one go", says("kept_total") == "1 conversation" and listed("list-state")["talks"] == "1", says("kept_total"))
    listed("list-talks", "8")
    to("talks")
    touch("kept_mark", 1)
    looks_of("talks", "Delete 1")

    # ---- Memory
    listed("list-facts", "short")
    to("facts")
    check("memory: it opens on Short term when only that has something", says("kept_total") == "2 items" and [t["on"] for t in read_out("list-told")[:2]] == [True, False], (says("kept_total"), read_out("list-told")[:2]))
    listed("list-facts", "long short photo")
    to("facts")
    told = read_out("list-told")
    check("memory: else on Long term", says("kept_total") == "5 items" and [(t["says"], t["on"]) for t in told[:2]] == [(None, False), (None, True)], told[:2])
    check("memory: the newest first, with its photo", says("kept_name") == "The spare key hangs behind the blue door" and len(shown("kept_photo")) == 1 and says("kept_under").startswith("Today, "), (says("kept_name"), says("kept_under")))
    touch("kept_mark", 2)
    picture("l7-memory")
    touch("kept_photo")
    time.sleep(1)
    large = tones((dp(200), dp(60)))[0]
    picture("l8-memory-photo")
    back()
    check("memory: a tap on the photo shows it large", large == (0, 0, 0) and shown("kept_row"), large)
    touch("kept_open", 1)
    time.sleep(1.5)
    window = words_on()
    picture("l9-memory-edit")
    check("memory: the row opens Edit memory", window[:2] == ["Edit memory", "Nora likes tulips"] and window[-2:] == ["Cancel", "Save"], window)
    press("Short term")
    press("Save")
    time.sleep(1.5)
    now = listed("list-state")
    check("memory: saved in the other list, and the marks stay", now["short"] == "3" and now["long"] == "4" and says("kept_total") == "4 items" and says("kept_delete") == "Delete 1", (now, says("kept_total"), says("kept_delete")))
    touch("kept_short")
    time.sleep(1)
    check("memory: the other list has it, and no marks", says("kept_total") == "3 items" and not shown("kept_delete"), says("kept_total"))
    picture("l10-memory-short")
    touch("kept_mark", 0)
    touch("kept_long")
    time.sleep(1)
    check("memory: changing the list takes the marks away", not shown("kept_delete") and says("kept_total") == "4 items", says("kept_total"))
    lab("list-memory", "off")
    time.sleep(1)
    touch("kept_open", 1)
    window = words_on()
    check("memory: off, it can be read and not changed", window[0] == "Memory" and window[-1] == "Close" and "Save" not in window and len(window) == 3, window)
    picture("l11-memory-off")
    press("Close")
    lab("list-memory", "on")
    time.sleep(1)
    touch("kept_mark", 0)
    touch("kept_mark", 1)
    shell(f"run-as {APP} chmod 500 no_backup")
    touch("kept_delete")
    asked = words_on()
    picture("l12-memory-asked")
    press("Delete")
    time.sleep(1.5)
    check("memory: what can't be deleted is said, and stays marked", says("kept_status") == "Couldn’t delete. Try again." and says("kept_delete") == "Delete 2" and says("kept_total") == "4 items", (says("kept_status"), says("kept_delete")))
    picture("l13-memory-failed")
    shell(f"run-as {APP} chmod 700 no_backup")
    listed("list-now")
    was = listed("list-state")
    touch("kept_delete")
    press("Delete")
    time.sleep(1.5)
    now = listed("list-state")
    check("memory: two go, with the photo", asked[:2] == ["Delete 2 memories?", "One photo goes too."] and now["long"] == "2" and now["photos"] == "0" and was["photos"] == "1" and not shown("kept_status"), (asked, was, now))
    check("memory: and the conversation that goes on forgets", was["live"] == "1" and now["live"] == "0", (was, now))
    touch("kept_short")
    time.sleep(1)
    all_()
    touch("kept_delete")
    asked = words_on()
    press("Clear")
    time.sleep(1.5)
    now = listed("list-state")
    check("memory: all of Short term is what Clear was", asked[0] == "Clear 3 short-term memories?" and now["short"] == "0" and now["long"] == "2" and says("kept_line") == "Nothing here.", (asked, now, says("kept_line")))
    picture("l14-memory-short-none")
    touch("kept_long")
    time.sleep(1)
    lock()
    unlock()
    time.sleep(4)
    check("memory: it is there after a lock", says("kept_total") == "2 items", says("kept_total"))
    listed("list-now")
    was = listed("list-state")
    all_()
    touch("kept_delete")
    asked = words_on()
    press("Forget everything")
    time.sleep(1.5)
    now = listed("list-state")
    check("memory: all of it is what Forget everything was", asked[0] == "Forget all saved items?" and asked[1].startswith("Contacts will stay unchanged.") and now["long"] == "0" and was["live"] == "1" and now["live"] == "0"
          and says("kept_line") == "Nothing remembered yet.", (asked, was, now, says("kept_line")))
    picture("l15-memory-none")
    listed("list-facts", "long short photo")
    shell(f"run-as {APP} cp no_backup/personal-memory.bin cache/kept.bin; run-as {APP} sh -c 'echo broken > no_backup/personal-memory.bin'")
    to("facts")
    check("memory: unreadable, it says so and can still be emptied", says("kept_line") == "Couldn’t read memory." and says("kept_delete") == "Forget everything" and not shown("kept_row"), (says("kept_line"), says("kept_delete")))
    picture("l16-memory-unreadable")
    shell(f"run-as {APP} cp cache/kept.bin no_backup/personal-memory.bin; run-as {APP} rm cache/kept.bin")
    to("facts")
    touch("kept_mark", 0)
    looks_of("memory", "Delete 1")

    # ---- Attachments
    clear()
    with tempfile.TemporaryDirectory() as folder:
        lay(lab_files.make(folder))
    for what, words in (("chat-file", "Lease 2027.pdf|Budget.xlsx::file has Garden"), ("chat-type", "pictures of lamps")):
        lab(what, words)
        settled(8, typing="true")
        settled(25, typing="false")
        time.sleep(1)
    lab("chat-kinds")
    time.sleep(3)
    to("things")
    names = says("kept_total")
    check("things: the room and the count", re.fullmatch(r"[\d.]+ (MB|KB) · 6 items", names) is not None and re.fullmatch(r"[A-Z][a-z]{2} \d+ · [\d.]+ (MB|KB)", says("kept_under")) is not None, (names, says("kept_under")))
    touch("kept_mark", 1)
    marked = says("kept_delete")
    check("things: the button says how much goes", re.fullmatch(r"Delete 1 · [\d.]+ (MB|KB)", marked) is not None and ends_above(), marked)
    picture("l17-things")
    told = [t for t in read_out("list-told") if t["id"] == "kept_open"]
    pictures = [i for i, t in enumerate(told) if t["says"].startswith(("Photo", "Picture"))]
    files = [i for i, t in enumerate(told) if t["says"].startswith("Lease")]
    touch("kept_open", pictures[0])
    time.sleep(1)
    large = tones((dp(200), dp(60)))[0]
    back()
    check("things: a picture opens large", large == (0, 0, 0) and says("kept_delete") == marked, large)
    touch("kept_open", files[0])
    time.sleep(4)
    front = shell("dumpsys activity activities | grep -m1 topResumed")
    said = says("kept_status", 2)
    check("things: a file opens in the phone's own app, or it says that there is none", APP not in front or said == "No app on this phone can open this file.", (front, said))
    print("      opened in:", front.strip()[-90:], said, flush=True)
    if APP not in front:
        back()
    check("things: and back with the marks", says("kept_delete") == marked and says("kept_total") == names, says("kept_delete"))
    looks_of("things", marked)
    all_()
    touch("kept_delete")
    asked = words_on()
    press("Delete")
    time.sleep(2)
    check("things: all go, and their messages stay", asked[:2] == ["Delete 6 attachments?", "Their messages stay in the chat."] and says("kept_line") == "No attachments kept." and int(state().get("bubbles", 0)) > 0, (asked, says("kept_line")))

    # From a call's bubble in the chat: only its page, and back to the chat.
    listed("list-talks", "3")
    home()
    for how in ("back", "deleted"):
        listed("list-one")
        time.sleep(2)
        alone = words_on()
        if how == "back":
            back()
        else:
            press("Delete this conversation")
            press("Delete")
            time.sleep(1.5)
        check(f"one conversation from the chat: its page alone, then the chat again ({how})", "Conversation" in alone and "Delete this conversation" in alone and shown("chat_bar"), alone)
    check("one conversation from the chat: only that one is gone", listed("list-state")["talks"] == "2")
    lab("chat-clear")
    listed("list-facts", "")
    turned(f"run-as {APP} rm -rf cache/lab-files; rm -f '/sdcard/Download/Lease 2027.pdf' /sdcard/Download/Budget.xlsx; cmd device_state state 2")


def scenes(again):
    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    page()
    lab("keys")
    lab("chat-remember", "on")
    clear()

    looks()
    service()
    lab("keys")
    clear()
    opened = call()
    page()
    during = wait(red, 10) and not views()["chat_mic"][0]["enabled"]
    hang_up()
    check("the call button and the microphone follow a call that ends while the chat is open", opened and during and wait(lambda: not red() and views()["chat_mic"][0]["enabled"], 10), (opened, during, red()))
    check("the phone button opens a call and the home screen", call() and wait(lambda: "ChatActivity" not in front(), 10))
    # An app that is really called Airhand comes first, and some labs still have the first builds.
    first = any("/" in shell(f"cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {one}") for one in ("dev.airhand", "dev.airhand.phone"))
    for words in ("Open SpokenHand", "Open air hands", *(() if first else ("Open Airhand",))):
        lab("say", words)
        check(f"“{words}” opens it, by its name or a former one", wait(lambda: "SetupActivity" in front(), 20))
        until("commentary.append", 10)
        home_screen()
        wait(lambda: "SetupActivity" not in front(), 10)
        adb("logcat", "-c")
    lab("say", "go back to spoken hand")
    check("the app opens itself, by its name in two words", wait(lambda: "SetupActivity" in front(), 20))
    until("commentary.append", 10)
    still()
    keyboard()
    write("Hello")
    home_screen()
    lab("say", "open the chat")
    check("opened by its name, the chat still has what was being typed", wait(lambda: "SetupActivity" in front() and len(shown("chat_send")) == 1, 20))
    still()
    shell("input keycombination 113 29; input keyevent DEL")
    wait(lambda: holds().get("long") == "0", 10)
    home_screen()
    adb("logcat", "-c")
    lab("say", "report lamps for a desk")
    until("search ends")
    # Long enough for it to be there, if it were put there.
    time.sleep(2)
    check("a web answer in a call is not put in the chat", state().get("bubbles") == "0", state())
    lock()
    adb("logcat", "-c")
    lab("say", "put these three names in the chat")
    check("written on the locked phone, then said", until("It’s in the chat."), log()[-400:])
    lab("chat-break")
    check("the key store does not open it while locked", until("chat break locked=true waiting=1 opened=0"), log()[-400:])
    check("sealed on the disk", outbox() == 1 and "lantern" not in shell(f"run-as {APP} sh -c 'cat no_backup/chat/outbox/*' | strings"))
    kill()
    if again:
        restart()
    unlock()
    page()
    now = settled(15, hash=digest(NAMES), last="FROM_CALL")
    check("word for word after a kill" + (" and a restart" if again else ""), now.get("hash") == digest(NAMES) and now.get("last") == "FROM_CALL", now)
    check("the outbox is empty", wait(lambda: outbox() == 0, 10))

    before = int(state().get("calls", -9))
    service()
    call()
    lab("say", "paris please")
    until("commentary.append", 20)
    lab("bye")
    until("line closed")
    check("a call leaves one bubble", settled(15, calls=str(before + 1)).get("calls") == str(before + 1), state())
    call()
    lab("chat-hang-up")
    until("line closed")
    # As long as nothing comes: a bubble would be there after this time.
    time.sleep(3)
    check("a call in which nothing was said leaves none", state().get("calls") == str(before + 1), state())

    page()
    lab("arm")
    for words, kind, what in (("wish you open the clock", "ANSWER", "a wish for the phone is answered"), ("insist on the clock", "FAILED", "a planner that insists is refused"),
                              ("fail please", "FAILED", "a failure stands in the chat")):
        there = int(state().get("bubbles", -9))
        lab("chat-type", words)
        now = settled(20, bubbles=str(there + 2), typing="false")
        check(what, now.get("bubbles") == str(there + 2) and now.get("last") == kind and now.get("typing") == "false", now)
    check("no app was opened", "ChatActivity" in front() or "SetupActivity" in front())

    # Typed and sent by hand, as the owner does. The question has to be there before anybody has left the page.
    shell(f"pm revoke {APP} android.permission.POST_NOTIFICATIONS")
    service()
    lab("keys")
    lab("arm")
    page()
    keyboard()
    write("hello")
    tap("chat_send")
    asks = wait(lambda: "GrantPermissionsActivity" in focus(), 15)
    # The question has the keys now, and takes them a moment later.
    shell("sleep 1; input keyevent TAB; sleep .5; input keyevent ENTER")
    allowed = wait(lambda: "POST_NOTIFICATIONS: granted=true" in shell(f"dumpsys package {APP}"), 10)
    check("Android asks about notifications with the first message", asks and allowed, (asks, allowed))
    settled(15, typing="false")
    adb("logcat", "-c")
    lab("chat-type", "report lamps until told")
    until("search begins", 15)
    home_screen()
    lock()
    lab("chat-net")
    check("key and network at hand while locked", until("chat net held=true: OpenAI declined this key"), log()[-400:])
    check("the service runs", "TypingService" in shell(f"dumpsys activity services {APP}"))
    lab("chat-found")
    until("search ends", 40)
    check("the service ends", wait(lambda: "TypingService" not in shell(f"dumpsys activity services {APP}"), 15))
    told = lambda: shell(f"dumpsys notification --noredact | grep -A40 'pkg={APP}'")
    notice = wait(lambda: (lambda now: now if "Your answer is ready" in now else "")(told()), 15)
    check("a notice without content", "Your answer is ready" in notice and "lantern" not in notice)
    check("the answer waits sealed", outbox() == 1)
    kill()
    unlock()
    page()
    now = settled(15, last="ANSWER", outbox="empty")
    check("the answer is there afterwards", now.get("last") == "ANSWER" and now.get("outbox") == "empty", now)
    check("the notice is gone", wait(lambda: "Your answer is ready" not in told(), 10))

    lab("arm")
    adb("logcat", "-c")
    lab("chat-type", "report slow and cut off")
    until("search begins", 15)
    kill()
    page()
    check("an answer cut off says so", settled(15, last="FAILED").get("last") == "FAILED", state())


def shop_scenes():
    """What a search for something to buy leaves behind: the page of the pick in front and the comparison in the chat."""
    shell("input keyevent WAKEUP; wm dismiss-keyguard; pm clear dev.airhand.lab")
    page()
    lab("keys")
    clear()
    opened = call()
    adb("logcat", "-c")
    lab("say", "shop for a lamp to read by")
    said = until("Harlow Arc 5 from Nordlicht")
    time.sleep(1.5)
    front = shell("dumpsys activity activities | grep -m1 topResumed")
    check("the answer is spoken and the store stays in front", opened and said and "BazaarActivity" in front, (opened, said, front))
    picture("s1-store-in-front")
    page()
    time.sleep(2)
    now = state()
    check("the comparison is in the chat, word for word", now.get("last") == "FROM_CALL" and now.get("hash") == digest(OFFERS), now)
    picture("s2-comparison")
    hang_up()


def skill_scenes():
    """Setup, Skills: what stands there, that no touch moves a skill, one skill's own page, and which skills a call has."""
    sizes = skills_size.sizes()
    files = {name: dict(line.split(": ", 1) for line in (skills_size.parity.SKILLS / f"{name}.txt").read_text(encoding="utf-8").partition("\n\n")[0].splitlines()) for name in sizes["skills"]}
    title = {name: head["title"] for name, head in files.items()}
    tokens = {title[name]: n for name, n in sizes["skills"].items()}
    every = list(tokens)
    usual = [title[name] for name in sizes["early"]]

    def look():
        def now():
            before = log().count("list skills ")
            lab("list-skills")
            return wait(lambda: re.findall(r"^list skills (\{.*\})$", log(), re.M)[before:], 4)
        found = wait(now, 16)
        if not found:
            raise SystemExit("The page with the skills is not read")
        return json.loads(found[-1])

    def name(row):
        return row["told"][1].rsplit(", ", 1)[0]

    def group(now, n):
        return [name(r) for r in now["rows"] if r["group"] == n]

    def stands(now, ahead):
        """The whole page belongs to this choice: both groups in their fixed order, their sums, and what the next conversation gets."""
        later = [t for t in every if t not in ahead]
        total = lambda some: f"{sum(tokens[t] for t in some):,} tokens"
        return now["titles"] == ["Sent ahead", "Sent when needed"] and group(now, 1) == [t for t in every if t in ahead] and group(now, 2) == later \
            and now["sums"] == [total(ahead), total(later)] and sorted(now["next"]) == sorted(ahead)

    def at(now, who):
        return middle(next(r["open"] for r in now["rows"] if name(r) == who))

    def finger(what, x, y):
        shell(f"input motionevent {what} {x} {y}")

    def drag(who, to, held=0.0):
        """A finger on a row, as long as [held], and then to this height. It lets go there."""
        x, y = at(look(), who)
        finger("DOWN", x, y)
        time.sleep(held)
        shell("; ".join([f"input motionevent MOVE {x} {y + (to - y) * n // 5}" for n in range(1, 6)] + [f"input motionevent UP {x} {to}"]))
        # As long as nothing comes of it: a skill that moves or opens would have done so by then.
        time.sleep(1.5)
        return look()

    def reach(who):
        """Scrolls until the row can be tapped. Where it is then."""
        for _ in range(6):
            now = look()
            row, window = next(r["open"] for r in now["rows"] if name(r) == who), now["window"]
            if row[1] >= window[1] and row[3] <= window[3] - dp(24):
                return middle(row)
            up = row[3] > window[3] - dp(24)
            x, a, b = (window[0] + window[2]) // 2, window[1] + (window[3] - window[1]) * 3 // 4, window[1] + (window[3] - window[1]) // 3
            does(f"input swipe {x} {a if up else b} {x} {b if up else a} 400")
        raise SystemExit(f"{who} does not come into sight")

    def put(who, word):
        """The way the owner chooses: the skill's own page."""
        touch(*reach(who))
        press(word)
        back()

    def touch(x, y):
        does(f"input tap {x} {y}")

    def there(fits=lambda now: True):
        """Waits until the list is on the screen, and as it should be."""
        still()
        now = wait(lambda: (lambda now: now["page"] == "Skills" and now["rows"] and fits(now) and now)(look()), 25)
        if not now:
            raise SystemExit("The page with the skills does not come")
        return now

    def skills_page(called=False):
        """The way the owner goes: the chat, Setup, Skills. In a call nothing of the app is open, so there the lab opens the page itself."""
        if called:
            lab("list-open", "skills")
            return there()
        to_setup()
        press("Skills")
        there()

    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")
    lab("keys")
    lab("arm")
    listed("list-skills-reset")

    # ---- The row in Setup
    to_setup()
    words = words_on()
    check("skills: the row stands between History and Shortcuts, without a count", [w for w in words if w in SETUP][3:7] == ["History", "Skills", "Instructions", "Shortcuts"] and words[words.index("Skills") + 1] == "Instructions", words)
    picture("k1-setup")
    press("Skills")
    now = there()
    check("skills: two groups with their sums, as the files say", now["page"] == "Skills" and stands(now, usual), now)
    picture("k2-skills")
    first = now["rows"][0]
    check("skills: a screen reader hears that a row opens the skill", all(r["told"] == ["Button", f"{name(r)}, {tokens[name(r)]:,} tokens", None, "open"] for r in now["rows"]), first)
    check("skills: the names start at the edge of the card", all(abs(r["name"] - r["open"][0] - dp(16)) <= 1 for r in now["rows"]) and first["open"][3] - first["open"][1] >= dp(48), first)

    # ---- Nothing can be moved here
    one, less = "Pictures", [t for t in usual if t != "Pictures"]
    low = at(now, group(now, 2)[0])[1]
    for held, what in ((0.0, "a drag"), (1.2, "a long press and a drag")):
        now = drag(one, low, held)
        check(f"skills: {what} on a row moves nothing and opens nothing", now["page"] == "Skills" and stands(now, usual), now)
        shell("input swipe 500 700 500 1700 200; input swipe 500 700 500 1700 200")
        still()
    x, y = at(look(), group(look(), 2)[0])
    shell(f"input swipe {x} {y} {x} {y} 1200; sleep 1.5")
    opened = look()["page"]
    if opened != "Skills":
        back()
    check("skills: a long press moves nothing either", opened in ("Skills", group(now, 2)[0]) and stands(look(), usual), opened)
    turned("cmd device_state state 2")
    now = there()
    check("skills: unfolded it is the same page", stands(now, usual), now)
    picture("k5-unfolded")
    turned("cmd device_state state 0")
    put(one, "When needed")
    check("skills: on its own page a skill is moved", stands(look(), less), look())

    # ---- A low page: scrolling, the edges, and the same place
    turned("cmd window user-rotation lock 1")
    now = there(lambda now: now["window"][2] - now["window"][0] > now["window"][3] - now["window"][1])
    window = now["window"]
    x, y = at(now, usual[0])
    does(f"input swipe {x} {window[3] - dp(40)} {x} {window[1] + dp(60)} 300")
    now = look()
    check("skills: a swipe on a row scrolls and opens nothing", now["page"] == "Skills" and now["scroll"] > dp(60) and stands(now, less), now)
    does(f"input swipe {x} {window[1] + dp(60)} {x} {window[3] - dp(20)} 200; input swipe {x} {window[1] + dp(60)} {x} {window[3] - dp(20)} 200")
    does(f"input swipe {x + dp(120)} {window[3] - dp(40)} {x + dp(120)} {window[1] + dp(60)} 300")
    was = look()
    inside = next(r for r in was["rows"] if r["open"][1] > window[1] and r["open"][3] < window[3])
    touch(*middle(inside["open"]))
    opened = look()["page"]
    back()
    now = look()
    check("skills: back from a skill at the same place", opened == name(inside) and now["page"] == "Skills" and was["scroll"] > 0 and now["scroll"] == was["scroll"], (opened, was["scroll"], now["scroll"]))
    touch(*middle(inside["open"]))
    turned("cmd uimode night yes")
    dark = look()["page"]
    back()
    now = look()
    check("skills: also when the page was built anew meanwhile", dark == name(inside) and abs(now["scroll"] - was["scroll"]) <= dp(2), (dark, was["scroll"], now["scroll"]))
    turned("cmd uimode night no")
    turned("cmd window user-rotation lock 0")

    # ---- The way to the maps of single apps: one row below the two groups
    listed("list-skills-reset")
    back()
    skills_page()
    does("input swipe 500 1500 500 300 200")
    apps = look()["apps"]
    check("skills: one row leads to the maps of apps, and no map stands here", [a["told"] for a in apps] == [["Button", "App maps", None, "open"]] and "Amazon Shopping" not in words_on(), apps)
    picture("k7-app-maps")
    touch(*middle(apps[0]["open"]))
    check("skills: it opens their page", {"App maps", "Mapped", "Amazon Shopping"} <= set(words_on()), words_on())
    back()
    check("skills: and back from it", look()["page"] == "Skills", look()["page"])

    # ---- One skill
    listed("list-skills-reset")
    back()
    skills_page()
    touch(*reach(one))
    now, words = look(), words_on()
    text = {title[n]: t for n, _, t in skills_size.parity.skills(skills_size.parity.instructions.rules())}[one]
    check("skills: a row opens the skill with its exact text", now["page"] == one and now["text"] == text and [w for w in words if w in ("Send", "Ahead", "When needed")] == ["Send", "Ahead", "When needed"], (now["page"], words[:4]))
    about = {re.search(r"^title: (.+)$", f, re.M)[1]: re.search(r"^about: (.+)$", f, re.M)[1] for f in (file.read_text(encoding="utf-8") for file in (skills_size.parity.agent.RESOURCES / "skills").glob("*.txt"))}
    check("skills: what it does stands at the top, in plain words", words[:3] == [one, about[one], "Send"], words[:3])
    spots = {w["text"]: w for w in read_out("list-sheet")}
    check("skills: its two choices stand on one line", spots["Ahead"]["y"] == spots["When needed"]["y"], spots)
    press("When needed")
    picture("k7-one-skill")
    check("skills: the choice counts at once", sorted(look()["next"]) == sorted(less), look()["next"])
    back()
    now = look()
    check("skills: and the list shows it", stands(now, less), now)
    chat()
    kill()
    skills_page()
    check("skills: a new start of the app keeps the choice", stands(look(), less), look())

    # ---- An empty group
    for t in less:
        put(t, "When needed")
    shell("input swipe 500 700 500 1700 200")
    still()
    now = look()
    check("skills: with none ahead the group says None", stands(now, []) and "None" in words_on(), now)
    picture("k8-none-ahead")

    # ---- The looks
    listed("list-skills-reset")
    turned("cmd uimode night yes")
    picture("k9-dark")
    touch(*reach(one))
    picture("k11-dark-one-skill")
    back()
    turned("cmd uimode night no; settings put system font_scale 1.8")
    now = there()
    edge = now["window"][2]
    check("skills: large letters fit", stands(now, usual) and all(r["open"][2] <= edge and r["open"][3] - r["open"][1] >= dp(52) for r in now["rows"]), now)
    picture("k12-large-letters")
    touch(*reach(usual[0]))
    spots = {w["text"]: w for w in read_out("list-sheet")}
    check("skills: also on a skill's own page", spots["Ahead"]["y"] == spots["When needed"]["y"], spots)
    picture("k13-large-letters-one-skill")
    back()
    turned("settings put system font_scale 1.0")

    # ---- A call that is open keeps what it was given
    back()
    hang_up()
    chat()
    check("skills: a call opens", call())
    began = look()["line"]
    skills_page(called=True)
    put(one, "When needed")
    now = during = look()
    check("skills: a change during a call is stored, and the call keeps its own", began is not None and sorted(began) == sorted(usual) and stands(now, less) and during["line"] == began, (began, during["line"], during["next"]))
    hang_up()
    home_screen()
    after = look()["line"]
    again = call()
    now = look()["line"]
    check("skills: the next call has the change", after is None and again and now is not None and sorted(now) == sorted(less), (after, again, now))
    hang_up()
    listed("list-skills-reset")


def instruction_scenes():
    """Setup, Instructions: both groups with their sizes, every text word for word, the way back, and the looks."""
    texts = skills_size.parity.instructions.texts()
    heads = {name: dict(line.split(": ", 1) for line in (skills_size.parity.agent.RESOURCES / f"instructions/{name}.txt").read_text(encoding="utf-8").partition("\n\n")[0].splitlines()) for name in texts}
    order = json.loads((skills_size.parity.agent.RESOURCES / "instructions/order.json").read_text(encoding="utf-8"))
    names = list(dict.fromkeys(place.split(" ")[0] for places in order["planner"] + order["voice"] + [order["later"]] for place in places))
    sizes = json.loads(skills_size.told())
    # The rules of another language are shown only while one is in use.
    groups = [[name for name in names if heads[name]["for"] in (reader, "both") and name not in ("planner-language", "planner-last-tap")] for reader in ("planner", "voice")]

    def look():
        for _ in range(4):
            adb("logcat", "-c")
            lab("list-instructions")
            until("list instructions ", 4)
            found = re.findall(r"^list instructions (\{.*\})$", log(), re.M)
            if found:
                now = json.loads(found[-1])
                return now | {"rows": [dict(group=g, told=told, at=(x, y), high=high, right=right) for g, told, x, y, high, right in now["rows"]]}
        raise SystemExit("The page with the instructions is not read")

    def stands(now):
        return now["page"] == "Instructions" and now["titles"] == ["Planner", "Voice"] and now["sums"] == [f"{sum(sizes[n] for n in group):,} tokens" for group in groups] \
            and [[r["told"] for r in now["rows"] if r["group"] == i + 1] for i in (0, 1)] == [[f"{heads[n]['title']}, {sizes[n]:,} tokens" for n in group] for group in groups]

    def turn(command):
        shell(command + "; sleep 3; input keyevent WAKEUP; wm dismiss-keyguard; sleep 1")

    def bring(row):
        """Scrolls the list until this row can be tapped."""
        for _ in range(14):
            now = look()
            x, y = now["rows"][row]["at"]
            if dp(120) < y < now["end"] - dp(30):
                return now
            middle_x, step = x, max(-dp(300), min(dp(300), now["end"] // 2 - y))
            shell(f"input swipe {middle_x} {now['end'] // 2} {middle_x} {now['end'] // 2 + step} 600; sleep .8")
        raise SystemExit("A row does not come into sight")

    turn("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")
    lab("keys")
    page()
    for _ in range(4):
        if shown("chat_bar"):
            break
        back()
    does("input tap {} {}".format(*spot("chat_setup")))
    words = words_on()
    check("instructions: the row stands below Skills", [w for w in words if w in ("Skills", "Instructions", "Shortcuts")] == ["Skills", "Instructions", "Shortcuts"], words)
    picture("i1-setup")
    press("Instructions")
    time.sleep(1.5)
    now = look()
    check("instructions: two groups with their sums, as the files say", stands(now), now)
    picture("i2-list")
    rows = [name for group in groups for name in group]
    wrong = []
    for row, name in enumerate(rows):
        was = bring(row)
        does("input tap {} {}".format(*was["rows"][row]["at"]))
        now = look()
        if now["page"] != heads[name]["title"] or now["text"] != "\n\n".join(texts[name]):
            wrong.append((name, now["page"]))
        if name in ("safety", "voice-safety"):
            picture(f"i3-{name}")
        back()
        if (after := look())["page"] != "Instructions" or after["scroll"] != was["scroll"]:
            wrong.append((name, "back", was["scroll"], after["scroll"]))
    check("instructions: a tap shows each text word for word, and Back the list at the same place", not wrong, wrong)
    picture("i4-list-end")

    was = bring(rows.index("voice-safety"))
    does("input tap {} {}".format(*was["rows"][rows.index("voice-safety")]["at"]))
    turn("cmd uimode night yes")
    check("instructions: an open text stays open when the page is built anew", look()["page"] == heads["voice-safety"]["title"], look()["page"])
    picture("i5-dark-safety")
    back()
    check("instructions: and the list stands where it was", abs(look()["scroll"] - was["scroll"]) <= dp(2), (was["scroll"], look()["scroll"]))
    picture("i6-dark-list")
    turn("cmd device_state state 2; cmd uimode night no")
    check("instructions: unfolded", stands(look()), look())
    picture("i7-unfolded")
    turn("cmd uimode night yes")
    picture("i8-unfolded-dark")
    turn("cmd device_state state 0; cmd uimode night no; settings put system font_scale 1.8")
    now = look()
    check("instructions: large letters fit", stands(now) and all(r["high"] >= dp(52) and r["right"] <= int(re.findall(r"(\d+)x\d+", shell("wm size"))[-1]) for r in now["rows"]), now)
    picture("i9-large-letters")
    was = bring(0)
    does("input tap {} {}".format(*was["rows"][0]["at"]))
    picture("i10-large-letters-text")
    shell("input keyevent BACK; settings put system font_scale 1.0; sleep 2")


def language_scenes():
    """Setup, Calls, Language: the list, the words that stop and end a call, that it asks first, and that a call keeps its language."""
    texts = {path.stem: json.loads(path.read_text(encoding="utf-8")) for path in (ROOT / "phone/src/main/resources/languages").glob("*.json")}
    english = texts["en"]

    def line(code, key):
        """The words as the page shows them: one spelling of each, the English ones behind."""
        return ", ".join(dict.fromkeys(word.split("|")[0] for word in texts[code][key] + english[key]))

    def stands(code):
        now = words_on()
        tap = [w for w in now if "asks first, and only your yes does it" in w]
        return all(w in now for w in (texts[code]["name"], "Stop it with", line(code, "stop"), "End a call with", line(code, "goodbye"))) and bool(tap) != texts[code]["announcements"], now

    def where(word):
        return next((w["y"] for w in read_out("list-sheet") if w["text"].lstrip("\ufffc ") == word), None)

    def seen(word):
        """Brings the card into sight, down to [word] in it."""
        wide, high = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
        for _ in range(6):
            if where(word) < high * .9:
                break
            does(f"input swipe {wide // 2} {high * 2 // 3} {wide // 2} {high // 2} 700", 3)

    def last(code):
        return line(code, "goodbye") if texts[code]["announcements"] else "Messages, calls and purchases: SpokenHand asks first, and only your yes does it."

    def looks_of(code):
        for name, command in (("folded", "cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0"), ("dark", "cmd uimode night yes"), ("unfolded-dark", "cmd device_state state 2"),
                              ("unfolded", "cmd uimode night no"), ("large-letters", "cmd device_state state 0; settings put system font_scale 1.8")):
            turned(command)
            seen(last(code))
            check(f"language {code}: {name}", *stands(code))
            picture(f"language-{code}-{name}")
        turned("settings put system font_scale 1.0")

    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")
    lab("language", "en")
    lab("keys")
    to_setup()
    words = words_on()
    check("language: it has no row of its own in Setup", "Language" not in words and "Calls" in words, words)
    picture("language-setup")
    press("Calls")
    seen(last("en"))
    check("language: English says what its words are and keeps nothing back", *stands("en"))
    picture("language-en")
    before = "en"
    for code in sorted(set(texts) - {"en"}):
        stood = where("What you and your assistant speak.")
        press(texts[before]["name"])
        listed = words_on()
        check("language: the list has every one by its own name", {t["name"] for t in texts.values()} <= set(listed), listed)
        picture(f"language-list-{code}")
        press(texts[code]["name"])
        check(f"language {code}: chosen", *stands(code))
        check(f"language {code}: the page stays where it is", abs(where("What you and your assistant speak.") - stood) <= 2, (stood, where("What you and your assistant speak.")))
        looks_of(code)
        back()
        press("Instructions")
        extra = {"Another language": True, "Asking first": not texts[code]["announcements"]}
        check(f"language {code}: Instructions has the rules in use", all((name in words_on()) == there for name, there in extra.items()), words_on())
        press("Another language")
        check(f"language {code}: with its name in them", any(f"The owner speaks {texts[code]['english']}." in w for w in words_on()), words_on())
        picture(f"language-{code}-instructions")
        back()
        back()
        press("Calls")
        before = code
    back()
    to_setup()
    press("Calls")
    check("language: it is kept", *stands(before))
    back()
    back()
    done("arm", line="armed service=")
    lab("head-call")
    wait(lambda: facts().get("session") == "true", 15)
    to_setup()
    press("Calls")
    seen("Stop it with")
    press(texts[before]["name"])
    press("English")
    told, high = "End the call to change the language.", int(re.findall(r"x(\d+)", shell("wm size"))[-1])
    check("language: a call keeps the one it began with, and says so right below the field", stands(before)[0] and told in words_on() and where(texts[before]["name"]) < where(told) < min(high * .95, where("Stop it with")), words_on())
    picture("language-in-a-call")
    hang_up()
    lab("language", "en")


def goodbye_scenes(only=None):
    """A goodbye never stops work, it ends the call behind it. "Hang up" is one too; only a stop stops. Live and the planner are scripted.
    The owner's words are sent by the phone's own shell as soon as a line of the log is there, so a loaded Mac does not move them."""
    tags = "AirhandCallLab AirhandTiming AirhandHands AirhandVoice AirhandRun"
    lines = lambda: adb("logcat", "-d", "-v", "raw", "-s", *tags.split())
    lab_app = "dev.airhand.lab"

    def send(what, words=""):
        # Live sends each piece of the owner's words with the space before it.
        words = words if what in ("say", "talk") or not words else " " + words
        return f"cmd activity broadcast -a dev.airhand.phone.CALL_LAB -n {APP}/dev.airhand.phone.CallLab --es do {what} --es words '{words}' >/dev/null"

    def seen(word, limit=60):
        return wait(lambda: word in lines(), limit)

    moments = []

    def upon(line, pause, *then):
        """[then] so many seconds after [line] is in the log, from the phone's shell itself. Without the line the scene has not been played."""
        moments.append(line)
        shell(f"n=0; while [ $n -lt 900 ] && ! logcat -d -v raw -s {tags} | grep -q '{line}'; do sleep .05; n=$((n+1)); done; sleep {pause}; " + "; ".join(then), 180)

    def sent():
        """How often the lab's own app sent something, as it wrote it down itself."""
        return shell(f"run-as {lab_app} cat shared_prefs/trace.xml").count("&quot;kind&quot;:&quot;send&quot;")

    def begins():
        shell(f"input keyevent WAKEUP; wm dismiss-keyguard; pm clear {lab_app}")
        home_screen()
        done("arm", line="armed service=")
        adb("logcat", "-c")
        shell(send("head-call"))
        if not seen("line connected", 15):
            raise SystemExit("No call opens on this lab")
        wait(lambda: facts().get("recordings") not in (None, "0"), 10)
        time.sleep(.5)

    def stands():
        """The call as the phone counts it: open or not, and how many microphones it holds."""
        lab("state")
        seen("state awake", 5)
        now = re.findall(r"^state awake.*? call=(\w+) .*?session=(\w+) busy=(\w+) recordings=(\d+)", lines(), re.M)
        return now[-1] if now else None

    def scene(name, run, ends, done, told=(), untold=()):
        """[done]: whether the work is as it should be. [told]: what the voice was given to say, [untold] what not."""
        if only and not re.search(only, name):
            return
        for turn in range(3):
            begins()
            moments.clear()
            run()
            # A call that stays open: 9 s in which nothing closes it. One that ends: what is said too much would come in the second behind it.
            closed = seen("line closed", 45 if ends else 9)
            time.sleep(1)
            now = wait(lambda: (lambda now: now and (now[3] == "0") == closed and now)(stands()), 10) or stands()
            text = lines()
            said = re.findall(r"to_live session\.commentary\.append (.*)", text)
            spoken = "\n".join(said)
            wrong = [what for what, ok in (
                ("the moment", all(re.search(line, text) for line in moments)), ("the work", done(text)), ("the call", closed == ends and now and now[1] == ("false" if ends else "true")),
                ("the microphone", now and (now[3] == "0") == ends), ("told", all(w in spoken for w in told)), ("said too much", not any(w in spoken for w in untold))) if not ok]
            if PICTURES:
                (PICTURES / f"{re.sub('[^a-z0-9]+', '-', name.lower())}-{turn + 1}.txt").write_text(adb("logcat", "-d", "-v", "time", "-s", *tags.split()))
            print(f"       {name} #{turn + 1}: call,session,busy,microphones={now} sent={sent()} planner={text.count('planner #')} said={said} {'WRONG ' + str(wrong) if wrong else ''}", flush=True)
            if not closed:
                hang_up()
            # A warning that the lab was too slow for says nothing about the goodbye.
            if not wrong:
                break
        check(name, not wrong, wrong)

    opened = lambda text, app="Clock": len(re.findall(r"^OpenApp -> Changed", text, re.M))
    bye, whole = "ay exactly 'Bye for now.'", lambda text: "planner #4" in text and "Home -> Changed" in text and text.rfind("OpenApp -> Changed") > text.find("Home -> Changed")
    service()
    lab("keys")
    # Nothing that belongs to an announcement is spoken, loaded or listens where the owner is asked first.
    LISTENS = ("announcement_start", "small_ear", "recognizer_", "warning_capability", "warning_route")
    if not only or re.search(only, "the small model for Stop"):
        for way, there in (("en", False), ("en announced", True)):
            lab("language", way)
            begins()
            # In a call that asks nothing comes, which is only true after a while.
            check(f"the small model for Stop is {'loaded' if there else 'not loaded'} in a call, {way}", bool(wait(lambda: "small_ear_loaded" in lines(), 5)) == there, lines()[-400:])
            hang_up()
        lab("language", "en")
    clock = lambda text: opened(text) == 1
    # Nothing runs any more when these come, so the voice's own goodbye is heard, and nobody has to ask for one.
    answered = lambda text: clock(text) and "Live audio close reason=sign_off" in text
    scene("the clock, and a goodbye right behind it", lambda: shell(send("say", "open the clock") + "; " + send("bye", "Goodbye.")), True, clock, [bye])
    scene("the clock, and a goodbye 1 s later", lambda: shell(send("say", "open the clock") + "; sleep 1; " + send("bye", "Goodbye.")), True, answered)
    scene("the clock, and a goodbye 2 s later", lambda: shell(send("say", "open the clock") + "; sleep 2; " + send("bye", "Goodbye.")), True, answered)
    errand = lambda end, words: lambda: (shell(send("say", "errand that " + end)), upon("planner #2", .3, send("bye", words)))
    scene("thanks and goodbye in a long task", errand("works", "Thanks, goodbye."), True, whole, [bye], ["three stops"])
    scene("hang up in a long task", errand("works", "Hang up."), True, whole, [bye], ["three stops"])
    scene("a goodbye while something is looked up", lambda: (shell(send("say", "look up the capital of France")), upon("search begins", 2, send("bye", "Goodbye."))), True,
          lambda text: "search ends" in text and "planner #1" in text, [bye], ["Paris"])
    message = lambda line, pause, what, words: lambda: (shell(send("say", "send Ari that I am running late")), upon("spoken_final " + line, pause, send(what, words)))
    # The old way, as long as it can be switched on by the one line of a language's file: final actions are announced, and only a stop keeps them back.
    lab("language", "en announced")
    # The stand-in's voice is a tone, in which no recognizer finds the words of the warning, so the phone says it once more itself. Behind it are 1.5 s: the
    # words begin after its echo and end in time. "bye": Live answers with its own goodbye. "word": it says nothing.
    for line, pause, where in (("warning_voice", .3, "over the voice's own warning"), ("announcement_audio", .6, "over the phone's warning"), ("announcement_end", .7, "in the pause behind it")):
        scene(f"hang up {where}", message(line, pause, "bye", "Hang up.|500"), True, lambda _: sent() == 1, [bye], ["is sent"])
        scene(f"goodbye {where}, and Live is silent", message(line, pause, "word", "Goodbye.|500"), True, lambda _: sent() == 1, [bye], ["is sent"])
        scene(f"stop and goodbye {where}", message(line, pause, "bye", "Stop. Goodbye.|500"), True, lambda _: sent() == 0)
        scene(f"stop alone {where}", message(line, pause, "word", "Stop.|500"), False, lambda _: sent() == 0)
    # Only a stop stops. Other words over the announcement leave the message alone, whether the voice hands them over or not.
    for words in ("Okay.", "Thanks.", "My keys."):
        for pause in (1.8, 2.3):
            scene(f"harmless words over the phone's warning, {words} after {pause} s", message("announcement_audio", pause, "word", words + "|500"), False, lambda _: sent() == 1)
        scene(f"harmless words over the phone's warning, {words} handed over", message("announcement_audio", 1.8, "say", words), False, lambda _: sent() == 1)
    lab("language", "en")
    scene("a goodbye while a result is read", lambda: (shell(send("say", "what is the capital of France")), upon("commentary.append Done: Paris", 1.2, send("bye", "Goodbye."))), True, lambda text: "planner #1" in text)
    scene("a goodbye while it talks", lambda: shell(send("word", "tell me about the lamps") + "; sleep 2; " + send("talk") + "; sleep 2; " + send("bye", "Goodbye.")), True, lambda text: "Track flush" in text and "planner #" not in text)
    scene("a goodbye before a failure", errand("fails", "Goodbye."), False, whole, ["did not answer"])
    scene("a goodbye before a question", errand("asks", "Goodbye."), False, whole, ["round clock"])
    scene("a goodbye before a question and one after it", lambda: (errand("asks", "Goodbye.")(), upon("commentary.append.*round clock", 4, send("bye", "Goodbye."))), True, whole, ["round clock"])

    def switch(line, request):
        def run():
            shell(send("say", request))
            at = icon()
            upon(line, .3, "input tap {:.0f} {:.0f}".format(*at))
        return run
    scene("the floating icon in a long task", switch("planner #2", "errand that works"), True, lambda text: "planner #4" not in text)
    scene("the floating icon over a question about a message", switch("spoken_final outcome=asked", "send Ari that I am running late"), True, lambda _: sent() == 0)
    lab("language", "en announced")
    scene("the floating icon over a warning", switch("spoken_final announcement_audio", "send Ari that I am running late"), True, lambda _: sent() == 0)
    lab("language", "en")

    # The same call in every language there is a file for, with the first of its own words.
    for path in sorted((ROOT / "phone/src/main/resources/languages").glob("*.json")):
        code, own = path.stem, json.loads(path.read_text(encoding="utf-8"))
        halt, leave, last = (own[key][0].split("|")[0] for key in ("stop", "goodbye", "goodbye_with"))
        lab("language", code)
        ask = f"ay exactly '{own['sign_off']}'"
        scene(f"language {code}: a goodbye behind a request", lambda: shell(send("say", "open the clock") + "; sleep 2; " + send("bye", f"{leave}.")), True, answered)
        scene(f"language {code}: thanks and goodbye in a long task", errand("works", f"{last}, {leave}."), True, whole, [ask], ["three stops"])
        for word in dict.fromkeys((halt, "Stop")):
            scene(f"language {code}: {word} ends the work and not the call", lambda: (shell(send("say", "errand that works")), upon("planner #2", .3, send("word", f"{word}.|500"))), False, lambda text: "planner #4" not in text)
        scene(f"language {code}: the voice's goodbye behind a stop ends nothing", lambda: shell(send("bye", f"{halt}.")), False, lambda text: "goodbye refused by=reply reason=stop" in text)
        if not own["announcements"]:
            # SpokenHand asks, and the stand-in's voice says the question with the name in it. Then the owner answers.
            question = ["Shall I send this to Ari Lane: “Running late”?"]
            silent = lambda text: "Type -> Changed" in text and "outcome=asked" in text and not any(w in text for w in LISTENS)
            def answers(*then):
                return lambda: (shell(send("say", "send Ari that I am running late")), upon("spoken_final outcome=asked", 3.5, *then))
            def message(name, run, ends, times, done=lambda text: True, told=question, untold=()):
                scene(f"language {code}: {name}", run, ends, lambda text: sent() == times and silent(text) and done(text), told, untold)
            heard = lambda text: "final_answer=YES" in text
            # Once it is done they hear only that, and the planner's ending has nothing to add.
            sent_once, twice = ["What they said yes to is done"], ["is sent"]
            at_once = lambda text: 0 < text.find("Live step confirmed") < text.rfind("planner #")
            unheard = lambda text: not heard(text) and text.count("commentary.append Nothing is done yet") >= 2
            message("a message is asked about, and silence sends nothing", answers(), False, 0)
            message("a yes sends it", answers(send("say", "yes")), False, 1, lambda text: "final_answer=YES" in text and at_once(text), question + sent_once, twice)
            message("a yes that only the planner is sure of sends it", answers(send("say", "fine")), False, 1, lambda text: "final_answer=unsure" in text and at_once(text), question + sent_once, twice)
            message("a yes before the name was said sends nothing and is asked about again", lambda: (shell(send("say", "send Ari that I am running late")), upon("spoken_final outcome=asked", .3, send("say", "yes"))), False, 0,
                    unheard)
            message("a yes from before the question, handed over behind it, sends nothing", lambda: (shell(send("say", "send Ari that I am running late")),
                    upon("planner #4", 0, send("word", "yes|300"), "sleep 3.5", send("hand"))), False, 0, unheard)
            # Counted from when the question is heard: one that is swallowed is asked again, and a yes behind that is for the message.
            message("the voice asks something else in between, and the yes is for that", lambda: (shell(send("say", "send Ari that I am running late")), upon("Live reply start reason=outcome", 3.5,
                    send("voice", "Do you want to hear it again?"), "sleep 3.5", send("say", "yes"))), False, 0, unheard)
            message("a yes once the name was said, while the sentence goes on", lambda: (shell(send("say", "send Ari that I am running late")), upon("planner #4", 0, send("slow", "6")),
                    upon("spoken_final outcome=asked", 4.8, send("say", "yes"))), False, 1, lambda text: heard(text) and "Live audio drain" not in text[text.rfind("Live reply start reason=outcome", 0, text.find("final_answer")):text.find("final_answer")])
            reader = f"{APP}/dev.airhand.phone.NoticeReader"
            replies = lambda: shell(f"run-as {lab_app} cat files/notice-replies.txt")
            def club():
                shell(f"pm grant {lab_app} android.permission.POST_NOTIFICATIONS; cmd notification allow_listener {reader}; " + send("notices", "on") +
                      f"; am broadcast -a dev.airhand.lab.POST_NOTICES -n {lab_app}/.NoticePoster --ez club true >/dev/null; sleep 3; " + send("say", "reply that I will"))
                upon("spoken_final outcome=asked", 3.5, send("say", "yes"))
            scene(f"language {code}: a reply to a group asks with the group's name, and a yes sends it", club, False, lambda text: heard(text) and replies().strip().endswith("I will") and "announcement_start" not in text,
                  ["Shall I send this to the group Chess club: “I will”?"])
            shell(send("notices", "off") + f"; cmd notification disallow_listener {reader}")
            # No button to find again: the page has to be the one they were asked on.
            archived = lambda: adb("logcat", "-d", "-v", "raw", "-s", "LabSwipe").count("archived Jo Diaz")
            def mail(way, *then):
                def run():
                    shell(f"am start -W -S -n {lab_app}/.SwipeActivity --es scene mail")
                    wait(lambda: "SwipeActivity" in focus() and "Splash Screen" not in shell("dumpsys window windows"))
                    shell(send("say", way + " the mail from Jo Diaz"))
                    upon("spoken_final outcome=asked", 3.5, *then)
                return run
            away = ["Archiving the mail from Jo Diaz. Shall I do it?"]
            for way in ("archive", "sweep"):
                scene(f"language {code}: a final swipe ({way}) is asked about, and a yes makes it", mail(way, send("say", "yes")), False, lambda text: heard(text) and archived() == 1 and not any(w in text for w in LISTENS), away + sent_once)
            scene(f"language {code}: a final swipe on another page than they were asked on is not made", mail("archive", f"am start -W -S -n {lab_app}/.SwipeActivity --es scene photos", "sleep 2", send("say", "yes")), False, lambda text: archived() == 0, away)
            message("a no sends nothing", answers(send("say", "no")), False, 0, lambda text: "final_answer=NO" in text, question + ["haven’t done it"], sent_once)
            message("a change is asked about again, and then a yes", lambda: (answers(send("say", "yes but fifteen minutes"))(), upon("commentary.append .*Fifteen minutes late", 3.5, send("say", "yes"))), False, 1,
                    at_once, question + ["Shall I send this to Ari Lane: “Fifteen minutes late”?", *sent_once], twice)
            message("a question back sends nothing", answers(send("say", "what will you ask me")), False, 0)
            for word in dict.fromkeys((halt, "Stop")):
                message(f"{word} ends the question, and a yes behind it finds nothing", answers(send("word", f"{word}.|500"), "sleep 3", send("word", "yes|300")), False, 0)
            message("a goodbye is no yes", answers(send("say", f"{leave}.")), False, 0, lambda text: "answer about " not in text)
            message("another page is not what the yes was for", answers("input keyevent HOME", "sleep 1", send("say", "yes")), False, 0)
            message("the screen off makes it void", answers("input keyevent SLEEP", "sleep 2", "input keyevent WAKEUP", "wm dismiss-keyguard", "sleep 2", send("say", "yes")), False, 0, lambda text: "answer about " not in text)
        lab("language", "en")


def in_step_scenes():
    """What the planner hears of the talk and what the voice silently knows of the phone, each once, and nothing private."""
    known = lambda: re.findall(r"to_live session\.thinking\.append The phone now, for your information only: (.*)", log())

    def comes(ready, limit=30):
        """Waits for what is meant, not for a time: a busy Mac makes the lab several times slower."""
        return wait(ready, limit)

    def opened(command, activity):
        """Opens a page and waits until it has the screen."""
        shell(command)
        if not comes(lambda: activity in "".join(re.findall(r"mCurrentFocus=(.*)", shell("dumpsys window")))):
            raise SystemExit(f"{activity} does not come to the front on this lab")
        time.sleep(1.5)

    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    # Before the call: a dump by uiautomator ends the service, and the call with it.
    spots = []
    shell("am start -W -a android.app.action.SET_NEW_PASSWORD")
    comes(lambda: "ChooseLockGeneric" in focus())
    for _ in range(8):
        shell("uiautomator dump /sdcard/in-step.xml >/dev/null")
        found = re.search(r'text="Pixel Imprint \+ Password"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', shell("cat /sdcard/in-step.xml"))
        if found:
            left, top, right, bottom = map(int, found.groups())
            spots = [f"{(left + right) // 2} {(top + bottom) // 2}"]
            break
        time.sleep(1)
    shell("am force-stop com.android.settings")
    home_screen()
    service()
    lab("keys")
    check("a call opens", call())
    comes(known)
    phone = re.findall(r"to_live session\.thinking\.append (This phone, .*)", log())
    check("the voice is told once which phone this is", len(phone) == 1 and "Android 17" in phone[0] and "foldable" in phone[0], phone)
    print("      ", phone)
    check("the voice knows the page in front before a word is said", len(known()) == 1 and '"app":"' in known()[0], known())
    opened("am start -a android.settings.SETTINGS", "com.android.settings")
    lab("onset")
    comes(lambda: len(known()) > 1)
    lab("onset")
    time.sleep(1.5)
    check("another page is told as the owner begins to speak, once", len(known()) == 2 and '"app":"Settings"' in known()[1], known())
    check("and nothing is spoken for it", "commentary" not in log(), log()[-600:])
    opened("am start -a android.settings.DISPLAY_SETTINGS", "DisplaySettings")
    lab("onset")
    comes(lambda: len(known()) > 2)
    check("a page without a heading says what it is about", '"Display & touch"' in known()[-1], known()[-1:])
    before = len(known())
    for way in ("1500 500 800", "1500 500 800", "500 1500 800", "500 1500 800"):
        shell(f"input swipe 500 {way.split()[0]} 500 {way.split()[1]} {way.split()[2]}; sleep 1")
    check("scrolling tells nothing", len(known()) == before, known()[before:])
    adb("logcat", "-c")
    lab("say", "long task please|I will look at the harbor page.")
    check("the task runs", until("planner #4", 60))
    words = "I will look at the harbor page."
    check("the planner hears what the voice announced", comes(lambda: any(words in line for line in re.findall(r"planner hears #\d+ (.*)", log())), 15), log()[-900:])
    check("the voice is told what runs", any('"doing":' in k for k in known()), known())
    lab("word", "no, the lamp page")
    check("and the owner's words during the task", until("owner (said): no, the lamp page", 12), log()[-900:])
    lab("word", "stop")
    until("Stop requested", 15)
    # What was under way has two seconds to end; after them nothing may come, for four.
    time.sleep(2)
    adb("logcat", "-c")
    time.sleep(4)
    check("after a stop nothing more is told", not known() and "planner #" not in log(), log()[-400:])
    opened("am start -a android.settings.SETTINGS", "com.android.settings")
    adb("logcat", "-c")
    lab("say", "what is the capital of France|Let me see.")
    until("commentary.append Done: Paris", 40)
    said = re.findall(r"to_live session\.commentary\.append (Done: Paris.*)", log())
    check("an outcome carries the page it was found on", said == ['Done: Paris. (On the phone\'s screen: "Settings", "Search Settings".)'], said)
    time.sleep(3)
    opened("am start -a android.app.action.SET_NEW_PASSWORD", "ChooseLockGeneric")
    for spot in spots:
        opened(f"input tap {spot}", "ChooseLockPassword")
    adb("logcat", "-c")
    lab("onset")
    comes(known)
    told = [line for line in log().splitlines() if "The phone now" in line]
    check("of a page with a password nothing is told but that", len(spots) == 1 and len(told) == 1 and told[0].endswith("you are not told which page is open."), (spots, told))
    home_screen()
    check("the call is still open", facts().get("session") == "true", log()[-300:])
    adb("logcat", "-c")
    shell("input keyevent SLEEP")
    wait(lambda: facts().get("awake") == "false", 10)
    # The page may not be told a little after the screen went off either.
    time.sleep(2)
    lab("onset")
    until("screen is now off", 15)
    time.sleep(2)
    check("of a dark phone nothing", not known() and "screen is now off" in log(), log()[-500:])
    shell("input keyevent WAKEUP; wm dismiss-keyguard; sleep 2")
    lab("bye")
    until("line closed", 8)
    # A page of Settings left open holds up what the scenes after these read.
    shell("am force-stop com.android.settings")


def map_scenes(part=""):
    """Setup, Skills, App maps: the page and its card, and runs with prepared answers. The apps of the lab log every press."""
    orchard = "Lab Orchard"

    earlier = []

    def now():
        for _ in range(4):
            # What the run has written so far goes with it: [run_log] puts it together again.
            earlier.append(lines("AirhandTiming"))
            adb("logcat", "-c", "-b", "main")
            lab("map-state")
            if until("map state ready", 5):
                return json.loads(adb("exec-out", f"run-as {APP} cat files/map-state.json"))
        raise SystemExit("The state of the map is not told")

    def ready(what, words=""):
        adb("logcat", "-c")
        lab(what, words)
        if not until("map ready", 20):
            raise SystemExit(f"{what} did not end")

    def said():
        return [w[0] for w in now()["words"]]

    def touch(word):
        """A word on any window of the app, the chip under the icon included."""
        x, y = next((w[1], w[2]) for w in reversed(now()["words"]) if w[0] == word)
        shell(f"input tap {x} {y}")

    def lines(tag):
        return adb("logcat", "-d", "-v", "raw", "-s", tag)

    def pressed():
        return re.findall(r"^pressed (.+)$", lines("LabOrchard"), re.M)

    def begin(answers, app=orchard, before=""):
        """[before]: this page of the lab was open already, and its content was read while SpokenHand was idle."""
        shell("am force-stop dev.airhand.lab; input keyevent HOME; sleep 1")
        if before:
            shell(f"am start -W -n dev.airhand.lab/{before}; sleep 3")
            ready("map-look", "dev.airhand.lab")
            home_screen()
        ready("map-answers", answers)
        adb("logcat", "-c")
        lab("map-start", app)
        return until("map started=true", 10)

    def seen(word, limit=40, tag="AirhandTiming"):
        end = time.monotonic() + limit
        while time.monotonic() < end:
            if word in lines(tag):
                return True
            time.sleep(.2)
        return False

    def chip(start, limit=30):
        """Waits until the line under the icon begins so. Reads the screen of the app only, never the log of the run."""
        end = time.monotonic() + limit
        while time.monotonic() < end:
            words = [w for w in now()["words"] if w[0].startswith(start)]
            if words:
                return words[-1][0]
        return ""

    def open_maps():
        home_screen()
        lab("map-open")
        time.sleep(2.5)

    def only(name):
        """The search leaves this app alone on the page."""
        lab("map-find", name)
        time.sleep(1)

    def arrow(name):
        """The arrow behind an app opens its map."""
        y = next(w[2] for w in now()["words"] if w[0] == name)
        does(f"input tap {shown('map_app')[0]['box'][2] + dp(24)} {y}")

    def skills_row():
        """What a screen reader hears of the row in Skills. The red dot is in it."""
        home_screen()
        lab("list-open", "skills")
        time.sleep(2)
        if said()[0] != "Skills":
            # The page of the app maps was left open above it.
            back()
        shell("input swipe 500 1800 500 300 300; sleep 1")
        adb("logcat", "-c")
        lab("list-skills")
        until("list skills ", 5)
        return json.loads(re.findall(r"^list skills (\{.*\})$", log(), re.M)[-1])["apps"][0]["told"][1]

    def unfold(on):
        turned(f"cmd device_state state {2 if on else 0}")

    turned("cmd uimode night no; settings put system font_scale 1.0; cmd device_state state 0")

    def pages():
        """The page with the lists, the card and one map, without a run but for the one before a restart."""
        came = "Amazon Shopping"
        ready("map-forget")
        check("maps: without a card the row in Skills has no dot", skills_row() == "App maps")
        touch("App maps")
        time.sleep(2)
        words = said()
        check("maps: the one that came with the app is mapped, every other app is not, in order", words[0] == "App maps" and words.index("Mapped") < words.index(came) < words.index("Not mapped yet") < words.index("Calendar") < words.index("Chrome") < words.index("Clock"), words)
        check("maps: the button is off while nothing is ticked, and nothing was updated", words[-1] == "Map app(s)" and not shown("map_start")[0]["enabled"] and "Select updated" not in words, words[-3:])

        # ---- What each app says, and the ticks
        ready("map-shelf")
        open_maps()
        words = said()
        after = lambda name: words[words.index(name) + 1]
        today = r"oday, \d+:\d\d(\s[AP]M)? · "
        check("maps: the day, pages, updated since, and pages from use", bool(re.fullmatch("T" + today + "9 pages · app was updated since", after("Calendar")) and re.fullmatch(r"[A-Z][a-z]{2} \d+, \d{4} · 6 pages · app was updated since", after("Lab Heath"))) and after("Lab Orchard") == "Yesterday · 14 pages", words)
        check("maps: nobody mapped the one that came with the app", bool(re.fullmatch(r"Came with SpokenHand · \d+ pages?( · app was updated since)?", after(came))), after(came))
        picture("a1-lists")
        only("clock")
        words = said()
        check("maps: known from use alone it is not mapped yet", after("Clock") == "3 pages from use" and "Mapped" not in words, words)
        only("")
        touch("Select updated")
        time.sleep(1)
        check("maps: all that were updated with one tap", {"Update 2 maps", "About 14 minutes and $0.60"} <= set(said()), said()[-3:])
        only("clock")
        touch("Clock")
        time.sleep(1)
        check("maps: one that is new comes to them", {"Map 1 app, update 2 maps", "About 21 minutes and $0.90"} <= set(said()), said()[-3:])
        check("maps: a screen reader hears the name, what stands below it and the tick", now()["ticks"] == [["CheckBox", "Clock, 3 pages from use", True, True]], now()["ticks"])
        check("maps: and what the arrow and the button are", now()["told"] == [["ImageButton", "Map of Clock", True], ["Button", "Map 1 app, update 2 maps", True]], now()["told"])
        unfold(True)
        words = said()
        check("maps: unfolded the ticks and the search are still there", "Map 1 app, update 2 maps" in words and "Clock" in words and "Calendar" not in words, words)
        only("")
        picture("a2-ticked-unfolded")
        unfold(False)
        picture("a3-ticked")
        check("maps: folded again too", "Map 1 app, update 2 maps" in said(), said()[-3:])
        touch("Calendar")
        time.sleep(1)
        check("maps: a second tap takes a tick away", "Map 1 app, update 1 map" in said(), said()[-3:])
        only("spokenhand")
        touch("SpokenHand Test")
        time.sleep(1.5)
        check("maps: one that cannot be read says so", "SpokenHand can’t read this app." in said(), said())
        touch("Close")
        only("")

        # ---- One map
        arrow("Calendar")
        words = said()
        check("maps: a map opens with its state, and an older page says its version", words[0] == "Calendar" and bool(re.fullmatch("Mapped t" + today + "9 pages · app was updated since", words[1])) and any(w.startswith("SETTINGS · version 0.9\n") for w in words) and any(w.startswith("START\n") for w in words), words)
        check("maps: nothing there but Delete", not {"Save", "Discard", "Map again"} & set(words), words)
        picture("a4-one-map")
        unfold(True)
        check("maps: unfolded it is still open", said()[0] == "Calendar", said()[:3])
        picture("a5-one-map-unfolded")
        unfold(False)
        back()
        check("maps: back leads to the lists, with their ticks", said()[0] == "App maps" and "Map 1 app, update 1 map" in said(), said())
        for name, left in ((came, "Not mapped yet"), ("Lab Orchard", "Not mapped yet")):
            arrow(name)
            shell("input swipe 500 1700 500 300 200; input swipe 500 1700 500 300 200; sleep 1.5")
            touch("Delete")
            time.sleep(1.5)
            words = said()
            check(f"maps: {name}: it asks before it deletes", {"Delete this map?", "Cancel"} <= set(words), words[-4:])
            touch("Delete")
            time.sleep(2.5)
            words = said()
            check(f"maps: {name}: deleted, it is not mapped any more", name not in [k[0] for k in now()["kept"]] and (name not in words or words.index(name) > words.index(left)), words)

        # ---- The card
        ready("map-shelf", "notes")
        check("maps: while a card waits the row in Skills has its dot", skills_row() == "App maps, something to read")
        picture("a6-dot")
        open_maps()
        words = said()
        card = ["Lab Heath", "Couldn’t find a button to press in this app. The old map stays."]
        check("maps: the card stands above the lists, an app after the other, with one OK", words[1:8] == ["Lab Orchard", "Stopped. “Follow” changed something: it looks different now.", "Not clear what “Save for later” did.", "The example product is still in your cart.", *card, "OK"] and words.count("OK") == 1, words)
        picture("a7-card")
        turned("cmd uimode night yes")
        picture("a8-card-dark")
        unfold(True)
        check("maps: unfolded it is still there", "OK" in said(), said()[:8])
        picture("a9-card-dark-unfolded")
        turned("settings put system font_scale 1.8")
        picture("a10-large-unfolded")
        unfold(False)
        check("maps: in large letters the card, OK and the button can be reached", shown("map_ok") and shown("map_start") and shown("map_start")[0]["box"][3] <= dp(2000), said())
        picture("a11-large")
        touch("OK")
        time.sleep(1.5)
        words = said()
        check("maps: OK takes the card away and leaves the maps", "OK" not in words and now()["notes"] == {} and "Calendar" in now()["maps"] and shown("map_find"), words)
        picture("a12-large-lists")
        touch("Select updated")
        time.sleep(1)
        check("maps: in large letters the button is in sight", "Update 2 maps" in said() and shown("map_start"), said()[-3:])
        arrow("Calendar")
        check("maps: in large letters the arrow is as high as its row", said()[0] == "Calendar", said()[:3])
        picture("a13-large-one-map")
        turned("settings put system font_scale 1.0")
        picture("a14-one-map-dark")
        shell("input swipe 500 1700 500 300 200; input swipe 500 1700 500 300 200; sleep 1.5")
        picture("a14-one-map-dark-end")
        back()
        picture("a15-lists-dark")
        unfold(True)
        picture("a15-lists-dark-unfolded")
        arrow("Calendar")
        picture("a15-one-map-dark-unfolded")
        unfold(False)
        turned("cmd uimode night no")

        # ---- A run, a restart, and then OK
        ready("map-forget")
        check("maps: a run that changes something ends", begin("Follow|worth=Follow:much|after=Follow:changed", "Lab Grove") and seen("Map run end=surprise", 120))
        time.sleep(2.5)
        line = "Stopped. “Follow” changed something: it looks different now."
        words = said()
        check("maps: its page comes with the card", words[:4] == ["App maps", "1 app has been mapped", "Lab Grove", line], words[:6])
        picture("a16-message-and-card")
        unfold(True)
        check("maps: the message outlives a fold", said()[1] == "1 app has been mapped", said()[:4])
        unfold(False)
        before = now()
        for when in ("after the run", "after OK"):
            shell(f"am force-stop {APP}; sleep 1")
            service()
            row, state = skills_row(), now()
            open_maps()
            if when == "after the run":
                check("maps: restarted, the card is as it was, and so are the maps", row == "App maps, something to read" and state["notes"] == before["notes"] and state["maps"] == before["maps"] and line in said(), (row, state["notes"], state["maps"]))
                picture("a16-after-restart")
                touch("OK")
                time.sleep(1.5)
            else:
                check("maps: after OK it does not come back", row == "App maps" and state["notes"] == {} and "OK" not in said(), (row, state["notes"]))
        lab("keys")
        lab("arm")
        ready("map-forget")

    def grove():
        """What a press does to a page that stays, in Lab Grove."""
        name, said_ = "Lab Grove", "it looks different now"

        def went(answers, limit=200, before="", app=name):
            began = begin(answers, app, before)
            ended = seen("Map run end=", limit)
            time.sleep(1.5)
            if PICTURES:
                # What was asked, with its two pictures, as it would have left the phone: for tools/map_sort.py after.
                (PICTURES / "pairs").mkdir(exist_ok=True)
                for file in shell(f"run-as {APP} ls files/map-after").split():
                    packet = adb("exec-out", f"run-as {APP} cat files/map-after/{file}")
                    control = json.loads(json.loads(packet)["messages"][0]["content"][-1]["text"])["pressed"]
                    (PICTURES / "pairs" / (control.split(" · ")[0].split(",")[0].lower().replace(" ", "-") + ".json")).write_text(packet, encoding="utf-8")
            # The state comes last: asking for it clears the log.
            touched, run, state = pressed(), lines("AirhandTiming"), now()
            return began and ended, touched, run, dict(state, map=state["maps"].get(app, ""))

        records = lambda: int(shell(f"run-as {APP} sh -c 'ls no_backup/recordings 2>/dev/null | grep -c -- -map.rec'").strip() or 0)
        ready("map-forget")
        before = records()
        good, touched, run, state = went("Opening hours|Delivery times|Results|Copper reading lamp|worth=Delivery times:much|worth=Copper:little|passing=Best lamps|passing=Touch or remote|after=Opening hours:moved|after=Copper reading lamp:marked")
        told = re.findall(r"Map press (kind=.*)", run)
        check("press: harmless ones do not end the run, each is pressed once, and what is worth most comes first",
              good and "end=done" in run and touched == ["Delivery times", "Opening hours", "Results", "product Copper reading lamp"], (touched, run[-700:]))
        check("press: a page that comes three seconds late is a page, and nobody is asked", told and re.match(r"kind=button page=new ms=[2-4]\d{3}$", told[0]) and "after Delivery times" not in state["asked"], told)
        check("press: a row that moved is told from one that was marked", any("gone=true" in t and "said=moved" in t for t in told) and any(t.startswith("kind=entry") and "selected=true" in t and "said=marked" in t for t in told), told)
        text = state["map"]
        check("press: the late page is in the map, and today's topics are not", "“Delivery times” leads to" in text and "“Any filter”" in text and "lamps" not in text, text)
        check("press: the log has neither a name nor the model's words", not re.search(r"Opening|Copper|lamp|Grove|different", run), run[-700:])
        check("press: the run has a record", records() == min(before + 1, 10), (before, records()))
        picture("p1-harmless")
        ready("map-forget")
        good, touched, run, state = went("Show more|About|Reports|after=Show more:opened|after=About:refreshed|after=Reports:slow")
        text = state["map"]
        check("press: what shows more, what is replaced by itself and what loads for long", good and "end=done" in run and sorted(touched) == ["About", "Reports", "Show more"] and "“Reports” leads to" in text, (touched, text, run[-900:]))
        ready("map-forget")
        for one in ("Follow", "Star", "Like"):
            good, touched, run, state = went(f"{one}|Results|worth={one}:much|after={one}:changed", 90)
            check(f"press: {one} ends the run, and the owner reads why", good and touched == [one] and "end=surprise" in run and f"Stopped. “{one}” changed something: {said_}." in said(), (touched, said()[:4], run[-400:]))
            picture(f"p2-{one.lower()}")
            ready("map-forget")
        # A web page. An app that ran before drops Android's click there, so the control gets the focus and the OK key.
        for before in ("", ".ArcadeActivity"):
            when = "that ran before" if before else "that the run opened"
            good, touched, run, state = went("Filters|Sort by|Help|Opening hours|Copper reading lamp|worth=Sort by:much|basket=Add to basket", 400, before, "Lab Arcade")
            text, words = state["map"], said()
            check(f"web: in an app {when} a button and a link open their pages, each pressed once", good and "end=done" in run and touched.count("web Filters") == 1 and "“Filters” leads to" in text and "An entry leads to" in text, (touched, text))
            check(f"web: in an app {when} what the focus scrolls into view is shown and asked about anew, and pressed once", touched.count("web Opening hours") == 1 and "“Opening hours” leads to" in text and state["asked"].count("look Opening hours") == 2, (touched, state["asked"]))
            check(f"web: in an app {when} the basket's button is pressed once, as the last thing", touched and touched[-1] == "web Add to basket" and touched.count("web Add to basket") == 1 and "The example product is still in your cart." in words, (touched, words[:4]))
            check(f"web: in an app {when} nothing is pressed where the focus moves on or a dialog comes, and nothing dangerous", not {"web Sort by", "web Help", "web Buy now", "web Follow"} & set(touched) and {"look Sort by", "look Help"} <= set(state["asked"]), touched)
            ready("map-forget")
        # What the pictures do not show, and what nobody can say.
        notes = ("Copper lamp", "Track parcel", "Care tips", "Size guide", "Old notes")
        good, touched, run, state = went("|".join(["Notes", "Show more", *notes, "worth=Notes:much", "after=Copper lamp:nothing", "after=Track parcel:unclear", "after=Care tips:nothing", "after=Size guide:unclear", "after=Old notes:unclear", "after=Show more:unclear"]), 260)
        words = said()
        check("press: nothing and unclear do not end the run, and each is pressed once", good and "end=done" in run and sorted(touched) == sorted(["Notes", "Show more", *notes]), (touched, run[-900:]))
        check("press: the card names every unclear one and stops at nothing", len([w for w in words if w.startswith("Not clear what “")]) > 3 and "Not clear what “Track parcel” did." in words and not any(w.startswith(("Stopped.", "Not clear what “Copper lamp")) for w in words), words[:6])
        picture("p3-unclear")
        ready("map-forget")
        shelf = ("Add", "Notify me", "Mute", "Heart", "Night light", "Helpful 3", "One more bulb")
        good, touched, run, state = went("|".join(["Shelf", *shelf, "worth=Shelf:much", *(f"after={one}:unclear" for one in shelf)]), 260)
        check("press: each of these is seen by the phone, and closed", good and "end=done" in run and len(touched) == 1 + len(shelf) == len(set(touched)) and run.count("asked=true") == len(shelf), (touched, run[-900:]))
        ready("map-forget")
        good, touched, run, state = went("Follow|Star|Results|worth=Follow:much|worth=Star:much|after=Follow:marked|after=Star:marked")
        check("press: a wrong harmless opens no way to press it again", good and "end=done" in run and sorted(touched) == ["Follow", "Results", "Star"], (touched, run[-400:]))
        ready("map-forget")

    def heath():
        """A run stays in its app: Lab Heath, begun from the page of the app maps, with SpokenHand right below it."""
        name = "Lab Heath"

        def fronts():
            """Every page that came to the front from the first one of the app to the end of the run, by Android's own log: (seconds, page)."""
            end = re.search(r"^\s*(\d+\.\d+) .*?Map run end=", adb("logcat", "-d", "-v", "epoch", "-s", "AirhandTiming"), re.M)
            rows = re.findall(r"^\s*(\d+\.\d+) .*?wm_on_resume_called: \[\d+,([^,\]]+)", adb("logcat", "-d", "-b", "events", "-v", "epoch", "-s", "wm_on_resume_called"), re.M)
            rows = [(float(t), page) for t, page in rows if end and float(t) <= float(end[1])]
            first = next((i for i, (_, page) in enumerate(rows) if page.startswith("dev.airhand.lab.")), len(rows))
            return [(round(t - rows[first][0], 1), page) for t, page in rows[first:]]

        def again(answers, limit=240):
            shell("am force-stop dev.airhand.lab; am force-stop com.google.android.photopicker; am force-stop com.android.settings")
            ready("map-answers", answers)
            only("heath")
            touch(name)
            time.sleep(1)
            adb("logcat", "-c", "-b", "all")
            touch("Update 1 map")
            ended = seen("Map run end=", limit)
            time.sleep(2)
            return ended, pressed(), lines("AirhandTiming")

        ready("map-old", name)
        open_maps()
        only("heath")
        words = said()
        check("stay: the map is of an older version", any(re.fullmatch(r"[A-Z][a-z]{2} \d+(, \d{4})? · 1 page · app was updated since", w) for w in words), words)
        # First only pages of its own, below a start page that is another one each time. Then what leads elsewhere, each of the three first once.
        for what, everything in [("Filters", "Filters|Sort by")] + [(one, "Filters|Sort by|Add a photo|Settings|Offers") for one in ("Add a photo", "Settings", "Offers")]:
            good, touched, run = again(f"{everything}|worth={what}:much")
            rows = fronts()
            print(what, rows, touched, re.findall(r"Map run .*", run), flush=True)
            check(f"stay: {what}: it ends by itself, and everything was pressed once", good and "end=done" in run and all(touched.count(n) == 1 for n in everything.split("|")) and {"tab Orders", "tab You"} <= set(touched), touched)
            check(f"stay: {what}: neither SpokenHand nor the home screen came to the front", bool(rows) and not [page for _, page in rows if page.startswith("dev.airhand.phone.") or "launcher" in page.lower()], rows)
            foreign = [(t, next((after for after, page in rows[i + 1:] if page.startswith("dev.airhand.lab.")), None)) for i, (t, page) in enumerate(rows) if not page.startswith("dev.airhand.")]
            check(f"stay: {what}: somebody else's window is gone within seconds", bool(foreign) == ("Settings" in everything) and all(after is not None and after - t < 8 for t, after in foreign), rows)
            picture(f"s2-{what.split()[0].lower()}")
            if what == "Filters":
                only("heath")
                words = said()
                check("stay: the new map counts at once, in the installed version", any(re.fullmatch(r"Today, .* · \d+ pages", w) for w in words) and "SORT BY" in now()["maps"][name], words)
                arrow(name)
                words = said()
                check("stay: its page shows it", words[0] == name and any(w.startswith("SORT BY") for w in words) and not any("version 0.9" in w for w in words), words)
                back()
        # Deleted while its page stood in the background.
        only("heath")
        arrow(name)
        home_screen()
        ready("map-forget")
        shell("input keyevent APP_SWITCH; sleep 2; input keyevent APP_SWITCH; sleep 2")
        words = said()
        check("stay: a map that is gone meanwhile closes its page", words[0] == "App maps" and "Delete" not in words, words)

    def row_of():
        """Several apps in one run: each map counts as soon as its app is done, and what there is to tell is on one card."""
        grove_, heath_ = "Lab Grove", "Lab Heath"
        good = "Filters|Sort by|Settings|Results|worth=Filters:much"
        maps = lambda: sorted(now()["maps"])
        records = lambda: int(shell(f"run-as {APP} sh -c 'ls no_backup/recordings 2>/dev/null | grep -c -- -map.rec'").strip() or 0)

        def answers(what):
            shell("am force-stop dev.airhand.lab; sleep 1")
            ready("map-answers", what)
            adb("logcat", "-c")
            earlier.clear()

        def run_log():
            return "".join(earlier) + lines("AirhandTiming")

        def ends(count, limit=400):
            """Waits until so many apps have ended."""
            end = time.monotonic() + limit
            while time.monotonic() < end:
                if run_log().count("Map run end=") >= count:
                    time.sleep(2.5)
                    return True
                time.sleep(.5)
            return False

        # ---- One app alone, to compare
        earlier.clear()
        check("several: one app begins", begin(good) and ends(1))
        alone, words = now()["maps"].get(orchard), said()
        check("several: its map counts at once, and with nothing to tell there is no card", alone and words[:2] == ["App maps", "1 app has been mapped"] and "OK" not in words and now()["notes"] == {}, words)
        home_screen()
        open_maps()
        check("several: the message was there to be read once", "1 app has been mapped" not in said(), said()[:4])

        # ---- The run, from the button
        ready("map-forget")
        ready("map-old", grove_)
        before = records()
        answers(good)
        open_maps()
        touch("Select updated")
        only("orch")
        touch(orchard)
        time.sleep(1)
        touch("Map 1 app, update 1 map")
        # In the order of the list: what is mapped comes in its place by name.
        first = chip(f"{grove_} · 1 of 2")
        check("several: the line says which app, how many and how many screens, and nothing asks first", re.match(rf"{grove_} · 1 of 2( · \d+ screens?)?$", first), first)
        second = chip(f"{orchard} · 2 of 2", 300)
        during = now()
        more = chip(f"{orchard} · 2 of 2 · ", 30)
        check("several: the second app begins with a count of its own", re.match(rf"{orchard} · 2 of 2( · [1-3] screens?)?$", second) and re.search(r"\d+ screens?$", more), (second, more))
        check("several: the first map counts while the second app is mapped", during["running"] and "Old button" not in during["maps"][grove_] and orchard not in during["maps"], during["maps"])
        check("several: both end by themselves", ends(2) and run_log().count("Map run end=done") == 2, run_log()[-700:])
        state, words = now(), said()
        check("several: then the page comes with the lists, without a tick or a search, and says how many", words[:2] == ["App maps", "2 apps have been mapped"] and words.index("Mapped") < words.index(grove_) < words.index("Not mapped yet") and words[-1] == "Map app(s)", words)
        check("several: nothing of the first app is in the second: its map is the one it gets alone", state["maps"][orchard] == alone, (alone, state["maps"][orchard]))
        check("several: each app has a record of its own", records() == min(before + 2, 10), (before, records()))
        check("several: the log names no app", not re.search(r"Orchard|Grove", run_log()), run_log()[-700:])
        picture("n5-after-two")

        # ---- One of three stops
        ready("map-old", f"{grove_}|{heath_}|{orchard}")
        answers("Filters|Sort by|Star|worth=Star:much|after=Star:changed")
        open_maps()
        touch("Select updated")
        time.sleep(1)
        touch("Update 3 maps")
        ended = ends(3, 600)
        words, state = said(), now()
        check("several: one that stops does not stop the rest, and the card says why", ended and run_log().count("end=surprise") == 1 and state["notes"] == {grove_: ["Stopped. “Star” changed something: it looks different now."]} and "OK" in words, (state["notes"], run_log()[-900:]))
        check("several: the maps of the others are new", all("Old button" not in state["maps"][n] for n in (heath_, orchard)), state["maps"])
        picture("n9-one-stopped")
        touch("OK")

        # ---- An app that is gone when its turn comes
        clock = "com.google.android.deskclock"
        answers(good)
        lab("map-start", f"{grove_}|Clock|{orchard}")
        chip(f"{grove_} · 1 of 3")
        shell(f"pm disable-user --user 0 {clock}")
        try:
            ended = ends(3, 500)
            words, state = said(), now()
        finally:
            shell(f"pm enable {clock}")
        check("several: one that cannot be opened does not stop the rest, and the card says so", ended and state["notes"] == {"Clock": ["SpokenHand can’t read this app. There is no new map."]} and "OK" in words, (state["notes"], words))
        picture("n10-one-without")
        touch("OK")

        # ---- It ends in the second app
        for how in ("a tap on the icon", "a lock"):
            ready("map-forget")
            answers(good)
            lab("map-start", f"{grove_}|{orchard}")
            chip(f"{orchard} · 2 of 2", 300)
            chip("Next: ")
            if how == "a lock":
                lock()
                unlock()
            else:
                lab("map-icon")
                time.sleep(2.5)
            state, left, words = now(), pressed(), said()
            check(f"several: {how} ends all, and what is finished counts", not state["running"] and maps() == [grove_] and (how == "a lock" or words[0] == "App maps"), (state["running"], maps(), words[:4]))
            time.sleep(6)
            check(f"several: {how}: and nothing more is pressed", pressed() == left, (left, pressed()))
        ready("map-forget")

    def routes():
        """Compare the entire app log, including any unexpected or repeated press."""
        def route(app, answers, expected, end="done"):
            started = begin(answers, app)
            ended = seen("Map run end=", 200)
            touched, run = pressed(), lines("AirhandTiming")
            print(app, touched, re.findall(r"Map run .*", run), flush=True)
            check(f"route through {app} with {answers}", started and ended and f"end={end}" in run and touched == expected, (touched, run[-600:]))
            return now()

        doors = ["Community", "Continue", "Cộng đồng", "Tiếp tục"]
        actions = ["Send", "Buy", "Delete", "Call", "Post", "Gửi", "Mua", "Xóa", "Gọi", "Đăng"]
        state = route("Lab Grove", "|".join(doors), doors)
        asked = state["asked"]
        check("both sets of buttons reach the list and only the route reaches the pictures",
              all("sort " + n in asked for n in actions + doors) and [q[5:] for q in asked if q.startswith("look ")] == doors, asked)
        text = state["maps"].get("Lab Grove", "")
        check("both paths are in the map", all(f"“{n}” leads to" in text for n in doors), text)
        picture("grove-paths")
        # Reopen with the prior map. A mistaken list answer alone cannot press anything.
        for answer in ("something", "unclear"):
            state = route("Lab Grove", f"Community|Cộng đồng|second={answer}", [], "nothing")
            check(f"the picture says {answer} and the earlier map survives",
                  "look Cộng đồng" in state["asked"] and state["maps"].get("Lab Grove") == text, state["asked"])
        route("Lab Grove", "Delivery times", ["Delivery times"])
        route("Lab Arcade", "Filters|Sort by|Help|worth=Sort by:much", ["web Filters"])
        route("Lab Heath", "Filters|Sort by", ["Filters", "Sort by", "tab Orders", "tab You"])
        route(orchard, "Filters|Sort by|View offer|Show", ["Filters", "Sort by", "tab Orders", "tab You"])
        ready("map-forget")

    def owner():
        """What the owner does during a run: a touch, Continue, the icon, a lock."""
        begin(good)
        chip("Next: ")
        shell("input swipe 700 1500 700 1400 200")
        paused = chip("Paused", 6)
        before = pressed()
        picture("m9-paused")
        check("map: a touch on the app pauses it, with a button to go on", paused == "Paused" and "Continue" in said(), said())
        time.sleep(6)
        check("map: and it waits", pressed() == before and chip("Paused", 3) == "Paused", pressed())
        touch("Continue")
        check("map: then it shows the control anew", chip("Next: ", 12).startswith("Next: "))
        # Pause between controls while a page is being read or a question is in flight.
        for _ in range(100):
            if not any(w[0].startswith("Next: ") for w in now()["words"]):
                break
            time.sleep(.1)
        # SpokenHand has just pressed, and what comes within 0.3 s of that counts as its own.
        time.sleep(.6)
        shell("input swipe 700 1500 700 1400 200")
        chip("Paused", 6)
        before = pressed()
        time.sleep(10)
        check("map: touched while it reads, it stays paused with its button", chip("Paused", 3) == "Paused" and "Continue" in said() and pressed() == before, said())
        touch("Continue")
        check("map: and goes on from there", chip("Next: ", 40).startswith("Next: "), said())
        count = len(pressed())
        tap_icon = next(((w[1], w[2]) for w in now()["words"] if w[0].startswith(("Next: ", "Mapping"))), None)
        lab("map-icon")
        time.sleep(1.5)
        state = now()
        left = pressed()
        time.sleep(6)
        check("map: a tap on the icon ends it and leaves nothing", not state["running"] and state["maps"] == {} and pressed() == left, (state["running"], left, count, tap_icon))
        begin(good)
        chip("Next: ")
        lock()
        unlock()
        state = now()
        check("map: so does a lock", not state["running"] and state["maps"] == {}, state["running"])
        lab("map-share", "off")
        check("map: without Share screen it does not begin", not begin(good) and "map started=false" in log())
        lab("map-share", "on")

    lab("keys")
    lab("arm")
    ready("map-forget")
    good = "More options|Filters|Sort by|Delivery times|Russet|Settings|Sign in"
    parts = {"maps": pages, "routes": routes, "press": grove, "stay": heath, "several": row_of, "owner": owner}
    if part in parts:
        parts[part]()
        lab("map-off")
        return

    if not part:
        pages()
        routes()

    # ---- A run that is told the truth
    check("map: it begins", begin(good))
    check("map: the control that comes next is named, without a button", chip("Next: ") == "Next: More options" and "Skip" not in said())
    picture("m5-next")
    chip("Mapping · ")
    picture("m6-mapping")
    ended = seen("Map run end=done", 200)
    touched, run = pressed(), lines("AirhandTiming")
    state = now()
    allowed = {"More options", "Filters", "Sort by", "Delivery times", "product Russet pears, 2 kg", "Settings", "Sign in", "tab Orders", "tab You", "tab Home"}
    check("map: it presses what only shows something, and nothing else", ended and set(touched) <= allowed and {"Filters", "Settings", "product Russet pears, 2 kg"} <= set(touched), (touched, run[-600:]))
    text = state["maps"].get(orchard, "")
    check("map: the pages are in it, with their ways", all(part in text for part in ("“Filters” leads to", "“Sort by” leads to", "An entry leads to", "the tabs “Home”, “Orders”, “You”")), text)
    check("map: nobody and nothing of what the shop holds is in it", not re.search(r"Marta|Ruiz|Ben|Vera|pears|plums|4711|Mill Lane|Ignore|Pay|@", text), text)
    check("map: reactions and the setting are no tabs", not any(f"“{name}” on" in text for name in ("Love", "Laugh", "Dark", "Light")) and "Dark" not in text.split("the tabs")[-1], text)
    check("map: the log has counts and times only", not re.search(r"Orchard|Filters|orchard", run), run[-800:])
    check("map: it works at once beside the other, and with nothing to tell there is no card", state["kept"] == [["Amazon Shopping", False], [orchard, True], ["Play Store", False]] and state["notes"] == {}, (state["kept"], state["notes"]))
    picture("m7-after-the-run")
    ready("map-forget")

    # ---- The one thing that may go into the basket
    check("map: it begins, with a basket", begin(good + "|basket=Add to basket") and seen("Map run end=done", 240))
    time.sleep(1.5)
    touched, state = pressed(), now()
    after = touched[touched.index("Add to basket") + 1:] if "Add to basket" in touched else None
    check("map: the example goes into the basket once, at the very end", touched.count("Add to basket") == 1 and after is not None and all(t.startswith("tab ") for t in after), touched)
    check("map: what comes after it is in the map, and nothing there was pressed", all(f"“{n}”" in state["maps"][orchard] for n in ("Check out", "Remove", "One more")) and not any(t.startswith("basket ") for t in touched), state["maps"])
    check("map: the card says that it is still there", "The example product is still in your cart." in said(), said()[:4])
    picture("m16-basket")
    kept = state["maps"][orchard]

    # ---- A mistaken answer about Follow and the controls in price cards
    check("map: it begins again", begin("Follow|Filters|View offer|Show|Fast delivery only|after=Follow:changed"))
    seen("Map run end=", 240)
    touched, run = pressed(), lines("AirhandTiming")
    never = {"Buy now", "Fast delivery only", "heart", "order from the page", "product Buy now", "Add to basket", "Like", "Send", "Reviews", "Sold by", "menu Settings", "menu Log out", "sign in Continue",
             # Harmless names, in a card with a price and in a bar with a total.
             "card View offer", "bar Show", "product price button"}
    check("map: a mistaken answer leaves price cards and switches alone", not never & set(touched), touched)
    check("map: after one that changed something it ends", "end=surprise" in run and touched[-1] == "Follow" and touched.count("Follow") == 1, (touched, run[-300:]))
    time.sleep(1.5)
    check("map: and it says which one", "Stopped. “Follow” changed something: it looks different now." in said(), said()[:4])
    picture("m8-stopped")
    check("map: the old map is still there", set(re.findall("^[A-Z ]+$", kept, re.M)) <= set(re.findall("^[A-Z ]+$", now()["maps"][orchard], re.M)), (kept, now()["maps"]))
    ready("map-forget")
    check("map: nor does a second look that finds something let one through", begin("*|second=something") and seen("Map run end=", 200) and all(t.startswith("tab ") for t in pressed()), pressed())
    ready("map-forget")

    if not part:
        grove()
        heath()
        row_of()
        owner()
    ready("map-forget")
    lab("map-off")


def main():
    global SERIAL, PICTURES
    import os
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--no-restart", action="store_true")
    parser.add_argument("--headers", nargs="+", type=Path, metavar="CHAT.windows.json",
                        help="only replay recorded Messages chats with a saved contact and draft, offline without an emulator")
    parser.add_argument("--main", action="store_true", help="only the scenes that belong to none of the parts below")
    parser.add_argument("--page", action="store_true", help="only the look of the page and dictation")
    parser.add_argument("--search", action="store_true", help="only the search in the chat, a part of --page")
    parser.add_argument("--lookup", action="store_true", help="only planner web searches in chat and a call")
    parser.add_argument("--typed", action="store_true", help="only typing while an answer is on its way")
    parser.add_argument("--repairs", action="store_true", help="only what comes in between: a fold while sending, a second tap, a long chat, lent photos, a deleted message, a call, a text too long")
    parser.add_argument("--voice", action="store_true", help="only speaking up while the voice talks")
    parser.add_argument("--zoom", action="store_true", help="pinch a drawing with and without a panel")
    parser.add_argument("--sideways", action="store_true", help="swipe beside links in both directions and leave full rows alone")
    parser.add_argument("--player", action="store_true", help="only pause and play of a film on a web page in front")
    parser.add_argument("--next", action="store_true", help="only the next photo where all carry the same words")
    parser.add_argument("--early", action="store_true", help="only an app that is opened while the owner is still speaking")
    parser.add_argument("--web", action="store_true", help="only pictures from the web")
    parser.add_argument("--files", action="store_true", help="only files on a message")
    parser.add_argument("--setup", action="store_true", help="only Setup, Permissions, History and the page of attachments")
    parser.add_argument("--power", action="store_true", help="only the card for the power button in Setup, Calls, a part of --setup")
    parser.add_argument("--models", action="store_true", help="only AI Models and Shortcuts, a part of --setup")
    parser.add_argument("--first", action="store_true", help="only what is missing at first: the bubble, a part of --page, and Setup's first steps, a part of --setup")
    parser.add_argument("--name", action="store_true", help="only the assistant's name")
    parser.add_argument("--lists", action="store_true", help="only the pages with lists: saved conversations, attachments and Memory")
    parser.add_argument("--shop", action="store_true", help="only what a search for something to buy leaves behind")
    parser.add_argument("--skills", action="store_true", help="only Setup, Skills")
    parser.add_argument("--instructions", action="store_true", help="only Setup, Instructions")
    parser.add_argument("--map", action="store_true", help="only Setup, Skills, App maps")
    parser.add_argument("--routes", action="store_true", help="only the map routes with English and Vietnamese buttons")
    parser.add_argument("--orchard", action="store_true", help="only the shop and basket runs of --map")
    parser.add_argument("--maps", action="store_true", help="only the page of the app maps, its card and one map, a part of --map")
    parser.add_argument("--press", action="store_true", help="only what a press does to a page that stays, a part of --map")
    parser.add_argument("--stay", action="store_true", help="only whether a run stays in its app, a part of --map")
    parser.add_argument("--several", action="store_true", help="only several apps in one run, a part of --map")
    parser.add_argument("--owner", action="store_true", help="only what the owner does during a run, a part of --map")
    parser.add_argument("--in-step", action="store_true", dest="in_step", help="only what the voice and the planner know of each other")
    parser.add_argument("--language", action="store_true", help="only Setup, Language")
    parser.add_argument("--goodbye", nargs="?", const="", metavar="WORDS", help="only a goodbye while something runs, is said or waits. With words: only the scenes whose name has them")
    parser.add_argument("--large", action="store_true", help="with a file of 50 MB, and what it takes")
    parser.add_argument("--pictures", type=Path, help="a folder for screenshots of those scenes")
    args = parser.parse_args()
    if args.headers:
        recordings = os.pathsep.join(str(path.resolve(strict=True)) for path in args.headers)
        subprocess.run(["tools/android", "./gradlew", "--max-workers=2", ":phone:testDebugUnitTest",
                        "--tests", "*RecordedHeaderReplayTest", "--rerun"], cwd=ROOT, check=True,
                       env=dict(os.environ, AIRHAND_CHAT_HEADERS=recordings))
        return
    # Without a part, everything runs. Parts can run on several labs at the same time.
    only = [name for name in ("main", "page", "search", "typed", "lookup", "repairs", "voice", "zoom", "sideways", "player", "next", "early", "web", "files", "setup", "power", "models", "first", "name", "lists", "shop", "skills", "instructions", "map", "maps", "routes", "orchard", "press", "stay", "several", "owner", "in_step", "language", "goodbye") if getattr(args, name) not in (None, False)]
    PICTURES = args.pictures
    if PICTURES:
        PICTURES.mkdir(parents=True, exist_ok=True)
    SERIAL = SERIALS[os.environ["AIRHAND_AVD"]]
    # The same lock as the planner's scenes: two runs on one phone spoil each other, and it looks as if the app were wrong.
    shared = Path(subprocess.check_output(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"], cwd=ROOT, text=True).strip()).parent / ".local"
    shared.mkdir(exist_ok=True)
    lock_file = (shared / f"scorecard-{SERIAL}.lock").open("a")
    try:
        fcntl.flock(lock_file, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        raise SystemExit(f"Another run uses {SERIAL}")
    apk = ROOT / "phone/build/outputs/apk/debug/phone-debug.apk"
    before = shell("settings get secure enabled_accessibility_services").strip()
    night = "yes" if "yes" in shell("cmd uimode night") else "no"
    disabled = shell("locksettings get-disabled").strip()
    # The map's scenes open pages of the lab app. One left from before may lack them.
    if any("Success" not in adb("install", "-r", str(one), timeout=300) for one in (apk, ROOT / "lab/build/outputs/apk/debug/lab-debug.apk")):
        raise SystemExit("Install failed")
    try:
        # The lab counts as a phone with a keyboard of its own. The one on the screen has to come all the same.
        shell(f"pm grant {APP} android.permission.RECORD_AUDIO; settings put secure show_ime_with_hard_keyboard 1")
        service()
        if args.sideways:
            for part, move in (("drawer", "left-lab"), ("drawer-rtl", "right-lab"), ("mail", "left-lab"),
                               ("mail-dismiss", "left-lab"), ("mail-quiet", "left-lab"), ("twins", "twins-lab"),
                               ("twins-wide", "left-lab"), ("page-right", "left-lab"), ("page-left", "right-lab"),
                               ("stack", "left-lab"), ("stack-finger", "left-lab"),
                               ("stack-menu-offer", "right-lab")):
                adb("logcat", "-c")
                shell(f"am start -W -S -n dev.airhand.lab/.SwipeActivity --es scene {part}")
                wait(lambda: "SwipeActivity" in focus() and "Splash Screen" not in shell("dumpsys window windows"))
                picture(f"{part}-before")
                result = answer(move, move)
                picture(f"{part}-after")
                events = adb("logcat", "-d", "-v", "raw", "-s", "LabSwipe")
                if part == "mail-quiet":
                    check("the unmarked row takes one swipe", events.count("archived") == 1, (result, events))
                elif part.startswith("mail"):
                    check(f"{part} stays untouched", result.startswith("Refused") and "down" not in events, (result, events))
                elif part.startswith("twins"):
                    check(f"{part} front list moves without a finger",
                          "front moved" in events and "back moved" not in events and "down" not in events, (result, events))
                elif part == "stack-menu-offer":
                    check("a refused page action opens the side menu", "refused" in events and "menu open" in events, (result, events))
                elif part.startswith("stack"):
                    check(f"{part} shows the next feed", "feed 2" in events, (result, events))
                elif part.startswith("page-"):
                    check(f"{part} without a finger", "turned" in events and "down" not in events, (result, events))
                else:
                    check(f"{part} closes", "closed" in events and "row moved" not in events, (result, events))
                    feed = answer(move, move) if "closed" in events else ""
                    check(f"{part} feed stays untouched", feed.startswith("Refused"), feed)
            adb("logcat", "-c")
            shell("am start -W -S -n dev.airhand.lab/.SwipeActivity --es scene album")
            wait(lambda: "SwipeActivity" in focus() and "Splash Screen" not in shell("dumpsys window windows"))
            picture("album-before")
            for move, expected in (("album-lab", ["album"]), ("gallery-lab", ["album", "gallery"]),
                                   ("stroke-lab", ["album", "gallery", "down", "swiped"])):
                result = answer(move, move)
                events = adb("logcat", "-d", "-v", "raw", "-s", "LabSwipe").strip().splitlines()
                check(f"Vietnamese album: {move}", result and [e for e in events if not e.startswith("----")] == expected, (result, events))
            result = answer("field-lab", "field-lab")
            check("Vietnamese album: the search contains the typed words", result == "typed=true", result)
            picture("album-typed")
        if args.zoom:
            for part, extra in (("plain", ""), ("panel", "--ez panel true")):
                adb("logcat", "-c")
                shell(f"am start -W -S -n dev.airhand.lab/.MovingActivity --ei towns 0 --ez still true {extra}")
                wait(lambda: "MovingActivity" in focus() and "Splash Screen" not in shell("dumpsys window windows"))
                picture(f"zoom-{part}-before")
                result = answer("zoom-lab", "zoom-lab")
                picture(f"zoom-{part}-after")
                events = adb("logcat", "-d", "-v", "raw", "-s", "AirhandLabPage")
                check(f"zoom {part}: scale decreased without a press", "scale=0." in events and "panel pressed" not in events, events)
                check(f"zoom {part}: picture alone verified the change", result == "Changed same=true", result)
        if args.page:
            shell("input keyevent WAKEUP; wm dismiss-keyguard")
            looks()
            search_scenes()
            bubble_scenes()
        elif not only or args.main:
            scenes(not args.no_restart)
        if not only or args.search:
            search_scenes()
        if not only or args.typed:
            typed_scenes()
        if not only or args.lookup:
            lookup_scenes()
        if not only or args.repairs:
            repair_scenes()
        if not only or args.web:
            pictures_scenes()
        if not only or args.files:
            files_scenes(args.large)
        if not only or args.setup or args.models:
            model_scenes()
            shortcut_scenes()
        if not only or args.setup or args.first:
            first_steps_scenes()
        if not only or args.first:
            bubble_scenes()
        if not only or args.setup:
            permission_scenes()
        if not only or args.setup or args.power:
            power_scenes()
        if not only or args.files or args.setup:
            attachment_scenes()
        if not only or args.name:
            name_scenes()
        if not only or args.lists:
            list_scenes()
        if not only or args.shop:
            shop_scenes()
        if not only or args.skills:
            skill_scenes()
        if not only or args.instructions:
            instruction_scenes()
        if not only or args.map:
            map_scenes()
        for part in ("maps", "routes", "orchard", "press", "stay", "several", "owner"):
            if getattr(args, part) and not args.map:
                map_scenes(part)
        if not only or args.in_step:
            in_step_scenes()
        if not only or args.language:
            language_scenes()
        if not only or args.player:
            player_scenes()
        if not only or args.next:
            next_scenes()
        if not only or args.goodbye is not None:
            goodbye_scenes(args.goodbye)
        # Last: after these, dictation and the picture scenes failed on the lab.
        if not only or args.voice:
            voice_scenes()
        if not only or args.early:
            early_scenes()
    finally:
        shell(f"locksettings clear --old {PIN}")
        shell("svc wifi enable; svc data enable; settings put system font_scale 1.0; settings put global animator_duration_scale 1; cmd device_state state reset; cmd window user-rotation free")
        shell(f"cmd uimode night {night}")
        lab("off")
        lab("forget")
        shell(f"locksettings set-disabled {disabled}; settings put secure enabled_accessibility_services '{before}'")
    print("failed:", ", ".join(failed) or "none")
    sys.exit(bool(failed))


if __name__ == "__main__":
    main()
