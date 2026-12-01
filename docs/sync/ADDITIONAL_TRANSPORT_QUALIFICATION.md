# Additional transport qualification

Independent transport development on branch `dev/independent-transports`, from baseline `db75d62` (1.6.8-dev / code 35). All payloads are synthetic: random probe bytes, or isolated synthetic preview records in separate no-backup Room slots. No household records were used, and nothing was published.

**Measured** values come from physical trials recorded in `dev-builds/transport-work/trials.jsonl` (ignored, local). They are summarized by `tools/experiments/bt_trials_summary.py` and produced by `tools/experiments/bt_transport_trials.py`. **Derived** values are calculated from measured ones. **Estimates** are labelled as such.

## Test conditions

| Item | Value |
|---|---|
| Devices | Galaxy Tab S6 LTE SM-T867U, Android 12 / API 32 (`R52N10VMWAA`); Galaxy S21 SM-G991U1, Android 14 / API 34 (`R5CR3050Z7T`) |
| Package | Isolated experiment identity `dev.killermelon1458.pumping.debug.xport` (`1.6.8-dev+xport.bt1`, code 35). The official debug install (1.6.9-dev/code 36, primary agent) was never replaced. |
| Power | Both devices USB-connected and charging throughout. **No result here is battery-powered qualification.** |
| Radio environment | Desk-adjacent devices, observed RSSI −69 to −70 dBm. Both associated to the same WLAN on 2.4 GHz (2437 MHz) unless stated. |
| Control plane | USB/ADB carries commands, public pairing artifacts and printed results only. Each run checks that there is no `adb forward`/`reverse` and no USB tethering. |
| Screen state | S21: awake, no keyguard (stay-awake on USB). Tablet: secure keyguard, 6 s screen timeout, so it was mostly screen-off and locked. Fixture code ran in instrumentation-hosted processes except where marked *process-dead*. |

## Measured hardware capabilities (runtime APIs)

| Capability | Tab S6 (API 32) | S21 (API 34) |
|---|---|---|
| Bluetooth classic / LE | yes / yes | yes / yes |
| L2CAP CoC API (API 29+) | yes | yes |
| LE 2M PHY / Coded PHY | yes / yes | yes / yes |
| Extended advertising / multiple advertising | yes / yes | yes / yes |
| Offloaded scan filtering | yes | yes |
| Max advertising data length | 1650 | 1024 |
| Wi-Fi Direct / Wi-Fi Aware feature flags | yes / yes | yes / yes |
| L2CAP CoC negotiated SDU (tx/rx) | 65535 / 65535 | 65535 / 65535 |

## Actual encrypted envelope sizes (measured, API 32)

`EnvelopeSizeMeasurementTest` pairs two isolated preview slots in-process and seals the real `SecurePreview` groups (`hpke-ed25519.v1`, ARQS E2EE `0.2.0-dev.2` at `cf002c5`).

| Workload | Plaintext B | Envelope B | Receipt envelope B |
|---|---|---|---|
| Authentication probe (request / reply) | — | 453 / 455 | — |
| One pump session | 822 | 1,207 | 522 |
| Stash bag; feeding with withdrawal | 1,133; 1,984 | 1,518; 2,369 | 522 |
| 20 accumulated pump sessions | 904–906 each | 1,289–1,291 each; **25,807 total** (20 envelopes) | 522 each |

The E2EE overhead is a constant **385 B** per envelope. *Derived:* an envelope at the preview's 128 KiB plaintext limit is 131,457 B. A batch is a sequence of envelopes, not one large frame. Initial-sync checkpoints are not supported by the preview (`kind != checkpoint`); their size is **not measured**.

## BLE L2CAP CoC stream transport

### Design
- **Discovery:** a connectable legacy advertisement holding only a fixed protocol service UUID (`7c3b1f2e-…4a91`). The scan response carries service data `[v1][PSM:2][random 4-byte session token]`. There is no device name, TX power, manufacturer data, persistent identifier or key material. Scans are hardware-filtered on the UUID.
- **Channel:** `listenUsingInsecureL2capChannel` / `createInsecureL2capChannel(psm)` (API 29+). It uses no bonding and shows no system pairing prompt. All authentication is the existing E2EE probe and envelopes.
- **Framing:** the existing `OpaqueFrame` (magic, length, body; 1 MiB + 1 KiB cap), unchanged. A session carries sequential request/reply exchanges, and any failure retires it.
- **Link tuning (optional):** a companion GATT client on the same LE link requests `CONNECTION_PRIORITY_HIGH` and 2M PHY. Attaching it took 32–44 ms (n=12, all successful).
- **Bounds:** at most 2 server sessions, a 30 s idle bound, and per-exchange deadlines of 8 s plus size at an 8 KiB/s floor. Cancellation closes the socket. The Lab and fixtures stop everything on `ON_STOP` or completion.

### Permissions and prompts
| API | Manifest | Runtime prompt |
|---|---|---|
| 31+ | `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` | One "Nearby devices" permission group |
| 26–30 | `BLUETOOTH`, `BLUETOOTH_ADMIN` (maxSdk 30), `ACCESS_FINE_LOCATION` | Location. Scanning also needs location services on. |

L2CAP is unavailable on API 26–28, which means no BLE data path there. `neverForLocation` did **not** filter the custom service-UUID advertisement. Bonding was **not required** in practice: there were zero bonds or pairing dialogs across all trials. The fixtures granted permissions through `pm grant`; the interactive prompt flow was **not exercised** on hardware.

### Reliability and latency (measured, `high2m` tuning, Wi-Fi associated)
| Metric | S21 hosts, tablet scans/connects | Tablet hosts, S21 scans/connects |
|---|---|---|
| Discovery: scan start → first hint | n=10, 0 fail, median 1,070 ms, p90 1,389, max 1,723 | n=10, 0 fail, median 144 ms, p90 282, max 314 |
| Connect + first 64 B exchange | n=30, 0 fail, median 149 ms, p90 174, max 668 | n=30, 0 fail, median 172 ms, p90 208, max 1,212 |
| 1,207 B op envelope echo round trip | n=20, 0 fail, median 112 ms, p90 159 | n=20, 0 fail, median 115 ms, p90 222 |
| 2,369 B op envelope echo round trip | n=20, 0 fail, median 195 ms, p90 231 | n=20, 0 fail, median 203 ms, p90 294 |

The first connect after app start is slower (0.5–2.0 s across runs). Across **all** raw trials to date there were 0 failed discoveries, connects or exchanges. That is a small-sample result on one device pair at one distance; it does **not** establish a field failure rate.

### Throughput (measured; application-layer goodput, both directions counted for echo)
| Link | 32 KiB echo | 131,457 B echo | 131,457 B one-way (ack reply) |
|---|---|---|---|
| Untuned | 4,473 ms median (n=5) ≈ 14.3 KiB/s | 18,282 ms (n=5) ≈ 14.0 KiB/s | — |
| High priority | 3,356 ms ≈ 19.1 KiB/s | 13,324 ms ≈ 19.3 KiB/s | — |
| High priority + 2M PHY | 2,516 ms ≈ 25.4 KiB/s | 9,877 ms ≈ 26.0 KiB/s | 4,923 ms ≈ 26.1 KiB/s |
| High + 2M, **Wi-Fi disabled** | 2,167 ms ≈ 29.5 KiB/s | 8,513 ms ≈ 30.2 KiB/s | — |

- About 26 KiB/s is the link capacity regardless of direction. Echo and one-way runs reach the same total rate.
- **Wi-Fi coexistence:** associated 2.4 GHz Wi-Fi costs about 13% of BLE goodput (n=5 per size; Wi-Fi was disabled temporarily and then restored and reassociated on both devices).
- *Derived:* the largest preview envelope takes about 5 s one-way. A 20-operation batch is 20 sequential exchanges, about 2.3–4 s of radio exchange time (from the 112–195 ms medians).
- *Estimate, not measured:* a multi-megabyte initial dataset would take minutes over BLE, so prefer IP or Wi-Fi Aware for bulk.

### Authenticated E2EE synchronization over BLE L2CAP (measured)
Pairing used the existing two-artifact flow, with public artifacts moved over USB (the same procedure as the LAN harness). The S21 received; the tablet sent. Delivery used the real `SecurePreview.probe` / `send` / receipt path.

| Scenario | Runs | Groups | Result |
|---|---|---|---|
| 5 pumps + stash + feeding | 3 (+1 earlier, invalid; see below) | 21 | All receipts verified, sender `pending=0`, receiver counts exact. Probe median 705 ms; per-group send→receipt median 584 ms, p90 740 ms; commit→last receipt median 5.9 s |
| First send cancelled mid-exchange (40 ms), then retry | 3 | 15 | All passed, no duplicate records |
| Cancel at 150 / 250 ms | 4 + 3 | 21 | Receiver observed `SECURE_ACCEPTANCE:DUPLICATE` for the exact retried ciphertext in 5 of 7 runs, with a single domain effect. In the other 2, cancellation landed after the sender had committed the receipt, so the "retry" was re-sealed and accepted as a new message, and the business-level dedupe kept 3 records. |
| Cancel at 350 / 500 ms | 4 | 12 | The first send completed, and a fresh envelope was accepted with idempotent apply. All counts exact. |

The first authenticated run failed one group because the **fixture's** receiver stopped on a record count before the final feeding group arrived. The sender correctly kept that group pending. After the fixture fix, all runs passed. Correction to an earlier internal note: these E2EE runs used the **untuned** link (tuning flags were not forwarded until afterwards). Send→receipt time is dominated by E2EE open/seal and the Room transaction on both sides, about 400 ms beyond the raw exchange time.

## BLE-assisted discovery and background wake-up (research)

A `startScan(filters, settings, PendingIntent)` registration is held by the OS: low-power mode, `CALLBACK_TYPE_FIRST_MATCH`, filtered on the service UUID. It delivers to a non-exported receiver. The registration is created through instrumentation; the target process is then killed when instrumentation ends (ordinary process death, confirmed by `pidof`). The peer then advertises.

| Scanner state (tablet, screen off, keyguard locked, USB power) | Woken | Peer advertising start → receiver invoked |
|---|---|---|
| Process dead | 3/3 | 6,738, 3,545, 4,041 ms |
| Process dead + `am force-stop` | **3/3** | 3,426, 3,803, 2,017 ms |
| Process dead + `deviceidle force-idle` (deep IDLE, simulated) | 3/3 | 3,629, 4,178, 3,814 ms |

Clock alignment error is at most 21 ms. **Force-stop did not prevent delivery** on this Samsung API 32 build. This is observed behaviour, not a platform guarantee, and product code must explicitly `stopScan(PendingIntent)` when the user disables the method.

### Wake-then-sync (BLE discovery → BLE L2CAP data, process-dead receiver)
The sender commits 3 synthetic records and advertises a wake **beacon** (PSM 0, random token; never a connectable hint). The receiver's OS scan wakes it. Within `goAsync()` it opens its isolated slot, listens on L2CAP and advertises its PSM. The window is capped at 25 s and stops 4 s after the last exchange. The sender finds the listener, authenticates with `probe` and pushes the records with receipts.

| Receiver | Runs | Wake → listener advertising | Beacon → listener found | Beacon → last receipt |
|---|---|---|---|---|
| Tablet, process dead, screen off/locked | 3/3 | 1,325–1,393 ms | 4.4–5.8 s | 7.3–9.2 s |
| Tablet, process dead, forced deep IDLE | 3/3 | 1,297–1,306 ms | 3.8–5.2 s | 6.8–8.0 s |
| S21, process dead, screen on | 3/3 | 5,868–6,017 ms | 8.2–8.7 s | 11.5–13.5 s |

In all 9 runs the receiver reported 4 exchanges (probe + 3 groups), the sender `pending=0`, and receiver counts were exact. The S21's slower wake→serving time is not yet diagnosed. A likely cause is a cold Keystore/Room open, but that is a hypothesis.

**Not established:** genuine battery-powered Doze (the devices were USB-powered), behaviour after reboot (PendingIntent scans do not survive reboot and would need `BOOT_COMPLETED` re-registration, which is not tested), vendor battery-optimisation states (e.g. Samsung "deep sleeping apps"), and long-term power cost of a registered low-power scan. Infrastructure-independent background wake-up remains a research result, not a beta gate.

## Native Wi-Fi Direct (bounded investigation — unresolved on Tab S6)

| Experiment | Result |
|---|---|
| Framework history (`dumpsys wifip2p`, read-only) | Samsung keeps P2P disabled until an app request arrives, enables it on demand, and idle-shuts it down later. In one earlier tablet run, `CREATE_GROUP` was deferred to completion; later runs stalled. |
| Added: keep platform code; after `ERROR` (0) wait for P2P-enabled and retry once | Retry executed. The tablet reported P2P `enabled` and the retry **still failed** within about 11 ms. The on-demand-enable race is not the cause. Kept as diagnostics. |
| Tablet `discoverPeers` (screen off; awake via temporary stay-awake) | 0/3 and 0/3: `ERROR` |
| Tablet `createGroup` (awake; screen off) | 0/3 and 0/3: `ERROR` |
| S21 `discoverPeers` control | 3/3 accepted |
| S21 hosts group; tablet joins with E2EE fixture | S21 group formed with IPv4 bind and clean removal; tablet discovery failed (`ERROR`) |
| Framework log at failure | P2P interface setup completes. Samsung `p2pSet(discovery_icon)` and `setSsidPostfix` fail. Our `discoverPeers` already failed 4 ms **before** the postfix failure was logged. Not shown to be causal. |

Total: 15/15 tablet P2P actions failed; the S21 succeeded in every attempt. **Untested variables:** the tablet unlocked (it has a secure keyguard and needs the owner's credential), the tablet with Wi-Fi enabled but not associated (no safe shell command on API 32), and device-name changes (not authorized). Router-independent Wi-Fi Direct communication was therefore **not established** for this device pair. Effort stopped at the bound; BLE provides the router-independent path for this pair.

## Wi-Fi Aware (feasibility — blocked on owner action)

`AndroidWifiAware` (API 29+, experiment source set) works as follows. It attaches, publishes or subscribes on `pumping-sync-x1` and exchanges a hello/ready message. The publisher then requests a PSK-protected responder data path carrying its TCP port, and the subscriber requests the initiator path. The subscriber reads the peer's link-local IPv6 address and port from `WifiAwareNetworkInfo`, and the existing `OpaqueSocketTransport` framing runs over that network. The PSK is a fixed protocol constant, not a secret.

| Measured | Result |
|---|---|
| Feature, availability and characteristics | Both phones: available; max service name / specific info / match filter 255; cipher suites mask 1. The emulator has no Aware feature. |
| S21 attach + publish | Succeeded |
| Tab S6 (API 32) subscribe or publish | **Rejected:** `SecurityException: … does not have Coarse/Fine Location permission`, with both permissions granted |
| Diagnosis | On API ≤ 32, Aware requires location access, which a user grants as "while using the app". The location AppOp is `MODE_IGNORED` unless the app is visible. The fixture process had importance 125 (instrumentation), and the owner's **secure keyguard** stays in focus even for a show-when-locked activity. A uid-level AppOps override was attempted, was ineffective (the permission policy resyncs it), was abandoned, and the mode was restored. |

**Product finding (from the platform rule plus this observation):** on API ≤ 32, Wi-Fi Aware is usable only while the app is visible, so background or wake-up use is impractical there. API 33+ uses `NEARBY_WIFI_DEVICES` (`neverForLocation`) and is not affected. **Blocked:** a data-path trial needs the owner to unlock the Tab S6 during a supervised session. The same session would test the last untested Wi-Fi Direct variable.

## Testing UI themes
The Bluetooth Lab was captured on the API 36 emulator in light and dark mode (`dev-builds/transport-work/screens/`, local). Text and controls follow the Pumping palette and are legible in both. Minor: in light mode the status-bar icons are light-on-light. This looks inherited from the shared theme wrapper that the Transport Lab also uses; not changed here. The emulator's night mode was restored to `no`.

## Google Nearby Connections (not started — decision required)
Status: **no code and no dependency.** `play-services-nearby` is absent from the offline Gradle cache. Adding it means a network fetch of a closed-source Google dependency, which the repository instructions treat as a dependency-policy decision. Proposed boundary, if approved:
- a separate opt-in source set (`nearbyTransport`) with `debugImplementation`/flavour-free inclusion, mirroring the ARQS pattern, so the default build keeps zero GMS classes;
- an adapter object constructed only after device-local consent is read as `true`, with no `Nearby.getConnectionsClient()` call, binding or availability probe before that. On disable: `stopAllEndpoints()`, stop advertising and discovery, and fence late callbacks by session epoch;
- qualification: a merged-manifest diff (GMS meta-data, providers, receivers, `InitializationProvider` entries), a call-count test proving zero client creation while disabled across cold start and reboot, and a controlled network observation, with the stated limit that closed-source Play Services behaviour and previously queued telemetry cannot be fully verified.

## Recommendations (current)

1. **BLE L2CAP: recommended for inclusion as the infrastructure-free path on API 29+**, after the integration items below. Reasons: across all BLE trials to this point there were 47/47 discoveries and 118/118 connects. There were 374 successful exchanges, including 155 verified raw probe samples, 81 authenticated `SecurePreview` receipts and 27 wake-then-sync groups. The 9 non-successful exchanges were 8 deliberate fixture cancellations and 1 receiver shut down by the fixture bug described above. It works on both devices in both roles, it needs no bonding, it adds no dependency, and the latency for single operations (about 0.5 s send→receipt) suits incremental sync. Limitations: about 26 KiB/s goodput, no data path on API 26–28, and USB-powered evidence only.
2. **Link tuning:** use `HIGH` + 2M PHY during active transfer only (about 1.8× throughput). Release the GATT client when the session ends.
3. **BLE wake-up:** promising, but keep it a research feature behind an explicit setting until battery-powered and reboot behaviour are qualified.
4. **Wi-Fi Direct:** do not rely on it for this device pair. **Wi-Fi Aware:** promising on API 33+, but foreground-only on API ≤ 32, and its data path is unmeasured until the owner unlocks the tablet for a session.
5. **RFCOMM:** not implemented. API 31+ apps cannot read their own classic address, and BLE advertisements use random addresses, so RFCOMM rendezvous would need classic discovery (a user-visible discoverability prompt) or a persistent identifier. Revisit only for API 26–28 data paths.
6. **GATT data transport:** not implemented. It is only justified for API 26–28, if those devices matter.

## Integration requirements (for the primary agent)
- Add `RouteKind.BLUETOOTH` and `PathKind.BLUETOOTH` (plus BT observation operations). Wrap `BluetoothRoute.exchange` as an `OpaqueRoute`. Until then, the fixtures use a placeholder kind that never reaches analytics.
- The coordinator calls `SecurePreview.probe` on every newly found BLE route and keeps the authenticated route for the session. Reuse it rather than rescanning: Android throttles scan starts above 5 per 30 s.
- The receiver runs `BluetoothStreamServer(…) { replica.receive(it) }` plus `BleAdvertiser` only in the foreground or a bounded wake window.
- The pairing card needs no BLE field. Rendezvous uses the protocol UUID plus E2EE probe authentication. When several Pumping devices advertise nearby, the client tries each hint and keeps the one whose probe verifies. A per-relationship rotating rendezvous tag would reduce attempts but needs a key-derived value from the E2EE layer, which is out of transport scope.
