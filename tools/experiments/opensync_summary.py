#!/usr/bin/env python3
"""Summarize sleeping-peer (OPEN_SYNC_*) and lifecycle trials from the trials JSON-lines log.

Groups by run note and orientation, then reports n, passes, and nearest-rank median / p90 / max of the
user-relevant interval (trigger -> durable completion on the initiator), plus its parts.
"""
import argparse
import json
import math
from collections import defaultdict

NAMES = {"R52N10VMWAA": "Tab", "R5CR3050Z7T": "S21"}


def rank(values, q):
    values = sorted(v for v in values if v is not None)
    if not values:
        return None
    return values[min(len(values) - 1, max(0, math.ceil(len(values) * q) - 1))]


def stats(values):
    values = [v for v in values if v is not None]
    if not values:
        return "-"
    return f"n={len(values)} med={rank(values, 0.5)} p90={rank(values, 0.9)} max={max(values)}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log", default="dev-builds/transport-work/trials.jsonl")
    parser.add_argument("--since", default="2026-12-01 18:15")
    args = parser.parse_args()
    runs = defaultdict(lambda: {"trials": [], "verify": [], "note": "", "pair": ""})
    for line in open(args.log, encoding="utf-8"):
        r = json.loads(line)
        if r.get("time", "") < args.since:
            continue
        if r["tag"] == "OPEN_SYNC_TRIAL":
            runs[r["run"]]["trials"].append(r)
        elif r["tag"] == "OPEN_SYNC_VERIFY":
            runs[r["run"]]["verify"].append(r)
        elif r["tag"] == "RUN_SUMMARY" and r.get("command") == "opensync":
            runs[r["run"]]["note"] = r.get("note", "")
    for run, data in runs.items():
        trials = data["trials"]
        if not trials:
            continue
        first = trials[0]
        initiator = NAMES.get(first["device"], first["device"])
        firsts = [t for t in trials if t.get("attempt") == "first"]
        finals = [t for t in trials if t.get("attempt") != "first"] or firsts
        ini = lambda t, k: (t.get("initiator") or {}).get(k)
        ses = lambda t, k: int((t.get("responderSession") or {}).get(k)) if (t.get("responderSession") or {}).get(k) else None
        fg = lambda t, k: (t.get("foregroundClient") or {}).get(k)
        passed = sum(1 for v in data["verify"] if v.get("passed"))
        failures = [ini(t, "failure") or (t.get("responderSession") or {}).get("result") for t in trials
                    if not ini(t, "completed")]
        print(f"\n== {run} {data['note'] or first.get('scenario')} | initiator {initiator} | {first['mode']}/{first['transport']}"
              f"/{first.get('trigger')} exec={first.get('exec', 'broadcast')} release={first.get('release', '-')} link={first.get('link', 'forward')} scan={first.get('scan', 'lowpower')} idle={first['idleSeconds']}s | durable pass {passed}/{len(data['verify'])}")
        print("  trigger->complete ms (final attempts):", stats([ini(t, "completeMs") for t in finals]))
        print("  host issue->complete ms:              ", stats([ini(t, "hostIssueToDoneMs") for t in finals]))
        print("  trigger->responder wake ms:           ", stats([t.get("triggerToWakeMs") for t in finals]))
        print("  responder open ms:                    ", stats([ses(t, "openMs") for t in finals]))
        print("  responder session ms:                 ", stats([ses(t, "sessionMs") for t in finals]))
        print("  responder receiver ms / cpu ms:       ", stats([ses(t, "receiverMs") for t in finals]), "|",
              stats([ses(t, "cpuMs") for t in finals]))
        print("  initiator advertising/open/first ms:  ", stats([ini(t, "advertisingMs") for t in finals]), "|",
              stats([ini(t, "openMs") for t in finals]), "|", stats([ini(t, "firstRequestMs") for t in finals]))
        if any(t.get("foregroundClient") for t in trials):
            print("  foreground client discovered/session: ", stats([fg(t, "discoveredMs") for t in finals]), "|",
                  stats([fg(t, "sessionMs") for t in finals]))
        transports = defaultdict(int)
        for t in finals:
            transports[(t.get("responderSession") or {}).get("transport", "fg" if t.get("foregroundClient") else None)] += 1
        links = defaultdict(int)
        for t in finals:
            links[(t.get("responderSession") or {}).get("link")] += 1
        print("  responder links:", dict(links), "| saver (responder):",
              sorted({str(t["responderBefore"].get("batterySaver")) for t in trials}))
        reverse = [(ini(t, "reverseConnects"), ini(t, "reverseFailures")) for t in finals if ini(t, "reverseConnects") is not None]
        if reverse:
            print("  initiator reverse dials (connects, failures):", reverse)
            reasons = sorted({r for t in finals for r in (ini(t, "reverseFailureReasons") or "").split(",") if r})
            if reasons:
                print("  reverse dial failures:", reasons[:8])
        jobs = []
        for t in finals:
            log = " ".join(t.get("responderLog") or [])
            pick = lambda key: (__import__("re").search(rf"{key}=(\S+)", log) or [None, None])[1]
            if "job " in log:
                jobs.append((pick("result") if "job scheduled" in log else None, pick("scheduleToStartMs"), pick("expedited"),
                             pick("network"), pick("internetCap"), pick("stopReason")))
        if jobs:
            print("  job (scheduled, scheduleToStartMs, expedited, network, internetCap, stopReason):", jobs)
        print("  responder retried:", sorted({(t.get("responderSession") or {}).get("retried") for t in finals}, key=str))
        print("  responder transports:", dict(transports), "| responder after:",
              sorted({(t["responderAfter"].get("procState"), t["responderAfter"].get("appWakeLocks")) for t in trials}, key=str))
        states = sorted({(t["responderBefore"].get("wakefulness"), t["responderBefore"].get("deepIdle"),
                          t["responderBefore"].get("lightIdle"), t["responderBefore"].get("pid") is None) for t in trials}, key=str)
        print("  responder before (wakefulness, deep, light, processDead):", states)
        if failures:
            print("  incomplete attempts:", failures)


if __name__ == "__main__":
    main()
