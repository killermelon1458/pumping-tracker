#!/bin/bash
# Workstream 2: where the sleeping S21 runs its session under the owner's Battery Saver (on, sticky):
# the BLE wake broadcast's goAsync window versus JobScheduler jobs it schedules. LAN rows test whether an
# expedited job with a network constraint lifts the Battery Saver network block; the L2CAP row tests an
# expedited job without any network constraint.
cd "$(dirname "$0")/../.."
echo $$ > dev-builds/transport-work/batch.pid
H="python3 tools/experiments/ble_wake_sync.py"
SNAP="python3 tools/experiments/bt_endurance.py snapshot --note"
B="--initiator R52N10VMWAA --responder R5CR3050Z7T --sleep-responder --direction pull --budget 45000 --timeout 55000"
LAN="--transport lan --prefer lan"
echo "=== $(date +%T) start"
$SNAP "jobs:start"
$H $B $LAN --repeat 3 --exec broadcast --note "B lan saver-on exec=broadcast"
$H $B $LAN --repeat 5 --exec job-exp-net --note "B lan saver-on exec=job-exp-net"
$H $B $LAN --repeat 3 --exec job-exp-local --note "B lan saver-on exec=job-exp-local"
$H $B $LAN --repeat 3 --exec job-regular --note "B lan saver-on exec=job-regular"
$H $B --repeat 5 --link race --exec job-exp --note "B l2cap saver-on exec=job-exp"
$SNAP "jobs:after B"
# Race-loser release fix: orientation A, where a cancelled forward dial left a stuck link (2ee7772c).
$H --initiator R5CR3050Z7T --responder R52N10VMWAA --direction pull --repeat 5 --link race --note "A race release+loser-fix"
sleep 45
$SNAP "jobs:after A (settled 45 s)"
echo "=== $(date +%T) batch done"
rm -f dev-builds/transport-work/batch.pid
