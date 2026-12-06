#!/usr/bin/env python3
"""Index and optionally rotate completed official development APK directories."""
import argparse
import fcntl
import hashlib
import json
import re
import shutil
import tempfile
from pathlib import Path
from xml.etree import ElementTree

VERSION = re.compile(r"\d+\.\d+\.\d+-dev")
PRIMARY_APP = "dev.killermelon1458.pumping.debug"
INDEX = "BUILD_HISTORY.json"


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def manifest(directory):
    entries = {}
    for path in directory.rglob("*"):
        if path.is_symlink() or not (path.is_file() or path.is_dir()):
            raise ValueError(f"Unsupported archive entry: {path}")
        entries[path.relative_to(directory).as_posix()] = sha256(path) if path.is_file() else None
    return entries


def completed(root):
    builds = {}
    if not root.exists():
        return builds
    for directory in root.iterdir():
        version = directory.name
        if not VERSION.fullmatch(version) or not directory.is_dir() or directory.is_symlink():
            continue
        stem = f"Pumping-{version}"
        apk = directory / f"{stem}.apk"
        report = directory / "BUILD_INFO.md"
        metadata = directory / f"{stem}.build.json"
        if not all(p.is_file() and not p.is_symlink() for p in (apk, report, metadata)):
            continue
        data = json.loads(metadata.read_text())
        if data.get("application_id") != PRIMARY_APP or data.get("version_name") != version:
            continue
        checksum = sha256(apk)
        if checksum != data.get("apk_sha256"):
            raise ValueError(f"APK checksum differs from the build report: {apk}")
        commit = data.get("source_head")
        source = commit if not data.get("working_tree_dirty", True) and re.fullmatch(r"[a-f0-9]{40}", commit or "") else None
        builds[version] = {
            "version": version, "version_code": int(data["version_code"]),
            "source_commit": source, "apk_sha256": checksum, "artifact": str(apk),
            "qualification": "See BUILD_INFO.md", "owner_acceptance": "Unrecorded in index",
        }
    return builds


def check_syncthing(archive, configs):
    roots = []
    for config in configs:
        if config.is_file():
            roots.extend(Path(folder.attrib["path"]).expanduser().resolve()
                         for folder in ElementTree.parse(config).findall("folder"))
    if not roots or any(archive.is_relative_to(root) or root.is_relative_to(archive) for root in roots):
        raise ValueError("Could not verify that the archive is outside the configured Syncthing folders")


def archive_build(original, target):
    expected = manifest(original)
    if target.is_symlink():
        raise ValueError(f"Archive target is a symlink: {target}")
    if not target.exists():
        with tempfile.TemporaryDirectory(prefix=".copy-", dir=target.parent) as temporary:
            copy = Path(temporary) / original.name
            shutil.copytree(original, copy, symlinks=True)
            if manifest(copy) != expected or manifest(original) != expected or target.exists() or target.is_symlink():
                raise ValueError(f"Cannot verify archive copy for {original.name}")
            copy.rename(target)
    if target.is_symlink() or manifest(target) != expected or manifest(original) != expected:
        raise ValueError(f"Archive differs from the original: {target}")
    shutil.rmtree(original)


def refresh(active, archive, protected=(), apply=False):
    index = active / INDEX
    previous = json.loads(index.read_text()) if index.exists() else {}
    current, stored = completed(active), completed(archive)
    collisions = {version for version in current.keys() & stored.keys()
                  if current[version]["apk_sha256"] != stored[version]["apk_sha256"]}
    if collisions:
        raise ValueError(f"Different APKs exist for {', '.join(sorted(collisions))}")
    latest = sorted(current, key=lambda version: current[version]["version_code"], reverse=True)
    if apply:
        archive.mkdir(parents=True, exist_ok=True)
        for version in reversed(latest[3:]):
            if version in protected:
                continue
            archive_build(active / version, archive / version)
            print(f"Archived {version}")
        current, stored = completed(active), completed(archive)
    builds = {**stored, **current}
    for version, build in builds.items():
        old = previous.get(version, {})
        if old.get("apk_sha256") == build["apk_sha256"]:
            for field in ("source_commit", "qualification", "owner_acceptance"):
                if old.get(field):
                    build[field] = old[field]
        build["location"] = "active" if version in current else "archived"
    with tempfile.NamedTemporaryFile("w", dir=active, prefix=".build-history-", delete=False) as output:
        temporary = Path(output.name)
        json.dump(builds, output, indent=2, sort_keys=True)
        output.write("\n")
    temporary.replace(index)
    return [version for version in latest[3:] if version not in protected]


def main():
    home = Path.home()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--active", type=Path, default=Path("dev-builds"))
    parser.add_argument("--archive", type=Path, default=home / "archives/pumping-tracker/dev-builds")
    parser.add_argument("--keep", action="append", default=[], help="Protect a build still needed for testing")
    parser.add_argument("--apply", action="store_true", help="Rotate older builds after coordination")
    args = parser.parse_args()
    active, archive = args.active.resolve(), args.archive.resolve()
    if archive.is_relative_to(active) or active.is_relative_to(archive):
        parser.error("Active and archive directories must be separate")
    if args.apply:
        check_syncthing(archive, [home / ".local/state/syncthing/config.xml",
                                  home / ".config/syncthing/config.xml"])
    with (active / ".retention.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        to_rotate = refresh(active, archive, args.keep, args.apply)
        if not args.apply:
            print("Archive candidates:", ", ".join(to_rotate) or "none")


if __name__ == "__main__":
    main()
