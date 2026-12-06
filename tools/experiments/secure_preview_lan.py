#!/usr/bin/env python3
"""Run the app's synthetic Android E2EE fixture on two dedicated USB-controlled devices."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import ipaddress
import re
import subprocess
import time
import uuid

PACKAGE = "dev.killermelon1458.pumping.debug"
RUNNER = PACKAGE + ".test/app.pumping.SyntheticTestRunner"
TEST = "app.pumping.SecurePreviewDeviceTest#twoDeviceFixture"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sender")
    parser.add_argument("receiver")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    transport_options = parser.add_mutually_exclusive_group()
    transport_options.add_argument("--direct", action="store_true")
    transport_options.add_argument("--ipv6", action="store_true")
    transport_options.add_argument("--pull", action="store_true", help="Retrieve an unscheduled remote mutation over WLAN IPv4")
    transport_options.add_argument("--backlog", action="store_true",
                                   help="Pull accumulated offline Pumping, Feeding and Stash changes over WLAN")
    transport_options.add_argument("--app-backlog", action="store_true",
                                   help="Qualify auto-routed Synthetic Sync foreground with no IP input")
    parser.add_argument("--pause-opener", action="store_true", help="Background the receiving app mid-transfer and reopen")
    parser.add_argument("--receiver-initiates", action="store_true")
    arguments = parser.parse_args()
    if arguments.pause_opener and not arguments.app_backlog:
        parser.error("--pause-opener requires --app-backlog")
    if arguments.sender == arguments.receiver:
        parser.error("Select two distinct dedicated test devices")
    devices = (arguments.sender, arguments.receiver)
    slot = uuid.uuid4().hex[:12]
    folder = "files/secure-preview-fixtures/" + slot

    def adb(device, *args, **kwargs):
        return subprocess.run([arguments.adb, "-s", device, *args], check=True,
                              capture_output=True, timeout=20, **kwargs).stdout

    def run_as(device, *args, **kwargs):
        return adb(device, "exec-out", "run-as", PACKAGE, *args, **kwargs)

    def command(device, action, *settings):
        return [arguments.adb, "-s", device, "shell", "am", "instrument", "-w",
                "-e", "class", TEST, "-e", "previewSlot", slot,
                "-e", "previewAction", action, *settings, RUNNER]

    def check(result, action):
        if b"OK (1 test)" not in result:
            raise RuntimeError(f"Synthetic instrumentation failed during {action}:\n{result.decode(errors='replace')}")

    def action(device, name, *settings):
        result = subprocess.run(command(device, name, *settings), stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=240 if arguments.app_backlog else 105 if arguments.backlog else 60, check=True)
        check(result.stdout, name)
        for line in result.stdout.decode(errors="replace").splitlines():
            if line.startswith("SYNTHETIC_LATENCY "):
                print(line, flush=True)

    def write_fixture(device, name, value):
        adb(device, "shell", "-T", "run-as", PACKAGE, "sh", "-c",
            f"'cat > {folder}/{name}'", input=value)
        if run_as(device, "cat", f"{folder}/{name}") != value:
            raise RuntimeError("Public pairing fixture did not transfer intact")

    def transfer(source, target):
        run_as(target, "mkdir", "-p", folder)
        for old, new in (("artifact", "incoming"), ("fingerprint", "compared")):
            value = run_as(source, "cat", f"{folder}/{old}")
            write_fixture(target, new, value)

    for device in devices:
        if adb(device, "reverse", "--list").strip() or adb(device, "forward", "--list").strip():
            raise RuntimeError("Remove ADB tunnels before running wireless qualification")
        if not adb(device, "shell", "getprop", "sys.usb.config").strip().endswith(b"adb"):
            raise RuntimeError("Ensure both test devices are USB-connected for control only")
        functions = adb(device, "shell", "getprop", "sys.usb.config").lower()
        if b"rndis" in functions or b"ncm" in functions:
            raise RuntimeError("USB tethering is active")

    if arguments.app_backlog:
        initiator, responder = devices[::-1] if arguments.receiver_initiates else devices
        action(initiator, "invite-card")
        transfer(initiator, responder)
        action(responder, "respond-card")
        transfer(responder, initiator)
        action(initiator, "complete-card")
        opener, producer = devices
        for device in devices:
            size = int(run_as(device, "cat", f"{folder}/hint-count"))
            print(f"{'Opener' if device == opener else 'Producer'} advertised {size} IP candidates", flush=True)
        action(producer, "seed-backlog")

        def wait_for(device, marker, expected, future, deadline, peer=None):
            while time.monotonic() < deadline:
                if future.done():
                    future.result()
                    raise RuntimeError("Preview exited before dependent step")
                if peer is not None and peer.done():
                    peer.result()
                    raise RuntimeError("The producer preview stopped before its peer verified")
                try:
                    if run_as(device, "cat", f"{folder}/{marker}").strip() == expected:
                        return
                except subprocess.CalledProcessError:
                    pass
                time.sleep(0.4)
            raise TimeoutError(f"Preview never reached {marker}")

        for device in devices:
            adb(device, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
            adb(device, "shell", "wm", "dismiss-keyguard")
        with ThreadPoolExecutor(max_workers=2) as pool:
            producer_run = pool.submit(action, producer, "live-backlog-peer" if arguments.pause_opener else "live-backlog")
            opener_run = pool.submit(action, opener, "live-backlog-pause" if arguments.pause_opener else "live-backlog")
            try:
                if arguments.pause_opener:
                    wait_for(opener, "backgrounded", b"partial", opener_run, time.monotonic() + 85)
                    print("Receiving Activity stopped with incomplete data", flush=True)
                    time.sleep(5)
                    write_fixture(opener, "resume", b"resume")
                    wait_for(opener, "resumed", b"ready", opener_run, time.monotonic() + 20)
                    print("Receiving Activity resumed without requesting manual synchronization", flush=True)
                deadline = time.monotonic() + 125
                wait_for(opener, "verified", b"matched", opener_run, deadline, peer=producer_run)
                if arguments.pause_opener:
                    write_fixture(producer, "opener-verified", b"matched")
                wait_for(producer, "verified", b"matched", producer_run, time.monotonic() + 52)
            finally:
                for device in devices:
                    write_fixture(device, "finish", b"finish")
            opener_run.result()
            producer_run.result()
        for device in devices:
            action(device, "verify-backlog")
        journals = [run_as(device, "cat", f"{folder}/digest").strip() for device in devices]
        if not all(re.fullmatch(rb"[a-f0-9]{64}(?:,[a-f0-9]{64}){37}", digest) for digest in journals):
            raise RuntimeError("An expected 38-group preview journal is missing")
        if journals[0] != journals[1]:
            raise RuntimeError("The two reopened preview journals differ")
        print("Both foreground previews converged from launch, using only authenticated LAN and automatic routing", flush=True)
        return

    family = "-6" if arguments.ipv6 else "-4"

    def wlan_ips(device):
        scope = () if arguments.ipv6 else ("scope", "global")
        rows = adb(device, "shell", "ip", family, "-o", "addr", "show", "dev", "wlan0", *scope).splitlines()
        ips = [str(ipaddress.ip_interface(row.split()[3].decode()).ip) for row in rows
               if b"tentative" not in row and b"deprecated" not in row]
        if not ips:
            raise RuntimeError("No usable Wi-Fi address for the selected family")
        return ips

    settings = []
    if not arguments.direct:
        sender_ips = wlan_ips(arguments.sender)
        for host in wlan_ips(arguments.receiver):
            if host in sender_ips:
                continue
            try:
                link_local = ipaddress.ip_address(host).is_link_local
                scope = ("oif", "wlan0") if link_local else ()
                route = adb(arguments.sender, "shell", "ip", family, "route", "get", host, *scope).split()
            except subprocess.CalledProcessError:
                continue
            if b"wlan0" in route and b"src" in route and route[route.index(b"src") + 1].decode() in sender_ips:
                settings = ["-e", "previewHost", f"{host}%wlan0" if link_local else host]
                break
        if not settings:
            raise RuntimeError("Sender is not routing the selected family through Wi-Fi")

    initiator, responder = devices[::-1] if arguments.receiver_initiates else devices
    action(initiator, "invite")
    transfer(initiator, responder)
    action(responder, "respond")
    transfer(responder, initiator)
    action(initiator, "complete")
    print("Two-artifact synthetic pairing fixture completed", flush=True)

    if arguments.pull:
        action(arguments.receiver, "seed-unarmed")
    if arguments.backlog:
        action(arguments.receiver, "seed-backlog")
    host_action = ("host-backlog" if arguments.backlog else
                   "direct-host" if arguments.direct else "host-pull" if arguments.pull else "host")
    process = subprocess.Popen(command(arguments.receiver, host_action, *settings),
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    try:
        for _ in range(35):
            try:
                port = str(int(run_as(arguments.receiver, "cat", f"{folder}/port")))
                break
            except (subprocess.CalledProcessError, ValueError):
                if process.poll() is not None:
                    out, _ = process.communicate()
                    check(out, "receiver startup")
                    raise RuntimeError("Receiver exited without publishing a port")
                time.sleep(1)
        else:
            raise RuntimeError("Receiver did not publish a listener port")
        if arguments.direct:
            name = run_as(arguments.receiver, "cat", f"{folder}/peer")
            write_fixture(arguments.sender, "peer", name)
        if not arguments.direct:
            write_fixture(arguments.sender, "route", run_as(arguments.receiver, "cat", f"{folder}/route"))
        client_action = ("pull-backlog" if arguments.backlog else
                         "direct-send" if arguments.direct else "pull" if arguments.pull else "send")
        action(arguments.sender, client_action,
               *settings, "-e", "previewPort", port)
        receiver_log, _ = process.communicate(timeout=15)
        check(receiver_log, "receive")
        for device in devices:
            action(device, "verify-backlog" if arguments.backlog else "verify")
        if arguments.backlog:
            if run_as(devices[0], "cat", f"{folder}/digest") != run_as(devices[1], "cat", f"{folder}/digest"):
                raise RuntimeError("The restarted replicas have different synthetic journal digests")
        transport = "Wi-Fi Direct" if arguments.direct else ("WLAN IPv6" if arguments.ipv6 else "WLAN IPv4")
        operation = ("multi-batch incoming-only backlog and verified freshness" if arguments.backlog else
                     "incoming-only pull and verified freshness" if arguments.pull else "encrypted operation")
        print(f"Physical {transport} {operation}, receipt and process-restart persistence passed")
    finally:
        if process.poll() is None:
            process.terminate()
            process.wait(timeout=10)


if __name__ == "__main__":
    main()
