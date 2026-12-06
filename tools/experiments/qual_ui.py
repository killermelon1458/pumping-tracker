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
DEV_PACKAGE = "dev.killermelon1458.pumping.debug"
APP_LABEL = "Pumping Transport"
TOOLS = {"Transport Qualification": "Transport Qualification", "Bluetooth Lab": "Bluetooth Lab",
         "Transport Lab": "Transport Lab", "Synthetic Sync": "Synthetic Sync"}
S21, TAB = "R5CR3050Z7T", "R52N10VMWAA"
PERMISSIONS = ["android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE"]


class Ui:
    def __init__(self, rig, device, folder):
        self.rig, self.device, self.folder = rig, device, folder
        self.opened_by = None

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

    def find(self, text, exact=False, scroll=True, tries=8):
        """Looks on the current screen; with [scroll], goes to the top and then scrolls down step by step."""
        def look():
            for n in self.nodes():
                label = n["text"] or n["desc"]
                if (label == text) if exact else (text in label):
                    return n
            return None
        found = look()
        if found or not scroll:
            return found
        self.top()
        for _ in range(tries):
            found = look()
            if found:
                return found
            self.swipe(up=True)
        return look()

    def swipe(self, up=True):
        size = re.search(r"(\d+)x(\d+)", self.sh("wm", "size"))
        w, h = (int(size.group(1)), int(size.group(2))) if size else (1080, 2200)
        a, b = (int(h * 0.75), int(h * 0.30)) if up else (int(h * 0.30), int(h * 0.75))
        self.sh("input", "swipe", str(w // 2), str(a), str(w // 2), str(b), "300")
        time.sleep(0.6)

    def top(self):
        for _ in range(6):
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
        # Progress and the running-test card are at the top of the screen.
        if self.find(text, exact=exact, scroll=False):
            return True
        self.top()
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

    def tap_node(self, node):
        self.sh("input", "tap", str(node["x"]), str(node["y"]))
        time.sleep(1.2)

    def open_app(self):
        """Owner path: Home, the app drawer, then the ordinary "Pumping Transport" icon (no activity launch).
        Launcher screens are read in memory only (they list the owner's other apps); never saved or recorded."""
        self.sh("input", "keyevent", "KEYCODE_WAKEUP")
        time.sleep(0.5)
        if "isKeyguardShowing=true" in self.sh("dumpsys", "window"):
            # Secure lab keyguard (PIN unknown to the agent): the home screen is unreachable. Lab-only marker lets
            # the app's own screens show over the lock screen; open it with the launcher's own intent instead.
            self.sh("run-as", PACKAGE, "sh", "-c", "'mkdir -p no_backup/qualification && touch no_backup/qualification/show-when-locked'")
            self.sh("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                    "-f", "0x10200000", "-n", PACKAGE + "/app.pumping.MainActivity")
            time.sleep(2.5)
            self.opened_by = "launcher-intent (secure keyguard)"
            return 1
        self.opened_by = "launcher icon"
        self.sh("input", "keyevent", "KEYCODE_HOME")
        time.sleep(1.5)
        size = re.search(r"(\d+)x(\d+)", self.sh("wm", "size"))
        w, h = (int(size.group(1)), int(size.group(2))) if size else (1080, 2200)
        self.sh("input", "swipe", str(w // 2), str(int(h * 0.85)), str(w // 2), str(int(h * 0.25)), "300")  # open the drawer
        time.sleep(1.5)
        icons = []
        for page in range(8):
            nodes = self.nodes()
            icons = [n for n in nodes if (n["text"] or n["desc"]) == APP_LABEL]
            if icons:
                break
            self.sh("input", "swipe", str(int(w * 0.85)), str(h // 2), str(int(w * 0.15)), str(h // 2), "250")  # next page
            time.sleep(1.0)
        if not icons:
            raise RuntimeError(f"{self.device}: no '{APP_LABEL}' icon in the app drawer")
        self.tap_node(icons[0])
        time.sleep(2)
        return len(icons)

    def to_profile(self):
        # The icon resumes the app where it was left; from inside a tool, use its visible return button.
        for _ in range(3):
            back = self.find("← Development tools", exact=True, scroll=False)
            if back is None:
                break
            self.tap_node(back)
        nav = self.find("Profile", exact=True, scroll=False)
        if nav is None:
            raise RuntimeError(f"{self.device}: no Profile tab in the main app")
        self.tap_node(nav)
        if self.find("Development tools", exact=True) is None:
            raise RuntimeError(f"{self.device}: Profile has no Development tools")

    def open_tool(self, label):
        node = self.find(label, exact=True)
        if node is None:
            raise RuntimeError(f"{self.device}: Development tools has no '{label}'")
        self.tap_node(node)
        time.sleep(1.5)

    def launch(self):
        """Launcher icon -> main app -> Profile -> Development tools -> Transport Qualification."""
        self.open_app()
        self.to_profile()
        self.open_tool("Transport Qualification")
        if not self.wait("← Development tools", 20):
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


def granted(ui):
    """Primary-user grant state of the three Bluetooth runtime permissions."""
    text = ui.sh("dumpsys", "package", PACKAGE)
    user0 = text.split("User 0:", 1)[-1].split("User ", 1)[0] if "User 0:" in text else text
    return {p.rsplit(".", 1)[1]: bool(re.search(re.escape(p) + r": granted=true", user0)) for p in PERMISSIONS}


def step_permissions(rig, s21, tab):
    """Denied permissions: the app must report them and record UNSUPPORTED instead of crashing; requesting
    them shows the system dialog or, when Android suppresses it, the app's settings fallback. The grant itself
    is then restored by test control (pm grant), and the blocker must clear."""
    ui = s21  # the system permission dialog cannot appear over the tablet's secure keyguard
    ui.sh("am", "force-stop", PACKAGE)
    for p in PERMISSIONS:
        ui.sh("pm", "revoke", PACKAGE, p)
    revoked = not any(granted(ui).values())
    ui.launch()
    blocked = ui.find("Bluetooth permissions are missing", scroll=False) is not None
    row = run_test(ui, "Endurance host", "endurance-host", 20)
    unsupported = bool(row and row["outcome"] == "UNSUPPORTED")
    ui.top()
    ui.tap("Grant permissions")
    time.sleep(2)
    dialog = ui.find("Allow", exact=True, scroll=False) or ui.find("ALLOW", exact=True, scroll=False)
    if dialog:
        ui.sh("input", "tap", str(dialog["x"]), str(dialog["y"]))
        time.sleep(1.5)
    fallback = ui.find("Open app settings", scroll=False) is not None
    by_request = all(granted(ui).values())  # Android may re-grant previously approved permissions without a dialog
    ui.shot("permissions-after-request")
    for p in PERMISSIONS:
        ui.sh("pm", "grant", PACKAGE, p)
    ui.top()
    ui.tap("Refresh")
    ui.top()
    restored = all(granted(ui).values())
    cleared = restored and ui.find("Bluetooth permissions are missing", scroll=False) is None
    ok = revoked and blocked and unsupported and (bool(dialog) or fallback or by_request) and cleared
    return record(rig, ui.device, "permissions", ok, revoked=revoked, blockerShown=blocked, unsupportedRecorded=unsupported,
                  systemDialogShown=bool(dialog), grantedByRequest=by_request, settingsFallbackShown=fallback, blockerClearedAfterGrant=cleared)


def step_reset(rig, s21, tab):
    for ui in (s21, tab):
        ui.top()
        ui.tap("Re-pair (replace trusted phone)" if ui.find("Re-pair (replace trusted phone)") else "Reset synthetic data")
        ui.top()
        ui.tap("Refresh")
    ok = all(ui.find("Pairing: not paired", scroll=False) for ui in (s21, tab))
    return record(rig, S21, "reset", ok)


def own_and_peer(ui):
    ui.top()
    labels = " | ".join(ui.texts())
    own = re.search(r"Fingerprint: ([0-9a-f ]+)", labels)
    peer = re.search(r"Trusted phone: ([0-9a-f ]+)", labels)
    return (own.group(1).strip() if own else None), (peer.group(1).strip() if peer else None)


def step_pairing(rig, s21, tab):
    """Trust-on-first-use pairing (owner-approved for the experiment APK): both phones enter pairing explicitly;
    no fingerprint dialog. Each phone's trusted peer must equal the other phone's own fingerprint. A second
    pairing attempt on a paired phone must be rejected as an identity change."""
    for ui in (s21, tab):
        ui.top()
    before_host, before_join = s21.count("pairing-host"), tab.count("pairing-join")
    s21.tap("Host pairing")
    if not s21.wait("Waiting for the other phone", 20):
        return record(rig, S21, "pairing", False, reason="host did not start")
    tab.tap("Join pairing")
    dialog = s21.find("Compare fingerprints", scroll=False) or tab.find("Compare fingerprints", scroll=False)
    host_row = s21.wait_result("pairing-host", before_host, 90)
    join_row = tab.wait_result("pairing-join", before_join, 90)
    for ui in (s21, tab):
        ui.top()
        ui.tap("Refresh")
    paired = all(ui.wait("Pairing: paired", 15) for ui in (s21, tab))
    s21_own, s21_peer = own_and_peer(s21)
    tab_own, tab_peer = own_and_peer(tab)
    cross = bool(s21_own and tab_own and s21_peer == tab_own and tab_peer == s21_own)
    tab.shot("paired")
    # Unexpected identity change: a paired phone refuses to pair again unless the user re-pairs.
    before_again = s21.count("pairing-host")
    s21.tap("Host pairing")
    again = s21.wait_result("pairing-host", before_again, 30)
    refused = bool(again and again["outcome"] == "FAIL" and again["detail"].get("rejected") == "IDENTITY_CHANGE")
    ok = paired and cross and refused and not dialog and host_row and host_row["outcome"] == "PASS" and join_row["outcome"] == "PASS"
    return record(rig, S21, "pairing (trust on first use)", bool(ok), noDialog=not dialog, bothPaired=paired,
                  trustedPeersMatchFingerprints=cross, secondPairingRefused=refused,
                  host=host_row and host_row["outcome"], join=join_row and join_row["outcome"])


def endurance(rig, host, client, label):
    bh, bc = host.count("endurance-host"), client.count("endurance-client")
    host.tap("Endurance host")
    if not host.wait("waiting for the other phone to connect", 20):
        return record(rig, host.device, label, False, reason="host not ready")
    client.tap("Endurance client")
    progress = client.wait("connection 3 of 20", 90)
    client_row = client.wait_result("endurance-client", bc, 240)
    host_row = host.wait_result("endurance-host", bh, 120)  # the host ends 45 s after the client goes quiet
    # Workflow validation: both sides ran, reported progress and recorded a classified result. The transport
    # outcome itself (PASS or FAIL) is recorded separately; a transport failure is a legitimate result.
    workflow = bool(client_row and host_row and client_row["outcome"] in ("PASS", "FAIL")
                    and host_row["outcome"] in ("PASS", "FAIL"))
    return record(rig, client.device, label, workflow, progressShown=progress,
                  transportOutcome={"client": client_row and client_row["outcome"], "host": host_row and host_row["outcome"]},
                  client=client_row and client_row["detail"], host=host_row and host_row["detail"])


def step_endurance(rig, s21, tab):
    a = endurance(rig, s21, tab, "endurance S21 hosts")
    b = endurance(rig, tab, s21, "endurance Tab hosts")
    return a and b


def step_cancel(rig, s21, tab):
    before = tab.count("endurance-host")
    tab.tap("Endurance host")
    tab.wait("waiting for the other phone to connect", 20)
    tab.tap("Cancel test")
    row = tab.wait_result("endurance-host", before, 30)
    # Cleanup check: an immediately following host/client run still works (advertiser and server released).
    again = endurance(rig, tab, s21, "endurance after cancel")
    return record(rig, TAB, "cancel", bool(row and row["outcome"] == "CANCELLED" and again), result=row and row["outcome"])


def step_process_death(rig, s21, tab):
    before = tab.count("endurance-host")
    tab.tap("Endurance host")
    tab.wait("waiting for the other phone to connect", 20)
    # Process death as Android does it: the app goes to the background and its process is reclaimed
    # (am kill only kills processes that are not in the foreground, like the low-memory killer).
    tab.sh("input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    tab.sh("am", "kill", PACKAGE)
    time.sleep(2)
    killed = tab.sh("pidof", PACKAGE).strip() == ""
    tab.launch()
    shown = tab.find("was interrupted", scroll=False) is not None
    row = tab.last_result("endurance-host")
    ok = shown and row is not None and row["outcome"] == "INTERRUPTED" and tab.count("endurance-host") == before + 1
    return record(rig, TAB, "process death", ok and killed, processKilled=killed, bannerShown=shown, result=row and row["outcome"])


def set_switch(ui, label, on):
    """Sets the Compose switch that sits on the same row as [label]; returns its previous state."""
    node = ui.find(label)
    if node is None:
        raise RuntimeError(f"{ui.device}: no switch '{label}'")
    raw = ui.rig.adb(ui.device, "exec-out", "cat", "/sdcard/qual-ui.xml", timeout=30).decode(errors="replace")
    for m in re.finditer(r'checkable="true" checked="(true|false)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', raw):
        x, y = (int(m.group(2)) + int(m.group(4))) // 2, (int(m.group(3)) + int(m.group(5))) // 2
        if abs(y - node["y"]) < 60 and x < node["x"]:
            checked = m.group(1) == "true"
            if checked != on:
                ui.sh("input", "tap", str(x), str(y))
                time.sleep(1)
            return checked
    raise RuntimeError(f"{ui.device}: switch for '{label}' not found")


def sleeping_sync(rig, opener, sleeper, label, restore_stay_on=None, lan=False, button="Sync now",
                  test="sleeping-peer-sync", timeout=90):
    opener.top()
    set_switch(opener, "Try home Wi-Fi first", lan)
    sleeper.top()
    if sleeper.find("Allow wake", exact=True):
        sleeper.tap("Allow wake")
    wake_on = sleeper.find("Stop allowing wake", exact=True) is not None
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
    sleeper.sh("am", "kill", PACKAGE)
    time.sleep(15)
    try:
        before = opener.count(test)
        woken_before = sleeper.count("woken-sync")
        opener.top()
        row = run_test(opener, button, test, timeout, before)
    finally:
        if stay is not None:
            sleeper.sh("settings", "put", "global", "stay_on_while_plugged_in", stay)
            bt.reserve(f"| {bt.now()} | transport | {sleeper.device} | stay_on_while_plugged_in restored to {stay} | device setting restored |")
    sleeper.launch()
    woken = [r for r in sleeper.results() if r.get("test") == "woken-sync"][woken_before:]
    shown = sleeper.find("woken-sync") is not None
    # Workflow: the opener recorded a classified result and the woken phone recorded its own rows.
    workflow = bool(row and row["outcome"] in ("PASS", "FAIL") and woken and shown)
    return record(rig, opener.device, label, workflow, wakeAllowed=wake_on, transportOutcome=row and row["outcome"],
                  result=row and row["detail"], wokenRows=[{"outcome": r["outcome"], **{k: r["detail"].get(k) for k in
                  ("exec", "transport", "saver", "minutesSinceWakeAllowed", "failure")}} for r in woken], wokenRowShown=shown)


def step_sleeping(rig, s21, tab):
    a = sleeping_sync(rig, s21, tab, "sleeping-peer: Tab asleep")
    b = sleeping_sync(rig, tab, s21, "sleeping-peer: S21 asleep (owner Battery Saver)", restore_stay_on=True)
    c = sleeping_sync(rig, tab, s21, "sleeping-peer LAN: S21 asleep (owner Battery Saver), home Wi-Fi first",
                      restore_stay_on=True, lan=True)
    d = sleeping_sync(rig, s21, tab, "sleeping-peer x5: Tab asleep", button="Sync 5 times",
                      test="sleeping-peer-sync-x5", timeout=420)
    for ui in (s21, tab):
        ui.top()
        if ui.find("Stop allowing wake", exact=True):
            ui.tap("Stop allowing wake")
    return a and b and c and d


def step_results(rig, s21, tab):
    ui = s21
    ui.tap("Copy summary")
    copied = ui.wait("Summary copied", 10)
    ui.tap("Export results…")
    time.sleep(3)  # no screenshot of the system file picker: it shows the owner's own folders
    saved = False
    for label in ("SAVE", "Save"):
        node = ui.find(label, exact=True, scroll=False)
        if node:
            ui.sh("input", "tap", str(node["x"]), str(node["y"]))
            saved = True
            break
    time.sleep(3)
    ui.shot("export-after-save")
    time.sleep(3)
    name = ui.sh("sh", "-c", "'ls -t /sdcard/Download/ | grep pumping-transport-results | head -1'").strip()
    exported = f"/sdcard/Download/{name}" if name else ""
    valid = leak = False
    detail = {"found": bool(exported)}
    if exported:
        text = ui.rig.adb(ui.device, "exec-out", "cat", exported).decode(errors="replace")
        try:
            import json
            bundle = json.loads(text)
            valid = bundle.get("format") == "pumping-transport-qualification/1" and isinstance(bundle.get("results"), list)
            detail = {"bytes": len(text), "results": len(bundle.get("results", []))}
        except ValueError as failure:
            valid, detail = False, {"bytes": len(text), "parseError": str(failure)[:120], "head": text[:80]}
        leak = re.search(r"([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}", text) is not None
        ui.sh("rm", exported)
    rows = ui.results()
    return record(rig, ui.device, "results/export", copied and saved and valid and not leak and len(rows) > 0,
                  summaryCopied=copied, saveTapped=saved, exportValid=valid, export=detail, addressInExport=leak, adbRows=len(rows))


def step_themes(rig, s21, tab):
    ui = tab or s21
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


def launcher_entries(ui, package):
    out = ui.sh("cmd", "package", "query-activities", "--brief", "--user", "0", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER")
    return sorted({l.strip() for l in out.splitlines() if l.strip().startswith(package + "/")})


def step_identity(rig, s21, tab, expect_build=None):
    """Name, single launcher entry, coexistence with Pumping Dev, build number on every owner-visible screen."""
    ok = True
    for ui in [u for u in (s21, tab) if u]:
        mine = launcher_entries(ui, PACKAGE)
        dev = ui.sh("dumpsys", "package", DEV_PACKAGE)
        dev_version = re.search(r"versionName=(\S+)", dev)
        # Fresh launch: leave the app with Back from its main screen (closing the task), then tap the icon. It must
        # open the normal app interface. (After process death Android instead restores the last screen; also fine.)
        ui.open_app()
        ui.to_profile()
        for _ in range(3):
            ui.sh("input", "keyevent", "KEYCODE_BACK")
            time.sleep(1)
            if PACKAGE not in ui.sh("dumpsys", "activity", "activities").split("topResumedActivity=", 1)[-1].split("\n", 1)[0]:
                break
        icons = ui.open_app()
        main_ui = ui.find("Profile", exact=True, scroll=False) is not None
        top = ui.sh("dumpsys", "activity", "activities")
        resumed = re.search(r"topResumedActivity=\S+ \S+ \S+/(\S+)", top)
        ui.to_profile()
        tools = {label: ui.find(label, exact=True) is not None for label in TOOLS}
        build_profile = ui.find(f"Transport build {expect_build}" if expect_build else "Transport build", scroll=True) is not None
        ui.open_tool("Transport Qualification")
        build_qual = ui.find(f"Transport build {expect_build}" if expect_build else "Transport build", scroll=False) is not None
        # System app settings shows the same label (opened by test control; the app itself is not launched this way).
        ui.sh("am", "start", "-a", "android.settings.APPLICATION_DETAILS_SETTINGS", "-d", f"package:{PACKAGE}")
        time.sleep(2.5)
        settings_label = ui.find(APP_LABEL, exact=True, scroll=False) is not None
        ui.sh("input", "keyevent", "KEYCODE_BACK")
        time.sleep(1)
        good = (len(mine) == 1 and icons == 1 and main_ui and all(tools.values()) and build_profile and build_qual
                and settings_label and dev_version is not None)
        ok &= record(rig, ui.device, "identity", good, launcherEntries=len(mine), launcherActivity=mine,
                     drawerIcons=icons, opensMainApp=main_ui,
                     coldStartActivity=resumed.group(1) if resumed else None, openedBy=ui.opened_by, tools=tools, buildOnProfile=build_profile,
                     buildOnQualification=build_qual, settingsLabel=settings_label,
                     pumpingDevInstalled=dev_version.group(1) if dev_version else None)
    return ok


def step_navigation(rig, s21, tab):
    """Every development tool opens from Profile -> Development tools and returns by its visible button and by Back."""
    ok = True
    for ui in [u for u in (s21, tab) if u]:
        ui.open_app()
        ui.to_profile()
        outcome = {}
        for label, title in TOOLS.items():
            for way in ("button", "back"):
                ui.open_tool(label)
                opened = ui.find(title, exact=True, scroll=False) is not None and ui.find("← Development tools", exact=True, scroll=False) is not None
                if way == "button":
                    ui.tap("← Development tools")
                else:
                    ui.sh("input", "keyevent", "KEYCODE_BACK")
                    time.sleep(1.5)
                back = ui.find("Development tools", exact=True) is not None
                outcome[f"{label}/{way}"] = opened and back
        ok &= record(rig, ui.device, "navigation", all(outcome.values()), tools=outcome)
    return ok


def step_endurance_both(rig, s21, tab):
    """Automatic role reversal: one tap per phone runs both orientations."""
    bf, bs = s21.count("endurance-both-first"), tab.count("endurance-both-second")
    s21.top(); tab.top()
    s21.tap("Both directions: start first")
    if not s21.wait("waiting for the other phone to connect", 20):
        return record(rig, S21, "endurance both directions", False, reason="first phone did not start hosting")
    tab.tap("Both directions: start second")
    swapped = s21.wait("Direction 2 of 2", 240)
    first = s21.wait_result("endurance-both-first", bf, 420)
    second = tab.wait_result("endurance-both-second", bs, 300)
    workflow = bool(first and second and first["outcome"] in ("PASS", "FAIL") and second["outcome"] in ("PASS", "FAIL"))
    return record(rig, S21, "endurance both directions", workflow and swapped, rolesSwapped=swapped,
                  transportOutcome={"first": first and first["outcome"], "second": second and second["outcome"]},
                  first=first and first["detail"], second=second and second["detail"])


def step_battery(rig, s21, tab):
    """The unattended battery sampler can be started and stopped from the UI (no unplugged run here)."""
    ui = tab
    b1, b2 = ui.count("battery-start"), ui.count("battery-stop")
    ui.tap("Start battery sampler (hourly, 12 h)")
    started = ui.wait_result("battery-start", b1, 20)
    running = ui.find("Sampler: running") is not None
    ui.tap("Stop battery sampler")
    stopped = ui.wait_result("battery-stop", b2, 20)
    idle = ui.find("Sampler: stopped") is not None
    return record(rig, ui.device, "battery sampler", bool(started and stopped and running and idle), shownRunning=running, shownStopped=idle)


STEPS = {"identity": step_identity, "navigation": step_navigation, "startup": step_startup, "permissions": step_permissions, "reset": step_reset, "pairing": step_pairing,
         "endurance": step_endurance, "cancel": step_cancel, "process-death": step_process_death,
         "sleeping": step_sleeping, "endurance-both": step_endurance_both, "battery": step_battery,
         "results": step_results, "themes": step_themes}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("steps", nargs="+", choices=list(STEPS) + ["all"])
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    parser.add_argument("--output", default="dev-builds/transport-work/trials.jsonl")
    parser.add_argument("--lock-held", action="store_true", help="the shared hardware lock is already held by this session's holder process")
    parser.add_argument("--s21-only", action="store_true", help="single-device steps only (identity, navigation, themes)")
    parser.add_argument("--build", default=None, help="expected transport build number, e.g. 001")
    args = parser.parse_args()
    steps = list(STEPS) if "all" in args.steps else args.steps
    lock = None if args.lock_held else ws.acquire_lock()
    rig = bt.Rig(args)
    folder = f"dev-builds/transport-work/ui/{rig.run_id}"
    s21, tab = Ui(rig, S21, folder), (None if args.s21_only else Ui(rig, TAB, folder))
    STEPS["identity"] = lambda r, a, b: step_identity(r, a, b, expect_build=args.build)
    if not args.lock_held:
        bt.reserve(f"| {bt.now()} | transport | {S21}, {TAB} | LOCK ACQUIRED run {rig.run_id}: qualification app UI validation {','.join(steps)} | xport package only |")
    passed = {}
    try:
        for ui in [u for u in (s21, tab) if u]:
            ui.launch()
        for name in steps:
            try:
                passed[name] = bool(STEPS[name](rig, s21, tab))
            except Exception as failure:  # record and continue with independent steps
                passed[name] = record(rig, S21, name, False, error=repr(failure)[:300])
        rig.record(S21, "QUAL_UI_SUMMARY", {"passed": passed, "screenshots": folder})
    finally:
        for ui in [u for u in (s21, tab) if u]:  # never leave the lab lock-screen marker behind
            ui.sh("run-as", PACKAGE, "rm", "-f", "no_backup/qualification/show-when-locked")
        if not args.lock_held:
            bt.reserve(f"| {bt.now()} | transport | {S21}, {TAB} | LOCK RELEASED run {rig.run_id} qualification UI | |")
        if lock:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_UN)
            lock.close()


if __name__ == "__main__":
    main()
