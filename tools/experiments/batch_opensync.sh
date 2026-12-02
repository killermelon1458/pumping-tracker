#!/usr/bin/env bash
# Sequential sleeping-peer trial matrix. Each harness run takes and releases the shared hardware lock.
set -u
cd "$(dirname "$0")/../.."
H="python3 tools/experiments/ble_wake_sync.py"
T=R52N10VMWAA; S=R5CR3050Z7T
run() { echo "=== $(date +%T) $*"; timeout 3600 $H "$@" 2>&1 | grep -E "RUN_SUMMARY|OPEN_SYNC_VERIFY|FAILED|Traceback|Error" | cut -c1-400; }
for pair in "$S $T" "$T $S"; do
  set -- $pair; I=$1; R=$2
  for d in pull push both none; do
    run --initiator $I --responder $R --direction $d --records 3 --idle 20 --sleep-responder --repeat 5 --note "matrix $d l2cap"
  done
  run --initiator $I --responder $R --direction push --interrupt AFTER_PULL --records 2 --idle 20 --sleep-responder --repeat 3 --note "matrix interrupt after pull"
  run --initiator $I --responder $R --direction pull --interrupt DURING_PUSH --records 2 --idle 20 --sleep-responder --repeat 3 --note "matrix interrupt during push"
  run --initiator $I --responder $R --direction both --transport lan --records 3 --idle 20 --sleep-responder --repeat 5 --note "matrix ble-wake lan"
  run --initiator $I --responder $R --direction both --mode foreground --records 3 --repeat 5 --note "matrix foreground l2cap"
  run --initiator $I --responder $R --direction both --mode foreground --transport lan --records 3 --repeat 5 --note "matrix foreground lan"
done
echo "=== $(date +%T) batch done"
