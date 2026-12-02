#!/usr/bin/env python3
"""Unattended, battery-powered BLE wake qualification run (paired-profile design).

    run --profile {baseline,scan,workload,advertise} --hours H

1. Takes the shared hardware lock and keeps it until the run has been collected.
2. Configures both phones over USB: an hourly local battery sampler on both (identical in every profile,
   so its cost cancels in paired comparisons), plus the profile's radio work:
     baseline  - no wake scan, no requests
     scan      - filtered PendingIntent wake scan registered on both phones, no requests
     workload  - scan on the responder; the initiator makes one bounded sync request every 30 min and
                 commits one synthetic record every third request
     advertise - the initiator makes the same requests with no responder registered (failed discovery)
3. Waits for the owner to PHYSICALLY disconnect both USB cables (genuine battery power; no wireless
   debugging, no ADB during the run), then for reconnection after the run.
4. Collects the on-device logs and a battery-only excerpt of the platform battery history (level and
   charge fields only; other apps' names are never stored), then removes all configuration.

--simulate MINUTES replaces physical disconnection with `dumpsys battery unplug` while USB stays
connected. Such a run is a pipeline and lifecycle check only and is labelled as not an energy measurement.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bt_transport_trials as bt  # noqa: E402
import ble_wake_sync as ws  # noqa: E402

PACKAGE = bt.PACKAGE


def connected(rig, device):
    try:
        return rig.adb(device, "get-state", timeout=10).strip() == b"device"
    except Exception:
        return False


def battery(rig, device):
    text = ws.sh(rig, device, "dumpsys", "battery")
    pick = lambda key: (re.search(rf"{key}: (\S+)", text) or [None, None])[1]
    return {"level": pick("level"), "chargeCounter": pick("Charge counter"), "usb": pick("USB powered"),
            "ac": pick("AC powered"), "status": pick("status"), "wallMs": int(time.time() * 1000)}


def history_excerpt(rig, device):
    """Battery level/charge transitions only. Wakelock, job and app names are discarded."""
    text = ws.sh(rig, device, "dumpsys", "batterystats", "--history", timeout=180)
    rows = []
    for line in text.splitlines():
        m = re.match(r"\s*(\+[\dhms]+|\S*\d+ms)\s+\((\d+)\)\s+(\d{3})\s", line)
        if not m:
            continue
        keep = re.findall(r"(status=\w+|plug=\w+|charge=\d+|volt=\d+|temp=\d+|[+-]plugged|[+-]screen|[+-]device_idle=\w+|device_idle=\w+)", line)
        rows.append(f"{m.group(1)} level={m.group(3)} " + " ".join(keep))
    return rows


def instrument(rig, device, mode, **extra):
    return rig.instrument(device, bt.BT_TEST, {"bt-mode": mode, **extra}, 120)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["run"])
    parser.add_argument("--profile", choices=["baseline", "scan", "workload", "advertise"], required=True)
    parser.add_argument("--hours", type=float, default=8)
    parser.add_argument("--initiator", default="R5CR3050Z7T")
    parser.add_argument("--responder", default="R52N10VMWAA")
    parser.add_argument("--interval", type=int, default=30, help="initiator request interval, minutes")
    parser.add_argument("--sample-interval", type=int, default=60, help="sampler interval, minutes")
    parser.add_argument("--simulate", type=int, help="simulated unplug for this many minutes (not energy)")
    parser.add_argument("--note", default="")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    parser.add_argument("--output", default="dev-builds/transport-work/trials.jsonl")
    args = parser.parse_args()
    lock = ws.acquire_lock()
    rig = bt.Rig(args)
    I, R = args.initiator, args.responder
    devices = (I, R)
    folder = f"dev-builds/transport-work/battery/{rig.run_id}"
    os.makedirs(folder, exist_ok=True)
    label = "SIMULATED unplug (not energy)" if args.simulate else "physical disconnection"
    bt.reserve(f"| {bt.now()} | transport | {I}, {R} | LOCK ACQUIRED run {rig.run_id}: battery {args.profile} {args.hours} h, {label} {args.note} | xport package only; lock held for the whole run |")
    status = "error"
    slot = None
    try:
        bt.preflight(rig, devices)
        if args.profile in ("scan", "workload", "advertise"):
            slot, _ = bt.pair(rig, I, R)
        if args.profile in ("scan", "workload"):
            rig.instrument(R, bt.WAKE_TEST, {"wake-mode": "register", "wake-slot": slot}, 90)
        if args.profile == "scan":
            rig.instrument(I, bt.WAKE_TEST, {"wake-mode": "register", "wake-slot": slot}, 90)
        # The sampler is identical on both phones in every profile.
        if args.profile in ("workload", "advertise"):
            instrument(rig, I, "battery-start", **{"bt-profile": "sync", "bt-slot": slot, "bt-interval-min": args.interval,
                                                   "bt-hours": args.hours, "bt-seed-every": 3 if args.profile == "workload" else 0})
        else:
            instrument(rig, I, "battery-start", **{"bt-profile": "idle", "bt-interval-min": args.sample_interval, "bt-hours": args.hours})
        instrument(rig, R, "battery-start", **{"bt-profile": "idle", "bt-interval-min": args.sample_interval, "bt-hours": args.hours})
        for d in devices:
            ws.sh(rig, d, "input", "keyevent", "KEYCODE_SLEEP")
        start = {d: battery(rig, d) for d in devices}
        rig.record(I, "BATTERY_START", {"profile": args.profile, "hours": args.hours, "label": label, "start": start})
        if args.simulate:
            for d in devices:
                ws.sh(rig, d, "dumpsys", "battery", "unplug")
            bt.reserve(f"| {bt.now()} | transport | {I}, {R} | dumpsys battery unplug (simulated) | device state change |")
            time.sleep(args.simulate * 60)
            for d in devices:
                ws.sh(rig, d, "dumpsys", "battery", "reset")
            bt.reserve(f"| {bt.now()} | transport | {I}, {R} | dumpsys battery reset | device state restored |")
        else:
            print(f"\nOWNER ACTION: physically unplug both phones ({I}, {R}) now and leave them, screens off, "
                  f"about 1-2 m apart for {args.hours} h. Then reconnect both cables.\n", flush=True)
            deadline = time.time() + 4 * 3600
            while any(connected(rig, d) for d in devices):
                if time.time() > deadline:
                    raise RuntimeError("Phones were not disconnected within 4 h; nothing was measured")
                time.sleep(30)
            unplugged = time.time()
            rig.record(I, "BATTERY_UNPLUGGED", {"wallMs": int(unplugged * 1000)})
            while not all(connected(rig, d) for d in devices):
                time.sleep(60)
            rig.record(I, "BATTERY_REPLUGGED", {"wallMs": int(time.time() * 1000), "hoursUnplugged": round((time.time() - unplugged) / 3600, 2)})
        end = {d: battery(rig, d) for d in devices}
        for d in devices:
            instrument(rig, d, "battery-stop")
            try:
                text = rig.adb(d, "exec-out", "run-as", PACKAGE, "cat", "no_backup/battery-run.log").decode()
            except subprocess.CalledProcessError:
                text = ""
            with open(f"{folder}/{d}-battery-run.log", "w") as f:
                f.write(text)
            with open(f"{folder}/{d}-ble-wake.log", "w") as f:
                f.write("\n".join(ws.read_log(rig, d)))
            with open(f"{folder}/{d}-history.txt", "w") as f:
                f.write("\n".join(history_excerpt(rig, d)))
        rig.record(I, "BATTERY_END", {"profile": args.profile, "label": label, "end": end, "folder": folder})
        status = "completed"
    finally:
        for d in devices:
            if connected(rig, d):
                try:
                    if args.simulate:
                        ws.sh(rig, d, "dumpsys", "battery", "reset")
                    rig.instrument(d, bt.WAKE_TEST, {"wake-mode": "unregister"}, 90)
                    instrument(rig, d, "battery-stop")
                except Exception as failure:
                    rig.record(d, "CLEANUP_ERROR", {"error": repr(failure)[:300]})
        bt.reserve(f"| {bt.now()} | transport | {I}, {R} | LOCK RELEASED run {rig.run_id} battery ({status}) | |")
        import fcntl
        fcntl.flock(lock, fcntl.LOCK_UN)
        lock.close()


if __name__ == "__main__":
    main()
