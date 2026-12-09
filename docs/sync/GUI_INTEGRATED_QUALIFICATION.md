# Integrated GUI and synchronization qualification

The owner accepted the independent 1.6.18-gui build. The primary checkout fast-forwarded from `df8166b` to `b57aa01`, incorporating the GUI variant, settings and pairing UI, synchronization runtime, defect register and test changes. No independent radio transport commit is included. The development version allocation is 1.6.19-dev, Android code 46. The accepted GUI artifact, published 1.5.5 and signed 1.6.15 keep their existing provenance.

## Runtime review

- **PT-0020, pairing at launch.** Publish the durable relationship and review state before opening transport. Unknown, absent, linking, paired, unavailable and reset-required are distinct. The local start path also restores pending and custody counts for an authorized dataset to avoid claiming freshness with an unconfirmed outbox.
- **PT-0024, freshness.** Use authenticated applied-cut evidence. Current matching challenges can stamp mutual verification, and covered asynchronous sender states can advance coverage at the sender's snapshot time. Receipts, custody, empty polls and replay duplicates do not advance freshness. Rejected future timestamps and unconfirmed local work remain separate.
- **PT-0025, activity.** Apply newly received groups and bracket actual record uploads. A relay poll, control-only request or late receipt cannot create the completed-record activity hold.
- **PT-0021, one-way reachability.** A client can commit activation after receiving an already-activated listener's offer and then stop sending review offers. The listener may never learn of the client's final activation if it cannot dial back. The client now finishes the approval exchange over that same route. A listener still waiting for activation can return an authenticated existing review response to a progress request, allowing recovery from a lost final exchange. This path does not grant authorization or expose records before existing authorization checks pass. Replace still requires the verified recovery backup and approved checkpoint.
- **PT-0023, quantity entry.** The 1.6.14 compact quantity display applied a two-decimal constraint to deliberate edits as well as generated values. This can reject an entire paste or progression of typed digits. The candidate retains explicit precise input while typing, keeps other displayed values compact, and continues to use the canonical value for saving and unit conversions.

## Disabled synchronization qualification

Source review covers app launch, job entry, retries, inbound sockets and the explicit relay health check. Disabling persists the option, cancels scheduled work and cancels and joins the active runtime passes. The foreground listener's reply work is bound to the foreground lifetime. Narrow use of the manually requested relay check remains available, with automatic authenticated confirmation gated on the current enabled options. Pairing, records and relay credentials are retained.

The device fixture establishes an authenticated relay route, observes a durable pending operation in custody with the peer stopped, turns synchronization off, and compares Android app-UID traffic counters after an in-flight settling interval. It checks absence of sync jobs, restarts the process, repeats readings through foreground and background, then deliberately re-enables and requires the original dataset and authenticated acceptance. The fixture uses only dedicated synthetic relay registrations. UID counters exclude traffic attributed to other applications and Android system UIDs. They are aggregate counters and do not establish DNS or packet attribution where Android accounts that work to a system UID. A finite test does not establish behavior on every device, network or scheduling state.

## Acceptance boundary

Record exact source, staged APK SHA-256, device evidence and counts in the versioned build report. Before public release, obtain focused independent review of the changed runtime, complete owner acceptance and qualify the exact signed production artifact including a signed in-place upgrade. See the existing production synchronization specification and pending privacy checklist.

## Owner acceptance on development installations

1. Update Pumping Dev in place. With synchronization off, check prior synthetic Pumping and Feeding rows and a linked Stash balance. Open a precise measured Feeding amount, confirm the compact display and save without editing the amount.
2. On two devices, pair through the normal camera workflow. Start with IP only. Approve Merge on both. Check that both leave review, see each other's records and show the saved pairing immediately after a cold launch, including one offline launch.
3. Enable remote sync and establish its route. Turn IP off, stop the receiving app and add a synthetic record on the sender. The sender can show Syncing during upload, while no-change checks and the eventual receipt should leave the indicator quiet. Reopen the receiver, check delivery, and compare Last synced with the detailed peer-state and mutual verification times.
4. With the relay route still configured, disable synchronization, reopen and track a local change. The other device should not receive it while this installation is off. Enable synchronization deliberately and check that the existing pair delivers the pending change without scanning again.

The owner procedure uses synthetic histories. Retain separate production approval, signing, signed-upgrade and disclosure checks.
