#!/usr/bin/env python3
"""Bounded Bluetooth LE L2CAP endurance trials with resource accounting (cycle 3, workstream 1).

    run --variant NAME [--variant NAME ...] [--cycles N]

Variants (host = BluetoothServerSocket on one phone; client dials it N times, sequentially):
    s21host-eof    S21 hosts, tablet dials; host reads to end of stream before closing (our transport)
    s21host-early  S21 hosts, tablet dials; host closes right after its reply
    s21host-fail   tablet dials a PSM nobody listens on, N times (failed-connection accounting)
    tabhost-eof    tablet hosts, S21 dials (the direction that times out in the controller)
    *-release      the dialling side then attaches and disconnects a GATT client to the same peer (mitigation)

--recover (Transport-002): after a failed connection the client rescans for the host's advertisement and
reports whether it was still visible at the same address and PSM (booleans only), then retries that cycle
once with the fresh result. Separates raw LE connection reliability from what a sync session sees.

Per cycle, the fixture reports the app process's open descriptors and socket descriptors. Around each
variant the harness snapshots Bluetooth stack state from dumpsys, as COUNTS ONLY (no addresses, names or
other apps): open LE ACL links on the S21 (GD shim table) and, on the tablet, LE links still open according
to its ACL connect/disconnect event log. A final snapshot 30 s after both test processes have exited tests
whether anything persists after process termination.

Stopping conditions: the fixture stops a variant after 3 consecutive unexpected failures, and the harness
stops the whole run when 3 or more LE links have accumulated beyond the starting count, so a degraded stack
is not stressed further. Bluetooth is never toggled by this tool.
"""
import argparse
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bt_transport_trials as bt  # noqa: E402
import ble_wake_sync as ws  # noqa: E402

S21, TAB = "R5CR3050Z7T", "R52N10VMWAA"
VARIANTS = {
    "s21host-eof": (S21, TAB, {"bt-close": "eof"}, {}),
    "s21host-early": (S21, TAB, {"bt-close": "early"}, {}),
    "s21host-fail": (S21, TAB, {"bt-close": "eof"}, {"bt-fail": "true"}),
    "tabhost-eof": (TAB, S21, {"bt-close": "eof"}, {}),
    "s21host-fail-release": (S21, TAB, {"bt-close": "eof"}, {"bt-fail": "true", "bt-release": "gatt"}),
    "tabhost-eof-release": (TAB, S21, {"bt-close": "eof"}, {"bt-release": "gatt"}),
    "s21host-eof-release": (S21, TAB, {"bt-close": "eof"}, {"bt-release": "gatt"}),
}


def le_links(rig, device):
    """Counts only. S21 (API 34 GD shim): active LE ACL entries. Tablet (API 32): LE links whose CONNECTED
    event in the Bluetooth event log has no matching DISCONNECTED event (bounded by the log's ring)."""
    text = ws.sh(rig, device, "dumpsys", "bluetooth_manager", timeout=90)
    shim = len(re.findall(r"shim::legacy::acl remote_addr:\S+ handle:\S+ transport:BT_TRANSPORT_LE", text))
    opened = {}
    for m in re.finditer(r"ACTION_ACL_(CONNECTED|DISCONNECTED), device is (\S+?),.*?transport is 2", text):
        if m.group(1) == "CONNECTED":
            opened[m.group(2)] = True
        else:
            opened.pop(m.group(2), None)
    l2cap = re.search(r"Bluetooth sock l2cap\s*\n((?:\s*socket_id:\d+ channel:\d+\s*\n)*)", text)
    return {"shimLeAcl": shim, "logOpenLe": len(opened),
            "stackL2capSockets": len(re.findall(r"socket_id", l2cap.group(1))) if l2cap else None}


def snapshot(rig, label):
    state = {d: le_links(rig, d) for d in (S21, TAB)}
    rig.record(S21, "BT_STACK_SNAPSHOT", {"label": label, "S21": state[S21], "Tab": state[TAB]})
    return state


def links(state):
    return state[S21]["shimLeAcl"] + state[TAB]["logOpenLe"]


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["run", "snapshot"])
    parser.add_argument("--variant", action="append", choices=sorted(VARIANTS))
    parser.add_argument("--cycles", type=int, default=10)
    parser.add_argument("--gap-ms", type=int, default=1500)
    parser.add_argument("--recover", action="store_true", help="rescan and retry a failed cycle once")
    parser.add_argument("--note", default="")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    parser.add_argument("--output", default="dev-builds/transport-work/trials.jsonl")
    args = parser.parse_args()
    lock = ws.acquire_lock()
    rig = bt.Rig(args)
    if args.command == "snapshot":
        try:
            snapshot(rig, args.note or "snapshot")
        finally:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_UN)
        return
    if not args.variant:
        parser.error("run needs --variant")
    bt.reserve(f"| {bt.now()} | transport | {S21}, {TAB} | LOCK ACQUIRED run {rig.run_id}: BLE L2CAP endurance "
               f"{','.join(args.variant)} x{args.cycles} {args.note} | xport package only; no Bluetooth toggling |")
    status = "error"
    try:
        bt.preflight(rig, (S21, TAB))
        start = snapshot(rig, "start")
        for name in args.variant:
            host, client, host_extras, client_extras = VARIANTS[name]
            before = snapshot(rig, f"{name}:before")
            process, lines, reader = rig.background(host, bt.BT_TEST, {"bt-mode": "endure-host", "bt-cycles": args.cycles,
                                                                       "bt-seconds": 40 + args.cycles * 15, **host_extras})
            try:
                rig.instrument(client, bt.BT_TEST, {"bt-mode": "endure-client", "bt-cycles": args.cycles,
                                                    "bt-gap-ms": args.gap_ms, "bt-recover": str(args.recover).lower(), **client_extras}, timeout=60 + args.cycles * 20)
            finally:
                bt.stop_host(rig, host)
                rig.finish(host, process, lines, reader, timeout=30)
            after = snapshot(rig, f"{name}:after")
            time.sleep(30)
            settled = snapshot(rig, f"{name}:after+30s (processes exited)")
            rig.record(S21, "BT_ENDURE_VARIANT", {"variant": name, "gapMs": args.gap_ms, "recover": args.recover, "linksBefore": links(before), "linksAfter": links(after),
                                                  "linksSettled": links(settled), "note": args.note})
            if links(settled) - links(start) >= 3:
                rig.record(S21, "BT_ENDURE_STOP", {"reason": "3+ LE links accumulated; not stressing further"})
                break
        status = "completed"
    finally:
        bt.reserve(f"| {bt.now()} | transport | {S21}, {TAB} | LOCK RELEASED run {rig.run_id} endurance ({status}) | |")
        import fcntl
        fcntl.flock(lock, fcntl.LOCK_UN)
        lock.close()


if __name__ == "__main__":
    main()
