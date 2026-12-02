#!/usr/bin/env python3
"""Summarize manually exported Pumping connection analytics without cross-device clock joins."""

import argparse
from collections import Counter, defaultdict
from datetime import datetime
import json
from pathlib import Path
import re
from statistics import median

MAX_EXPORT_BYTES = 2 * 1024 * 1024
OPERATIONS = {
    "APP_START", "IP_EXCHANGE", "ROUTE_FALLBACK", "SECURE_ACCEPTANCE",
    "PREVIEW_TRIGGER", "PREVIEW_SCHEDULE", "PREVIEW_CONNECT", "PREVIEW_EXCHANGE",
    "PREVIEW_AUTHENTICATE", "PREVIEW_APPLY", "PREVIEW_UI_UPDATE", "PREVIEW_RECEIPT",
    "PREVIEW_RECONCILIATION", "PREVIEW_JOB_DELAY", "SECURE_BACKGROUND_SYNC",
    "SECURE_RELAY_CYCLE", "RELAY_SEND", "RELAY_POLL", "RELAY_ACK", "RELAY_CUSTODY_TO_RECEIPT",
}
RESULTS = {
    "STARTED", "SUCCESS", "FAILURE", "UNAVAILABLE", "PERMISSION", "BUSY", "TIMEOUT",
    "DISCONNECTED", "INVALID", "CANCELLED", "SKIPPED", "PENDING", "DUPLICATE",
    "QUEUED", "EMPTY", "BACKGROUND", "FOREGROUND",
}
PATHS = {"IP", "WIFI_DIRECT", "ARQS"}


def parse_minute(value):
    try:
        time = datetime.fromisoformat(value)
    except ValueError as failure:
        raise argparse.ArgumentTypeError("Use an ISO 8601 minute with a timezone") from failure
    if time.utcoffset() is None or time.second or time.microsecond:
        raise argparse.ArgumentTypeError("Use an explicit timezone and whole-minute boundary")
    return int(time.timestamp() // 60)


def nonnegative_int(value):
    return type(value) is int and value >= 0


def read_export(path):
    with path.open("rb") as stream:
        raw = stream.read(MAX_EXPORT_BYTES + 1)
    if len(raw) > MAX_EXPORT_BYTES:
        raise ValueError("Connection export exceeds the supported size")
    report = json.loads(raw)
    if (
        not isinstance(report, dict)
        or report.get("schema") != 1
        or not isinstance(report.get("events"), list)
        or report.get("summary") == "Application diagnostics"
    ):
        raise ValueError("Expected a schema-1 connection analytics export")
    return report


def summarize(report, since=None, until=None):
    counts = Counter()
    durations = defaultdict(list)
    rows = 0
    for event in report["events"]:
        if not isinstance(event, dict):
            continue
        minute = event.get("epochMinute")
        if not nonnegative_int(minute) or (since is not None and minute < since) or (
            until is not None and minute >= until
        ):
            continue
        rows += 1
        operation = event.get("operation")
        result = event.get("result")
        if not isinstance(operation, str) or operation not in OPERATIONS:
            continue
        if not isinstance(result, str) or result not in RESULTS:
            continue
        transport = event.get("transport")
        origin = event.get("fromTransport")
        path = transport if isinstance(transport, str) and transport in PATHS else "unspecified"
        if isinstance(origin, str) and origin in PATHS:
            path = f"{origin} → {path}"
        key = operation, path, result
        counts[key] += 1
        duration = event.get("durationMs")
        if nonnegative_int(duration) and duration <= 86_400_000:
            durations[key].append(duration)

    build = report.get("build")
    build = build if isinstance(build, str) and re.fullmatch(r"[0-9][0-9a-z.+-]{0,39}", build) else "unknown"
    api = report.get("api")
    api = api if nonnegative_int(api) else "unknown"
    omitted = [report.get(key) for key in ("omittedDetails", "omittedSinceProcessStart")]
    omitted = [str(value) if nonnegative_int(value) else "unknown" for value in omitted]
    lines = [
        f"Build {build} · Android API {api} · {rows} retained rows in the window",
        f"Collection enabled at export: {'yes' if report.get('enabled') is True else 'no or unknown'}",
        f"Export-wide omissions: {omitted[0]} aged or trimmed · {omitted[1]} dropped this process",
    ]
    for (op, path, result), count in sorted(counts.items()):
        samples = durations[op, path, result]
        timing = ""
        if samples:
            timing = f" · {len(samples)} timed · median {median(samples):g} ms ({min(samples)}–{max(samples)})"
        lines.append(f"{op} · {path} · {result} · {count}{timing}")
    if not counts:
        lines.append("No matching synchronization events were retained.")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("exports", nargs="+", metavar="LABEL=FILE")
    parser.add_argument("--since", type=parse_minute, help="Inclusive ISO 8601 whole minute with timezone")
    parser.add_argument("--until", type=parse_minute, help="Exclusive ISO 8601 whole minute with timezone")
    args = parser.parse_args()
    if args.since is not None and args.until is not None and args.since >= args.until:
        parser.error("--since must precede --until")
    reports = []
    try:
        for export in args.exports:
            label, separator, filename = export.partition("=")
            if not separator or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,23}", label):
                parser.error("Use a short non-personal LABEL=FILE for each export")
            reports.append(f"## {label}\n{summarize(read_export(Path(filename)), args.since, args.until)}")
    except (OSError, UnicodeError, ValueError):
        parser.exit(2, "Could not read a supported connection analytics export.\n")
    print("Each row counts recorded events, not unique operations or attempts by the other device. "
          "Durations are local to each event. Measure tap-to-arrival separately.\n")
    print("\n\n".join(reports))


if __name__ == "__main__":
    main()
