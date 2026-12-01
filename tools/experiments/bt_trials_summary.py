#!/usr/bin/env python3
"""Summarize bt_transport_trials.py JSON lines by run note (from the shared reservations log)."""
import argparse
import json
import math
import re
from collections import defaultdict

RESERVATIONS = "/home/obtuse/.local/state/pumping-tracker/coordination/DEVICE_RESERVATIONS.md"


def stats(values):
    values = sorted(values)
    if not values:
        return "n=0"
    def rank(p):
        return values[max(0, math.ceil(p * len(values)) - 1)]
    return f"n={len(values)} median={rank(0.5)} p90={rank(0.9)} max={values[-1]}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", default="dev-builds/transport-work/trials.jsonl")
    args = parser.parse_args()
    notes = {}
    for line in open(RESERVATIONS, encoding="utf-8"):
        match = re.search(r"LOCK ACQUIRED run (\w+): (.*?) \|", line)
        if match:
            notes[match.group(1)] = match.group(2)
    rows = [json.loads(line) for line in open(args.input, encoding="utf-8")]
    by_run = defaultdict(list)
    for row in rows:
        by_run[row["run"]].append(row)
    groups = defaultdict(lambda: defaultdict(list))
    for run, items in by_run.items():
        note = notes.get(run, run)
        for row in items:
            tag = row["tag"]
            if tag == "BT_DISCOVERY" and "ms" in row:
                groups[note]["discovery ms"].append(row["ms"])
            elif tag == "BT_DISCOVERY":
                groups[note]["discovery failures"].append(1)
            elif tag == "BT_METRIC" and row["phase"] == "connect":
                groups[note][f"connect {row['result']}"].append(row["ms"])
            elif tag == "BT_SAMPLE":
                key = f"exchange {row['size']}B {'echo' if row['echo'] else 'ack'}"
                groups[note][key + (" ok" if row["ok"] else " FAIL")].append(row["ms"])
            elif tag == "BT_SECURE" and row.get("phase") in ("probe", "receipt"):
                groups[note][f"secure {row['phase']} ms"].append(row["ms"])
            elif tag == "BT_SECURE" and row.get("phase") == "done":
                groups[note]["secure commit-to-last-receipt ms"].append(row["commitToLastReceiptMs"])
            elif tag == "RUN_SUMMARY":
                groups[note]["runs passed"].append(row["passed"])
                groups[note]["runs total"].append(row["of"])
            elif tag == "P2P_RESULT":
                groups[note][f"p2p {row.get('mode')} {row.get('result')}"].append(row.get("ms", 0))
    for note, metrics in groups.items():
        print(f"## {note}")
        for key, values in sorted(metrics.items()):
            if key.startswith("runs"):
                print(f"  {key}: {sum(values)}")
            elif "failures" in key:
                print(f"  {key}: {len(values)}")
            else:
                print(f"  {key}: {stats(values)}")


if __name__ == "__main__":
    main()
