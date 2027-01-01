"""Direct phone connectivity probe. Default to a synthetic, fully local encryption test."""
import argparse
from contextlib import ExitStack, contextmanager
from pathlib import Path
import base64
import os
import re
import subprocess
import tempfile
import time
import uuid
import zipfile

from smoke import ROOT, SERIAL, adb, check_device, is_lab, shell
from usage import DEFAULT_PLANNER, Usage, approved_limits

PACKAGE = "dev.airhand.phone.testbed"
DISPLAYS = {"wide": "2208x1840", "cover": "1080x2092"}
PROBE = PACKAGE + ".test/dev.airhand.phone.PhoneProbe"
APKS = ROOT / "phone/build/outputs/apk"
DEBUG = APKS / "debug/phone-debug.apk"
TEST = APKS / "androidTest/debug/phone-debug-androidTest.apk"
PERSONAL = APKS / "personal/phone-personal.apk"


def require(test, why):
    if not test:
        raise RuntimeError(why)


def guard():
    check_device()
    require(is_lab(), "Use an isolated lab only")
    require(shell("am", "get-current-user") == "0" and
            re.findall(r"^\s*Accounts: (\d+)$", shell("dumpsys", "account"), re.M) == ["0"],
            "Use only the signed-out lab user")
    require(shell("locksettings", "get-disabled") == "true", "Unexpected lab lock configuration")
    require(not adb("reverse", "--list") and not adb("forward", "--list"), "Remove test proxies first")


def install():
    guard()
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")
    for apk in [DEBUG, TEST]:
        require("Success" in adb("install", "-r", apk), "Install both isolated test packages")
    require(shell("run-as", PACKAGE, "pwd") == "/data/user/0/" + PACKAGE, "Wrong package")
    # A fresh install has neither folder until the app first runs.
    shell("run-as", PACKAGE, "mkdir", "-p", "no_backup", "cache")
    require(clean(), "Unexpected pre-existing key or unfinished trial. Leave it alone.")


def clean():
    files = shell("run-as", PACKAGE, "ls", "-a", "no_backup", "cache").split()
    return "trial-owner" not in files and not any(
        n.startswith("provider") and ".bin" in n or re.fullmatch(r"[0-9a-f]{32}\.(pub|sealed|(anthropic|google)\.sealed)", n)
        for n in files)


def address_constants(lines):
    """D8 interns equal strings. Check *every use*, even if Airhand shares the library literal."""
    # The app must not open a loopback connection.
    # ML Kit speech 1.0.0-beta1 and Guava 31.0.1 each parse this IPv4 constant
    # once in static initialization. Keep every other location forbidden.
    expected = {b"com.google.android.gms.internal.mlkit_genai_speech.zzfp.<clinit>:()V",
                b"com.google.common.net.InetAddresses.<clinit>:()V"}
    method = None
    for line in lines:
        if b"|[" in line:
            method = line.rsplit(b"] ", 1)[-1].strip()
        elif b"Class descriptor" in line:
            method = None
        if b"127.0.0.1" in line:
            if method not in expected or not re.search(
                    rb'\|[a-f0-9]+: const-string(?:/jumbo)? v\d+, "127\.0\.0\.1" // string@[a-f0-9]+\s*$', line):
                return False
            expected.remove(method)
    return not expected


def check_loopback(data):
    # ML Kit speech beta1 and its Guava dependency parse a numeric address in
    # two static initializers. No URL, other class or extra use is allowed.
    if b"127.0.0.1" not in data:
        return
    sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
    tools = sorted((sdk / "build-tools").glob("*/dexdump"))
    require(tools and data.count(b"127.0.0.1") == 1, "Cannot verify personal APK loopback references")
    with tempfile.TemporaryDirectory() as tmp:
        dex = Path(tmp) / "classes.dex"
        dex.write_bytes(data)
        with subprocess.Popen([tools[-1], "-d", dex], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
            safe = address_constants(proc.stdout)
            if not safe:
                proc.terminate()
            require(proc.wait(timeout=30) == 0 and safe, "Unexpected loopback reference in personal APK")


def audit_apks():
    for apk in [DEBUG, TEST, PERSONAL]:
        with zipfile.ZipFile(apk) as archive:
            for filename in archive.namelist():
                data = archive.read(filename)
                check_content(data)
                if apk == PERSONAL and filename.endswith(".dex"):
                    for token in [b"PhoneProbe;", b"TrialAccess;", b"Airhand_Lab", b"emulator-5582", b"emulator-5586", b"emulator-5590", b"emulator-5594",
                                  b"10.0.2.2", b"dev.airhand.phone.testbed", b"FoldListenActivity;"]:
                        require(token not in data, "Test-only route or bridge present in personal APK")
                    check_loopback(data)


def check_content(blob, key=None):
    # Never print or serialize a matched credential or log line.
    if key is not None:
        require(key not in blob and key.decode("ascii").encode("utf-16le") not in blob,
                "Credential audit failed")
    require(not re.search(rb"(?<![A-Za-z0-9])(?:sk-(?:proj-)?[A-Za-z0-9_-]{30,}|AQ\.[A-Za-z0-9_-]{40,}|AIza[A-Za-z0-9_-]{35})", blob),
            "Possible embedded API credential")


def audit_after(nonce, live, anthropic=False):
    if live:
        from planner import live_key
        key = live_key(True).encode("ascii")
    else:
        key = ("sk-" + nonce).encode("ascii")
    keys = [key]
    if live and anthropic:
        # A Claude planner's key was installed too. Read inside this process only, never printed.
        from compare_engines import provider_key
        keys.append(provider_key("anthropic").encode("ascii"))
    for cmd in [["logcat", "-b", "all", "-d"], *[["settings", "list", name]
                for name in ("system", "global", "secure")]]:
        blob = subprocess.check_output(["adb", "-s", SERIAL, "shell", *cmd],
                                       timeout=18, stderr=subprocess.DEVNULL)
        for one in keys:
            check_content(blob, one)
    for apk in [DEBUG, TEST, PERSONAL]:
        with zipfile.ZipFile(apk) as archive:
            for filename in archive.namelist():
                for one in keys:
                    check_content(archive.read(filename), one)


def instrument(case, nonce):
    return ["adb", "-s", SERIAL, "shell", "am", "instrument", "-w",
            "-e", "case", case, "-e", "nonce", nonce, PROBE]


def results(raw):
    return dict(re.findall(r"^INSTRUMENTATION_RESULT: ([a-z]+)=([^\r\n]*)", raw, re.M))


def check_ok(fields, raw, expected):
    require(fields.get("passed") == expected and "INSTRUMENTATION_CODE: -1" in raw,
            "The isolated Android test failed")


def offer(child, nonce):
    deadline = time.monotonic() + 45  # Local speech synthesis precedes the offer.
    while child.poll() is None and time.monotonic() < deadline:
        result = subprocess.run(["adb", "-s", SERIAL, "exec-out", "run-as", PACKAGE,
                                 "cat", "cache/" + nonce + ".pub"],
                                capture_output=True, timeout=4)
        if len(result.stdout) > 500 and re.fullmatch(rb"[A-Za-z0-9+/=]+", result.stdout):
            require(len(base64.b64decode(result.stdout, validate=True)) == 422,
                    "Unexpected ephemeral public key")
            return result.stdout
        time.sleep(.2)
    raise RuntimeError("No fresh public key from the guarded test")


def envelope(mode, nonce, public):
    # Never put the credential in Python arguments, logs, an environment variable or a file.
    safe = {k: os.environ[k] for k in ("PATH", "HOME", "TMPDIR") if k in os.environ}
    wrapped = subprocess.run(["node", str(ROOT / "tools/phone_envelope.mjs"), mode, nonce],
                             input=public, capture_output=True, env=safe, timeout=37)
    require(wrapped.returncode == 0 and len(wrapped.stdout) == 384, "Unable to seal the credential")
    return wrapped.stdout


def settle(ledger, nonce, fields):
    match = re.fullmatch(r"1,(\d+),(\d+),(\d+)", fields.get("usage", ""))
    if match is None:
        return False
    inputs, outputs, duration = map(int, match.groups())
    if not (0 < inputs <= 272000 and 0 <= outputs <= 768):
        return False
    amount = ledger.settle(nonce, {"input_tokens": inputs, "output_tokens": outputs,
                                  "input_tokens_details": {"cache_write_tokens": inputs}})
    print(f"One direct decision · {inputs} in · {outputs} out · {duration} ms · up to USD {amount/1e6:.6f}")
    return True


SERVICE = "enabled_accessibility_services"
MIC = "android.permission.RECORD_AUDIO"


def get(key):
    return shell("settings", "get", "secure", key)


def microphone():
    return MIC + ": granted=true" in shell("dumpsys", "package", PACKAGE)


def no_outgoing():
    for box in ["sent", "outbox"]:
        require(shell("content", "query", "--uri", "content://sms/" + box, "--projection", "_id")
                == "No result found.", "Expected empty SMS sent and outbox")


@contextmanager
def controls(audio=True):
    guard()
    before, master, granted = get(SERVICE), get("accessibility_enabled"), microphone()
    require(before in ("dev.airhand/.ControlService", "dev.airhand/dev.airhand.ControlService", "null")
            and master in ("0", "1"), "Unexpected accessibility configuration")
    require(shell("cmd", "role", "get-role-holders", "android.app.role.SMS")
            == "com.google.android.apps.messaging", "Expected lab Messages")
    no_outgoing()
    try:
        if audio and not granted:
            shell("pm", "grant", PACKAGE, MIC)
            require(microphone(), "Test audio permission unavailable")
        yield
    finally:
        if get(SERVICE) != before:
            shell("settings", "put", "secure", SERVICE, before)
        if get("accessibility_enabled") != master:
            shell("settings", "put", "secure", "accessibility_enabled", master)
        if not granted and microphone():
            shell("pm", "revoke", PACKAGE, MIC)
        require(get(SERVICE) == before and get("accessibility_enabled") == master and
                microphone() == granted, "Unrestored lab permissions")
        no_outgoing()
        print("Restored lab permissions. SMS Sent and Outbox empty.")


def trial(live=False):
    audit_apks()
    install()
    run_once(live)


def stop_probe(child):
    if child.poll() is None:
        # Stopping the local adb client alone can leave instrumentation waiting for a reply.
        try:
            child.terminate()
            child.wait(timeout=5)
        finally:
            guard()
            shell("am", "force-stop", PACKAGE)


def cleanup_trial(nonce):
    if not clean():
        guard()
        cleanup = subprocess.check_output(instrument("cleanup", nonce), text=True, timeout=15)
        check_ok(results(cleanup), cleanup, "cleanup")
    require(clean(), "Temporary credential removal unconfirmed")
    print("Lab credential, ownership marker and exchange files absent")


def scan_trial(nonce, live, anthropic=False):
    if anthropic:
        audit_after(nonce, live, True)
    else:
        audit_after(nonce, live)
    print("Credential scan passed for all three APKs, available log buffers and Android settings")


def run_once(live):
    nonce = uuid.uuid4().hex
    mode = "direct" if live else "envelope"
    ledger = Usage() if live else None
    args = instrument(mode, nonce)
    with ExitStack() as cleanup:
        if ledger:
            cleanup.callback(ledger.db.close)
        cleanup.callback(scan_trial, nonce, live)
        cleanup.callback(cleanup_trial, nonce)
        child = subprocess.Popen(args, stdout=subprocess.PIPE,
                                 stderr=subprocess.DEVNULL, text=True)
        cleanup.callback(stop_probe, child)
        public = offer(child, nonce)
        guard()
        sealed = envelope(mode, nonce, public)
        require(child.poll() is None, "Expired test offer")
        if ledger:
            ledger.reserve(nonce, nonce, approved_limits(), model=DEFAULT_PLANNER)
        written = subprocess.run(["adb", "-s", SERIAL, "exec-in", "run-as", PACKAGE, "tee",
                                  "cache/" + nonce + ".sealed"], input=sealed, capture_output=True, timeout=8)
        require(written.returncode == 0, "Transfer failed")
        raw, _ = child.communicate(timeout=65)
        check_single(ledger, nonce, mode, raw, live)
    print("PASS", mode, "· expired session refused · no adb port forwarding")


def check_single(ledger, nonce, case, raw, live):
    fields = results(raw)
    if live and not settle(ledger, nonce, fields):
        print("No confirmed usage. Full reservation retained.")
    if "failure" in fields and re.fullmatch(r"[a-zA-Z0-9 .]+", fields["failure"]):
        print("Test failure location", fields["failure"][:160])
    if fields.get("blocked") in (
            "OpenAI timed out. No automatic retry.",
            "The internet connection failed. No automatic retry.",
            "OpenAI couldn’t complete the request.",
            "OpenAI declined this key. Check project access.",
            "OpenAI rate or usage limit reached."):
        print(fields["blocked"])
    check_ok(fields, raw, case)
    require(fields.get("expired") == "refused" and fields.get("cleanup") == "removed",
            "Incomplete access check")
    require(not live or fields.get("verified") == "place-and-locality", "Unverified place")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--live", action="store_true", help="Approved paid trial")
    args = parser.parse_args()
    try:
        trial(args.live)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as problem:
        raise SystemExit(str(problem) if isinstance(problem, RuntimeError)
                         else "Phone trial stopped · " + type(problem).__name__) from None
