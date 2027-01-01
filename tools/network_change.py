#!/usr/bin/env python3
"""A real change of network during a lookup, on the lab emulator 5582. Free: nothing reaches a provider.

Build first:  tools/android ./gradlew :phone:assembleDebug :phone:assembleDebugAndroidTest
Run:          tools/android python3 tools/network_change.py

A small server on this Mac stands in for the provider. The phone probe sends every connection to it and trusts only its
certificate, made anew for each run. The first try of each question is slow; the probe then switches Wi-Fi off, with
mobile data on or off, or stops. Prints times, counts and invented words only.
"""
import base64
import collections
import json
import re
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SERIAL, AVD = "emulator-5582", "Airhand_Lab"
PROBE = "dev.airhand.phone.testbed.test/dev.airhand.phone.PhoneProbe"
HOST = "api.openai.com"
SLOW = {"stop_second"}


def adb(*args, timeout=120):
    return subprocess.run(["adb", "-s", SERIAL, *map(str, args)], capture_output=True, text=True, timeout=timeout,
                          check=True).stdout.strip()


class Provider:
    def __init__(self, folder):
        self.cert, key = folder / "cert.pem", folder / "key.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-keyout", key, "-out",
                        self.cert, "-subj", f"/CN={HOST}", "-addext", f"subjectAltName=DNS:{HOST}"], check=True, capture_output=True)
        self.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.tls.load_cert_chain(self.cert, key)
        self.asked, self.reached, self.problems = collections.defaultdict(list), 0, collections.Counter()
        self.listener = socket.create_server(("127.0.0.1", 0))
        self.port = self.listener.getsockname()[1]
        threading.Thread(target=self.accept, daemon=True).start()

    def accept(self):
        while True:
            raw, peer = self.listener.accept()
            threading.Thread(target=self.serve, args=(raw, peer[1]), daemon=True).start()

    @staticmethod
    def head(stream):
        lines = []
        while (line := stream.readline().strip()):
            lines.append(line.decode())
        return lines

    def serve(self, raw, peer):
        try:
            # Unbuffered: what follows the empty line belongs to TLS.
            head = b""
            while not head.endswith(b"\r\n\r\n"):
                if not (byte := raw.recv(1)):
                    return
                head += byte
            self.reached += 1
            if not head.startswith(b"CONNECT " + HOST.encode()):
                return raw.close()
            raw.sendall(b"HTTP/1.1 200 OK\r\n\r\n")
            with self.tls.wrap_socket(raw, server_side=True) as line, line.makefile("rb") as stream:
                while (head := self.head(stream)):
                    size = next((int(h.split(":")[1]) for h in head if h.lower().startswith("content-length")), 0)
                    if not self.answer(line, stream.read(size), peer):
                        return
        except OSError as problem:
            self.problems[type(problem).__name__ + " " + str(problem)[:120]] += 1

    def answer(self, line, body, peer):
        request = json.loads(body)
        name = re.search(r"Lab question (\w+)", request["input"])[1]
        tries = self.asked[name]
        tries.append((peer, body, time.monotonic()))
        stream, first = bool(request.get("stream")), len(tries) == 1
        kind = "text/event-stream" if stream else "application/json"
        line.sendall(f"HTTP/1.1 200 OK\r\nContent-Type: {kind}\r\nTransfer-Encoding: chunked\r\n\r\n".encode())

        def send(text):
            line.sendall(f"{len(text.encode()):x}\r\n{text}\r\n".encode())

        def event(data):
            send(f"data: {json.dumps(data)}\n\n")

        def tool(i):
            event({"type": "response.output_item.done", "item": {"id": f"ws{i}", "type": "web_search_call", "status": "completed",
                                                                 "action": {"type": "search"}}})
        if first or name in SLOW:
            if stream:
                event({"type": "response.output_item.added", "item": {"id": "old", "type": "message", "role": "assistant"}})
                event({"type": "response.output_text.delta", "item_id": "old", "delta": "OLD summary\nOLD answer"})
            for i in range(55):
                if name == "cut" and i == 4:
                    line.shutdown(socket.SHUT_RDWR)
                    return False
                time.sleep(1)
                tool(i) if stream else send(" ")
            return False
        if stream:
            for i in range(8):
                time.sleep(1)
                tool(i)
        search = {"id": "ws", "type": "web_search_call", "status": "completed", "action": {"type": "search"}}
        words = {"type": "output_text", "text": "NEW summary\nNEW answer" if stream else "NEW answer", "annotations": []}
        response = {"id": "r", "status": "completed", "service_tier": request["service_tier"],
                    "usage": {"input_tokens": 100, "output_tokens": 10},
                    "output": [search, {"id": "new", "type": "message", "role": "assistant", "content": [words]}]}
        event({"type": "response.completed", "response": response}) if stream else send(json.dumps(response))
        line.sendall(b"0\r\n\r\n")
        return True


def main():
    if adb("shell", "getprop", "ro.boot.qemu.avd_name") != AVD:
        raise SystemExit("Not the lab emulator")
    for apk in ("debug/phone-debug.apk", "androidTest/debug/phone-debug-androidTest.apk"):
        adb("install", "-r", "-t", ROOT / "phone/build/outputs/apk" / apk, timeout=300)
    # Android 17 keeps apps from addresses on the local network, and this Mac is one. Only the test app can ask for this.
    adb("shell", "pm", "grant", PROBE.split(".test/")[0], "android.permission.ACCESS_LOCAL_NETWORK")
    with tempfile.TemporaryDirectory() as folder:
        provider = Provider(Path(folder))
        cert = base64.urlsafe_b64encode(ssl.PEM_cert_to_DER_cert(provider.cert.read_text())).decode()
        out = adb("shell", "am", "instrument", "-w", "-r", "-e", "case", "research-network", "-e", "port", provider.port,
                  "-e", "cert", f"'{cert}'", PROBE, timeout=600)
    failed = []

    def expect(name, ok, what):
        if not ok:
            failed.append(f"{name}: {what}")

    print("connections", provider.reached, dict(provider.problems), *re.findall(r"INSTRUMENTATION_RESULT: ((?:open|kind)=.*)", out))
    results = {k: json.loads(v) for k, v in re.findall(r"INSTRUMENTATION_RESULT: net_(\w+)=(.*)", out)}
    for name, r in results.items():
        tries = provider.asked[name]
        gap = round(tries[1][2] - tries[0][2], 1) if len(tries) > 1 else None
        print(name, json.dumps({**r, "asked": len(tries), "second_after_s": gap}))
        expect(name, len({t[1] for t in tries}) == 1, "not the same question")
        expect(name, len({t[0] for t in tries}) == len(tries), "a connection was used twice")
        expect(name, "OLD" not in r["answer"], "words of the lost answer")
        good = name in ("deep", "light", "cut", "later")
        expect(name, len(tries) == (2 if good or name == "stop_second" else 1), "count of tries")
        expect(name, ("NEW answer" in r["answer"]) == good, "answer")
        if name in ("deep", "light", "later"):
            expect(name, r["from"] == "wifi" and r["to"] == "mobile", "network")
        if name == "none":
            expect(name, r["after_change_ms"] < 8_000, "too late")
        if name in ("stop", "stop_second"):
            expect(name, r["after_stop_ms"] < 500, "too late")
    expect("run", set(results) == {"deep", "light", "cut", "later", "none", "stop", "stop_second"} and "INSTRUMENTATION_CODE: -1" in out,
           " ".join(re.findall(r"failure=(.*)", out)) or out[-300:])
    print("\n".join(["FAILED", *failed]) if failed else "network change passed")
    return bool(failed)


if __name__ == "__main__":
    sys.exit(main())
