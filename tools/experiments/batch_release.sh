#!/bin/bash
# A/B of LeLinkRelease on the sleeping-S21 orientation (B), with stack snapshots (LE link counts) between
# configurations, then the S21-opener orientation (A) with release on, then the no-release control last.
# Starts from 0 stuck links.
cd "$(dirname "$0")/../.."
echo $$ > dev-builds/transport-work/batch.pid
H="python3 tools/experiments/ble_wake_sync.py"
SNAP="python3 tools/experiments/bt_endurance.py snapshot --note"
B="--initiator R52N10VMWAA --responder R5CR3050Z7T --sleep-responder --direction pull --budget 45000 --timeout 55000"
A="--initiator R5CR3050Z7T --responder R52N10VMWAA --direction pull"
echo "=== $(date +%T) start"
$SNAP "release-ab:start"
$H $B --repeat 5 --link race --saver off --note "B race release saver-off budget45"
$SNAP "release-ab:after B release"
$H $B --repeat 5 --link race --note "B race release saver-owner(on) budget45"
$SNAP "release-ab:after B release saver-on"
$H $A --repeat 5 --link race --note "A race release"
$SNAP "release-ab:after A release"
# Control last, so the links it may leave cannot confound the runs above.
$H $B --repeat 5 --link race --saver off --no-release --note "B race NO-release saver-off budget45"
$SNAP "release-ab:after B no-release"
echo "=== $(date +%T) batch done"
rm -f dev-builds/transport-work/batch.pid
