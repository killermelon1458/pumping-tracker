#!/usr/bin/env python3
"""Sleeping-peer synchronization trials: an initiator "opens the app" and a nearby process-dead,
screen-off responder is woken by its OS-owned BLE scan, connects back and runs one bidirectional E2EE
session (BLE L2CAP or the existing LAN socket transport).

Holds the shared exclusive hardware lock for the whole run and logs every device-state change in the
reservations log. Only the isolated experimental package is installed or driven. USB carries test
control and evidence retrieval only, never payloads, and no ADB command touches the responder between
the trigger and the end of its session. Results are appended as JSON lines.
"""
import argparse
import fcntl
import json
import os
import re
import subprocess
import sys
import time
import uuid

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bt_transport_trials as bt  # noqa: E402

PACKAGE = bt.PACKAGE
ACTIVITY = PACKAGE + "/app.pumping.sync.transport.session.OpenSyncActivity"


def acquire_lock():
    lock = open(bt.LOCK, "a+")
    if os.environ.get("PUMPING_LOCK_HELD") == "1":
        # This session's holder process already holds the flock for a whole batch. Unlocking this separate open
        # file description later is a no-op for the holder's lock.
        return lock
    started = time.time()
    while True:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            return lock
        except BlockingIOError:
            if time.time() - started > 1800:
                sys.exit("Shared hardware lock not acquired within 1800 s")
            time.sleep(5)


def sh(rig, device, *args, timeout=30):
    try:
        return rig.adb(device, "shell", *args, timeout=timeout).decode(errors="replace")
    except subprocess.CalledProcessError as failure:
        return (failure.stdout or b"").decode(errors="replace")


def pid(rig, device):
    return sh(rig, device, "pidof", PACKAGE).strip()


def state(rig, device):
    """Test-control reads only; none of these start the app process."""
    power = sh(rig, device, "dumpsys", "power")
    idle = sh(rig, device, "dumpsys", "deviceidle")
    package = sh(rig, device, "dumpsys", "package", PACKAGE)
    stopped = re.search(r"User 0:.*?stopped=(\w+)", package)
    return {
        "pid": pid(rig, device) or None,
        "wakefulness": (re.search(r"mWakefulness=(\w+)", power) or [None, None])[1],
        "deepIdle": (re.search(r"mState=(\w+)", idle) or [None, None])[1],
        "lightIdle": (re.search(r"mLightState=(\w+)", idle) or [None, None])[1],
        "charging": (re.search(r"mCharging=(\w+)", idle) or [None, None])[1],
        "bucket": sh(rig, device, "am", "get-standby-bucket", PACKAGE).strip(),
        "stopped": stopped.group(1) if stopped else None,
        # Owner-controlled; recorded, never changed by this harness.
        "batterySaver": "ON" if "Battery Saver is currently: ON" in power else "OFF",
    }


def after_session(rig, device):
    """Is the responder back to an inexpensive idle state? Process state, wakelocks, advertising."""
    out = {"pid": pid(rig, device) or None}
    if out["pid"]:
        procs = sh(rig, device, "dumpsys", "activity", "processes", PACKAGE)
        m = re.search(r"procState=(\w+)|curProcState=(\d+)", procs)
        out["procState"] = (m.group(1) or m.group(2)) if m else None
        m = re.search(r"oom: max=\d+ curRaw=\d+ setRaw=\d+ cur=(\d+)", procs)
        out["oomAdj"] = int(m.group(1)) if m else None
    locks = [l.strip() for l in sh(rig, device, "dumpsys", "power").splitlines()
             if "PARTIAL_WAKE_LOCK" in l and ("xport" in l or f"uid={out.get('uid', '')}" in l)]
    out["appWakeLocks"] = len([l for l in locks if "xport" in l])
    return out


def read_log(rig, device):
    try:
        text = rig.adb(device, "exec-out", "run-as", PACKAGE, "cat", "no_backup/ble-wake.log").decode(errors="replace")
    except subprocess.CalledProcessError:
        return []
    return [] if text.startswith("cat:") else [l for l in text.splitlines() if l.strip()]


def wlan_ip(rig, device):
    m = re.search(r"inet (\d+\.\d+\.\d+\.\d+)/", sh(rig, device, "ip", "-4", "addr", "show", "wlan0"))
    return m.group(1) if m else None


def fields(line):
    return dict(part.split("=", 1) for part in line.split() if "=" in part)


def verify(rig, device, slot):
    ok, text = rig.instrument(device, bt.BT_TEST, {"bt-mode": "secure-verify", "bt-slot": slot}, 90)
    for line in text.splitlines():
        if line.strip().startswith("BT_SECURE_VERIFY "):
            return json.loads(line.strip()[17:])
    return None


def trigger(rig, initiator, slot, args, timeout_ms):
    run = uuid.uuid4().hex[:12]
    offset, error = bt.device_offset_ms(rig, initiator)
    issued = time.time() * 1000
    if args.trigger == "activity":
        rig.adb(initiator, "shell", "am", "start", "-n", ACTIVITY, "--es", "slot", slot, "--es", "run", run,
                "--es", "transports", args.transport, "--el", "timeout", str(timeout_ms),
                "--ez", "reverse", "false" if getattr(args, "link", "race") == "forward" else "true",
                "--ez", "release", "false" if getattr(args, "no_release", False) else "true")
        deadline = time.time() + timeout_ms / 1000 + 20
        result = None
        while time.time() < deadline:
            time.sleep(1)
            try:
                text = rig.adb(initiator, "exec-out", "run-as", PACKAGE, "cat", f"no_backup/open-sync/{run}.json").decode()
            except subprocess.CalledProcessError:
                continue
            if text.startswith("{"):
                result = json.loads(text)
                break
    else:
        _, text = rig.instrument(initiator, bt.BT_TEST, {"bt-mode": "open-sync", "bt-slot": slot,
                                                         "bt-transports": args.transport, "bt-timeout": timeout_ms},
                                 timeout_ms / 1000 + 60)
        result = None
        for line in text.splitlines():
            if line.strip().startswith("BT_OPEN_SYNC "):
                result = json.loads(line.strip()[13:])
    if result and "doneWallMs" in result:
        # Host-observed interval: trigger command issued -> durable completion on the initiator.
        result["hostIssueToDoneMs"] = round(result["doneWallMs"] - offset - issued)
        result["clockErrorMs"] = round(error)
    return result


class Responder:
    """Screen-off control for the responder; every change is logged and restored."""
    def __init__(self, rig, device, args):
        self.rig, self.device, self.args = rig, device, args
        self.stay_on = sh(rig, device, "settings", "get", "global", "stay_on_while_plugged_in").strip()
        self.was_awake = "mWakefulness=Awake" in sh(rig, device, "dumpsys", "power")

    def __enter__(self):
        if self.args.sleep_responder:
            if self.stay_on not in ("0", "null", ""):
                sh(self.rig, self.device, "settings", "put", "global", "stay_on_while_plugged_in", "0")
                bt.reserve(f"| {bt.now()} | transport | {self.device} | stay_on_while_plugged_in {self.stay_on} -> 0 (sleeping responder) | device setting change |")
            sh(self.rig, self.device, "input", "keyevent", "KEYCODE_SLEEP")
        if self.args.simulate_unplug:
            sh(self.rig, self.device, "dumpsys", "battery", "unplug")
            bt.reserve(f"| {bt.now()} | transport | {self.device} | dumpsys battery unplug (simulated; lifecycle only, not energy) | device state change |")
        self.saver = sh(self.rig, self.device, "settings", "get", "global", "low_power").strip()
        self.saver_sticky = sh(self.rig, self.device, "settings", "get", "global", "low_power_sticky").strip()
        if self.args.saver and self.args.saver != ("on" if self.saver == "1" else "off"):
            # On the S21 (One UI) only the global setting takes effect; set-mode is ignored.
            sh(self.rig, self.device, "settings", "put", "global", "low_power", "1" if self.args.saver == "on" else "0")
            bt.reserve(f"| {bt.now()} | transport | {self.device} | Battery Saver {self.saver} -> {self.args.saver} (A/B; restored after run) | device setting change |")
            self.changed_saver = True
        if self.args.bucket:
            self.bucket = sh(self.rig, self.device, "am", "get-standby-bucket", PACKAGE).strip()
            sh(self.rig, self.device, "am", "set-standby-bucket", PACKAGE, self.args.bucket)
            bt.reserve(f"| {bt.now()} | transport | {self.device} | xport standby bucket {self.bucket} -> {self.args.bucket} | xport only |")
        return self

    def __exit__(self, *_):
        if getattr(self, "changed_saver", False):
            sh(self.rig, self.device, "settings", "put", "global", "low_power", self.saver)
            if self.saver_sticky not in ("null", ""):
                sh(self.rig, self.device, "settings", "put", "global", "low_power_sticky", self.saver_sticky)
            now = sh(self.rig, self.device, "settings", "get", "global", "low_power").strip()
            bt.reserve(f"| {bt.now()} | transport | {self.device} | Battery Saver restored to {self.saver} (now {now}, sticky {self.saver_sticky}) | device setting restored |")
        if self.args.force_idle:
            sh(self.rig, self.device, "dumpsys", "deviceidle", "unforce")
        if self.args.bucket:
            sh(self.rig, self.device, "am", "set-standby-bucket", PACKAGE, "active")
            bt.reserve(f"| {bt.now()} | transport | {self.device} | xport standby bucket reset to active (platform re-evaluates) | xport only |")
        if self.args.simulate_unplug:
            sh(self.rig, self.device, "dumpsys", "battery", "reset")
            bt.reserve(f"| {bt.now()} | transport | {self.device} | dumpsys battery reset | device state restored |")
        if self.args.sleep_responder and self.stay_on not in ("0", "null", ""):
            sh(self.rig, self.device, "settings", "put", "global", "stay_on_while_plugged_in", self.stay_on)
            if self.was_awake:
                sh(self.rig, self.device, "input", "keyevent", "KEYCODE_WAKEUP")
            bt.reserve(f"| {bt.now()} | transport | {self.device} | stay_on_while_plugged_in restored to {self.stay_on}{', screen woken as found' if self.was_awake else ''} | device setting restored |")


def seed(rig, device, slot, records):
    if records > 0:
        rig.instrument(device, bt.BT_TEST, {"bt-mode": "seed", "bt-slot": slot, "bt-records": records}, 120)


def configure(rig, device, **values):
    rig.instrument(device, bt.WAKE_TEST, {"wake-mode": "configure", **values}, 60)


def wait_dead(rig, device, seconds=15):
    deadline = time.time() + seconds
    while time.time() < deadline and pid(rig, device):
        time.sleep(1)
    return not pid(rig, device)


def one_trial(rig, args, slot, initiator, responder, totals, attempt_note=""):
    push = args.records if args.direction in ("push", "both") else 0
    pull = args.records if args.direction in ("pull", "both") else 0
    if args.interrupt != "NONE":
        configure(rig, responder, **{"wake-interrupt": args.interrupt})
    seed(rig, responder, slot, pull)
    seed(rig, initiator, slot, push)
    totals[initiator] += push
    totals[responder] += pull
    foreground = None
    if args.mode == "foreground":
        foreground = rig.background(responder, bt.BT_TEST, {
            "bt-mode": "session-client", "bt-slot": slot, "bt-transports": args.transport,
            "bt-lan-host": wlan_ip(rig, initiator) or "", "bt-wake-ms": 40000},
            ready_tag="BT_READY" if args.transport != "lan" else None)
        if args.transport == "lan":
            time.sleep(3)
    else:
        if not wait_dead(rig, responder):
            rig.record(responder, "NOTE", {"text": "responder process still alive before idle period"})
        if args.force_idle:
            sh(rig, responder, "dumpsys", "deviceidle", "force-idle")
            bt.reserve(f"| {bt.now()} | transport | {responder} | deviceidle force-idle (simulated Doze) | device state change |")
        time.sleep(args.idle)
    before = state(rig, responder)
    log_before = len(read_log(rig, responder)) if args.mode == "wake" else 0
    result = trigger(rig, initiator, slot, args, args.timeout)
    client = None
    if foreground:
        _, text = rig.finish(responder, *foreground, timeout=60)
        for line in text.splitlines():
            if line.strip().startswith("BT_SESSION_CLIENT "):
                client = json.loads(line.strip()[18:])
    time.sleep(3)
    idle_after = after_session(rig, responder)
    log = read_log(rig, responder)[log_before:] if args.mode == "wake" else []
    if args.force_idle:
        sh(rig, responder, "dumpsys", "deviceidle", "unforce")
        bt.reserve(f"| {bt.now()} | transport | {responder} | deviceidle unforce | device state restored |")
    session = next((fields(l) for l in log if " session result=" in l), None)
    wake = next((l for l in log if " wake " in l), None)
    row = {"scan": args.scan, "link": args.link, "release": not args.no_release, "exec": args.exec, "saverArg": args.saver, "budgetMs": args.budget, "scenario": args.direction, "transport": args.transport, "mode": args.mode, "trigger": args.trigger,
           "interrupt": args.interrupt if not attempt_note else "NONE", "attempt": attempt_note or "first",
           "idleSeconds": args.idle, "records": args.records, "responderBefore": before, "initiator": result,
           "responderSession": session, "foregroundClient": client, "responderAfter": idle_after,
           "responderLog": [" ".join(l.split()[2:]) for l in log]}
    if wake and result and result.get("startWallMs"):
        row["triggerToWakeMs"] = int(wake.split()[0]) - int(result["startWallMs"])
    rig.record(initiator, "OPEN_SYNC_TRIAL", row)
    return result


def run(rig, args):
    initiator, responder = args.initiator, args.responder
    slot, _ = bt.pair(rig, initiator, responder)
    totals = {initiator: 0, responder: 0}
    lan = wlan_ip(rig, initiator)
    if args.mode == "wake":
        extras = {"wake-mode": "register", "wake-slot": slot, "wake-prefer": args.prefer, "wake-scan": args.scan,
                  "wake-reverse": "false" if args.link == "forward" else "true", "wake-link": args.link,
                  "wake-budget": str(args.budget), "wake-release": "false" if args.no_release else "true",
                  "wake-exec": args.exec}
        if "lan" in args.transport and lan:
            extras.update({"wake-lan-host": lan, "wake-lan-port": 38494})
        rig.instrument(responder, bt.WAKE_TEST, extras, 90)
    passed = 0
    with Responder(rig, responder, args):
        for i in range(args.repeat):
            result = one_trial(rig, args, slot, initiator, responder, totals)
            if args.interrupt != "NONE":
                # The interrupted attempt leaves durable pending state; a later opportunity must finish it
                # without double application. Wait out the gate's failure backoff first.
                time.sleep(17)
                saved = args.direction
                args.direction = "none"
                result = one_trial(rig, args, slot, initiator, responder, totals, attempt_note="recovery")
                args.direction = saved
            ini = verify(rig, initiator, slot)
            res = verify(rig, responder, slot)
            durable = bool(ini and res and ini["counts"] == res["counts"] and ini["pending"] == 0 and res["pending"] == 0)
            ok = bool(result and result.get("completed")) and durable
            passed += ok
            rig.record(initiator, "OPEN_SYNC_VERIFY", {"trial": i, "initiator": ini, "responder": res,
                                                        "durableAgreement": durable, "passed": ok})
            if i + 1 < args.repeat:
                time.sleep(args.gap)
    if args.mode == "wake" and not args.keep_registered:
        rig.instrument(responder, bt.WAKE_TEST, {"wake-mode": "unregister"}, 60)
    rig.record(initiator, "RUN_SUMMARY", {"command": "opensync", "passed": passed, "of": args.repeat, "note": args.note})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--initiator", default="R5CR3050Z7T")
    parser.add_argument("--responder", default="R52N10VMWAA")
    parser.add_argument("--direction", choices=["push", "pull", "both", "none"], default="pull")
    parser.add_argument("--transport", choices=["l2cap", "lan", "l2cap,lan"], default="l2cap")
    parser.add_argument("--prefer", choices=["auto", "lan", "l2cap"], default="auto")
    parser.add_argument("--mode", choices=["wake", "foreground"], default="wake")
    parser.add_argument("--trigger", choices=["activity", "instrumentation"], default="activity")
    parser.add_argument("--interrupt", choices=["NONE", "AFTER_PULL", "DURING_PUSH"], default="NONE")
    parser.add_argument("--records", type=int, default=3)
    parser.add_argument("--idle", type=int, default=20, help="seconds between responder process death and trigger")
    parser.add_argument("--timeout", type=int, default=30000)
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--gap", type=int, default=10)
    parser.add_argument("--sleep-responder", action="store_true")
    parser.add_argument("--simulate-unplug", action="store_true")
    parser.add_argument("--force-idle", action="store_true")
    parser.add_argument("--bucket", choices=["active", "working_set", "frequent", "rare", "restricted"])
    parser.add_argument("--keep-registered", action="store_true")
    parser.add_argument("--scan", choices=["lowpower", "balanced"], default="lowpower", help="responder wake scan mode")
    parser.add_argument("--budget", type=int, default=20000, help="responder session budget ms (<= 50000)")
    parser.add_argument("--saver", choices=["on", "off"], help="temporarily set responder Battery Saver (restored)")
    parser.add_argument("--link", choices=["race", "forward", "reverse"], default="race",
                        help="L2CAP link: woken peer dials (forward), initiator dials the peer's offer (reverse), or race")
    parser.add_argument("--exec", choices=["broadcast", "job-exp", "job-exp-net", "job-exp-local", "job-regular"],
                        default="broadcast", help="where the woken peer runs its session (broadcast goAsync or a job)")
    parser.add_argument("--no-release", action="store_true",
                        help="do not release dialled LE links after the session (A/B control for LeLinkRelease)")
    parser.add_argument("--note", default="")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    parser.add_argument("--output", default="dev-builds/transport-work/trials.jsonl")
    args = parser.parse_args()
    if args.initiator == args.responder:
        parser.error("Select two distinct dedicated devices")
    if args.interrupt == "AFTER_PULL" and args.direction not in ("push", "both"):
        parser.error("AFTER_PULL needs initiator records (push or both)")
    if args.interrupt == "DURING_PUSH" and args.direction not in ("pull", "both"):
        parser.error("DURING_PUSH needs responder records (pull or both)")
    os.makedirs(os.path.dirname(args.output), exist_ok=True)
    lock = acquire_lock()
    rig = bt.Rig(args)
    devices = (args.initiator, args.responder)
    bt.reserve(f"| {bt.now()} | transport | {', '.join(devices)} | LOCK ACQUIRED run {rig.run_id}: opensync {args.note} | xport package only |")
    status = "error"
    try:
        bt.preflight(rig, devices)
        run(rig, args)
        status = "completed"
    finally:
        bt.reserve(f"| {bt.now()} | transport | {', '.join(devices)} | LOCK RELEASED run {rig.run_id} ({status}) | |")
        fcntl.flock(lock, fcntl.LOCK_UN)
        lock.close()


if __name__ == "__main__":
    main()
