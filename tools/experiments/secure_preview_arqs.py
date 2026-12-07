#!/usr/bin/env python3
"""Exercise a dedicated synthetic ARQS route on two USB-controlled Android devices."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import ipaddress
import subprocess
import time
import uuid

from secure_preview_lan import PACKAGE, RUNNER


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sender")
    parser.add_argument("receiver")
    parser.add_argument("--relay-origin", required=True, help="Authorized HTTPS test relay")
    parser.add_argument("--backlog", action="store_true", help="Open both foreground previews once over a mixed offline backlog")
    parser.add_argument("--headless", action="store_true", help="Test the physical relay coordinator without a foreground UI")
    parser.add_argument("--late-enrollment", action="store_true",
                        help="Pair over LAN first, enroll ARQS through the foreground previews, then exchange over ARQS only")
    parser.add_argument("--receiver-initiates", action="store_true", help="Reverse roles for the accumulated fixture")
    parser.add_argument("--combined", action="store_true", help="Exercise actual WLAN and HTTPS coordinator fallback")
    parser.add_argument("--force-fixture-job", action="store_true",
                        help="Run the isolated Android job on demand; does not measure natural scheduling")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    args = parser.parse_args()
    if args.sender == args.receiver:
        parser.error("Choose two separate test devices")
    if args.late_enrollment and not (args.combined and args.backlog and args.headless):
        parser.error("--late-enrollment requires --combined --backlog --headless")
    if args.headless and (not args.backlog or args.combined and not args.late_enrollment):
        parser.error("--headless requires an ARQS-only backlog fixture")
    if args.receiver_initiates and not args.backlog:
        parser.error("--receiver-initiates requires --backlog")
    if args.force_fixture_job and (not args.combined or args.backlog):
        parser.error("--force-fixture-job requires --combined")
    slot = "arqs" + uuid.uuid4().hex[:10]
    folder = "files/secure-preview-fixtures/" + slot

    def adb(serial, *command, data=None, timeout=25):
        return subprocess.run([args.adb, "-s", serial, *command], input=data,
                              capture_output=True, check=True, timeout=timeout).stdout

    def run_as(serial, *command):
        return adb(serial, "exec-out", "run-as", PACKAGE, *command)

    addresses = {}

    def action(serial, name, expected=0):
        route = ("-e", "relayLanAddress", addresses[serial], "-e", "relayExpected", str(expected)) if args.combined else ()
        output = adb(serial, "shell", "am", "instrument", "-w", "-e", "class",
                     "app.pumping.SecureRelayDeviceTest#relayOnly", "-e", "relaySlot", slot,
                     "-e", "relayAction", name, "-e", "relayOrigin", args.relay_origin, *route, RUNNER, timeout=240 if args.backlog else 120)
        if b"OK (1 test)" not in output:
            raise RuntimeError(f"Android fixture failed during {name}:\n{output.decode(errors='replace')}")
        for line in output.decode(errors="replace").splitlines():
            if "multiResult=MULTI_RESULT " in line:
                print(line.split("multiResult=", 1)[1], flush=True)
        print(f"{name}: passed", flush=True)

    def transfer_card(source, destination):
        # USB copies pairing artifacts only. No operation, ciphertext or receipt is forwarded.
        run_as(destination, "mkdir", "-p", folder)
        for local, remote in (("card", "incoming"), ("fingerprint", "compared")):
            artifact = run_as(source, "cat", f"{folder}/{local}")
            adb(destination, "shell", "-T", "run-as", PACKAGE, "sh", "-c",
                f"'cat > {folder}/{remote}'", data=artifact)
        run_as(source, "rm", f"{folder}/card")

    for serial in (args.sender, args.receiver):
        if adb(serial, "reverse", "--list").strip() or adb(serial, "forward", "--list").strip():
            raise RuntimeError("Remove ADB forwarding and reverse tunnels before qualification")
        functions = adb(serial, "shell", "getprop", "sys.usb.config").lower()
        if b"adb" not in functions or b"rndis" in functions or b"ncm" in functions:
            raise RuntimeError("Use USB for control without USB tethering")

    if args.combined:
        for serial in (args.sender, args.receiver):
            rows = adb(serial, "shell", "ip", "-4", "-o", "addr", "show", "dev", "wlan0", "scope", "global").splitlines()
            if not rows:
                raise RuntimeError("Both dedicated devices must have a Wi-Fi IPv4 address")
            addresses[serial] = str(ipaddress.ip_interface(rows[0].split()[3].decode()).ip)
        if len(set(addresses.values())) != 2:
            raise RuntimeError("Select two different physical WLAN peers")
        for local, remote in ((args.sender, args.receiver), (args.receiver, args.sender)):
            if b"wlan0" not in adb(local, "shell", "ip", "-4", "route", "get", addresses[remote]).split():
                raise RuntimeError("Physical test peer must be routed via WLAN")

    def wait_ready(serial, file, worker, timeout=20):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if worker.done():
                worker.result()
                raise RuntimeError(f"{file} fixture exited before its peer advanced")
            try:
                if run_as(serial, "cat", f"{folder}/{file}") == b"ready":
                    return
            except subprocess.CalledProcessError:
                pass
            time.sleep(0.5)
        raise RuntimeError(f"{file} fixture did not become ready")

    def live_direct(expected, recovery=False):
        run_as(args.receiver, "rm", "-f", f"{folder}/ready", f"{folder}/host-finish")
        with ThreadPoolExecutor(max_workers=2) as workers:
            recovering = None
            if recovery:
                recovering = workers.submit(action, args.sender, "multi-relay-recovery")
                wait_ready(args.sender, "relay-down", recovering)
            listener = workers.submit(action, args.receiver, "multi-host", expected)
            wait_ready(args.receiver, "ready", listener)
            try:
                if recovering is None:
                    action(args.sender, "multi-direct")
                else:
                    run_as(args.sender, "touch", f"{folder}/lan-restored")
                    recovering.result()
            finally:
                run_as(args.receiver, "touch", f"{folder}/host-finish")
            listener.result()

    def background():
        if not args.force_fixture_job:
            action(args.sender, "multi-background")
            return
        with ThreadPoolExecutor(max_workers=1) as workers:
            worker = workers.submit(action, args.sender, "multi-background")
            for _ in range(30):
                if worker.done():
                    break
                try:
                    output = adb(args.sender, "shell", "cmd", "jobscheduler", "get-job-state",
                                 PACKAGE, "38495")
                except subprocess.CalledProcessError:
                    output = b"unknown"
                if b"waiting" in output.lower() or b"ready" in output.lower():
                    adb(args.sender, "shell", "cmd", "jobscheduler", "run", "-f", PACKAGE, "38495")
                    print("Forced run of dedicated synthetic job 38495; natural start not measured", flush=True)
                    break
                time.sleep(0.4)
            worker.result()

    linked = False
    initiator, responder = ((args.receiver, args.sender) if args.receiver_initiates else (args.sender, args.receiver))
    try:
        action(initiator, "invite-lan" if args.late_enrollment else "invite")
        transfer_card(initiator, responder)
        action(responder, "respond-lan" if args.late_enrollment else "respond")
        linked = True
        transfer_card(responder, initiator)
        action(initiator, "complete-lan" if args.late_enrollment else "complete")
        if args.backlog:
            if args.late_enrollment:
                for serial in (args.sender, args.receiver):
                    action(serial, "enable-late")
                    adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
                    adb(serial, "shell", "wm", "dismiss-keyguard")
                with ThreadPoolExecutor(max_workers=2) as workers:
                    runs = {serial: workers.submit(action, serial, "live-enrollment") for serial in (args.sender, args.receiver)}
                    try:
                        for serial, worker in runs.items():
                            wait_ready(serial, "enrolled", worker, timeout=100)
                    finally:
                        for serial in runs:
                            run_as(serial, "touch", f"{folder}/enrollment-finish")
                    for worker in runs.values():
                        worker.result()
                adb(args.receiver, "shell", "am", "force-stop", PACKAGE)
            action(args.sender, "seed-backlog")
            if args.late_enrollment:
                action(args.sender, "deposit-backlog")
            devices = (args.sender, args.receiver)
            for serial in devices:
                adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
                adb(serial, "shell", "wm", "dismiss-keyguard")
            with ThreadPoolExecutor(max_workers=2) as workers:
                fixture = "engine-backlog" if args.headless else "live-backlog"
                runs = {serial: workers.submit(action, serial, fixture) for serial in devices}
                try:
                    deadline = time.monotonic() + 220
                    for serial in devices:
                        wait_ready(serial, "ui-verified", runs[serial], timeout=deadline - time.monotonic())
                finally:
                    for serial in devices:
                        run_as(serial, "touch", f"{folder}/ui-finish")
                for run in runs.values():
                    run.result()
            for serial in (args.sender, args.receiver):
                adb(serial, "shell", "am", "force-stop", PACKAGE)
                action(serial, "verify-backlog")
            if run_as(args.sender, "cat", f"{folder}/journal") != run_as(args.receiver, "cat", f"{folder}/journal"):
                raise RuntimeError("The two restarted preview journals differ")
            if args.headless:
                print("Physical ARQS-only coordinator drained the accumulated backlog and verified freshness", flush=True)
            else:
                print("Accumulated foreground backlog drained through the configured route after launch alone", flush=True)
            return
        adb(args.receiver, "shell", "am", "force-stop", PACKAGE)
        if args.combined:
            action(args.sender, "multi-fallback")
            live_direct(1)
            action(args.receiver, "multi-drain-stale")
            action(args.sender, "confirmed")
            with ThreadPoolExecutor(max_workers=2) as workers:
                sender = workers.submit(action, args.sender, "multi-concurrent", 3)
                receiver = workers.submit(action, args.receiver, "multi-concurrent", 3)
                sender.result()
                receiver.result()
            if run_as(args.sender, "cat", f"{folder}/journal") != run_as(args.receiver, "cat", f"{folder}/journal"):
                raise RuntimeError("Concurrent mutation journals did not converge")
            adb(args.receiver, "shell", "am", "force-stop", PACKAGE)
            background()
            action(args.receiver, "multi-receive-background")
            action(args.sender, "confirmed")
            adb(args.receiver, "shell", "am", "force-stop", PACKAGE)
            action(args.receiver, "cleanup")
            linked = False
            live_direct(5, recovery=True)
            for serial in (args.sender, args.receiver):
                adb(serial, "shell", "am", "force-stop", PACKAGE)
                action(serial, "multi-verify-restart", 5)
            print("Physical combined LAN/ARQS fallback, stale relay drainage, convergence and restart passed", flush=True)
            return
        action(args.sender, "interrupt")
        action(args.sender, "retry")
        def wake(serial):
            adb(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
            adb(serial, "shell", "wm", "dismiss-keyguard")

        wake(args.sender)
        action(args.sender, "submit-offline")
        wake(args.receiver)
        action(args.receiver, "open-and-receive")
        action(args.sender, "confirmed")
        adb(args.receiver, "shell", "am", "force-stop", PACKAGE)
        action(args.receiver, "receive")
        action(args.receiver, "disable")
        print("Physical ARQS-only operation, receipt, offline delivery and restart persistence passed", flush=True)
    finally:
        try:
            if linked:
                action(responder, "cleanup")
        finally:
            for serial in (args.sender, args.receiver):
                action(serial, "remove-node")
                run_as(serial, "rm", "-rf", folder)


if __name__ == "__main__":
    main()
