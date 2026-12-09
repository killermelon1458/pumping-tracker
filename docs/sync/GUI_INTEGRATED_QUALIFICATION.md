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

## Results

Official build 1.6.19-dev, code 46, staged from clean `198813bda72af00a07f155a270899c58262ce098`. Its last application change is `56dcddb`. APK SHA-256 `a26acc0234ce874d765584ea59fc13aec265e7c80991a8cee35b0e3d4064d316`, debug certificate as for 1.6.14-dev. The versioned `BUILD_INFO.md` records the commands and evidence files. All device work used synthetic data under the shared hardware lock. The owner-reserved Tab S6 was not used.

| Area | Result |
| --- | --- |
| Host | 625 debug unit cases on the exact source. 624 debug and 618 release cases at `56dcddb`, plus the late-relay case in focused debug and release runs. 36 tooling cases. Lint 0 errors. |
| UI (emulator API 36.1) | 74 connected cases. 67 passed initially. 7 stale label, lazy-list or click-position assertions passed after test-only corrections. Precise typed quantities are kept; generated display stays compact. |
| PT-0020 | Paired cold start online and offline showed only withheld then Synced, at about 1.2 and 1.3 s. Pair device never appeared. |
| PT-0021 | Interrupted final activation exchange recovers on real Room/E2EE without early authorization. S21 + emulator IP-only Merge: 16 pumps, 2 feeds, 2 bags, matching journals after restart, both mutual, nothing pending. |
| PT-0024 / PT-0025 | Hosted ARQS with disposable identities. Actual upload showed activity. Empty polls and the late receipt stayed quiet. The late authenticated progress case advances coverage only; a replay does not advance it. |
| Disabled sync (PT-0026) | With the relay registration retained, app-UID counters held at 119508 TX / 140549 RX with zero tracking jobs: live, after reopening, in background and across a network cycle on the disposable emulator. Re-enable delivered the pending record without rescanning, and the receipt cleared the sender. Unpair and relay-identity cleanup passed on both devices. |
| Exact bytes | The staged APK updated official 1.6.14-dev in place on a disposable emulator and launched twice without crashes. The UI-test APK has identical entry content to the staged APK. The privacy-fixture GUI APK matches a GUI build of `198813b` apart from its signature. |

Not established: two physical phones for PT-0021, signed Replace completion, long natural battery use while disabled, and traffic attributed to system UIDs.

## Independent review and GIR-01 remediation

The independent review of `56dcddb`/`198813b` (audit branch `audit/gui-1.6.19-review`, `52c06e6`) found no release blockers. It independently verified PT-0020, PT-0024, PT-0025 and PT-0026, and the PT-0021 authorization boundary. Its host runs passed 625 debug and 619 release unit tests. It raised one Low finding, GIR-01, and three observations, GIR-O1 to GIR-O3. All are recorded in the defect tracker.

GIR-01 is corrected in `f577818`. One acceptance classifier covers every relay message type. A permanent refusal is ACKed `REJECTED` and only removed from the queue: no records, application receipt or freshness. Recoverable failures keep custody. `RelayRejectionTest` covers this on host. Full host suites on `f577818` passed 627 debug and 621 release unit tests, and lint has 0 errors. The focused independent re-check (audit `c71a6ad`) found GIR-01 resolved with no regression and reported a test-reliability observation, GIR-O4. It is staged as 1.6.20-dev, code 47, from clean `4766fac` (APK SHA-256 `fbafc2a93d7470252e55b751df4103771e0b01cc42500a5fa026cfb960d489a7`).

PT-0021 on two physical devices: the S21 and Tab S6 ran IP-only fixtures on the same Wi-Fi with byte-identical bytes, using dedicated synthetic `.debug` stores. All four passed:
- Merge with the S21 inviting;
- Merge with the Tab inviting;
- Replace with the S21 as source;
- Replace with the Tab as source.

Each Replace source reached linked, mutual and no-pending completion on its own; none stayed at "Sharing approved". Still outstanding: signed production Replace, and physical one-way reachability, which is covered by a host test and the earlier S21 + emulator run.

## Acceptance boundary

Record exact source, staged APK SHA-256, device evidence and counts in the versioned build report. Before public release, obtain focused independent review of the changed runtime, complete owner acceptance and qualify the exact signed production artifact including a signed in-place upgrade. See the existing production synchronization specification and pending privacy checklist.

## Owner acceptance on development installations

1. Update Pumping Dev in place. With synchronization off, check prior synthetic Pumping and Feeding rows and a linked Stash balance. Open a precise measured Feeding amount, confirm the compact display and save without editing the amount.
2. On two devices, pair through the normal camera workflow. Start with IP only. Approve Merge on both. Check that both leave review, see each other's records and show the saved pairing immediately after a cold launch, including one offline launch.
3. Enable remote sync and establish its route. Turn IP off, stop the receiving app and add a synthetic record on the sender. The sender can show Syncing during upload, while no-change checks and the eventual receipt should leave the indicator quiet. Reopen the receiver, check delivery, and compare Last synced with the detailed peer-state and mutual verification times.
4. With the relay route still configured, disable synchronization, reopen and track a local change. The other device should not receive it while this installation is off. Enable synchronization deliberately and check that the existing pair delivers the pending change without scanning again.

The owner procedure uses synthetic histories. Retain separate production approval, signing, signed-upgrade and disclosure checks.
