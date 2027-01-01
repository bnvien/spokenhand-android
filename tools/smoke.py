"""Exercise the installed apps through Android's UI in the dedicated throwaway AVD."""
import datetime
import json
import os
from pathlib import Path
import subprocess
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
AVD = os.environ.get("AIRHAND_AVD", "Airhand_Lab")
DEVICES = {"Airhand_Test": "emulator-5584", "Airhand_Lab": "emulator-5582", "Airhand_Lab2": "emulator-5586",
           "Airhand_Lab3": "emulator-5590", "Airhand_Lab4": "emulator-5594"}
# Use these signed-out labs for tests. Airhand_Test is reserved for interactive trials.
LABS = ("Airhand_Lab", "Airhand_Lab2", "Airhand_Lab3", "Airhand_Lab4")
if AVD not in DEVICES:
    raise RuntimeError("Choose Airhand_Test, Airhand_Lab, Airhand_Lab2, Airhand_Lab3 or Airhand_Lab4")
SERIAL = DEVICES[AVD]


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *map(str, args)], text=True).strip()


def shell(*args):
    return adb("shell", *args)


def is_lab():
    """True only for a signed-out lab name on its own port."""
    return AVD in LABS and SERIAL == DEVICES[AVD]


def check_device(*, interactive=False):
    allowed = ("Airhand_Test",) if interactive else LABS
    if AVD not in allowed or SERIAL != DEVICES[AVD]:
        raise RuntimeError(f"This experiment requires the dedicated {' or '.join(allowed)} emulator")
    if shell("getprop", "ro.boot.qemu.avd_name") != AVD:
        raise RuntimeError(f"Expected the dedicated {AVD} emulator on {SERIAL}")
    if shell("getprop", "sys.boot_completed") != "1":
        raise RuntimeError("Wait for boot to finish")


def install():
    enabled = shell("settings", "get", "secure", "enabled_accessibility_services")
    component = "dev.airhand/.ControlService"
    if enabled not in ("", "null", component, "dev.airhand/dev.airhand.ControlService"):
        raise RuntimeError("Unexpected accessibility settings. Use an isolated AVD.")
    for module in ["lab", "app"]:
        print(adb("install", "-r", ROOT / module / f"build/outputs/apk/debug/{module}-debug.apk"))
    shell("settings", "put", "secure", "enabled_accessibility_services", component)
    shell("settings", "put", "secure", "accessibility_enabled", "1")


def saved(title):
    tree = ET.fromstring(shell("run-as", "dev.airhand.lab", "cat", f"shared_prefs/{title}.xml"))
    return {item.get("name"): item.text for item in tree}


def run_suite(posture, replay=False):
    shell("cmd", "device_state", "state", str(posture))
    expected = {0: "1080x2092", 2: "2208x1840"}[posture]
    deadline = time.monotonic() + 10
    while expected not in shell("wm", "size"):
        if time.monotonic() > deadline:
            raise RuntimeError(f"Emulator did not reach {expected}")
        time.sleep(0.2)
    time.sleep(0.5)
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    title = "Check" + str(int(time.time()))
    print(shell("wm", "size"))
    args = ["-e", "planner", "replay"] if replay else []
    report = shell("am", "instrument", "-w", "-e", "title", title, *args,
                   "dev.airhand.lab.test/dev.airhand.lab.Checks")
    print(report)
    if "suite=PASS" not in report or "INSTRUMENTATION_CODE: -1" not in report:
        raise RuntimeError("Android UI checks failed")
    data = saved(title)
    tasks = json.loads(data["tasks"])
    assert tasks == [title], "Only the requested task should exist, including after interruption"
    tomorrow = datetime.date.fromisoformat(shell("date", "+%Y-%m-%d")) + datetime.timedelta(days=1)
    assert data["due" + str(tasks.index(title))] == str(tomorrow)
    print("PASS independent storage check")


if __name__ == "__main__":
    check_device()
    install()
    print(adb("install", "-r", ROOT / "lab/build/outputs/apk/androidTest/debug/lab-debug-androidTest.apk"))
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event
    import planner
    ready = Event()
    with ThreadPoolExecutor(max_workers=1) as pool:
        bridge = pool.submit(planner.serve, timeout=28, ready=ready)
        if not ready.wait(4):
            raise RuntimeError("Replay startup failed")
        run_suite(2, replay=True)
        assert bridge.result() == 3
    run_suite(0)
