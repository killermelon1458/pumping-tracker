#!/usr/bin/env python3
"""Stages a validated independent-transport APK for the owner as dev-builds/Transport-NNN.apk and
dev-builds/Transport-Latest.apk, and records it in the build history.

Only run this after the exact APK passed owner-workflow validation on the dedicated devices.

    python3 tools/experiments/stage_transport.py --build 001 --apk <candidate.apk> --commit <hash> \
        --validation "..." --changes "..." --limitations "..."

Checks before staging:
- the APK embeds the same transport build number and source commit (manifest metadata);
- the application ID and the application label are as expected;
- it has exactly one launcher activity;
- Transport-NNN.apk does not already exist with different contents (numbers are never reused).

Transport-Latest.apk is replaced atomically and verified byte-identical (SHA-256) to the numbered file.
"""
import argparse
import datetime
import hashlib
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
OUT = os.path.join(ROOT, "dev-builds")
HISTORY = os.path.join(ROOT, "docs", "sync", "TRANSPORT_BUILD_HISTORY.md")
PACKAGE = "dev.killermelon1458.pumping.debug.xport"
LABEL = "Pumping Transport"
AAPT2 = os.path.expanduser("~/Android/Sdk/build-tools/36.1.0/aapt2")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def inspect(apk):
    badging = subprocess.run([AAPT2, "dump", "badging", apk], capture_output=True, text=True, check=True).stdout
    tree = subprocess.run([AAPT2, "dump", "xmltree", "--file", "AndroidManifest.xml", apk],
                          capture_output=True, text=True, check=True).stdout
    meta = {}
    lines = tree.splitlines()
    for i, line in enumerate(lines):
        m = re.search(r'A: http://schemas.android.com/apk/res/android:name\(0x[0-9a-f]+\)="(app\.pumping\.transport\w+)"', line)
        if m:
            for nxt in lines[i + 1:i + 3]:
                v = re.search(r'android:value\(0x[0-9a-f]+\)="([^"]*)"', nxt)
                if v:
                    meta[m.group(1)] = v.group(1)
    return {
        "package": re.search(r"package: name='([^']+)'", badging).group(1),
        "versionName": re.search(r"versionName='([^']+)'", badging).group(1),
        "versionCode": re.search(r"versionCode='([^']+)'", badging).group(1),
        "label": (re.search(r"application-label:'([^']*)'", badging) or re.search(r"application: label='([^']*)'", badging)).group(1),
        "launchers": re.findall(r"launchable-activity: name='([^']+)'", badging),
        "build": meta.get("app.pumping.transportBuild"),
        "commit": (meta.get("app.pumping.transportCommit") or "").removeprefix("git:"),
    }


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--build", required=True)
    p.add_argument("--apk", required=True)
    p.add_argument("--commit", required=True)
    p.add_argument("--validation", required=True)
    p.add_argument("--changes", required=True)
    p.add_argument("--limitations", required=True)
    a = p.parse_args()
    if not re.fullmatch(r"[0-9]{3}", a.build):
        sys.exit("--build must be three digits")
    info = inspect(a.apk)
    full = subprocess.run(["git", "-C", ROOT, "rev-parse", a.commit], capture_output=True, text=True, check=True).stdout.strip()
    problems = []
    if info["package"] != PACKAGE: problems.append(f"package {info['package']}")
    if info["label"] != LABEL: problems.append(f"label {info['label']!r}")
    if len(info["launchers"]) != 1: problems.append(f"launchers {info['launchers']}")
    if info["build"] != f"Transport-{a.build}": problems.append(f"embedded build {info['build']}")
    if not info["commit"] or not full.startswith(info["commit"]): problems.append(f"embedded commit {info['commit']} vs {full}")
    if problems:
        sys.exit("Refusing to stage: " + "; ".join(problems))
    digest = sha256(a.apk)
    name = f"Transport-{a.build}.apk"
    numbered = os.path.join(OUT, name)
    if os.path.exists(numbered):
        if sha256(numbered) != digest:
            sys.exit(f"Refusing: {name} already exists with different contents (numbers are never reused)")
    else:
        shutil.copyfile(a.apk, numbered + ".tmp")
        os.replace(numbered + ".tmp", numbered)
    latest = os.path.join(OUT, "Transport-Latest.apk")
    shutil.copyfile(numbered, latest + ".tmp")
    os.replace(latest + ".tmp", latest)
    if not (sha256(numbered) == sha256(latest) == digest):
        sys.exit("Checksum mismatch after copying")
    entry = (f"\n## Transport build {a.build}\n"
             f"- File: `dev-builds/{name}` (also `dev-builds/Transport-Latest.apk` when staged)\n"
             f"- Application: {LABEL} · `{PACKAGE}` · {info['versionName']} · versionCode {info['versionCode']} (not an official code)\n"
             f"- Source commit: `{full}`\n"
             f"- SHA-256: `{digest}`\n"
             f"- Built and staged: {datetime.datetime.now().astimezone().strftime('%Y-%m-%d %H:%M %Z')}\n"
             f"- Validation: {a.validation}\n"
             f"- Changes: {a.changes}\n"
             f"- Known limitations: {a.limitations}\n")
    with open(HISTORY, "a") as f:
        f.write(entry)
    shutil.copyfile(HISTORY, os.path.join(OUT, "TRANSPORT_BUILD_HISTORY.md"))
    print(f"{numbered}\n{latest}\nsha256 {digest}\ncommit {full}")


if __name__ == "__main__":
    main()
