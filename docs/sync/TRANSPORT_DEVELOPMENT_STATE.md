# Independent transport development — work state

Owner of this file: the independent transport agent. The primary agent's work-state records are not modified. Evidence lives in [ADDITIONAL_TRANSPORT_QUALIFICATION.md](ADDITIONAL_TRANSPORT_QUALIFICATION.md).

## Context
- Worktree `/home/obtuse/git-worktrees/pumping-transports`, branch `dev/independent-transports`, baseline `db75d62` (1.6.8-dev / code 35). `main` had no later commits at bootstrap. The primary agent's staged 1.6.9-dev work in its own checkout was not used.
- Coordination: `~/.local/state/pumping-tracker/coordination/` holds `TRANSPORT_INTERFACE_CONTRACT.md` (provisional), `PRIMARY_AGENT_HANDOFF.md` and `DEVICE_RESERVATIONS.md` (append-only). Lock: `~/.local/state/pumping-tracker/locks/android-hardware.lock`. The harness takes it with `flock` for every device session.
- Scope limits: synthetic only; no push, merge, publication or official version codes; no changes to the ARQS or E2EE repositories; the coordinator, outbox, receipts, engine and pairing are not redesigned.

## Cycle 2 objective (2026-12-01, owner direction)
Establish whether BLE-assisted synchronization is reliable, controllable and inexpensive enough to be the principal infrastructure-independent reachability mechanism. Highest priority: opening the app on one phone retrieves committed changes from a nearby sleeping phone (and delivers new changes to it), in both roles, with durable application-level completion. Owner decisions for this cycle: BLE L2CAP continues; Wi-Fi Direct deprioritised (preserved); the tablet-unlock session and Wi-Fi Aware are deferred; **no Google Nearby SDK this cycle**; RFCOMM/GATT only if justified; no throughput tuning without a workload problem. Explicit force-stop is an accepted limitation; Android 15's PendingIntent cancellation must not be circumvented. Sensitive data and secrets stay in credential-protected storage (no pre-first-unlock sync).

## Cycle 3 objective (2026-12-02, owner direction)
Primary objective unchanged: prompt, reliable sync when either caregiver opens the app, including a sleeping peer with Battery Saver on, without mandatory infrastructure or unnecessary battery use. Workstreams, in priority order:
1. **Bluetooth degradation root cause.** Audit socket ownership, accepted-socket cleanup, cancellation during blocking connects, EOF handling, race losers, scan and advertising registrations, threads and coroutines. Measure app file descriptors and Bluetooth state across endurance runs; check persistence after process death. Compare minimal sequential sockets, reversal, racing, link tuning, failed connections and full sessions. Lead (unconfirmed): issuetracker 585982489, accepted LE CoC sockets leak app-process fds (`acceptSocket` never closes the passed fd; `close()` is a no-op after EOF on newer releases). Bounded stress only. **No Bluetooth toggling as production recovery.** Keep the aggressive-redial batch as a documented regression case.
2. **Official background execution under Battery Saver.** Expedited JobScheduler jobs and WorkManager workers (with and without network constraints), a BLE PendingIntent that schedules bounded work, ordinary jobs, LAN-only networks without internet, an optional user-chosen exemption (measured benefit; never mandatory, no production prompts), temporary FGS only where officially permitted. Record scheduling latency, expedited status, network availability, quota and completion. Untrusted adverts must not exhaust quotas.
3. **Lightweight initialization.** Profile `SecurePreview.open` (Keystore, Room, crypto, DI, app start); overlap the radio with initialization; assess a minimal worker. Two levels: full engine sync, or protected ciphertext transfer plus durable staging. Audit the existing outbox for envelopes prepared at commit time. Findings only for the primary agent: no new crypto, no competing outbox, engine or scheduler.
4. **Self-contained qualification app** in the xport APK (no ADB, root or server): pairing, capabilities, endurance, both roles, sleeping-peer wake, Battery Saver, long idle, battery runs, persistent results, cancellation, export, copyable summaries. Logic is shared with the lab harness. Unsupported features degrade gracefully.
5. **Mandatory autonomous validation before owner testing:** build at an exact commit, install, and drive the real UI with UI automation, covering setup, pairing, run, progress, failure, process death, cancel, persistence, export, ADB retrieval, light/dark, denied permissions and unsupported capabilities. Then deliver the path, checksum, commit, install steps, what was tested and the limitations.
6. RFCOMM/GATT probes are allowed only as comparative diagnostics if L2CAP shows a persistent platform failure. Android 8 compatibility is kept, with capability gating.

## Cycle 4 objective (2026-12-06, owner direction): owner testing blocker
The owner installed the qualification APK and reached only the low-level Bluetooth Lab. Diagnosis: the `ca164cb` APK
had five launcher icons ("Pumping Dev" for the main app, the same name as the real development app, plus Synthetic
Sync, Transport Lab, Pumping Qualification and Pumping Bluetooth Lab), and Profile did not link the transport
tools. Requirements:
- the app is named **Pumping Transport** (app ID unchanged) with exactly one launcher, which opens the normal app;
- every tool is reached through Profile -> Development tools, with a visible return button and Android Back;
- each test has self-explanatory instructions, plus automatic role reversal and repetition;
- owner APKs are `dev-builds/Transport-NNN.apk` plus a byte-identical `dev-builds/Transport-Latest.apk`;
- the build number is visible in the app and exports, with a build history in `docs/sync/TRANSPORT_BUILD_HISTORY.md`;
- validation must start from the launcher icon on both lab phones before anything is staged;
- the app stays hardware-independent with a minimum of Android 8;
- no owner testing is requested until the build is ready.

Status:
- Implemented in `76b4379`. Candidate T001 is `dev-builds/transport-work/candidates/T001-candidate-76b437925454.apk`
  (SHA-256 ab5fd6d0…).
- The default build passes unit tests, lint and the release compile (`default-verify-t001.log`).
- Validated candidate: `faa8574` (`T001-candidate-faa857437adb.apk`, SHA-256 9cc692e2…). It adds the lab-only
  keyguard provider. UI run `1fd1cd3c` passed every step except the tablet identity step, where the failure was in
  the driver's scrolling (fixed in `9347f2d`) and the app showed the tools list correctly. Results are in
  BLE_ASSISTED_SYNC_QUALIFICATION §8.
- **Transport-001 staged (2026-12-06 17:20):** identity re-run `0f958241` passed (tablet: all but the Settings label,
  which opens behind its PIN keyguard). `dev-builds/Transport-001.apk` = `Transport-Latest.apk` = the `faa8574`
  candidate (SHA-256 9cc692e2…). Owner instructions: coordination `OWNER_TESTING_PLAN.transport.md` §2–3.
- Transport-002 work (after `faa8574`; does not affect the pinned Transport-001 APK): `e4f7ecc` keeps each failed
  endurance connection's exception class, connect time and link-release outcome in the result and export. In run
  `1fd1cd3c` every failure was a client connect that never reached the host (host: 0 failed sessions), 18–19/20 in
  both directions. The cycle-3 `trials.jsonl` has no failures from real (non-wrong-PSM) runs to compare against.
- Primary posted qualification complete at 17:11; transport used the lock 17:12–17:20 and released it.
- Shared files touched (minimal, mirroring primary's own launcher correction on `main`): the debug and securePreview
  manifests (launcher filters removed), `ProfileScreen` (tool list), and one `DevToolBar` line each in
  `SecurePreviewActivity` and `TransportLabActivity`.

## Cycle 5 objective (2026-12-06 overnight, owner direction): reliability, background execution, secure init
Codex owns production sync for 1.6.13-dev (engine, coordinator, outbox, scheduling, LAN, ARQS, integration) and has
hardware priority: transport acquires the lock only after Codex posts an explicit handoff in the coordination
records. Transport-001 stays unchanged. Transport-002 is staged only after owner-workflow validation on both phones.
Also required:
- separate connection reliability from completed-sync reliability, with no aggressive retries and no Bluetooth
  toggling as recovery;
- expedited jobs, quota, Doze, Battery Saver and lifecycle, using supported mechanisms only (no permanent
  foreground service, persistent wake lock or required battery-optimization exemption);
- profile secure init and recommend integration changes to Codex, without building a competing outbox or engine;
- never commit `SYNCHRONIZATION_GOALS_AND_RATIONALE.md`, and never stage whole doc directories.

Host-only progress (hardware held by Codex from 22:33):
- `e4f7ecc`, `2ee1971`: endurance records each failed first attempt (exception, connect time, gap, release
  outcome, adapter state). It then rescans: host still visible? Same address and PSM (booleans only)? It retries
  once with the fresh scan. Results show first-try and completed-with-one-retry; PASS needs all 20 completed.
  - Hypothesis (AOSP `btm_ble_multi_adv.cc`, Android 12): a connectable set is re-enabled with its old address
    after a connection, but RPA rotation disables it briefly and assigns a new one. The old client dialled one
    scanned address 20 times.
- `158e03c`: the wake job bounds. The busy flag expires (budget + 30 s) if a scheduled job never runs. A job that
  starts more than 25 s after the wake records STARTED_LATE (measured expedited starts: 150–171 ms).
  Quota-less expedited runs are labelled `(no-quota)`.
- `7c256a1`: WakeGate quota protection.
  - Simulated forged flood: about 145 failing sessions a day pass the backoff, about 48 min, more than any
    bucket's daily expedited quota.
  - After 10 failed sessions in 24 h, and until a success, sessions run in the broadcast window. Unit-tested.
- `1999a1d`: secure-init analysis.
  - Existing trials: the woken S21's open has a median of 8.3 s (6.1–11.1). It grows by about 1 s per session
    within a batch and resets per fresh slot. The woken tablet takes 1.8 s; either phone as initiator, 1.5 s.
  - `E2ee.load` is constant-cost; `adoptDataset` runs a full reconcile on every open.
  - Host scaling: 15 ms at 10 groups, 42 ms at 400.
  - `OpenProfiler` now times adopt cold and warm in one process, with the group count and database size.
- `711ad7e`: tools. `bt_endurance.py --recover` and the `s21host-eof-release` variant; `wake_lifecycle.py --exec`
  (default job-auto) and a `quota` probe.
- Coordination: `TRANSPORT_INTEGRATION_NOTES.md` (secure-open cost, quota, connection vs sync reliability).
- Candidate T002: `dev-builds/transport-work/candidates/T002-candidate-7c256a1405cc.apk` (SHA-256 8b393654…),
  with its test APK `T002-androidTest-7c256a1405cc.apk`. Not yet installed or validated.

Hardware results (Codex handed off at 22:57; details in BLE_ASSISTED_SYNC_QUALIFICATION §9):
- Endurance: 157/160 first try and 160/160 with one retry. Failures were fast and the address was unchanged, so
  address rotation is ruled out. The S21 stack log shows 0x3E/0x22 link-layer reasons.
- Secure open on the S21: cold `AndroidE2ee.load` takes 5.4 s of CPU (Tink, debuggable, not AOT-compiled) and
  0.15 s warm. The reconcile hypothesis is withdrawn.
- Lifecycle: tablet 25/25 and S21 26/27 (one missed wake). Bluetooth off/on dropped the scan on API 32, fixed in
  `5049e7a` (hourly maintenance job and on app open).
- **Transport-002 staged** (`6ff8a6d`). Candidate `5049e7a`, SHA-256 ddd24cfc…, owner-workflow run `e6669779` all
  steps PASS except the tablet's Settings label (PIN keyguard, as in Transport-001). `Transport-001.apk` unchanged.
- Natural long idle (00:36–04:38): the S21 reached deep `IDLE` on its own. After 2 h and after 4 h it was woken
  and synced over L2CAP and LAN, 4/4. The lock was released at 04:38 and the devices' settings restored.
- Cycle 5 is complete. Next steps are the owner-assisted experiments in OWNER_TESTING_PLAN.transport.md §9.
- Transport-variant lint fails on existing `AndroidWifiAware.kt:87` (MissingPermission). It predates this cycle.
  The default variant is the lint gate.

Hardware plan (as executed):
1. Install the T002 candidate and test APK on both phones (xport only).
2. Endurance: `bt_endurance.py run --variant tabhost-eof-release --variant s21host-eof-release --cycles 20
   --recover` (x2). Look for failure cycle positions, sameAddress and connectMs (timeout ~10 s vs fast refusal).
   If inconclusive, repeat with `--gap-ms 5000` (ACL teardown hypothesis).
3. Secure init: `wake_lifecycle.py baseline --profile-open` a few times on S21 as responder (cold vs warm adopt).
4. Lifecycle (never run so far): `wake_lifecycle.py baseline restart forcestop permission bluetooth saver doze bucket
   flood quota` with the tablet as responder, then the S21. The Bluetooth test toggles Bluetooth on the lab
   responder only, as a test step, never as a recovery mechanism.
5. Owner-workflow validation of the exact T002 APK: `qual_ui.py all --build 002` (about 35 min). Stage it only
   if it passes.

## Decisions
1. **Isolated experiment identity.** `-PpumpingTransportExperiment=<tag>` sets `applicationIdSuffix .debug.xport` and versionName `<base>-dev+xport.<tag>`, keeps versionCode 35, and skips official staging. It requires `-PpumpingSecurePreviewRepository`. *Why:* the primary agent's 1.6.9-dev/code 36 and its synthetic state are installed on the shared devices and must not be overwritten. No competing official code is allocated.
2. **Experiment sources** are in `app/src/transportExperiment/` (code plus a manifest overlay through `variant.sources.manifests.addStaticManifestFile`), `transportExperimentAndroidTest/` and `transportExperimentTest/`. *Why:* the secure-preview manifest is already the debug manifest, so an overlay avoids touching it.
3. **Bluetooth reuses `OpaqueFrame`** over a `BluetoothSocket` session with sequential request/reply exchanges. It is not mislabelled as an existing `RouteKind`; the enum extension is proposed in the contract.
4. **Insecure (unbonded) L2CAP**, with authentication by E2EE `probe` only. *Why:* it avoids system pairing prompts and bonds on personal devices, and identity stays in the E2EE layer.
5. **Rendezvous advertises a protocol UUID plus PSM plus a per-session random token**, with no persistent identifier. A wake beacon is PSM 0 and is never connectable.
6. **Wi-Fi Direct investigation stopped at its bound**; BLE is prioritised (see the qualification document).
7. **Connect-back bidirectional session (cycle 2).** The opener advertises a version-2 sync request (service data in the primary packet: `[2][flags][PSM][token]`) and listens. The woken peer connects back and drives one session: probe, push its pending groups, then pull the opener's groups until empty. *Why:* the engine is push-only. A woken peer can always dial out, and one connection then carries both directions with no second discovery. The pull runs the opener's unmodified `SecurePreview.send` over a reverse route, so the outbox, receipts and duplicate handling are unchanged (`session/SyncSession.kt`).
8. **Request in the primary advertising packet, not the scan response.** *Why:* on the S21, hardware-filtered `FIRST_MATCH` deliveries carried no scan response (1 observed failure). 29 of 31 bytes are used.
9. **`WakeGate` before any database, key or radio work:** disabled → reject; token dedupe for 10 min; 5 s coalescing after success; exponential failure backoff from 15 s to 10 min; at most 30 sessions per hour. State lives in a small file so it survives process death. *Why:* any advertiser can match the filter.
10. **Responder retries L2CAP up to 3 times within its 20 s budget** (1 observed single-attempt `DISCONNECTED`).
12. **Role reversal (race) for the L2CAP link.** The woken peer also listens and advertises a version-3 offer `[3][0][PSM][request token]`; the opener (hardware-filtered on its own token) dials it. The first link to connect carries the unchanged session. *Why:* S21→Tab LE connections time out in the controller (`on_create_connection_timeout`; 0/3 foreground, 0/5 foreground session client) while Tab→S21 works, so "the woken peer always dials" depends on one direction of one pair. Offers never match the v2 wake filter, so they cannot wake anyone (`bt/ReverseLink.kt`).
13. **Responder budget is configurable (default 20 s, cap 50 s)** under the 60 s background-broadcast ANR bound. *Why:* the sleeping S21 needs 6.5–9.4 s just to open its slot (Keystore + Room at background cpuset), so a 20 s budget expired with a connected link in every orientation-B trial.
11. **Wake hint does not choose the payload transport:** flags offer L2CAP and/or LAN. The responder uses its stored pairing route for LAN and falls back to L2CAP.

## Completed (commits)
- `d99c199`: experiment identity, BLE L2CAP transport, rendezvous, link tuner, Bluetooth Lab, fixtures (raw, E2EE, envelope sizes, P2P probes), Wi-Fi Direct diagnostics, lock-holding harness.
- `1a30322`: BLE PendingIntent wake and wake-then-sync, harness commands for wake/wakesync/p2p with restored device-state changes, summary script.
- `b0eb569`: logic unit tests and these docs. The next commit adds the Wi-Fi Aware adapter and fixture, and updates the docs.

## Verification performed
- Default configuration (no experiment properties), after the `AndroidWifiDirect` change: 558 debug unit tests passed, 0 failed; `lintDebug` 0 errors / 14 warnings (`dev-builds/transport-work/default-verify.log`).
- Experiment configuration: 7/7 Bluetooth logic unit tests pass. Debug and androidTest APKs package.
- Physical: see the qualification document. Every device session is listed in `DEVICE_RESERVATIONS.md`.

## Device-state changes (all restored)
The temporary changes were Wi-Fi disable (coexistence), `stay_on_while_plugged_in` on the tablet, and `deviceidle force-idle` on the tablet; each was restored and verified. The xport package and its test package remain installed on both phones with runtime Bluetooth/Nearby permissions granted. Its BLE wake scan is unregistered at the end of every trial. No bonds were created, no device names changed, and no official package was touched.

## Known defects and limits
- **Orientation B (Tab opens, S21 sleeping) failed in the first matrix**: pull 2/5, every other config 0/3–0/5, foreground L2CAP 0/5, foreground LAN 5/5. Causes: (a) S21-central → Tab-peripheral LE connection establishment fails; (b) the owner keeps **Battery Saver on (sticky) on the S21**, which firewalls background network access (`blocked=BATTERY_SAVER` for the xport uid) and kills LAN-after-wake; (c) slow S21 background open vs the 20 s budget. Being re-measured with role reversal, a valid saver A/B and a 45 s budget.
- **Unbounded reverse dialing wedged the S21 Bluetooth stack (fixed, 21:52).** The opener dialled the offer once per scan hit (about 1/s, 30–60 failures per trial). After batch 20:48 every L2CAP connect *to* the S21 was refused in about 1.3 s, including the foreground Tab→S21 control (0/3 at 21:48, 2/3 at 20:14). Cycling the S21's Bluetooth restored it (3/3, run 411c20af). **The whole 20:48 batch (runs 2fa78c11, 127cadbf, 40c30458, bff22a16, e159189a, 84846683, including A race 0/5) is confounded and excluded**, except LAN rows, which do not depend on L2CAP: B LAN saver-off 5/5 (10a2e7bb, median 18.1 s) and B LAN saver-on 0/3 (4c32e4ed, `IllegalStateException`, network blocked by Battery Saver). The fixes are 4 reverse dials per opportunity with 1/2/4 s backoff and recorded failure reasons, and the forward dial retrying inside the race (previously a failed forward dial left the race waiting only on the reverse offer). Re-test `batch_reverse3.sh` (21:55–22:30): A race 5/5 (72808fbf, median 12.0 s; reverse 3, forward 2), so the regression is fixed. B race saver-off, B race saver-on and B reverse-only are all 0/5: Tab→S21 dials are refused in 0.4–1.3 s and S21→Tab dials time out. Health checks degraded 2/2→1/2→0/2→1/2→0/2 and recovered to 2/3 after a second S21 Bluetooth cycle (956d2fb1). Owner settings verified restored (low_power=1, stay_on=7).
- On the S21 (One UI 6, API 34) `cmd power set-mode` does not change Battery Saver; `settings put global low_power` does. All toggles are restored and logged.
- BLE goodput is about 26 KiB/s (30 KiB/s with Wi-Fi off); there is no BLE data path below API 29.
- S21 cold background `SecurePreview.open` takes 6.5–9.4 s (tablet 1.4–2.3 s); this was the cycle-1 "6 s" delay.
- The Tab S6 Wi-Fi Direct `ERROR` is unresolved. Testing it unlocked needs the owner.
- The Wi-Fi Aware data path is unmeasured (blocked; see Blockers). Bluetooth Lab light/dark was verified on the emulator; the light status-bar icons have low contrast (inherited from the shared theme).
- All evidence is USB-powered; there is no battery or reboot qualification.

## Abandoned approaches
- `cmd power set-mode` for Battery Saver A/B on the S21 (ignored by One UI); the first A/B run (bd459260, be8198f6) was therefore not a saver-off condition and is excluded.
- Wi-Fi Direct on-demand-enable wait/retry as a fix: disproved (the retry also fails while the state reads enabled). The code is kept for diagnostics only.
- Screen-on as the Wi-Fi Direct fix: disproved (12/12 tablet failures across screen states).
- A uid-level location AppOps override as a stand-in for a foreground Aware app: ineffective, so it was removed. A show-when-locked activity: kept for unlocked devices, but it cannot pass a secure keyguard.

## Blockers (owner action)
- **An unlocked Tab S6 for a supervised session.** It is needed for Wi-Fi Aware (API 32 location is while-in-use, and the secure keyguard blocks a foreground stand-in) and for the last Wi-Fi Direct variable.
- **Google Nearby:** approve fetching and adding `play-services-nearby` under the proposed isolated source set, or keep it excluded.

## Next steps
0. Cycle 3 progress (2026-12-02):
   - **WS1 done (findings in BLE_ASSISTED_SYNC_QUALIFICATION §5).** The fd leak lead was not reproduced on either device. The root cause found is stuck LE ACL links that outlive their L2CAP channels and process death. Mitigation: `LeLinkRelease`, a GATT attach and disconnect by the dialler, now also covering cancelled race losers. With it, the sleeping S21 passes 5/5 over Bluetooth, including with Battery Saver on.
   - **WS2 measured (BLE_ASSISTED_SYNC_QUALIFICATION §6).** Under the owner's Battery Saver, LAN after wake gives broadcast 0/3, expedited job with network 4/5, expedited "local" request 3/3, regular job 0/3; L2CAP in an expedited job without a network constraint is 5/5. Open items: a LAN without internet, quota exhaustion, rare/restricted buckets, deep Doze.
   - **WS3 pending.** `OpenProfiler` is built (wake config `profileOpen`) but not yet run.
   - **WS4/5 done.** Qualification APK `ca164cb`, archived at `dev-builds/transport-work/artifacts/pumping-xport-qualification-ca164cb.apk` (SHA-256 705fdc2e…). Trust-on-first-use pairing is owner-approved for this APK only. UI validation passed every workflow (`qual_ui.py`; runs 6af75ed7, 33cd3cfb, a787006c, plus a final clean pass). Bugs it found and fixed: the running state stuck after cancel, the endurance host's PASS with 0 connections served, timeouts recorded as user cancels, the progress card off-screen, and the wake button enabled while unpaired.
   - **Stagger:** the woken peer's forward dial waits 3 s (`forwardDelayMs`). Reason: a cancelled race loser created stuck links in 2 of 10 sessions.
   - **Coordination:** `~/.local/state/pumping-tracker/coordination/OWNER_TESTING_PLAN.transport.md` (sessions T1–T4 and the integration-readiness view).
1. Primary-agent review of the contract and the BLE integration requirements (`RouteKind.BLUETOOTH`, coordinator use of `BluetoothRoute`).
2. After the owner unlocks the tablet: Aware data-path throughput and E2EE delivery (fixture `aware` with `aware-foreground=true`), then the Wi-Fi Direct unlocked retest.
3. Longer BLE soak, distance and obstruction trials, and battery-powered wake trials with the owner.
4. Nearby implementation only after approval.
