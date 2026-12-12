#!/usr/bin/env python3
"""Install and exercise the demo app on a real phone: a local one over USB or a Google Cloud Device Streaming one.

On the phone it:
  * (optional) installs a debug APK without a model and screenshots the "no model" screen
  * installs the debug APK, cold-starts it (the first launch copies the bundled model) and waits for VNMT_READY
  * runs a test file through the app's debug hook and collects every VNMT_RESULT
  * takes screenshots of the main states and pages, in light and dark, with the keyboard open and in landscape
  * records PSS, thermal status and a warm restart
  * (optional) smoke-tests a release APK: launch, type, translate, read the result from the screen
and finally uninstalls the app; a cloud session is always cancelled, also on errors and SIGTERM.

The debug hook (`--es vnmt.cases`) only exists in debug builds. Cloud runs need a service-account key in
GOOGLE_APPLICATION_CREDENTIALS (or --key) with Device Streaming access and the packages of requirements.txt.

  # a phone on USB
  python tools/cloud/run_device.py --serial <adb serial> --apk app/build/outputs/apk/debug/app-debug.apk \\
      --cases tools/cloud/cases.tsv --out build/cloud/usb1
  # a cloud phone (Galaxy S24)
  python tools/cloud/run_device.py --device e1q --android 36 --apk app/build/outputs/apk/debug/app-debug.apk \\
      --cases tools/cloud/cases.tsv --out build/cloud/run1
"""

import argparse
import json
import os
import re
import signal
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

API = "https://devicestreaming.googleapis.com/v1/"
PKG = "ai.skimlingo.app"
ACTIVITY = f"{PKG}/ai.voxnexus.mt.demo.MainActivity"
FILES_DIR = f"/sdcard/Android/data/{PKG}/files"
TERMINAL = {"FINISHED", "EXPIRED", "UNAVAILABLE", "ERROR"}
HERE = Path(__file__).resolve().parent
ARGS = None


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


class Session:
    """One Device Streaming session: create, wait until ACTIVE, cancel."""

    def __init__(self, key, out):
        from google.auth.transport.requests import AuthorizedSession
        from google.oauth2 import service_account
        self.cred = service_account.Credentials.from_service_account_file(
            key, scopes=["https://www.googleapis.com/auth/cloud-platform"])
        self.api = AuthorizedSession(self.cred)
        self.project = self.cred.project_id
        self.out = out
        self.name = None

    def active_count(self):
        r = self.api.get(API + f"projects/{self.project}/deviceSessions", timeout=60)
        r.raise_for_status()
        sessions = r.json().get("deviceSessions", [])
        return sum(1 for s in sessions if s.get("state") not in TERMINAL)

    def create(self, model, version, ttl):
        body = {"androidDevice": {"androidModelId": model, "androidVersionId": version}, "ttl": f"{ttl}s"}
        r = self.api.post(API + f"projects/{self.project}/deviceSessions", json=body, timeout=60)
        r.raise_for_status()
        self.name = r.json()["name"]
        (self.out / "session.json").write_text(json.dumps(r.json(), indent=1))
        log(f"session {self.name} requested ({model}/{version})")
        for _ in range(240):
            s = self.api.get(API + self.name, timeout=30).json()
            state = s.get("state")
            if state == "ACTIVE":
                (self.out / "session.json").write_text(json.dumps(s, indent=1))
                log("session ACTIVE")
                return
            if state in TERMINAL:
                raise RuntimeError(f"session ended in state {state}: {s.get('stateHistories', '')}")
            time.sleep(5)
        raise RuntimeError("session did not become ACTIVE in 20 min")

    def cancel(self):
        if not self.name:
            return
        result = {"session": self.name}
        try:
            r = self.api.post(API + self.name + ":cancel", json={}, timeout=60)
            result["cancel_status"] = r.status_code
            for _ in range(24):
                state = self.api.get(API + self.name, timeout=30).json().get("state")
                result["final_state"] = state
                if state in TERMINAL:
                    break
                time.sleep(5)
        except Exception as e:  # keep going: the session TTL ends it anyway
            result["error"] = repr(e)
        (self.out / "cleanup.json").write_text(json.dumps(result, indent=1))
        log(f"session cancel: {result}")
        self.name = None


class Device:
    def __init__(self, adb, port, out):
        self.adb = [adb] + (["-P", str(port)] if port else [])
        self.out = out
        self.serial = None

    def run(self, *args, check=True, timeout=600, binary=False):
        cmd = self.adb + (["-s", self.serial] if self.serial else []) + list(args)
        r = subprocess.run(cmd, capture_output=True, timeout=timeout)
        if check and r.returncode != 0:
            raise RuntimeError(f"{' '.join(args)} failed: {r.stderr.decode(errors='replace')}")
        return r.stdout if binary else r.stdout.decode("utf-8", errors="replace")

    def shell(self, cmd, **kw):
        return self.run("shell", cmd, **kw)

    def screenshot(self, name):
        png = self.run("exec-out", "screencap -p", binary=True)
        (self.out / "screens").mkdir(exist_ok=True)
        (self.out / "screens" / f"{name}.png").write_bytes(png)
        log(f"screenshot {name}")

    def ui_nodes(self):
        self.shell("uiautomator dump /sdcard/vnmt-ui.xml", check=False, timeout=60)
        xml = self.shell("cat /sdcard/vnmt-ui.xml", check=False)
        try:
            return list(ET.fromstring(xml[xml.find("<"):]).iter("node"))
        except ET.ParseError:
            return []

    def find(self, tag, tries=5):
        for _ in range(tries):
            for node in self.ui_nodes():
                if node.get("resource-id") == tag:
                    return node
            time.sleep(1)
        return None

    def tap(self, tag):
        """Taps the centre of the view whose resource-id is the Compose test tag, scrolling down to find it."""
        node = self.reveal(tag)
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        self.shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
        time.sleep(1.0)

    def reveal(self, tag):
        """Scrolls down until the view whose resource-id is the Compose test tag is on screen; returns its node."""
        node = self.find(tag, tries=2)
        for _ in range(4):
            if node is not None:
                break
            size = re.findall(r"(\d+)x(\d+)", self.shell("wm size", check=False))
            w, h = (int(size[-1][0]), int(size[-1][1])) if size else (1080, 2340)
            self.shell(f"input swipe {w // 2} {h * 7 // 10} {w // 2} {h * 3 // 10} 300")
            time.sleep(1.0)
            node = self.find(tag, tries=1)
        if node is None:
            raise RuntimeError(f"view {tag} not found")
        return node

    def back(self):
        self.shell("input keyevent KEYCODE_BACK")
        time.sleep(1.0)

    def vnmt_lines(self):
        return [line for line in self.shell("logcat -d -v raw -s VNMT:*", timeout=120).splitlines()
                if line.startswith("VNMT_") or line.startswith("warm-up")]

    def wait_for(self, prefix, timeout):
        t0 = time.time()
        while time.time() - t0 < timeout:
            for line in self.vnmt_lines():
                if line.startswith(prefix) or line.startswith("VNMT_FAILED"):
                    return line
            time.sleep(1)
        raise RuntimeError(f"timed out waiting for {prefix}")

    def cold_start(self):
        self.shell(f"am force-stop {PKG}", check=False)
        self.shell("logcat -c", check=False)
        self.shell(f"am start -W -n {ACTIVITY}")

    def install(self, apk):
        t0 = time.time()
        self.run("install", "-r", apk, timeout=1800)
        return round(time.time() - t0, 1)


def start_forwarder(session, key, port, out, ttl):
    """Starts the forwarder with an `adb` on PATH that talks to our own adb server."""
    bindir = out / "bin"
    bindir.mkdir(exist_ok=True)
    wrapper = bindir / "adb"
    wrapper.write_text(f'#!/bin/sh\nexec "{ARGS.adb}" -P {port} "$@"\n')
    wrapper.chmod(0o755)
    env = dict(os.environ, PATH=f"{bindir}:{os.environ['PATH']}", GOOGLE_APPLICATION_CREDENTIALS=key)
    flog = open(out / "forwarder.log", "w")
    proc = subprocess.Popen(
        [sys.executable, str(HERE / "vendor" / "demo_adb_forwarder.py"),
         "--device_session", session.name, "--ttl", str(ttl - 60)],
        stdout=flog, stderr=subprocess.STDOUT, env=env)
    for _ in range(90):
        m = re.search(r"listening on\s+localhost:(\d+)", (out / "forwarder.log").read_text(errors="replace"))
        if m:
            return proc, f"localhost:{m[1]}"
        if proc.poll() is not None:
            break
        time.sleep(2)
    raise RuntimeError("forwarder did not start, see forwarder.log")


def device_info(dev):
    props = {"model": "ro.product.model", "device": "ro.product.device", "soc": "ro.soc.model",
             "android": "ro.build.version.release", "sdk": "ro.build.version.sdk", "serial": "ro.serialno",
             "abi": "ro.product.cpu.abi"}
    info = {k: dev.shell(f"getprop {p}").strip() for k, p in props.items()}
    info["thermal_before"] = thermal(dev)
    return info


def thermal(dev):
    return re.findall(r"Thermal Status: (\d+)", dev.shell("dumpsys thermalservice", check=False))[:1]


def no_model_screens(dev, apk):
    """A debug APK built with -PvoxnexusMt.model= : the first screen asks for a model."""
    dev.install(apk)
    dev.cold_start()
    time.sleep(4)
    dev.screenshot("00-no-model")
    if dev.find("vnmt.import") is None:
        raise RuntimeError("no-model APK: the import button is missing")
    dev.tap("vnmt.about")
    dev.reveal("vnmt.privacy")
    dev.screenshot("00b-no-model-privacy")
    dev.run("uninstall", PKG, check=False)


def main_flow(dev, out, info):
    info["install_s"] = dev.install(ARGS.apk)
    log(f"installed in {info['install_s']} s")

    # cold start: the first launch copies the model out of the APK
    dev.cold_start()
    time.sleep(0.6)
    dev.screenshot("01-preparing")
    ready = dev.wait_for("VNMT_READY", 300)
    log(f"cold start: {ready}")
    if not ready.startswith("VNMT_READY"):
        raise RuntimeError("model failed to load")
    info["cold_ready"] = json.loads(ready.split(" ", 1)[1])
    time.sleep(1)
    dev.screenshot("02-ready-light")

    # test cases through the app's own translate path
    dev.run("push", ARGS.cases, f"{FILES_DIR}/cases.tsv")
    cases = [line for line in Path(ARGS.cases).read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    by_id = {line.split("\t")[0]: line for line in cases}
    dev.shell("logcat -c", check=False)
    dev.shell(f"am start -n {ACTIVITY} --es vnmt.cases cases.tsv")
    done = dev.wait_for("VNMT_DONE", 900)
    results = [json.loads(line.split(" ", 1)[1]) for line in dev.vnmt_lines() if line.startswith("VNMT_RESULT")]
    with open(out / "results.jsonl", "w", encoding="utf-8") as f:
        for r in results:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    log(f"{len(results)} results, {done}")

    # a fresh install starts light whatever the system theme is; the theme button switches
    for name, case_id in (("03-zh2en-light", "zh2en_subway"), ("04-en2zh-light", "en2zh_meeting")):
        if case_id in by_id:
            (out / f"{case_id}.tsv").write_text(by_id[case_id] + "\n", encoding="utf-8")
            dev.run("push", str(out / f"{case_id}.tsv"), f"{FILES_DIR}/one.tsv")
            dev.shell("logcat -c", check=False)
            dev.shell(f"am start -n {ACTIVITY} --es vnmt.cases one.tsv")
            dev.wait_for("VNMT_DONE", 120)
            time.sleep(1)
            dev.screenshot(name)
    dev.tap("vnmt.to")
    dev.screenshot("05-picker-light")
    dev.back()
    dev.tap("vnmt.theme")
    dev.screenshot("06-en2zh-dark")
    dev.tap("vnmt.from")
    dev.screenshot("07-picker-dark")
    dev.back()
    dev.tap("vnmt.about")
    dev.screenshot("08-about-dark")
    dev.tap("vnmt.licenses")
    dev.screenshot("09-licenses-dark")
    dev.back()
    dev.reveal("vnmt.privacy")
    dev.screenshot("08a-about-privacy-dark")
    dev.back()
    dev.tap("vnmt.theme")
    # keyboard open
    dev.tap("vnmt.input")
    time.sleep(1.5)
    dev.screenshot("10-keyboard-light")
    dev.back()
    # landscape
    dev.shell("settings put system accelerometer_rotation 0", check=False)
    dev.shell("settings put system user_rotation 1", check=False)
    time.sleep(2.5)
    dev.screenshot("11-landscape-light")
    dev.shell("settings put system user_rotation 0", check=False)
    time.sleep(1.5)

    meminfo = dev.shell(f"dumpsys meminfo {PKG}", check=False)
    (out / "meminfo.txt").write_text(meminfo)
    m = re.search(r"TOTAL PSS:\s+(\d+)", meminfo) or re.search(r"TOTAL\s+(\d+)", meminfo)
    info["pss_kb"] = int(m[1]) if m else None

    # warm restart: the model is already in private storage
    dev.cold_start()
    warm = dev.wait_for("VNMT_READY", 120)
    info["warm_ready"] = json.loads(warm.split(" ", 1)[1]) if warm.startswith("VNMT_READY") else warm
    log(f"warm start: {warm}")

    # Traditional Chinese UI through the per-app language setting (Android 13 and later)
    if info.get("sdk", "0").isdigit() and int(info["sdk"]) >= 33:
        dev.shell(f"cmd locale set-app-locales {PKG} --locales zh-TW", check=False)
        dev.cold_start()
        dev.wait_for("VNMT_READY", 120)
        time.sleep(1)
        dev.screenshot("11b-zh-hant-light")
        dev.tap("vnmt.to")
        dev.screenshot("11c-picker-zh-hant")
        dev.back()
        dev.shell(f"cmd locale set-app-locales {PKG} --locales ''", check=False)

    # the system's App info page shows the launcher icon as the phone renders it
    dev.shell(f"am start -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:{PKG}", check=False)
    time.sleep(2)
    dev.screenshot("12-app-info")
    dev.shell("input keyevent KEYCODE_HOME", check=False)
    logcat = dev.shell("logcat -d -v threadtime -s VNMT:* voxnexus-mt:* AndroidRuntime:* DEBUG:*", check=False)
    (out / "logcat.txt").write_text(logcat)
    if not ARGS.keep:
        dev.run("uninstall", PKG, check=False)
    return results


def release_smoke(dev, out, info):
    """Release APK (R8): the model loads, the warm-up runs and one typed sentence gets translated."""
    dev.install(ARGS.release_apk)
    dev.cold_start()
    ready = dev.wait_for("VNMT_READY", 300)
    if not ready.startswith("VNMT_READY"):
        raise RuntimeError(f"release APK: {ready}")
    warm = [line for line in dev.vnmt_lines() if line.startswith("warm-up")]
    dev.tap("vnmt.input")
    dev.shell("input text 'Good%smorning,%severyone.'")
    dev.back()                      # hide the keyboard
    dev.tap("vnmt.translate")
    time.sleep(3)
    node = dev.find("vnmt.output")
    text = node.get("text") if node is not None else None
    dev.screenshot("13-release")
    info["release"] = {"ready": json.loads(ready.split(" ", 1)[1]), "warm_up": warm, "output": text}
    log(f"release smoke: output {text!r}, {warm}")
    dev.run("uninstall", PKG, check=False)
    if not text:
        raise RuntimeError("release APK: no translation on screen")


def exercise(dev, out):
    info = device_info(dev)
    log(f"device {info}")
    dev.shell("input keyevent KEYCODE_WAKEUP", check=False)
    dev.shell("wm dismiss-keyguard", check=False)
    old_timeout = dev.shell("settings get system screen_off_timeout", check=False).strip()
    old_rotation = dev.shell("settings get system accelerometer_rotation", check=False).strip()
    dev.shell("settings put system screen_off_timeout 1800000", check=False)
    dev.shell("svc power stayon true", check=False)
    try:
        if ARGS.no_model_apk:
            no_model_screens(dev, ARGS.no_model_apk)
        results = main_flow(dev, out, info)
        if ARGS.release_apk:
            release_smoke(dev, out, info)
    finally:
        info["thermal_after"] = thermal(dev)
        crash = dev.shell("logcat -b crash -d", check=False)
        (out / "crash.txt").write_text(crash)
        # other processes may crash on a shared phone; only this app's crashes count
        info["crash_lines"] = len([line for line in crash.splitlines() if PKG in line])
        dev.shell("svc power stayon false", check=False)
        if old_timeout.isdigit():
            dev.shell(f"settings put system screen_off_timeout {old_timeout}", check=False)
        if old_rotation.isdigit():
            dev.shell(f"settings put system accelerometer_rotation {old_rotation}", check=False)
        (out / "device.json").write_text(json.dumps(info, indent=1, ensure_ascii=False))
    return results


def run_cloud(out, dev):
    key = ARGS.key or os.environ.get("GOOGLE_APPLICATION_CREDENTIALS")
    if not key:
        sys.exit("set GOOGLE_APPLICATION_CREDENTIALS or pass --key")
    session = Session(key, out)
    fwd = None
    try:
        deadline = time.time() + ARGS.wait * 60
        while True:
            n = session.active_count()
            log(f"{n} active session(s) in the project")
            if n < ARGS.max_sessions:
                break
            if time.time() >= deadline:
                sys.exit(f"{n} sessions already active (limit {ARGS.max_sessions}), try later or pass --wait")
            time.sleep(60)
        versions = [ARGS.android] + [v for v in ARGS.fallback_android if v != ARGS.android]
        for i, version in enumerate(versions):
            try:
                session.create(ARGS.device, version, ARGS.ttl)
                break
            except Exception as e:
                log(f"{ARGS.device}/{version}: {e}")
                session.cancel()
                if i == len(versions) - 1:
                    raise
        fwd, serial = start_forwarder(session, key, ARGS.adb_port, out, ARGS.ttl)
        subprocess.run(dev.adb + ["connect", serial], capture_output=True)
        dev.serial = serial
        for _ in range(40):
            if dev.shell("echo ready", check=False, timeout=30).strip() == "ready":
                break
            time.sleep(3)
        else:
            raise RuntimeError("adb did not come up")
        return exercise(dev, out)
    finally:
        if fwd:
            fwd.terminate()
            try:
                fwd.wait(timeout=15)
            except subprocess.TimeoutExpired:
                fwd.kill()
        session.cancel()
        subprocess.run(dev.adb + ["kill-server"], capture_output=True)


def main():
    out = Path(ARGS.out)
    out.mkdir(parents=True, exist_ok=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    if ARGS.serial:
        dev = Device(ARGS.adb, None, out)
        dev.serial = ARGS.serial
        results = exercise(dev, out)
    else:
        if not ARGS.device:
            sys.exit("pass --serial for a phone on USB or --device for a cloud phone")
        results = run_cloud(out, Device(ARGS.adb, ARGS.adb_port, out))
    log(f"done: {len(results)} results in {out}")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--serial", help="adb serial of a phone on USB (no cloud session)")
    p.add_argument("--device", help="cloud androidModelId, e.g. e1q (Galaxy S24)")
    p.add_argument("--android", default="36", help="cloud androidVersionId")
    p.add_argument("--fallback-android", nargs="*", default=[], help="versions to try if the first is unavailable")
    p.add_argument("--apk", required=True, help="debug APK with a bundled model")
    p.add_argument("--no-model-apk", help="debug APK built with -PvoxnexusMt.model= (screenshot of the import screen)")
    p.add_argument("--release-apk", help="signed release APK with a bundled model (R8 smoke test)")
    p.add_argument("--cases", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--ttl", type=int, default=1800, help="cloud session lifetime in seconds")
    p.add_argument("--key", help="service-account key (default: GOOGLE_APPLICATION_CREDENTIALS)")
    p.add_argument("--adb", default=str(Path(os.environ.get("ANDROID_HOME", "/opt/android-sdk")) / "platform-tools" / "adb"))
    p.add_argument("--adb-port", type=int, default=15951, help="port of a private adb server for cloud runs")
    p.add_argument("--max-sessions", type=int, default=3, help="do not start when this many cloud sessions are active")
    p.add_argument("--wait", type=int, default=0, help="minutes to wait for a free slot under --max-sessions")
    p.add_argument("--keep", action="store_true", help="leave the debug app installed")
    ARGS = p.parse_args()
    main()
