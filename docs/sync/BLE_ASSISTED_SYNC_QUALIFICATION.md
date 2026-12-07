# BLE-assisted synchronization qualification (cycle 2)

Companion to [ADDITIONAL_TRANSPORT_QUALIFICATION.md](ADDITIONAL_TRANSPORT_QUALIFICATION.md). Question under test: is BLE-assisted synchronization reliable, controllable and inexpensive enough to be Pumping Tracker's principal infrastructure-independent reachability mechanism? Everything is synthetic, uses the isolated `.xport` experiment identity, and is recorded in `dev-builds/transport-work/trials.jsonl` (local, ignored). Summaries come from `tools/experiments/opensync_summary.py`.

**Power caveat for every result in this document:** unless a row says otherwise, both phones were on USB power (the S21 charging; the tablet USB-powered and "not charging" at about 84 %). `dumpsys battery unplug` is used only as a lifecycle simulation that lets Doze advance. It is not an energy measurement.

## 1. What the cycle-1 wake trials did and did not establish

The cycle-1 numbers came from `tools/experiments/bt_transport_trials.py` (`wake`, `wakesync`). The source of those harnesses and the recorded conditions were re-examined:

| Aspect | Cycle-1 method | Consequence |
|---|---|---|
| Sender | Instrumentation fixture (`wake-send`), not an app launch | Did not measure "the user opens the app" |
| Direction | Push only: the sender's records were delivered to the woken receiver | **Retrieval from a sleeping peer was not tested** |
| Receiver orientation | Tablet 6 runs, S21 3 runs | — |
| S21 receiver state | `mWakefulness=Awake`: the owner's setting `stay_on_while_plugged_in=7` with no lock credential, so the screen was on and unlocked | The S21 was **not sleeping**; its 3 "process-dead" runs were screen-on |
| Tablet receiver state | Screen off, secure keyguard, USB-powered; `deviceidle` ACTIVE because it counts as charging | Never in natural Doze. The forced-idle rows were `deviceidle force-idle` (a simulation) |
| "Process dead" | Killed at the end of the preparing instrumentation; `pidof` empty. The package `stopped` flag stays `false` (verified now) | Equivalent to an ordinary kill, not to LMK reclamation after a long idle |
| "Force-stop" rows | Genuine `am force-stop` 2 s after registration, with no ADB start command before the wake | Genuine force-stop, but the stopped flag was not inspected at the time. Re-examined in §6 |
| ADB during the exchange | None on the receiver between registration and the post-trial read | Valid |
| Receiver work | `goAsync()` broadcast window: L2CAP listener and advertiser, then the sender connects | The receiver had to advertise and the sender had to scan again, which added a second discovery phase |
| Unexplained S21 slowness | "Wake → serving ≈ 6 s", cause unknown | Now attributed to the cold `SecurePreview.open` on the S21 (see §4) |

Conclusion: cycle 1 established delivery to a screen-off, locked, process-dead, USB-powered tablet. It did not establish the principal scenario, which needs retrieval, app-open initiation, a genuinely sleeping S21, natural Doze and durable completion on both sides.

## 2. Cycle-2 design (experiment source set only)

```
Opener (user opens app)                        Sleeping peer (process dead, screen off)
 ├─ L2CAP listener (+ LAN listener if offered)
 ├─ advertise v2 request ≤ 30 s ───────────────▶ OS-held filtered scan (FIRST_MATCH, low power)
 │    [2][flags][PSM][4-byte random token]        └─ PendingIntent → BleWakeReceiver (cold process start)
 │                                                    ├─ WakeGate: enabled? new token? cooldown? budget?
 │                                                    ├─ goAsync(): ≤ 20 s total
 │                                                    ├─ open isolated synthetic slot (Room + Keystore)
 │◀──────────────── connect back (L2CAP to the advertiser's device/PSM, or LAN via stored pairing route)
 │◀── DELIVER probe ─────────▶ E2EE connect challenge (authenticates the opener)
 │◀── DELIVER group … ───────▶ peer's pending groups → applied durably here → E2EE receipts
 │◀── PULL / RECEIPT … ──────▶ opener's pending groups → applied durably there → receipts confirmed here
 │◀── PULL → EMPTY            session complete on both sides
 └─ stop advertising and listeners                └─ finish(); the process becomes cached (no service, no wakelock)
```

- `session/SyncSession.kt`: the `[op][payload]` frame (DELIVER, PULL, RECEIPT) carries E2EE envelopes only. The opener's PULL answers come from its **unmodified** `SecurePreview.send` running over a reverse `OpaqueRoute`, so the stored ciphertext, receipt verification, `preview_confirmed` bookkeeping and duplicate handling are the engine's own.
- **Completion criterion:** the opener records completion only when the peer's PULL finds nothing left. By then every peer push has been applied and receipted, and every opener group has a verified receipt, which the peer sends only after it has applied the group. After each trial the harness independently checks both phones (`secure-verify`: equal synthetic counts and `pending=0` on both).
- `session/OpenSync.kt`: `OpenSyncActivity` stands in for opening the app. It is explicit-launch only and requires `DUMP`, so only the shell can start it. It starts listeners and the advertisement before opening its database, and it stops everything at completion or after 30 s.
- `bt/BleWake.kt`: registration, disable (flag first, then `stopScan` plus `PendingIntent.cancel()`), the receiver, the connect-back session, and `BleWakeRestoreReceiver` (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`).
- `bt/WakeGate.kt`: admission control (unit-tested, 9 tests).

## 3. Background execution mechanism (audit)

Chain on the sleeping peer: the Bluetooth stack matches the offloaded filter and sends the app's mutable, explicit `PendingIntent`. ActivityManager starts the app process (cold start: about 1.5 s from process start to `onReceive` on both phones) and runs `BleWakeReceiver.onReceive` on the main thread. The receiver reads small config and gate files, then calls `goAsync()`. A coroutine on `Dispatchers.IO` opens the Room database and the Keystore-wrapped E2EE identity of the isolated slot, connects out, runs the session, writes the gate state and calls `finish()`. The process is then an ordinary cached process.

| Dependency asked about | Present in the experiment? | Evidence |
|---|---|---|
| An already active application process | **No** | `pidof` was empty before every trigger; the log shows `sinceProcessStartMs≈1.5 s` at `onReceive` |
| A visible activity | **No** on the sleeping side | No activity is launched; the tablet stays keyguard-locked and screen-off |
| Instrumentation | **No** during the exchange | Instrumentation is used only for setup (pairing, enable, seeding) before the idle period and for verification after it, and the process is dead before each trigger |
| Foreground services | **No** | The merged manifest has no `FOREGROUND_SERVICE` permission and no service of ours |
| Wake locks | **No app wake lock** | The merged manifest has no `WAKE_LOCK` permission, so the app cannot hold one. The platform keeps the broadcast in flight while `goAsync()` is pending; no app wake lock was seen after a session (`responderAfter.appWakeLocks=0`) |
| WorkManager / JobScheduler | **No** | Not used on either side |
| ADB commands during the exchange | **No** on the sleeping side | The harness reads the sleeping phone only before the trigger (`pidof`, `dumpsys` power, deviceidle and package state) and after completion. On the opener, `am start` simulates the user's tap, and the opener's result file is polled with `run-as cat` |
| Battery-optimisation exemptions | **No** | Not on the deviceidle allowlist; not requested. Standby buckets are recorded per trial |
| An unlocked screen | **No** | Tablet: secure keyguard throughout. S21 as sleeping peer: screen off (owner's `stay_on` temporarily 0, then restored) |
| Credential-protected storage | **Yes, by design** | The slot and keys live in CE storage, so nothing can run before the first unlock after a reboot (accepted) |
| Execution bound | `goAsync()` | A background broadcast must finish within 60 s or it is treated as an ANR. The session budget is 20 s; observed responder work was about 5–12 s |

## 4. Sleeping-peer results

Interval: `am start` of the opener's sync activity (the stand-in for the user opening the app) → the opener records durable completion (the peer's PULL found nothing left). Every pass is also independently verified on both phones afterwards (equal synthetic counts, `pending=0` on both). Nearest-rank statistics. Idle period before each trigger 20 s with the peer's process dead and its screen off.

### 4.1 Orientation A — S21 opens, tablet sleeping (keyguard-locked, process dead)

| Configuration | Durable pass | Median | p90 / max |
|---|---|---|---|
| Pull (peer has 5 new records) | 5/5 | 9.0 s | 10.6 s |
| Push (opener has 5 new records) | 5/5 | 9.1 s | 15.5 s |
| Both directions | 5/5 | 15.4 s | 22.3 s |
| No change | 5/5 | 7.6 s | 11.6 s |
| Interrupted after pull, then retried | 3/3 | 6.9 s | 7.2 s |
| Interrupted during push, then retried | 3/3 | 6.6 s | — |
| BLE wake + LAN payload | 5/5 | 14.5 s | 18.7 s |
| Foreground L2CAP (both awake) | 5/5 | 12.4 s | 16.5 s |
| Foreground LAN (both awake) | 5/5 | 11.0 s | 15.4 s |

Parts (medians): trigger → peer process woken 3–4.4 s; peer slot open 1.4–2.3 s; peer CPU 3.7–9.2 s. After every trial the peer was back at procState 19 (cached empty) with no app wake lock.

### 4.2 Orientation B — tablet opens, S21 sleeping

| Configuration (run) | Durable pass | Notes |
|---|---|---|
| BLE wake + LAN, Battery Saver off (10a2e7bb) | **5/5** | median 18.1 s, p90 36.3 s; peer open 8.3 s median |
| BLE wake + LAN, owner's Battery Saver on (4c32e4ed) | 0/3 | background network blocked (`blocked=BATTERY_SAVER`) |
| BLE wake + L2CAP race, saver off, 45 s budget (f0aae947) | 0/5 | Tab→S21 reverse dials refused in 0.4–1.3 s; S21→Tab forward dials TIMEOUT |
| BLE wake + L2CAP race, saver on, 45 s budget (2b71c32d) | 0/5 | same failure pattern |
| BLE wake + L2CAP reverse only, saver off (b64b115b) | 0/5 | same |
| Foreground LAN (first matrix) | 5/5 | |
| Foreground L2CAP (first matrix) | 0/5 | connect TIMEOUT |

With the S21 asleep, no L2CAP link could be established in either direction on this pair. The wake itself works, but trigger → wake was slow and variable on the sleeping S21 (median 5–36 s across runs), and some triggers produced no session within the opener's window.

### 4.3 Stack degradation and the role-reversal fix

The first role-reversal implementation dialled the offer once per scan hit (about 1/s, 30–60 failures per trial). After that batch every L2CAP connection *to* the S21 was refused, including the foreground control, until the S21's Bluetooth was cycled; that batch (20:48) is excluded. The dials are now bounded (4 per opportunity, 1/2/4 s backoff), and the woken peer's forward dial retries inside the race. With that fix orientation A passes again (72808fbf: **5/5**, median 12.0 s, p90 23.7 s; 3 sessions on the reverse link, 2 forward). A foreground health check (Tab dials S21, 2 trials) run between configurations still degraded over the orientation-B runs (2/2 → 1/2 → 0/2 → 1/2 → 0/2) and recovered to 2/3 after a Bluetooth cycle. Its baseline is about 2/3. **The S21's LE peripheral role is unreliable on this pair, and it degrades further after sleeping-S21 sessions; production must not depend on any one LE connection direction, and needs a non-BLE payload path (LAN) whenever one exists.**


## 5. Bluetooth connection degradation: investigation (cycle 3)

### 5.1 Symptom
Connection reliability to the S21 fell during long batches (foreground health check 2/2 → 0/2) and recovered only after a Bluetooth restart. The degradation persisted after the app's processes had exited.

### 5.2 Lead examined: issuetracker 585982489
Public report: accepted LE CoC sockets leak **app-process** file descriptors. On every release `acceptSocket()` never closes the descriptor it receives; since Gerrit 3443999 (b/386834325, Android 16 branches), `close()` is also a no-op once `read()` has returned end of stream. The reporter observed +1 descriptor per connection (Pixel, Android 14) and +2 per connection (Samsung, Android 16, read-to-EOF). Status and fix are not visible in the public data.

Applicability, measured with `tools/experiments/bt_endurance.py` (bare `BluetoothServerSocket`, sequential cycles, descriptor counts from `/proc/self/fd` after every connection):

| Host (accepting side) | Close policy | Cycles | Host app descriptors (start → end) | Socket descriptors |
|---|---|---|---|---|
| S21, API 34 | read to EOF, then close (our transport) | 10/10 | 93 → 92 | 8 → 8 |
| S21, API 34 | close right after reply | 10/10 | 93 → 92 | 8 → 8 |
| Tab S6, API 32 | read to EOF, then close | 10/10 | 83 → 82 | 8 → 8 |
| Tab S6, API 32 (with GATT release) | read to EOF, then close | 5/5 | 83 → 82 | 8 → 8 |

**Not reproduced on either test device.** A descriptor leak would also be released when the process exits, so it could not explain degradation that outlives the process. The lead stays relevant for Android 16 devices, where an application-level end-of-stream marker (close before `read()` returns −1) is the reporter's workaround. Our session protocol already knows when a session is complete, so the accepting side can close first.

### 5.3 Finding: LE links that outlive their L2CAP channels
Stack state was read from `dumpsys bluetooth_manager` as counts only. On the S21 these are the open LE ACL entries (GD shim table) and its ACL history. On the tablet they are LE links with a CONNECTED event and no matching DISCONNECTED event in its Bluetooth event log.

- **Batch of 2026-12-01 21:55–22:30:** six LE links were created at 21:56, 21:57 (two), 22:00, 22:08 and 22:19. Each stayed up 10–34 minutes, until the S21's Bluetooth restart tore all six down together. Normal links in the same log lasted 4–5 s and were closed by the S21's L2CAP idle timeout ("All channels closed").
- **One link created at 22:31:29**, right after a plain foreground health check, was still up about 12 hours later.
- **Endurance variants**, 10 cycles each, starting from one stuck link:

| Variant | Connections | Stuck links added (after both processes exited + 30 s) |
|---|---|---|
| Tab dials S21, S21 reads to EOF | 10/10 | 0 |
| Tab dials S21, S21 closes early | 10/10 | 0 |
| Tab dials a PSM nobody listens on (refused) | 0/10 (refused in 87–335 ms) | **+1** (the first refused dial's link never disconnected; later dials reused it) |
| S21 dials Tab | 10/10 (connect 97–371 ms) | **+1** (one link reused by all cycles, never released) |

The run stopped at its bound of three accumulated links. The S21's stuck links sat in `LST_CONNECTED` with no channels; its idle-timeout disconnect counter rose only for the links that did close.

- **Ruled out:** app descriptors (flat); app scans, advertisers and GATT clients (none left registered by the package after runs); bonding or identity-address background connections (the phones hold no bond or identity record of each other).
- **Not identified without root or HCI snoop:** which stack component keeps the link. An HCI snoop log would capture the owner's other devices' traffic, so it was not enabled.

**Interpretation:**
1. Stuck links survive process death and accumulate.
2. Each stuck link occupies a controller connection slot.
3. New connections to or from the affected phone are then refused or time out.

This explains the progressive degradation and why only a Bluetooth restart cleared it. It also explains the earlier "S21-central → Tab times out" observation: with no stuck links, that direction connected 10/10 in 97–371 ms. The aggressive-redial batch (2026-12-01 20:48, 30–60 refused dials per trial) is kept as the documented regression case. Refused dials are exactly the pattern that creates stuck links.

### 5.4 Mitigation: release the dialled link through GATT (public API)
After the session, or after a quickly refused dial, the dialling side attaches a GATT client to the same peer (`connectGatt(autoConnect=false)`) and disconnects it. With no other user of the link, the stack then drops it. Measured:
- refused-dial variant: 0 stuck links added (5 cycles; one extra link right after, gone within 30 s);
- S21-dials-Tab variant: 0 stuck links added (5 cycles).

Each release took 25–90 ms. It runs only where a link is known to have existed: after a connected socket, or a refusal within 2.5 s. After a timed-out attempt there may be no link, and `connectGatt` would try to create one. It is scoped to the session peer's one-off random address. It is implemented in `bt/LeLinkRelease.kt` and used by `BluetoothRoute.close()` and by the opener's reverse dials. Bluetooth is never toggled as recovery.

### 5.5 Full sleeping-peer sessions with link release (2026-12-02, from 0 stuck links)

| Run | Configuration | Durable pass | Trigger → complete (median / p90) | Stuck links after |
|---|---|---|---|---|
| a64eca4f | B (Tab opens, **S21 asleep**), race, Battery Saver off | **5/5** | 15.5 s / 17.2 s | 0 |
| cca318ef | B, race, **owner's Battery Saver on** | **5/5** | 14.9 s / 17.3 s | 0 |
| 2ee7772c | A (S21 opens, tablet asleep), race | **5/5** | 15.3 s / 19.6 s | **1** (see below) |
| ce8fce2a | B, race, **no release** (control, run last) | 5/5 | 15.4 s / 17.6 s | 0 new |

- **The sleeping-S21 direction went from 0/5 to 5/5 over Bluetooth, including under Battery Saver.** That configuration had failed every Bluetooth trial since cycle 2. The difference is a stack without stuck links (cleared once before the batch, and none created during it). L2CAP needs no IP network, so Battery Saver's background network block does not apply. The reverse link won every race (the tablet dials the woken S21's offer). The S21's background slot open (median 9.1–9.5 s) is now the largest component.
- **The no-release control did not reproduce accumulation** in 5 full sessions. Stuck links are sporadic in full sessions, while they were deterministic per endurance run. The evidence for release in full sessions is therefore indirect.
- **The one stuck link in run 2ee7772c** was created at 10:55:06 by the tablet's forward dial, which lost the race to the S21's reverse dial and was cancelled mid-connect. Cancelled dials were not released. They now release asynchronously, off the winner's path. Verification is pending: an A rerun with a settled snapshot.

## 6. Background execution under Battery Saver (cycle 3, workstream 2)

Official basis (developer.android.com, `JobInfo.Builder#setExpedited`): an expedited job may "bypass Doze, app standby, and battery saver network restrictions (if the job has a `setRequiredNetwork`)". It runs for "at least 1 minute" while quota lasts. Only network, storage-not-low and persistence constraints are allowed. `schedule()` returns `RESULT_FAILURE` without quota. The BLE background guide recommends starting "a Worker and a Job" from a `PendingIntent` scan result. No Bluetooth-specific foreground-service start exemption exists.

**WorkManager:** not a dependency, and not in the offline cache. On API ≥ 31 (both lab phones) its expedited work is implemented as expedited JobScheduler jobs. Below API 31 it falls back to a foreground service with a notification (`getForegroundInfo` is required). Measuring JobScheduler directly therefore covers both phones.

**Implementation:** `bt/BleWakeJobService.kt`. The BLE wake broadcast still runs `WakeGate` first, then schedules one job with a fixed ID and returns immediately. The job runs the unchanged connect-back session. Untrusted advertisements therefore cannot spend expedited quota beyond the gate's bounds (dedupe, cooldown, backoff, 30 per hour), and at most one session job is pending.

All rows below: S21 asleep (process dead, screen off), **owner's Battery Saver on**, tablet opens, 2026-12-02.

| Executor (run) | Payload | Durable pass | Schedule → job start | Expedited | Job network | Trigger → complete (median) |
|---|---|---|---|---|---|---|
| Broadcast `goAsync` (116b2a63) | LAN | **0/3** (`IllegalStateException`: network blocked) | — | — | — | — |
| Expedited, any network (2052d131) | LAN | **4/5** | 152–166 ms | true | yes | 20.7 s |
| Expedited, request without INTERNET capability (5865ded2) | LAN | **3/3** | 151–160 ms | true | yes (Wi-Fi with internet) | 31.8 s |
| Regular job, any network (59f7f33d) | LAN | **0/3** (the job never started within the 55 s window) | — | — | — | — |
| Expedited, no network constraint (28446a26) | L2CAP | **5/5** | 150–164 ms | true | none needed | 14.3 s |
| Broadcast `goAsync` (cca318ef, §5.5) | L2CAP | 5/5 | — | — | — | 14.9 s |

**Findings:**
- **Battery Saver blocks the woken app's IP network inside the broadcast**, and **an expedited job with a network constraint lifts it on One UI 6.** Regular jobs are deferred under Battery Saver and are unusable for prompt sync.
- **BLE L2CAP needs no IP network**, so Battery Saver does not affect it in either executor.
- **The job adds about 150 ms**, so it is a cheap and more robust place for the session. It is not subject to the 60 s broadcast ANR bound, and Android documents it as less likely to be killed.

**Not yet established:**
- **A LAN without internet access.** The "local" request matched the lab Wi-Fi, which has internet; this needs an internet-less network (owner action, or a local-only hotspot that needs user approval).
- **Expedited quota exhaustion.** A gate-bounded flood test is still to run.
- **Rare and restricted standby buckets**, where Android documents network access as disabled.
- **Long Doze.** In these USB runs the phones were in light idle only.

**Recommendation for integration:** the woken peer runs its session in an expedited job. Use a network constraint only when LAN is offered; BLE-only needs none. `WakeGate` stays in front of `schedule()`.

## 7. Self-contained qualification app: autonomous validation (cycle 3, workstreams 4–5)

- **APK:** `ca164cb`, archived at `dev-builds/transport-work/artifacts/pumping-xport-qualification-ca164cb.apk` (SHA-256 `705fdc2e…6e8375`). The copy on both lab phones is byte-identical.
- **How it was driven:** the real installed UI, through uiautomator taps over USB (`tools/experiments/qual_ui.py`), not instrumentation.
- **Final clean pass (2026-12-02 13:3x): all 10 steps passed.**
  - startup on both phones;
  - denied permissions → blocker shown, UNSUPPORTED recorded, re-grant;
  - reset;
  - trust-on-first-use pairing, including refusal of a second pairing;
  - endurance in both roles, with transport outcomes recorded as they were;
  - cancel, followed by a working next test;
  - process death (`am kill`) → INTERRUPTED and a banner;
  - sleeping-peer sync in both directions, including the S21 asleep under the owner's Battery Saver;
  - copy summary, file export (valid JSON, no hardware addresses) and ADB retrieval;
  - light and dark screens.
- **Bugs found by validation and fixed:**
  - the running state stuck after cancel (a `withContext` in a cancelled coroutine), which ignored every later test;
  - the endurance host reporting PASS with 0 connections served;
  - timeouts recorded as user cancels;
  - the progress card off-screen;
  - the wake button enabled while unpaired.
- **Transport observation:** with the tablet dialling the S21, endurance occasionally completes 18–19 of 20 cycles. The S21-dials-tablet direction was 20/20 in every run. After about two hours of UI testing there were 0 stuck LE links.
- **Lab-only affordance:** a private marker file (created through `run-as` only) lets the screen show over a secure keyguard, so the tablet could be driven. It was removed after validation.
- **Not validated by automation:** the Android 8–9 "unsupported" path (no device) and a genuinely first-time permission dialog.

## 8. Pumping Transport (Transport-001) owner-workflow validation (2026-12-06)
**Candidate:** `faa8574`, `dev-builds/transport-work/candidates/T001-candidate-faa857437adb.apk`
(SHA-256 `9cc692e253c62a310c71156f436666548f352aeecc465c40d62b2f3901389aeb`). Installed in place on both lab phones.

**How each run started:**
- **S21:** with the ordinary Pumping Transport icon in the app drawer, then Profile → Development tools.
- **Tab S6:** its secure keyguard PIN is unknown to the agent, so the home screen is unreachable. The driver sends
  the launcher's own MAIN/LAUNCHER intent, then navigates by taps. A lab-only marker, created over USB and removed
  afterwards, lets the app's screens show over the keyguard.

**Run `1fd1cd3c` (`qual_ui.py all`):**

| Step | Result | Notes |
|---|---|---|
| identity, S21 | PASS | 1 launcher entry (MainActivity). 1 drawer icon labelled Pumping Transport. A fresh launch opens the main app. All four tools are listed. "Transport build 001" shows on Profile and the qualification screen. System settings shows "Pumping Transport". Pumping Dev 1.6.11-dev is installed alongside. |
| identity, Tab | not passed (driver) | The tools list was present (screenshot verified), but the driver's search scrolled asymmetrically and lost the item on the tall screen. Driver fixed; re-run in `0f958241` below. |
| navigation, both | PASS | Every tool opens from Development tools and returns by "← Development tools" and by Back. |
| startup, permissions, reset, pairing (TOFU), cancel, process death | PASS | Unchanged behaviour, now reached through in-app navigation. |
| endurance, S21 hosts | workflow PASS | Transport FAIL: 18/20 (tablet dialling). Both sides recorded matching counts. |
| endurance, Tab hosts | workflow PASS | Transport FAIL: 18/20. This direction was 20/20 in earlier runs. |
| endurance both directions (automatic role reversal) | workflow PASS | Roles swapped by themselves. Tablet→S21 19/20, S21→tablet 20/20. Both phones classify the run FAIL consistently. |
| sleeping-peer: tablet asleep | PASS | The tablet recorded its own woken-sync row. |
| sleeping-peer: S21 asleep, owner Battery Saver | PASS | |
| sleeping-peer, home Wi-Fi first: S21 asleep, Battery Saver | PASS | route=lan, 2.15 s. S21 row: exec `job-exp-net`, transport lan, saver true. |
| Sync 5 times: tablet asleep | PASS 5/5 | |
| battery sampler start/stop | PASS | |
| copy summary, export through the file picker, ADB retrieval | PASS | |
| light and dark themes | PASS | Night mode restored. |

**Open transport observation:** endurance now shows 18–19/20 in both directions in some runs. Earlier runs had
S21→tablet at 20/20. It needs investigation (no new transports). The interface classifies these runs correctly.

**Run `0f958241` (2026-12-06 17:14, after primary's handoff; same installed APK, verified by on-device SHA-256):**

| Step | Result | Notes |
|---|---|---|
| identity, S21 | PASS | As in `1fd1cd3c`; opened by the launcher icon. |
| identity, Tab | PASS except the Settings label | 1 launcher entry, 1 drawer icon, fresh launch opens MainActivity, all four tools listed (driver fix confirmed), build number on Profile and Qualification, Pumping Dev 1.6.11-dev alongside. Android's app-info page opens *behind* the PIN keyguard (focused window `NotificationShade`, `isKeyguardShowing=true`), so the label there cannot be read by automation. The S21 shows "Pumping Transport" there with the identical APK, and `stage_transport.py` checks the label in the APK. |
| navigation, both | PASS | Repeated as a regression check. |

**Staged:** this APK is `dev-builds/Transport-001.apk` and `dev-builds/Transport-Latest.apk` (identical SHA-256
`9cc692e2…`), source commit `faa857437adb`. See `docs/sync/TRANSPORT_BUILD_HISTORY.md`.

## 9. Transport-002 cycle (2026-12-06 night): connection failures, secure open, lifecycle
Hardware: Galaxy S21 (API 34, owner's Battery Saver on) and Galaxy Tab S6 (API 32). The lock was taken after the
primary agent's explicit handoff at 22:57. Only the experiment package was installed. Synthetic data only.

### 9.1 Endurance with failure diagnostics (`bt_endurance.py --recover`, runs `27488ffe` and later)
Eight runs of 20 sequential LE L2CAP connections, with link release on. Each pair of runs covered both directions:
the tablet hosting while the S21 dialled, and the reverse. The connection gap was 1.5 s, except run 3 at 5 s.

| Measure | Result |
|---|---|
| First attempts | 157/160 succeeded (1.9% failed) |
| Completed with one retry after a fresh scan | 160/160 |
| Failures by direction | 2 with the S21 hosting (tablet dialling), 1 with the tablet hosting |
| Failure shape | fast: 384, 469 and 1597 ms (`IOException`, `BluetoothSocketException`); never at the 10 s timeout |
| Host after the failure | still advertising at the **same address and PSM** every time; the retry connected at once |
| 5 s gap instead of 1.5 s | still one failure in that run |
| LE links accumulated | none (one pre-existing link before and after every variant) |

- Address rotation is ruled out for these runs. The link-teardown explanation is weakened, because the longer gap
  did not help.
- The S21's Bluetooth stack log (counts only) holds 290 successful LE connection completions and these LE
  disconnect reasons: 269 × 0x16 (local host), 4 × 0x13 (remote user), 15 × 0x22 (link-layer response timeout)
  and 3 × 0x3E ("connection failed to be established"). These are controller and link-layer events.
- Conclusion: about 2% of individual LE connection attempts fail at the link layer. One bounded retry on a fresh
  scan recovers all of them. The sync path already retries this way.
- The qualification app now reports both figures: first-try connections and connections completed with one retry.

### 9.2 Secure open profile (`OpenProfiler`, woken phone, debug build)

| Step (wall/thread-CPU ms) | S21 cold (first wake) | S21 warm (same process) |
|---|---|---|
| Room build + open | 122/112 | 35/34 |
| Store, backup check, Keystore protector, probe | 89/82 | 22/18 |
| `AndroidE2ee.load` | **5393/5248** | 148–199 |
| `adoptDataset` (0 groups), cold / warm | 244 / 129 | 174–197 / 113–124 |
| Total | 6058 | 570–661 |

- The S21's slow open is CPU-bound first-use cost in the E2EE library's load. Tink pure-Java X25519/Ed25519 key
  derivation and HPKE keyset construction run uncompiled in a cold, debuggable process. History plays no part.
- ART kept `status=verify` after `cmd package compile -m speed`: debuggable packages are not compiled ahead of
  time. The compilation state was reset afterwards.
- A release build should be much faster. That is unmeasured, and it is a recommendation to the primary agent.
- The S21 as a cold initiator opened its slot in 5.8 s.
- One tablet-woken session failed (both forward dials `DISCONNECTED`, no reverse link). It ran right after the
  S21's package compilation reset, which forces extra verification on the next cold start. On repeat, 3/3
  succeeded.

### 9.3 Wake lifecycle, Tab S6 woken (API 32, executor job-auto)
Every probe used a fresh process unless the test says otherwise.

| Probe | Woken | Session |
|---|---|---|
| Baseline, process dead | yes | PASS (L2CAP) |
| After app open, close and background kill | yes | PASS |
| After `am force-stop` | yes | PASS (API 32 keeps the PendingIntent scan; newer releases may not) |
| After user reopen and background kill | yes | PASS |
| BLUETOOTH_SCAN revoked; then granted again | yes; yes | PASS; PASS |
| **After Bluetooth off/on, no re-registration** | **no** | none: the scan was dropped |
| After explicit re-registration | yes | PASS |
| Battery Saver on: L2CAP; LAN | yes | PASS (job-exp); PASS over LAN (job-exp-net) |
| Light and deep Doze (forced step): L2CAP, LAN, both | yes | 6/6 PASS. LAN was chosen when offered |
| Standby bucket rare and restricted: L2CAP, LAN | yes | 4/4 PASS. LAN works from an expedited job even when restricted |
| Flood (random and replay tokens, 50 wakes) | — | gate: 4 ACCEPT, 25 BUSY, 21 COOLDOWN; 3 forged sessions ended at their budget |
| Genuine request straight after the flood | yes | BUSY: lost to an in-flight forged session (the known cost of the backoff) |
| Quota probe (about 25 sessions in the hour, active bucket) | yes | every session ran expedited. The hourly gate cap (30) stopped the last probe as designed |

- Fix for the Bluetooth off/on gap (`5049e7a`). The adapter-state broadcast is not an implicit-broadcast exception,
  so a manifest receiver cannot catch it. Instead, an hourly persisted maintenance job re-registers the enabled
  scan, and so does opening the qualification screen.

### 9.4 Wake lifecycle, S21 woken (API 34, owner's Battery Saver on, candidate `5049e7a`)
26 of 27 probes woke and synced.
- Passed: baseline, restart, force-stop (before and after the user reopens the app), BLUETOOTH_SCAN revoked and
  granted again, Battery Saver (L2CAP and LAN), light and deep Doze (L2CAP, LAN, both), standby bucket rare
  (L2CAP) and restricted (L2CAP and LAN), and 6 expedited sessions in a row.
- **Bluetooth off/on:** on API 34 the scan **survived** (woken without re-registration), unlike API 32. The
  maintenance-job recovery path also woke and synced.
- **One miss:** in the rare bucket, the LAN probe's wake was not delivered at all, while the rare-bucket L2CAP
  probe just before it and both restricted-bucket probes after it woke. Recorded as a single missed delivery;
  more samples are needed before treating it as rare-bucket throttling.
- Light Doze was not reached by stepping on the S21 (`reached=False`). Deep Doze was reached.
- Restored afterwards: Battery Saver 1 (the owner's setting), Bluetooth on, no forced idle, battery reset to USB.
  Standby bucket set back to active, which the platform re-evaluates.

### 9.5 Connection reliability versus completed syncs
Across 9.3 and 9.4, 52 woken-sync probes outside the deliberate failure cases (Bluetooth off without re-registration,
flood, gate cooldown and caps) completed 51 (tablet 25/25, S21 26/27). The one miss was a wake that was never
delivered, not a failed connection. No woken
session needed more than one link attempt. About 2% of raw LE connection attempts fail (9.1), and the sync path's
bounded retries hide them.

### 9.6 Natural long idle, S21 woken (run `b89145ed`, 00:36–04:38)
The S21 lay screen-off with Battery Saver on and a *simulated* unplug, so it could reach Doze without anyone
forcing it. It was idled twice for 120 minutes, and after each interval the tablet requested one L2CAP sync and one
LAN sync.
- Deep Doze state `IDLE` was reached naturally in both intervals. Light idle stayed `OVERRIDE`, because deep Doze
  supersedes it.
- 4 of 4 wakes were delivered and 4 of 4 syncs succeeded:
  - After 2 h: L2CAP in 10.2 s and LAN in 6.7 s.
  - After 4 h: L2CAP in 5.6 s and LAN in 7.4 s.
- One BUSY decision came from the initiator's own second request, which arrived while the first was still running.
- These runs are lifecycle evidence only. The phone was powered over USB the whole time, so they say nothing about
  battery consumption.
