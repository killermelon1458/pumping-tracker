#!/usr/bin/env python3
"""Independent-transport physical trials on dedicated USB-controlled test devices.

Holds the shared exclusive hardware lock for the whole run. Installs and drives only the isolated
experimental package (dev.killermelon1458.pumping.debug.xport), never the official debug package.
USB carries commands, public pairing fixtures and printed results only. Data crosses the radio
under test. Results are appended as JSON lines.
"""
import argparse
import fcntl
import json
import os
import re
import subprocess
import sys
import threading
import time
import uuid
from datetime import datetime

LOCK = "/home/obtuse/.local/state/pumping-tracker/locks/android-hardware.lock"
RESERVATIONS = "/home/obtuse/.local/state/pumping-tracker/coordination/DEVICE_RESERVATIONS.md"
PACKAGE = "dev.killermelon1458.pumping.debug.xport"
OFFICIAL = "dev.killermelon1458.pumping.debug"
RUNNER = PACKAGE + ".test/app.pumping.SyntheticTestRunner"
BT_TEST = "app.pumping.BluetoothTransportFixtureTest#fixture"
PREVIEW_TEST = "app.pumping.SecurePreviewDeviceTest#twoDeviceFixture"
ENVELOPE_TEST = "app.pumping.EnvelopeSizeMeasurementTest"
P2P_TEST = "app.pumping.WifiDirectProbeTest#probe"
WAKE_TEST = "app.pumping.BleWakeFixtureTest#wake"
AWARE_TEST = "app.pumping.WifiAwareFixtureTest#fixture"
TAGS = ("BT_", "ENVELOPE", "SYNTHETIC_LATENCY", "P2P_RESULT", "AWARE_")


def now():
    return datetime.now().strftime("%Y-%m-%d %H:%M:%S")


class Rig:
    def __init__(self, args):
        self.args = args
        self.out = open(args.output, "a", encoding="utf-8")
        self.run_id = uuid.uuid4().hex[:8]

    def adb(self, device, *args, timeout=30, **kwargs):
        return subprocess.run([self.args.adb, "-s", device, *args], check=True,
                              capture_output=True, timeout=timeout, **kwargs).stdout

    def record(self, device, tag, payload):
        row = {"run": self.run_id, "time": now(), "device": device, "tag": tag, **payload}
        self.out.write(json.dumps(row) + "\n")
        self.out.flush()
        print(json.dumps(row), flush=True)

    def instrument_command(self, device, test, extras):
        flat = []
        for key, value in extras.items():
            flat += ["-e", key, str(value)]
        return [self.args.adb, "-s", device, "shell", "am", "instrument", "-w", "-e", "class", test, *flat, RUNNER]

    def parse(self, device, text):
        for line in text.splitlines():
            line = line.strip()
            if not line.startswith(TAGS):
                continue
            tag, _, rest = line.partition(" ")
            try:
                payload = json.loads(rest)
            except json.JSONDecodeError:
                payload = {"text": rest}
            self.record(device, tag, payload)

    def instrument(self, device, test, extras, timeout=300):
        result = subprocess.run(self.instrument_command(device, test, extras), stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=timeout)
        text = result.stdout.decode(errors="replace")
        self.parse(device, text)
        ok = "OK (1 test)" in text or re.search(r"OK \(\d+ tests?\)", text) is not None
        if not ok:
            self.record(device, "FAILED", {"test": test, "extras": extras, "tail": text[-1500:]})
        return ok, text

    def background(self, device, test, extras, ready_tag="BT_READY", timeout=60):
        """Start a server instrumentation and wait until it prints its ready line."""
        process = subprocess.Popen(self.instrument_command(device, test, extras), stdout=subprocess.PIPE,
                                   stderr=subprocess.STDOUT)
        lines = []
        ready = threading.Event()

        def pump():
            for raw in process.stdout:
                line = raw.decode(errors="replace")
                lines.append(line)
                if ready_tag and line.strip().startswith(ready_tag):
                    ready.set()
        reader = threading.Thread(target=pump, daemon=True)
        reader.start()
        if ready_tag and not ready.wait(timeout):
            process.terminate()
            raise RuntimeError(f"{device}: server did not become ready:\n{''.join(lines)[-1500:]}")
        return process, lines, reader

    def finish(self, device, process, lines, reader, timeout=240):
        try:
            process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            process.terminate()
        reader.join(5)
        text = "".join(lines)
        self.parse(device, text)
        return "OK (1 test)" in text, text


def reserve(note):
    with open(RESERVATIONS, "a", encoding="utf-8") as log:
        log.write(note + "\n")


def primary_activity():
    """Host processes that indicate the primary agent is using devices or building."""
    rows = subprocess.run(["ps", "-eo", "pid,args"], capture_output=True, text=True).stdout.splitlines()
    busy = []
    for row in rows:
        if "bt_transport_trials" in row or "grep" in row:
            continue
        if ("am instrument" in row and OFFICIAL + ".test/" in row) or "secure_preview_" in row:
            busy.append(row.strip()[:160])
        if "Syncthing-Git/pumping-tracker" in row and ("gradle" in row.lower()) and "GradleDaemon" not in row:
            busy.append(row.strip()[:160])
    return busy


def preflight(rig, devices):
    busy = primary_activity()
    if busy:
        raise RuntimeError("Primary-agent device activity detected; not proceeding:\n" + "\n".join(busy))
    for device in devices:
        if rig.adb(device, "reverse", "--list").strip() or rig.adb(device, "forward", "--list").strip():
            raise RuntimeError(f"{device}: ADB tunnels present; refusing wireless qualification")
        usb = rig.adb(device, "shell", "getprop", "sys.usb.config").lower()
        if b"rndis" in usb or b"ncm" in usb:
            raise RuntimeError(f"{device}: USB tethering active")
        processes = rig.adb(device, "shell", "ps", "-A").decode(errors="replace")
        rig.record(device, "PREFLIGHT", {
            "officialTestProcess": OFFICIAL + ".test" in processes,
            "battery": rig.adb(device, "shell", "dumpsys", "battery").decode().split("level:")[1].split()[0],
        })


def install(rig, devices):
    apk = "app/build/outputs/apk/debug/app-debug.apk"
    test = "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    for device in devices:
        rig.adb(device, "install", "-r", apk, timeout=180)
        rig.adb(device, "install", "-r", "-t", test, timeout=180)
        sdk = int(rig.adb(device, "shell", "getprop", "ro.build.version.sdk").strip())
        grants = (["android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_ADVERTISE",
                   "android.permission.BLUETOOTH_CONNECT"] if sdk >= 31 else ["android.permission.ACCESS_FINE_LOCATION"])
        # The platform dialog grants FINE and COARSE together; API 31-32 location checks require COARSE too.
        grants += (["android.permission.NEARBY_WIFI_DEVICES"] if sdk >= 33 else
                   ["android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"])
        for permission in sorted(set(grants)):
            rig.adb(device, "shell", "pm", "grant", PACKAGE, permission)
        version = rig.adb(device, "shell", "dumpsys", "package", PACKAGE).decode()
        rig.record(device, "INSTALL", {"package": PACKAGE, "sdk": sdk,
                                       "version": re.search(r"versionName=(\S+)", version).group(1)})


def wake(rig, devices):
    for device in devices:
        rig.adb(device, "shell", "input", "keyevent", "KEYCODE_WAKEUP")


def pair(rig, initiator, responder):
    """Two-artifact physical-QR substitute: public artifacts move over USB, exactly as the LAN harness."""
    slot = "bt" + uuid.uuid4().hex[:10]
    folder = "files/secure-preview-fixtures/" + slot

    def run_as(device, *args, **kwargs):
        return rig.adb(device, "exec-out", "run-as", PACKAGE, *args, **kwargs)

    def write(device, name, value):
        rig.adb(device, "shell", "-T", "run-as", PACKAGE, "sh", "-c", f"'cat > {folder}/{name}'", input=value)
        if run_as(device, "cat", f"{folder}/{name}") != value:
            raise RuntimeError("Public pairing fixture did not transfer intact")

    def transfer(source, target):
        run_as(target, "mkdir", "-p", folder)
        for old, new in (("artifact", "incoming"), ("fingerprint", "compared")):
            write(target, new, run_as(source, "cat", f"{folder}/{old}"))

    for device, action in ((initiator, "invite"),):
        ok, text = rig.instrument(device, PREVIEW_TEST, {"previewSlot": slot, "previewAction": action}, 90)
        if not ok:
            raise RuntimeError("invite failed")
    transfer(initiator, responder)
    if not rig.instrument(responder, PREVIEW_TEST, {"previewSlot": slot, "previewAction": "respond"}, 90)[0]:
        raise RuntimeError("respond failed")
    transfer(responder, initiator)
    if not rig.instrument(initiator, PREVIEW_TEST, {"previewSlot": slot, "previewAction": "complete"}, 90)[0]:
        raise RuntimeError("complete failed")
    rig.record(initiator, "PAIRED", {"slot": slot})
    return slot, folder


def set_wifi(rig, devices, enabled):
    state = "enabled" if enabled else "disabled"
    for device in devices:
        rig.adb(device, "shell", "cmd", "wifi", "set-wifi-enabled", state)
    reserve(f"| {now()} | transport | {', '.join(devices)} | Wi-Fi {state} for coexistence measurement | device setting change |")
    if not enabled:
        time.sleep(3)
        return
    for device in devices:
        deadline = time.time() + 60
        while time.time() < deadline:
            status = rig.adb(device, "shell", "cmd", "wifi", "status").decode(errors="replace")
            if "Wifi is connected" in status:
                break
            time.sleep(2)
        rig.record(device, "WIFI_RESTORED", {"connected": "Wifi is connected" in status})


class StayAwake:
    """Temporarily sets stay_on_while_plugged_in and wakes the device; restores the original value."""
    def __init__(self, rig, device):
        self.rig, self.device = rig, device
        self.original = rig.adb(device, "shell", "settings", "get", "global", "stay_on_while_plugged_in").decode().strip()

    def __enter__(self):
        self.rig.adb(self.device, "shell", "svc", "power", "stayon", "usb")
        self.rig.adb(self.device, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
        self.rig.adb(self.device, "shell", "wm", "dismiss-keyguard")
        reserve(f"| {now()} | transport | {self.device} | stay_on_while_plugged_in {self.original} -> usb, wake | device setting change |")
        time.sleep(2)
        return self

    def __exit__(self, *_):
        value = self.original if self.original.isdigit() else "0"
        self.rig.adb(self.device, "shell", "settings", "put", "global", "stay_on_while_plugged_in", value)
        reserve(f"| {now()} | transport | {self.device} | stay_on_while_plugged_in restored to {value} | device setting restored |")


def p2p_trial(rig, server, client, extras, host):
    process = None
    if host:
        process, lines, reader = rig.background(server, P2P_TEST, {"p2p-mode": "group", "p2p-hold-seconds": 45},
                                                ready_tag="P2P_RESULT", timeout=60)
    try:
        ok, _ = rig.instrument(client, P2P_TEST, extras, 120)
    finally:
        if process:
            rig.finish(server, process, lines, reader, timeout=60)
    return ok


def device_offset_ms(rig, device):
    """Device wall clock minus host wall clock, in ms (USB round trip bounds the error)."""
    before = time.time() * 1000
    value = int(rig.adb(device, "shell", "date", "+%s%3N").strip())
    after = time.time() * 1000
    return value - (before + after) / 2, (after - before) / 2


def wake_trial(rig, advertiser, scanner, scenario, window):
    rig.instrument(scanner, WAKE_TEST, {"wake-mode": "register"}, 60)
    time.sleep(2)
    try:
        alive = rig.adb(scanner, "shell", "pidof", PACKAGE).strip()
    except subprocess.CalledProcessError:
        alive = b""
    if scenario == "forcestop":
        rig.adb(scanner, "shell", "am", "force-stop", PACKAGE)
    wakefulness = re.search(rb"mWakefulness=(\w+)", rig.adb(scanner, "shell", "dumpsys", "power")).group(1).decode()
    idle = rig.adb(scanner, "shell", "dumpsys", "deviceidle", "get", "deep").decode().strip()
    offset, error = device_offset_ms(rig, scanner)
    process, lines, reader = rig.background(advertiser, BT_TEST, {"bt-mode": "server", "bt-seconds": window + 10,
                                                                 "bt-adv": "lowlatency"})
    ready = time.time() * 1000 + offset
    time.sleep(window)
    stop_host(rig, advertiser)
    rig.finish(advertiser, process, lines, reader, timeout=30)
    ok, text = rig.instrument(scanner, WAKE_TEST, {"wake-mode": "read"}, 60)
    records = []
    for line in text.splitlines():
        if line.strip().startswith("BT_WAKE "):
            records = json.loads(line.strip()[8:]).get("records", records)
    first = int(records[0].split()[0]) if records else None
    rig.record(scanner, "WAKE_RESULT", {
        "scenario": scenario, "processAliveBeforeAdvertising": bool(alive), "wakefulness": wakefulness, "deepIdle": idle,
        "woken": bool(records), "deliveries": len(records),
        "latencyMs": round(first - ready) if first else None, "clockErrorMs": round(error)})
    rig.instrument(scanner, WAKE_TEST, {"wake-mode": "unregister"}, 60)
    return bool(records)


def wakesync_trial(rig, sender, receiver, records):
    """Receiver is process-dead with an OS-owned BLE scan; the sender's beacon wakes it to accept a sync."""
    slot, _ = pair(rig, sender, receiver)
    rig.instrument(receiver, WAKE_TEST, {"wake-mode": "register", "wake-slot": slot}, 60)
    time.sleep(2)
    try:
        alive = bool(rig.adb(receiver, "shell", "pidof", PACKAGE).strip())
    except subprocess.CalledProcessError:
        alive = False
    wakefulness = re.search(rb"mWakefulness=(\w+)", rig.adb(receiver, "shell", "dumpsys", "power")).group(1).decode()
    idle = rig.adb(receiver, "shell", "dumpsys", "deviceidle", "get", "deep").decode().strip()
    ok, _ = rig.instrument(sender, BT_TEST, {"bt-mode": "wake-send", "bt-slot": slot, "bt-records": records,
                                             **rig.extras}, 180)
    time.sleep(6)  # receiver quiet period and teardown
    _, text = rig.instrument(receiver, WAKE_TEST, {"wake-mode": "read"}, 60)
    log = []
    for line in text.splitlines():
        if line.strip().startswith("BT_WAKE "):
            log = json.loads(line.strip()[8:]).get("records", log)
    rig.instrument(receiver, BT_TEST, {"bt-mode": "secure-verify", "bt-slot": slot}, 60)
    rig.instrument(receiver, WAKE_TEST, {"wake-mode": "unregister"}, 60)
    rig.record(receiver, "WAKE_SYNC_RESULT", {"senderOk": ok, "processAliveBefore": alive, "wakefulness": wakefulness,
                                              "deepIdle": idle, "receiverLog": [" ".join(l.split()[2:]) for l in log]})
    return ok


def aware_trial(rig, server, client, extras):
    process, lines, reader = rig.background(server, AWARE_TEST, {"aware-mode": "server",
        **{k: v for k, v in extras.items() if k == "aware-foreground"}}, ready_tag="AWARE_READY")
    try:
        ok, _ = rig.instrument(client, AWARE_TEST, {"aware-mode": "client", **extras}, timeout=600)
    finally:
        stop_host(rig, server)
        rig.finish(server, process, lines, reader, timeout=30)
    return ok


def stop_host(rig, device):
    rig.adb(device, "shell", "run-as", PACKAGE, "touch", "files/bt-stop")


def raw_trial(rig, server, client, extras):
    server_extras = {"bt-mode": "server", "bt-seconds": extras.pop("server-seconds", 240)}
    for key in ("bt-channel", "bt-adv"):
        if key in extras:
            server_extras[key] = extras[key]
    process, lines, reader = rig.background(server, BT_TEST, server_extras)
    try:
        ok, _ = rig.instrument(client, BT_TEST, {"bt-mode": "client", **extras}, timeout=900)
    finally:
        stop_host(rig, server)
        rig.finish(server, process, lines, reader, timeout=30)
    return ok


def secure_trial(rig, sender, receiver, records, interrupt, feeding=False):
    slot, _ = pair(rig, sender, receiver)
    process, lines, reader = rig.background(receiver, BT_TEST, {
        "bt-mode": "secure-host", "bt-slot": slot, "bt-expect": records, "bt-seconds": 240})
    try:
        ok, _ = rig.instrument(sender, BT_TEST, {"bt-mode": "secure-send", "bt-slot": slot, "bt-records": records,
                                                 "bt-interrupt": str(interrupt).lower(), "bt-feeding": str(feeding).lower(),
                                                 **rig.extras}, 600)
    finally:
        stop_host(rig, receiver)
        rig.finish(receiver, process, lines, reader, timeout=60)
    rig.instrument(receiver, BT_TEST, {"bt-mode": "secure-verify", "bt-slot": slot}, 60)
    rig.instrument(sender, BT_TEST, {"bt-mode": "secure-verify", "bt-slot": slot}, 60)
    return ok


def direct_trial(rig, sender, receiver):
    """Authenticated E2EE preview delivery over native Wi-Fi Direct (receiver hosts the group)."""
    slot, folder = pair(rig, sender, receiver)
    process, lines, reader = rig.background(receiver, PREVIEW_TEST, {
        "previewSlot": slot, "previewAction": "direct-host"}, ready_tag=None)
    port = peer = None
    deadline = time.time() + 60
    while time.time() < deadline and not (port and peer):
        time.sleep(1)
        if process.poll() is not None:
            break
        # exec-out reports a missing file on stdout with status 0, so validate the content itself.
        value = rig.adb(receiver, "exec-out", "run-as", PACKAGE, "cat", f"{folder}/port").decode().strip()
        port = value if value.isdigit() else None
        if port:
            peer = rig.adb(receiver, "exec-out", "run-as", PACKAGE, "cat", f"{folder}/peer")
            if not peer or peer.startswith(b"cat:"):
                peer = None
    if not (port and peer):
        process.terminate()
        _, text = rig.finish(receiver, process, lines, reader, timeout=10)
        rig.record(receiver, "DIRECT", {"result": "HOST_NOT_READY", "tail": text[-1200:]})
        return False
    rig.adb(sender, "exec-out", "run-as", PACKAGE, "mkdir", "-p", folder)
    rig.adb(sender, "shell", "-T", "run-as", PACKAGE, "sh", "-c", f"'cat > {folder}/peer'", input=peer)
    ok, text = rig.instrument(sender, PREVIEW_TEST, {"previewSlot": slot, "previewAction": "direct-send",
                                                     "previewPort": port}, 180)
    host_ok, host_text = rig.finish(receiver, process, lines, reader, timeout=90)
    rig.record(sender, "DIRECT", {"sendOk": ok, "hostOk": host_ok,
                                  **({} if host_ok else {"hostTail": host_text[-1200:]})})
    return ok and host_ok


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["install", "caps", "envelope", "raw", "secure", "direct", "p2p", "wake", "wakesync", "aware"])
    parser.add_argument("--wake-scenario", choices=["dead", "forcestop"], default="dead")
    parser.add_argument("--wake-window", type=int, default=45)
    parser.add_argument("--force-idle", action="store_true",
                        help="Simulate Doze on the client with dumpsys deviceidle force-idle; always unforced")
    parser.add_argument("--stay-awake", action="store_true",
                        help="Temporarily keep the client awake on USB power and wake it; original setting restored")
    parser.add_argument("--p2p-host", action="store_true", help="Server holds a P2P group while the client probes")
    parser.add_argument("--server", default="R5CR3050Z7T")
    parser.add_argument("--client", default="R52N10VMWAA")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    parser.add_argument("--output", default="dev-builds/transport-work/trials.jsonl")
    parser.add_argument("--extra", action="append", default=[], help="key=value instrumentation argument")
    parser.add_argument("--records", type=int, default=5)
    parser.add_argument("--interrupt", action="store_true")
    parser.add_argument("--feeding", action="store_true")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--note", default="")
    parser.add_argument("--wifi-off", action="store_true",
                        help="Temporarily disable Wi-Fi on both devices (coexistence measurement); always restored")
    args = parser.parse_args()
    if args.server == args.client:
        parser.error("Select two distinct dedicated devices")
    devices = (args.server, args.client)
    os.makedirs(os.path.dirname(args.output), exist_ok=True)

    lock = open(LOCK, "a+")
    started = time.time()
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        print("Waiting for the shared hardware lock...", flush=True)
        while True:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if time.time() - started > 1800:
                    sys.exit("Shared hardware lock not acquired within 1800 s")
                time.sleep(5)
    rig = Rig(args)
    reserve(f"| {now()} | transport | {args.server}, {args.client} | LOCK ACQUIRED run {rig.run_id}: {args.command} {args.note} | xport package only |")
    status = "error"
    try:
        preflight(rig, devices)
        extras = dict(item.split("=", 1) for item in args.extra)
        rig.extras = extras
        if args.wifi_off:
            set_wifi(rig, devices, False)
        if args.command == "install":
            install(rig, devices)
        elif args.command == "caps":
            for device in devices:
                rig.instrument(device, BT_TEST, {"bt-mode": "caps"}, 60)
        elif args.command == "envelope":
            rig.instrument(args.client, ENVELOPE_TEST, {}, 180)
        else:
            if args.command not in ("p2p", "wake", "wakesync"):
                wake(rig, devices)
            results = []
            for _ in range(args.repeat):
                if args.command == "raw":
                    results.append(raw_trial(rig, args.server, args.client, dict(extras)))
                elif args.command == "aware":
                    results.append(aware_trial(rig, args.server, args.client, dict(extras)))
                elif args.command == "wakesync":
                    if args.force_idle:
                        rig.adb(args.client, "shell", "dumpsys", "deviceidle", "force-idle")
                        reserve(f"| {now()} | transport | {args.client} | deviceidle force-idle (simulated Doze) | device state change |")
                    try:
                        results.append(wakesync_trial(rig, args.server, args.client, args.records))
                    finally:
                        if args.force_idle:
                            rig.adb(args.client, "shell", "dumpsys", "deviceidle", "unforce")
                            reserve(f"| {now()} | transport | {args.client} | deviceidle unforce | device state restored |")
                elif args.command == "wake":
                    if args.force_idle:
                        rig.adb(args.client, "shell", "dumpsys", "deviceidle", "force-idle")
                        reserve(f"| {now()} | transport | {args.client} | deviceidle force-idle (simulated Doze) | device state change |")
                    try:
                        results.append(wake_trial(rig, args.server, args.client, args.wake_scenario, args.wake_window))
                    finally:
                        if args.force_idle:
                            rig.adb(args.client, "shell", "dumpsys", "deviceidle", "unforce")
                            reserve(f"| {now()} | transport | {args.client} | deviceidle unforce | device state restored |")
                elif args.command == "p2p":
                    if args.stay_awake:
                        with StayAwake(rig, args.client):
                            results.append(p2p_trial(rig, args.server, args.client, dict(extras), args.p2p_host))
                    else:
                        results.append(p2p_trial(rig, args.server, args.client, dict(extras), args.p2p_host))
                elif args.command == "secure":
                    results.append(secure_trial(rig, args.client, args.server, args.records, args.interrupt, args.feeding))
                else:
                    results.append(direct_trial(rig, args.client, args.server))
            rig.record(args.client, "RUN_SUMMARY", {"command": args.command, "passed": sum(results), "of": len(results)})
        status = "completed"
    finally:
        if args.wifi_off:
            set_wifi(rig, devices, True)
        reserve(f"| {now()} | transport | {args.server}, {args.client} | LOCK RELEASED run {rig.run_id} ({status}) | |")
        fcntl.flock(lock, fcntl.LOCK_UN)
        lock.close()


if __name__ == "__main__":
    main()
