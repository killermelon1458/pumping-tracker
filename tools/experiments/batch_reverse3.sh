#!/bin/bash
# Re-test after bounding reverse dials (4 per opportunity, backoff) and retrying the forward dial inside
# the race. A foreground L2CAP health check (Tab dials S21) runs before and after every configuration so
# that a wedged Bluetooth stack is detected where it happens instead of confounding later runs.
cd "$(dirname "$0")/../.."
echo $$ > dev-builds/transport-work/batch.pid
H="python3 tools/experiments/ble_wake_sync.py"
HC="python3 tools/experiments/bt_transport_trials.py secure --server R5CR3050Z7T --client R52N10VMWAA --repeat 2"
A="--initiator R5CR3050Z7T --responder R52N10VMWAA --direction pull"
B="--initiator R52N10VMWAA --responder R5CR3050Z7T --sleep-responder --direction pull"
L="--budget 45000 --timeout 55000"
echo "=== $(date +%T) start"
$HC --note "health 0"
$H $A --repeat 5 --link race --note "A race bounded"
$HC --note "health 1 (after A race)"
$H $B --repeat 5 --link race $L --saver off --note "B race bounded saver-off budget45"
$HC --note "health 2 (after B race saver-off)"
$H $B --repeat 5 --link race $L --note "B race bounded saver-owner(on) budget45"
$HC --note "health 3 (after B race saver-on)"
$H $B --repeat 5 --link reverse $L --saver off --note "B reverse bounded saver-off budget45"
$HC --note "health 4 (after B reverse)"
echo "=== $(date +%T) batch done"
rm -f dev-builds/transport-work/batch.pid
