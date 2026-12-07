#!/usr/bin/env python3
"""Lifecycle, power-state and abuse probes for the filtered PendingIntent BLE wake scan.

Each probe has the initiator "open the app" (one bounded version-2 sync request). The probe then reads
the responder's wake log, which records whether the platform delivered the scan match, the gate decision
and the session outcome. Holds the shared hardware lock for the whole run. Every device-state change
is logged in the reservations log and restored in a finally block. Only the experimental package is
installed, stopped, revoked or reconfigured.
"""
import argparse
import os
import sys
import time
from types import SimpleNamespace

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bt_transport_trials as bt  # noqa: E402
import ble_wake_sync as ws  # noqa: E402

PACKAGE = bt.PACKAGE
LAB = PACKAGE + "/app.pumping.MainActivity"  # the single launcher entry: how a user reopens the app
APK = "app/build/outputs/apk/debug/app-debug.apk"


class Ctx:
    def __init__(self, rig, args):
        self.rig, self.args = rig, args
        self.I, self.R = args.initiator, args.responder
        self.slot = None
        self.sdk = int(rig.adb(self.R, "shell", "getprop", "ro.build.version.sdk").strip())

    def note(self, text, kind="device state change"):
        bt.reserve(f"| {bt.now()} | transport | {self.R} | {text} | {kind} |")

    def sh(self, *a, device=None, timeout=60):
        return ws.sh(self.rig, device or self.R, *a, timeout=timeout)

    def wake(self, mode, **extra):
        return self.rig.instrument(self.R, bt.WAKE_TEST, {"wake-mode": mode, **extra}, 90)[0]

    def probe(self, test, label, transport="l2cap", timeout=25000, expect=None):
        before_lines = len(ws.read_log(self.rig, self.R))
        before = ws.state(self.rig, self.R)
        result = ws.trigger(self.rig, self.I, self.slot, SimpleNamespace(trigger="activity", transport=transport), timeout)
        time.sleep(3)
        log = ws.read_log(self.rig, self.R)[before_lines:]
        lines = [" ".join(l.split()[2:]) for l in log]
        session = next((ws.fields(l) for l in log if " session result=" in l), None)
        row = {"test": test, "label": label, "transport": transport, "responderBefore": before,
               "woken": any(" wake " in l for l in log),
               "decisions": [ws.fields(l).get("decision") for l in log if " gate decision=" in l],
               "session": session, "initiatorCompleted": bool(result and result.get("completed")),
               "initiatorCompleteMs": (result or {}).get("completeMs"), "responderLog": lines,
               "initiator": {k: (result or {}).get(k) for k in ("completed", "failure", "openMs", "advertisingMs", "reverseConnects",
                                                               "reverseFailures", "reverseFailureReasons", "requestsBy", "firstRequestMs",
                                                               "linkRelease", "sinceProcessStartMs")},
               "responderAfter": ws.after_session(self.rig, self.R)}
        if expect is not None:
            row["expected"] = expect
        self.rig.record(self.R, "LIFECYCLE", row)
        time.sleep(7)  # past the gate's success cooldown
        return row


def bt_enabled(ctx):
    out = ctx.sh("settings", "get", "global", "bluetooth_on").strip()
    return out == "1"


def set_bluetooth(ctx, on):
    if ctx.sdk >= 33:
        ctx.sh("cmd", "bluetooth_manager", "enable" if on else "disable")
    else:
        ctx.sh("svc", "bluetooth", "enable" if on else "disable")
    deadline = time.time() + 30
    while time.time() < deadline and bt_enabled(ctx) != on:
        time.sleep(1)
    time.sleep(5 if on else 2)
    ctx.note(f"Bluetooth {'enabled' if on else 'disabled'} (lifecycle test)")
    return bt_enabled(ctx) == on


def t_baseline(ctx):
    ctx.probe("baseline", "registered, process dead")


def t_forcestop(ctx):
    ctx.sh("am", "force-stop", PACKAGE)
    ctx.note("am force-stop xport (lifecycle test)", "xport only")
    ctx.probe("forcestop", "after genuine am force-stop", expect="platform-dependent; Android 15 cancels PendingIntents")
    # Legitimate reactivation: the user opens the app. Then leave it and let the process go.
    ctx.sh("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", LAB)
    time.sleep(4)
    ctx.sh("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
    time.sleep(2)
    ctx.sh("am", "kill", PACKAGE)
    ctx.probe("forcestop", "after user reopen and background kill")


def t_bluetooth(ctx):
    if not bt_enabled(ctx):
        raise RuntimeError("Bluetooth already off on responder; not touching it")
    try:
        set_bluetooth(ctx, False)
        time.sleep(5)
    finally:
        if not set_bluetooth(ctx, True):
            raise RuntimeError("Bluetooth did not come back on")
    first = ctx.probe("bluetooth", "after Bluetooth off/on, no re-registration")
    # Product recovery path: the hourly maintenance job re-registers the scan. Run it now as the scheduler would.
    ctx.sh("cmd", "jobscheduler", "run", "-f", PACKAGE, str(0x7058))
    time.sleep(3)
    recovered = ctx.probe("bluetooth", "after the maintenance job ran (product recovery path)")
    if not recovered.get("woken"):
        ctx.wake("reregister")
        ctx.probe("bluetooth", "after explicit re-registration")


def t_permission(ctx):
    perm = "android.permission.BLUETOOTH_SCAN" if ctx.sdk >= 31 else "android.permission.ACCESS_FINE_LOCATION"
    try:
        ctx.sh("pm", "revoke", PACKAGE, perm)
        ctx.note(f"pm revoke {perm} on xport (lifecycle test)", "xport only")
        ctx.probe("permission", f"{perm} revoked")
    finally:
        ctx.sh("pm", "grant", PACKAGE, perm)
        ctx.note(f"pm grant {perm} on xport restored", "xport only")
    ctx.probe("permission", "granted again, no re-registration")
    ctx.wake("reregister")
    ctx.probe("permission", "after explicit re-registration")


def t_restart(ctx):
    ctx.sh("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", LAB)
    time.sleep(4)
    ctx.sh("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")
    time.sleep(2)
    ctx.sh("am", "kill", PACKAGE)
    ctx.probe("restart", "after app open, close and background kill")


def t_upgrade(ctx):
    # Raw survival: disable the gate flag so the restore receiver does not re-register, keep the scan.
    ctx.wake("configure", **{"wake-enabled": "false"})
    ctx.rig.adb(ctx.R, "install", "-r", APK, timeout=180)
    ctx.note("xport reinstalled in place (upgrade test, enabled=false)", "xport only")
    time.sleep(5)
    ctx.probe("upgrade", "after in-place upgrade, scan not re-registered (delivery => DISABLED)")
    ctx.wake("configure", **{"wake-enabled": "true"})
    ctx.rig.adb(ctx.R, "install", "-r", APK, timeout=180)
    ctx.note("xport reinstalled in place (upgrade test, enabled=true)", "xport only")
    time.sleep(8)
    ctx.probe("upgrade", "after in-place upgrade with MY_PACKAGE_REPLACED re-registration")


def t_disable(ctx):
    ctx.wake("configure", **{"wake-enabled": "false"})
    ctx.probe("disable", "flag disabled, platform scan still registered (stale-event path)", expect="DISABLED, no session")
    ctx.wake("unregister")
    ctx.probe("disable", "fully disabled (stopScan + PendingIntent cancel)", expect="no delivery")
    ctx.wake("register", **{"wake-slot": ctx.slot, "wake-prefer": "auto"})
    ctx.probe("disable", "re-enabled")


def unplugged(ctx):
    ctx.sh("dumpsys", "battery", "unplug")
    ctx.note("dumpsys battery unplug (simulated; lifecycle only, not energy)")


def replug(ctx):
    ctx.sh("dumpsys", "battery", "reset")
    ctx.note("dumpsys battery reset", "device state restored")


def step_to(ctx, kind, target):
    for _ in range(12):
        state = ctx.sh("dumpsys", "deviceidle", "get", kind).strip()
        if state == target:
            return True
        ctx.sh("dumpsys", "deviceidle", "step", kind)
        time.sleep(1)
    return ctx.sh("dumpsys", "deviceidle", "get", kind).strip() == target


def t_doze(ctx):
    ctx.sh("input", "keyevent", "KEYCODE_SLEEP")
    unplugged(ctx)
    try:
        for kind, target in (("light", "IDLE"), ("deep", "IDLE")):
            reached = step_to(ctx, kind, target)
            ctx.note(f"deviceidle step {kind} -> {target} reached={reached}")
            for transport in ("l2cap", "lan", "l2cap,lan"):
                ctx.probe("doze", f"{kind} idle via step (reached={reached})", transport=transport)
            ctx.sh("dumpsys", "deviceidle", "unforce")
    finally:
        ctx.sh("dumpsys", "deviceidle", "unforce")
        replug(ctx)


def t_saver(ctx):
    original = ctx.sh("settings", "get", "global", "low_power").strip()
    sticky = ctx.sh("settings", "get", "global", "low_power_sticky").strip()
    unplugged(ctx)
    try:
        ctx.sh("settings", "put", "global", "low_power", "1")
        ctx.note(f"Battery Saver on (settings global low_power 1; was {original})")
        time.sleep(3)
        for transport in ("l2cap", "lan"):
            ctx.probe("saver", "battery saver on", transport=transport)
    finally:
        ctx.sh("settings", "put", "global", "low_power", original if original in ("0", "1") else "0")
        if sticky not in ("null", ""):
            ctx.sh("settings", "put", "global", "low_power_sticky", sticky)
        ctx.note(f"Battery Saver restored to {original}", "device state restored")
        replug(ctx)


def t_bucket(ctx):
    try:
        for bucket in ("rare", "restricted"):
            ctx.sh("am", "set-standby-bucket", PACKAGE, bucket)
            ctx.note(f"xport standby bucket -> {bucket}", "xport only")
            for transport in ("l2cap", "lan"):
                ctx.probe("bucket", f"standby bucket {bucket}", transport=transport)
    finally:
        ctx.sh("am", "set-standby-bucket", PACKAGE, "active")
        ctx.note("xport standby bucket -> active (platform re-evaluates)", "xport only")


def t_flood(ctx):
    before = len(ws.read_log(ctx.rig, ctx.R))
    for kind, seconds in (("random", 120), ("replay", 60)):
        ctx.rig.instrument(ctx.I, bt.BT_TEST, {"bt-mode": "flood", "bt-flood": kind, "bt-seconds": seconds,
                                               "bt-flood-ms": 2000}, seconds + 60)
    time.sleep(3)
    log = ws.read_log(ctx.rig, ctx.R)[before:]
    decisions = {}
    for l in log:
        if " gate decision=" in l:
            d = ws.fields(l)["decision"]
            decisions[d] = decisions.get(d, 0) + 1
    sessions = [ws.fields(l) for l in log if " session result=" in l]
    ctx.rig.record(ctx.R, "FLOOD", {"wakes": sum(1 for l in log if " wake " in l), "decisions": decisions,
                                     "sessions": len(sessions), "sessionResults": [s.get("result") for s in sessions],
                                     "sessionCpuMs": [s.get("cpuMs") for s in sessions],
                                     "gateCpuMs": [ws.fields(l).get("cpuMs") for l in log if " gate decision=" in l][:40]})
    # A legitimate request straight after the flood shows the cost of the failure backoff.
    ctx.probe("flood", "legitimate request immediately after flood", timeout=25000)


def quota_lines(ctx):
    """The experiment package's own JobScheduler quota state (expedited-job time used and remaining). Lines that
    mention any other package are dropped; addresses are redacted."""
    text = ctx.sh("dumpsys", "jobscheduler", timeout=90).splitlines()
    out = []
    for i, line in enumerate(text):
        if PACKAGE in line:
            for nxt in text[i:i + 8]:
                low = nxt.lower()
                if (PACKAGE in nxt or "." not in nxt) and any(k in low for k in ("ej", "expedit", "quota", "remaining",
                                                                                  "session", "bucket", "timing")):
                    out.append(MAC.sub("<addr>", nxt.strip())[:200])
    return sorted(set(out))[:60]


def primary_requested(since_lines):
    """True when the primary agent has posted a new hardware request in the reservations log (we then yield)."""
    path = os.path.expanduser("~/.local/state/pumping-tracker/coordination/DEVICE_RESERVATIONS.md")
    lines = open(path).read().splitlines()[since_lines:]
    return any("| primary |" in l and any(k in l.lower() for k in ("request", "lock acquired", "need", "priority")) for l in lines)


def t_longidle(ctx):
    """Natural (not forced) idle: the responder lies screen-off and unplugged (simulated, so Doze can engage) for
    each interval in --idle-minutes, then the initiator opens the app once. Records the idle states reached.
    Yields early if the primary agent requests the hardware. Lifecycle evidence only, never an energy figure."""
    path = os.path.expanduser("~/.local/state/pumping-tracker/coordination/DEVICE_RESERVATIONS.md")
    mark = len(open(path).read().splitlines())
    unplugged(ctx)
    try:
        for minutes in [int(m) for m in ctx.args.idle_minutes.split(",")]:
            ctx.sh("input", "keyevent", "KEYCODE_SLEEP")
            seen = set()
            deadline = time.time() + minutes * 60
            while time.time() < deadline:
                if primary_requested(mark):
                    ctx.rig.record(ctx.R, "LONGIDLE", {"stopped": "primary requested hardware"})
                    return
                seen.add(ctx.sh("dumpsys", "deviceidle", "get", "deep").strip())
                time.sleep(300)
            ctx.rig.record(ctx.R, "LONGIDLE", {"idleMinutes": minutes, "deepStatesSeen": sorted(seen),
                                                "deepNow": ctx.sh("dumpsys", "deviceidle", "get", "deep").strip(),
                                                "lightNow": ctx.sh("dumpsys", "deviceidle", "get", "light").strip()})
            for transport in ("l2cap", "lan"):
                ctx.probe("longidle", f"after {minutes} min natural idle", transport=transport)
    finally:
        replug(ctx)


def t_quota(ctx):
    """Repeated wake-and-sync sessions with the expedited-job executor: per-session schedule-to-start latency,
    whether each ran as expedited, and the platform's expedited quota for the package before and after. Stays
    inside WakeGate's bounds (30 sessions per hour); a quota-exhausted run must fall back, not fail."""
    ctx.rig.record(ctx.R, "QUOTA", {"phase": "before", "bucket": ctx.sh("am", "get-standby-bucket", PACKAGE).strip(),
                                    "lines": quota_lines(ctx)})
    rows = [ctx.probe("quota", f"expedited session {i + 1} of {ctx.args.quota_sessions}")
            for i in range(ctx.args.quota_sessions)]
    ctx.rig.record(ctx.R, "QUOTA", {"phase": "after", "bucket": ctx.sh("am", "get-standby-bucket", PACKAGE).strip(),
                                    "lines": quota_lines(ctx),
                                    "sessions": [(r.get("session") or {}).get("result") for r in rows],
                                    "execs": [(r.get("session") or {}).get("exec") for r in rows]})


MAC = __import__("re").compile(r"([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")


def redacted(lines, keep, limit=120):
    out = []
    for line in lines:
        low = line.lower()
        if "name" in low or "alias" in low:
            continue  # device names are personal; never recorded
        if any(k in low for k in keep):
            out.append(MAC.sub("XX:XX:XX:XX:XX:XX", line.strip())[:200])
    return out[:limit]


def t_offload(ctx):
    """Passive diagnostics: is the registered filter offloaded, and how is the scan accounted?"""
    gatt = ctx.sh("dumpsys", "bluetooth_manager", timeout=90).splitlines()
    stats = ctx.sh("dumpsys", "batterystats", PACKAGE, timeout=90).splitlines()
    allow = ctx.sh("dumpsys", "deviceidle", "whitelist")
    ctx.rig.record(ctx.R, "ALLOWLIST", {"xportOnDeviceIdleAllowlist": PACKAGE in allow,
                                         "bucket": ctx.sh("am", "get-standby-bucket", PACKAGE).strip()})
    ctx.rig.record(ctx.R, "OFFLOAD", {
        "bluetoothManager": redacted(gatt, ("offload", "apcf", "filter", "tracking", "batch", "scanner", "xport",
                                             "scan mode", "le scan", "duty", "opportunistic", "pendingintent")),
        "batterystats": redacted(stats, ("bluetooth", "wakeup", "wake lock", "cpu:", "foreground", "background",
                                         "proc ", "uid")),
    })


TESTS = {"offload": t_offload, "baseline": t_baseline, "forcestop": t_forcestop, "bluetooth": t_bluetooth, "permission": t_permission,
         "restart": t_restart, "upgrade": t_upgrade, "disable": t_disable, "doze": t_doze, "saver": t_saver,
         "bucket": t_bucket, "flood": t_flood, "quota": t_quota,
         "longidle": t_longidle}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tests", nargs="+", choices=sorted(TESTS))
    parser.add_argument("--initiator", default="R5CR3050Z7T")
    parser.add_argument("--responder", default="R52N10VMWAA")
    parser.add_argument("--profile-open", action="store_true")
    parser.add_argument("--exec", default="job-auto", choices=["broadcast", "job-auto", "job-exp", "job-exp-net", "job-regular"],
                        help="woken phone's session executor (the qualification app uses job-auto)")
    parser.add_argument("--quota-sessions", type=int, default=10)
    parser.add_argument("--idle-minutes", default="120,120", help="longidle: comma-separated idle intervals")
    parser.add_argument("--note", default="")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    parser.add_argument("--output", default="dev-builds/transport-work/trials.jsonl")
    args = parser.parse_args()
    lock = ws.acquire_lock()
    rig = bt.Rig(args)
    devices = (args.initiator, args.responder)
    bt.reserve(f"| {bt.now()} | transport | {', '.join(devices)} | LOCK ACQUIRED run {rig.run_id}: lifecycle {' '.join(args.tests)} {args.note} | xport package only |")
    status = "error"
    try:
        bt.preflight(rig, devices)
        ctx = Ctx(rig, args)
        ctx.slot, _ = bt.pair(rig, ctx.I, ctx.R)
        lan = ws.wlan_ip(rig, ctx.I)
        ctx.wake("register", **{"wake-slot": ctx.slot, "wake-prefer": "auto", "wake-lan-host": lan, "wake-lan-port": 38494,
                                "wake-exec": args.exec})
        if args.profile_open:
            ctx.wake("configure", **{"wake-profile": "true"})
        ctx.sh("input", "keyevent", "KEYCODE_SLEEP")
        ws.wait_dead(rig, ctx.R)
        time.sleep(10)
        for name in args.tests:
            try:
                TESTS[name](ctx)
            except Exception as failure:  # keep going; every test restores its own state
                rig.record(ctx.R, "LIFECYCLE_ERROR", {"test": name, "error": repr(failure)[:400]})
        ctx.wake("unregister")
        status = "completed"
    finally:
        bt.reserve(f"| {bt.now()} | transport | {', '.join(devices)} | LOCK RELEASED run {rig.run_id} ({status}) | |")
        import fcntl
        fcntl.flock(lock, fcntl.LOCK_UN)
        lock.close()


if __name__ == "__main__":
    main()
