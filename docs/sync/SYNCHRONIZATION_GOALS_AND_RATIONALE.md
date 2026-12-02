# Pumping Tracker — Updated Synchronization Goals and Rationale

**Date:** December 1, 2026

**Audience:** Pumping Tracker implementation coordinator and transport development agents

**Status:** Design direction and investigation handoff; not a finalized implementation specification

## 1. Purpose

Pumping Tracker is intended for ordinary caregivers, including tired parents who are not technically inclined. Synchronization should make the application more dependable without requiring users to understand networking, manage connections, leave the application running, or remember to manually refresh their records.

The central objective is **fresh information when it is needed, prompt distribution of changes when they are made, and minimal resource consumption at all other times.** Continuous synchronization is not an objective in itself.

A representative scenario is two caregivers using separate Android phones to track the same baby's feeding history. One caregiver logs a feeding and puts their phone away. Three hours later, the other opens Pumping Tracker to determine whether the baby needs to eat. If the new feeding has not synchronized, the application might incorrectly appear to indicate that the baby last ate six hours ago. The caregiver should not have to locate or call the other caregiver merely to verify information that was already recorded.

The intended experience is that opening the application promptly retrieves available updates, including from a nearby sleeping phone where the operating system permits it. If current information cannot be verified, the application should communicate that limitation rather than silently imply that its records are current.

## 2. Product goals and priorities

The following priorities reflect the updated product direction, in descending order of importance.

1. **Synchronize on demand when a caregiver needs information.** Opening or returning to the application should initiate a prompt synchronization or freshness check. A manual synchronization action should also be available.
2. **Distribute changes immediately when they occur.** Creating, editing, or deleting a synchronized record should initiate delivery without waiting for the next periodic background task. Locking the phone or leaving the application immediately after saving must not silently abandon the change.
3. **Recover automatically from unavailable connections and interrupted work.** Changes must remain recoverable until the appropriate delivery and application acknowledgements have been recorded. Other enabled transports should be usable if the preferred transport fails.
4. **Reconcile opportunistically in the background.** Periodic work and passive discovery can improve eventual consistency, but synchronization while both applications are closed and both screens are off is a lower-priority convenience, not a strict real-time requirement.
5. **Minimize battery, processor, memory, and network overhead.** Idle operation should be inexpensive, especially on older or budget Android devices. Resource consumption must be evaluated against the usefulness and reliability of each mechanism.

Synchronization should require no routine manual interaction after initial configuration and pairing. Users should be able to enable a single transport or multiple transports, and the application should respect those preferences.

## 3. Infrastructure and ARQS boundaries

Pumping Tracker should not require a centralized application backend holding caregiver accounts, passwords, or authoritative feeding and pumping records. The application should remain useful locally and should support synchronization without mandatory external infrastructure.

ARQS is an optional, general-purpose asynchronous packet relay. It communicates over HTTPS. Clients submit packets to the relay, retrieve queued packets, and acknowledge them according to the ARQS protocol. ARQS has no knowledge of Bluetooth, local networking, device discovery, Pumping Tracker's records, conflict resolution, or synchronization manifests. It should not be redesigned as a Pumping Tracker-specific backend.

ARQS provides two important advantages: devices need not be geographically close, and the sender and receiver need not be available simultaneously. An encrypted packet can be deposited while the receiving phone is asleep or offline, and the recipient can retrieve it when able to communicate again. In particular, opening Pumping Tracker can immediately trigger retrieval of packets already waiting on the relay.

ARQS is not itself a mechanism for waking a sleeping Android application. A relay acknowledgement is also not proof that the destination has applied a record. The synchronization engine must retain the distinction between local persistence, relay acceptance, transport acknowledgement, and durable application at the destination.

The future ARQS-based encrypted messaging application is a separate project, intentionally centered on ARQS. Its transport requirements must not be inferred from Pumping Tracker's multi-transport goals. This handoff does not propose adding Bluetooth or other local transports to ARQS itself.

## 4. Synchronization architecture and responsibilities

The existing transport-independent architecture remains the foundation. The proposed scheduling layer should be reconciled with existing code rather than assumed to require an additional class or service.

- **Synchronization scheduling:** Determines when a synchronization attempt is useful, coalesces triggers, applies resource budgets, and schedules recovery work.
- **Connection coordinator:** Determines how to communicate, selects among enabled transports, manages discovery and connection attempts, and handles fallback and transport switching.
- **Transport adapters:** Move packets or bytes using their respective mechanisms. Some transports are live bidirectional connections; ARQS is asynchronous store-and-forward. The abstractions must preserve that distinction.
- **Peer identity and end-to-end encryption:** Authenticate the intended peer and protect synchronization contents independently of the transport. Discovery addresses, Bluetooth identifiers, and relay identities are not sufficient substitutes for cryptographic peer identity.
- **Synchronization engine:** Determines what changes need exchanging, applies conflict and deletion semantics, verifies progress, and handles duplicate and out-of-order delivery.
- **Durable storage:** Preserves local records, synchronization changes, receipts, and the state necessary to recover interrupted synchronization.

Discovery and wake signaling should be conceptually separate from transferring records. A Bluetooth discovery event may trigger synchronization over an existing local Wi-Fi connection rather than requiring the payload to travel over Bluetooth.

No transport should acquire ownership of synchronization semantics or become a prerequisite for otherwise functional transports. The scheduling and transport work should fit the established synchronization plan, security design, backup compatibility requirements, and coordinator interfaces.

## 5. When synchronization should happen

### Opening or returning to Pumping Tracker

Show locally available records immediately. In parallel, begin a bounded, high-priority freshness check. Reuse working connections where practical, initiate nearby discovery if enabled, and check ARQS if configured. Do not block access to local history while waiting for networking.

If one direct transport fails to reach a peer, try other enabled options. Independent inexpensive operations may overlap rather than forcing the user to wait through a series of full connection timeouts. Once the required peer state has been reconciled, stop redundant attempts where safe. Relay acceptance alone does not establish that a peer is current.

When the application remains visible, a connection event or an inexpensive status check can detect changes made on another device. A foreground polling interval of approximately fifteen to thirty seconds was discussed as a starting point for testing, not a fixed requirement. Where event-driven signaling works reliably, it should reduce the need for polling.

Turning on the phone's screen is a weaker signal than opening Pumping Tracker. A screen-on event might offer an opportunistic execution window, but should not automatically cause expensive discovery or synchronization on every unrelated phone interaction. Android does not guarantee background application execution merely because the screen is illuminated.

### Saving a change

Persist the record and the corresponding synchronization state atomically, or provide equivalent crash-safe guarantees. Initiate delivery immediately after committing the change.

Attempt a useful direct transfer when possible, or deposit an encrypted packet through ARQS when enabled. The exact policy for parallel relay and direct delivery, or for preferring one over the other, belongs to the coordinator. An asynchronously queued packet must not prevent a later useful direct synchronization, and duplicate deliveries must be harmless.

A brief, bounded background continuation should be investigated so that the user can leave or lock the application without interrupting ordinary delivery. If the operation cannot finish, durable pending work must remain available for later retries.

### Background recovery

Use Android's supported background scheduling facilities rather than an application-owned perpetual loop. WorkManager is a candidate for durable one-time retries, expedited short work where appropriate, and periodic reconciliation. Periodic WorkManager tasks have a minimum interval of fifteen minutes, and their actual execution can be delayed by Android's power management.

A nominal thirty-minute background reconciliation interval is a proposed experiment. It is not a promised freshness interval. Backoff should become less aggressive when repeated attempts fail or nothing useful is discovered. Known pending changes may justify higher priority than an ordinary no-change status check.

Background reconciliation should not assume that an empty outgoing queue means there are no incoming changes. Where enabled, inexpensive relay checks or bounded direct discovery can still be worthwhile. However, the application should avoid repeatedly activating every radio or starting every transport when no useful work is expected.

Both phones being asleep is not an error condition. Synchronization may occur opportunistically when possible, but it can usually be deferred without a user-visible consequence.

## 6. Bluetooth Low Energy as a discovery and wake mechanism

This is one of the principal new investigation areas.

The problem with ordinary local network sockets is that a sleeping or process-terminated application may not have a listener running. Knowing the other phone's network address does not normally allow an incoming connection to start an arbitrary Android application.

Android provides a potentially useful alternative: a filtered Bluetooth Low Energy scan registered using `BluetoothLeScanner.startScan()` with a `PendingIntent`. Android documents this as a way to notify an application about matching advertisements even when its process is not currently running.

The proposed approach is for configured devices to register suitable filtered scans with Android. When one device opens Pumping Tracker, saves a record, or has pending recovery work, it advertises a short synchronization request for a bounded period. A nearby peer detects the request, Android dispatches the scan event, and the peer attempts a short authenticated synchronization task.

The responding phone would not need to turn on its display or unlock. This is a request to wake the application process or schedule permitted work, not to wake the user interface.

Once the peer is available, the coordinator can choose a suitable enabled data transport. The advertisement might cause a LAN connection, a direct Bluetooth connection, or another appropriate exchange. Bluetooth wake assistance must be a separately controllable capability so that it does not silently violate a user's transport or radio preferences.

A particularly attractive optimization is to advertise only when work is useful instead of maintaining permanent presence advertisements on both devices. Between requests, rely on filtered scanning where Android and the hardware can support it efficiently. Evaluate whether scan filters are actually offloaded and how much power this consumes; the word 'Low Energy' does not guarantee negligible background power use.

Discovery advertisements should not expose feeding records, permanent device identifiers, caregiver names, or sensitive application state. Investigate rotating or otherwise privacy-preserving discovery identifiers, authenticated signaling where practical, replay resistance, duplicate suppression, bounded execution, and rate limiting. Even if an advertisement is not trusted until an authenticated session is established, unsolicited wakeups must not become an easy battery-drain mechanism.

The receiving side should not be assumed to wake consistently in every Android power state. Process death, force-stop, permissions, Bluetooth state, reboot, Doze, and manufacturer-specific power policies must be distinguished. Scan registration recovery and the ability to initiate a connection after receiving a background event need testing on physical devices.

## 7. Candidate direct transports

Bluetooth is not limited to audio accessories and is not limited to Bluetooth Low Energy. Android supports phone-to-phone Bluetooth Classic socket connections and several Bluetooth Low Energy communication mechanisms.

Bluetooth Low Energy advertising is primarily useful for discovery and signaling. GATT provides characteristic-based reads, writes, and notifications and could serve as a small-message transport or compatibility fallback. Bluetooth Low Energy connection-oriented L2CAP sockets are particularly interesting for a general-purpose data transport: Android provides peer-to-peer socket interfaces from Android 10 onward. The agent should investigate actual hardware support, channel discovery, permissions, connection establishment, security, throughput, and lifecycle limitations. Bluetooth Classic RFCOMM is another possible fallback, with different pairing and energy characteristics.

Local Wi-Fi, including existing LAN connectivity and supported IP networking over Tailscale, remains attractive when an authenticated peer is available. Wi-Fi Direct and Wi-Fi Aware are candidates for direct communication without a shared infrastructure network. Google Nearby Connections is another candidate abstraction that can use multiple local radios, but its dependencies, lifecycle behavior, transport control, and compatibility must be evaluated. Its adoption is not assumed or required.

Do not implement every possible transport simply because Android exposes it. A transport should earn its maintenance burden by improving reachability, reliability, compatibility, power consumption, or transfer performance in a meaningful scenario. The independent transport development effort can qualify the candidates one at a time and report results to the main coordinator.

## 8. Transport selection and fallback

Do not assume that Bluetooth is always more energy-efficient than Wi-Fi, or that Wi-Fi is always preferable because it is faster. Total energy includes discovery, connection setup, transfer duration, application processor wakeups, retries, and idle listening costs. An already-established Wi-Fi connection may be cheaper than discovering and establishing a new Bluetooth connection. For large transfers, Wi-Fi can consume less energy per byte despite greater instantaneous power draw.

The coordinator should use available evidence such as connection readiness, recent success or failure, reachability, payload size, user preferences, and whether asynchronous delivery is needed. Initially, simple deterministic policies and bounded fallback are preferable to a complex scoring system without measured data.

When several transports are enabled, attempt useful alternatives if the currently selected method fails. Independent probes may run concurrently when that materially reduces latency, but they must have timeouts, concurrency limits, cancellation, and coalescing to avoid multiplying battery consumption. Repeated failures should not cause every transport to be retried aggressively forever.

Important representative scenarios include a nearby peer with its screen off, no shared Wi-Fi network, no internet access, geographic separation, a relay outage, and a connection interrupted halfway through an exchange. A failure in one transport should not compromise the consistency of the synchronization engine or require a fresh pairing.

Transport changes must preserve logical delivery progress. Resumption may restart an interrupted exchange from durable acknowledged state rather than continuing a transport-specific byte stream at the exact interruption point. The engine's security and replay handling must remain valid across transport changes.

## 9. Cheap freshness checks, manifests, and change tracking

The application should not transfer its entire database whenever it discovers a peer. First determine whether the devices have anything useful to exchange.

A record count alone is inadequate: two devices can have equal counts but different records or different versions of the same records.

A proposed solution is to define a deterministic synchronization manifest or canonical representation of shared state. It should include stable record identities, relevant revisions or content digests, deletion markers, and other information required by the actual synchronization model. It must exclude device-local preferences and unsynchronized data. Devices must agree on ordering, serialization, schema version, and the scope being compared.

Hashing that representation with SHA-256 produces a fixed thirty-two-byte digest regardless of manifest size. Matching digests provide strong evidence of agreement within the defined manifest scope at the comparison point. Differing digests establish that reconciliation is needed, but do not identify which records differ. The digest is not authentication by itself, and it should be exchanged inside the authenticated synchronization protocol rather than exposed in public advertisements.

Another proposed mechanism is per-device change sequence tracking, or an equivalent version-vector or journal scheme compatible with the existing engine. Each device can exchange compact summaries of changes known and changes durably applied. If a peer is known to have generated three hundred changes and the receiver has durably applied a contiguous prefix through change two hundred and ninety-seven, only the missing changes need to be requested under ordinary conditions.

The scheme must account for gaps, duplicate and out-of-order deliveries, multiple peers, deletion propagation, backup restoration, journal compaction, identity replacement, and conflicts. The highest observed sequence is not necessarily the highest contiguous applied sequence. A restored backup must not be allowed to reuse an old sequence or falsely claim progress it no longer possesses.

The manifest digest is complementary to incremental change tracking. If progress summaries agree but state digests differ, a deeper consistency check or repair process may be needed. Cache or incrementally maintain digests where appropriate rather than rehashing unchanged state on every poll. A Merkle tree or other advanced reconciliation structure should only be introduced if measured scale justifies it.

The implementation coordinator should audit the current synchronization protocol before introducing any new manifest or sequence mechanism. Reuse existing equivalents if available. The discussion establishes desired efficiency and consistency properties, not a mandatory new wire format.

## 10. Durable delivery and visible freshness

A committed local change must not depend on an in-memory coroutine or connection remaining alive. An interrupted task, process termination, network loss, or device reboot must leave the engine with sufficient durable information to retry safely.

Record application should be idempotent. ARQS packets, direct transfers, and retries may carry the same logical change more than once. Acknowledgements must distinguish transport completion from durable application. Retention and retry behavior should be compatible with the existing ARQS queue semantics, encryption protocol, and change-journal design.

The application should also make the freshness of displayed information understandable without forcing users to interpret transport details. Possible status concepts include synchronizing, changes pending, queued for delivery, waiting for peer, and last successfully reconciled. A manual 'Sync now' action is useful for the exceptional situation where automatic synchronization is insufficient.

For example, displaying a last recorded feeding six hours ago together with an indication that the last successful peer check was four hours ago is more informative than implying that no feeding has occurred for six hours. The application cannot assert that an unreachable peer has no newer records. Even a matching manifest only establishes agreement at the time of comparison, not that a peer has made no subsequent changes.

The user interface should not overwhelm caregivers with routine transient failures or require technical intervention. The coordinator should preserve precise state internally and expose concise, accurate user-facing summaries. Exact placement and wording remain open design work.

## 11. Optional push signaling: background context, not a requirement

Messaging applications often rely on operating-system-integrated push infrastructure, such as Firebase Cloud Messaging, rather than maintaining their own constantly running network polling processes. A shared push connection can notify an application of incoming work, and the application can sometimes fetch and durably store a message before presenting a notification.

An optional external push signal could theoretically inform Pumping Tracker that a relay packet is waiting. This would be a separate integration requiring its own infrastructure, privacy review, credentials, platform support, and operational maintenance. It is not part of the existing ARQS contract and is not an approved dependency or implementation task in this handoff.

Normal-priority silent Firebase messages can be delayed. High-priority messages are intended for time-sensitive user-visible notifications and must not be abused to force invisible synchronization. Given Pumping Tracker's local-first goals, the initial approach should work without Firebase or another mandatory push service. The concept is included to explain the behavior of messaging applications and document a possible future option, not to expand ARQS's scope.

## 12. Resource budgets and physical-device qualification

Measure total incremental energy and user-visible reliability, not merely whether a Bluetooth or Wi-Fi API succeeds in a foreground demonstration. Idle radio availability is different from active scanning, advertising, connecting, polling, and transferring. The operating system and application processor may dominate power consumption even when the payload is tiny.

Initial candidate targets discussed were less than half a percentage point of additional daily battery drain while idle, and less than one percentage point of additional daily battery drain under a defined representative synchronization workload. A reachable foreground peer should ideally synchronize small incremental updates within approximately three seconds; a nearby sleeping peer should ideally be reached within thirty seconds where the operating system permits. These are provisional engineering targets, not measured capabilities or guaranteed service levels. Define workload, baseline, battery state, device models, and measurement uncertainty before judging them.

Test on the available Galaxy S24 Ultra and Galaxy S24 FE, and on older or non-Samsung devices where practical. Compare paired baseline runs with Bluetooth and Wi-Fi enabled but no Pumping Tracker synchronization activity. Separately measure filtered background scanning, on-demand advertising, discovery plus connection, idle connections, data transfer, no-change polls, background recovery, and combined normal-use behavior. Evaluate both phones' energy consumption, not just the initiating device. Android battery statistics can provide useful attribution, but calibrated measurements are preferable where available.

Qualification should include both applications open; one application backgrounded; screen off; ordinary process reclamation; explicit force-stop as a separate expected limitation; Doze and battery saver; Samsung battery management; reboot; denied or revoked permissions; radios toggled off; network changes; no internet; no common Wi-Fi; ARQS unavailable; duplicate delivery across transports; interrupted synchronization; conflicting updates and deletions; restored backups; and long idle periods. Record discovery and synchronization latency distributions, failure rates, resource costs, and conditions under which recovery succeeds.

Avoid permanent foreground services, persistent idle wake locks, continuous high-power scanning, exact-alarm polling, and routine requests to disable battery optimization unless a separately justified product requirement establishes that the cost is necessary. Ordinary low-priority synchronization should respect Android's resource management.

## 13. Handoff to the implementation coordinator

This document supplements the current synchronization plan and ongoing implementation work. It does not replace existing protocol, security, conflict-resolution, backup, migration, or release requirements. It is not a claim that any proposed feature has already been implemented or qualified.

The coordinator should review the current code and design documents against these goals, identify capabilities already present, and report gaps or conflicts. In particular, assess whether the existing coordinator can accept independent wake and discovery events, whether scheduling and durable retry behavior are already sufficient, whether current reconciliation summaries provide the proposed cheap freshness checks, and whether transport abstractions correctly distinguish direct sessions from asynchronous relay delivery.

Coordinate with the independent transport development track so that Bluetooth Low Energy background discovery and wake behavior can be investigated without duplicating or destabilizing the main synchronization engine and coordinator work. Establish integration contracts before merging independent implementations. Keep transport experiments isolated where appropriate and preserve existing tests and rollback points.

The highest-value next investigation is whether a nearby sleeping peer can be reached reliably through filtered Bluetooth Low Energy discovery and a bounded background synchronization task, without maintaining a permanent service or incurring unacceptable battery drain. Compare that with the behavior of other enabled transports and existing ARQS polling. Exact scheduling intervals, transport priorities, discovery formats, manifest representations, and optional dependencies are decisions to be made after reviewing the existing implementation and evidence.

No release, public push, ARQS server modification, mandatory cloud dependency, or wholesale architectural rewrite is authorized by this explanatory handoff.

## 14. Platform references

These references support the Android mechanisms discussed above. They establish API availability and documented constraints, not real-world reliability or measured battery performance on the target phones.

- Android Developers, [Communicate in the background using Bluetooth Low Energy](https://developer.android.com/develop/connectivity/bluetooth/ble/background).
- Android Developers, [BluetoothLeScanner API](https://developer.android.com/reference/android/bluetooth/le/BluetoothLeScanner).
- Android Developers, [BluetoothDevice API, including L2CAP connection-oriented sockets](https://developer.android.com/reference/android/bluetooth/BluetoothDevice).
- Android Developers, [BluetoothAdapter API, including L2CAP listeners](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter).
- Android Developers, [Define WorkManager work requests](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work).
- Android Developers, [PeriodicWorkRequest timing and limitations](https://developer.android.com/reference/androidx/work/PeriodicWorkRequest).
- Firebase, [Android message priority and handling](https://firebase.google.com/docs/cloud-messaging/android-message-priority).

## Summary

The target is a local-first application that synchronizes promptly when caregivers interact with it, delivers newly committed changes immediately where possible, automatically recovers from interruptions, and uses idle resources sparingly. Nearby Bluetooth wake signaling, independent direct transports, optional asynchronous ARQS relay delivery, persistent background recovery, compact state comparisons, and durable acknowledgement tracking are complementary mechanisms for reaching that goal. Their value should be established through source review and physical-device qualification rather than assumptions about any radio or operating-system capability.
