#!/usr/bin/env python3
"""Qualify the isolated normal-interface app over real IP or ARQS. Hold the Android flock first."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import shlex
import subprocess
import time
import uuid

from secure_preview_lan import PACKAGE as DEFAULT_PACKAGE

TEST = "app.pumping.TrackingInterfaceDeviceTest#exchange"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("first")
    parser.add_argument("second")
    parser.add_argument("--mode", choices=("ip", "relay", "both"), default="ip")
    parser.add_argument("--reuse-seed", action="store_true",
                        help="Unpair the interrupted fixture while retaining its original synthetic records")
    parser.add_argument("--existing-history", action="store_true",
                        help="Qualify the already populated dedicated test stores, including names and status")
    parser.add_argument("--replace", action="store_true",
                        help="Replace the second dedicated synthetic history from the first")
    parser.add_argument("--interrupt-replacement", action="store_true",
                        help="Stop the replacement recipient after it has staged checkpoint pages")
    parser.add_argument("--edit-during-replacement", action="store_true",
                        help="Save a new recipient record after staging a page, then restart and renew the backup")
    parser.add_argument("--verify-conflict-custody", action="store_true",
                        help="After ARQS replacement verify concurrent edits and following independent records")
    parser.add_argument("--keep-pair", action="store_true", help="Keep the qualified pair for follow-up testing")
    parser.add_argument("--late-relay", action="store_true",
                        help="Use the existing qualified IP pair for late ARQS enrollment and offline delivery")
    parser.add_argument("--relay-disable-privacy", action="store_true",
                        help="Verify an existing relay-only synthetic pair stays quiet when disabled and survives restart")
    parser.add_argument("--cycle-emulator-connectivity", action="store_true",
                        help="Cycle airplane mode on the disposable sending emulator during the disabled restart test")
    parser.add_argument("--package", choices=(DEFAULT_PACKAGE, "dev.killermelon1458.pumping.gui"), default=DEFAULT_PACKAGE)
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    args = parser.parse_args()
    if args.cycle_emulator_connectivity and (not args.relay_disable_privacy or not args.first.startswith("emulator-")):
        parser.error("--cycle-emulator-connectivity requires a disposable sending emulator in the relay privacy test")
    package = args.package
    runner = package + ".test/app.pumping.TrackingQualificationRunner"
    if args.interrupt_replacement and not args.replace:
        parser.error("--interrupt-replacement requires --replace")
    if args.edit_during_replacement and not args.interrupt_replacement:
        parser.error("--edit-during-replacement requires --interrupt-replacement")
    if args.verify_conflict_custody and (not args.replace or args.mode != "relay"):
        parser.error("--verify-conflict-custody requires --replace --mode relay")
    devices = (args.first, args.second)
    if args.first == args.second:
        parser.error("Two dedicated devices are required")
    slot = uuid.uuid4().hex[:12]
    folder = f"files/tracking-interface-fixtures/{slot}"

    def adb(serial, *cmd, payload=None, timeout=30):
        return subprocess.run([args.adb, "-s", serial, *cmd], input=payload, capture_output=True,
                              check=True, timeout=timeout).stdout

    def read(serial, file):
        return adb(serial, "exec-out", "run-as", package, "cat", f"{folder}/{file}")

    def transfer(source, target):
        adb(target, "shell", "run-as", package, "mkdir", "-p", folder)
        for original, dest in (("card", "incoming"), ("fingerprint", "compared")):
            public_data = read(source, original)
            adb(target, "shell", "-T", "run-as", package, "sh", "-c", f"'cat > {folder}/{dest}'",
                payload=public_data)
            if read(target, dest) != public_data:
                raise RuntimeError("The pairing fixture did not transfer intact")

    initial = dict.fromkeys(devices, 8)
    final = {"sessions": 16}

    def action(serial, name, *extra, mode=args.mode, expected=None):
        counts = []
        if args.existing_history and "feedings" in final:
            counts = ["-e", "trackingFeeds", str(final["feedings"]), "-e", "trackingBags", str(final["bags"])]
        expected = final["sessions"] if expected is None else expected
        command = ["am", "instrument", "-w", "-e", "class", TEST,
                   "-e", "trackingSlot", slot, "-e", "trackingAction", name,
                   "-e", "trackingMode", mode, "-e", "trackingInitial", str(initial[serial]),
                   "-e", "trackingFinal", str(expected), *counts, *extra, runner]
        output = adb(serial, "shell", shlex.join(command), timeout=335)
        if b"OK (1 test)" not in output:
            raise RuntimeError(f"{name} failed on {serial}:\n{output.decode(errors='replace')}")
        print(f"{name} passed on {serial}", flush=True)

    for serial in devices:
        if adb(serial, "reverse", "--list").strip() or adb(serial, "forward", "--list").strip():
            raise RuntimeError("ADB tunnels are active")
        if any(word in adb(serial, "shell", "getprop", "sys.usb.config").lower() for word in (b"rndis", b"ncm")):
            raise RuntimeError("USB tethering is active")

    def parallel(name, mode):
        with ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(action, serial, name, mode=mode) for serial in devices]
            failures = []
            for future in futures:
                try:
                    future.result()
                except Exception as error:
                    failures.append(str(error))
            if failures:
                raise RuntimeError("\n".join(failures))

    if args.relay_disable_privacy:
        sender, receiver = devices
        if args.late_relay:
            parallel("late-enroll", "both")
        for serial in devices:
            action(serial, "relay-select", mode="relay")
        adb(receiver, "shell", "am", "force-stop", package)
        action(sender, "relay-disable-privacy", mode="relay")
        missing_job = subprocess.run(
            [args.adb, "-s", sender, "shell", "cmd", "jobscheduler", "run", "-f", package, "14027"],
            capture_output=True, text=True, check=False, timeout=30,
        )
        if "Could not find job" not in missing_job.stderr + missing_job.stdout:
            raise RuntimeError("The disabled periodic job was still executable or could not be inspected")
        adb(sender, "shell", "am", "force-stop", package)
        if args.cycle_emulator_connectivity:
            if adb(sender, "shell", "settings", "get", "global", "airplane_mode_on").strip() != b"0":
                raise RuntimeError("The disposable sender must start connected")
            with ThreadPoolExecutor(max_workers=1) as pool:
                restart = pool.submit(action, sender, "relay-off-restart", mode="relay")
                try:
                    time.sleep(8)
                    adb(sender, "shell", "cmd", "connectivity", "airplane-mode", "enable")
                    time.sleep(8)
                finally:
                    adb(sender, "shell", "cmd", "connectivity", "airplane-mode", "disable")
                restart.result()
            print("Cycled the disposable sender's connectivity while disabled and restored its prior setting.", flush=True)
        else:
            action(sender, "relay-off-restart", mode="relay")
        with ThreadPoolExecutor(max_workers=2) as pool:
            incoming = pool.submit(action, receiver, "relay-privacy-receive", mode="relay")
            affected = pool.submit(action, sender, "relay-reenable-privacy", mode="relay")
            incoming.result()
            affected.result()
        for phase in ("disabled-live", "disabled-reopened", "disabled-background"):
            print(f"{phase}: {read(sender, phase).decode()}", flush=True)
        for serial in devices:
            action(serial, "unpair", mode="relay")
        return

    if args.late_relay:
        print(f"Late ARQS normal-interface fixture {slot}", flush=True)
        parallel("late-enroll", "both")
        with ThreadPoolExecutor(max_workers=2) as pool:
            receiving = pool.submit(action, args.second, "combined-receive", mode="both")
            sending = pool.submit(action, args.first, "combined-mutation", mode="both")
            receiving.result()
            sending.result()
        for serial in devices:
            action(serial, "relay-select", mode="relay")
        adb(args.second, "shell", "am", "force-stop", package)
        action(args.first, "relay-deposit", mode="relay")
        with ThreadPoolExecutor(max_workers=2) as pool:
            drains = [pool.submit(action, serial, "relay-drain", mode="relay", expected=21) for serial in devices]
            for result in drains:
                result.result()
        if read(args.first, "journal") != read(args.second, "journal"):
            raise RuntimeError("The ARQS-only restarted journals diverged")
        for serial in devices:
            action(serial, "verify", mode="relay", expected=21)
            action(serial, "unpair", mode="relay")
        print("ARQS-only custody, offline recovery, authenticated receipts and cleanup verified.", flush=True)
        return

    print(f"{args.mode} normal-interface fixture {slot}", flush=True)
    if args.replace:
        if args.existing_history or args.reuse_seed or args.late_relay:
            parser.error("--replace requires two unused synthetic stores")
        initial = {args.first: 530, args.second: 1}
        final["sessions"] = 530
    if args.existing_history:
        for serial in devices:
            action(serial, "snapshot")
        for kind in ("sessions", "feedings", "bags"):
            ids = [set(read(serial, kind).splitlines()) for serial in devices]
            final[kind] = len(ids[0] | ids[1])
            if kind == "sessions":
                initial.update(zip(devices, map(len, ids)))
    for index, serial in enumerate(devices):
        if args.replace:
            action(serial, "replace-seed")
        elif args.reuse_seed or args.existing_history:
            action(serial, "unpair")
        else:
            action(serial, "seed", "-e", "trackingStart", str(1_700_000_000_000 + index * 30 * 86_400_000))
    action(args.first, "invite")
    transfer(args.first, args.second)
    action(args.second, "respond")
    transfer(args.second, args.first)
    action(args.first, "complete")
    if args.replace:
        # The source must remain awake to exchange authenticated preview metadata.
        with ThreadPoolExecutor(max_workers=2) as pool:
            sharing = pool.submit(action, args.first, "replace-source")
            action(args.second, "replace-approve")
            if args.interrupt_replacement:
                action(args.second, "replace-interrupt-with-edit" if args.edit_during_replacement else "replace-interrupt")
            adb(args.second, "shell", "am", "force-stop", package)
            receiving = pool.submit(action, args.second, "replace-resume")
            receiving.result()
            sharing.result()
    else:
        parallel("review", args.mode)
    if read(args.first, "journal") != read(args.second, "journal"):
        raise RuntimeError("The durable journals diverged")
    for serial in devices:
        action(serial, "verify")
    if args.existing_history:
        since = str(int(time.time() * 1000) - 3000)
        names = ("Fixture Alpha", "Fixture Beta")
        markers = (str(uuid.uuid4()), str(uuid.uuid4()))
        with ThreadPoolExecutor(max_workers=2) as pool:
            trials = [pool.submit(action, serial, "name-and-progress",
                                  "-e", "trackingSince", since,
                                  "-e", "trackingName", names[i], "-e", "trackingPeerName", names[1 - i],
                                  "-e", "trackingMarker", markers[i], "-e", "trackingIncoming", markers[1 - i],
                                  "-e", "trackingStart", str(int(since) - i * 172_800_000))
                      for i, serial in enumerate(devices)]
            for trial in trials:
                trial.result()
    if args.verify_conflict_custody:
        for side, serial in enumerate(devices):
            action(serial, "conflict-edit", "-e", "trackingSide", str(side))
        parallel("conflict-drain", args.mode)
    # The normal interface uses real durable pairing and authorized test routes.
    if not args.keep_pair:
        for serial in devices:
            action(serial, "reset-identity" if args.verify_conflict_custody else "unpair")
    print("Matching restarted journals, linked inventory and no pending work verified.", flush=True)


if __name__ == "__main__":
    main()
