# 1.6.14-dev owner retest

Use test records in **Pumping Dev**. This build is for acceptance testing. Production security approval for household records is still pending.

1. Install in place over 1.6.13-dev on each device. Confirm that previous Pump, Feeding and Stash records are visible, including any records still stored by 1.6.12-dev. Check one linked withdrawal and its remaining balance. Open each editor with an existing quantity, including a three-ounce entry. Verify the compact value, cancel or save without editing, then reopen.
2. In **Profile → Synchronization**, set **This device's name** on each phone and pair using the normal QR exchange. The temporary 1.6.13 pair does not carry across this upgrade. Approve the history merge on both devices. Rename one device after pairing and confirm that the peer's Synchronization screen updates without pairing again.
3. Create a record on each phone. When the other phone receives it, look for **Syncing**, then **Synced** with a check or **Last synced**. Open Synchronization settings to check both timestamps and any pending or relay-custody counts. Leave both phones idle for several checks. The pill should stay steady and should not rewrite the time on empty checks.
4. On Pumping and Feeding, check the last-event label at left, elapsed time beneath it and the pill near the middle. In Stash, check that the pill is centered above the usual content. With unresolved conflicts, tap the red indicator to open review. One conflict shows the icon alone. More than one adds a count. Increase the Android font size and check that the controls remain readable and clickable.
5. Optional network regression. Keep Tailscale connected on both phones at pairing time, turn off Wi-Fi where cellular service permits, disable ARQS, and confirm IP synchronization. To repeat the accepted ARQS workflow, enable the same relay on both phones with a reachable IP route first. Then disable IP, close the receiver, make several test changes and reopen it. The relay should deliver the backlog automatically.

A new VPN route enabled after pairing may still require an existing reachable route or pairing while the VPN is available. In advanced IP settings, compare the currently discovered addresses if needed. Please share diagnostic exports through the established private channel.

## Owner acceptance

The owner accepted code 41 from source `dc5ceef575f4a1584ea6c57878b98cee781aa91c`. The device recovered pumping records from both 1.6.12-dev and 1.6.13-dev. Owner checks passed for pairing, initial synchronization, LAN, ARQS-only delivery, and the compact status and tracking headers. Through the ordinary tracking and review interface the owner resolved simultaneous duplicate creations, concurrent edits, and overlapping pumping entries, including cases with local and incoming conflicts together.

The reported Feeding discrepancy occurred with Tailscale intentionally disconnected and a backdated feeding. Reconnecting reconciled the histories. The elapsed-time presentation worked as designed. The owner accepted the V1 requirement to enable Tailscale during pairing when relying on it for later IP delivery.
