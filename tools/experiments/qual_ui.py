#!/usr/bin/env python3
"""Drives the on-device qualification app's real user interface over USB (uiautomator dump + input taps).

This validates the manual workflow itself, not instrumentation: every step taps the same buttons a person
would. USB carries test control and screenshots only. Holds the shared hardware lock for the whole run.

    python3 tools/experiments/qual_ui.py <step> [<step> ...]

Steps are listed in STEPS. Results go to dev-builds/transport-work/trials.jsonl (tag QUAL_UI) and
screenshots to dev-builds/transport-work/ui/<run>/.
"""
import argparse
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bt_transport_trials as bt  # noqa: E402
import ble_wake_sync as ws  # noqa: E402

PACKAGE = bt.PACKAGE
ACTIVITY = PACKAGE + "/app.pumping.sync.transport.qual.QualificationActivity"
S21, TAB = "R5CR3050Z7T", "R52N10VMWAA"
PERMISSIONS = ["android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE"]


class Ui:
    def __init__(self, rig, device, folder):
        self.rig, self.device, self.folder = rig, device, folder

    def sh(self, *args, timeout=30):
        return ws.sh(self.rig, self.device, *args, timeout=timeout)

    def nodes(self):
        self.sh("uiautomator", "dump", "/sdcard/qual-ui.xml", timeout=60)
        raw = self.rig.adb(self.device, "exec-out", "cat", "/sdcard/qual-ui.xml", timeout=30).decode(errors="replace")
        try:
            root = ET.fromstring(raw[raw.index("<?xml"):] if "<?xml" in raw else raw)
        except (ET.ParseError, ValueError):
            return []
        out = []
        for n in root.iter("node"):
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                out.append({"text": n.get("text", ""), "desc": n.get("content-desc", ""), "x": (x1 + x2) // 2,
                            "y": (y1 + y2) // 2, "enabled": n.get("enabled") == "true", "package": n.get("package", "")})
        return out

    def texts(self):
        return [n["text"] or n["desc"] for n in self.nodes() if n["text"] or n["desc"]]

    def find(self, text, exact=False, scroll=True, tries=6):
        for attempt in range(tries):
            for n in self.nodes():
                label = n["text"] or n["desc"]
                if (label == text) if exact else (text in label):
                    return n
            if not scroll:
                return None
            self.swipe(up=attempt < tries // 2 + 1)
        return None

    def swipe(self, up=True):
        size = re.search(r"(\d+)x(\d+)", self.sh("wm", "size"))
        w, h = (int(size.group(1)), int(size.group(2))) if size else (1080, 2200)
        a, b = (int(h * 0.75), int(h * 0.30)) if up else (int(h * 0.30), int(h * 0.75))
        self.sh("input", "swipe", str(w // 2), str(a), str(w // 2), str(b), "300")
        time.sleep(0.6)

    def top(self):
        for _ in range(4):
            self.swipe(up=False)

    def tap(self, text, exact=True):
        node = self.find(text, exact=exact)
        if node is None:
            raise RuntimeError(f"{self.device}: '{text}' not found")
        if not node["enabled"]:
            raise RuntimeError(f"{self.device}: '{text}' is disabled")
        self.sh("input", "tap", str(node["x"]), str(node["y"]))
        time.sleep(0.8)

    def wait(self, text, timeout=60, exact=False):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.find(text, exact=exact, scroll=False):
                return True
            time.sleep(1.5)
        return False

    def wait_any(self, texts, timeout=60):
        deadline = time.time() + timeout
        while time.time() < deadline:
            labels = " | ".join(self.texts())
            for t in texts:
                if t in labels:
                    return t
            time.sleep(1.5)
        return None

    def launch(self):
        self.sh("input", "keyevent", "KEYCODE_WAKEUP")
        self.sh("am", "start", "-W", "-n", ACTIVITY)
        if not self.wait("Transport qualification", 20):
            raise RuntimeError(f"{self.device}: qualification screen did not appear")

    def shot(self, name):
        os.makedirs(self.folder, exist_ok=True)
        data = self.rig.adb(self.device, "exec-out", "screencap", "-p", timeout=30)
        path = f"{self.folder}/{self.device[-4:]}-{name}.png"
        with open(path, "wb") as f:
            f.write(data)
        return path

    def results(self):
        try:
            text = self.rig.adb(self.device, "exec-out", "run-as", PACKAGE, "cat", "no_backup/qualification/results.jsonl").decode()
        except subprocess.CalledProcessError:
            return []
        import json
        return [json.loads(l) for l in text.splitlines() if l.startswith("{")]

    def last_result(self, test):
        rows = [r for r in self.results() if r.get("test") == test]
        return rows[-1] if rows else None

    def wait_result(self, test, after_count, timeout):
        deadline = time.time() + timeout
        while time.time() < deadline:
            rows = [r for r in self.results() if r.get("test") == test]
            if len(rows) > after_count:
                return rows[-1]
            time.sleep(3)
        return None

    def count(self, test):
        return len([r for r in self.results() if r.get("test") == test])


def record(rig, device, step, ok, **detail):
    rig.record(device, "QUAL_UI", {"step": step, "ok": ok, **detail})
    return ok


def run_test(ui, button, test, timeout, before=None):
    before = ui.count(test) if before is None else before
    ui.tap(button)
    return ui.wait_result(test, before, timeout)


def step_startup(rig, s21, tab):
    ok = True
    for ui in (s21, tab):
        ui.launch()
        ok &= record(rig, ui.device, "startup", True, shot=ui.shot("startup"))
    return ok


def step_permissions(rig, s21, tab):
    """Denied permissions: revoke on the tablet, expect the blocker text and an UNSUPPORTED result instead of a
    crash, then grant through the app's own button and the system dialog."""
    ui = tab
    ui.sh("am", "force-stop", PACKAGE)
    for p in PERMISSIONS:
        ui.sh("pm", "revoke", PACKAGE, p)
    ui.launch()
    blocked = ui.find("Bluetooth permissions are missing", scroll=False) is not None
    row = run_test(ui, "Endurance host", "endurance-host", 20)
    unsupported = bool(row and row["outcome"] == "UNSUPPORTED")
    ui.top()
    ui.tap("Grant permissions")
    granted_taps = 0
    for _ in range(4):
        answer = ui.find("Allow", exact=True, scroll=False) or ui.find("ALLOW", exact=True, scroll=False)
        if not answer:
            break
        ui.sh("input", "tap", str(answer["x"]), str(answer["y"]))
        granted_taps += 1
        time.sleep(1.5)
    ui.tap("Refresh")
    cleared = ui.find("Bluetooth permissions are missing", scroll=False) is None
    # Make sure the permissions are back even if the dialog flow differed (test control only).
    for p in PERMISSIONS:
        ui.sh("pm", "grant", PACKAGE, p)
    return record(rig, ui.device, "permissions", blocked and unsupported and cleared, blockerShown=blocked,
                  unsupportedRecorded=unsupported, dialogTaps=granted_taps, blockerClearedAfterGrant=cleared)


def step_reset(rig, s21, tab):
    for ui in (s21, tab):
        ui.top()
        ui.tap("Reset synthetic data")
        ui.tap("Refresh")
    ok = all(ui.find("Pairing: not paired", scroll=False) for ui in (s21, tab))
    return record(rig, S21, "reset", ok)


def answer_dialog(ui, timeout=60):
    """Reads the fingerprint in the confirmation dialog and returns it (without answering)."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        for label in ui.texts():
            if "fingerprint is" in label:
                m = re.search(r"\n\n(.+)\n\n", label)
                return m.group(1).strip() if m else label
        time.sleep(1.5)
    return None


def step_pairing(rig, s21, tab):
    for ui in (s21, tab):
        ui.top()
    before_host, before_join = s21.count("pairing-host"), tab.count("pairing-join")
    s21.tap("Host pairing")
    if not s21.wait("This phone's fingerprint", 20):
        return record(rig, S21, "pairing", False, reason="host did not start")
    host_own = re.search(r"fingerprint: ([0-9a-f ]+)", " ".join(s21.texts()))
    tab.tap("Join pairing")
    seen_by_joiner = answer_dialog(tab, 60)
    match_joiner = bool(host_own and seen_by_joiner == host_own.group(1).strip())
    tab.shot("pairing-dialog")
    tab.tap("They match")
    tab_own = None
    if tab.wait("Paired. Confirm", 30):
        m = re.search(r"fingerprint on the other phone: ([0-9a-f ]+)", " ".join(tab.texts()))
        tab_own = m.group(1).strip() if m else None
    seen_by_host = answer_dialog(s21, 60)
    match_host = bool(tab_own and seen_by_host == tab_own)
    s21.tap("They match")
    host_row = s21.wait_result("pairing-host", before_host, 60)
    join_row = tab.wait_result("pairing-join", before_join, 60)
    for ui in (s21, tab):
        ui.top()
        ui.tap("Refresh")
    paired = all(ui.wait("Pairing: paired", 15) for ui in (s21, tab))
    ok = match_joiner and match_host and paired and host_row and host_row["outcome"] == "PASS" and join_row["outcome"] == "PASS"
    return record(rig, S21, "pairing", bool(ok), joinerSawHostFingerprint=match_joiner, hostSawJoinerFingerprint=match_host,
                  bothPaired=paired, host=host_row and host_row["outcome"], join=join_row and join_row["outcome"])


def endurance(rig, host, client, label):
    bh, bc = host.count("endurance-host"), client.count("endurance-client")
    host.tap("Endurance host")
    if not host.wait("Hosting. Start the client", 20):
        return record(rig, host.device, label, False, reason="host not ready")
    client.tap("Endurance client")
    progress = client.wait("Cycle 3:", 90)
    client_row = client.wait_result("endurance-client", bc, 240)
    host_row = host.wait_result("endurance-host", bh, 90)
    ok = bool(progress and client_row and client_row["outcome"] == "PASS" and host_row and host_row["outcome"] == "PASS")
    return record(rig, client.device, label, ok, progressShown=progress, client=client_row and client_row["detail"],
                  host=host_row and host_row["detail"])


def step_endurance(rig, s21, tab):
    a = endurance(rig, s21, tab, "endurance S21 hosts")
    b = endurance(rig, tab, s21, "endurance Tab hosts")
    return a and b


def step_cancel(rig, s21, tab):
    before = tab.count("endurance-host")
    tab.tap("Endurance host")
    tab.wait("Hosting. Start the client", 20)
    tab.tap("Cancel test")
    row = tab.wait_result("endurance-host", before, 30)
    # Cleanup check: an immediately following host/client run still works (advertiser and server released).
    again = endurance(rig, tab, s21, "endurance after cancel")
    return record(rig, TAB, "cancel", bool(row and row["outcome"] == "CANCELLED" and again), result=row and row["outcome"])


def step_process_death(rig, s21, tab):
    before = tab.count("endurance-host")
    tab.tap("Endurance host")
    tab.wait("Hosting. Start the client", 20)
    pid = tab.sh("pidof", PACKAGE).strip()
    tab.sh("run-as", PACKAGE, "kill", "-9", pid)
    time.sleep(2)
    tab.launch()
    shown = tab.find("was interrupted", scroll=False) is not None
    row = tab.last_result("endurance-host")
    ok = shown and row is not None and row["outcome"] == "INTERRUPTED" and tab.count("endurance-host") == before + 1
    return record(rig, TAB, "process death", ok, bannerShown=shown, result=row and row["outcome"])


def sleeping_sync(rig, opener, sleeper, label, restore_stay_on=None):
    sleeper.top()
    if sleeper.find("Allow wake", exact=True, scroll=False):
        sleeper.tap("Allow wake")
    sleeper.tap("Add synthetic record")
    time.sleep(3)
    stay = None
    if restore_stay_on is not None:
        stay = sleeper.sh("settings", "get", "global", "stay_on_while_plugged_in").strip()
        sleeper.sh("settings", "put", "global", "stay_on_while_plugged_in", "0")
        bt.reserve(f"| {bt.now()} | transport | {sleeper.device} | stay_on_while_plugged_in {stay} -> 0 for a sleeping-peer UI test | restored after |")
    sleeper.sh("input", "keyevent", "KEYCODE_SLEEP")
    # Let the process be reclaimed like an idle app (kill our own process only).
    time.sleep(5)
    pid = sleeper.sh("pidof", PACKAGE).strip()
    if pid:
        sleeper.sh("run-as", PACKAGE, "kill", pid)
    time.sleep(15)
    try:
        before = opener.count("sleeping-peer-sync")
        opener.top()
        row = run_test(opener, "Sync now", "sleeping-peer-sync", 90, before)
    finally:
        if stay is not None:
            sleeper.sh("settings", "put", "global", "stay_on_while_plugged_in", stay)
            bt.reserve(f"| {bt.now()} | transport | {sleeper.device} | stay_on_while_plugged_in restored to {stay} | device setting restored |")
    sleeper.launch()
    sessions = [t for t in sleeper.texts() if "result=" in t]
    ok = bool(row and row["outcome"] == "PASS")
    return record(rig, opener.device, label, ok, result=row and row["detail"], sleeperSessions=sessions[-2:])


def step_sleeping(rig, s21, tab):
    a = sleeping_sync(rig, s21, tab, "sleeping-peer: Tab asleep")
    b = sleeping_sync(rig, tab, s21, "sleeping-peer: S21 asleep (owner Battery Saver)", restore_stay_on=True)
    for ui in (s21, tab):
        ui.top()
        if ui.find("Stop allowing wake", exact=True, scroll=False):
            ui.tap("Stop allowing wake")
    return a and b


def step_results(rig, s21, tab):
    ui = s21
    ui.tap("Copy summary")
    copied = ui.wait("Summary copied", 10)
    ui.tap("Export results…")
    saved = False
    for label in ("SAVE", "Save"):
        if ui.wait(label, 15, exact=True):
            ui.tap(label)
            saved = True
            break
    time.sleep(3)
    exported = ui.sh("sh", "-c", "ls -t /sdcard/Download/pumping-qualification*.json /sdcard/Documents/pumping-qualification*.json 2>/dev/null | head -1").strip()
    valid = leak = False
    if exported:
        text = ui.rig.adb(ui.device, "exec-out", "cat", exported).decode(errors="replace")
        valid = '"format": "pumping-transport-qualification/1"' in text and '"results"' in text
        leak = re.search(r"([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}", text) is not None
        ui.sh("rm", exported)
    rows = ui.results()
    return record(rig, ui.device, "results/export", copied and saved and valid and not leak and len(rows) > 0,
                  summaryCopied=copied, saveTapped=saved, exportValid=valid, addressInExport=leak, adbRows=len(rows))


def step_themes(rig, s21, tab):
    ui = tab
    shots = []
    mode = ui.sh("cmd", "uimode", "night").strip()
    for night in ("no", "yes"):
        ui.sh("cmd", "uimode", "night", night)
        time.sleep(2)
        ui.launch()
        ui.top()
        shots.append(ui.shot(f"theme-{night}-top"))
        ui.swipe()
        ui.swipe()
        shots.append(ui.shot(f"theme-{night}-middle"))
    original = "yes" if "yes" in mode else "no" if "no" in mode else "auto"
    ui.sh("cmd", "uimode", "night", original)
    bt.reserve(f"| {bt.now()} | transport | {ui.device} | uimode night toggled for screenshots, restored to {original} | device setting restored |")
    return record(rig, ui.device, "themes", True, screenshots=shots, restoredNightMode=original)


STEPS = {"startup": step_startup, "permissions": step_permissions, "reset": step_reset, "pairing": step_pairing,
         "endurance": step_endurance, "cancel": step_cancel, "process-death": step_process_death,
         "sleeping": step_sleeping, "results": step_results, "themes": step_themes}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("steps", nargs="+", choices=list(STEPS) + ["all"])
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    parser.add_argument("--output", default="dev-builds/transport-work/trials.jsonl")
    args = parser.parse_args()
    steps = list(STEPS) if "all" in args.steps else args.steps
    lock = ws.acquire_lock()
    rig = bt.Rig(args)
    folder = f"dev-builds/transport-work/ui/{rig.run_id}"
    s21, tab = Ui(rig, S21, folder), Ui(rig, TAB, folder)
    bt.reserve(f"| {bt.now()} | transport | {S21}, {TAB} | LOCK ACQUIRED run {rig.run_id}: qualification app UI validation {','.join(steps)} | xport package only |")
    passed = {}
    try:
        for name in steps:
            try:
                passed[name] = bool(STEPS[name](rig, s21, tab))
            except Exception as failure:  # record and continue with independent steps
                passed[name] = record(rig, S21, name, False, error=repr(failure)[:300])
        rig.record(S21, "QUAL_UI_SUMMARY", {"passed": passed, "screenshots": folder})
    finally:
        bt.reserve(f"| {bt.now()} | transport | {S21}, {TAB} | LOCK RELEASED run {rig.run_id} qualification UI | |")
        import fcntl
        fcntl.flock(lock, fcntl.LOCK_UN)
        lock.close()


if __name__ == "__main__":
    main()
