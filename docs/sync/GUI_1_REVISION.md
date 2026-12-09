# GUI-1 revision: freshness, device name, relay settings, network audit

GUI track (`dev/gui`), 2026-12-08. Owner brief "GUI-1 Revision and Validation". Builds on [GUI-1](GUI_1_SYNC_SETTINGS.md). Official build: 1.6.18-gui / code 45 (see `dev-builds/1.6.18-gui/BUILD_INFO.md`).

## Changes

| Area | Change | Code |
| --- | --- | --- |
| Freshness (PT-0024) | Mutual agreement is stamped at every authenticated equal-progress verification. Peer coverage moves to the newest sender `asOf` whose progress is applied locally. Late relay responses contribute coverage only. Future and zero times are rejected, and values never regress. See [evidence and semantics](SYNC_FRESHNESS_EVIDENCE.md). | `TrackingFreshnessLedger.kt`, `SecurePreview.kt` |
| Device name | Card at the top of Synchronization, always visible. Autosaves after a 700 ms debounce. Flushed before enabling, inviting, scanning and on stop. Uses the existing validation (trim, 48 characters, no control characters). On failure the previous saved name is kept and a notice is shown. The identity is never regenerated. The Save button is removed. | `TrackingSynchronizationActivity.kt`, `TrackingSyncRuntime.nameDeviceDetached` |
| Relay settings | Advanced is available before enabling. It has the server address (default `https://arqs.voidpoint.us`), Save address, Restore default and an explicit "Test relay server". The test checks only that the server answers and says so. When a different server is already registered, the existing safeguard notice is shown. The main settings keep "Remote synchronization", "Use cellular data" and "Test remote connection to paired device". | same |
| Tests | Version-independent `BetaIdentityWorkflowTest` identity check. `TrackingUpgradeDeviceTest` evaluates its stage assumption before its `.debug` identity check. New `NetworkInactivityTest`, `SyncFreshnessMonitorTest`, ledger unit tests and settings workflow steps. | test sources |

No protocol message, encryption, reconciliation or conflict handling changed.

## Permission and local-first audit (§5)

Release (production) merged manifest:

| Permission | Kind | Origin | When used |
| --- | --- | --- | --- |
| INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE | normal, install-time | `syncRuntime` manifest | Only while synchronization is enabled (or for an explicit relay test) |
| POST_NOTIFICATIONS | runtime (API 33+) | app | Requested from reminder settings when the user turns on a reminder, not at startup |
| CAMERA | runtime | zxing-android-embedded 4.3.0 | Requested when the QR scanner opens |
| RECEIVE_BOOT_COMPLETED, SCHEDULE_EXACT_ALARM | normal / special | app | Reminder restore |
| DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION | signature, app-private | androidx.core | — |

The debug and GUI builds additionally declare CHANGE_WIFI_STATE, coarse and fine location (maxSdk 32) and NEARBY_WIFI_DEVICES (neverForLocation) from the securePreview manifest. These are requested only by the development TransportLabActivity, which the normal UI never opens. They are absent from release. No runtime permission is requested for unimplemented transports.

**Code inspection: what can run while synchronization is disabled.**
- At startup only the local pairing state is read (PT-0020).
- `configure()` cancels the recovery (14027) and immediate (14028) jobs and the foreground job.
- The IP listener and NSD exist only inside foreground passes.
- Relay `disable()` is a local preference.
- The runtime and relay constructors, the relay address field, Save address and opening Advanced perform no network work.
- There is no telemetry or update check.
- The only network path is the explicit "Test relay server".

**Observed (emulator API 36.1, GUI package, `NetworkInactivityTest` plus host sampling of `/proc/net/{tcp,tcp6,udp,udp6}` for the app UID every second):**

| Phase | App-UID traffic (TrafficStats tx/rx) | Sync jobs | Sockets |
| --- | --- | --- | --- |
| fresh install start, launch 5 s | 0 / 0 | none | none |
| synthetic tracking (session + stash allocation + feeding) | 0 / 0 | none | none |
| settings: custom relay saved, device name, default restored | 0 / 0 | none | none |
| background (`runtime.background()` = false) | 0 / 0 | none | none |
| enabled IP-only | 0 / 0 (no peer) | 14027 | one IP listener, TCP LISTEN |
| turned off, then 20 s quiet | 0 / 0 | none | listener gone (not seen after) |

The listener was the only socket ever owned by the UID. Its samples fall in the enabled window once corrected for the measured device clock offset (−16.5 s).

Relay traffic after turning off a remote-enabled pairing was not measured on a device. The disabled path is the same code (`configure()` cancels jobs; relay disable is local), and the emulator measurement above covers the IP-enabled case. No packet capture was done on the physical S21.

**Open coordination item:** none blocking. Backend behavior matched the requirement; no backend change requested.

## Verification

| Item | Kind | Result |
| --- | --- | --- |
| Unit tests (`testDebugUnitTest`, GUI identity) | automated | 620 passed, 0 failed |
| Lint (`lintDebug`) | automated | 0 errors, 33 warnings |
| Freshness ledger unit tests (9): idle agreement, restart, snapshot not download time, unapplied/missing changes, duplicates, out of order, future/zero time, clock moved back, pending changes | automated | pass; restoring old behavior fails 3 |
| `NetworkInactivityTest` | emulator API 36.1 | pass (table above) |
| `SyncSettingsWorkflowTest` (name autosave, Advanced before enable without automatic check, flush before invitation, pairing screens) | emulator | pass; screenshots in ignored `dev-builds/gui-work/screenshots/revision-emulator/` |
| Pairing with remote on, emulator inviter / S21 responder | physical S21 + emulator, hosted ARQS | Emulator reached Paired. The S21 test timed out at 180 s waiting for approval (PT-0021 pattern), then was later observed Paired and syncing. |
| Both devices active, 180 s | physical + emulator | "Synced" for 177/179 and 179/180 samples. `lastSynced` advanced 20 and 13 times, maximum age 19–21 s (idle pass interval). Spinner never shown; pending and custody 0. |
| Async: S21 stopped, emulator active 150 s then stopped; S21 opened 90 s later | physical + emulator, hosted ARQS | S21 restored its stored time at launch, then coverage advanced to the emulator's snapshot times (9:18 → 9:20 PM), not the download time. No spinner. |
| Test relay identities | hosted | deleted on both devices (`removeTestIdentity`), local relay preferences empty, GUI data cleared |
| Two physical devices | — | not run: the Tab S6 is owner-reserved. Full physical-to-physical pairing remains unverified. |

**Instrumented baseline (§6).** The 10 previously reported failures were compared against `df8166b` (primary main, `.debug`, same emulator).
- **9 fail identically there.** These are the units, typing and feeding classes, recorded as PT-0023, pre-existing.
- **The 10th** (`TrackingUpgradeDeviceTest.exerciseOpenedStore`) failed only on the GUI identity: its `.debug` check ran before its stage assumption. Now the test is skipped unless a stage is requested.
- PT-0021 evidence is preserved.

**Not covered.**
- Out-of-order and clock-skew cases were exercised only in unit tests.
- Freshness after new peer records arrive asynchronously was not separately observed on devices; it is covered by unit tests.

## Owner acceptance of 1.6.18-gui (recorded 2026-12-08)

After physical-device testing, the owner accepted 1.6.18-gui (code 45, SHA-256 `86222d4e…5fd703`, source `2b21c26`). Owner-verified behavior:

- Correct synchronization freshness presentation (PT-0024).
- Successful asynchronous ARQS synchronization.
- Accurate distinction between relay custody and peer acceptance.
- Automatic device-name persistence and propagation to the paired device.
- The Advanced settings organization.
- Disabling and re-enabling synchronization with the pairing retained.

The owner reported one remaining defect: the pill's activity indicator occasionally cycled without meaningful work (PT-0025, below).

This acceptance covers the behaviors listed. It is not defect-specific acceptance for PT-0020, which the owner did not separately report on.

**Still open (production qualification).** No measurement yet shows the absence of network traffic after disabling an established, ARQS-enabled pairing. The owner's disable and re-enable test establishes function only. The emulator measurement above covers a disabled installation and an IP-only enable/disable.

## Activity indicator correction (PT-0025)

**Cause.** `transferAt` holds the indicator on for 1.4 s. It was stamped whenever a peer **receipt** newly confirmed a delivery. Over ARQS, receipts arrive asynchronously in later mailbox polls, so a device that was doing nothing showed "Syncing" each time an acknowledgment came in. A record upload also showed activity when the operation was already confirmed and no packet was sent.

**Correction.** Code: `SecurePreview.kt`, `SecureRelay.kt`.
- Activity now marks only record movement this device performs:
  - an IP delivery it sends that the peer newly accepts;
  - a new operation it applies;
  - a record upload the relay newly accepts.
- Receipts and acknowledgments (IP or relay), duplicates, progress exchanges, polls and no-change reconciliation never set it.
- In-flight brackets surround only real record work: the IP send, checkpoint transfer, applying a new operation and the relay upload request itself.
- The 1.4 s hold is unchanged. No new delays were added.
- Freshness is recorded independently and is unaffected.

**Regression coverage.** `SyncActivityIndicatorTest` (JVM; two paired synthetic replicas, pinned real E2EE):
- A delivery and apply is activity.
- A duplicate delivery and no-change reconciliation are not activity, and freshness still advances.
- A late relay receipt is not activity.

Against the previous code, the late-receipt test fails. The relay upload change is covered by inspection only, because the test harness has no relay carrier.

**Verification.**
- `testDebugUnitTest` 623/623, `testReleaseUnitTest` 617/617.
- `lintDebug` 0 errors, 33 warnings.
- Instrumented sources compile.
- No device run and no APK, by owner instruction: validation is in the next integrated development build.
