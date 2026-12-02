#!/bin/bash
# Orientation B (tablet opens, S21 sleeping): link mode x Battery Saver x responder budget, plus an
# orientation A regression. Battery Saver changes are made and restored by the harness per run.
cd "$(dirname "$0")/../.."
echo $$ > dev-builds/transport-work/batch.pid
H="python3 tools/experiments/ble_wake_sync.py"
B="--initiator R52N10VMWAA --responder R5CR3050Z7T --sleep-responder --direction pull"
L="--budget 45000 --timeout 55000"
echo "=== $(date +%T) start"
$H $B --repeat 5 --link race $L --note "B race saver-owner(on) budget45"
$H $B --repeat 5 --link race $L --saver off --note "B race saver-off budget45"
$H $B --repeat 5 --link race --saver off --note "B race saver-off budget20"
$H $B --repeat 5 --link forward $L --saver off --note "B forward saver-off budget45"
$H $B --repeat 5 --link reverse $L --saver off --note "B reverse saver-off budget45"
$H $B --repeat 5 --transport lan --prefer lan $L --saver off --note "B lan saver-off budget45"
$H $B --repeat 3 --transport lan --prefer lan $L --note "B lan saver-owner(on) budget45"
$H --initiator R5CR3050Z7T --responder R52N10VMWAA --repeat 5 --direction pull --link race --note "A race regression"
echo "=== $(date +%T) batch done"
rm -f dev-builds/transport-work/batch.pid
