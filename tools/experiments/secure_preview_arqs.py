#!/usr/bin/env python3
"""Exercise a dedicated synthetic ARQS route on two USB-controlled Android devices."""
import argparse
import subprocess
import uuid

from secure_preview_lan import PACKAGE, RUNNER


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sender")
    parser.add_argument("receiver")
    parser.add_argument("--relay-origin", required=True, help="Authorized HTTPS test relay")
    parser.add_argument("--adb", default="/home/obtuse/Android/Sdk/platform-tools/adb")
    args = parser.parse_args()
    if args.sender == args.receiver:
        parser.error("Choose two separate test devices")
    slot = "arqs" + uuid.uuid4().hex[:10]
    folder = "files/secure-preview-fixtures/" + slot

    def adb(serial, *command, data=None, timeout=25):
        return subprocess.run([args.adb, "-s", serial, *command], input=data,
                              capture_output=True, check=True, timeout=timeout).stdout

    def run_as(serial, *command):
        return adb(serial, "exec-out", "run-as", PACKAGE, *command)

    def action(serial, name):
        output = adb(serial, "shell", "am", "instrument", "-w", "-e", "class",
                     "app.pumping.SecureRelayDeviceTest#relayOnly", "-e", "relaySlot", slot,
                     "-e", "relayAction", name, "-e", "relayOrigin", args.relay_origin, RUNNER, timeout=120)
        if b"OK (1 test)" not in output:
            raise RuntimeError(f"Android fixture failed during {name}:\n{output.decode(errors='replace')}")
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

    linked = False
    try:
        action(args.sender, "invite")
        transfer_card(args.sender, args.receiver)
        action(args.receiver, "respond")
        linked = True
        transfer_card(args.receiver, args.sender)
        action(args.sender, "complete")
        adb(args.receiver, "shell", "am", "force-stop", PACKAGE)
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
                action(args.receiver, "cleanup")
        finally:
            for serial in (args.sender, args.receiver):
                action(serial, "remove-node")
                run_as(serial, "rm", "-rf", folder)


if __name__ == "__main__":
    main()
